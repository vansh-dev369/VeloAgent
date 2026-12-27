package com.phoneuse.velo.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Owner Voice Verification strictness thresholds (cosine similarity on 32-dim MFCC+spectral voiceprint).
 * - LOW: relaxed (faster, noisy places)
 * - MEDIUM: balanced default (accepts owner, denies other voices)
 * - HIGH: strict (tight match; may ask to repeat in loud environments)
 */
enum class VoiceStrictness(val threshold: Float, val label: String) {
    LOW(0.72f, "Low"),
    MEDIUM(0.82f, "Medium"),
    HIGH(0.90f, "High"),
}

data class VerifyResult(
    val matched: Boolean,
    val score: Float,
    val threshold: Float,
    val speechMs: Int,
    val reason: String,
)

/**
 * Lightweight, 0 MB, pure-Kotlin on-device speaker verification engine.
 * Extracts a 32-dimensional L2-normalized voiceprint from 16 kHz mono PCM:
 * - Pre-emphasis (0.97)
 * - Energy-based Voice Activity Detection (skips silence frames)
 * - Hamming window + 512-pt Radix-2 FFT
 * - 24 Mel filterbank log energies -> 13 MFCCs (DCT-II)
 * - Mean + StdDev of 13 MFCCs (26 dims)
 * - Mean + StdDev of ZCR, Spectral Centroid, Spectral Rolloff (6 dims)
 *
 * Security note: designed for everyday owner-vs-other-speaker gating with zero model downloads.
 * Keep Smart App Guard and payment/password confirmations enabled for high-risk actions.
 */
object VoiceprintEngine {
    const val SAMPLE_RATE = 16_000
    private const val FRAME_SIZE = 400 // 25 ms at 16 kHz
    private const val HOP_SIZE = 160   // 10 ms at 16 kHz
    private const val FFT_SIZE = 512
    private const val NUM_MELS = 24
    private const val NUM_MFCC = 13
    const val EMBEDDING_DIM = NUM_MFCC * 2 + 6 // 32
    private const val MIN_ACTIVE_FRAMES = 8    // ~80 ms of voiced/active speech
    private const val SILENCE_RMS = 0.008f

    private val hamming = FloatArray(FRAME_SIZE) { i ->
        (0.54 - 0.46 * cos(2.0 * PI * i / (FRAME_SIZE - 1))).toFloat()
    }

    private val melFilters: Array<FloatArray> by lazy { buildMelFilterbank() }

    /**
     * Builds a normalized voiceprint embedding from 16 kHz mono PCM.
     * Returns null if there isn't enough active speech (e.g., silence or too short).
     */
    fun extract(pcm: ShortArray): Pair<FloatArray, Int>? {
        if (pcm.size < FRAME_SIZE * 2) return null

        // Convert to float [-1, 1] and apply pre-emphasis.
        val sig = FloatArray(pcm.size)
        var prev = 0f
        for (i in pcm.indices) {
            val cur = pcm[i] / 32768f
            sig[i] = cur - 0.97f * prev
            prev = cur
        }

        // First pass: measure frame RMS to apply adaptive energy VAD.
        val frameCount = (sig.size - FRAME_SIZE) / HOP_SIZE + 1
        val rmsList = FloatArray(frameCount)
        var maxRms = 0f
        for (f in 0 until frameCount) {
            val start = f * HOP_SIZE
            var sumSq = 0.0
            for (i in 0 until FRAME_SIZE) {
                val v = sig[start + i]
                sumSq += v * v
            }
            val rms = sqrt(sumSq / FRAME_SIZE).toFloat()
            rmsList[f] = rms
            if (rms > maxRms) maxRms = rms
        }
        val gate = maxOf(SILENCE_RMS, maxRms * 0.15f)

        // Collect per-frame features for active frames only.
        val mfccSums = DoubleArray(NUM_MFCC)
        val mfccSqSums = DoubleArray(NUM_MFCC)
        var zcrSum = 0.0
        var zcrSq = 0.0
        var centSum = 0.0
        var centSq = 0.0
        var rollSum = 0.0
        var rollSq = 0.0
        var active = 0

        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val power = FloatArray(FFT_SIZE / 2 + 1)
        val melEnergies = FloatArray(NUM_MELS)

        for (f in 0 until frameCount) {
            if (rmsList[f] < gate) continue
            val start = f * HOP_SIZE

            // Zero-crossing rate on this frame.
            var zc = 0
            for (i in 1 until FRAME_SIZE) {
                val a = sig[start + i - 1]
                val b = sig[start + i]
                if ((a >= 0f && b < 0f) || (a < 0f && b >= 0f)) zc++
            }
            val zcr = zc.toDouble() / FRAME_SIZE

            // Windowed FFT.
            real.fill(0f)
            imag.fill(0f)
            for (i in 0 until FRAME_SIZE) real[i] = sig[start + i] * hamming[i]
            fft(real, imag)

            var totalPow = 0.0
            var weightedFreq = 0.0
            for (k in 0..FFT_SIZE / 2) {
                val p = (real[k] * real[k] + imag[k] * imag[k])
                power[k] = p
                totalPow += p
                weightedFreq += k * p
            }
            val cent = if (totalPow > 1e-12) (weightedFreq / totalPow) / (FFT_SIZE / 2.0) else 0.0

            // Spectral rolloff (85% cumulative energy bin normalized to [0, 1]).
            val rollTarget = totalPow * 0.85
            var cum = 0.0
            var rollBin = FFT_SIZE / 2
            for (k in 0..FFT_SIZE / 2) {
                cum += power[k]
                if (cum >= rollTarget) {
                    rollBin = k
                    break
                }
            }
            val roll = rollBin.toDouble() / (FFT_SIZE / 2.0)

            // Mel filterbank log energies.
            for (m in 0 until NUM_MELS) {
                val filt = melFilters[m]
                var e = 0.0
                for (k in filt.indices) {
                    val w = filt[k]
                    if (w > 0f) e += power[k] * w
                }
                melEnergies[m] = ln(e + 1e-10).toFloat()
            }

            // DCT-II -> 13 MFCCs (skip c0 energy dominance by keeping c1..c13).
            for (c in 0 until NUM_MFCC) {
                val idx = c + 1
                var s = 0.0
                for (m in 0 until NUM_MELS) {
                    s += melEnergies[m] * cos(PI * idx * (m + 0.5) / NUM_MELS)
                }
                mfccSums[c] += s
                mfccSqSums[c] += s * s
            }
            zcrSum += zcr; zcrSq += zcr * zcr
            centSum += cent; centSq += cent * cent
            rollSum += roll; rollSq += roll * roll
            active++
        }

        if (active < MIN_ACTIVE_FRAMES) return null

        val out = FloatArray(EMBEDDING_DIM)
        val n = active.toDouble()
        for (c in 0 until NUM_MFCC) {
            val mean = mfccSums[c] / n
            val variance = (mfccSqSums[c] / n - mean * mean).coerceAtLeast(0.0)
            out[c] = mean.toFloat()
            out[NUM_MFCC + c] = sqrt(variance).toFloat()
        }
        val base = NUM_MFCC * 2
        val zMean = zcrSum / n
        val zStd = sqrt((zcrSq / n - zMean * zMean).coerceAtLeast(0.0))
        val cMean = centSum / n
        val cStd = sqrt((centSq / n - cMean * cMean).coerceAtLeast(0.0))
        val rMean = rollSum / n
        val rStd = sqrt((rollSq / n - rMean * rMean).coerceAtLeast(0.0))
        // Scale auxiliary spectral features to stay comparable with MFCC range.
        out[base] = (zMean * 10.0).toFloat()
        out[base + 1] = (zStd * 10.0).toFloat()
        out[base + 2] = (cMean * 10.0).toFloat()
        out[base + 3] = (cStd * 10.0).toFloat()
        out[base + 4] = (rMean * 10.0).toFloat()
        out[base + 5] = (rStd * 10.0).toFloat()

        val speechMs = (active * HOP_SIZE * 1000) / SAMPLE_RATE
        return normalize(out) to speechMs
    }

