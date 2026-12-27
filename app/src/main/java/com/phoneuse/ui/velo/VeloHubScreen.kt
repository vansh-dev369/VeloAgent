package com.phoneuse.ui.velo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.phoneuse.app.AuthMode
import com.phoneuse.app.ControlSpeed
import com.phoneuse.app.SettingsStore
import com.phoneuse.ui.settings.PermissionKey
import com.phoneuse.ui.settings.Permissions
import com.phoneuse.ui.theme.PuSans
import com.phoneuse.ui.theme.ScreenBar
import com.phoneuse.ui.theme.pu
import com.phoneuse.velo.AppGuard
import com.phoneuse.velo.CrashGuard
import com.phoneuse.velo.GuardMode
import com.phoneuse.velo.HuggingFaceOAuth
import com.phoneuse.velo.OpenRouterOAuth
import com.phoneuse.velo.VeloHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private data class InstalledEntry(val packageName: String, val label: String)

/**
 * VeloAgent Control Hub (Dark AMOLED + Hinglish):
 * - Speed Mode (Turbo vs Smart)
 * - Zero-Manual-Key AI Sign-In (OpenRouter OAuth PKCE, Hugging Face OAuth, ChatGPT, GitHub Copilot Bridge)
 * - Smart App Guard (Blocklist <-> Allowlist switch, auto-pause/resume, Indian UPI/Bank/Password presets)
 * - Stability Health Check (Vivo/iQOO/Motorola/Pixel Android 13+, Optional Shizuku card)
 * - Local Crash Logs (1-tap copy/clear)
 */
