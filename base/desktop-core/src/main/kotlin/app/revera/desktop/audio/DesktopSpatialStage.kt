/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Mid/Side stereo widening stage (width 1.1..2.5) with loudness makeup gain,
 * smooth width glide, -0.1 dBFS peak limiter, and exact bypass on mono or width <= 1.001.
 */
class DesktopSpatialStage {
    private var sampleRate = 0
    private var channels = 0
    private var targetWidth = 1f
    private var currentWidth = 1f
    private var cachedWidth = 1f
    private var cachedGain = 1f
    private var limiterGain = 1f
    private var release = 0f

    val isActive: Boolean
        get() = channels == 2 &&
            (targetWidth > 1f + SETTLED || abs(currentWidth - 1f) >= SETTLED || limiterGain <= 1f - SETTLED)

    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount < 1) return
        val changed = sampleRate != sampleRateHz || channels != channelCount
        sampleRate = sampleRateHz
        channels = channelCount
        release = 1f - exp(-1f / (0.2f * sampleRate))
        if (changed) {
            flush()
        }
    }

    fun update(enabled: Boolean, width: Float) {
        val next = if (enabled && width > 1f + SETTLED) {
            width.coerceIn(MIN_WIDTH, MAX_WIDTH)
        } else {
            1f
        }
        targetWidth = next
        if (sampleRate == 0) {
            currentWidth = next
        }
    }

    fun flush() {
        currentWidth = targetWidth
        cachedWidth = currentWidth
        cachedGain = makeup(currentWidth)
        limiterGain = 1f
    }

    fun reset() {
        sampleRate = 0
        channels = 0
        currentWidth = 1f
        cachedWidth = 1f
        cachedGain = 1f
        limiterGain = 1f
        release = 0f
    }

    /**
     * Processes [frames] interleaved stereo float frames in-place.
     * Returns false when bypassed (mono/multichannel or inactive width) without altering samples.
     */
    fun processInPlace(samples: FloatArray, frames: Int): Boolean {
        if (frames <= 0 || sampleRate <= 0 || channels != 2) return false
        val target = targetWidth
        if (target == 1f && abs(currentWidth - 1f) < SETTLED && limiterGain > 1f - SETTLED) {
            currentWidth = 1f
            limiterGain = 1f
            return false
        }

        val availableFrames = min(frames, samples.size / 2)
        if (availableFrames <= 0) return false

        var frameOffset = 0
        var left = availableFrames
        while (left > 0) {
            val gliding = currentWidth != target || currentWidth == 1f
            val block = if (gliding) min(left, GLIDE_FRAMES) else left
            if (currentWidth != target) {
                currentWidth += (target - currentWidth) * GLIDE_RATE
                if (abs(target - currentWidth) < SETTLED) {
                    currentWidth = target
                }
            }
            val unwinding = currentWidth == 1f
            if (unwinding) {
                limiterGain += (1f - limiterGain) * GLIDE_RATE
            }
            if (currentWidth != cachedWidth) {
                cachedWidth = currentWidth
                cachedGain = makeup(currentWidth)
            }
            val gain = cachedGain
            val cSame = 0.5f * (1f + currentWidth) * gain
            val cCross = 0.5f * (1f - currentWidth) * gain
            var lim = limiterGain
            val rel = release

            var idx = frameOffset shl 1
            val endIdx = (frameOffset + block) shl 1
            while (idx < endIdx) {
                val rawL = samples[idx]
                val rawR = samples[idx + 1]
                val l = if (rawL.isFinite()) rawL else 0f
                val r = if (rawR.isFinite()) rawR else 0f
                val outL = l * cSame + r * cCross
                val outR = r * cSame + l * cCross
                if (!unwinding) {
                    val aL = abs(outL)
                    val aR = abs(outR)
                    val peak = if (aL >= aR) aL else aR
                    lim += (1f - lim) * rel
                    if (peak * lim > CEILING) {
                        lim = CEILING / peak
                    }
                }
                samples[idx] = outL * lim
                samples[idx + 1] = outR * lim
                idx += 2
            }
            limiterGain = lim
            frameOffset += block
            left -= block
        }
        return true
    }

    companion object {
        const val MIN_WIDTH: Float = 1.1f
        const val MAX_WIDTH: Float = 2.5f
        const val DEFAULT_WIDTH: Float = 1.6f
        private const val GLIDE_FRAMES: Int = 64
        private const val GLIDE_RATE: Float = 0.08f
        private const val SETTLED: Float = 0.001f
        private const val CEILING: Float = 0.9886f

        fun makeup(width: Float): Float = 1f / (1f + (width - 1f) * 0.25f)
    }
}
