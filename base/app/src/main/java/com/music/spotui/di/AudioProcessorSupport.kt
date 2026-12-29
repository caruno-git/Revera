package com.music.spotui.di

import androidx.media3.common.C
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.roundToInt

/** Shared zero-allocation PCM format, buffer-copy, and limiter constants for local DSP stages. */
internal object AudioProcessorSupport {
    const val PCM_16_SCALE = 32768.0
    const val PCM_16_SCALE_F = 32768f
    const val PCM_16_INV_SCALE = 1.0 / 32768.0
    const val PCM_16_INV_SCALE_F = 1f / 32768f

    /** -0.1 dBFS peak limiter ceiling. */
    const val LIMITER_CEILING = 0.9886
    const val LIMITER_CEILING_F = 0.9886f

    const val DENORMAL_FLOOR_D = 1e-18
    const val DENORMAL_FLOOR_F = 1e-18f

    fun isSupportedPcmEncoding(encoding: Int): Boolean =
        encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT

    fun bytesPerSample(isFloat: Boolean): Int = if (isFloat) 4 else 2

    fun doubleToPcm16(sample: Double): Short =
        (sample * PCM_16_SCALE).roundToInt().coerceIn(-32768, 32767).toShort()

    fun floatToPcm16(sample: Float): Short =
        (sample * PCM_16_SCALE_F).roundToInt().coerceIn(-32768, 32767).toShort()

    fun expSmoothingFactor(timeConstantSec: Double, sampleRate: Int): Double =
        1.0 - exp(-1.0 / (timeConstantSec * sampleRate))

    fun expSmoothingFactorF(timeConstantSec: Float, sampleRate: Int): Float =
        1f - exp(-1f / (timeConstantSec * sampleRate))

    /** Copies [byteCount] bytes from [input] into [output], preserving [input]'s original limit. */
    fun copySlice(input: ByteBuffer, output: ByteBuffer, byteCount: Int) {
        val originalLimit = input.limit()
        input.limit(input.position() + byteCount)
        output.put(input)
        input.limit(originalLimit)
    }
}
