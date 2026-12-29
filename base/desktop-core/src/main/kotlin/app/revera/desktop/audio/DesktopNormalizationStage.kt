/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow

/**
 * Loudness normalization stage computing linear gain from track ReplayGain and target LUFS
 * (referenced to -14 LUFS, safely clamped to [-12 dB, +9 dB]) with a smooth -0.1 dBFS peak limiter.
 */
class DesktopNormalizationStage {
    private var sampleRate = 0
    private var channels = 0
    private var enabled = false
    private var targetGainDb = 0f
    private var targetLinearGain = 1f
    private var currentLinearGain = 1f
    private var limiterGain = 1f
    private var limiterRelease = 0f
    private var gainAlpha = 0.05f

    val isActive: Boolean
        get() = enabled

    val appliedGainDb: Float
        get() = if (enabled) targetGainDb else 0f

    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount < 1) return
        val changed = sampleRate != sampleRateHz || channels != channelCount
        sampleRate = sampleRateHz
        channels = channelCount
        limiterRelease = 1f - exp(-1f / (LIMITER_RELEASE_SEC * sampleRate))
        gainAlpha = 1f - exp(-1f / (GAIN_GLIDE_SEC * sampleRate))
        if (changed) {
            flush()
        }
    }

    fun update(enabled: Boolean, replayGainDb: Double?, targetLufs: Float) {
        this.enabled = enabled
        val gainDb = computeGainDb(enabled, replayGainDb, targetLufs)
        targetGainDb = gainDb
        targetLinearGain = 10.0.pow(gainDb / 20.0).toFloat()
        if (sampleRate == 0) {
            currentLinearGain = targetLinearGain
        }
    }

    fun flush() {
        currentLinearGain = if (enabled) targetLinearGain else 1f
        limiterGain = 1f
    }

    fun reset() {
        sampleRate = 0
        channels = 0
        currentLinearGain = 1f
        limiterGain = 1f
        limiterRelease = 0f
    }

    /**
     * Processes [frames] interleaved float frames in-place.
     * Returns false when normalization is disabled (zero-copy bypass).
     */
    fun processInPlace(samples: FloatArray, frames: Int): Boolean {
        if (!enabled || frames <= 0 || sampleRate <= 0 || channels < 1) return false
        val ch = channels
        val availableFrames = min(frames, samples.size / ch)
        if (availableFrames <= 0) return false

        val goalGain = targetLinearGain
        val alpha = gainAlpha
        val rel = limiterRelease
        var gain = currentLinearGain
        var lim = limiterGain
        val steadyGain = abs(goalGain - gain) < 1e-6f
        if (steadyGain) {
            gain = goalGain
        }

        if (ch == 2) {
            var idx = 0
            val endIdx = availableFrames shl 1
            while (idx < endIdx) {
                if (!steadyGain) {
                    gain += (goalGain - gain) * alpha
                }
                val rawL = samples[idx]
                val rawR = samples[idx + 1]
                val sL = (if (rawL.isFinite()) rawL else 0f) * gain
                val sR = (if (rawR.isFinite()) rawR else 0f) * gain
                val aL = abs(sL)
                val aR = abs(sR)
                val peak = if (aL >= aR) aL else aR
                lim += (1f - lim) * rel
                if (peak * lim > CEILING) {
                    lim = CEILING / peak
                }
                samples[idx] = clampCeiling(sL * lim)
                samples[idx + 1] = clampCeiling(sR * lim)
                idx += 2
            }
        } else {
            for (f in 0 until availableFrames) {
                if (!steadyGain) {
                    gain += (goalGain - gain) * alpha
                }
                val base = f * ch
                var peak = 0f
                for (c in 0 until ch) {
                    val raw = samples[base + c]
                    val scaled = (if (raw.isFinite()) raw else 0f) * gain
                    samples[base + c] = scaled
                    val a = abs(scaled)
                    if (a > peak) peak = a
                }
                lim += (1f - lim) * rel
                if (peak * lim > CEILING) {
                    lim = CEILING / peak
                }
                for (c in 0 until ch) {
                    samples[base + c] = clampCeiling(samples[base + c] * lim)
                }
            }
        }
        currentLinearGain = gain
        limiterGain = lim
        return true
    }

    private fun clampCeiling(v: Float): Float =
        if (v > CEILING) CEILING else if (v < -CEILING) -CEILING else v

    companion object {
        const val REFERENCE_LUFS: Float = -14.0f
        const val MIN_GAIN_DB: Float = -12.0f
        const val MAX_GAIN_DB: Float = 9.0f
        const val CEILING: Float = 0.9886f
        private const val LIMITER_RELEASE_SEC: Float = 0.2f
        private const val GAIN_GLIDE_SEC: Float = 0.02f

        fun computeGainDb(enabled: Boolean, replayGainDb: Double?, targetLufs: Float): Float {
            if (!enabled) return 0f
            val rg = (replayGainDb ?: 0.0).toFloat()
            val lufsOffset = targetLufs - REFERENCE_LUFS
            val raw = rg + lufsOffset
            return if (raw.isFinite()) raw.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB) else 0f
        }
    }
}
