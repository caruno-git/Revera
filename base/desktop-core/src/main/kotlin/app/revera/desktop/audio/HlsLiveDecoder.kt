/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToLong

/**
 * Continuous HLS (.m3u8) live radio and VOD decoder.
 * Resolves master -> media playlists, extracts elementary AAC/MP3 audio from MPEG-TS segments,
 * and decodes segment-by-segment seamlessly.
 */
class HlsLiveDecoder(
    playlistUrl: String,
    private val headers: Map<String, String>,
    private val httpClient: OkHttpClient,
) : PcmAudioDecoder {
    private data class VodSegment(
        val url: String,
        val startMs: Long,
        val durationMs: Long,
    )

    private sealed interface SegmentSlot {
        val generation: Long

        class Ready(override val generation: Long, val decoder: PcmAudioDecoder) : SegmentSlot
        class End(override val generation: Long) : SegmentSlot
    }

    private val closed = AtomicBoolean(false)
    private val closeLatch = CountDownLatch(1)
    private val queueLock = ReentrantLock()
    private val queueChanged = queueLock.newCondition()
    private val seekLock = Any()
    private val seekGeneration = AtomicLong(0L)
    private val pendingUrls = ArrayDeque<String>()
    private val seenUrls = ArrayDeque<String>()
    private val seenSet = HashSet<String>()
    private val vodSegments = ArrayList<VodSegment>()
    private val prefetched = ArrayBlockingQueue<SegmentSlot>(PREFETCH_SEGMENTS)

    @Volatile private var activePrefetchCall: Call? = null
    @Volatile private var activeSeekCall: Call? = null
    private var mediaPlaylistUrl: String = playlistUrl
    private var initSegmentBytes: ByteArray? = null
    private var isEndList: Boolean = false
    private var vodTotalDurationMs: Long = 0L
    private var targetDurationMs: Long = 4_000L
    private var currentDecoder: PcmAudioDecoder? = null
    private val prefetchThread: Thread

    override val info: AudioStreamInfo

    init {
        resolveInitialPlaylist(playlistUrl)
        val first = openNextSegmentDecoder(expectedGen = 0L)
            ?: throw IOException("HLS playlist yielded no playable audio segments")
        currentDecoder = first
        val resolvedDurationMs = when {
            isEndList && vodTotalDurationMs > 0L -> vodTotalDurationMs
            isEndList -> first.info.durationMs
            else -> 0L
        }
        info = first.info.copy(
            durationMs = resolvedDurationMs,
            container = "hls",
            decoderBackend = "${first.info.decoderBackend} (HLS)",
        )
        prefetchThread = Thread(::runPrefetchLoop, "revera-hls-prefetch").apply {
            isDaemon = true
            start()
        }
    }

    override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
        if (closed.get() || maxFrames <= 0) return 0
        while (!closed.get()) {
            val readFromCurrent = synchronized(seekLock) {
                val active = currentDecoder ?: return@synchronized -1
                val read = active.readFrames(outInterleavedFloat, maxFrames)
                if (read > 0) {
                    read
                } else {
                    runCatching { active.close() }
                    currentDecoder = null
                    -1
                }
            }
            if (readFromCurrent > 0) return readFromCurrent
            val slot = try {
                prefetched.take()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return 0
            }
            val curGen = seekGeneration.get()
            if (slot.generation != curGen) {
                if (slot is SegmentSlot.Ready) runCatching { slot.decoder.close() }
                continue
            }
            when (slot) {
                is SegmentSlot.Ready -> {
                    val accepted = synchronized(seekLock) {
                        if (closed.get() || slot.generation != seekGeneration.get()) {
                            false
                        } else {
                            runCatching { currentDecoder?.close() }
                            currentDecoder = slot.decoder
                            true
                        }
                    }
                    if (!accepted) {
                        runCatching { slot.decoder.close() }
                        if (closed.get()) return 0
                    }
                }
                is SegmentSlot.End -> {
                    if (slot.generation == seekGeneration.get()) return 0
                }
            }
        }
        return 0
    }

    override fun seekMs(positionMs: Long): Boolean {
        if (closed.get() || !isEndList || vodSegments.isEmpty()) return false
        val clampedMs = positionMs.coerceIn(0L, vodTotalDurationMs.coerceAtLeast(0L))
        val targetIdx = findVodSegmentIndex(clampedMs)
        val targetSeg = vodSegments[targetIdx]
        val intraSegmentMs = (clampedMs - targetSeg.startMs).coerceAtLeast(0L)

        val newGen = seekGeneration.incrementAndGet()
        activePrefetchCall?.cancel()
        queueLock.withLock {
            pendingUrls.clear()
            for (i in (targetIdx + 1) until vodSegments.size) {
                pendingUrls.addLast(vodSegments[i].url)
            }
            queueChanged.signalAll()
        }
        drainPrefetched()

        val raw = try {
            fetchBytes(targetSeg.url, isSeek = true)
        } catch (_: IOException) {
            return false
        }
        if (closed.get() || seekGeneration.get() != newGen || raw.isEmpty()) return false
        val decoded = decodeSegmentBytes(raw, targetSeg.url) ?: return false
        if (intraSegmentMs > 0L) {
            val segDur = decoded.info.durationMs
            val intraTarget = if (segDur > 0L && intraSegmentMs >= segDur) (segDur - 1L).coerceAtLeast(0L) else intraSegmentMs
            decoded.seekMs(intraTarget)
        }
        val installed = synchronized(seekLock) {
            if (closed.get() || seekGeneration.get() != newGen) {
                false
            } else {
                runCatching { currentDecoder?.close() }
                currentDecoder = decoded
                true
            }
        }
        if (!installed) {
            runCatching { decoded.close() }
            return false
        }
        return true
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            closeLatch.countDown()
            activePrefetchCall?.cancel()
            activePrefetchCall = null
            activeSeekCall?.cancel()
            activeSeekCall = null
            queueLock.withLock { queueChanged.signalAll() }
            prefetchThread.interrupt()
            drainPrefetched()
            prefetched.offer(SegmentSlot.End(seekGeneration.get()))
            synchronized(seekLock) {
                try {
                    currentDecoder?.close()
                } catch (_: IOException) {
                    // Ignore close error on teardown.
                }
                currentDecoder = null
            }
        }
    }

    private fun drainPrefetched() {
        val drained = ArrayList<SegmentSlot>(PREFETCH_SEGMENTS + 1)
        prefetched.drainTo(drained)
        for (slot in drained) {
            if (slot is SegmentSlot.Ready) {
                runCatching { slot.decoder.close() }
            }
        }
    }

    private fun offerSlot(slot: SegmentSlot, expectedGen: Long): Boolean {
        while (!closed.get() && seekGeneration.get() == expectedGen) {
            try {
                if (prefetched.offer(slot, 100L, TimeUnit.MILLISECONDS)) return true
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    private fun runPrefetchLoop() {
        try {
            while (!closed.get()) {
                val gen = seekGeneration.get()
                val next = openNextSegmentDecoder(expectedGen = gen)
                if (next != null) {
                    if (!offerSlot(SegmentSlot.Ready(gen, next), gen)) {
                        runCatching { next.close() }
                    }
                    continue
                }
                if (closed.get()) return
                if (seekGeneration.get() != gen) continue
                if (isEndList) {
                    offerSlot(SegmentSlot.End(gen), gen)
                    queueLock.withLock {
                        while (!closed.get() && seekGeneration.get() == gen && pendingUrls.isEmpty()) {
                            try {
                                queueChanged.await()
                            } catch (_: InterruptedException) {
                                return
                            }
                        }
                    }
                    continue
                }
                val waitMs = (targetDurationMs / 2L).coerceIn(500L, 4_000L)
                try {
                    closeLatch.await(waitMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    return
                }
                if (closed.get()) return
                try {
                    refreshMediaPlaylist()
                } catch (_: IOException) {
                    return
                }
            }
        } finally {
            val endSlot = SegmentSlot.End(seekGeneration.get())
            while (!prefetched.offer(endSlot)) {
                val dropped = prefetched.poll()
                if (dropped is SegmentSlot.Ready) {
                    runCatching { dropped.decoder.close() }
                }
                if (closed.get()) break
            }
        }
    }

    private fun findVodSegmentIndex(positionMs: Long): Int {
        var lo = 0
        var hi = vodSegments.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (vodSegments[mid].startMs <= positionMs) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun resolveInitialPlaylist(url: String) {
        val text = fetchText(url)
        val variant = pickBestVariantUrl(url, text)
        if (variant != null) {
            mediaPlaylistUrl = variant
            val mediaText = fetchText(variant)
            parseMediaPlaylist(variant, mediaText, initialParse = true)
        } else {
            mediaPlaylistUrl = url
            parseMediaPlaylist(url, text, initialParse = true)
        }
    }

    private fun refreshMediaPlaylist() {
        val text = fetchText(mediaPlaylistUrl)
        parseMediaPlaylist(mediaPlaylistUrl, text, initialParse = false)
    }

    private fun parseMediaPlaylist(baseUrl: String, text: String, initialParse: Boolean) {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        var mapUrl: String? = null
        var pendingExtInfMs: Long? = null
        queueLock.withLock {
            for (line in lines) {
                when {
                    line.startsWith("#EXT-X-ENDLIST") -> isEndList = true
                    line.startsWith("#EXT-X-TARGETDURATION:") -> {
                        val secs = line.substringAfter(':').trim().toLongOrNull()
                        if (secs != null && secs > 0L) {
                            targetDurationMs = secs * 1000L
                        }
                    }
                    line.startsWith("#EXTINF:") -> {
                        val secs = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                        if (secs != null && secs.isFinite() && secs > 0.0) {
                            pendingExtInfMs = (secs * 1000.0).roundToLong().coerceAtLeast(1L)
                        }
                    }
                    line.startsWith("#EXT-X-MAP:") -> {
                        val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        if (!uri.isNullOrBlank()) {
                            mapUrl = resolveUrl(baseUrl, uri)
                        }
                    }
                    !line.startsWith("#") -> {
                        val resolved = resolveUrl(baseUrl, line)
                        val segDurMs = pendingExtInfMs ?: targetDurationMs
                        pendingExtInfMs = null
                        if (initialParse && vodSegments.size < MAX_VOD_SEGMENTS) {
                            vodSegments += VodSegment(url = resolved, startMs = vodTotalDurationMs, durationMs = segDurMs)
                            vodTotalDurationMs += segDurMs
                        }
                        if (seenSet.add(resolved)) {
                            pendingUrls.addLast(resolved)
                            seenUrls.addLast(resolved)
                            while (seenUrls.size > MAX_SEEN_SEGMENTS) {
                                val oldest = seenUrls.removeFirst()
                                seenSet.remove(oldest)
                            }
                        }
                    }
                }
            }
        }
        if (mapUrl != null && initSegmentBytes == null) {
            initSegmentBytes = fetchBytes(mapUrl, isSeek = false)
        }
    }

    private fun openNextSegmentDecoder(expectedGen: Long): PcmAudioDecoder? {
        while (!closed.get() && seekGeneration.get() == expectedGen) {
            val segUrl = queueLock.withLock {
                if (pendingUrls.isNotEmpty()) pendingUrls.removeFirst() else null
            } ?: return null
            val raw = try {
                fetchBytes(segUrl, isSeek = false)
            } catch (_: IOException) {
                if (seekGeneration.get() != expectedGen) return null
                continue
            }
            if (raw.isEmpty() || seekGeneration.get() != expectedGen) continue
            val decoder = decodeSegmentBytes(raw, segUrl)
            if (decoder != null) {
                if (closed.get() || seekGeneration.get() != expectedGen) {
                    runCatching { decoder.close() }
                    return null
                }
                return decoder
            }
        }
        return null
    }

    private fun decodeSegmentBytes(raw: ByteArray, segUrl: String): PcmAudioDecoder? {
        val init = initSegmentBytes
        if (init != null) {
            val combined = ByteArray(init.size + raw.size)
            init.copyInto(combined, 0)
            raw.copyInto(combined, init.size)
            return try {
                AudioDecoderFactory.openBytes(combined, hintExt = "m4a", containerHint = "fmp4")
            } catch (_: IOException) {
                null
            }
        }
        if (MpegTsAudioExtractor.isTransportStream(raw)) {
            val extracted = MpegTsAudioExtractor.extractAudioPayload(raw)
            if (extracted != null && extracted.payload.isNotEmpty()) {
                return try {
                    AudioDecoderFactory.openBytes(
                        bytes = extracted.payload,
                        hintExt = extracted.extensionHint,
                        containerHint = "ts",
                    )
                } catch (_: IOException) {
                    null
                }
            }
        }
        val extHint = guessExtension(segUrl)
        return try {
            AudioDecoderFactory.openBytes(raw, hintExt = extHint, containerHint = extHint ?: "hls")
        } catch (_: IOException) {
            null
        }
    }

    private fun fetchText(url: String): String = String(fetchBytes(url, isSeek = false), Charsets.UTF_8)

    private fun fetchBytes(url: String, isSeek: Boolean): ByteArray {
        if (closed.get()) throw IOException("HLS decoder closed")
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val call = httpClient.newCall(reqBuilder.build())
        if (isSeek) activeSeekCall = call else activePrefetchCall = call
        if (closed.get()) {
            call.cancel()
            throw IOException("HLS decoder closed")
        }
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HLS HTTP ${response.code}")
                }
                response.body.bytes()
            }
        } finally {
            if (isSeek) {
                if (activeSeekCall === call) activeSeekCall = null
            } else {
                if (activePrefetchCall === call) activePrefetchCall = null
            }
        }
    }

    companion object {
        private const val MAX_SEEN_SEGMENTS = 128
        private const val MAX_VOD_SEGMENTS = 4096
        private const val PREFETCH_SEGMENTS = 2

        fun isHlsUrl(url: String, mimeType: String? = null): Boolean {
            val cleanUrl = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            if (cleanUrl.endsWith(".m3u8") || cleanUrl.endsWith(".m3u")) return true
            val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
            return mime.contains("mpegurl") || mime.contains("x-mpegurl")
        }

        fun pickBestVariantUrl(baseUrl: String, playlistText: String): String? {
            val lines = playlistText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            var bestUrl: String? = null
            var bestBandwidth = -1L
            var pendingBandwidth: Long? = null
            for (line in lines) {
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    pendingBandwidth = Regex("""BANDWIDTH=(\d+)""").find(line)
                        ?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                } else if (!line.startsWith("#") && pendingBandwidth != null) {
                    if (pendingBandwidth >= bestBandwidth) {
                        bestBandwidth = pendingBandwidth
                        bestUrl = resolveUrl(baseUrl, line)
                    }
                    pendingBandwidth = null
                }
            }
            return bestUrl
        }

        fun resolveUrl(baseUrl: String, ref: String): String {
            if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
                return ref
            }
            val parsed = baseUrl.toHttpUrlOrNull() ?: return ref
            return parsed.resolve(ref)?.toString() ?: ref
        }

        private fun guessExtension(url: String): String? {
            val path = url.substringBefore('?').substringBefore('#')
            val dot = path.lastIndexOf('.')
            if (dot < 0 || dot >= path.length - 1) return null
            val ext = path.substring(dot + 1).lowercase(Locale.ROOT)
            return ext.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
        }
    }
}
