package com.phoneuse.velo.voice

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.ui.theme.PuSans
import com.phoneuse.ui.theme.ScreenBar
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.launch

/**
 * Standalone Dark AMOLED + Hinglish screen for:
 * - Custom Wake Word (user types any wake phrase)
 * - 3-sample Owner Voice Enrollment (0 MB model download, local-only voiceprint)
 * - Strictness level (Low / Medium / High)
 * - Deny action (Alert & Deny / Silent Ignore)
 * - Screen-OFF Foreground Mic Service toggle
 * - Live Allow / Deny audit log
 */
@Composable
fun VeloVoiceScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = pu
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { WakeWordStore.shared.attach(context) }
    val snap by WakeWordStore.shared.state.collectAsState()

    var wakeInput by remember(snap.wakeWord) { mutableStateOf(snap.wakeWord) }
    var recording by remember { mutableStateOf(false) }
    var enrollHint by remember { mutableStateOf<String?>(null) }
    val samples = remember { mutableStateListOf<FloatArray>() }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            WakeWordStore.shared.setEnabled(true)
            WakeWordForegroundService.start(context)
        } else {
            WakeWordStore.shared.setEnabled(false)
            Toast.makeText(context, "Mic permission ke bina wake word nahi chalega.", Toast.LENGTH_SHORT).show()
        }
    }

    val enrollPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            enrollHint = "Voice record karne ke liye Microphone permission allow karein."
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
    ) {
        ScreenBar("Wake Word & Voice Lock", onBack)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Live Service Toggle
            VoiceCard {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    val dot = when {
                        snap.serviceRunning -> c.success
                        snap.enabled -> Color(0xFFF59E0B)
                        else -> c.switchOff
                    }
                    Box(Modifier.size(11.dp).clip(CircleShape).background(dot))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Wake Word Listener", color = c.text, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                        Text(snap.lastStatus, color = c.textSub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Switch(
                        checked = snap.enabled,
                        onCheckedChange = { turnOn ->
                            if (turnOn) {
                                if (WakeWordForegroundService.hasMicPermission(context)) {
                                    WakeWordStore.shared.setEnabled(true)
                                    WakeWordForegroundService.start(context)
                                } else {
                                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            } else {
                                WakeWordStore.shared.setEnabled(false)
                                WakeWordForegroundService.stop(context)
                            }
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = c.onPrimary, checkedTrackColor = c.accent),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("Screen OFF par bhi sunein", color = c.text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        Text("Foreground Mic Service + battery exemption (thodi zyada battery lagegi).", color = c.textSub, fontSize = 11.5.sp, lineHeight = 15.sp)
                    }
                    Switch(
                        checked = snap.screenOffEnabled,
                        onCheckedChange = { WakeWordStore.shared.setScreenOffEnabled(it) },
                        colors = SwitchDefaults.colors(checkedThumbColor = c.onPrimary, checkedTrackColor = c.accent),
                    )
                }
            }

            // 2. Custom Wake Word
            VoiceSectionTitle("Custom Wake Word")
            VoiceCard {
                Text("Koi bhi wake word likhein (jaise: Hey Velo, Velo, Suno Velo):", color = c.textSub, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.sunken)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        if (wakeInput.isEmpty()) Text("Hey Velo", color = c.textSub, fontSize = 14.sp)
                        BasicTextField(
                            value = wakeInput,
                            onValueChange = { wakeInput = it },
                            singleLine = true,
                            textStyle = TextStyle(fontFamily = PuSans, fontSize = 14.sp, color = c.text),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Save",
                        color = c.accentText,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) {
                                WakeWordStore.shared.setWakeWord(wakeInput)
                                Toast.makeText(context, "Wake word saved: '${wakeInput.trim().ifBlank { "Hey Velo" }}'", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            // 3. Owner Voice Enrollment (3 samples, local-only)
            VoiceSectionTitle("Owner Voice Lock (0 MB Local Voiceprint)")
            VoiceCard {
                val enrolledLabel = if (snap.enrolled) "Owner voice enrolled ✓ (${snap.sampleCount} samples)" else "Abhi voice enroll nahi hui hai"
                Text(enrolledLabel, color = if (snap.enrolled) c.success else Color(0xFFFBBF24), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "3 baar apni aawaz mein '${snap.wakeWord}' bolein (2.4s each). Sirf aapki voice se match hone par hi command chalega.",
                    color = c.textSub, fontSize = 12.sp, lineHeight = 16.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val nextNum = samples.size + 1
                    VoicePillButton(
                        label = if (recording) "Recording..." else "Record Sample ${minOf(nextNum, 3)}/3",
                        accent = true,
                        onClick = {
                            if (recording) return@VoicePillButton
                            if (!WakeWordForegroundService.hasMicPermission(context)) {
                                enrollPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                return@VoicePillButton
                            }
                            val wasRunning = snap.serviceRunning
                            if (wasRunning) WakeWordForegroundService.stop(context)
                            recording = true
                            enrollHint = "Boliye: '${snap.wakeWord}, open YouTube'..."
                            scope.launch {
                                val pcm = PcmRecorder.capture(durationMs = 2_400L)
                                val extracted = pcm?.let { VoiceprintEngine.extract(it) }
                                if (extracted == null) {
                                    enrollHint = "Aawaz clear nahi thi — thoda paas se phir bolein."
                                } else {
                                    samples.add(extracted.first)
                                    if (samples.size >= 3) {
                                        val profile = VoiceprintEngine.enroll(samples.toList())
                                        if (profile != null) {
                                            WakeWordStore.shared.saveVoiceprint(profile, samples.size)
                                            enrollHint = "Done! Owner Voice Lock ready ✓"
                                        }
                                        samples.clear()
                                    } else {
                                        enrollHint = "Sample ${samples.size}/3 saved! Ab next record karein."
                                    }
                                }
                                recording = false
                                if (wasRunning && WakeWordStore.shared.state.value.enabled) {
                                    WakeWordForegroundService.start(context)
                                }
                            }
                        },
                    )
                    if (snap.enrolled) {
                        VoicePillButton("Clear") {
                            samples.clear()
                            WakeWordStore.shared.clearVoiceprint()
                            enrollHint = "Voiceprint remove ho gaya."
                        }
                    }
                }
                enrollHint?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = c.accentText, fontSize = 12.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Note: On-device voiceprint everyday speaker lock ke liye hai (not banking-grade biometric). Smart App Guard hamesha ON rakhein.",
                    color = c.textSub, fontSize = 11.sp, lineHeight = 15.sp,
                )
            }

            // 4. Strictness & Deny Action
            VoiceSectionTitle("Strictness & Deny Behavior")
            VoiceCard {
                Text("Voice match strictness", color = c.text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    VoiceStrictness.entries.forEach { level ->
                        VoiceSegmentChip(
                            label = level.label,
                            selected = snap.strictness == level,
                            modifier = Modifier.weight(1f),
                            onClick = { WakeWordStore.shared.setStrictness(level) },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Doosre ki aawaz par kya kare?", color = c.text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DenyAction.entries.forEach { action ->
                        VoiceSegmentChip(
                            label = action.label,
                            selected = snap.denyAction == action,
                            modifier = Modifier.weight(1f),
                            onClick = { WakeWordStore.shared.setDenyAction(action) },
                        )
                    }
                }
            }

            // 5. Recent Allow / Deny Events
            VoiceSectionTitle("Voice Activity Log")
            VoiceCard {
                if (snap.recentEvents.isEmpty()) {
                    Text("Abhi koi wake/voice event nahi hai.", color = c.textSub, fontSize = 12.sp)
                } else {
                    snap.recentEvents.forEach { line ->
                        val color = when {
                            line.contains("DENIED") -> c.danger
                            line.contains("ALLOWED") || line.contains("VERIFIED") -> c.success
                            else -> c.textSub
                        }
                        Text(line, color = color, fontSize = 11.5.sp, lineHeight = 16.sp)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun VoiceSectionTitle(text: String) {
    Text(
        text.uppercase(),
        color = pu.textSub,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

@Composable
private fun VoiceCard(content: @Composable () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.line, shape)
            .padding(14.dp),
    ) { content() }
}

@Composable
private fun VoiceSegmentChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (selected) c.accentSoft else c.sunken)
            .border(1.dp, if (selected) c.accentBorder else c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 9.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) c.accentText else c.textSub,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun VoicePillButton(label: String, accent: Boolean = false, onClick: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .clip(shape)
            .background(if (accent) c.accentSoft else c.chip)
            .border(1.dp, if (accent) c.accentBorder else c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (accent) c.accentText else c.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
