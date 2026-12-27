package com.music.spotui.data.offline

/*
 * Ported from Spotui (https://github.com/Spotui/Spotui), GPL-3.0.
 */

import android.util.Log

/**
 * Downloads an MPEG-DASH stream of FLAC in fragmented MP4 (FLAC-in-ISOBMFF) and remuxes it
 * into a real single `.flac` file, no ffmpeg:
 *   1. take STREAMINFO from the init segment's `dfLa` box,
 *   2. concatenate every media segment's `mdat` payload (the FLAC frames),
 *   3. write `fLaC` + STREAMINFO metadata block + frames.
 * A plain container operation: the manifest is a download-source extension's `dash-flac` file
 * (one `SegmentTemplate` with `initialization`, `media` with `$Number$`, and a
 * `SegmentTimeline`), the segments are fetched with the extension's headers.
 */
internal object DashFlacRemux {
    private const val TAG = "DashFlacRemux"
    private val UA get() = OfflineDownloader.DownloadUa
    private const val PARALLEL_SEGMENTS = 3
    private val INIT_RE = Regex("initialization=\"([^\"]+)\"")
    private val MEDIA_RE = Regex("media=\"([^\"]+)\"")
    private val START_NUM_RE = Regex("startNumber=\"(\\d+)\"")
    private val SEG_RE = Regex("<S\\b[^>]*/?>")
    private val REPEAT_RE = Regex("\\br=\"(\\d+)\"")

    private data class MpdPlan(val initUrl: String, val mediaTemplate: String, val startNumber: Int, val segmentCount: Int)

    private fun parseMpd(streamUrl: String): MpdPlan? {
        val mpd = mpdFromUrl(streamUrl) ?: return null
        val initUrl = htmlUnescape(INIT_RE.find(mpd)?.groupValues?.get(1) ?: return null)
        val mediaTmpl = htmlUnescape(MEDIA_RE.find(mpd)?.groupValues?.get(1) ?: return null)
        val startNumber = START_NUM_RE.find(mpd)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val segCount = segmentCount(mpd)
        if (segCount <= 0) return null
        return MpdPlan(initUrl, mediaTmpl, startNumber, segCount)
    }

    /** [streamUrl] is either a `data:application/dash+xml;base64,…` URI or the MPD text itself. */
    fun download(streamUrl: String, outFile: java.io.File, headers: Map<String, String> = emptyMap()): Boolean = runCatching {
        val plan = parseMpd(streamUrl) ?: return false
        val initBytes = httpBytes(plan.initUrl, headers) ?: return false
        val streamInfo = flacStreamInfoFromInit(initBytes) ?: return false

        java.io.BufferedOutputStream(java.io.FileOutputStream(outFile)).use { out ->
            out.write(byteArrayOf(0x66, 0x4c, 0x61, 0x43)) // "fLaC"
            // metadata block header: last-block(0x80) | STREAMINFO(0) + 24-bit length
            out.write(0x80)
            out.write((streamInfo.size ushr 16) and 0xFF)
            out.write((streamInfo.size ushr 8) and 0xFF)
            out.write(streamInfo.size and 0xFF)
            out.write(streamInfo)
            // Three segments in flight at once, written in order.
            val pool = java.util.concurrent.Executors.newFixedThreadPool(PARALLEL_SEGMENTS)
            try {
                val numbers = (plan.startNumber until plan.startNumber + plan.segmentCount).toList()
                for (batch in numbers.chunked(PARALLEL_SEGMENTS * 2)) {
                    val parts = batch.map { n -> pool.submit<ByteArray?> { httpBytes(plan.mediaTemplate.replace("\$Number$", n.toString()), headers) } }
                    for (p in parts) writeMdatPayloads(try { p.get() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw e } ?: throw java.io.IOException("missing DASH segment"), out)
                }
            } finally {
                pool.shutdownNow()
            }
        }
        Log.d(TAG, "DASH remuxed to FLAC (${plan.segmentCount} segments)")
        true
    }.getOrElse { Log.w(TAG, "DASH remux failed: ${it.message}"); runCatching { outFile.delete() }; false }

    private fun mpdFromUrl(url: String): String? = when {
        url.startsWith("data:application/dash+xml;base64,") ->
            runCatching { String(java.util.Base64.getMimeDecoder().decode(url.substringAfter("base64,"))) }.getOrNull()
        url.contains("<MPD") -> url
        else -> null
    }

