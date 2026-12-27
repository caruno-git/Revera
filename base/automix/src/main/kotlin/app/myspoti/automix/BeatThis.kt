/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.util.Arrays
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Beat This! small0 (CPJKU, MIT code and weights), int8 ONNX, run through ONNX Runtime: beat and
 * downbeat logits at [FPS] frames per second. The phone (onnxruntime-android) and the desktop bench
 * (onnxruntime) share this code. It decides the metrical level and the downbeats; the onset grid of
 * [BeatTracker] gives the precise beat times.
 */
class BeatThis(model: ByteArray, private val defaultThreads: Int = 4) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    // One thread per run: the song's chunks run side by side instead (a run uses a core badly on its own).
    private val session = OrtSession.SessionOptions().use { o ->
        o.setIntraOpNumThreads(1)
        o.setInterOpNumThreads(1)
        o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        env.createSession(model, o)
    }

    /** Beat and downbeat logits of mono [RATE]-Hz samples [from, to). */
    class Activations(val start: Double, val beat: FloatArray, val downbeat: FloatArray) {
        fun time(frame: Double) = start + frame / FPS
    }

    fun run(mono: FloatArray, from: Int, to: Int, cancelled: () -> Boolean = { false }, threads: Int = defaultThreads): Activations {
        val sampleCount = to - from
        require(sampleCount >= MelFrontend.FFT_N) { "audio window too short" }
        val n = 1 + sampleCount / MelFrontend.HOP
        val beat = FloatArray(n); val down = FloatArray(n)
        val starts = ArrayList<Int>()
        var start = -EDGE
        while (true) {
            starts.add(start)
            val frames = max(2 * EDGE + 1, min(CHUNK, n + EDGE - start))
            if (start + frames - EDGE >= n) break
            start += CHUNK - 2 * EDGE
        }
        parallel(starts.size, threads) { c ->
            if (cancelled()) throw InterruptedException("analysis cancelled")
            val st = starts[c]
            val frames = max(2 * EDGE + 1, min(CHUNK, n + EDGE - st))
            val flat = FloatArray(frames * MelFrontend.MELS)
            MelFrontend.fillChunk(mono, from, sampleCount, n, st, frames, flat, cancelled)
            OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), longArrayOf(1, frames.toLong(), MelFrontend.MELS.toLong())).use { input ->
                session.run(mapOf("spect" to input)).use { out ->
                    val b = (out.get("beat").get() as OnnxTensor).floatBuffer
                    val d = (out.get("downbeat").get() as OnnxTensor).floatBuffer
                    for (i in EDGE until frames - EDGE) {
                        val at = st + i
                        if (at in 0 until n) { beat[at] = b.get(i); down[at] = d.get(i) }
                    }
                }
            }
        }
        return Activations(from.toDouble() / RATE, beat, down)
    }

    override fun close() = session.close()

    companion object {
        const val RATE = MelFrontend.RATE
        const val FPS = MelFrontend.FPS
        private const val CHUNK = 768
        private const val EDGE = 6

        /** Peaks of [logits] over 0 that are the largest within ±3 frames, in seconds, parabolically refined. */
        fun peaks(a: Activations, logits: FloatArray): List<Pair<Double, Float>> {
            val out = ArrayList<Pair<Double, Float>>()
            for (i in logits.indices) {
                val v = logits[i]
                if (v <= 0f) continue
                var top = true
                for (j in max(0, i - 3)..min(logits.size - 1, i + 3)) if (logits[j] > v || (logits[j] == v && j < i)) { top = false; break }
                if (!top) continue
                val y0 = logits.getOrElse(i - 1) { v }; val y2 = logits.getOrElse(i + 1) { v }
                val den = y0 - 2 * v + y2
                val d = if (den != 0f) (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5) else 0.0
                out.add(a.time(i + d) to v)
            }
            return out
        }
    }
}

/**
 * Beat This input: Slaney-style 128-band magnitude log-mel of mono 22.05-kHz audio, 1024-point
 * FFT, hop 441 (50 frames per second), centred frames with reflected edges, log(1 + 1000 x).
 * Matches the upstream torchaudio front end (checked to 1e-4 in the earlier AutoMix work).
 */
object MelFrontend {
    const val RATE = 22050
    const val FFT_N = 1024
    const val HOP = 441
    const val MELS = 128
    const val FPS = RATE.toDouble() / HOP

    private val filters = Array(MELS) { DoubleArray(FFT_N / 2 + 1) }
    private val first = IntArray(MELS); private val last = IntArray(MELS)
    private val window = hann(FFT_N)
    private val fft = Fft(FFT_N)

    init {
        val lo = mel(30.0); val hi = mel(11000.0)
        val edges = DoubleArray(MELS + 2) { hz(lo + (hi - lo) * it / (MELS + 1)) }
        for (m in 0 until MELS) {
            first[m] = FFT_N / 2 + 1
            for (k in 0..FFT_N / 2) {
                val f = k * RATE.toDouble() / FFT_N
                filters[m][k] = max(0.0, min((f - edges[m]) / (edges[m + 1] - edges[m]), (edges[m + 2] - f) / (edges[m + 2] - edges[m + 1])))
                if (filters[m][k] > 0) { first[m] = min(first[m], k); last[m] = k + 1 }
            }
        }
    }

