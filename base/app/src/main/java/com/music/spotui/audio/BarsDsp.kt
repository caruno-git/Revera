package com.music.spotui.audio

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin DSP helper for spectrum bar visualizers.
 * Maps linear FFT magnitude bins into logarithmically spaced bars with
 * asymmetric attack/release smoothing and peak-hold decay.
 */
class BarsDsp(
    val barCount: Int = 32,
    private val minFreqHz: Float = 45f,
    private val maxFreqHz: Float = 14_000f,
    private val attackMs: Float = 28f,
    private val releaseMs: Float = 180f,
    private val peakHoldDecayPerSec: Float = 0.75f,
) {
    private val smoothed = FloatArray(barCount)
    private val peaks = FloatArray(barCount)
    private val invAttackMs = -1f / max(1f, attackMs)
    private val invReleaseMs = -1f / max(1f, releaseMs)
    private val barEdgesHz = FloatArray(barCount + 1).also { edges ->
        if (barCount > 0) {
            val safeMin = max(1f, minFreqHz)
            val safeMax = max(safeMin + 1f, maxFreqHz)
            val logRatio = (safeMax / safeMin).toDouble()
            for (i in 0..barCount) {
                edges[i] = (safeMin * logRatio.pow(i.toDouble() / barCount)).toFloat()
            }
        }
    }
    private val binStart = IntArray(barCount)
    private val binEnd = IntArray(barCount)
    private var cachedSampleRateHz = -1
    private var cachedFftSize = -1
    private var cachedMaxBin = -1

    fun process(
        magnitudes: FloatArray,
        sampleRateHz: Int,
        fftSize: Int,
        dtMs: Float,
        outBars: FloatArray = FloatArray(barCount),
        outPeaks: FloatArray = FloatArray(barCount),
    ): Pair<FloatArray, FloatArray> {
        processInto(magnitudes, sampleRateHz, fftSize, dtMs, outBars, outPeaks)
        return outBars to outPeaks
    }

    internal fun processInto(
        magnitudes: FloatArray,
        sampleRateHz: Int,
        fftSize: Int,
        dtMs: Float,
        outBars: FloatArray,
        outPeaks: FloatArray,
    ) {
        if (sampleRateHz <= 0 || fftSize <= 0 || barCount <= 0 || magnitudes.isEmpty()) return
        val safeDt = dtMs.coerceIn(1f, 200f)
        val attackCoeff = 1f - exp(safeDt * invAttackMs)
        val releaseCoeff = 1f - exp(safeDt * invReleaseMs)
        val maxBin = (magnitudes.size - 1).coerceAtLeast(1)

        if (sampleRateHz != cachedSampleRateHz || fftSize != cachedFftSize || maxBin != cachedMaxBin) {
            val invBinHz = fftSize.toFloat() / sampleRateHz.toFloat()
            for (i in 0 until barCount) {
                val b0 = (barEdgesHz[i] * invBinHz).roundToInt().coerceIn(1, maxBin)
                val b1 = max(b0, (barEdgesHz[i + 1] * invBinHz).roundToInt().coerceIn(1, maxBin))
                binStart[i] = b0
                binEnd[i] = b1
            }
            cachedSampleRateHz = sampleRateHz
            cachedFftSize = fftSize
            cachedMaxBin = maxBin
        }

        val peakDecayStep = peakHoldDecayPerSec * (safeDt * 0.001f)
        for (i in 0 until barCount) {
            val b0 = binStart[i]
            val b1 = binEnd[i]
            var energy = 0f
            for (b in b0..b1) {
                val m = magnitudes[b]
                if (m > energy) energy = m
            }
            // Convert linear magnitude to perceptual 0..1 bar height (-54 dB floor).
            val target = if (energy <= MIN_MAG) 0f else (1f + ln(energy) * INV_DB_RANGE).coerceIn(0f, 1f)

            val prev = smoothed[i]
            val coeff = if (target > prev) attackCoeff else releaseCoeff
            val next = prev + (target - prev) * coeff
            smoothed[i] = next
            outBars[i] = next

            val decayedPeak = max(0f, peaks[i] - peakDecayStep)
            val peak = max(next, min(1f, decayedPeak))
            peaks[i] = peak
            outPeaks[i] = peak
        }
    }

    fun reset() {
        smoothed.fill(0f)
        peaks.fill(0f)
    }

    private companion object {
        const val LN_10 = 2.3025851f
        const val INV_DB_RANGE = 20f / (LN_10 * 54f)
        // 10^(-54/20): magnitudes at or below this floor map to 0f.
        const val MIN_MAG = 0.0019952623f
    }
}
