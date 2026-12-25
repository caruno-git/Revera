/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 10-band trapezoidal state-variable filter equalizer (31 Hz .. 16 kHz) for interleaved Float32 PCM.
 * Manual mode uses low/high shelves at the end bands; AutoEQ fixed-band mode uses bells on all 10 bands.
 * Flat or disabled curves bypass with zero copies and zero sample modification.
 */
class DesktopEqualizerStage {
    private val slots = DesktopEqBands.COUNT
    private var sampleRate = 0
    private var channels = 0

    private var targetEnabled = false
    private var targetFixedBands = false
    private val targetGains = FloatArray(slots)
    private var targetPreamp = 0f
    private var targetActive = false

    private val currentGain = FloatArray(slots)
    private var currentPreamp = 0f
    private var preampScale = 1.0
    private var glideFrames = 1
    private var remainingGlide = 0

    private val coefficientGain = FloatArray(slots) { Float.NaN }
    private val warpedFrequency = DoubleArray(slots)
    private var coefficientMode = false
    private val a1 = DoubleArray(slots)
    private val a2 = DoubleArray(slots)
    private val a3 = DoubleArray(slots)
    private val m0 = DoubleArray(slots)
    private val m1 = DoubleArray(slots)
    private val m2 = DoubleArray(slots)
    private val active = IntArray(slots)
    private val running = BooleanArray(slots)

    // Double precision keeps integrator feedback stable for bass bands at 96+ kHz.
    private var state = DoubleArray(0)
    private var frame = DoubleArray(0)
    private var limiterGain = 1.0
    private var release = 0.0
    private var holdFrames = 0
    private var holdLeft = 0

