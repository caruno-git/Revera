/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Base64

/**
 * Parses base64 MPEG-DASH FLAC manifests and remuxes ISOBMFF `dfLa` + `mdat` boxes
 * into a standard seekable `fLaC` stream.
 */
object DashFlacRemuxer {
    private val INIT_RE = Regex("""initialization="([^"]+)"""")
    private val MEDIA_RE = Regex("""media="([^"]+)"""")
    private val START_NUM_RE = Regex("""startNumber="(\d+)"""")
    private val BASE_URL_RE = Regex("""<BaseURL[^>]*>([^<]+)</BaseURL>""")
    private val SEG_RE = Regex("""<S\b[^>]*/?>""")
    private val REPEAT_RE = Regex("""\br="(\d+)"""")
    private val DFLA_TAG = byteArrayOf(0x64, 0x66, 0x4C, 0x61) // "dfLa"
    private val FLAC_MAGIC = byteArrayOf(0x66, 0x4C, 0x61, 0x43) // "fLaC"

    data class MpdPlan(
        val initUrl: String,
        val segmentUrls: List<String>,
    )

    fun decodeManifestText(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains("<MPD")) return trimmed
        val payload = if (trimmed.startsWith("data:", ignoreCase = true) && trimmed.contains("base64,")) {
            trimmed.substringAfter("base64,")
        } else {
            trimmed
        }
        return try {
            val decoded = String(Base64.getMimeDecoder().decode(payload), Charsets.UTF_8)
            if (decoded.contains("<MPD")) decoded else null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun parseMpd(manifestOrUri: String): MpdPlan? {
        val mpd = decodeManifestText(manifestOrUri) ?: return null
        val baseUrl = BASE_URL_RE.find(mpd)?.groupValues?.getOrNull(1)?.let(::htmlUnescape)?.trim()
        val rawInit = INIT_RE.find(mpd)?.groupValues?.getOrNull(1)?.let(::htmlUnescape) ?: return null
        val rawMedia = MEDIA_RE.find(mpd)?.groupValues?.getOrNull(1)?.let(::htmlUnescape) ?: return null
        val startNumber = START_NUM_RE.find(mpd)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val count = countSegments(mpd)
        if (count <= 0) return null

        val initUrl = resolveRelative(baseUrl, rawInit)
        val urls = ArrayList<String>(count)
        for (i in 0 until count) {
            val number = startNumber + i
            val replaced = rawMedia.replace("\$Number$", number.toString())
            urls += resolveRelative(baseUrl, replaced)
        }
        return MpdPlan(initUrl = initUrl, segmentUrls = urls)
    }

    fun extractStreamInfo(initSegment: ByteArray): ByteArray? {
        val offset = indexOfBytes(initSegment, DFLA_TAG)
        if (offset < 0 || offset + 12 > initSegment.size) return null
        // Layout: "dfLa" (4) + FullBox version/flags (4) + FLAC metadata block header (4) + STREAMINFO.
        val len = ((initSegment[offset + 9].toInt() and 0xFF) shl 16) or
            ((initSegment[offset + 10].toInt() and 0xFF) shl 8) or
            (initSegment[offset + 11].toInt() and 0xFF)
        if (len <= 0 || offset + 12 + len > initSegment.size) return null
        return initSegment.copyOfRange(offset + 12, offset + 12 + len)
    }

    fun writeMdatPayloads(segment: ByteArray, out: OutputStream): Int {
        var written = 0
        var i = 0
        while (i + 8 <= segment.size) {
            var size = ((segment[i].toLong() and 0xFFL) shl 24) or
                ((segment[i + 1].toLong() and 0xFFL) shl 16) or
                ((segment[i + 2].toLong() and 0xFFL) shl 8) or
                (segment[i + 3].toLong() and 0xFFL)
            var headerSize = 8
            if (size == 1L) {
                if (i + 16 > segment.size) break
                var extSize = 0L
                for (b in 0..7) {
                    extSize = (extSize shl 8) or (segment[i + 8 + b].toLong() and 0xFFL)
                }
                size = extSize
                headerSize = 16
            } else if (size == 0L) {
                size = (segment.size - i).toLong()
            }
            val remaining = (segment.size - i).toLong()
            if (size < headerSize || size > remaining) break
            val isMdat = segment[i + 4] == 0x6D.toByte() &&
                segment[i + 5] == 0x64.toByte() &&
                segment[i + 6] == 0x61.toByte() &&
                segment[i + 7] == 0x74.toByte()
            if (isMdat) {
                val payloadLen = (size - headerSize).toInt()
                if (payloadLen > 0) {
                    out.write(segment, i + headerSize, payloadLen)
                    written += payloadLen
                }
            }
            i += size.toInt()
        }
        return written
    }

    fun remuxSegmentsToBytes(initSegment: ByteArray, mediaSegments: List<ByteArray>): ByteArray {
        val streamInfo = extractStreamInfo(initSegment)
            ?: throw IOException("Missing dfLa STREAMINFO block in DASH init segment")
        val out = ByteArrayOutputStream()
        writeFlacHeader(out, streamInfo)
        for (segment in mediaSegments) {
            writeMdatPayloads(segment, out)
        }
        return out.toByteArray()
    }

    fun downloadAndRemux(
        manifestOrUri: String,
        headers: Map<String, String>,
        httpClient: OkHttpClient,
        destinationFile: File,
    ): File {
        val plan = parseMpd(manifestOrUri)
            ?: throw IOException("Invalid MPEG-DASH FLAC manifest")
        val initBytes = fetchBytes(httpClient, plan.initUrl, headers)
        val streamInfo = extractStreamInfo(initBytes)
            ?: throw IOException("Missing dfLa STREAMINFO block in DASH init segment")

        BufferedOutputStream(FileOutputStream(destinationFile)).use { out ->
            writeFlacHeader(out, streamInfo)
            for (segUrl in plan.segmentUrls) {
                val segBytes = fetchBytes(httpClient, segUrl, headers)
                writeMdatPayloads(segBytes, out)
            }
        }
        return destinationFile
    }

    internal fun writeFlacHeader(out: OutputStream, streamInfo: ByteArray) {
        out.write(FLAC_MAGIC)
        out.write(0x80)
        out.write((streamInfo.size ushr 16) and 0xFF)
        out.write((streamInfo.size ushr 8) and 0xFF)
        out.write(streamInfo.size and 0xFF)
        out.write(streamInfo)
    }

    private fun fetchBytes(
        httpClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
    ): ByteArray {
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("DASH segment HTTP ${response.code}")
            }
            return response.body.bytes()
        }
    }

    private fun countSegments(mpd: String): Int {
        var total = 0
        for (match in SEG_RE.findAll(mpd)) {
            val repeats = REPEAT_RE.find(match.value)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            total += 1 + repeats.coerceAtLeast(0)
        }
        return total
    }

    private fun resolveRelative(baseUrl: String?, ref: String): String {
        if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
            return ref
        }
        val parsedBase = baseUrl?.toHttpUrlOrNull() ?: return ref
        return parsedBase.resolve(ref)?.toString() ?: ref
    }

    private fun htmlUnescape(text: String): String =
        text.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
