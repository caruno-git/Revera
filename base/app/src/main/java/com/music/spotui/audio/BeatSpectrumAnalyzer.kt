package com.music.spotui.audio

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Snapshot produced by [BeatSpectrumAnalyzer] and [BeatVisualizerAudioProcessor].
 */
data class BeatSpectrumFrame(
    val bars: FloatArray,
    val peaks: FloatArray,
    val bassEnergy: Float,
    val beatPulse: Float,
    val timestampMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BeatSpectrumFrame) return false
        return bassEnergy == other.bassEnergy &&
            beatPulse == other.beatPulse &&
            timestampMs == other.timestampMs &&
            bars.contentEquals(other.bars) &&
            peaks.contentEquals(other.peaks)
    }

    override fun hashCode(): Int {
        var result = bars.contentHashCode()
        result = 31 * result + peaks.contentHashCode()
        result = 31 * result + bassEnergy.hashCode()
        result = 31 * result + beatPulse.hashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }

    companion object {
        fun empty(barCount: Int = 32): BeatSpectrumFrame = BeatSpectrumFrame(
            bars = FloatArray(barCount),
            peaks = FloatArray(barCount),
            bassEnergy = 0f,
            beatPulse = 0f,
            timestampMs = 0L,
        )
    }
}

/**
 * Clean-room radix-2 Cooley-Tukey FFT spectrum & bass-flux beat detector.
 * Zero Android dependencies so it can be unit-tested directly on JVM.
 */
class BeatSpectrumAnalyzer(
    val fftSize: Int = 1024,
    barCount: Int = 32,
) {
    init {
        require(fftSize >= 64 && (fftSize and (fftSize - 1)) == 0) {
            "fftSize must be a power of 2 >= 64"
        }
    }

    private val fft = Radix2Fft(fftSize)
    private val hann = Radix2Fft.hannWindow(fftSize, periodic = false)
    private val real = FloatArray(fftSize)
    private val imag = FloatArray(fftSize)
    private val magnitudes = FloatArray(fftSize / 2)
    private val barsDsp = BarsDsp(barCount = barCount)
    private val barCount = barCount

    private var prevBass = 0f
    private var pulse = 0f
    private var lastFrameMs = 0L

    fun analyze(
        monoSamples: FloatArray,
        sampleRateHz: Int,
        timestampMs: Long = System.currentTimeMillis(),
    ): BeatSpectrumFrame {
        val safeSampleRate = sampleRateHz.coerceAtLeast(8_000)
        val count = minOf(monoSamples.size, fftSize)
        for (i in 0 until count) {
            real[i] = monoSamples[i] * hann[i]
        }
        if (count < fftSize) {
            real.fill(0f, count, fftSize)
        }
        imag.fill(0f)

        fft.transform(real, imag, inverse = false)

        val scale = 2f / fftSize
        for (i in magnitudes.indices) {
            val r = real[i]
            val im = imag[i]
            magnitudes[i] = sqrt(r * r + im * im) * scale
        }

        val dtMs = if (lastFrameMs == 0L) 16f else (timestampMs - lastFrameMs).toFloat().coerceIn(1f, 200f)
        lastFrameMs = timestampMs

        val bars = FloatArray(barCount)
        val peaks = FloatArray(barCount)
        barsDsp.processInto(
            magnitudes = magnitudes,
            sampleRateHz = safeSampleRate,
            fftSize = fftSize,
            dtMs = dtMs,
            outBars = bars,
            outPeaks = peaks,
        )

        // Spectral-flux bass punch estimator (40-160 Hz).
        val binHz = safeSampleRate.toFloat() / fftSize
        val lo = (40f / binHz).toInt().coerceIn(1, magnitudes.lastIndex)
        val hi = (160f / binHz).toInt().coerceIn(lo, magnitudes.lastIndex)
        var bass = 0f
        for (b in lo..hi) bass += magnitudes[b]
        bass /= (hi - lo + 1)

        val flux = max(0f, bass - prevBass)
        prevBass = bass
        pulse = max(pulse * 0.86f, (flux * 4.5f).coerceIn(0f, 1f))

        return BeatSpectrumFrame(
            bars = bars,
            peaks = peaks,
            bassEnergy = bass.coerceIn(0f, 1f),
            beatPulse = pulse,
            timestampMs = timestampMs,
        )
    }

    fun reset() {
        prevBass = 0f
        pulse = 0f
        lastFrameMs = 0L
        barsDsp.reset()
    }
}
