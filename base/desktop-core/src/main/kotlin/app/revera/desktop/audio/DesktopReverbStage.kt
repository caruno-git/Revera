/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Stereo Freeverb stage (8 parallel lowpass-feedback comb filters + 4 series Schroeder allpass filters
 * per channel) with sample-rate scaled delay lines, block-hoisted register loops, zero-modulo index wrap,
 * clean denormal flushing, smooth parameter glide, -0.1 dBFS peak limiter, and full delay-line flush.
 */
class DesktopReverbStage {
    private class CombFilter(length: Int) {
        val buffer = FloatArray(length)
        var index = 0
        var store = 0f

        fun clear() {
            buffer.fill(0f)
            index = 0
            store = 0f
        }
    }

    private class AllpassFilter(length: Int) {
        val buffer = FloatArray(length)
        var index = 0

        fun clear() {
            buffer.fill(0f)
            index = 0
        }
    }

    private var sampleRate = 0
    private var channels = 0
    private var allocatedRate = 0
    private var allocatedChannels = 0
    private var buffersDirty = false
    private var maxDelayFrames = 0
    private var silentFrames = 0

    private var targetEnabled = false
    private var targetMix = 0f
    private var targetRoomSize = 0.42f
    private var targetDamping = 0.45f

    private var currentMix = 0f
    private var currentRoomSize = 0.42f
    private var currentDamping = 0.45f
    private var limiterGain = 1f
    private var limiterRelease = 0f

    private var combsL: Array<CombFilter> = emptyArray()
    private var combsR: Array<CombFilter> = emptyArray()
    private var allpassesL: Array<AllpassFilter> = emptyArray()
    private var allpassesR: Array<AllpassFilter> = emptyArray()

    private var scratchInL = FloatArray(0)
    private var scratchInR = FloatArray(0)
    private var scratchWetL = FloatArray(0)
    private var scratchWetR = FloatArray(0)

    private val isTargetActive: Boolean
        get() = targetEnabled && targetMix > SETTLED_MIX