    private fun mel(f: Double) = if (f < 1000) f / (200.0 / 3) else 15 + ln(f / 1000) / (ln(6.4) / 27)
    private fun hz(m: Double) = if (m < 15) m * (200.0 / 3) else 1000 * Math.exp((m - 15) * (ln(6.4) / 27))

    fun spectrogram(mono: FloatArray, from: Int, to: Int, threads: Int = 1, cancelled: () -> Boolean = { false }): Array<FloatArray> {
        val n = to - from
        require(n >= FFT_N) { "audio window too short" }
        val frames = 1 + n / HOP
        val out = Array(frames) { FloatArray(MELS) }
        val parts = max(1, threads)
        parallel(parts, parts) { part -> slice(mono, from, n, out, frames * part / parts, frames * (part + 1) / parts, cancelled) }
        return out
    }

    internal fun fillChunk(
        mono: FloatArray, from: Int, n: Int, totalFrames: Int, startFrame: Int, chunkFrames: Int,
        flat: FloatArray, cancelled: () -> Boolean,
    ) {
        val re = DoubleArray(FFT_N); val im = DoubleArray(FFT_N); val mag = DoubleArray(FFT_N / 2 + 1)
        for (idx in 0 until chunkFrames) {
            val t = startFrame + idx
            if (t !in 0 until totalFrames) continue
            if (idx and 63 == 0 && cancelled()) throw InterruptedException("analysis cancelled")
            computeMelFrame(mono, from, n, t, re, im, mag, flat, idx * MELS)
        }
    }

    private fun slice(mono: FloatArray, from: Int, n: Int, out: Array<FloatArray>, t0: Int, t1: Int, cancelled: () -> Boolean) {
        val re = DoubleArray(FFT_N); val im = DoubleArray(FFT_N); val mag = DoubleArray(FFT_N / 2 + 1)
        for (t in t0 until t1) {
            if (t and 63 == 0 && cancelled()) throw InterruptedException("analysis cancelled")
            computeMelFrame(mono, from, n, t, re, im, mag, out[t], 0)
        }
    }

    private fun computeMelFrame(
        mono: FloatArray, from: Int, n: Int, frameIndex: Int,
        re: DoubleArray, im: DoubleArray, mag: DoubleArray, dest: FloatArray, destOffset: Int,
    ) {
        val halfFft = FFT_N / 2; val inv32 = 1.0 / 32.0
        val frameStart = frameIndex * HOP - halfFft
        if (frameStart >= 0 && frameStart + FFT_N <= n) {
            val srcBase = from + frameStart
            for (i in 0 until FFT_N) re[i] = mono[srcBase + i] * window[i]
        } else {
            for (i in 0 until FFT_N) {
                var at = frameStart + i
                while (at < 0 || at >= n) at = if (at < 0) -at else 2 * n - 2 - at
                re[i] = mono[from + at] * window[i]
            }
        }
        Arrays.fill(im, 0.0)
        fft.transform(re, im)
        for (k in 0..halfFft) mag[k] = sqrt(re[k] * re[k] + im[k] * im[k]) * inv32
        for (m in 0 until MELS) {
            var s = 0.0; val fm = filters[m]
            for (k in first[m] until last[m]) s += mag[k] * fm[k]
            dest[destOffset + m] = Math.log1p(1000 * s).toFloat()
        }
    }
}

private val automixPool: ThreadPoolExecutor by lazy {
    val size = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    ThreadPoolExecutor(size, size, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "automix-worker").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
}

/** Runs [task] for 0 until [count] on up to [threads] pooled threads; the first failure is thrown. */
internal fun parallel(count: Int, threads: Int, task: (Int) -> Unit) {
    if (threads <= 1 || count <= 1) { for (i in 0 until count) task(i); return }
    val next = AtomicInteger()
    val error = AtomicReference<Throwable?>()
    val aborted = AtomicBoolean(false)
    val runLoop = Runnable {
        var caughtException = false
        try {
            while (!aborted.get() && error.get() == null) {
                val i = next.getAndIncrement()
                if (i >= count) break
                task(i)
            }
        } catch (e: Exception) {
            caughtException = true; aborted.set(true); error.compareAndSet(null, e)
        } finally {
            if (!caughtException && next.get() < count && error.get() == null) aborted.set(true)
        }
    }
    val handles = List(min(threads, count) - 1) {
        val started = AtomicBoolean(false); val done = CountDownLatch(1)
        val future = automixPool.submit {
            if (!started.compareAndSet(false, true)) return@submit
            try { runLoop.run() } finally { done.countDown() }
        }
        Triple(started, done, future)
    }
    try { runLoop.run() } finally {
        for ((started, done, future) in handles) {
            if (started.compareAndSet(false, true)) future.cancel(false) else {
                done.await()
                try { future.get() } catch (e: ExecutionException) { error.compareAndSet(null, e.cause ?: e) }
            }
        }
    }
    error.get()?.let { throw it }
}
