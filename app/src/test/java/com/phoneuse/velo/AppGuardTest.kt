package com.phoneuse.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppGuardTest {
    @Test
    fun blocklist_pausesOnProtectedApp_andResumesOnExit() {
        val guard = AppGuard(ownPackage = "com.veloagent.app")
        // Enter PhonePe (pre-loaded UPI preset)
        guard.onForegroundAppChanged("com.phonepe.app", "PhonePe")
        assertTrue(guard.state.value.isPausedForApp)
        assertTrue(guard.shouldBlock())
        assertEquals("PhonePe", guard.pausedLabel())

        // Exit PhonePe to YouTube -> automatically resumes normal mode
        guard.onForegroundAppChanged("com.google.android.youtube", "YouTube")
        assertFalse(guard.state.value.isPausedForApp)
        assertFalse(guard.shouldBlock())
        assertNull(guard.pausedLabel())
    }

    @Test
    fun allowlist_onlyAllowsSelectedApps() {
        val guard = AppGuard(ownPackage = "com.veloagent.app")
        guard.setMode(GuardMode.ALLOWLIST)
        guard.togglePackage("com.google.android.youtube")

        guard.onForegroundAppChanged("com.whatsapp", "WhatsApp")
        assertTrue(guard.shouldBlock())
        assertTrue(guard.state.value.isPausedForApp)

        guard.onForegroundAppChanged("com.google.android.youtube", "YouTube")
        assertFalse(guard.shouldBlock())
        assertFalse(guard.state.value.isPausedForApp)
    }

    @Test
    fun transientKeyboardAndOwnApp_doNotOverrideProtectedState() {
        val guard = AppGuard(ownPackage = "com.veloagent.app")
        guard.onForegroundAppChanged("net.one97.paytm", "Paytm")
        assertTrue(guard.shouldBlock())

        // Opening keyboard or own overlay while inside Paytm must keep Paytm protected
        guard.onForegroundAppChanged("com.google.android.inputmethod.latin")
        guard.onForegroundAppChanged("com.veloagent.app")
        assertTrue(guard.shouldBlock())
        assertEquals("Paytm", guard.pausedLabel())
    }

    @Test
    fun disablingGuard_allowsAllApps() {
        val guard = AppGuard(ownPackage = "com.veloagent.app")
        guard.onForegroundAppChanged("com.phonepe.app", "PhonePe")
        assertTrue(guard.shouldBlock())

        guard.setEnabled(false)
        assertFalse(guard.shouldBlock())
        assertFalse(guard.state.value.isPausedForApp)
    }
}
