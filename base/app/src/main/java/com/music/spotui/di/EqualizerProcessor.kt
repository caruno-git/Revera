/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/playback/EqualizerProcessor.kt at b690dc1.
 * Modified for Myspoti, 2026-10.
 *
 * Changes: the trapezoidal state-variable sections (shelves at both ends, bells between),
 * their coefficients and the gliding of a change are BitChord's; the bands are Myspoti's ten
 * (31 Hz to 16 kHz), the tone controls, balance and loudness stage are left out, the float
 * path and an exact copy when the curve is flat are added, and the limiter is a small one of
 * our own.
 */
package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/** The equalizer's bands and its ranges (see [EqualizerProcessor]). */
object EqBands {
    /** Manual EQ uses shelves at the ends. Fixed-band AutoEQ uses bells for every band. */
    val FREQUENCIES = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f)
    val COUNT = FREQUENCIES.size
    const val MIN_DB = -12f
    const val MAX_DB = 12f
    const val PREAMP_MIN_DB = -12f
    const val PREAMP_MAX_DB = 12f
}

/** A curve: the gain of each band and the preamp, in dB. Swapped whole, never changed in place. */
class EqTuning(gainsDb: FloatArray, val preampDb: Float, val fixedBands: Boolean = false) {
    val gainsDb: FloatArray = FloatArray(EqBands.COUNT) { gainsDb.getOrElse(it) { 0f }.coerceIn(EqBands.MIN_DB, EqBands.MAX_DB) }
    /** Nothing to hear: the audio passes as it came, bit for bit. */
    val flat: Boolean = abs(preampDb) < SETTLED_DB && this.gainsDb.all { abs(it) < SETTLED_DB }

    companion object {
        internal const val SETTLED_DB = 0.01f
    }
}

/** The curve the local player's equalizers follow; null: off (see EqualizerPref). Read on the audio thread. */
object Equalizer {
    @Volatile var current: EqTuning? = null
}

/**
 * The equalizer of the local player (extensions' streams, downloads, the phone's files): a
 * media3 audio processor in ExoPlayer's chain, ahead of the silence skipping and the speed. Each
 * player has its own (the fading-out copy of a crossfade too), all following [source].
 *
 * Off, or on with a flat curve (every band and the preamp at 0 dB), it copies its input as it
 * came: a lossless stream stays bit for bit what the extension gave. A change glides over a few
 * milliseconds rather than stepping (no click); a curve that would push a peak past full scale is
 * caught by a peak limiter at -0.1 dBFS rather than clipped. 16-bit and float PCM; anything else
 * passes untouched (the processor is then inactive).
 */
@UnstableApi
class EqualizerProcessor(private val source: () -> EqTuning? = { Equalizer.current }) : BaseAudioProcessor() {
    private val slots = EqBands.COUNT
    private var channels = 0
    private var sampleRate = 0
    private var float = false

