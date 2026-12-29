package com.music.spotui.video

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteOrder
import java.util.Arrays
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Song time → music video time, found by aligning the two audio tracks (the clip's
 * soundtrack is the song, plus intros, skits or cuts).
 *
 * Features: spectral flux in 32 log-spaced bands (80 Hz–5 kHz), 20 ms hop, z-scored.
 * Song windows of 6 s (every 3 s) are located in the video by normalised
 * cross-correlation; a dynamic-programming pass keeps a continuous path (the video
 * only moves forward, offsets change rarely), which drops the false matches of
 * repeated choruses. Consecutive windows with the same offset form the segments.
 */
object AudioAlign {
    private const val SR = 11025
    private const val HOP = 220            // 19.95 ms
    private const val N = 1024
    private const val BANDS = 32
    private const val FRAME_S = HOP.toDouble() / SR

    data class Segment(val songStartMs: Long, val songEndMs: Long, val offsetMs: Long)

    /** Piecewise-constant map; outside the segments the nearest one applies. */
    data class TimeMap(val segments: List<Segment>, val score: Double) {
        fun toVideo(songMs: Long): Long {
            if (segments.isEmpty()) return songMs
            val s = segments.firstOrNull { songMs >= it.songStartMs && songMs < it.songEndMs }
                ?: segments.minBy { min(abs(songMs - it.songStartMs), abs(songMs - it.songEndMs)) }
            return songMs + s.offsetMs
        }

        /** Video time → song time (inverse map; in a video-only part, its nearest song time). */
        fun toSong(videoMs: Long): Long {
            if (segments.isEmpty()) return videoMs
            val s = segments.firstOrNull { videoMs - it.offsetMs >= it.songStartMs && videoMs - it.offsetMs < it.songEndMs }
                ?: segments.minBy { seg ->
                    val t = videoMs - seg.offsetMs
                    if (t < seg.songStartMs) seg.songStartMs - t else if (t >= seg.songEndMs) t - seg.songEndMs else 0L
                }
            return (videoMs - s.offsetMs).coerceIn(s.songStartMs, if (s.songEndMs == Long.MAX_VALUE) Long.MAX_VALUE else s.songEndMs - 1)
                .coerceAtLeast(0)
        }
    }

    // ── Decoding ──

