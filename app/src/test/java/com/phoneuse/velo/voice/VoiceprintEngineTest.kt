package com.phoneuse.velo.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceprintEngineTest {

    /** Generates a synthetic multi-harmonic voice-like waveform at fundamental [f0] Hz. */
    private fun synthVoice(f0: Double, durationMs: Int = 900, amp: Double = 0.45): ShortArray {
        val sr = VoiceprintEngine.SAMPLE_RATE
        val n = (sr * durationMs) / 1000
        return ShortArray(n) { i ->
            val t = i.toDouble() / sr
            val env = 0.7 + 0.3 * sin(2.0 * PI * 3.0 * t)
            val wave = 0.50 * sin(2.0 * PI * f0 * t) +
                0.30 * sin(2.0 * PI * (f0 * 2.0) * t) +
                0.15 * sin(2.0 * PI * (f0 * 3.0) * t) +
                0.05 * sin(2.0 * PI * (f0 * 4.0) * t)
            (wave * env * amp * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    @Test
    fun sameSpeaker_verifiesAsMatched() {
        val s1 = VoiceprintEngine.extract(synthVoice(135.0, 900, 0.45))!!.first
        val s2 = VoiceprintEngine.extract(synthVoice(137.0, 900, 0.42))!!.first
        val profile = VoiceprintEngine.enroll(listOf(s1, s2))
        assertNotNull(profile)

        val res = VoiceprintEngine.verify(synthVoice(136.0, 900, 0.40), profile, VoiceStrictness.MEDIUM)
        assertTrue("Expected owner voice to match, got score=${res.score}", res.matched)
        assertTrue(res.score >= VoiceStrictness.MEDIUM.threshold)
    }

    @Test
    fun differentSpeaker_isDenied() {
        val owner1 = VoiceprintEngine.extract(synthVoice(125.0, 900, 0.45))!!.first
        val owner2 = VoiceprintEngine.extract(synthVoice(126.0, 900, 0.42))!!.first
        val profile = VoiceprintEngine.enroll(listOf(owner1, owner2))!!

        // Distinctly different voice pitch/harmonics (e.g., another person speaking).
        val other = synthVoice(320.0, 900, 0.45)
        val res = VoiceprintEngine.verify(other, profile, VoiceStrictness.MEDIUM)
        assertFalse("Expected different speaker to be denied, got score=${res.score}", res.matched)
    }

    @Test
    fun silenceOnly_returnsNullWithoutCrash() {
        val silence = ShortArray(VoiceprintEngine.SAMPLE_RATE) { 0 }
        assertNull(VoiceprintEngine.extract(silence))
    }

    @Test
    fun customWakeWord_matchesCaseInsensitiveAndExtractsCommand() {
        val m1 = WakeWordStore.matchesWakeWord("Hey Velo, YouTube kholo!", "Hey Velo")
        assertTrue(m1.matched)
        assertEquals("youtube kholo", m1.command)

        val m2 = WakeWordStore.matchesWakeWord("suno velo alarm lagao", "Suno Velo")
        assertTrue(m2.matched)
        assertEquals("alarm lagao", m2.command)

        val miss = WakeWordStore.matchesWakeWord("development is fun", "Velo")
        assertFalse(miss.matched)
    }
}