    /** Averages multiple enrolled speaker embeddings into a single L2-normalized owner profile. */
    fun enroll(embeddings: List<FloatArray>): FloatArray? {
        if (embeddings.isEmpty()) return null
        val avg = FloatArray(EMBEDDING_DIM)
        var used = 0
        for (emb in embeddings) {
            if (emb.size != EMBEDDING_DIM) continue
            for (i in 0 until EMBEDDING_DIM) avg[i] += emb[i]
            used++
        }
        if (used == 0) return null
        for (i in 0 until EMBEDDING_DIM) avg[i] /= used.toFloat()
        return normalize(avg)
    }

    fun verify(
        candidatePcm: ShortArray,
        ownerProfile: FloatArray?,
        strictness: VoiceStrictness = VoiceStrictness.MEDIUM,
    ): VerifyResult {
        if (ownerProfile == null || ownerProfile.size != EMBEDDING_DIM) {
            return VerifyResult(false, 0f, strictness.threshold, 0, "Owner voice enroll nahi hui hai")
        }
        val extracted = extract(candidatePcm)
            ?: return VerifyResult(false, 0f, strictness.threshold, 0, "Clear voice nahi mili")
        val (candidate, speechMs) = extracted
        val score = cosineSimilarity(candidate, ownerProfile)
        val matched = score.isFinite() && score >= strictness.threshold
        val reason = if (matched) "Owner voice verified" else "Voice match nahi hui — command denied"
        return VerifyResult(matched, score.coerceIn(-1f, 1f), strictness.threshold, speechMs, reason)
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom > 1e-12) (dot / denom).toFloat() else 0f
    }

    private fun normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += v * v
        val norm = sqrt(sumSq).toFloat()
        if (norm < 1e-9f) return vec
        return FloatArray(vec.size) { vec[it] / norm }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * kotlin.math.log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun buildMelFilterbank(): Array<FloatArray> {
        val bins = FFT_SIZE / 2 + 1
        val lowMel = hzToMel(80.0)
        val highMel = hzToMel(SAMPLE_RATE / 2.0 - 200.0)
        val melPoints = DoubleArray(NUM_MELS + 2) { i -> lowMel + (highMel - lowMel) * i / (NUM_MELS + 1) }
        val binIdx = IntArray(NUM_MELS + 2) { i ->
            val hz = melToHz(melPoints[i])
            ((FFT_SIZE + 1) * hz / SAMPLE_RATE).toInt().coerceIn(0, bins - 1)
        }
        return Array(NUM_MELS) { m ->
            val row = FloatArray(bins)
            val left = binIdx[m]
            val center = binIdx[m + 1]
            val right = binIdx[m + 2]
            if (center > left) {
                for (k in left until center) row[k] = (k - left).toFloat() / (center - left)
            }
            if (right > center) {
                for (k in center..right) row[k] = (right - k).toFloat() / (right - center)
            }
            row
        }
    }

    /** In-place iterative Cooley-Tukey Radix-2 FFT. */
    private fun fft(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenR = cos(ang).toFloat()
            val wLenI = kotlin.math.sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wR = 1f
                var wI = 0f
                val half = len / 2
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wR - imag[i + k + half] * wI
                    val vI = real[i + k + half] * wI + imag[i + k + half] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }
}
