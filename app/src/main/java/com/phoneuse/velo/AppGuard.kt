package com.phoneuse.velo

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Dual-mode Smart App Guard:
 * - [BLOCKLIST]: VeloAgent works everywhere EXCEPT protected apps (auto-pauses when entering them, auto-resumes on exit).
 * - [ALLOWLIST]: VeloAgent works ONLY inside allowed apps (auto-pauses everywhere else, auto-resumes on entering an allowed app).
 */
enum class GuardMode { BLOCKLIST, ALLOWLIST }

data class ProtectedPreset(val packageName: String, val label: String, val category: String)

data class GuardSnapshot(
    val enabled: Boolean = true,
    val mode: GuardMode = GuardMode.BLOCKLIST,
    val protectedPackages: Set<String> = emptySet(),
    val allowedPackages: Set<String> = emptySet(),
    val activePackage: String? = null,
    val activeLabel: String? = null,
    val isPausedForApp: Boolean = false,
)

/**
 * Pure, thread-safe Smart App Guard engine.
 * Designed so every Accessibility read, screenshot, and gesture can double-check [shouldBlock]
 * right before executing — guaranteeing VeloAgent never touches a protected app.
 */
class AppGuard(
    private val ownPackage: String = "com.veloagent.app",
) {
    private val _state = MutableStateFlow(
        GuardSnapshot(
            enabled = true,
            mode = GuardMode.BLOCKLIST,
            protectedPackages = DEFAULT_PROTECTED_PACKAGES,
        )
    )
    val state: StateFlow<GuardSnapshot> = _state.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null

    fun attach(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp
        val enabled = sp.getBoolean(KEY_ENABLED, true)
        val mode = sp.getString(KEY_MODE, GuardMode.BLOCKLIST.name)
            ?.let { raw -> GuardMode.entries.firstOrNull { it.name == raw } }
            ?: GuardMode.BLOCKLIST
        val protectedSet = if (sp.contains(KEY_PROTECTED)) {
            sp.getStringSet(KEY_PROTECTED, emptySet())?.toSet().orEmpty()
        } else {
            DEFAULT_PROTECTED_PACKAGES
        }
        val allowedSet = sp.getStringSet(KEY_ALLOWED, emptySet())?.toSet().orEmpty()
        update {
            it.copy(
                enabled = enabled,
                mode = mode,
                protectedPackages = protectedSet,
                allowedPackages = allowedSet,
            )
        }
    }

    fun setEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
        update { it.copy(enabled = enabled) }
    }

    fun setMode(mode: GuardMode) {
        prefs?.edit()?.putString(KEY_MODE, mode.name)?.apply()
        update { it.copy(mode = mode) }
    }

    fun togglePackage(packageName: String) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || isOwnApp(pkg)) return
        update { cur ->
            when (cur.mode) {
                GuardMode.BLOCKLIST -> {
                    val next = if (pkg in cur.protectedPackages) cur.protectedPackages - pkg else cur.protectedPackages + pkg
                    prefs?.edit()?.putStringSet(KEY_PROTECTED, next)?.apply()
                    cur.copy(protectedPackages = next)
                }
                GuardMode.ALLOWLIST -> {
                    val next = if (pkg in cur.allowedPackages) cur.allowedPackages - pkg else cur.allowedPackages + pkg
                    prefs?.edit()?.putStringSet(KEY_ALLOWED, next)?.apply()
                    cur.copy(allowedPackages = next)
                }
            }
        }
    }

    fun loadIndiaSafetyPresets() {
        update { cur ->
            val next = cur.protectedPackages + DEFAULT_PROTECTED_PACKAGES
            prefs?.edit()?.putStringSet(KEY_PROTECTED, next)?.apply()
            cur.copy(protectedPackages = next)
        }
    }

    fun clearActiveList() {
        update { cur ->
            when (cur.mode) {
                GuardMode.BLOCKLIST -> {
                    prefs?.edit()?.putStringSet(KEY_PROTECTED, emptySet())?.apply()
                    cur.copy(protectedPackages = emptySet())
                }
                GuardMode.ALLOWLIST -> {
                    prefs?.edit()?.putStringSet(KEY_ALLOWED, emptySet())?.apply()
                    cur.copy(allowedPackages = emptySet())
                }
            }
        }
    }

    /**
     * Called on every foreground window change (TYPE_WINDOW_STATE_CHANGED).
     * Automatically pauses when entering a protected/disallowed app and resumes immediately on exit.
     */
    fun onForegroundAppChanged(packageName: String?, label: String? = null) {
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        // Ignore our own overlay/app UI or soft keyboard transient switches.
        if (isTransientWindow(pkg)) return
        update { cur ->
            cur.copy(
                activePackage = pkg,
                activeLabel = label?.takeIf { it.isNotBlank() } ?: knownLabel(pkg) ?: pkg.substringAfterLast('.'),
            )
        }
    }

    /**
     * Double-lock check called right before EVERY read, screenshot, tap, swipe, or text input.
     * Pass [overridePackage] if the caller already resolved the live window package.
     */
    fun shouldBlock(overridePackage: String? = null): Boolean {
        val cur = _state.value
        val pkg = overridePackage?.trim()?.takeIf { it.isNotEmpty() } ?: cur.activePackage
        return evaluate(cur, pkg)
    }

    fun pausedLabel(): String? {
        val cur = _state.value
        if (!cur.isPausedForApp) return null
        return cur.activeLabel ?: cur.activePackage?.substringAfterLast('.') ?: "Protected app"
    }

    internal fun evaluate(snapshot: GuardSnapshot, pkg: String?): Boolean {
        if (!snapshot.enabled || pkg.isNullOrBlank()) return false
        if (isOwnApp(pkg) || isSystemNeutral(pkg)) return false
        return when (snapshot.mode) {
            GuardMode.BLOCKLIST -> pkg in snapshot.protectedPackages
            GuardMode.ALLOWLIST -> snapshot.allowedPackages.isNotEmpty() && pkg !in snapshot.allowedPackages
        }
    }

    private fun isOwnApp(pkg: String): Boolean =
        pkg == ownPackage || pkg == "$ownPackage.dev" || pkg == "com.phoneuse" || pkg == "com.phoneuse.skydive"

    private fun isTransientWindow(pkg: String): Boolean =
        isOwnApp(pkg) || pkg == "com.android.systemui" || pkg.contains("inputmethod") || pkg.contains("gboard")

    private fun isSystemNeutral(pkg: String): Boolean =
        pkg == "com.android.systemui" || pkg.endsWith(".launcher") || pkg == "com.google.android.apps.nexuslauncher"

    private fun update(transform: (GuardSnapshot) -> GuardSnapshot) {
        synchronized(this) {
            val next = transform(_state.value)
            val paused = evaluate(next, next.activePackage)
            _state.value = next.copy(isPausedForApp = paused)
        }
    }

    companion object {
        private const val PREFS_NAME = "velo_app_guard"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_MODE = "mode"
        private const val KEY_PROTECTED = "protected_pkgs"
        private const val KEY_ALLOWED = "allowed_pkgs"

        /** Pre-loaded UPI, Indian banking, and password-manager presets (Blocklist default). */
        val PRESETS: List<ProtectedPreset> = listOf(
            ProtectedPreset("com.phonepe.app", "PhonePe", "UPI"),
            ProtectedPreset("com.google.android.apps.nbu.paisa.user", "Google Pay", "UPI"),
            ProtectedPreset("net.one97.paytm", "Paytm", "UPI"),
            ProtectedPreset("in.org.npci.upiapp", "BHIM UPI", "UPI"),
            ProtectedPreset("com.dreamplug.androidapp", "CRED", "UPI"),
            ProtectedPreset("com.sbi.lotusintouch", "YONO SBI", "Banking"),
            ProtectedPreset("com.snapwork.hdfc", "HDFC Bank", "Banking"),
            ProtectedPreset("com.csam.icici.bank.imobile", "iMobile ICICI", "Banking"),
            ProtectedPreset("com.axis.mobile", "Axis Mobile", "Banking"),
            ProtectedPreset("com.msf.kbank.mobile", "Kotak Bank", "Banking"),
            ProtectedPreset("com.x8bit.bitwarden", "Bitwarden", "Passwords"),
            ProtectedPreset("com.onepassword.android", "1Password", "Passwords"),
            ProtectedPreset("com.kunzisoft.keepass.free", "KeePassDX", "Passwords"),
        )

        val DEFAULT_PROTECTED_PACKAGES: Set<String> = PRESETS.map { it.packageName }.toSet()

        val shared: AppGuard by lazy { AppGuard() }

        fun knownLabel(pkg: String): String? = PRESETS.firstOrNull { it.packageName == pkg }?.label
    }
}
