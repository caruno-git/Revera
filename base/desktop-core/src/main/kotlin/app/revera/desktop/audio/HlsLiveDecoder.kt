/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    private sealed interface SegmentSlot {
        class Ready(val decoder: PcmAudioDecoder) : SegmentSlot
        data object End : SegmentSlot
    }

    private val closed = AtomicBoolean(false)
    private val closeLatch = CountDownLatch(1)
    private val pendingUrls = ArrayDeque<String>()
    private val seenUrls = ArrayDeque<String>()
    private val seenSet = HashSet<String>()
    private val prefetched = ArrayBlockingQueue<SegmentSlot>(PREFETCH_SEGMENTS)

    @Volatile private var activeCall: Call? = null
    private var mediaPlaylistUrl: String = playlistUrl
    private var initSegmentBytes: ByteArray? = null
    private var isEndList: Boolean = false
    private var targetDurationMs: Long = 4_000L
    private var currentDecoder: PcmAudioDecoder? = null
    private val prefetchThread: Thread

    override val info: AudioStreamInfo

    init {
        resolveInitialPlaylist(playlistUrl)
        val first = openNextSegmentDecoder()
            ?: throw IOException("HLS playlist yielded no playable audio segments")
        currentDecoder = first
        info = first.info.copy(
            durationMs = if (isEndList) first.info.durationMs else 0L,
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
            val active = currentDecoder
            if (active != null) {
                val read = active.readFrames(outInterleavedFloat, maxFrames)
                if (read > 0) return read
                active.close()
                currentDecoder = null
            }
            val slot = try {
                prefetched.take()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return 0
            }
            when (slot) {
                is SegmentSlot.Ready -> {
                    if (closed.get()) {
                        runCatching { slot.decoder.close() }
                        return 0
                    }
                    currentDecoder = slot.decoder
                }
                SegmentSlot.End -> return 0
            }
        }
        return 0
    }

    override fun seekMs(positionMs: Long): Boolean = false

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            closeLatch.countDown()
            activeCall?.cancel()
            activeCall = null
            prefetchThread.interrupt()
            val drained = ArrayList<SegmentSlot>(PREFETCH_SEGMENTS + 1)
            prefetched.drainTo(drained)
            for (slot in drained) {
                if (slot is SegmentSlot.Ready) {
                    runCatching { slot.decoder.close() }
                }
            }
            prefetched.offer(SegmentSlot.End)
            try {
                currentDecoder?.close()
            } catch (_: IOException) {
                // Ignore close error on teardown.
            }
            currentDecoder = null
        }
    }

    private fun runPrefetchLoop() {
        try {
            while (!closed.get()) {
                val next = openNextSegmentDecoder()
                if (next != null) {
                    try {
                        prefetched.put(SegmentSlot.Ready(next))
                    } catch (_: InterruptedException) {
                        runCatching { next.close() }
                        return
                    }
                    if (closed.get()) return
                    continue
                }
                if (isEndList || closed.get()) return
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
            while (!prefetched.offer(SegmentSlot.End)) {
                val dropped = prefetched.poll()
                if (dropped is SegmentSlot.Ready) {
                    runCatching { dropped.decoder.close() }
                }
                if (closed.get()) break
            }
        }
    }

    private fun resolveInitialPlaylist(url: String) {
        val text = fetchText(url)
        val variant = pickBestVariantUrl(url, text)
        if (variant != null) {
            mediaPlaylistUrl = variant
            val mediaText = fetchText(variant)
            parseMediaPlaylist(variant, mediaText)
        } else {
            mediaPlaylistUrl = url
            parseMediaPlaylist(url, text)
        }
    }

    private fun refreshMediaPlaylist() {
        val text = fetchText(mediaPlaylistUrl)
        parseMediaPlaylist(mediaPlaylistUrl, text)
    }

    private fun parseMediaPlaylist(baseUrl: String, text: String) {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        var mapUrl: String? = null
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-ENDLIST") -> isEndList = true
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    val secs = line.substringAfter(':').trim().toLongOrNull()
                    if (secs != null && secs > 0L) {
                        targetDurationMs = secs * 1000L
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
        if (mapUrl != null && initSegmentBytes == null) {
            initSegmentBytes = fetchBytes(mapUrl)
        }
    }

    private fun openNextSegmentDecoder(): PcmAudioDecoder? {
        while (!closed.get() && pendingUrls.isNotEmpty()) {
            val segUrl = pendingUrls.removeFirst()
            val raw = try {
                fetchBytes(segUrl)
            } catch (_: IOException) {
                continue
            }
            if (raw.isEmpty()) continue
            val decoder = decodeSegmentBytes(raw, segUrl)
            if (decoder != null) {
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

    private fun fetchText(url: String): String = String(fetchBytes(url), Charsets.UTF_8)

    private fun fetchBytes(url: String): ByteArray {
        if (closed.get()) throw IOException("HLS decoder closed")
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val call = httpClient.newCall(reqBuilder.build())
        activeCall = call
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
            if (activeCall === call) activeCall = null
        }
    }

    companion object {
        private const val MAX_SEEN_SEGMENTS = 128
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

/**
 * Extracts elementary ADTS AAC or MPEG Layer 1-3 audio payloads from 188-byte MPEG-TS segments.
 */
object MpegTsAudioExtractor {
    private const val PACKET_SIZE = 188
    private const val SYNC_BYTE = 0x47
    private const val STREAM_MPEG1_AUDIO = 0x03
    private const val STREAM_MPEG2_AUDIO = 0x04
    private const val STREAM_AAC_ADTS = 0x0F
    private const val STREAM_AAC_LATM = 0x11

    data class ExtractedAudio(
        val payload: ByteArray,
        val extensionHint: String,
    )

    fun isTransportStream(bytes: ByteArray): Boolean {
        if (bytes.size < PACKET_SIZE) return false
        if ((bytes[0].toInt() and 0xFF) != SYNC_BYTE) return false
        return bytes.size < PACKET_SIZE * 2 || (bytes[PACKET_SIZE].toInt() and 0xFF) == SYNC_BYTE
    }

    fun extractAudioPayload(tsBytes: ByteArray): ExtractedAudio? {
        if (!isTransportStream(tsBytes)) return null
        var pmtPid = -1
        var audioPid = -1
        var audioStreamType = -1
        val out = ByteArrayOutputStream()

        var pos = 0
        while (pos + PACKET_SIZE <= tsBytes.size) {
            if ((tsBytes[pos].toInt() and 0xFF) != SYNC_BYTE) {
                pos++
                continue
            }
            val pusi = (tsBytes[pos + 1].toInt() and 0x40) != 0
            val pid = ((tsBytes[pos + 1].toInt() and 0x1F) shl 8) or (tsBytes[pos + 2].toInt() and 0xFF)
            val afc = (tsBytes[pos + 3].toInt() ushr 4) and 0x03
            val hasPayload = (afc and 0x01) != 0
            if (!hasPayload) {
                pos += PACKET_SIZE
                continue
            }
            var payloadOff = pos + 4
            if ((afc and 0x02) != 0) {
                val adaptLen = tsBytes[payloadOff].toInt() and 0xFF
                payloadOff += 1 + adaptLen
            }
            val packetEnd = pos + PACKET_SIZE
            if (payloadOff < packetEnd) {
                if (pid == 0 && pmtPid < 0) {
                    pmtPid = parsePatPmtPid(tsBytes, payloadOff, packetEnd, pusi)
                } else if (pid == pmtPid && audioPid < 0) {
                    val found = parsePmtAudioPid(tsBytes, payloadOff, packetEnd, pusi)
                    if (found != null) {
                        audioPid = found.first
                        audioStreamType = found.second
                    }
                } else if (pid == audioPid) {
                    writePesPayload(tsBytes, payloadOff, packetEnd, pusi, out)
                }
            }
            pos += PACKET_SIZE
        }

        if (out.size() == 0) return null
        val hint = when (audioStreamType) {
            STREAM_MPEG1_AUDIO, STREAM_MPEG2_AUDIO -> "mp3"
            else -> "aac"
        }
        return ExtractedAudio(out.toByteArray(), hint)
    }

    private fun parsePatPmtPid(buf: ByteArray, start: Int, end: Int, pusi: Boolean): Int {
        var off = start
        if (pusi) {
            val pointer = buf[off].toInt() and 0xFF
            off += 1 + pointer
        }
        if (off + 12 > end) return -1
        val sectionLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
        val entriesEnd = minOf(end, off + 3 + sectionLen - 4)
        var cursor = off + 8
        while (cursor + 4 <= entriesEnd) {
            val programNum = ((buf[cursor].toInt() and 0xFF) shl 8) or (buf[cursor + 1].toInt() and 0xFF)
            val pid = ((buf[cursor + 2].toInt() and 0x1F) shl 8) or (buf[cursor + 3].toInt() and 0xFF)
            if (programNum != 0) return pid
            cursor += 4
        }
        return -1
    }

    private fun parsePmtAudioPid(buf: ByteArray, start: Int, end: Int, pusi: Boolean): Pair<Int, Int>? {
        var off = start
        if (pusi) {
            val pointer = buf[off].toInt() and 0xFF
            off += 1 + pointer
        }
        if (off + 12 > end) return null
        val sectionLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
        val progInfoLen = ((buf[off + 10].toInt() and 0x0F) shl 8) or (buf[off + 11].toInt() and 0xFF)
        val sectionEnd = minOf(end, off + 3 + sectionLen - 4)
        var cursor = off + 12 + progInfoLen
        while (cursor + 5 <= sectionEnd) {
            val streamType = buf[cursor].toInt() and 0xFF
            val esPid = ((buf[cursor + 1].toInt() and 0x1F) shl 8) or (buf[cursor + 2].toInt() and 0xFF)
            val esInfoLen = ((buf[cursor + 3].toInt() and 0x0F) shl 8) or (buf[cursor + 4].toInt() and 0xFF)
            if (streamType == STREAM_AAC_ADTS ||
                streamType == STREAM_AAC_LATM ||
                streamType == STREAM_MPEG1_AUDIO ||
                streamType == STREAM_MPEG2_AUDIO
            ) {
                return esPid to streamType
            }
            cursor += 5 + esInfoLen
        }
        return null
    }

    private fun writePesPayload(
        buf: ByteArray,
        start: Int,
        end: Int,
        pusi: Boolean,
        out: ByteArrayOutputStream,
    ) {
        var off = start
        if (pusi) {
            if (off + 9 > end) return
            val hasStartCode = buf[off] == 0.toByte() && buf[off + 1] == 0.toByte() && buf[off + 2] == 1.toByte()
            if (hasStartCode) {
                val pesHeaderLen = buf[off + 8].toInt() and 0xFF
                off += 9 + pesHeaderLen
            }
        }
        if (off < end) {
            out.write(buf, off, end - off)
        }
    }
}
