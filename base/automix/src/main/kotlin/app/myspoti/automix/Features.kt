/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Frame features of a song, from its mid (L+R)/2 and side (L-R)/2 signals at [RATE] Hz.
 * Onset frames are [HOP] samples apart ([FPS] per second).
 */
class Features private constructor(
    /** Spectral flux on log bands, all bands. */
    val onset: FloatArray,
    /** Spectral flux of the bands under 150 Hz (kicks, 808s). */
    val bassOnset: FloatArray,
    /** Band levels in dB per onset frame: low (< 180 Hz), mid (180 Hz – 2.5 kHz), high (> 2.5 kHz), all. */
    val lowDb: FloatArray, val midDb: FloatArray, val highDb: FloatArray, val rmsDb: FloatArray,
    /** Level in dB per onset frame of the band where two bass lines mask each other ([SegueTuning.BASS_LOW_HZ] to [SegueTuning.BASS_HIGH_HZ]). */
    val bassDb: FloatArray,
    /** Pitch-class profile, 12 values per chroma frame ([CHROMA_HOP] samples apart). */
    val chroma: Array<FloatArray>,
    /** Voice-band (300 Hz – 3.4 kHz) level of the mid signal over the side signal, in dB per chroma frame. */
    val centre: FloatArray,
    /** True when the song has a side signal at all (not mono): [centre] means something only then. */
    val stereo: Boolean,
    val durationSec: Double,
) {
    val frames get() = onset.size

    companion object {
        const val RATE = 22050
        const val HOP = 256
        const val N = 1024
        const val CHROMA_N = 4096
        const val CHROMA_HOP = 2048
        const val FPS = RATE.toDouble() / HOP
        const val CHROMA_FPS = RATE.toDouble() / CHROMA_HOP
        const val LOW_HZ = 180.0
        const val HIGH_HZ = 2500.0
        private const val BANDS = 40
        private const val POWER_NORM = N * N / 32.0
        // FFT tables and windows are immutable; every worker owns only its scratch buffers.
        private val onsetFft = Fft(N)
        private val chromaFft = Fft(CHROMA_N)
        private val onsetWindow = hann(N)
        private val chromaWindow = hann(CHROMA_N)
        private const val BIN_HZ = RATE.toDouble() / N
        private const val INV_POWER_NORM = 1.0 / POWER_NORM
        private const val FLUX_SCALE = 1000.0 / (N / 4.0)
        private const val CHROMA_SCALE = 100.0 / (CHROMA_N / 4.0)
        private val edges = IntArray(BANDS + 1) { i ->
            val hz = 30.0 * (10_000.0 / 30.0).pow(i.toDouble() / BANDS)
            (hz / BIN_HZ).roundToInt().coerceIn(1, N / 2)
        }.also { e ->
            for (i in 1..BANDS) if (e[i] <= e[i - 1]) e[i] = minOf(e[i - 1] + 1, N / 2)
        }
        private val bassBands = (0 until BANDS).count { edges[it + 1] * BIN_HZ <= 150.0 }.coerceAtLeast(2)
        private val lowBin = (LOW_HZ / BIN_HZ).toInt()
        private val highBin = (HIGH_HZ / BIN_HZ).toInt()
        private val bassFrom = ceil(app.myspoti.automix.segue.SegueTuning.BASS_LOW_HZ / BIN_HZ).toInt().coerceAtLeast(1)
        private val bassTo = floor(app.myspoti.automix.segue.SegueTuning.BASS_HIGH_HZ / BIN_HZ).toInt()
        private const val CHROMA_BIN_HZ = RATE.toDouble() / CHROMA_N
        private val chromaFirst = (65.0 / CHROMA_BIN_HZ).toInt()
        private val chromaLast = (2100.0 / CHROMA_BIN_HZ).toInt()
        private val chromaPc = IntArray(chromaLast + 1) { k ->
            if (k < chromaFirst) -1 else Math.floorMod((12 * log2(k * CHROMA_BIN_HZ / 440.0)).roundToInt() + 9, 12)
        }
        private val voiceLo = (300 / CHROMA_BIN_HZ).toInt()
        private val voiceHi = (3400 / CHROMA_BIN_HZ).toInt()

        /**
         * [threads] is the total worker budget, including the chroma task and the calling thread.
         * [length]: the samples of [mid] and [side] that are the song (the decoder's buffers are
         * longer, and a copy to size took a second song's worth of memory: reported OOM).
         */
        fun of(mid: FloatArray, side: FloatArray?, cancelled: () -> Boolean = { false }, threads: Int = 1, length: Int = mid.size): Features {
            if (cancelled()) throw InterruptedException("analysis cancelled")
            val frames = max(1, (length - N) / HOP + 1)
            val budget = max(1, threads)
            var chromaResult: Triple<Array<FloatArray>, FloatArray, Boolean>? = null

            if (RustDsp.isAvailable) {
                var nativeOnsets: RustDsp.OnsetFeatures? = null
                parallel(2, minOf(2, budget)) { task ->
                    if (task == 0) {
                        chromaResult = chromaAndCentre(mid, side, cancelled, length)
                    } else {
                        if (cancelled()) throw InterruptedException("analysis cancelled")
                        nativeOnsets = RustDsp.onsetFeatures(
                            mid = mid,
                            length = length,
                            bassLowHz = app.myspoti.automix.segue.SegueTuning.BASS_LOW_HZ,
                            bassHighHz = app.myspoti.automix.segue.SegueTuning.BASS_HIGH_HZ,
                        )
                        if (cancelled()) throw InterruptedException("analysis cancelled")
                    }
                }
                val unpacked = nativeOnsets
                if (unpacked != null && unpacked.onset.size == frames) {
                    val (chroma, centre, stereo) = checkNotNull(chromaResult) { "chroma task did not produce a result" }
                    return Features(
                        unpacked.onset, unpacked.bassOnset, unpacked.lowDb, unpacked.midDb,
                        unpacked.highDb, unpacked.rmsDb, unpacked.bassDb, chroma, centre, stereo,
                        length.toDouble() / RATE,
                    )
                }
            }

            return computeKotlin(mid, side, cancelled, budget, length, frames, chromaResult)
        }

        internal fun ofKotlin(mid: FloatArray, side: FloatArray?, cancelled: () -> Boolean = { false }, threads: Int = 1, length: Int = mid.size): Features {
            if (cancelled()) throw InterruptedException("analysis cancelled")
            return computeKotlin(mid, side, cancelled, max(1, threads), length, max(1, (length - N) / HOP + 1), null)
        }

        private fun computeKotlin(
            mid: FloatArray,
            side: FloatArray?,
            cancelled: () -> Boolean,
            budget: Int,
            length: Int,
            frames: Int,
            existingChroma: Triple<Array<FloatArray>, FloatArray, Boolean>?,
        ): Features {
            val onset = FloatArray(frames)
            val bassOnset = FloatArray(frames)
            val lowDb = FloatArray(frames); val midDb = FloatArray(frames); val highDb = FloatArray(frames); val rmsDb = FloatArray(frames); val bassDb = FloatArray(frames)
            var chromaResult = existingChroma
            if (chromaResult == null) {
                val slices = max(1, budget - 1)
                // Task 0: the chroma; tasks 1..slices: the onset frames, a slice each (from the frame before it, for the flux).
                parallel(slices + 1, budget) { task ->
                    if (task == 0) chromaResult = chromaAndCentre(mid, side, cancelled, length)
                    else computeOnsetSlice(mid, length, frames, task - 1, slices, onset, bassOnset, lowDb, midDb, highDb, rmsDb, bassDb, cancelled)
                }
            } else {
                parallel(budget, budget) { task ->
                    computeOnsetSlice(mid, length, frames, task, budget, onset, bassOnset, lowDb, midDb, highDb, rmsDb, bassDb, cancelled)
                }
            }

            val (chroma, centre, stereo) = checkNotNull(chromaResult) { "chroma task did not produce a result" }
            return Features(onset, bassOnset, lowDb, midDb, highDb, rmsDb, bassDb, chroma, centre, stereo, length.toDouble() / RATE)
        }

        private fun computeOnsetSlice(
            mid: FloatArray,
            length: Int,
            frames: Int,
            sliceIndex: Int,
            slices: Int,
            onset: FloatArray,
            bassOnset: FloatArray,
            lowDb: FloatArray,
            midDb: FloatArray,
            highDb: FloatArray,
            rmsDb: FloatArray,
            bassDb: FloatArray,
            cancelled: () -> Boolean,
        ) {
            val f0 = frames.toLong() * sliceIndex / slices
            val f1 = frames.toLong() * (sliceIndex + 1) / slices
            if (f0 >= f1) return
            val win = onsetWindow
            val fft = onsetFft
            val mag = DoubleArray(N / 2 + 1)
            val re = DoubleArray(N); val im = DoubleArray(N)
            var prev = DoubleArray(BANDS); var cur = DoubleArray(BANDS)
            for (f in max(0, f0.toInt() - 1) until f1.toInt()) {
                if (f and 1023 == 0 && cancelled()) throw InterruptedException("analysis cancelled")
                val start = f * HOP
                loadWindowedFrame(mid, start, length, win, re)
                java.util.Arrays.fill(im, 0.0)
                fft.transform(re, im)
                var low = 0.0; var mi = 0.0; var hi = 0.0; var ba = 0.0
                for (k in 1..N / 2) {
                    val rk = re[k]; val ik = im[k]
                    val p = rk * rk + ik * ik
                    mag[k] = Math.sqrt(p)
                    when { k < lowBin -> low += p; k < highBin -> mi += p; else -> hi += p }
                    if (k in bassFrom..bassTo) ba += p
                }
                // Power to dB of a full-scale sine ~ 0 dB (Hann window sum N/2, one-sided spectrum).
                lowDb[f] = db(low * INV_POWER_NORM); midDb[f] = db(mi * INV_POWER_NORM); highDb[f] = db(hi * INV_POWER_NORM); rmsDb[f] = db((low + mi + hi) * INV_POWER_NORM); bassDb[f] = db(ba * INV_POWER_NORM)
                for (b in 0 until BANDS) {
                    var s = 0.0
                    for (k in edges[b] until edges[b + 1]) s += mag[k]
                    cur[b] = ln(1.0 + FLUX_SCALE * s)
                }
                if (f > 0 && f >= f0) {
                    var all = 0.0; var bass = 0.0
                    for (b in 0 until BANDS) {
                        val d = cur[b] - prev[b]
                        if (d > 0) { all += d; if (b < bassBands) bass += d }
                    }
                    onset[f] = all.toFloat(); bassOnset[f] = bass.toFloat()
                }
                val t = prev; prev = cur; cur = t
            }
        }

        private fun loadWindowedFrame(signal: FloatArray, start: Int, length: Int, win: DoubleArray, out: DoubleArray) {
            val frameLen = win.size
            if (start + frameLen <= length) {
                for (i in 0 until frameLen) out[i] = signal[start + i] * win[i]
            } else {
                for (i in 0 until frameLen) {
                    val idx = start + i
                    out[i] = (if (idx < length) signal[idx] else 0f) * win[i]
                }
            }
        }

        private fun chromaAndCentre(mid: FloatArray, side: FloatArray?, cancelled: () -> Boolean, length: Int): Triple<Array<FloatArray>, FloatArray, Boolean> {
            val fft = chromaFft
            val win = chromaWindow
            val frames = max(1, (length - CHROMA_N) / CHROMA_HOP + 1)
            val first = chromaFirst; val last = chromaLast
            val pc = chromaPc
            val chroma = Array(frames) { FloatArray(12) }
            val centre = FloatArray(frames)
            val re = DoubleArray(CHROMA_N); val im = DoubleArray(CHROMA_N)
            // A decoder can supply a zero side buffer for a mono file: no second FFT is needed.
            val sideSignal = if (side != null) {
                var nonZero = false
                for (i in 0 until length) if (side[i] != 0f) { nonZero = true; break }
                if (nonZero) side else null
            } else null
            var sideEnergy = 0.0; var midEnergy = 0.0
            for (f in 0 until frames) {
                if (f and 255 == 0 && cancelled()) throw InterruptedException("analysis cancelled")
                val start = f * CHROMA_HOP
                loadWindowedFrame(mid, start, length, win, re)
                java.util.Arrays.fill(im, 0.0)
                fft.transform(re, im)
                val c = chroma[f]
                for (k in first..last) {
                    val rk = re[k]; val ik = im[k]
                    c[pc[k]] += ln(1.0 + CHROMA_SCALE * Math.sqrt(rk * rk + ik * ik)).toFloat()
                }
                var m = 0.0
                for (k in voiceLo..voiceHi) {
                    val rk = re[k]; val ik = im[k]
                    m += rk * rk + ik * ik
                }
                midEnergy += m
                if (sideSignal != null) {
                    loadWindowedFrame(sideSignal, start, length, win, re)
                    java.util.Arrays.fill(im, 0.0)
                    fft.transform(re, im)
                    var s = 0.0
                    for (k in voiceLo..voiceHi) {
                        val rk = re[k]; val ik = im[k]
                        s += rk * rk + ik * ik
                    }
                    sideEnergy += s
                    centre[f] = (db(m + 1e-9) - db(s + 1e-9)).toFloat()
                }
                val norm = c.max()
                if (norm > 0) for (i in 0 until 12) c[i] /= norm
            }
            // A side signal 30 dB under the mid one is a mono master: no centre measure.
            val stereo = sideSignal != null && sideEnergy > midEnergy * 1e-3
            return Triple(chroma, centre, stereo)
        }

        fun db(power: Double): Float = (10 * log10(power + 1e-12)).toFloat().coerceAtLeast(-120f)
    }
}
