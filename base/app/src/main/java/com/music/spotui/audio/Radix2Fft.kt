package com.music.spotui.audio

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shared pure-Kotlin radix-2 Cooley-Tukey FFT plan and Hann window helper used across
 * spectrum visualization, karaoke STFT, and lossless cutoff analysis.
 */
internal class Radix2Fft(val size: Int) {
    init {
        require(size >= 2 && (size and (size - 1)) == 0) {
            "FFT size must be a power of 2 >= 2"
        }
    }

    private val bitRev = IntArray(size).also { table ->
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            table[i] = j
        }
    }

    private val twiddleRe = FloatArray(size / 2) { k ->
        cos(-2.0 * PI * k / size).toFloat()
    }
    private val fwdTwiddleIm = FloatArray(size / 2) { k ->
        sin(-2.0 * PI * k / size).toFloat()
    }
    private val invTwiddleIm = FloatArray(size / 2) { k ->
        -fwdTwiddleIm[k]
    }

    /** Computes an in-place forward or normalized inverse radix-2 FFT on [re] and [im]. */
    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean = false) {
        val n = size
        require(re.size >= n && im.size >= n) { "FFT buffers must have length >= $n" }

        val rev = bitRev
        for (i in 1 until n) {
            val j = rev[i]
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }

        val twRe = twiddleRe
        val twIm = if (inverse) invTwiddleIm else fwdTwiddleIm
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val step = n / len
            var start = 0
            while (start < n) {
                var twIdx = 0
                for (k in 0 until half) {
                    val u = start + k
                    val v = u + half
                    val wRe = twRe[twIdx]
                    val wIm = twIm[twIdx]
                    val vRe = re[v] * wRe - im[v] * wIm
                    val vIm = re[v] * wIm + im[v] * wRe
                    re[v] = re[u] - vRe
                    im[v] = im[u] - vIm
                    re[u] += vRe
                    im[u] += vIm
                    twIdx += step
                }
                start += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1f / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    companion object {
        private val default4096: Radix2Fft by lazy(LazyThreadSafetyMode.PUBLICATION) { Radix2Fft(4096) }
        private val plans = ConcurrentHashMap<Int, Radix2Fft>()
        private val symmetricWindows = ConcurrentHashMap<Int, FloatArray>()

        fun cached(size: Int): Radix2Fft {
            if (size == 4096) return default4096
            plans[size]?.let { return it }
            val created = Radix2Fft(size)
            return plans.putIfAbsent(size, created) ?: created
        }

        fun cachedSymmetricHann(size: Int): FloatArray {
            symmetricWindows[size]?.let { return it }
            val created = hannWindow(size, periodic = false)
            return symmetricWindows.putIfAbsent(size, created) ?: created
        }

        /**
         * Builds a Hann window of length [size].
         * Set [periodic] = true for overlap-add STFT synthesis (denominator [size]),
         * or false for symmetric spectral analysis (denominator `[size] - 1`).
         */
        fun hannWindow(size: Int, periodic: Boolean): FloatArray {
            require(size >= 2) { "Window size must be >= 2" }
            val denom = if (periodic) size.toDouble() else (size - 1).toDouble()
            return FloatArray(size) { i ->
                (0.5 - 0.5 * cos(2.0 * PI * i / denom)).toFloat()
            }
        }
    }
}
