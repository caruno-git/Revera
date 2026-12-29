/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.automix.Analyzer
import app.myspoti.automix.Features
import app.myspoti.automix.MixPlan
import app.myspoti.automix.MixPlanner
import app.myspoti.automix.TrackAnalysis
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Equal-power crossfade and AutoMix transition mixer with per-deck 2-band DJ EQ shelves
 * (bass swap at 200 Hz, high-end rolloff at 4 kHz) driven by [MixPlan.levels].
 */
class DesktopCrossfadeMixer {
    private val filterA = DjShelfFilter()
    private val filterB = DjShelfFilter()
    private var configuredRate = 0
    private var configuredChannels = 0

    fun reset() {
        filterA.reset()
        filterB.reset()
        configuredRate = 0
        configuredChannels = 0
    }

    fun mixBuffers(
        out: FloatArray,
        deckA: FloatArray,
        framesA: Int,
        deckB: FloatArray,
        framesB: Int,
        sampleRateHz: Int,
        channels: Int,
        progress: Float,
        plan: MixPlan?,
    ): Int {
        val totalFrames = max(framesA, framesB)
        if (totalFrames <= 0 || channels < 1 || sampleRateHz <= 0) return 0
        val clampedFrames = min(totalFrames, out.size / channels)
        if (clampedFrames <= 0) return 0

        if (configuredRate != sampleRateHz || configuredChannels != channels) {
            configuredRate = sampleRateHz
            configuredChannels = channels
            filterA.configure(sampleRateHz, channels)
            filterB.configure(sampleRateHz, channels)
        }

        val t = progress.coerceIn(0f, 1f)
        if (plan == null) {
            val angle = t.toDouble() * (PI * 0.5)
            val gainA = cos(angle).toFloat()
            val gainB = sin(angle).toFloat()
            if (channels == 2 &&
                framesA >= clampedFrames &&
                framesB >= clampedFrames &&
                (clampedFrames shl 1) <= deckA.size &&
                (clampedFrames shl 1) <= deckB.size
            ) {
                var idx = 0
                val endIdx = clampedFrames shl 1
                while (idx < endIdx) {
                    out[idx] = clampMixed(deckA[idx] * gainA + deckB[idx] * gainB)
                    out[idx + 1] = clampMixed(deckA[idx + 1] * gainA + deckB[idx + 1] * gainB)
                    idx += 2
                }
                return clampedFrames
            }
            for (f in 0 until clampedFrames) {
                val base = f * channels
                val hasA = f < framesA && base + channels <= deckA.size
                val hasB = f < framesB && base + channels <= deckB.size
                for (c in 0 until channels) {
                    val sA = if (hasA) deckA[base + c] else 0f
                    val sB = if (hasB) deckB[base + c] else 0f
                    out[base + c] = clampMixed(sA * gainA + sB * gainB)
                }
            }
            return clampedFrames
        }

        val levels = plan.levels(t.toDouble())
        val gainA = levels.gainA.toFloat()
        val gainB = levels.gainB.toFloat()
        filterA.setGains(levels.lowA, levels.highA)
        filterB.setGains(levels.lowB, levels.highB)

        for (f in 0 until clampedFrames) {
            val base = f * channels
            val hasA = f < framesA && base + channels <= deckA.size
            val hasB = f < framesB && base + channels <= deckB.size
            for (c in 0 until channels) {
                val rawA = if (hasA) deckA[base + c].toDouble() else 0.0
                val rawB = if (hasB) deckB[base + c].toDouble() else 0.0
                val eqA = filterA.processSample(c, rawA)
                val eqB = filterB.processSample(c, rawB)
                val mixed = (eqA * gainA + eqB * gainB).toFloat()
                out[base + c] = clampMixed(mixed)
            }
        }
        filterA.flushDenormals()
        filterB.flushDenormals()
        return clampedFrames
    }

    private fun clampMixed(v: Float): Float =
        if (!v.isFinite()) 0f else if (v > CEILING) CEILING else if (v < -CEILING) -CEILING else v

    /**
     * 2-band trapezoidal SVF shelf filter (200 Hz low shelf, 4 kHz high shelf) for DJ bass swap and treble rolloff.
     */
    private class DjShelfFilter {
        private var sampleRate = 0
        private var lowWarp = 0.0
        private var highWarp = 0.0
        private var lowGainDb = Double.NaN
        private var highGainDb = Double.NaN