    val isActive: Boolean
        get() = targetActive || remainingGlide > 0

    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount < 1) return
        val formatChanged = sampleRate != sampleRateHz || channels != channelCount
        sampleRate = sampleRateHz
        channels = channelCount
        if (formatChanged) {
            state = DoubleArray(channels * slots * 2)
            frame = DoubleArray(channels)
            holdFrames = (sampleRate / 20).coerceAtLeast(1)
            release = 1.0 - exp(-1.0 / (0.2 * sampleRate))
            glideFrames = ((sampleRate.toLong() * GLIDE_MS) / 1000L).toInt().coerceAtLeast(1)
            for (i in 0 until slots) {
                warpedFrequency[i] = tan(PI * DesktopEqBands.FREQUENCIES[i] / sampleRate)
            }
            flush()
        }
    }

    fun update(
        enabled: Boolean,
        bandGainsDb: List<Float>,
        preampDb: Float,
        fixedBands: Boolean,
    ) {
        val clampedPreamp = if (enabled) {
            preampDb.coerceIn(DesktopEqBands.PREAMP_MIN_DB, DesktopEqBands.PREAMP_MAX_DB)
        } else {
            0f
        }
        var anyNonFlat = enabled && abs(clampedPreamp) >= SETTLED_DB
        var changed = (enabled != targetEnabled) || (fixedBands != targetFixedBands) || (clampedPreamp != targetPreamp)

        for (i in 0 until slots) {
            val g = if (enabled) {
                bandGainsDb.getOrElse(i) { 0f }.coerceIn(DesktopEqBands.MIN_DB, DesktopEqBands.MAX_DB)
            } else {
                0f
            }
            if (g != targetGains[i]) {
                changed = true
            }
            targetGains[i] = g
            if (enabled && abs(g) >= SETTLED_DB) {
                anyNonFlat = true
            }
        }
        targetEnabled = enabled
        targetFixedBands = fixedBands
        targetPreamp = clampedPreamp
        val wasActive = targetActive
        targetActive = anyNonFlat

        if (changed && sampleRate > 0) {
            if (!wasActive && !targetActive) {
                remainingGlide = 0
            } else {
                remainingGlide = glideFrames
            }
        } else if (sampleRate == 0) {
            snapToTarget()
        }
    }

    fun flush() {
        state.fill(0.0)
        running.fill(false)
        limiterGain = 1.0
        holdLeft = 0
        coefficientGain.fill(Float.NaN)
        coefficientMode = targetFixedBands
        snapToTarget()
    }

    fun reset() {
        sampleRate = 0
        channels = 0
        state = DoubleArray(0)
        frame = DoubleArray(0)
        running.fill(false)
        coefficientGain.fill(Float.NaN)
        limiterGain = 1.0
        holdLeft = 0
        remainingGlide = 0
        currentGain.fill(0f)
        currentPreamp = 0f
        preampScale = 1.0
    }

    /**
     * Processes [frames] interleaved float frames in-place.
     * Returns false when completely bypassed without modifying any sample.
     */
    fun processInPlace(samples: FloatArray, frames: Int): Boolean {
        if (frames <= 0 || sampleRate <= 0 || channels < 1) return false
        if (!targetActive && remainingGlide == 0) {
            return false
        }

        val ch = channels
        val availableFrames = min(frames, samples.size / ch)
        if (availableFrames <= 0) return false

        var frameOffset = 0
        var left = availableFrames
        val holdThreshold = CEILING * HOLD_NEAR

        while (left > 0) {
            if (!targetActive && remainingGlide == 0) {
                break
            }
            val block = min(left, GLIDE_FRAMES)
            val framesToProcess = if (remainingGlide > 0) min(block, remainingGlide) else block
            val activeCount = prepare(targetFixedBands)
            val pScale = preampScale
            val rel = release
            val hFrames = holdFrames
            var lim = limiterGain
            var hLeft = holdLeft
            val localFrame = frame
            val localActive = active
            val localState = state
            val localA1 = a1
            val localA2 = a2
            val localA3 = a3
            val localM0 = m0
            val localM1 = m1
            val localM2 = m2

            for (f in 0 until framesToProcess) {
                val baseIdx = (frameOffset + f) * ch
                var peak = 0.0
                for (c in 0 until ch) {
                    val raw = samples[baseIdx + c]
                    var s = if (raw.isFinite()) raw.toDouble() else 0.0
                    val chBase = c * slots
                    for (k in 0 until activeCount) {
                        val idx = localActive[k]
                        val j = (chBase + idx) shl 1
                        val ic1 = localState[j]
                        val ic2 = localState[j + 1]
                        val v3 = s - ic2
                        val v1 = localA1[idx] * ic1 + localA2[idx] * v3
                        val v2 = ic2 + localA2[idx] * ic1 + localA3[idx] * v3
                        localState[j] = 2.0 * v1 - ic1
                        localState[j + 1] = 2.0 * v2 - ic2
                        s = localM0[idx] * s + localM1[idx] * v1 + localM2[idx] * v2
                    }
                    s *= pScale
                    localFrame[c] = s
                    val absS = abs(s)
                    if (absS > peak) peak = absS
                }

                val need = if (peak > CEILING) CEILING / peak else 1.0
                if (peak * lim > holdThreshold) {
                    hLeft = hFrames
                } else if (hLeft > 0) {
                    hLeft--
                } else {
                    lim += (1.0 - lim) * rel
                }
                lim = min(need, lim)

                for (c in 0 until ch) {
                    samples[baseIdx + c] = (localFrame[c] * lim).toFloat()
                }
            }

            limiterGain = lim
            holdLeft = hLeft
            flushDenormals(activeCount)

            if (remainingGlide > 0) {
                val step = framesToProcess.toFloat() / remainingGlide
                for (i in 0 until slots) {
                    val goal = if (targetActive) targetGains[i] else 0f
                    currentGain[i] += (goal - currentGain[i]) * step
                }
                val preampGoal = if (targetActive) targetPreamp else 0f
                val nextPreamp = currentPreamp + (preampGoal - currentPreamp) * step
                if (nextPreamp != currentPreamp) {
                    currentPreamp = nextPreamp
                    preampScale = 10.0.pow(currentPreamp / 20.0)
                }
                remainingGlide -= framesToProcess
                if (!targetActive && remainingGlide == 0) {
                    state.fill(0.0)
                    running.fill(false)
                    limiterGain = 1.0
                    holdLeft = 0
                    currentGain.fill(0f)
                    currentPreamp = 0f
                    preampScale = 1.0
                }
            }
            frameOffset += framesToProcess
            left -= framesToProcess
        }
        return true
    }

    private fun snapToTarget() {
        remainingGlide = 0
        if (targetActive) {
            for (i in 0 until slots) {
                currentGain[i] = targetGains[i]
            }
            currentPreamp = targetPreamp
            preampScale = 10.0.pow(currentPreamp / 20.0)
        } else {
            currentGain.fill(0f)
            currentPreamp = 0f
            preampScale = 1.0
        }
    }

    private fun prepare(fixedBands: Boolean): Int {
        if (fixedBands != coefficientMode) {
            coefficientMode = fixedBands
            coefficientGain.fill(Float.NaN)
        }
        var count = 0
        for (i in 0 until slots) {
            if (DesktopEqBands.FREQUENCIES[i] < sampleRate * 0.5f && abs(currentGain[i]) >= SETTLED_DB) {
                if (coefficientGain[i] != currentGain[i]) {
                    computeCoefficients(i, fixedBands)
                    coefficientGain[i] = currentGain[i]
                }
                active[count++] = i
                running[i] = true
            } else if (running[i]) {
                for (c in 0 until channels) {
                    val j = (c * slots + i) shl 1
                    state[j] = 0.0
                    state[j + 1] = 0.0
                }
                running[i] = false
            }
        }
        return count
    }

    private fun computeCoefficients(i: Int, fixedBands: Boolean) {
        val a = 10.0.pow(currentGain[i] / 40.0)
        val base = warpedFrequency[i]
        val g: Double
        val k: Double
        when {
            !fixedBands && i == 0 -> {
                g = base / sqrt(a)
                k = 1.0 / SHELF_Q
                m0[i] = 1.0
                m1[i] = k * (a - 1.0)
                m2[i] = a * a - 1.0
            }
            !fixedBands && i == slots - 1 -> {
                g = base * sqrt(a)
                k = 1.0 / SHELF_Q
                m0[i] = a * a
                m1[i] = k * (1.0 - a) * a
                m2[i] = 1.0 - a * a
            }
            else -> {
                g = base
                k = 1.0 / (BELL_Q * a)
                m0[i] = 1.0
                m1[i] = k * (a * a - 1.0)
                m2[i] = 0.0
            }
        }
        val d = 1.0 / (1.0 + g * (g + k))
        a1[i] = d
        a2[i] = g * d
        a3[i] = g * g * d
    }

    private fun flushDenormals(activeCount: Int) {
        for (k in 0 until activeCount) {
            val band = active[k]
            for (c in 0 until channels) {
                val j = (c * slots + band) shl 1
                if (abs(state[j]) < DENORMAL_FLOOR) state[j] = 0.0
                if (abs(state[j + 1]) < DENORMAL_FLOOR) state[j + 1] = 0.0
            }
        }
    }

    companion object {
        const val SETTLED_DB: Float = 0.01f
        private const val GLIDE_FRAMES: Int = 64
        private const val GLIDE_MS: Long = 45L
        private const val BELL_Q: Double = 1.41
        private const val SHELF_Q: Double = 0.707
        private const val CEILING: Double = 0.9886
        private const val HOLD_NEAR: Double = 0.944
        private const val DENORMAL_FLOOR: Double = 1e-18
    }
}
