package com.music.spotui.lossless

import com.music.spotui.audio.Radix2Fft
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * Clean-room spectral cutoff detector for distinguishing genuine Lossless / Hi-Res audio
 * from lossy transcodes (MP3/AAC brickwall at 16-19 kHz) or upsampled 44.1/48 kHz files.
 */
object SpectrumCheck {
    data class Result(
        val estimatedCutoffHz: Int,
        val midBandDb: Float,
        val highBandDb: Float,
        val ultrasonicBandDb: Float,
    )

    private val EMPTY_RESULT = Result(0, -120f, -120f, -120f)
    private const val LN_10 = 2.302585092994046

    fun analyzePcm(
        monoSamples: FloatArray,
        sampleRateHz: Int,
        fftSize: Int = 4096,
    ): Result {
        val n = fftSize
        require(n >= 512 && (n and (n - 1)) == 0) { "fftSize must be a power of 2 >= 512" }
        if (sampleRateHz <= 0 || monoSamples.size < n) return EMPTY_RESULT

        val fft = Radix2Fft.cached(n)
        val hann = Radix2Fft.cachedSymmetricHann(n)
        val bins = n / 2
        val avgPower = DoubleArray(bins)
        val re = FloatArray(n)
        val im = FloatArray(n)

        val hop = n / 2
        var frames = 0
        var offset = 0
        while (offset + n <= monoSamples.size) {
            for (i in 0 until n) {
                re[i] = monoSamples[offset + i] * hann[i]
            }
            im.fill(0f)
            fft.transform(re, im, inverse = false)
            for (b in 0 until bins) {
                val r = re[b].toDouble()
                val m = im[b].toDouble()
                avgPower[b] += r * r + m * m
            }
            frames++
            offset += hop
        }

        val invNorm = 1.0 / (frames.toDouble() * n.toDouble() * n.toDouble())
        for (b in 0 until bins) avgPower[b] *= invNorm

        val binHz = sampleRateHz.toDouble() / n.toDouble()
        val midDb = bandDb(avgPower, binHz, 2_000.0, 10_000.0)
        val highDb = bandDb(avgPower, binHz, 17_500.0, minOf(21_500.0, sampleRateHz * 0.48))
        val ultraDb = if (sampleRateHz >= 88_200) {
            bandDb(avgPower, binHz, 23_000.0, minOf(40_000.0, sampleRateHz * 0.46))
        } else {
            -120f
        }

        // Walk downward from Nyquist to locate where energy rises >= 42 dB above floor relative to mid-band.
        val thresholdPower = exp((midDb - 42f).toDouble() * (LN_10 / 10.0))
        var cutoffHz = 0
        val topBin = ((sampleRateHz * 0.48) / binHz).toInt().coerceAtMost(bins - 1)
        for (b in topBin downTo 1) {
            if (max(avgPower[b], 1e-12) >= thresholdPower) {
                cutoffHz = (b * binHz).toInt()
                break
            }
        }

        return Result(
            estimatedCutoffHz = cutoffHz,
            midBandDb = midDb,
            highBandDb = highDb,
            ultrasonicBandDb = ultraDb,
        )
    }

    private fun bandDb(power: DoubleArray, binHz: Double, loHz: Double, hiHz: Double): Float {
        if (hiHz <= loHz) return -120f
        val lo = (loHz / binHz).toInt().coerceIn(1, power.lastIndex)
        val hi = (hiHz / binHz).toInt().coerceIn(lo, power.lastIndex)
        var sum = 0.0
        for (b in lo..hi) sum += power[b]
        return powerToDb(sum / (hi - lo + 1))
    }

    private fun powerToDb(p: Double): Float =
        (10.0 * ln(max(p, 1e-12)) / LN_10).toFloat()
}