        private var lowA1 = 0.0
        private var lowA2 = 0.0
        private var lowA3 = 0.0
        private var lowM0 = 1.0
        private var lowM1 = 0.0
        private var lowM2 = 0.0

        private var highA1 = 0.0
        private var highA2 = 0.0
        private var highA3 = 0.0
        private var highM0 = 1.0
        private var highM1 = 0.0
        private var highM2 = 0.0

        private var lowActive = false
        private var highActive = false
        private var state = DoubleArray(0)

        fun configure(sampleRateHz: Int, channelCount: Int) {
            sampleRate = sampleRateHz
            lowWarp = tan(PI * LOW_SHELF_HZ / sampleRate)
            highWarp = tan(PI * HIGH_SHELF_HZ / sampleRate)
            state = DoubleArray(channelCount * 4)
            lowGainDb = Double.NaN
            highGainDb = Double.NaN
            lowActive = false
            highActive = false
        }

        fun reset() {
            state.fill(0.0)
            lowGainDb = Double.NaN
            highGainDb = Double.NaN
            lowActive = false
            highActive = false
        }

        fun setGains(lowDb: Double, highDb: Double) {
            val clampedLow = lowDb.coerceIn(-30.0, 12.0)
            val clampedHigh = highDb.coerceIn(-30.0, 12.0)
            if (clampedLow != lowGainDb) {
                lowGainDb = clampedLow
                lowActive = abs(clampedLow) >= 0.05 && LOW_SHELF_HZ < sampleRate * 0.45
                if (lowActive) {
                    val a = 10.0.pow(clampedLow / 40.0)
                    val g = lowWarp / sqrt(a)
                    val k = 1.0 / SHELF_Q
                    val d = 1.0 / (1.0 + g * (g + k))
                    lowA1 = d
                    lowA2 = g * d
                    lowA3 = g * g * d
                    lowM0 = 1.0
                    lowM1 = k * (a - 1.0)
                    lowM2 = a * a - 1.0
                }
            }
            if (clampedHigh != highGainDb) {
                highGainDb = clampedHigh
                highActive = abs(clampedHigh) >= 0.05 && HIGH_SHELF_HZ < sampleRate * 0.45
                if (highActive) {
                    val a = 10.0.pow(clampedHigh / 40.0)
                    val g = highWarp * sqrt(a)
                    val k = 1.0 / SHELF_Q
                    val d = 1.0 / (1.0 + g * (g + k))
                    highA1 = d
                    highA2 = g * d
                    highA3 = g * g * d
                    highM0 = a * a
                    highM1 = k * (1.0 - a) * a
                    highM2 = 1.0 - a * a
                }
            }
        }

        fun processSample(channel: Int, input: Double): Double {
            var s = if (input.isFinite()) input else 0.0
            val base = channel shl 2
            if (lowActive) {
                val ic1 = state[base]
                val ic2 = state[base + 1]
                val v3 = s - ic2
                val v1 = lowA1 * ic1 + lowA2 * v3
                val v2 = ic2 + lowA2 * ic1 + lowA3 * v3
                state[base] = 2.0 * v1 - ic1
                state[base + 1] = 2.0 * v2 - ic2
                s = lowM0 * s + lowM1 * v1 + lowM2 * v2
            }
            if (highActive) {
                val ic1 = state[base + 2]
                val ic2 = state[base + 3]
                val v3 = s - ic2
                val v1 = highA1 * ic1 + highA2 * v3
                val v2 = ic2 + highA2 * ic1 + highA3 * v3
                state[base + 2] = 2.0 * v1 - ic1
                state[base + 3] = 2.0 * v2 - ic2
                s = highM0 * s + highM1 * v1 + highM2 * v2
            }
            return s
        }

        fun flushDenormals() {
            if (!lowActive && !highActive) return
            for (i in state.indices) {
                if (abs(state[i]) < DENORMAL_FLOOR) {
                    state[i] = 0.0
                }
            }
        }
    }

