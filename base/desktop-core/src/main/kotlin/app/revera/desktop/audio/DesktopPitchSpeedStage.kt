/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class RateProcessOutput(
    val samples: FloatArray,
    val frames: Int,
    val bypassed: Boolean,
)

internal class MutableRateOutput(
    var samples: FloatArray = FloatArray(0),
    var frames: Int = 0,
    var bypassed: Boolean = true,
)

/**
 * Combined playback speed (0.5x..2.0x) and pitch (0.5x..2.0x) processor for interleaved Float32 PCM:
 * - Speech tracks preserve natural 1.0x pitch regardless of pitch/tape settings.
 * - Tape mode (`linkPitchToSpeed = true` on non-speech) uses pure cubic Hermite resampling with zero WSOLA artifacts.
 * - Independent speed & pitch pairs WSOLA time-stretching with cubic Hermite resampling.
 * - At 1.0x speed and 1.0x pitch, returns the input buffer untouched (zero-copy bypass).
 */
class DesktopPitchSpeedStage {
    private var sampleRate = 0
    private var channels = 0
    private var speed = 1f
    private var pitch = 1f
    private var linkPitchToSpeed = false
    private var isSpeech = false

    private val wsola = WsolaStretcher()
    private val resampler = CubicResampler()

    val effectiveSpeed: Float
        get() = speed.coerceIn(MIN_RATE, MAX_RATE)

    val effectivePitch: Float
        get() = computeEffectivePitch(speed, pitch, linkPitchToSpeed, isSpeech)

    val isTapeMode: Boolean
        get() = !isSpeech && (linkPitchToSpeed || abs(effectiveSpeed - effectivePitch) < SETTLED)