    val isActive: Boolean
        get() = channels in 1..2 &&
            (isTargetActive || currentMix > SETTLED_MIX || limiterGain < 1f - SETTLED_MIX)

    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount !in 1..2) return
        val changed = sampleRate != sampleRateHz || channels != channelCount
        sampleRate = sampleRateHz
        channels = channelCount
        limiterRelease = 1f - exp(-1f / (LIMITER_RELEASE_SEC * sampleRate))
        if (changed) {
            flush()
        }
    }

    fun update(enabled: Boolean, mix: Float, roomSize: Float, damping: Float) {
        targetEnabled = enabled
        targetMix = if (enabled) mix.coerceIn(0f, 1f) else 0f
        targetRoomSize = roomSize.coerceIn(0f, 1f)
        targetDamping = damping.coerceIn(0f, 1f)
        if (sampleRate == 0) {
            currentMix = targetMix
            currentRoomSize = targetRoomSize
            currentDamping = targetDamping
        }
    }

    fun flush() {
        clearBuffers()
        limiterGain = 1f
        if (isTargetActive && sampleRate > 0 && channels in 1..2) {
            ensureBuffers()
            currentMix = targetMix
            currentRoomSize = targetRoomSize
            currentDamping = targetDamping
        } else {
            currentMix = 0f
            currentRoomSize = targetRoomSize
            currentDamping = targetDamping
        }
    }

    fun reset() {
        sampleRate = 0
        channels = 0
        allocatedRate = 0
        allocatedChannels = 0
        buffersDirty = false
        maxDelayFrames = 0
        silentFrames = 0
        currentMix = 0f
        currentRoomSize = 0.42f
        currentDamping = 0.45f
        limiterGain = 1f
        limiterRelease = 0f
        combsL = emptyArray()
        combsR = emptyArray()
        allpassesL = emptyArray()
        allpassesR = emptyArray()
        scratchInL = FloatArray(0)
        scratchInR = FloatArray(0)
        scratchWetL = FloatArray(0)
        scratchWetR = FloatArray(0)
    }

    /**
     * Processes [frames] interleaved float frames in-place.
     * Returns false when completely bypassed without touching input samples.
     */
    fun processInPlace(samples: FloatArray, frames: Int): Boolean {
        if (frames <= 0 || sampleRate <= 0 || channels !in 1..2) return false
        val activeTarget = isTargetActive
        if (!activeTarget && currentMix <= SETTLED_MIX && limiterGain >= 1f - SETTLED_MIX) {
            currentMix = 0f
            limiterGain = 1f
            clearBuffers()
            return false
        }
        ensureBuffers()

        val availableFrames = min(frames, samples.size / channels)
        if (availableFrames <= 0) return false

        val goalMix = if (activeTarget) targetMix else 0f
        val goalRoom = targetRoomSize
        val goalDamp = targetDamping
        val localCombsL = combsL
        val localCombsR = combsR
        val localAllpassesL = allpassesL
        val localAllpassesR = allpassesR
        val inBufL = scratchInL
        val inBufR = scratchInR
        val wetBufL = scratchWetL
        val wetBufR = scratchWetR
        val rel = limiterRelease
        var lim = limiterGain
        var frameOffset = 0
        var left = availableFrames

        while (left > 0) {
            if (!activeTarget && currentMix <= SETTLED_MIX && lim >= 1f - SETTLED_MIX) {
                currentMix = 0f
                lim = 1f
                clearBuffers()
                break
            }
            val gliding = currentMix != goalMix ||
                currentRoomSize != goalRoom ||
                currentDamping != goalDamp ||
                (!activeTarget && currentMix <= SETTLED_MIX)
            val block = min(left, if (gliding) GLIDE_FRAMES else BLOCK_FRAMES)

            if (gliding) {
                val glideAlpha = 1f - exp(-block / (GLIDE_TAU_SEC * sampleRate))
                currentMix = approach(currentMix, goalMix, glideAlpha)
                currentRoomSize = approach(currentRoomSize, goalRoom, glideAlpha)
                currentDamping = approach(currentDamping, goalDamp, glideAlpha)
                if (!activeTarget && currentMix <= SETTLED_MIX) {
                    currentMix = 0f
                    lim += (1f - lim) * glideAlpha
                    if (lim >= 1f - SETTLED_MIX) lim = 1f
                }
            }
            val unwinding = !activeTarget && currentMix == 0f

            val feedback = OFFSET_ROOM + currentRoomSize * SCALE_ROOM
            val damp1 = currentDamping * SCALE_DAMP
            val damp2 = 1f - damp1
            val angle = currentMix * HALF_PI
            val dry = cos(angle)
            val wet = sin(angle) * WET_GAIN

            if (channels == 2) {
                val wet1 = wet * WET_MAIN
                val wet2 = wet * WET_CROSS
                var inPeak = 0f
                for (f in 0 until block) {
                    val idx = (frameOffset + f) shl 1
                    val l = sanitizeInput(samples[idx])
                    val r = sanitizeInput(samples[idx + 1])
                    samples[idx] = l
                    samples[idx + 1] = r
                    val inL = (l * STEREO_MAIN_IN + r * STEREO_CROSS_IN) * INPUT_GAIN
                    val inR = (r * STEREO_MAIN_IN + l * STEREO_CROSS_IN) * INPUT_GAIN
                    inBufL[f] = inL
                    inBufR[f] = inR
                    val aL = abs(inL)
                    val aR = abs(inR)
                    if (aL > inPeak) inPeak = aL
                    if (aR > inPeak) inPeak = aR
                }

                if (!buffersDirty && inPeak == 0f) {
                    for (f in 0 until block) {
                        val idx = (frameOffset + f) shl 1
                        if (!unwinding) {
                            lim += (1f - lim) * rel
                        }
                        samples[idx] = 0f
                        samples[idx + 1] = 0f
                    }
                } else {
                    buffersDirty = true
                    val wetPeakL = processChannelBank(inBufL, wetBufL, localCombsL, localAllpassesL, block, feedback, damp1, damp2)
                    val wetPeakR = processChannelBank(inBufR, wetBufR, localCombsR, localAllpassesR, block, feedback, damp1, damp2)
                    val wetPeak = if (wetPeakL >= wetPeakR) wetPeakL else wetPeakR

                    for (f in 0 until block) {
                        val idx = (frameOffset + f) shl 1
                        val l = samples[idx]
                        val r = samples[idx + 1]
                        val wL = wetBufL[f]
                        val wR = wetBufR[f]
                        val outL = l * dry + wL * wet1 + wR * wet2
                        val outR = r * dry + wR * wet1 + wL * wet2
                        if (!unwinding) {
                            val aL = abs(outL)
                            val aR = abs(outR)
                            val peak = if (aL >= aR) aL else aR
                            lim += (1f - lim) * rel
                            if (peak * lim > CEILING) {
                                lim = CEILING / peak
                            }
                        }
                        samples[idx] = sanitizeOutput(outL * lim)
                        samples[idx + 1] = sanitizeOutput(outR * lim)
                    }
                    updateSilenceFlush(inPeak, wetPeak, block)
                }
            } else {
                var inPeak = 0f
                for (f in 0 until block) {
                    val idx = frameOffset + f
                    val m = sanitizeInput(samples[idx])
                    samples[idx] = m
                    val inM = m * INPUT_GAIN
                    inBufL[f] = inM
                    val aM = abs(inM)
                    if (aM > inPeak) inPeak = aM
                }

                if (!buffersDirty && inPeak == 0f) {
                    for (f in 0 until block) {
                        if (!unwinding) {
                            lim += (1f - lim) * rel
                        }
                        samples[frameOffset + f] = 0f
                    }
                } else {
                    buffersDirty = true
                    val wetPeak = processChannelBank(inBufL, wetBufL, localCombsL, localAllpassesL, block, feedback, damp1, damp2)
                    for (f in 0 until block) {
                        val idx = frameOffset + f
                        val m = samples[idx]
                        val outM = m * dry + wetBufL[f] * wet
                        if (!unwinding) {
                            val peak = abs(outM)
                            lim += (1f - lim) * rel
                            if (peak * lim > CEILING) {
                                lim = CEILING / peak
                            }
                        }
                        samples[idx] = sanitizeOutput(outM * lim)
                    }
                    updateSilenceFlush(inPeak, wetPeak, block)
                }
            }
            frameOffset += block
            left -= block
        }

        limiterGain = lim
        if (!activeTarget && currentMix <= SETTLED_MIX && limiterGain >= 1f - SETTLED_MIX) {
            currentMix = 0f
            limiterGain = 1f
            clearBuffers()
        }
        return true
    }

    private fun processChannelBank(
        inBuf: FloatArray,
        wetBuf: FloatArray,
        combs: Array<CombFilter>,
        allpasses: Array<AllpassFilter>,
        block: Int,
        feedback: Float,
        damp1: Float,
        damp2: Float,
    ): Float {
        for (i in 0 until COMB_COUNT) {
            val comb = combs[i]
            val buf = comb.buffer
            val bufLen = buf.size
            var idx = comb.index
            var store = comb.store
            if (i == 0) {
                for (f in 0 until block) {
                    val out = buf[idx]
                    store = out * damp2 + store * damp1
                    buf[idx] = inBuf[f] + store * feedback
                    if (++idx == bufLen) idx = 0
                    wetBuf[f] = out
                }
            } else {
                for (f in 0 until block) {
                    val out = buf[idx]
                    store = out * damp2 + store * damp1
                    buf[idx] = inBuf[f] + store * feedback
                    if (++idx == bufLen) idx = 0
                    wetBuf[f] += out
                }
            }
            comb.index = idx
            comb.store = if (abs(store) < DENORMAL_FLOOR) 0f else store
        }

        for (i in 0 until ALLPASS_COUNT) {
            val ap = allpasses[i]
            val buf = ap.buffer
            val bufLen = buf.size
            var idx = ap.index
            for (f in 0 until block) {
                val input = wetBuf[f]
                val bufOut = buf[idx]
                val v = input + bufOut * ALLPASS_FEEDBACK
                buf[idx] = v
                if (++idx == bufLen) idx = 0
                wetBuf[f] = bufOut - v * ALLPASS_FEEDBACK
            }
            ap.index = idx
        }

        var wetPeak = 0f
        for (f in 0 until block) {
            val a = abs(wetBuf[f])
            if (a > wetPeak) wetPeak = a
        }
        return wetPeak
    }

    private fun updateSilenceFlush(inPeak: Float, wetPeak: Float, block: Int) {
        if (inPeak < DENORMAL_FLOOR && wetPeak < DENORMAL_FLOOR) {
            silentFrames += block
            if (silentFrames >= maxDelayFrames) {
                clearBuffers()
            }
        } else {
            silentFrames = 0
        }
    }

    private fun sanitizeInput(v: Float): Float =
        if (v.isFinite()) {
            if (v > INPUT_CLAMP) INPUT_CLAMP else if (v < -INPUT_CLAMP) -INPUT_CLAMP else v
        } else {
            0f
        }

    private fun sanitizeOutput(v: Float): Float =
        if (v.isFinite()) {
            if (v > 1f) 1f else if (v < -1f) -1f else v
        } else {
            0f
        }

    private fun approach(current: Float, target: Float, alpha: Float): Float {
        if (current == target) return target
        val next = current + (target - current) * alpha
        return if (abs(target - next) < SETTLED_MIX) target else next
    }

    private fun ensureBuffers() {
        if (allocatedRate == sampleRate && allocatedChannels == channels && combsL.size == COMB_COUNT) return
        allocatedRate = sampleRate
        allocatedChannels = channels
        combsL = Array(COMB_COUNT) { i -> CombFilter(scaleDelay(COMB_TUNING[i], sampleRate)) }
        allpassesL = Array(ALLPASS_COUNT) { i -> AllpassFilter(scaleDelay(ALLPASS_TUNING[i], sampleRate)) }
        if (channels == 2) {
            combsR = Array(COMB_COUNT) { i -> CombFilter(scaleDelay(COMB_TUNING[i] + STEREO_SPREAD, sampleRate)) }
            allpassesR = Array(ALLPASS_COUNT) { i -> AllpassFilter(scaleDelay(ALLPASS_TUNING[i] + STEREO_SPREAD, sampleRate)) }
        } else {
            combsR = emptyArray()
            allpassesR = emptyArray()
        }
        val longestComb = (combsR.lastOrNull() ?: combsL.last()).buffer.size
        val allpassSum = (if (channels == 2) allpassesR else allpassesL).sumOf { it.buffer.size }
        maxDelayFrames = longestComb + allpassSum + BLOCK_FRAMES
        if (scratchInL.size < BLOCK_FRAMES) {
            scratchInL = FloatArray(BLOCK_FRAMES)
            scratchWetL = FloatArray(BLOCK_FRAMES)
        }
        if (channels == 2 && scratchInR.size < BLOCK_FRAMES) {
            scratchInR = FloatArray(BLOCK_FRAMES)
            scratchWetR = FloatArray(BLOCK_FRAMES)
        }
        buffersDirty = false
        silentFrames = 0
    }

    private fun clearBuffers() {
        if (!buffersDirty && combsL.isEmpty()) return
        for (comb in combsL) comb.clear()
        for (comb in combsR) comb.clear()
        for (ap in allpassesL) ap.clear()
        for (ap in allpassesR) ap.clear()
        buffersDirty = false
        silentFrames = 0
    }

    companion object {
        const val SETTLED_MIX: Float = 0.001f
        private val COMB_TUNING = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        private val ALLPASS_TUNING = intArrayOf(556, 441, 341, 225)
        private const val COMB_COUNT = 8
        private const val ALLPASS_COUNT = 4
        private const val STEREO_SPREAD = 23
        private const val REFERENCE_RATE = 44_100L

        private const val INPUT_GAIN = 0.03f
        private const val WET_GAIN = 3.0f
        private const val WET_MAIN = 0.85f
        private const val WET_CROSS = 0.15f
        private const val STEREO_MAIN_IN = 0.7f
        private const val STEREO_CROSS_IN = 0.3f
        private const val OFFSET_ROOM = 0.70f
        private const val SCALE_ROOM = 0.28f
        private const val SCALE_DAMP = 0.60f
        private const val ALLPASS_FEEDBACK = 0.5f

        private const val GLIDE_FRAMES = 64
        private const val BLOCK_FRAMES = 256
        private const val GLIDE_TAU_SEC = 0.015f
        private const val LIMITER_RELEASE_SEC = 0.2f
        private const val CEILING = 0.9886f
        private const val DENORMAL_FLOOR = 1e-20f
        private const val INPUT_CLAMP = 16f
        private const val HALF_PI = (PI / 2.0).toFloat()

        private fun scaleDelay(base44100: Int, sampleRate: Int): Int =
            ((base44100.toLong() * sampleRate) / REFERENCE_RATE).toInt().coerceAtLeast(1)
    }
}