    companion object {
        const val DEFAULT_AUTOMIX_FADE_MS: Long = 6_000L
        private const val CEILING: Float = 0.9886f
        private const val LOW_SHELF_HZ: Double = 200.0
        private const val HIGH_SHELF_HZ: Double = 4_000.0
        private const val SHELF_Q: Double = 0.707
        private const val DENORMAL_FLOOR: Double = 1e-18

        fun fadeDurationMs(
            crossfadeSeconds: Int,
            trackDurationMs: Long,
            autoMixEnabled: Boolean,
            activePlan: MixPlan? = null,
        ): Long {
            if (trackDurationMs <= 0L) return 0L
            val maxAllowed = trackDurationMs / 2L
            if (activePlan != null) {
                return (activePlan.length * 1000.0).toLong().coerceIn(500L, maxAllowed.coerceAtLeast(500L))
            }
            return when {
                crossfadeSeconds > 0 -> minOf(crossfadeSeconds * 1000L, maxAllowed)
                autoMixEnabled -> minOf(DEFAULT_AUTOMIX_FADE_MS, maxAllowed)
                else -> 0L
            }
        }

        fun shouldStartCrossfade(
            crossfadeSeconds: Int,
            autoMixEnabled: Boolean,
            durationMs: Long,
            positionMs: Long,
            activePlan: MixPlan? = null,
        ): Boolean {
            if (durationMs <= 0L || positionMs < 0L) return false
            if (activePlan != null) {
                return positionMs >= (activePlan.exitA * 1000.0).toLong()
            }
            val fade = fadeDurationMs(crossfadeSeconds, durationMs, autoMixEnabled)
            return fade > 0L && (durationMs - positionMs) <= fade
        }

        /** Equal-power gains (outgoing, incoming) satisfying outgoing^2 + incoming^2 == 1. */
        fun equalPowerGains(progress: Float): Pair<Float, Float> {
            val t = progress.coerceIn(0f, 1f).toDouble()
            val angle = t * PI * 0.5
            return cos(angle).toFloat() to sin(angle).toFloat()
        }

        fun planTransition(
            analysisA: TrackAnalysis?,
            analysisB: TrackAnalysis?,
            trackADurationMs: Long,
            currentPositionMs: Long,
            crossfadeSeconds: Int,
        ): MixPlan {
            val fadeSec = crossfadeSeconds.coerceAtLeast(6).toDouble()
            if (analysisA != null && analysisB != null) {
                val earliestExitSec = (currentPositionMs / 1000.0).coerceAtLeast(analysisA.contentStart)
                val settings = MixPlanner.Settings(fadeSec = fadeSec)
                MixPlanner.planAfter(analysisA, analysisB, earliestExitSec, settings)?.let { return it }
            }
            val durationSec = (trackADurationMs / 1000.0).coerceAtLeast(1.0)
            val lengthSec = min(fadeSec, durationSec * 0.5).coerceAtLeast(0.5)
            val exitSec = max(0.0, durationSec - lengthSec)
            return MixPlan(
                style = MixPlan.Style.FADE,
                exitA = exitSec,
                entryB = 0.0,
                length = lengthSec,
                speedB = 1.0,
                beats = 0,
                swapAt = 0.5,
                beatShare = 0.125,
                matchB = 1.0,
                restoreSec = 0.0,
                note = "AutoMix bass-swap fade",
                filtered = true,
            )
        }

        /** Downsamples decoded PCM to [Features.RATE] (22050 Hz) and runs :automix [Analyzer.analyze]. */
        fun analyzePcm(
            interleaved: FloatArray,
            frames: Int,
            sampleRateHz: Int,
            channels: Int,
            cancelled: () -> Boolean = { false },
        ): TrackAnalysis? {
            if (frames <= 0 || sampleRateHz <= 0 || channels < 1) return null
            val durationSec = frames.toDouble() / sampleRateHz
            if (durationSec < 2.0) return null
            val targetFrames = ((frames.toLong() * Features.RATE) / sampleRateHz).toInt()
            if (targetFrames < Features.N) return null

            val mid = FloatArray(targetFrames)
            val side = if (channels >= 2) FloatArray(targetFrames) else null
            val ratio = sampleRateHz.toDouble() / Features.RATE
            for (i in 0 until targetFrames) {
                val srcPos = i * ratio
                val idx = srcPos.toInt().coerceIn(0, frames - 1)
                val base = idx * channels
                if (channels >= 2) {
                    val l = interleaved[base]
                    val r = interleaved[base + 1]
                    mid[i] = 0.5f * (l + r)
                    if (side != null) {
                        side[i] = 0.5f * (l - r)
                    }
                } else {
                    mid[i] = interleaved[base]
                }
            }
            return try {
                Analyzer.analyze(mid = mid, side = side, cancelled = cancelled, threads = 1)
            } catch (_: InterruptedException) {
                null
            }
        }
    }
}