    val isActive: Boolean
        get() = abs(effectiveSpeed - 1f) >= SETTLED || abs(effectivePitch - 1f) >= SETTLED

    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount < 1) return
        val changed = sampleRate != sampleRateHz || channels != channelCount
        sampleRate = sampleRateHz
        channels = channelCount
        if (changed) {
            wsola.configure(sampleRateHz, channelCount)
            resampler.configure(channelCount)
            flush()
        }
    }

    fun update(
        speed: Float,
        pitch: Float,
        linkPitchToSpeed: Boolean,
        isSpeech: Boolean,
    ) {
        this.speed = speed.coerceIn(MIN_RATE, MAX_RATE)
        this.pitch = pitch.coerceIn(MIN_RATE, MAX_RATE)
        this.linkPitchToSpeed = linkPitchToSpeed
        this.isSpeech = isSpeech
    }

    fun flush() {
        wsola.flush()
        resampler.flush()
    }

    fun reset() {
        sampleRate = 0
        channels = 0
        wsola.flush()
        resampler.flush()
    }

    private val scratchOut = MutableRateOutput()

    fun process(input: FloatArray, frames: Int): RateProcessOutput {
        processInto(input, frames, scratchOut)
        return RateProcessOutput(scratchOut.samples, scratchOut.frames, scratchOut.bypassed)
    }

    internal fun processInto(input: FloatArray, frames: Int, out: MutableRateOutput) {
        if (frames <= 0 || sampleRate <= 0 || channels < 1) {
            out.samples = input
            out.frames = frames.coerceAtLeast(0)
            out.bypassed = true
            return
        }
        val effSpeed = effectiveSpeed
        val effPitch = effectivePitch
        if (abs(effSpeed - 1f) < SETTLED && abs(effPitch - 1f) < SETTLED) {
            out.samples = input
            out.frames = frames
            out.bypassed = true
            return
        }

        // Pure Tape/Vinyl mode: direct cubic Hermite resampling at effSpeed, zero WSOLA artifacts.
        if (abs(effSpeed - effPitch) < SETTLED) {
            val outFrames = resampler.process(input, frames, effSpeed.toDouble())
            out.samples = resampler.outputBuffer
            out.frames = outFrames
            out.bypassed = false
            return
        }

        // Independent speed & pitch: WSOLA time-stretch by (speed / pitch), then cubic resample by pitch.
        val tempoFactor = (effSpeed / effPitch).toDouble()
        val stretchedFrames = wsola.process(input, frames, tempoFactor)
        if (abs(effPitch - 1f) < SETTLED) {
            out.samples = wsola.outputBuffer
            out.frames = stretchedFrames
            out.bypassed = false
            return
        }
        val resampledFrames = resampler.process(wsola.outputBuffer, stretchedFrames, effPitch.toDouble())
        out.samples = resampler.outputBuffer
        out.frames = resampledFrames
        out.bypassed = false
    }

    /**
     * 4-point Catmull-Rom cubic Hermite resampler with persistent boundary history across chunks.
     */
    private class CubicResampler {
        private var channels = 2
        private var history = FloatArray(0)
        private var historyFrames = 0
        private var phase = 1.0
        var outputBuffer = FloatArray(0)
            private set

        fun configure(channelCount: Int) {
            channels = channelCount.coerceAtLeast(1)
            flush()
        }

        fun flush() {
            historyFrames = 0
            phase = 1.0
        }

        fun process(input: FloatArray, inputFrames: Int, ratio: Double): Int {
            if (inputFrames <= 0) return 0
            val ch = channels
            if (historyFrames == 0) {
                val paddedTotal = inputFrames + 1
                val needed = paddedTotal * ch
                if (history.size < needed) {
                    history = FloatArray(max(needed, history.size * 2))
                }
                for (c in 0 until ch) {
                    history[c] = input[c]
                }
                input.copyInto(history, ch, 0, inputFrames * ch)
                historyFrames = paddedTotal
                phase = 1.0
            } else {
                val totalFrames = historyFrames + inputFrames
                val needed = totalFrames * ch
                if (history.size < needed) {
                    history = history.copyOf(max(needed, history.size * 2))
                }
                input.copyInto(history, historyFrames * ch, 0, inputFrames * ch)
                historyFrames = totalFrames
            }

            val maxOutFrames = if (historyFrames > 3) {
                ((historyFrames - 2 - phase) / ratio).toInt().coerceAtLeast(0) + 4
            } else {
                0
            }
            if (maxOutFrames == 0) return 0
            if (outputBuffer.size < maxOutFrames * ch) {
                outputBuffer = FloatArray(max(maxOutFrames * ch, outputBuffer.size * 2))
            }

            var outFrames = 0
            val limit = (historyFrames - 2).toDouble()
            val hist = history
            val out = outputBuffer
            if (ch == 2) {
                while (phase < limit) {
                    val i1 = floor(phase).toInt()
                    val t = (phase - i1).toFloat()
                    val base0 = (i1 - 1) shl 1
                    val base1 = i1 shl 1
                    val base2 = (i1 + 1) shl 1
                    val base3 = (i1 + 2) shl 1
                    val outBase = outFrames shl 1

                    val y0L = hist[base0]
                    val y1L = hist[base1]
                    val y2L = hist[base2]
                    val y3L = hist[base3]
                    val c1L = 0.5f * (y2L - y0L)
                    val c2L = y0L - 2.5f * y1L + 2.0f * y2L - 0.5f * y3L
                    val c3L = 0.5f * (y3L - y0L) + 1.5f * (y1L - y2L)
                    val sL = ((c3L * t + c2L) * t + c1L) * t + y1L
                    out[outBase] = if (sL.isFinite()) sL else 0f

                    val y0R = hist[base0 + 1]
                    val y1R = hist[base1 + 1]
                    val y2R = hist[base2 + 1]
                    val y3R = hist[base3 + 1]
                    val c1R = 0.5f * (y2R - y0R)
                    val c2R = y0R - 2.5f * y1R + 2.0f * y2R - 0.5f * y3R
                    val c3R = 0.5f * (y3R - y0R) + 1.5f * (y1R - y2R)
                    val sR = ((c3R * t + c2R) * t + c1R) * t + y1R
                    out[outBase + 1] = if (sR.isFinite()) sR else 0f

                    outFrames++
                    phase += ratio
                }
            } else {
                while (phase < limit) {
                    val i1 = floor(phase).toInt()
                    val t = (phase - i1).toFloat()
                    val base0 = (i1 - 1) * ch
                    val base1 = i1 * ch
                    val base2 = (i1 + 1) * ch
                    val base3 = (i1 + 2) * ch
                    val outBase = outFrames * ch
                    for (c in 0 until ch) {
                        val y0 = hist[base0 + c]
                        val y1 = hist[base1 + c]
                        val y2 = hist[base2 + c]
                        val y3 = hist[base3 + c]
                        val c1 = 0.5f * (y2 - y0)
                        val c2 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3
                        val c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2)
                        val sample = ((c3 * t + c2) * t + c1) * t + y1
                        out[outBase + c] = if (sample.isFinite()) sample else 0f
                    }
                    outFrames++
                    phase += ratio
                }
            }

            // Retain 1 frame behind the next integer index for future 4-point lookbehind.
            val keepFrom = (floor(phase).toInt() - 1).coerceIn(0, historyFrames)
            if (keepFrom > 0) {
                val remaining = historyFrames - keepFrom
                if (remaining > 0) {
                    history.copyInto(history, 0, keepFrom * ch, historyFrames * ch)
                }
                historyFrames = remaining
                phase -= keepFrom
            }
            return outFrames
        }
    }

    /**
     * Waveform-Similarity Overlap-Add (WSOLA) time-stretcher with exact-COLA Hann synthesis window.
     */
    private class WsolaStretcher {
        private var channels = 2
        private var winFrames = 1024
        private var synHop = 512
        private var searchRadius = 256
        private var window = FloatArray(0)
        private var overlapTail = FloatArray(0)
        private var refMono = FloatArray(0)
        private var hasPreviousGrain = false

        private var inBuf = FloatArray(0)
        private var inFrames = 0
        private var analysisPos = 0.0

        var outputBuffer = FloatArray(0)
            private set

        fun configure(sampleRateHz: Int, channelCount: Int) {
            channels = channelCount.coerceAtLeast(1)
            val rawWin = ((sampleRateHz * 24) / 1000).coerceIn(512, 4096)
            winFrames = rawWin and -2
            synHop = winFrames / 2
            searchRadius = (winFrames / 4).coerceAtLeast(32)
            window = FloatArray(winFrames) { i ->
                (0.5 * (1.0 - cos(2.0 * PI * i / winFrames))).toFloat()
            }
            overlapTail = FloatArray(synHop * channels)
            refMono = FloatArray(synHop)
            flush()
        }

        fun flush() {
            inFrames = 0
            analysisPos = 0.0
            hasPreviousGrain = false
            overlapTail.fill(0f)
            refMono.fill(0f)
        }

        fun process(input: FloatArray, inputFrames: Int, tempoRatio: Double): Int {
            if (inputFrames <= 0) return 0
            val ch = channels
            val totalFrames = inFrames + inputFrames
            if (inBuf.size < totalFrames * ch) {
                inBuf = inBuf.copyOf(max(totalFrames * ch, inBuf.size * 2))
            }
            input.copyInto(inBuf, inFrames * ch, 0, inputFrames * ch)
            inFrames = totalFrames

            val hopIn = synHop * tempoRatio
            val requiredMargin = winFrames + searchRadius
            var outFrames = 0

            while (analysisPos.toInt() + requiredMargin <= inFrames) {
                val nominal = analysisPos.toInt()
                val chosenPos = if (!hasPreviousGrain) {
                    nominal
                } else {
                    findBestOffset(nominal)
                }

                val nextOutCount = outFrames + synHop
                if (outputBuffer.size < nextOutCount * ch) {
                    outputBuffer = outputBuffer.copyOf(max(nextOutCount * ch, outputBuffer.size * 2))
                }

                if (!hasPreviousGrain) {
                    // First grain outputs clean dry head, then seeds overlap tail and continuation ref.
                    for (f in 0 until synHop) {
                        val src = (chosenPos + f) * ch
                        val dst = (outFrames + f) * ch
                        for (c in 0 until ch) {
                            outputBuffer[dst + c] = inBuf[src + c]
                        }
                    }
                    hasPreviousGrain = true
                } else {
                    for (f in 0 until synHop) {
                        val w = window[f]
                        val src = (chosenPos + f) * ch
                        val tailIdx = f * ch
                        val dst = (outFrames + f) * ch
                        for (c in 0 until ch) {
                            outputBuffer[dst + c] = overlapTail[tailIdx + c] + inBuf[src + c] * w
                        }
                    }
                }

                // Store windowed second half for overlap with the next grain.
                for (f in 0 until synHop) {
                    val w = window[synHop + f]
                    val src = (chosenPos + synHop + f) * ch
                    val tailIdx = f * ch
                    var monoSum = 0f
                    for (c in 0 until ch) {
                        val sample = inBuf[src + c]
                        overlapTail[tailIdx + c] = sample * w
                        monoSum += sample
                    }
                    refMono[f] = monoSum / ch
                }

                outFrames += synHop
                analysisPos += hopIn
            }

            val discard = (analysisPos.toInt() - searchRadius).coerceAtLeast(0)
            if (discard > 0 && discard <= inFrames) {
                val remain = inFrames - discard
                if (remain > 0) {
                    inBuf.copyInto(inBuf, 0, discard * ch, inFrames * ch)
                }
                inFrames = remain
                analysisPos -= discard
            }
            return outFrames
        }

        private fun findBestOffset(nominal: Int): Int {
            val minPos = max(0, nominal - searchRadius)
            val maxPos = min(inFrames - winFrames, nominal + searchRadius)
            if (minPos >= maxPos) return nominal.coerceIn(0, max(0, inFrames - winFrames))

            var bestPos = nominal.coerceIn(minPos, maxPos)
            var bestScore = Double.NEGATIVE_INFINITY

            var pos = minPos
            while (pos <= maxPos) {
                val score = similarityScore(pos)
                if (score > bestScore) {
                    bestScore = score
                    bestPos = pos
                }
                pos += 2
            }

            val refineStart = max(minPos, bestPos - 1)
            val refineEnd = min(maxPos, bestPos + 1)
            for (cand in refineStart..refineEnd) {
                val score = similarityScore(cand)
                if (score > bestScore) {
                    bestScore = score
                    bestPos = cand
                }
            }
            return bestPos
        }

        private fun similarityScore(startFrame: Int): Double {
            val ch = channels
            val localIn = inBuf
            val localRef = refMono
            var dot = 0.0
            var candEnergy = 0.0
            var f = 0
            // Subsample by 2 for fast cross-correlation without sacrificing phase alignment.
            if (ch == 2) {
                while (f < synHop) {
                    val base = (startFrame + f) shl 1
                    val mono = 0.5 * (localIn[base].toDouble() + localIn[base + 1].toDouble())
                    val ref = localRef[f].toDouble()
                    dot += mono * ref
                    candEnergy += mono * mono
                    f += 2
                }
            } else {
                val invCh = 1.0 / ch
                while (f < synHop) {
                    val base = (startFrame + f) * ch
                    var mono = 0.0
                    for (c in 0 until ch) {
                        mono += localIn[base + c]
                    }
                    mono *= invCh
                    val ref = localRef[f].toDouble()
                    dot += mono * ref
                    candEnergy += mono * mono
                    f += 2
                }
            }
            val denom = kotlin.math.sqrt(candEnergy + 1e-12)
            return dot / denom
        }
    }

    companion object {
        const val MIN_RATE: Float = 0.5f
        const val MAX_RATE: Float = 2.0f
        const val DEFAULT_RATE: Float = 1.0f
        private const val SETTLED: Float = 0.001f

        fun computeEffectivePitch(
            speed: Float,
            pitch: Float,
            linkPitchToSpeed: Boolean,
            isSpeech: Boolean,
        ): Float = when {
            isSpeech -> DEFAULT_RATE
            linkPitchToSpeed -> speed.coerceIn(MIN_RATE, MAX_RATE)
            else -> pitch.coerceIn(MIN_RATE, MAX_RATE)
        }
    }
}
