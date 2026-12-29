// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.net.Uri
import androidx.media3.common.C
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.PlayableMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Arrays
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * One audio file on the CDN, cut the way the Web Player fetched it: the first request is
 * `bytes=0-{offset-1}` (ftyp + moov + sidx, 1292 bytes in audio-init, 2026-11-10), then exactly one
 * seektable segment per request (NATIVE-PLAYBACK.md section 6). [uri] is a private scheme: the
 * tokenised CDN URL never reaches Media3 (its errors and logs print the URI).
 */
internal class CdnItem(val media: PlayableMedia, private val http: Http, private val log: (String) -> Unit) {
    val uri: Uri = Uri.parse("myspoti-cdn://audio/${media.fileId}")

    /** Chunk starts: 0, the first segment's offset, every next segment, then the file's end. */
    private val bounds: LongArray = buildList {
        add(0L)
        if (media.firstSegmentOffset > 0) add(media.firstSegmentOffset)
        media.segments.forEach { if (it.byteRange.first > last()) add(it.byteRange.first) }
        media.segments.lastOrNull()?.let { add(it.byteRange.last + 1) }
    }.toLongArray()

    /** File size from the seektable, or [C.LENGTH_UNSET] without one. */
    val length: Long = if (media.segments.isEmpty()) C.LENGTH_UNSET.toLong() else bounds.last()

    private val hosts: Array<String> = Array(media.cdnUrls.size) {
        media.cdnUrls[it].substringAfter("://").substringBefore('/')
    }
    private val cdnHeadersJson: String by lazy {
        if (media.cdnHeaders.isEmpty()) "{}" else JSONObject(media.cdnHeaders).toString()
    }

    // Keep the single bounded response, not separate copies. Init and in-fragment seeks can reuse it.
    private val prefixEnd = if (length == C.LENGTH_UNSET.toLong()) 0L else bounds[minOf(2, bounds.lastIndex)]
        .takeIf { it in 1L..MAX_PREFETCH_BYTES } ?: 0L
    @Volatile private var readyPrefix: ByteArray? = null
    @Volatile var prefetchJob: Deferred<Unit>? = null
    @Volatile private var urlIndex = 0

    /** Set by the player when the item is loaded: first-bytes latency counts from there. */
    @Volatile var loadedAtMs = 0L
    val totalBytes = AtomicLong()
    val segmentsFetched = AtomicInteger()
    val fetchMs = AtomicLong()
    @Volatile var firstBytesLatencyMs = 0L

    /** The chunk holding [position]: the init chunk or one segment, as an inclusive range. */
    fun chunkAt(position: Long): LongRange {
        if (length == C.LENGTH_UNSET.toLong()) return position..Long.MAX_VALUE
        val idx = Arrays.binarySearch(bounds, position)
        val i = (if (idx >= 0) idx else -idx - 2).coerceIn(0, bounds.size - 2)
        return bounds[i] until bounds[i + 1]
    }

    /** The init chunk and first fragment, for a switch that needs no CDN round trip. */
    suspend fun prefetch() {
        if (prefixEnd == 0L || readyPrefix != null) return
        val bytes = fetch(0L until prefixEnd, prefetch = true)
        if (bytes.size.toLong() != prefixEnd) throw IOException("incorrect startup range size")
        readyPrefix = bytes
    }

    fun prefixAt(position: Long): ByteArray? = readyPrefix?.takeIf { position in 0L until it.size.toLong() }
    fun mayPrefetch(position: Long) = position in 0L until prefixEnd
    fun peekInit(): ByteArray? = readyPrefix?.let { it.copyOf(minOf(media.firstSegmentOffset, it.size.toLong()).toInt()) }
    fun widevinePsshFromPrefix(): ByteArray? = readyPrefix?.let {
        widevinePssh(it, minOf(media.firstSegmentOffset, it.size.toLong()).toInt())
    }

    /** One range from the CDN, trying the storage-resolve URLs in order from the last good one. */
    suspend fun fetch(range: LongRange, prefetch: Boolean = false): ByteArray {
        val urls = media.cdnUrls
        val n = urls.size
        val now = System.currentTimeMillis()
        val ordered = orderUrls(n, now)
        val rangeHeader = if (range.last == Long.MAX_VALUE) "bytes=${range.first}-" else "bytes=${range.first}-${range.last}"
        var last: Exception? = null
        for (i in ordered) {
            val url = urls[i]
            val host = hosts[i]
            val t0 = System.currentTimeMillis()
            val useRust = RustAudioTransport.available && range.last != Long.MAX_VALUE && now >= rustCooldownUntil
            var usedRust = false
            try {
                val body = if (useRust) {
                    try {
                        usedRust = true
                        withTimeout(RUST_TIMEOUT_MS) {
                            RustAudioTransport.fetch(url, cdnHeadersJson, range)
                        }
                    } catch (e: Exception) {
                        if (e is InterruptedException) throw e
                        if (e is CancellationException && e !is TimeoutCancellationException) throw e
                        rustCooldownUntil = System.currentTimeMillis() + RUST_COOLDOWN_MS
                        usedRust = false
                        log("rust cdn $rangeHeader failed on $host (${e.javaClass.simpleName}, ${System.currentTimeMillis() - t0} ms); falling back to http, cooldown=${RUST_COOLDOWN_MS}ms")
                        fetchViaHttp(url, rangeHeader)
                    }
                } else {
                    fetchViaHttp(url, rangeHeader)
                }
                val ms = System.currentTimeMillis() - t0
                val via = if (usedRust) "rust cdn" else "cdn"
                log("$via $rangeHeader -> ${body.size} B in $ms ms ($host${if (prefetch) ", preload" else ""})")
                if (ms > SLOW_HOST_MS && n > 1) {
                    hostPenalties[host] = System.currentTimeMillis() + PENALTY_MS
                } else {
                    hostPenalties.remove(host)
                    urlIndex = i
                }
                totalBytes.addAndGet(body.size.toLong())
                fetchMs.addAndGet(ms)
                if (range.first >= media.firstSegmentOffset && media.firstSegmentOffset > 0) segmentsFetched.incrementAndGet()
                if (firstBytesLatencyMs == 0L && loadedAtMs > 0 && !prefetch) firstBytesLatencyMs = System.currentTimeMillis() - loadedAtMs
                return body
            } catch (e: InterruptedException) {
                throw InterruptedIOException("cdn fetch interrupted")
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                hostPenalties[host] = System.currentTimeMillis() + PENALTY_MS
                log("cdn $rangeHeader failed on $host: ${e.message}")
                last = e
            }
        }
        hostPenalties.clear()
        throw IOException("every CDN URL failed for ${media.fileId}: ${last?.message}", last)
    }

