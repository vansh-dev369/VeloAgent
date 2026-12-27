package com.phoneuse.velo.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.phoneuse.R
import com.phoneuse.app.AppGraph
import com.phoneuse.app.Source
import com.phoneuse.velo.AppGuard
import com.phoneuse.velo.CrashGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/**
 * Records a short 16 kHz mono PCM clip for owner voice enrollment or verification.
 */
object PcmRecorder {
    @SuppressLint("MissingPermission")
    suspend fun capture(durationMs: Long = 2_400L): ShortArray? = withContext(Dispatchers.IO) {
        val sr = VoiceprintEngine.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return@withContext null
        val targetSamples = ((sr * durationMs) / 1000L).toInt()
        val buf = ShortArray(targetSamples)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, 8192),
            )
        }.getOrNull() ?: return@withContext null
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            return@withContext null
        }
        try {
            recorder.startRecording()
            var offset = 0
            while (offset < targetSamples) {
                val read = recorder.read(buf, offset, minOf(1024, targetSamples - offset))
                if (read <= 0) break
                offset += read
            }
            if (offset < sr / 4) null else buf.copyOf(offset)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
    }
}

/**
 * Foreground microphone service for custom wake-word detection and owner voice gating.
 * Supports screen-OFF operation via a partial wake lock and microphone foreground service type.
 */
class WakeWordForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var loopJob: Job? = null
    private var recognizer: SpeechRecognizer? = null

    @Volatile
    private var active = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WakeWordStore.shared.attach(this)
        if (intent?.action == ACTION_STOP) {
            WakeWordStore.shared.setEnabled(false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!hasMicPermission(this)) {
            WakeWordStore.shared.setServiceState(false, "Mic permission zaroori hai")
            stopSelf()
            return START_NOT_STICKY
        }
        startAsMicrophoneForeground()
        acquireWakeLockIfNeeded()
        if (!active) {
            active = true
            WakeWordStore.shared.setServiceState(true, "Listening: '${WakeWordStore.shared.state.value.wakeWord}'")
            startListeningLoop()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        active = false
        loopJob?.cancel()
        mainHandler.post { destroyRecognizer() }
        releaseWakeLock()
        scope.cancel()
        WakeWordStore.shared.setServiceState(false, "Off")
        super.onDestroy()
    }

    private fun startAsMicrophoneForeground() {
        ensureChannel()
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (t: Throwable) {
            CrashGuard.record("WakeWordFGS", t)
            stopSelf()
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL_ID, "VeloAgent Wake Word", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Custom wake-word listener and owner voice verification"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val snap = WakeWordStore.shared.state.value
        val stopIntent = Intent(this, WakeWordForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val lockText = if (snap.enrolled) "Owner Lock ON" else "Enroll voice needed"
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_phoneuse)
            .setContentTitle("VeloAgent listening · '${snap.wakeWord}'")
            .setContentText("$lockText · Tap Stop to turn off")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .build()
    }

    private fun acquireWakeLockIfNeeded() {
        if (!WakeWordStore.shared.state.value.screenOffEnabled) return
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VeloAgent:WakeWordMic").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L) // safety cap: 4 hours
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    /**
     * Continuously monitors short speech windows via AudioRecord:
     * 1. When speech energy crosses the gate, captures ~2.2s of PCM.
     * 2. Verifies speaker against the local owner voiceprint (if enrolled).
     * 3. Non-owner voices are denied immediately before reaching SpeechRecognizer or the agent.
     */
    @SuppressLint("MissingPermission")
    private fun startListeningLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            val sr = VoiceprintEngine.SAMPLE_RATE
            val chunk = 1600 // 100 ms
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) {
                WakeWordStore.shared.setServiceState(false, "AudioRecord unavailable")
                stopSelf()
                return@launch
            }
            while (isActive && active) {
                val snap = WakeWordStore.shared.state.value
                if (!snap.enabled) {
                    delay(400)
                    continue
                }
                if (AppGuard.shared.shouldBlock()) {
                    WakeWordStore.shared.setServiceState(true, "Paused (Protected App)")
                    delay(800)
                    continue
                }
                val recorder = runCatching {
                    AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        sr,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(minBuf * 2, 8192),
                    )
                }.getOrNull()
                if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { recorder?.release() }
                    delay(1200)
                    continue
                }
                val buf = ShortArray(chunk)
                val captured = ArrayList<Short>(sr * 3)
                var triggered = false
                try {
                    recorder.startRecording()
                    WakeWordStore.shared.setServiceState(true, "Listening: '${snap.wakeWord}'")
                    while (isActive && active && !AppGuard.shared.shouldBlock()) {
                        val n = recorder.read(buf, 0, chunk)
                        if (n <= 0) break
                        val rms = computeRms(buf, n)
                        if (!triggered && rms > SPEECH_TRIGGER_RMS) {
                            triggered = true
                            captured.clear()
                        }
                        if (triggered) {
                            for (i in 0 until n) captured.add(buf[i])
                            if (captured.size >= sr * 2) break
                        }
                    }
                } catch (t: Throwable) {
                    CrashGuard.record("WakeWordLoop", t)
                } finally {
                    runCatching { recorder.stop() }
                    runCatching { recorder.release() }
                }

                if (!triggered || captured.size < sr / 2) {
                    delay(120)
                    continue
                }

                val pcm = ShortArray(captured.size) { captured[it] }
                val owner = WakeWordStore.shared.ownerProfile
                if (owner != null) {
                    val result = VoiceprintEngine.verify(pcm, owner, snap.strictness)
                    val pct = (result.score * 100).toInt().coerceIn(0, 100)
                    if (!result.matched) {
                        handleDenied(snap.denyAction, pct)
                        delay(500)
                        continue
                    }
                    WakeWordStore.shared.logEvent("VERIFIED ($pct%) · Checking wake word")
                }

                // Owner verified (or not enrolled yet): open SpeechRecognizer to check wake word & command.
                runSpeechCheck()
                delay(1800)
            }
        }
    }

    private fun handleDenied(action: DenyAction, scorePct: Int) {
        WakeWordStore.shared.logEvent("DENIED ($scorePct%) · Voice match nahi hui")
        WakeWordStore.shared.setServiceState(true, "Denied ($scorePct%) — non-owner voice")
        if (action == DenyAction.ALERT_DENY) {
            mainHandler.post {
                runCatching {
                    val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
                    tone.startTone(ToneGenerator.TONE_SUP_ERROR, 180)
                    mainHandler.postDelayed({ runCatching { tone.release() } }, 300)
                }
                Toast.makeText(applicationContext, "Voice match nahi hui — command denied", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun runSpeechCheck() {
        mainHandler.post {
            if (!active || !SpeechRecognizer.isRecognitionAvailable(this)) return@post
            destroyRecognizer()
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) { destroyRecognizer() }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onResults(results: Bundle?) {
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val snap = WakeWordStore.shared.state.value
                    for (candidate in list) {
                        val match = WakeWordStore.matchesWakeWord(candidate, snap.wakeWord)
                        if (match.matched) {
                            if (AppGuard.shared.shouldBlock()) {
                                WakeWordStore.shared.logEvent("BLOCKED · Protected app active")
                            } else if (match.command.isNotBlank()) {
                                WakeWordStore.shared.logEvent("ALLOWED · '${match.command}'")
                                runCatching { AppGraph.runner.send(null, match.command, Source.APP) }
                            } else {
                                WakeWordStore.shared.logEvent("WAKE · '${snap.wakeWord}' heard")
                                Toast.makeText(applicationContext, "Haan, boliye!", Toast.LENGTH_SHORT).show()
                            }
                            break
                        }
                    }
                    destroyRecognizer()
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            runCatching { sr.startListening(intent) }.onFailure { destroyRecognizer() }
        }
    }

    private fun destroyRecognizer() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun computeRms(buf: ShortArray, len: Int): Float {
        var sum = 0.0
        for (i in 0 until len) {
            val v = buf[i] / 32768.0
            sum += v * v
        }
        return sqrt(sum / len.coerceAtLeast(1)).toFloat()
    }

    companion object {
        private const val CHANNEL_ID = "velo_wake_word"
        private const val NOTIF_ID = 4107
        private const val ACTION_STOP = "com.phoneuse.velo.voice.STOP"
        private const val SPEECH_TRIGGER_RMS = 0.045f

        fun hasMicPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context) {
            val intent = Intent(context, WakeWordForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, WakeWordForegroundService::class.java)) }
        }
    }
}