    /** Segment count from a SegmentTimeline (`<S d= r=/>`; r is a repeat count). */
    private fun segmentCount(mpd: String): Int {
        var total = 0
        for (m in SEG_RE.findAll(mpd)) {
            total += 1 + (REPEAT_RE.find(m.value)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
        }
        return total
    }

    @Volatile private var nativeAvailable = true
    private val nativeLibLoaded: Boolean by lazy {
        try {
            System.loadLibrary("orpheon_audio")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            nativeAvailable = false
            false
        }
    }

    private external fun extractStreamInfoNative(init: ByteArray): ByteArray?
    private external fun extractMdatNative(seg: ByteArray): ByteArray?

    private fun isNativeReady(): Boolean {
        if (!nativeAvailable) return false
        if (!nativeLibLoaded && !nativeAvailable) return false
        return true
    }

    /** Pull the 34-byte STREAMINFO out of an init segment's `dfLa` box. */
    internal fun flacStreamInfoFromInit(init: ByteArray): ByteArray? {
        if (isNativeReady()) {
            val nativeResult = try {
                extractStreamInfoNative(init)
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
                null
            }
            if (nativeResult != null && nativeResult.isNotEmpty()) {
                return nativeResult
            }
        }
        return flacStreamInfoFromInitKotlin(init)
    }

    internal fun flacStreamInfoFromInitKotlin(init: ByteArray): ByteArray? {
        val tag = byteArrayOf(0x64, 0x66, 0x4c, 0x61) // "dfLa"
        val k = indexOf(init, tag)
        if (k < 0 || k + 12 > init.size) return null
        // after dfLa(4) + FullBox(4): metadata block header(4) then STREAMINFO
        val len = ((init[k + 9].toInt() and 0xFF) shl 16) or
            ((init[k + 10].toInt() and 0xFF) shl 8) or (init[k + 11].toInt() and 0xFF)
        if (len <= 0 || k + 12 + len > init.size) return null
        return init.copyOfRange(k + 12, k + 12 + len)
    }

    /** Append every `mdat` box payload (the FLAC frames) from an MP4 fragment. */
    internal fun writeMdatPayloads(seg: ByteArray, out: java.io.OutputStream) {
        if (isNativeReady()) {
            val nativePayload = try {
                extractMdatNative(seg)
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
                null
            }
            if (nativePayload != null) {
                if (nativePayload.isNotEmpty()) out.write(nativePayload)
                return
            }
        }
        writeMdatPayloadsKotlin(seg, out)
    }

    internal fun writeMdatPayloadsKotlin(seg: ByteArray, out: java.io.OutputStream) {
        var i = 0
        while (i + 8 <= seg.size) {
            var size = ((seg[i].toLong() and 0xFF) shl 24) or ((seg[i + 1].toLong() and 0xFF) shl 16) or
                ((seg[i + 2].toLong() and 0xFF) shl 8) or (seg[i + 3].toLong() and 0xFF)
            var hdr = 8
            if (size == 1L) {
                if (i + 16 > seg.size) break
                size = (0..7).fold(0L) { acc, b -> (acc shl 8) or (seg[i + 8 + b].toLong() and 0xFF) }
                hdr = 16
            } else if (size == 0L) {
                size = (seg.size - i).toLong()
            }
            val remaining = (seg.size - i).toLong()
            if (size < hdr || size > remaining) break
            if (seg[i + 4] == 0x6D.toByte() && seg[i + 5] == 0x64.toByte() &&
                seg[i + 6] == 0x61.toByte() && seg[i + 7] == 0x74.toByte() // "mdat"
            ) {
                out.write(seg, i + hdr, (size - hdr).toInt())
            }
            i += size.toInt()
        }
    }

    private fun httpBytes(url: String, headers: Map<String, String>): ByteArray? = runCatching {
        // The safe client (see MediaHttp): no local address, redirects re-checked, the extension's headers kept on its own host only.
        com.music.spotui.extensions.MediaHttp.open(url, headers = headers, fixed = mapOf("User-Agent" to UA), timeoutMs = 30_000).use { c ->
            if (c.response.code !in 200..299) null else c.response.body.bytes()
        }
    }.getOrNull()

    private fun htmlUnescape(s: String): String =
        s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
