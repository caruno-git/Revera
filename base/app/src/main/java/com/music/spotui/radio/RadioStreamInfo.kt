package com.music.spotui.radio

import android.net.Uri
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * What the station playing really answered, for the "Stats for nerds": the HTTP response of its stream
 * (headers, the address after redirects) and how many bytes of it came in. Filled by the player's own
 * data source while it opens and reads the stream (see ExtStreamCache), so everything here is what the
 * player got, never what the directory says. Nothing is stored for anything but a Live Radio station.
 */
object RadioStreamInfo {
    /** One HTTP answer: the address asked, the address that answered (after redirects) and its headers, names lower-cased. */
    class Response(val requested: String, val resolved: String, val headers: Map<String, String>)

    /** The address the player was handed for the station (its stream, or for HLS its playlist); "" when none plays. */
    @Volatile private var mainUrl: String = ""
    @Volatile private var mainUri: Uri? = null
    /** The answer to [mainUrl] (the stream itself, or the HLS playlist); null until the player opened it. */
    @Volatile var main: Response? = null
        private set
    /** The latest answer to any other request of the stream (an HLS media playlist or segment). */
    @Volatile var latest: Response? = null
        private set
    private val received = AtomicLong(0)
    @Volatile private var counting = false

    /** A station starts: what was kept of the one before is dropped. */
    fun begin(streamUrl: String) {
        mainUrl = streamUrl
        mainUri = null
        main = null
        latest = null
        received.set(0)
        counting = false
        synchronized(samples) { samples.clear() }
        lastKbps = null
    }

    /** Nothing from a station is kept (anything else plays). */
    fun end() = begin("")

    /** The player opened [requested] (answered by [resolved] with [headers]); called on its loading thread. */
    fun opened(requested: Uri, resolved: Uri?, headers: Map<String, List<String>>) {
        val url = mainUrl
        if (url.isEmpty()) return
        val scheme = requested.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return
        val requestedStr = requested.toString()
        val answer = Response(
            requestedStr, (resolved ?: requested).toString(),
            headers.entries.mapNotNull { (k, v) -> k?.lowercase(Locale.ROOT)?.let { it to v.joinToString(", ") } }.toMap(),
        )
        if (requestedStr == url) {
            // A new connection to the stream (a reconnect too): its bytes are counted from its start.
            mainUri = requested
            main = answer
            received.set(0)
            counting = true
        } else latest = answer
    }

    /** The player read [n] bytes of what it opened last. Hot path: one volatile read when nothing counts. */
    fun read(requested: Uri, n: Int) {
        if (counting && n > 0 && (requested === mainUri || requested.toString() == mainUrl)) received.addAndGet(n.toLong())
    }

    /** Bytes of the station's stream read since it opened (a progressive stream; an HLS one is not counted). */
    fun bytes(): Long = received.get()

    // ── Measured bitrate ───────────────────────────────────────────────────────────────────────────
    private class Sample(val bytes: Long, val bufferedMs: Long)
    private val samples = ArrayDeque<Sample>()
    private const val WINDOW_MS_MIN = 8_000L
    private const val SAMPLES_MAX = 120
    @Volatile private var lastKbps: Int? = null

    /**
     * Bit rate the stream really delivers, in kbit/s: the bytes that came in over the stretch of sound they
     * made, taken between the oldest sample still kept and now ([bufferedMs] is how much sound has been
     * received so far, as the player counts it), so the burst a player takes when it starts does not skew it.
     * Null while less than [WINDOW_MS_MIN] of sound has come in since the first sample. Call on one thread (the
     * stats sheet's); the bytes include what the server interleaves (ICY titles), a percent or so.
     */
    fun measure(bufferedMs: Long): Int? {
        val now = Sample(bytes(), bufferedMs)
        synchronized(samples) {
            val first = samples.firstOrNull()
            // A new connection (bytes start over) or the buffer going back: measured from scratch.
            if (first != null && (now.bytes < first.bytes || now.bufferedMs < first.bufferedMs)) { samples.clear(); lastKbps = null }
            samples.addLast(now)
            while (samples.size > SAMPLES_MAX) samples.removeFirst()
            val oldest = samples.first()
            val ms = now.bufferedMs - oldest.bufferedMs
            if (ms >= WINDOW_MS_MIN && now.bytes > oldest.bytes) {
                lastKbps = ((now.bytes - oldest.bytes) * 8 / ms).toInt()
            }
        }
        return lastKbps
    }

    /** The bit rate [measure] gave last, null until it has had enough sound. */
    fun measured(): Int? = lastKbps

    /** Case-insensitive header of the stream's own answer, or null. */
    fun header(name: String): String? = (main ?: latest)?.headers?.get(name.lowercase(Locale.ROOT))
}
