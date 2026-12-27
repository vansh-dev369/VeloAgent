package com.phoneuse.velo.voice

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DenyAction(val label: String) {
    ALERT_DENY("Alert & Deny"),
    SILENT_IGNORE("Silent Ignore"),
}

data class WakeMatch(val matched: Boolean, val command: String)

data class WakeWordSnapshot(
    val enabled: Boolean = false,
    val wakeWord: String = "Hey Velo",
    val strictness: VoiceStrictness = VoiceStrictness.MEDIUM,
    val denyAction: DenyAction = DenyAction.ALERT_DENY,
    val screenOffEnabled: Boolean = true,
    val enrolled: Boolean = false,
    val sampleCount: Int = 0,
    val serviceRunning: Boolean = false,
    val lastStatus: String = "Off",
    val recentEvents: List<String> = emptyList(),
)

/**
 * Local-only configuration and owner voiceprint storage for Wake Word + Speaker Lock.
 * The voiceprint vector never leaves this device.
 */
class WakeWordStore {
    private val _state = MutableStateFlow(WakeWordSnapshot())
    val state: StateFlow<WakeWordSnapshot> = _state.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    var ownerProfile: FloatArray? = null
        private set

    fun attach(context: Context) {
        if (prefs != null) return
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp
        val profile = decodeVector(sp.getString(KEY_VOICEPRINT, null))
        ownerProfile = profile
        val sampleCount = sp.getInt(KEY_SAMPLE_COUNT, if (profile != null) 3 else 0)
        val wakeWord = sp.getString(KEY_WAKE_WORD, "Hey Velo").orEmpty().ifBlank { "Hey Velo" }
        val strictness = sp.getString(KEY_STRICTNESS, VoiceStrictness.MEDIUM.name)
            ?.let { raw -> VoiceStrictness.entries.firstOrNull { it.name == raw } }
            ?: VoiceStrictness.MEDIUM
        val deny = sp.getString(KEY_DENY_ACTION, DenyAction.ALERT_DENY.name)
            ?.let { raw -> DenyAction.entries.firstOrNull { it.name == raw } }
            ?: DenyAction.ALERT_DENY
        val events = sp.getString(KEY_EVENTS, "").orEmpty()
            .lines().filter { it.isNotBlank() }.take(MAX_EVENTS)

        _state.value = _state.value.copy(
            enabled = sp.getBoolean(KEY_ENABLED, false),
            wakeWord = wakeWord,
            strictness = strictness,
            denyAction = deny,
            screenOffEnabled = sp.getBoolean(KEY_SCREEN_OFF, true),
            enrolled = profile != null,
            sampleCount = sampleCount,
            recentEvents = events,
        )
    }

    fun setEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
        _state.value = _state.value.copy(enabled = enabled)
    }

    fun setWakeWord(raw: String) {
        val cleaned = raw.trim().take(40).ifBlank { "Hey Velo" }
        prefs?.edit()?.putString(KEY_WAKE_WORD, cleaned)?.apply()
        _state.value = _state.value.copy(wakeWord = cleaned)
    }

    fun setStrictness(strictness: VoiceStrictness) {
        prefs?.edit()?.putString(KEY_STRICTNESS, strictness.name)?.apply()
        _state.value = _state.value.copy(strictness = strictness)
    }

    fun setDenyAction(action: DenyAction) {
        prefs?.edit()?.putString(KEY_DENY_ACTION, action.name)?.apply()
        _state.value = _state.value.copy(denyAction = action)
    }

    fun setScreenOffEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_SCREEN_OFF, enabled)?.apply()
        _state.value = _state.value.copy(screenOffEnabled = enabled)
    }

    fun saveVoiceprint(profile: FloatArray, sampleCount: Int) {
        ownerProfile = profile
        prefs?.edit()
            ?.putString(KEY_VOICEPRINT, encodeVector(profile))
            ?.putInt(KEY_SAMPLE_COUNT, sampleCount)
            ?.apply()
        _state.value = _state.value.copy(enrolled = true, sampleCount = sampleCount)
        logEvent("ENROLLED · $sampleCount samples saved locally")
    }

    fun clearVoiceprint() {
        ownerProfile = null
        prefs?.edit()?.remove(KEY_VOICEPRINT)?.remove(KEY_SAMPLE_COUNT)?.apply()
        _state.value = _state.value.copy(enrolled = false, sampleCount = 0)
        logEvent("CLEARED · Owner voiceprint removed")
    }

    fun setServiceState(running: Boolean, status: String) {
        _state.value = _state.value.copy(serviceRunning = running, lastStatus = status)
    }

    fun logEvent(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "[$time] $message"
        val next = (listOf(line) + _state.value.recentEvents).take(MAX_EVENTS)
        prefs?.edit()?.putString(KEY_EVENTS, next.joinToString("\n"))?.apply()
        _state.value = _state.value.copy(recentEvents = next)
    }

    private fun encodeVector(vec: FloatArray): String = vec.joinToString(",") { it.toString() }

    private fun decodeVector(raw: String?): FloatArray? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split(",")
        if (parts.size != VoiceprintEngine.EMBEDDING_DIM) return null
        val out = FloatArray(parts.size)
        for (i in parts.indices) {
            out[i] = parts[i].toFloatOrNull() ?: return null
        }
        return out
    }

    companion object {
        private const val PREFS_NAME = "velo_wake_voice"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_WAKE_WORD = "wake_word"
        private const val KEY_STRICTNESS = "strictness"
        private const val KEY_DENY_ACTION = "deny_action"
        private const val KEY_SCREEN_OFF = "screen_off"
        private const val KEY_VOICEPRINT = "owner_voiceprint"
        private const val KEY_SAMPLE_COUNT = "sample_count"
        private const val KEY_EVENTS = "recent_events"
        private const val MAX_EVENTS = 12

        val shared: WakeWordStore by lazy { WakeWordStore() }

        /**
         * Matches a custom wake word inside a spoken transcript (case- and punctuation-insensitive)
         * and returns the remaining command after the wake word.
         */
        fun matchesWakeWord(transcript: String, wakeWord: String): WakeMatch {
            val cleanWake = normalize(wakeWord)
            if (cleanWake.isEmpty()) return WakeMatch(false, "")
            val cleanText = normalize(transcript)
            val idx = cleanText.indexOf(cleanWake)
            if (idx < 0) return WakeMatch(false, "")
            // Enforce word boundary before/after wake word so "hello" doesn't match inside "shellcode".
            val beforeOk = idx == 0 || cleanText[idx - 1] == ' '
            val end = idx + cleanWake.length
            val afterOk = end == cleanText.length || cleanText[end] == ' '
            if (!beforeOk || !afterOk) return WakeMatch(false, "")
            val command = cleanText.substring(end).trim()
            return WakeMatch(true, command)
        }

        private fun normalize(input: String): String =
            input.lowercase(Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
    }
}