    private fun orderUrls(n: Int, now: Long): IntArray {
        val ordered = IntArray(n)
        val startIdx = urlIndex
        if (n <= 1 || hostPenalties.isEmpty()) {
            for (k in 0 until n) ordered[k] = (startIdx + k) % n
            return ordered
        }
        var good = 0
        for (k in 0 until n) {
            val idx = (startIdx + k) % n
            if ((hostPenalties[hosts[idx]] ?: 0L) <= now) ordered[good++] = idx
        }
        if (good < n) {
            var bad = good
            for (k in 0 until n) {
                val idx = (startIdx + k) % n
                if ((hostPenalties[hosts[idx]] ?: 0L) > now) ordered[bad++] = idx
            }
        }
        return ordered
    }

    private suspend fun fetchViaHttp(url: String, rangeHeader: String): ByteArray =
        withTimeout(HTTP_TIMEOUT_MS) {
            val headers = if (media.cdnHeaders.isEmpty()) {
                Collections.singletonMap("range", rangeHeader)
            } else {
                LinkedHashMap<String, String>(media.cdnHeaders.size + 1).apply {
                    putAll(media.cdnHeaders)
                    put("range", rangeHeader)
                }
            }
            val res = http.request(HttpRequest("GET", url, headers))
            if (res.status != 200 && res.status != 206) throw IOException("CDN HTTP ${res.status}")
            res.body
        }

    /** Average transfer rate of the fetches so far, bits per second. */
    fun bandwidthBps(): Long = fetchMs.get().takeIf { it > 0 }?.let { totalBytes.get() * 8_000 / it } ?: 0

    companion object {
        private const val MAX_PREFETCH_BYTES = 1024L * 1024L
        private const val SLOW_HOST_MS = 5_000L
        private const val PENALTY_MS = 300_000L
        private const val RUST_TIMEOUT_MS = 4_000L
        private const val HTTP_TIMEOUT_MS = 8_000L
        private const val RUST_COOLDOWN_MS = 60_000L
        @Volatile private var rustCooldownUntil = 0L
        private val hostPenalties = ConcurrentHashMap<String, Long>()
    }
}

private const val MP4_BOX_MOOV = 0x6d6f6f76
private const val MP4_BOX_PSSH = 0x70737368
private val WIDEVINE_SYSTEM_ID = byteArrayOf(
    0xed.toByte(), 0xef.toByte(), 0x8b.toByte(), 0xa9.toByte(),
    0x79, 0xd6.toByte(), 0x4a, 0xce.toByte(),
    0xa3.toByte(), 0xc8.toByte(), 0x27, 0xdc.toByte(),
    0xd5.toByte(), 0x1d, 0x21, 0xed.toByte(),
)

/** The Widevine `pssh` box of an MP4 init chunk (moov's child), or null. */
internal fun widevinePssh(init: ByteArray, limit: Int = init.size): ByteArray? {
    fun u32(at: Int): Int = ((init[at].toInt() and 0xff) shl 24) or ((init[at + 1].toInt() and 0xff) shl 16) or
        ((init[at + 2].toInt() and 0xff) shl 8) or (init[at + 3].toInt() and 0xff)
    fun matchesWidevineId(at: Int): Boolean {
        for (i in 0 until 16) {
            if (init[at + i] != WIDEVINE_SYSTEM_ID[i]) return false
        }
        return true
    }
    fun scan(from: Int, to: Int): ByteArray? {
        var at = from
        while (at + 8 <= to) {
            val size = u32(at)
            if (size < 8 || size > to - at) return null
            when (u32(at + 4)) {
                MP4_BOX_MOOV -> scan(at + 8, at + size)?.let { return it }
                MP4_BOX_PSSH -> if (size >= 28 && matchesWidevineId(at + 12)) return init.copyOfRange(at, at + size)
            }
            at += size
        }
        return null
    }
    return scan(0, minOf(limit, init.size))
}