@Composable
fun VeloHubScreen(
    settings: SettingsStore,
    http: OkHttpClient,
    resumeTick: Int,
    onOpenModels: () -> Unit,
    onAccountChanged: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = pu
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val guard by AppGuard.shared.state.collectAsState()
    val speed by settings.controlSpeed.collectAsState(initial = ControlSpeed.NORMAL)
    val baseUrl by settings.compatibleBaseUrl.collectAsState(initial = "")
    val authMode by settings.authMode.collectAsState(initial = AuthMode.CHATGPT)

    var authBusy by remember { mutableStateOf(false) }
    var authStatus by remember { mutableStateOf<String?>(null) }
    var hfClientId by remember { mutableStateOf("") }
    var showHfInput by remember { mutableStateOf(false) }
    var appQuery by remember { mutableStateOf("") }
    var showAllApps by remember { mutableStateOf(false) }
    var showVoiceLock by remember { mutableStateOf(false) }
    var crashText by remember { mutableStateOf(CrashGuard.read()) }

    if (showVoiceLock) {
        androidx.activity.compose.BackHandler { showVoiceLock = false }
        com.phoneuse.velo.voice.VeloVoiceScreen(
            onBack = { showVoiceLock = false },
            modifier = modifier,
        )
        return
    }

    val accessibilityOn = remember(resumeTick) { Permissions.status(context, PermissionKey.ACCESSIBILITY).granted }
    val batteryOk = remember(resumeTick) { VeloHealth.isIgnoringBatteryOptimizations(context) }

    val installedApps = remember(showAllApps) {
        if (!showAllApps) emptyList()
        else runCatching {
            val pm = context.packageManager
            pm.getInstalledApplications(0)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || AppGuard.knownLabel(it.packageName) != null }
                .filter { it.packageName != context.packageName }
                .map { InstalledEntry(it.packageName, pm.getApplicationLabel(it).toString()) }
                .sortedBy { it.label.lowercase() }
        }.getOrDefault(emptyList())
    }

    fun openBrowser(url: String) {
        runCatching {
            CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
    ) {
        ScreenBar("VeloAgent Hub", onBack)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Hero status + Speed Mode
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val dot = if (guard.isPausedForApp) Color(0xFFF59E0B) else if (accessibilityOn) c.success else c.danger
                    Box(Modifier.size(11.dp).clip(CircleShape).background(dot))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (guard.isPausedForApp) "Paused · ${guard.activeLabel ?: "Protected App"}"
                            else if (accessibilityOn) "VeloAgent Ready & Active"
                            else "Accessibility band hai",
                            color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        )
                        Text(VeloHealth.deviceBrandLabel(), color = c.textSub, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Speed Mode", color = c.textSub, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SegmentChip(
                        label = "⚡ Turbo (Fast)",
                        selected = speed == ControlSpeed.FAST,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { settings.setControlSpeed(ControlSpeed.FAST) } },
                    )
                    SegmentChip(
                        label = "🧠 Smart (Balanced)",
                        selected = speed != ControlSpeed.FAST,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { settings.setControlSpeed(ControlSpeed.NORMAL) } },
                    )
                }
            }

            // Wake Word & Owner Voice Lock entry
            CardBox {
                ActionRow(
                    title = "Wake Word & Owner Voice Lock",
                    sub = "Custom wake word · Sirf aapki voice par command · Screen-OFF support",
                    accent = true,
                    onClick = { showVoiceLock = true },
                )
            }

            // 2. Zero-Manual-Key AI Sign-In Hub
            SectionTitle("Zero-Key AI Sign-In Hub")
            CardBox {
                val activeProvider = when {
                    authMode == AuthMode.COMPATIBLE && baseUrl.contains("openrouter.ai") -> "OpenRouter connected ✓"
                    authMode == AuthMode.COMPATIBLE && baseUrl.contains("huggingface.co") -> "Hugging Face connected ✓"
                    authMode == AuthMode.CHATGPT -> "ChatGPT mode active"
                    else -> "Provider ready: ${authMode.name}"
                }
                Text(activeProvider, color = c.accentText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))

                ActionRow(
                    title = if (authBusy) "Connecting..." else "Sign in with OpenRouter (1-Tap Free)",
                    sub = "No manual API key · Free DeepSeek, GLM, Qwen models",
                    accent = true,
                    onClick = {
                        if (authBusy) return@ActionRow
                        authBusy = true
                        authStatus = "Browser mein OpenRouter approve karein..."
                        scope.launch {
                            runCatching {
                                val key = OpenRouterOAuth.signIn(http, ::openBrowser)
                                settings.saveCompatibleServer(OpenRouterOAuth.BASE_URL, key)
                                settings.setAuthMode(AuthMode.COMPATIBLE)
                                settings.setModel(OpenRouterOAuth.DEFAULT_FREE_MODEL)
                                withContext(Dispatchers.Main) {
                                    onAccountChanged()
                                    authStatus = "OpenRouter connect ho gaya! Key encrypted save hai."
                                }
                            }.onFailure { e ->
                                CrashGuard.record("OpenRouterOAuth", e)
                                authStatus = e.message ?: "OpenRouter sign-in fail hua."
                            }
                            authBusy = false
                        }
                    },
                )
                DividerLine()
                ActionRow(
                    title = "Hugging Face OAuth (50+ Providers)",
                    sub = "Public OAuth client ID (inference-api) · Auto-failover",
                    onClick = { showHfInput = !showHfInput },
                )
                if (showHfInput) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.sunken)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f)) {
                            if (hfClientId.isEmpty()) Text("HF public client_id paste karein", color = c.textSub, fontSize = 13.sp)
                            BasicTextField(
                                value = hfClientId,
                                onValueChange = { hfClientId = it },
                                singleLine = true,
                                textStyle = TextStyle(fontFamily = PuSans, fontSize = 13.sp, color = c.text),
                                cursorBrush = SolidColor(c.accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Login",
                            color = c.accentText,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) {
                                    if (hfClientId.isBlank() || authBusy) {
                                        authStatus = "Pehle Hugging Face public client_id dalein."
                                        return@clickable
                                    }
                                    authBusy = true
                                    authStatus = "Browser mein Hugging Face login approve karein..."
                                    scope.launch {
                                        runCatching {
                                            val tok = HuggingFaceOAuth.signIn(http, hfClientId, ::openBrowser)
                                            settings.saveCompatibleServer(HuggingFaceOAuth.BASE_URL, tok.accessToken)
                                            settings.setAuthMode(AuthMode.COMPATIBLE)
                                            withContext(Dispatchers.Main) {
                                                onAccountChanged()
                                                authStatus = "Hugging Face connect ho gaya!"
                                            }
                                        }.onFailure { e ->
                                            CrashGuard.record("HuggingFaceOAuth", e)
                                            authStatus = e.message ?: "Hugging Face sign-in fail hua."
                                        }
                                        authBusy = false
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                DividerLine()
                ActionRow(
                    title = "ChatGPT Sign-In & All Models",
                    sub = "Official ChatGPT plan, Z.ai GLM, DeepSeek, Groq",
                    onClick = onOpenModels,
                )
                DividerLine()
                Text(
                    "GitHub Copilot: Official OAuth Device Flow ke liye optional Copilot SDK Bridge repo ke tools/copilot-bridge/ folder mein hai.",
                    color = c.textSub, fontSize = 11.5.sp, lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                authStatus?.let { msg ->
                    Spacer(Modifier.height(8.dp))
                    Text(msg, color = c.accentText, fontSize = 12.5.sp, lineHeight = 17.sp)
                }
            }

            // 3. Smart App Guard (Blocklist <-> Allowlist)
            SectionTitle("Smart App Guard (Auto-Pause / Resume)")
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("Guard Enabled", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (guard.mode == GuardMode.BLOCKLIST)
                                "Blocklist: Protected apps (${guard.protectedPackages.size}) par auto-pause, exit par resume."
                            else
                                "Allowlist: Sirf selected apps (${guard.allowedPackages.size}) par chalega.",
                            color = c.textSub, fontSize = 12.sp, lineHeight = 16.sp,
                        )
                    }
                    Switch(
                        checked = guard.enabled,
                        onCheckedChange = { AppGuard.shared.setEnabled(it) },
                        colors = SwitchDefaults.colors(checkedThumbColor = c.onPrimary, checkedTrackColor = c.accent),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SegmentChip(
                        label = "Blocklist",
                        selected = guard.mode == GuardMode.BLOCKLIST,
                        modifier = Modifier.weight(1f),
                        onClick = { AppGuard.shared.setMode(GuardMode.BLOCKLIST) },
                    )
                    SegmentChip(
                        label = "Allowlist",
                        selected = guard.mode == GuardMode.ALLOWLIST,
                        modifier = Modifier.weight(1f),
                        onClick = { AppGuard.shared.setMode(GuardMode.ALLOWLIST) },
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPillButton("Load UPI/Bank Presets") {
                        AppGuard.shared.loadIndiaSafetyPresets()
                        Toast.makeText(context, "UPI, Banking & Password presets add ho gaye!", Toast.LENGTH_SHORT).show()
                    }
                    SmallPillButton(if (showAllApps) "Hide Apps" else "Pick Apps") {
                        showAllApps = !showAllApps
                    }
                }
                if (showAllApps) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.sunken)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        if (appQuery.isEmpty()) Text("App search karein...", color = c.textSub, fontSize = 13.sp)
                        BasicTextField(
                            value = appQuery,
                            onValueChange = { appQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(fontFamily = PuSans, fontSize = 13.sp, color = c.text),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val activeSet = if (guard.mode == GuardMode.BLOCKLIST) guard.protectedPackages else guard.allowedPackages
                    val filtered = installedApps.filter {
                        appQuery.isBlank() || it.label.contains(appQuery, true) || it.packageName.contains(appQuery, true)
                    }.take(40)
                    filtered.forEach { app ->
                        val checked = app.packageName in activeSet
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Switch) { AppGuard.shared.togglePackage(app.packageName) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(app.label, color = c.text, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(app.packageName, color = c.textSub, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                if (checked) (if (guard.mode == GuardMode.BLOCKLIST) "🔒 Paused" else "✅ Allowed") else "—",
                                color = if (checked) c.accentText else c.textSub,
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // 4. Health & Background Stability (Vivo/iQOO/Motorola/Pixel)
            SectionTitle("Background Stability & Health Check")
            CardBox {
                ActionRow(
                    title = if (accessibilityOn) "Accessibility ✅ ON" else "Accessibility ❌ Turn ON",
                    sub = "Android 13+: agar switch grey ho, App Info -> ⋮ -> Allow restricted settings.",
                    onClick = { VeloHealth.openAccessibilitySettings(context) },
                )
                DividerLine()
                ActionRow(
                    title = if (batteryOk) "Battery Unrestricted ✅" else "Battery Optimization Off Karein",
                    sub = "Background mein app kill hone se bachata hai.",
                    onClick = { VeloHealth.openBatteryOptimization(context) },
                )
                DividerLine()
                ActionRow(
                    title = if (VeloHealth.isVivoOrIqoo()) "Vivo / iQOO Autostart & Power" else "App Info & Restricted Settings",
                    sub = "Vivo/iQOO par Autostart + High Background Power ON rakhein & Recents mein Lock karein.",
                    onClick = {
                        if (VeloHealth.isVivoOrIqoo()) VeloHealth.openOemBackgroundSettings(context)
                        else VeloHealth.openAppDetails(context)
                    },
                )
                DividerLine()
                ActionRow(
                    title = "Shizuku Virtual Screen (Optional · Phase 3)",
                    sub = "Skip kar sakte hain! Normal background + Accessibility bina Shizuku chalta hai.",
                    onClick = { VeloHealth.openWirelessDebugging(context) },
                )
            }

            // 5. Local Crash Log
            SectionTitle("Local Crash & Diagnostic Log")
            CardBox {
                val preview = if (crashText.isBlank()) "Koi crash record nahi hua ✓" else crashText.take(600)
                Text(preview, color = if (crashText.isBlank()) c.success else c.textSub, fontSize = 11.5.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPillButton("Copy Log") {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("VeloAgent Crash Log", crashText.ifBlank { "No crashes recorded." }))
                        Toast.makeText(context, "Log copy ho gaya!", Toast.LENGTH_SHORT).show()
                    }
                    SmallPillButton("Clear") {
                        CrashGuard.clear()
                        crashText = ""
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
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
private fun CardBox(content: @Composable () -> Unit) {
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
private fun DividerLine() {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(pu.lineSoft))
}

@Composable
private fun ActionRow(title: String, sub: String, accent: Boolean = false, onClick: () -> Unit) {
    val c = pu
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (accent) c.accentText else c.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = c.textSub, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", color = c.textSub, fontSize = 20.sp)
    }
}

@Composable
private fun SegmentChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (selected) c.accentSoft else c.sunken)
            .border(1.dp, if (selected) c.accentBorder else c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 9.dp, horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) c.accentText else c.textSub,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SmallPillButton(label: String, onClick: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .clip(shape)
            .background(c.chip)
            .border(1.dp, c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(label, color = c.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