    /**
     * Decodes [file] to mono float PCM at 11025 Hz, resampling on the fly (box
     * low-pass + nearest sample) so a long clip never sits in memory at 48 kHz.
     */
    fun decode(file: File, maxSeconds: Int = 0): FloatArray {
        val ex = MediaExtractor()
        var decoderToRelease: MediaCodec? = null
        var threadToStop: HandlerThread? = null
        // Set on the codec's own thread when it is released: a callback still queued then
        // must not touch a buffer of the released codec.
        var closing = false
        try {
            ex.setDataSource(file.absolutePath)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track found in ${file.name}")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val mime = requireNotNull(fmt.getString(MediaFormat.KEY_MIME)) { "Audio track missing MIME type" }
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val out = Resampler(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), decodeCapacity(durUs, maxSeconds))
            val codec = MediaCodec.createDecoderByType(mime).also { decoderToRelease = it }
            val codecName = codec.name
            // Asynchronous mode: the codec pipelines its buffers instead of answering one
            // frame per round trip (20 ms Opus frames made the synchronous loop crawl).
            val thread = HandlerThread("mv-decode").also { threadToStop = it; it.start() }
            val done = CountDownLatch(1)
            var failure: Exception? = null
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            var pcm = ShortArray(16384)
            var floatPcm = FloatArray(0)
            var inputDone = false
            val t0 = System.nanoTime()
            codec.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(c: MediaCodec, index: Int) {
                    if (inputDone || closing) return
                    if (maxSeconds > 0 && out.size() >= maxSeconds * SR) {
                        // Enough audio for a first alignment: stop here.
                        inputDone = true
                        done.countDown()
                        return
                    }
                    try {
                        val inputBuf = c.getInputBuffer(index) ?: error("Missing codec input buffer $index")
                        val n = ex.readSampleData(inputBuf, 0)
                        if (n < 0) {
                            c.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(index, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    } catch (e: Exception) {
                        failure = e
                        done.countDown()
                    }
                }

                override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    if (closing) return
                    try {
                        val outputBuf = c.getOutputBuffer(index) ?: error("Missing codec output buffer $index")
                        val bb = outputBuf.order(ByteOrder.nativeOrder())
                        bb.position(info.offset).limit(info.offset + info.size)
                        if (isFloat) {
                            val count = info.size / 4
                            if (floatPcm.size < count) floatPcm = FloatArray(count)
                            bb.asFloatBuffer().get(floatPcm, 0, count)
                            out.pushInterleavedFloat(floatPcm, count, channels)
                        } else {
                            val count = info.size / 2
                            if (pcm.size < count) pcm = ShortArray(count)
                            bb.asShortBuffer().get(pcm, 0, count)
                            out.pushInterleaved(pcm, count, channels)
                        }
                        c.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done.countDown()
                    } catch (e: Exception) {
                        failure = e
                        done.countDown()
                    }
                }

                override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) {
                    out.setRate(f.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    isFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                }

                override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                    failure = e
                    done.countDown()
                }
            }, Handler(thread.looper))
            codec.configure(fmt, null, null, 0)
            codec.start()
            if (!done.await(60, TimeUnit.SECONDS)) error("decode timeout")
            failure?.let { throw it }
            Log.i("MusicVideo", "decode $codecName: ${(System.nanoTime() - t0) / 1_000_000} ms")
            return out.result()
        } finally {
            // Released on the codec's own thread, after the callback running there: released from
            // here it unmapped the output buffer a callback was still copying (native crash,
            // SIGSEGV in memcpy under ByteBufferAsShortBuffer.get, measured on the test phone).
            val decoder = decoderToRelease
            val looper = threadToStop?.looper
            if (decoder != null && looper != null) {
                val released = CountDownLatch(1)
                Handler(looper).post {
                    closing = true
                    runCatching { decoder.stop() }
                    runCatching { decoder.release() }
                    released.countDown()
                }
                // runInterruptible may interrupt the decode wait. Do not skip extractor/thread
                // cleanup if another interrupt arrives while waiting for codec teardown.
                try {
                    released.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            } else if (decoder != null) {
                runCatching { decoder.stop() }
                runCatching { decoder.release() }
            }
            runCatching { ex.release() }
            threadToStop?.quitSafely()
        }
    }

    /** Initial PCM reservation only; output still grows if the container understates its duration. */
    internal fun decodeCapacity(durationUs: Long, maxSeconds: Int): Int {
        val ceiling = Int.MAX_VALUE - SR
        val durationSamples = if (durationUs > 0)
            (durationUs / 1_000_000.0 * SR).coerceAtMost(ceiling.toDouble()).toInt()
        else ceiling
        if (maxSeconds <= 0 && durationUs <= 0) return 1 shl 22
        val limitSamples = if (maxSeconds > 0)
            (maxSeconds.toLong() * SR).coerceAtMost(ceiling.toLong()).toInt()
        else ceiling
        return min(durationSamples, limitSamples) + SR
    }

    private class Resampler(rate: Int, capacity: Int) {
        private var a = FloatArray(capacity)
        private var n = 0
        private var step = 1.0
        private var k = 1
        private var ring = FloatArray(8)
        private var ringPos = 0
        private var sum = 0f
        private var inIndex = 0L
        private var nextOut = 0.0
        init { setRate(rate) }
        fun setRate(rate: Int) {
            if (rate <= 0) return
            step = rate.toDouble() / SR
            k = max(1, step.toInt())
            ring = FloatArray(k); ringPos = 0; sum = 0f
        }
        /** Interleaved 16-bit frames -> mono -> box low-pass -> resampled, in one tight loop. */
        fun pushInterleaved(s: ShortArray, count: Int, channels: Int) {
            if (channels <= 0) return
            val scale = 1f / (channels * 32768f)
            var i = 0
            var rp = ringPos; var sm = sum; var idx = inIndex; var nx = nextOut
            val r = ring; val kk = k
            while (i + channels <= count) {
                var acc = 0
                for (c in 0 until channels) acc += s[i + c]
                val v = acc * scale
                sm += v - r[rp]; r[rp] = v
                rp++; if (rp == kk) rp = 0
                if (idx >= nx) {
                    if (n == a.size) a = a.copyOf(a.size + a.size / 2)
                    a[n++] = sm / kk
                    nx += step
                }
                idx++
                i += channels
            }
            ringPos = rp; sum = sm; inIndex = idx; nextOut = nx
        }

        fun pushInterleavedFloat(s: FloatArray, count: Int, channels: Int) {
            if (channels <= 0) return
            val scale = 1f / channels
            var i = 0
            while (i + channels <= count) {
                var acc = 0f
                for (c in 0 until channels) acc += s[i + c]
                push(acc * scale)
                i += channels
            }
        }

        fun push(v: Float) {
            sum += v - ring[ringPos]
            ring[ringPos] = v
            ringPos++; if (ringPos == k) ringPos = 0
            if (inIndex >= nextOut) {
                if (n == a.size) a = a.copyOf(a.size + a.size / 2)
                a[n++] = sum / k
                nextOut += step
            }
            inIndex++
        }
        fun result() = a.copyOf(n)
        fun size() = n
    }

    // ── FFT (in place, radix 2, precomputed twiddle & bit-reversal tables) ──

    private class FftPlan(val n: Int) {
        private val bitRev = IntArray(n)
        private val cosFwd = DoubleArray(n / 2)
        private val sinFwd = DoubleArray(n / 2)
        private val cosInv = DoubleArray(n / 2)
        private val sinInv = DoubleArray(n / 2)

        init {
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                bitRev[i] = j
            }
            for (k in 0 until n / 2) {
                val ang = 2.0 * PI * k / n
                val c = cos(ang)
                val s = sin(ang)
                cosFwd[k] = c; sinFwd[k] = -s
                cosInv[k] = c; sinInv[k] = s
            }
        }

        fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
            for (i in 1 until n) {
                val j = bitRev[i]
                if (i < j) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            val cosTab = if (inverse) cosInv else cosFwd
            val sinTab = if (inverse) sinInv else sinFwd
            var len = 2
            while (len <= n) {
                val half = len shr 1
                val step = n / len
                var i = 0
                while (i < n) {
                    var tw = 0
                    for (k in 0 until half) {
                        val a = i + k
                        val b = a + half
                        val cr = cosTab[tw]
                        val ci = sinTab[tw]
                        val xr = re[b] * cr - im[b] * ci
                        val xi = re[b] * ci + im[b] * cr
                        re[b] = re[a] - xr; im[b] = im[a] - xi
                        re[a] += xr; im[a] += xi
                        tw += step
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inverse) {
                val invN = 1.0 / n
                for (i in 0 until n) { re[i] *= invN; im[i] *= invN }
            }
        }
    }

    private val featureFftPlan: FftPlan by lazy { FftPlan(N) }
    private val hannWindow: DoubleArray by lazy {
        DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
    }
    private val binOfBand: IntArray by lazy {
        val edges = DoubleArray(BANDS + 1) { 80.0 * (5000.0 / 80.0).pow(it.toDouble() / BANDS) }
        IntArray(N / 2 + 1) { b ->
            val f = b.toDouble() * SR / N
            var band = -1
            for (i in 0 until BANDS) if (f >= edges[i] && f < edges[i + 1]) { band = i; break }
            band
        }
    }

    // ── Features ──

    @Volatile private var nativeAvailable = true
    private val nativeLibLoaded: Boolean by lazy {
        try { System.loadLibrary("orpheon_audio"); true }
        catch (_: UnsatisfiedLinkError) { false }
        catch (_: SecurityException) { nativeAvailable = false; false }
    }

    private external fun featuresNative(samples: FloatArray): DoubleArray?

    private fun tryFeaturesNative(x: FloatArray, expectedLen: Int): DoubleArray? {
        if (!nativeAvailable) return null
        if (!nativeLibLoaded && !nativeAvailable) return null
        return try { featuresNative(x)?.takeIf { it.size == expectedLen } }
        catch (_: UnsatisfiedLinkError) { nativeAvailable = false; null }
    }

    /** [frames][BANDS] spectral flux, z-scored per band. */
    fun features(x: FloatArray): Array<DoubleArray> {
        val nf = if (x.size < N) 0 else 1 + (x.size - N) / HOP
        if (nf == 0) return emptyArray()
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Audio feature extraction interrupted")
        val flat = tryFeaturesNative(x, nf * BANDS)
        if (flat != null) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Audio feature extraction interrupted")
            return Array(nf) { fr -> flat.copyOfRange(fr * BANDS, (fr + 1) * BANDS) }
        }
        return featuresKotlin(x, nf)
    }

    internal fun featuresKotlin(x: FloatArray, nf: Int = if (x.size < N) 0 else 1 + (x.size - N) / HOP): Array<DoubleArray> {
        if (nf == 0) return emptyArray()
        val win = hannWindow
        val binOf = binOfBand
        val out = Array(nf) { DoubleArray(BANDS) }
        val re = DoubleArray(N); val im = DoubleArray(N)
        val prev = DoubleArray(BANDS)
        val e = DoubleArray(BANDS)
        for (fr in 0 until nf) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Audio feature extraction interrupted")
            val off = fr * HOP
            for (i in 0 until N) { re[i] = x[off + i] * win[i]; im[i] = 0.0 }
            featureFftPlan.transform(re, im, false)
            Arrays.fill(e, 0.0)
            for (b in 0..N / 2) { val band = binOf[b]; if (band >= 0) e[band] += re[b] * re[b] + im[b] * im[b] }
            val row = out[fr]
            for (k in 0 until BANDS) {
                val v = ln(1 + e[k] * 1e3)
                row[k] = if (fr == 0) 0.0 else v - prev[k]
                prev[k] = v
            }
        }
        val mean = DoubleArray(BANDS)
        for (f in out) {
            for (k in 0 until BANDS) mean[k] += f[k]
        }
        val invNf = 1.0 / max(1, nf)
        for (k in 0 until BANDS) mean[k] *= invNf
        val variance = DoubleArray(BANDS)
        for (f in out) {
            for (k in 0 until BANDS) {
                val d = f[k] - mean[k]
                variance[k] += d * d
            }
        }
        val invStd = DoubleArray(BANDS) { k -> 1.0 / (sqrt(variance[k] * invNf) + 1e-6) }
        for (f in out) {
            for (k in 0 until BANDS) f[k] = (f[k] - mean[k]) * invStd[k]
        }
        return out
    }

    private data class Cand(val videoFrame: Int, val score: Double)

    /** Aligns the song's audio with the video's audio. */
    suspend fun align(song: Array<DoubleArray>, video: Array<DoubleArray>): TimeMap = coroutineScope {
        currentCoroutineContext().ensureActive()
        val w = (6.0 / FRAME_S).toInt()
        val step = (3.0 / FRAME_S).toInt()
        val m = video.size
        if (song.size < w || m < w) return@coroutineScope TimeMap(emptyList(), 0.0)
        var nfft = 1; while (nfft < m + w) nfft = nfft shl 1
        val plan = FftPlan(nfft)
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        // Spectra of each video band, once.
        val refRe = Array(BANDS) { DoubleArray(nfft) }
        val refIm = Array(BANDS) { DoubleArray(nfft) }
        val nextBand = AtomicInteger(0)
        (0 until min(workers, BANDS)).map {
            async(Dispatchers.Default) {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val b = nextBand.getAndIncrement()
                    if (b >= BANDS) break
                    for (i in 0 until m) refRe[b][i] = video[i][b]
                    plan.transform(refRe[b], refIm[b], false)
                }
            }
        }.awaitAll()
        // Energy of every video window, for the normalisation.
        val cum = DoubleArray(m + 1)
        for (i in 0 until m) { var e = 0.0; for (b in 0 until BANDS) e += video[i][b] * video[i][b]; cum[i + 1] = cum[i] + e }
        val starts = (0..(song.size - w) step step).toList()
        val candsOut = arrayOfNulls<List<Cand>>(starts.size)
        val nextWindow = AtomicInteger(0)
        val scoreLen = m - w + 1
        val invVideoNorm = DoubleArray(scoreLen) { i -> 1.0 / (sqrt(max(0.0, cum[i + w] - cum[i])) + 1e-6) }
        val minDist = 1.0 / FRAME_S
        (0 until min(workers, starts.size)).map {
            async(Dispatchers.Default) {
                val wz = Array(w) { DoubleArray(BANDS) }
                val accRe = DoubleArray(nfft); val accIm = DoubleArray(nfft)
                val re = DoubleArray(nfft); val im = DoubleArray(nfft)
                val score = DoubleArray(scoreLen)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val idx = nextWindow.getAndIncrement()
                    if (idx >= starts.size) break
                    val st = starts[idx]
                    // Window, z-scored as a whole.
                    var mean = 0.0
                    for (i in 0 until w) for (b in 0 until BANDS) mean += song[st + i][b]
                    mean /= (w * BANDS)
                    var ss = 0.0
                    for (i in 0 until w) {
                        val row = wz[i]; val src = song[st + i]
                        for (b in 0 until BANDS) {
                            val d = src[b] - mean
                            row[b] = d
                            ss += d * d
                        }
                    }
                    val wn = sqrt(ss) + 1e-6
                    Arrays.fill(accRe, 0.0); Arrays.fill(accIm, 0.0)
                    for (b in 0 until BANDS) {
                        currentCoroutineContext().ensureActive()
                        Arrays.fill(re, 0.0); Arrays.fill(im, 0.0)
                        for (i in 0 until w) re[i] = wz[i][b]
                        plan.transform(re, im, false)
                        val rr = refRe[b]; val ri = refIm[b]
                        for (k in 0 until nfft) {
                            // ref * conj(win)
                            accRe[k] += rr[k] * re[k] + ri[k] * im[k]
                            accIm[k] += ri[k] * re[k] - rr[k] * im[k]
                        }
                    }
                    plan.transform(accRe, accIm, true)
                    val invWn = 1.0 / wn
                    for (i in 0 until scoreLen) {
                        score[i] = accRe[i] * invVideoNorm[i] * invWn
                    }
                    // Top 5 peaks, at least 1 s apart (linear scan, no boxed Ints or full sort).
                    val picked = ArrayList<Cand>(5)
                    repeat(5) {
                        var bestIdx = -1
                        var bestVal = Double.NEGATIVE_INFINITY
                        for (i in 0 until scoreLen) {
                            val v = score[i]
                            if (v > bestVal) {
                                var far = true
                                for (p in picked) {
                                    if (abs(p.videoFrame - i) <= minDist) { far = false; break }
                                }
                                if (far) { bestVal = v; bestIdx = i }
                            }
                        }
                        if (bestIdx >= 0) picked.add(Cand(bestIdx, bestVal))
                    }
                    candsOut[idx] = picked
                }
            }
        }.awaitAll()
        val cands = candsOut.map { it.orEmpty() }
        // Dynamic programming over the candidates: maximise the matched score, the
        // video only moves forward, offset changes cost 0.6, and up to 3 ambiguous
        // windows (repeated choruses…) may be skipped at 0.35 each.
        val tol = (0.08 / FRAME_S).toInt()
        val skip = 4
        val n = cands.size
        val best = Array(n) { DoubleArray(cands[it].size) }
        val fromI = Array(n) { IntArray(cands[it].size) { -1 } }
        val fromK = Array(n) { IntArray(cands[it].size) { -1 } }
        for (i in 0 until n) {
            for ((k, c) in cands[i].withIndex()) {
                val off = c.videoFrame - starts[i]
                var bv = c.score - (if (i == 0) 0.0 else 3.0)
                var bi = -1; var bk = -1
                for (j in max(0, i - skip) until i) {
                    for ((pk, p) in cands[j].withIndex()) {
                        if (c.videoFrame <= p.videoFrame) continue
                        val poff = p.videoFrame - starts[j]
                        val v = best[j][pk] + c.score - (if (abs(off - poff) <= tol) 0.0 else 0.6) - 0.35 * (i - j - 1)
                        if (v > bv) { bv = v; bi = j; bk = pk }
                    }
                }
                best[i][k] = bv; fromI[i][k] = bi; fromK[i][k] = bk
            }
        }
        var ei = -1; var ek = -1; var ev = Double.NEGATIVE_INFINITY
        for (i in max(0, n - skip) until n) for (k in cands[i].indices) {
            val v = best[i][k] - 0.35 * (n - 1 - i)
            if (v > ev) { ev = v; ei = i; ek = k }
        }
        val chosenIdx = ArrayList<Int>(); val chosen = ArrayList<Cand>()
        while (ei >= 0) {
            chosenIdx.add(ei); chosen.add(cands[ei][ek])
            val pi = fromI[ei][ek]; val pk = fromK[ei][ek]
            ei = pi; ek = pk
        }
        chosenIdx.reverse(); chosen.reverse()
        val avg = if (chosen.isEmpty()) 0.0 else chosen.map { it.score }.average() * chosen.size / n
        // Segments of equal offset.
        val segs = ArrayList<Segment>()
        fun offsetOf(t: Int) = chosen[t].videoFrame - starts[chosenIdx[t]]
        var segStart = 0
        for (t in 1..chosen.size) {
            if (chosen.isEmpty()) break
            if (t == chosen.size || abs(offsetOf(t) - offsetOf(segStart)) > tol) {
                val offs = (segStart until t).map { offsetOf(it) }.sorted()
                val off = offs[offs.size / 2]
                val startMs = if (segStart == 0) 0L
                    else (((starts[chosenIdx[segStart - 1]] + w + starts[chosenIdx[segStart]]) / 2.0) * FRAME_S * 1000).toLong()
                val endMs = if (t == chosen.size) Long.MAX_VALUE
                    else (((starts[chosenIdx[t - 1]] + w + starts[chosenIdx[t]]) / 2.0) * FRAME_S * 1000).toLong()
                segs.add(Segment(startMs, endMs, (off * FRAME_S * 1000).toLong()))
                segStart = t
            }
        }
        TimeMap(segs, avg)
    }
}
