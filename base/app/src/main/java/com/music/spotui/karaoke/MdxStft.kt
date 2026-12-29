package com.music.spotui.karaoke

import com.music.spotui.audio.Radix2Fft

/**
 * Clean-room Short-Time Fourier Transform (STFT / iSTFT) with Hann windowing
 * and overlap-add synthesis. Can feed an MDX-Net ONNX vocal separator or run
 * lightweight spectral masking directly on CPU.
 */
class MdxStft(
    val fftSize: Int = 2048,
    val hopSize: Int = 512,
) {
    init {
        require(fftSize >= 256 && (fftSize and (fftSize - 1)) == 0) {
            "fftSize must be a power of 2 >= 256"
        }
        require(hopSize in 1..fftSize) { "hopSize must be in 1..fftSize" }
    }

    val freqBins: Int = fftSize / 2 + 1

    private val fft = Radix2Fft(fftSize)
    private val window = Radix2Fft.hannWindow(fftSize, periodic = true)
    private val windowSq = FloatArray(fftSize) { i ->
        val w = window[i]
        w * w
    }

    data class Spectrogram(
        val frames: Int,
        val bins: Int,
        val real: FloatArray, // [frame * bins + bin]
        val imag: FloatArray, // [frame * bins + bin]
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Spectrogram) return false
            return frames == other.frames &&
                bins == other.bins &&
                real.contentEquals(other.real) &&
                imag.contentEquals(other.imag)
        }

        override fun hashCode(): Int {
            var result = frames
            result = 31 * result + bins
            result = 31 * result + real.contentHashCode()
            result = 31 * result + imag.contentHashCode()
            return result
        }
    }

    fun stft(samples: FloatArray): Spectrogram {
        if (samples.isEmpty()) return Spectrogram(0, freqBins, FloatArray(0), FloatArray(0))
        val pad = fftSize / 2
        val paddedSize = samples.size + pad * 2
        val numFrames = ((paddedSize - fftSize) / hopSize) + 1
        val outRe = FloatArray(numFrames * freqBins)
        val outIm = FloatArray(numFrames * freqBins)
        val re = FloatArray(fftSize)
        val im = FloatArray(fftSize)
        val win = window

        for (f in 0 until numFrames) {
            val srcStart = f * hopSize - pad
            if (srcStart >= 0 && srcStart + fftSize <= samples.size) {
                for (i in 0 until fftSize) {
                    re[i] = samples[srcStart + i] * win[i]
                }
            } else {
                val validStart = maxOf(0, -srcStart).coerceAtMost(fftSize)
                val validEnd = minOf(fftSize, samples.size - srcStart).coerceAtLeast(validStart)
                if (validStart > 0) re.fill(0f, 0, validStart)
                for (i in validStart until validEnd) {
                    re[i] = samples[srcStart + i] * win[i]
                }
                if (validEnd < fftSize) re.fill(0f, validEnd, fftSize)
            }
            im.fill(0f)
            fft.transform(re, im, inverse = false)
            val base = f * freqBins
            re.copyInto(outRe, destinationOffset = base, startIndex = 0, endIndex = freqBins)
            im.copyInto(outIm, destinationOffset = base, startIndex = 0, endIndex = freqBins)
        }
        return Spectrogram(numFrames, freqBins, outRe, outIm)
    }

    fun istft(spec: Spectrogram, expectedLength: Int): FloatArray {
        if (spec.frames == 0 || expectedLength <= 0) return FloatArray(0)
        val pad = fftSize / 2
        val result = FloatArray(expectedLength)
        val norm = FloatArray(expectedLength)
        val re = FloatArray(fftSize)
        val im = FloatArray(fftSize)
        val win = window
        val winSq = windowSq
        val halfFft = fftSize / 2

        for (f in 0 until spec.frames) {
            val base = f * spec.bins
            spec.real.copyInto(re, destinationOffset = 0, startIndex = base, endIndex = base + freqBins)
            spec.imag.copyInto(im, destinationOffset = 0, startIndex = base, endIndex = base + freqBins)
            // Mirror positive frequencies to enforce a real-valued time-domain signal.
            for (b in 1 until halfFft) {
                re[fftSize - b] = re[b]
                im[fftSize - b] = -im[b]
            }
            fft.transform(re, im, inverse = true)
            val dstStart = f * hopSize - pad
            val iStart = maxOf(0, -dstStart)
            val iEnd = minOf(fftSize, expectedLength - dstStart)
            for (i in iStart until iEnd) {
                val dst = dstStart + i
                result[dst] += re[i] * win[i]
                norm[dst] += winSq[i]
            }
        }

        for (i in 0 until expectedLength) {
            val d = norm[i]
            if (d > 1e-6f) result[i] /= d
        }
        return result
    }
}