    private val currentGain = FloatArray(slots)
    private var currentPreamp = 0f
    private var preampScale = 1.0
    private var targetCurve: EqTuning? = null
    private var glideFrames = 0
    private var remainingGlide = 0
    private val coefficientGain = FloatArray(slots)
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
    /** Double precision keeps the integrator's feedback accurate for bass bands at high sample rates. */
    private var state = DoubleArray(0)
    private var frame = DoubleArray(0)
    private var limiterGain = 1.0
    private var release = 0.0
    private var holdFrames = 0
    private var holdLeft = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if ((enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) || inputAudioFormat.channelCount < 1 || inputAudioFormat.sampleRate <= 0)
            return AudioProcessor.AudioFormat.NOT_SET
        return inputAudioFormat
    }

    override fun onFlush() {
        // Media3 can configure a new format while the previous stream is still draining.
        if (outputAudioFormat == AudioProcessor.AudioFormat.NOT_SET) return
        channels = inputAudioFormat.channelCount
        sampleRate = inputAudioFormat.sampleRate
        float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (state.size != channels * slots * 2) state = DoubleArray(channels * slots * 2)
        if (frame.size != channels) frame = DoubleArray(channels)
        // Held 50 ms after a peak (longer than a period of the lowest band), then back up in about 200 ms.
        holdFrames = sampleRate / 20
        release = 1.0 - kotlin.math.exp(-1.0 / (0.2 * sampleRate))
        state.fill(0.0); running.fill(false); limiterGain = 1.0; holdLeft = 0
        coefficientGain.fill(Float.NaN)
        for (i in 0 until slots) {
            warpedFrequency[i] = tan(Math.PI * EqBands.FREQUENCIES[i] / sampleRate)
        }
        // A new stream (or a seek) starts on the curve, not gliding to it.
        val t = source()?.takeUnless { it.flat }
        targetCurve = t
        coefficientMode = t?.fixedBands == true
        glideFrames = (sampleRate * GLIDE_MS / 1000).toInt().coerceAtLeast(1)
        remainingGlide = 0
        for (i in 0 until slots) currentGain[i] = t?.gainsDb?.get(i) ?: 0f
        currentPreamp = t?.preampDb ?: 0f
        preampScale = 10.0.pow(currentPreamp / 20.0)
    }

    override fun onReset() {
        channels = 0; sampleRate = 0; state = DoubleArray(0); frame = DoubleArray(0)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val target = source()?.takeUnless { it.flat }
        if (target !== targetCurve) {
            targetCurve = target
            remainingGlide = glideFrames
        }
        if (target == null && remainingGlide == 0) {
            // The exact copy: nothing heard is changed, nothing computed.
            val out = replaceOutputBuffer(inputBuffer.remaining())
            out.put(inputBuffer)
            out.flip()
            return
        }
        val bytes = if (float) 4 else 2
        val frameBytes = bytes * channels
        val frames = inputBuffer.remaining() / frameBytes
        if (frames == 0) return
        val out = replaceOutputBuffer(frames * frameBytes)
        inputBuffer.order(ByteOrder.nativeOrder())
        val gains = target?.gainsDb
        val preampTarget = target?.preampDb ?: 0f
        var left = frames
        while (left > 0) {
            if (target == null && remainingGlide == 0) {
                val originalLimit = inputBuffer.limit()
                inputBuffer.limit(inputBuffer.position() + left * frameBytes)
                out.put(inputBuffer)
                inputBuffer.limit(originalLimit)
                break
            }
            val block = min(left, GLIDE_FRAMES)
            val framesToProcess = if (remainingGlide > 0) min(block, remainingGlide) else block
            val n = prepare(target?.fixedBands ?: coefficientMode)
            repeat(framesToProcess) {
                var peak = 0.0
                for (c in 0 until channels) {
                    var s = if (float) inputBuffer.float.toDouble() else inputBuffer.short * (1.0 / 32768.0)
                    for (k in 0 until n) s = section(active[k], c, s)
                    s *= preampScale
                    frame[c] = s
                    if (abs(s) > peak) peak = abs(s)
                }
                // The limiter: down at once to what keeps this frame under the ceiling, held while
                // the peaks stay near it (a crest after another is turned down, not flattened), then
                // back up slowly.
                val need = if (peak > CEILING) CEILING / peak else 1.0
                if (peak * limiterGain > CEILING * HOLD_NEAR) holdLeft = holdFrames
                else if (holdLeft > 0) holdLeft--
                else limiterGain += (1.0 - limiterGain) * release
                limiterGain = min(need, limiterGain)
                for (c in 0 until channels) {
                    val s = frame[c] * limiterGain
                    if (float) out.putFloat(s.toFloat()) else out.putShort((s * 32768.0).roundToInt().coerceIn(-32768, 32767).toShort())
                }
            }
            flushDenormals(n)
            if (remainingGlide > 0) {
                val step = framesToProcess.toFloat() / remainingGlide
                for (i in 0 until slots) currentGain[i] += ((gains?.get(i) ?: 0f) - currentGain[i]) * step
                val nextPreamp = currentPreamp + (preampTarget - currentPreamp) * step
                if (nextPreamp != currentPreamp) {
                    currentPreamp = nextPreamp
                    preampScale = 10.0.pow(currentPreamp / 20.0)
                }
                remainingGlide -= framesToProcess
                if (target == null && remainingGlide == 0) {
                    state.fill(0.0); running.fill(false); limiterGain = 1.0; holdLeft = 0
                }
            }
            left -= framesToProcess
        }
        out.flip()
    }

    /** The coefficients of the bands that do something now; their count (indices in [active]). */
    private fun prepare(fixedBands: Boolean): Int {
        if (fixedBands != coefficientMode) {
            coefficientMode = fixedBands
            coefficientGain.fill(Float.NaN)
        }
        var n = 0
        for (i in 0 until slots) {
            // A band at or above Nyquist cannot be represented. Keep the remaining centers fixed.
            if (EqBands.FREQUENCIES[i] < sampleRate * 0.5f && abs(currentGain[i]) >= EqTuning.SETTLED_DB) {
                if (coefficientGain[i] != currentGain[i]) {
                    coefficients(i, fixedBands)
                    coefficientGain[i] = currentGain[i]
                }
                active[n++] = i
                running[i] = true
            } else if (running[i]) {
                for (c in 0 until channels) { val j = (c * slots + i) * 2; state[j] = 0.0; state[j + 1] = 0.0 }
                running[i] = false
            }
        }
        return n
    }

    private fun coefficients(i: Int, fixedBands: Boolean) {
        val a = 10.0.pow(currentGain[i] / 40.0)
        val base = warpedFrequency[i]
        val g: Double
        val k: Double
        when {
            !fixedBands && i == 0 -> { // low shelf
                g = base / sqrt(a); k = 1.0 / SHELF_Q
                m0[i] = 1.0; m1[i] = k * (a - 1.0); m2[i] = a * a - 1.0
            }
            !fixedBands && i == slots - 1 -> { // high shelf
                g = base * sqrt(a); k = 1.0 / SHELF_Q
                m0[i] = a * a; m1[i] = k * (1.0 - a) * a; m2[i] = 1.0 - a * a
            }
            else -> { // bell
                g = base; k = 1.0 / (BELL_Q * a)
                m0[i] = 1.0; m1[i] = k * (a * a - 1.0); m2[i] = 0.0
            }
        }
        val d = 1.0 / (1.0 + g * (g + k))
        a1[i] = d; a2[i] = g * d; a3[i] = g * g * d
    }

    private fun section(i: Int, c: Int, x: Double): Double {
        val j = (c * slots + i) * 2
        val ic1 = state[j]
        val ic2 = state[j + 1]
        val v3 = x - ic2
        val v1 = a1[i] * ic1 + a2[i] * v3
        val v2 = ic2 + a2[i] * ic1 + a3[i] * v3
        state[j] = 2.0 * v1 - ic1
        state[j + 1] = 2.0 * v2 - ic2
        return m0[i] * x + m1[i] * v1 + m2[i] * v2
    }

    private fun flushDenormals(n: Int) {
        for (k in 0 until n) for (c in 0 until channels) {
            val j = (c * slots + active[k]) * 2
            if (abs(state[j]) < 1e-18) state[j] = 0.0
            if (abs(state[j + 1]) < 1e-18) state[j + 1] = 0.0
        }
    }

    private companion object {
        /** Frames between two steps of a glide (about 1.5 ms at 44.1 kHz). */
        const val GLIDE_FRAMES = 64
        /** Time from a new curve to its final gains, regardless of the input buffer size. */
        const val GLIDE_MS = 45L
        /** About an octave wide. */
        const val BELL_Q = 1.41
        const val SHELF_Q = 0.707
        /** -0.1 dBFS. */
        const val CEILING = 0.9886
        /** Peaks within 0.5 dB of the ceiling keep the limiter's gain where it is. */
        const val HOLD_NEAR = 0.944
    }
}
