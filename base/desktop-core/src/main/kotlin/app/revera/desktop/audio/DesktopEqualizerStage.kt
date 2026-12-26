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
 * 10-band Direct Form II Transposed biquad equalizer (31 Hz .. 16 kHz) for interleaved Float32 PCM.
 * Active filter coefficients (`b0, b1, b2, a1, a2`) and filter delay states (`z1, z2`) are packed in
 * flat primitive [FloatArray]s, hoisted into CPU registers across each frame block, and flushed for
 * denormals once at block end. Flat or disabled curves bypass with zero copies and zero modification.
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
    private var preampScale = 1f
    private var glideFrames = 1
    private var remainingGlide = 0

    private val coefficientGain = FloatArray(slots) { Float.NaN }
    private val warpedFrequency = DoubleArray(slots)
    private var coefficientMode = false

    // Flat packed coefficients per band: [b0, b1, b2, a1, a2] at band * COEFF_STRIDE.
    private val coeffs = FloatArray(slots * COEFF_STRIDE)
    private val active = IntArray(slots)
    private val running = BooleanArray(slots)

    // Flat packed DF2T delay states: [z1, z2] at ((band * channels + channel) shl 1).
    private var state = FloatArray(0)
    private var limiterGain = 1f
    private var release = 0f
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
            state = FloatArray(slots * channels * 2)
            holdFrames = (sampleRate / 20).coerceAtLeast(1)
            release = 1f - exp(-1f / (0.2f * sampleRate))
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
            remainingGlide = if (!wasActive && !targetActive) 0 else glideFrames
        } else if (sampleRate == 0) {
            snapToTarget()
        }
    }

    fun flush() {
        state.fill(0f)
        running.fill(false)
        limiterGain = 1f
        holdLeft = 0
        coefficientGain.fill(Float.NaN)
        coefficientMode = targetFixedBands
        snapToTarget()
    }

    fun reset() {
        sampleRate = 0
        channels = 0
        state = FloatArray(0)
        running.fill(false)
        coefficientGain.fill(Float.NaN)
        limiterGain = 1f
        holdLeft = 0
        remainingGlide = 0
        currentGain.fill(0f)
        currentPreamp = 0f
        preampScale = 1f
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

        while (left > 0) {
            if (!targetActive && remainingGlide == 0) {
                break
            }
            val framesToProcess = if (remainingGlide > 0) {
                min(left, min(GLIDE_FRAMES, remainingGlide))
            } else {
                left
            }
            val activeCount = prepare(targetFixedBands)
            processBandsBlock(samples, frameOffset, framesToProcess, ch, activeCount)
            applyPreampAndLimiter(samples, frameOffset, framesToProcess, ch, sanitize = activeCount == 0)

            if (remainingGlide > 0) {
                advanceGlide(framesToProcess)
            }
            frameOffset += framesToProcess
            left -= framesToProcess
        }
        return true
    }

    private fun processBandsBlock(
        samples: FloatArray,
        frameOffset: Int,
        framesToProcess: Int,
        ch: Int,
        activeCount: Int,
    ) {
        if (activeCount <= 0) return
        val localActive = active
        val localCoeffs = coeffs
        val localState = state

        if (ch == 2) {
            val startIdx = frameOffset shl 1
            val endIdx = (frameOffset + framesToProcess) shl 1
            for (k in 0 until activeCount) {
                val band = localActive[k]
                val cBase = band * COEFF_STRIDE
                val b0 = localCoeffs[cBase]
                val b1 = localCoeffs[cBase + 1]
                val b2 = localCoeffs[cBase + 2]
                val a1 = localCoeffs[cBase + 3]
                val a2 = localCoeffs[cBase + 4]

                val sBase = band shl 2
                var z1L = localState[sBase]
                var z2L = localState[sBase + 1]
                var z1R = localState[sBase + 2]
                var z2R = localState[sBase + 3]

                var idx = startIdx
                if (k == 0) {
                    while (idx < endIdx) {
                        val rawL = samples[idx]
                        val xL = if (rawL.isFinite()) rawL else 0f
                        val yL = b0 * xL + z1L
                        z1L = b1 * xL - a1 * yL + z2L
                        z2L = b2 * xL - a2 * yL
                        samples[idx] = yL

                        val rawR = samples[idx + 1]
                        val xR = if (rawR.isFinite()) rawR else 0f
                        val yR = b0 * xR + z1R
                        z1R = b1 * xR - a1 * yR + z2R
                        z2R = b2 * xR - a2 * yR
                        samples[idx + 1] = yR
                        idx += 2
                    }
                } else {
                    while (idx < endIdx) {
                        val xL = samples[idx]
                        val yL = b0 * xL + z1L
                        z1L = b1 * xL - a1 * yL + z2L
                        z2L = b2 * xL - a2 * yL
                        samples[idx] = yL

                        val xR = samples[idx + 1]
                        val yR = b0 * xR + z1R
                        z1R = b1 * xR - a1 * yR + z2R
                        z2R = b2 * xR - a2 * yR
                        samples[idx + 1] = yR
                        idx += 2
                    }
                }

                localState[sBase] = if (abs(z1L) < DENORMAL_FLOOR) 0f else z1L
                localState[sBase + 1] = if (abs(z2L) < DENORMAL_FLOOR) 0f else z2L
                localState[sBase + 2] = if (abs(z1R) < DENORMAL_FLOOR) 0f else z1R
                localState[sBase + 3] = if (abs(z2R) < DENORMAL_FLOOR) 0f else z2R
            }
            return
        }

        val startSample = frameOffset * ch
        val endSample = (frameOffset + framesToProcess) * ch
        for (k in 0 until activeCount) {
            val band = localActive[k]
            val cBase = band * COEFF_STRIDE
            val b0 = localCoeffs[cBase]
            val b1 = localCoeffs[cBase + 1]
            val b2 = localCoeffs[cBase + 2]
            val a1 = localCoeffs[cBase + 3]
            val a2 = localCoeffs[cBase + 4]
            val bandStateBase = band * ch * 2

            for (c in 0 until ch) {
                val sIdx = bandStateBase + (c shl 1)
                var z1 = localState[sIdx]
                var z2 = localState[sIdx + 1]
                var idx = startSample + c
                if (k == 0) {
                    while (idx < endSample) {
                        val raw = samples[idx]
                        val x = if (raw.isFinite()) raw else 0f
                        val y = b0 * x + z1
                        z1 = b1 * x - a1 * y + z2
                        z2 = b2 * x - a2 * y
                        samples[idx] = y
                        idx += ch
                    }
                } else {
                    while (idx < endSample) {
                        val x = samples[idx]
                        val y = b0 * x + z1
                        z1 = b1 * x - a1 * y + z2
                        z2 = b2 * x - a2 * y
                        samples[idx] = y
                        idx += ch
                    }
                }
                localState[sIdx] = if (abs(z1) < DENORMAL_FLOOR) 0f else z1
                localState[sIdx + 1] = if (abs(z2) < DENORMAL_FLOOR) 0f else z2
            }
        }
    }

    private fun applyPreampAndLimiter(
        samples: FloatArray,
        frameOffset: Int,
        framesToProcess: Int,
        ch: Int,
        sanitize: Boolean,
    ) {
        val pScale = preampScale
        val rel = release
        val hFrames = holdFrames
        val holdThreshold = CEILING * HOLD_NEAR
        var lim = limiterGain
        var hLeft = holdLeft

        if (ch == 2) {
            var idx = frameOffset shl 1
            val endIdx = (frameOffset + framesToProcess) shl 1
            while (idx < endIdx) {
                val rawL = samples[idx]
                val rawR = samples[idx + 1]
                val sL = (if (!sanitize || rawL.isFinite()) rawL else 0f) * pScale
                val sR = (if (!sanitize || rawR.isFinite()) rawR else 0f) * pScale
                val aL = abs(sL)
                val aR = abs(sR)
                val peak = if (aL >= aR) aL else aR

                val need = if (peak > CEILING) CEILING / peak else 1f
                if (peak * lim > holdThreshold) {
                    hLeft = hFrames
                } else if (hLeft > 0) {
                    hLeft--
                } else {
                    lim += (1f - lim) * rel
                }
                if (need < lim) lim = need

                samples[idx] = sL * lim
                samples[idx + 1] = sR * lim
                idx += 2
            }
        } else {
            for (f in 0 until framesToProcess) {
                val baseIdx = (frameOffset + f) * ch
                var peak = 0f
                for (c in 0 until ch) {
                    val raw = samples[baseIdx + c]
                    val s = (if (!sanitize || raw.isFinite()) raw else 0f) * pScale
                    samples[baseIdx + c] = s
                    val a = abs(s)
                    if (a > peak) peak = a
                }
                val need = if (peak > CEILING) CEILING / peak else 1f
                if (peak * lim > holdThreshold) {
                    hLeft = hFrames
                } else if (hLeft > 0) {
                    hLeft--
                } else {
                    lim += (1f - lim) * rel
                }
                if (need < lim) lim = need
                for (c in 0 until ch) {
                    samples[baseIdx + c] *= lim
                }
            }
        }

        limiterGain = lim
        holdLeft = hLeft
    }

    private fun advanceGlide(framesProcessed: Int) {
        val step = framesProcessed.toFloat() / remainingGlide
        for (i in 0 until slots) {
            val goal = if (targetActive) targetGains[i] else 0f
            currentGain[i] += (goal - currentGain[i]) * step
        }
        val preampGoal = if (targetActive) targetPreamp else 0f
        val nextPreamp = currentPreamp + (preampGoal - currentPreamp) * step
        if (nextPreamp != currentPreamp) {
            currentPreamp = nextPreamp
            preampScale = 10.0.pow(currentPreamp / 20.0).toFloat()
        }
        remainingGlide -= framesProcessed
        if (!targetActive && remainingGlide == 0) {
            state.fill(0f)
            running.fill(false)
            limiterGain = 1f
            holdLeft = 0
            currentGain.fill(0f)
            currentPreamp = 0f
            preampScale = 1f
        }
    }

    private fun snapToTarget() {
        remainingGlide = 0
        if (targetActive) {
            for (i in 0 until slots) {
                currentGain[i] = targetGains[i]
            }
            currentPreamp = targetPreamp
            preampScale = 10.0.pow(currentPreamp / 20.0).toFloat()
        } else {
            currentGain.fill(0f)
            currentPreamp = 0f
            preampScale = 1f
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
                val base = (i * channels) shl 1
                state.fill(0f, base, base + (channels shl 1))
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
        val m0: Double
        val m1: Double
        val m2: Double
        when {
            !fixedBands && i == 0 -> {
                g = base / sqrt(a)
                k = 1.0 / SHELF_Q
                m0 = 1.0
                m1 = k * (a - 1.0)
                m2 = a * a - 1.0
            }
            !fixedBands && i == slots - 1 -> {
                g = base * sqrt(a)
                k = 1.0 / SHELF_Q
                m0 = a * a
                m1 = k * (1.0 - a) * a
                m2 = 1.0 - a * a
            }
            else -> {
                g = base
                k = 1.0 / (BELL_Q * a)
                m0 = 1.0
                m1 = k * (a * a - 1.0)
                m2 = 0.0
            }
        }
        val g2 = g * g
        val gk = g * k
        val d = 1.0 / (1.0 + gk + g2)
        val cBase = i * COEFF_STRIDE
        coeffs[cBase] = ((m0 * (1.0 + gk + g2) + m1 * g + m2 * g2) * d).toFloat()
        coeffs[cBase + 1] = (2.0 * (m0 * (g2 - 1.0) + m2 * g2) * d).toFloat()
        coeffs[cBase + 2] = ((m0 * (1.0 - gk + g2) - m1 * g + m2 * g2) * d).toFloat()
        coeffs[cBase + 3] = (2.0 * (g2 - 1.0) * d).toFloat()
        coeffs[cBase + 4] = ((1.0 - gk + g2) * d).toFloat()
    }

    companion object {
        const val SETTLED_DB: Float = 0.01f
        private const val COEFF_STRIDE: Int = 5
        private const val GLIDE_FRAMES: Int = 64
        private const val GLIDE_MS: Long = 45L
        private const val BELL_Q: Double = 1.41
        private const val SHELF_Q: Double = 0.707
        private const val CEILING: Float = 0.9886f
        private const val HOLD_NEAR: Float = 0.944f
        private const val DENORMAL_FLOOR: Float = 1e-20f
    }
}
