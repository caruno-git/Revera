/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.local

import java.io.File
import java.io.RandomAccessFile
import java.util.Base64
import java.util.Locale

internal class MutableAudioTags(
    var title: String = "",
    var artist: String = "",
    var album: String = "",
    var albumArtist: String = "",
    var trackNumber: Int = 0,
    var year: Int? = null,
    var durationMs: Long = 0L,
    var codec: String = "",
    var sampleRateHz: Int = 0,
    var bitDepth: Int = 0,
    var bitrateKbps: Int = 0,
    var coverArt: ByteArray? = null,
)

/**
 * Pure-JVM header and metadata parsers for OGG Vorbis, Opus, M4A/MP4, and raw ADTS AAC containers.
 */
internal object DesktopContainerParsers {
    private const val MAX_OGG_HEADER_SCAN = 256 * 1024
    private const val MAX_OGG_TAIL_SCAN = 65_536
    private const val MAX_MP4_BOX_READ = 8 * 1024 * 1024

    private val ADTS_SAMPLE_RATES = intArrayOf(
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000,
        24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350,
    )

    fun parseOggOrOpus(file: File, tags: MutableAudioTags, wantCover: Boolean) {
        val fileLength = file.length()
        if (fileLength < 28L) return

        val packets = ArrayList<ByteArray>()
        var currentPacket = ArrayList<ByteArray>()
        RandomAccessFile(file, "r").use { raf ->
            val limit = minOf(fileLength, MAX_OGG_HEADER_SCAN.toLong())
            while (raf.filePointer + 27L <= limit && packets.size < 2) {
                val hdr = ByteArray(27)
                raf.readFully(hdr)
                if (hdr[0] != 'O'.code.toByte() || hdr[1] != 'g'.code.toByte() ||
                    hdr[2] != 'g'.code.toByte() || hdr[3] != 'S'.code.toByte()
                ) {
                    break
                }
                val segCount = hdr[26].toInt() and 0xFF
                if (raf.filePointer + segCount > limit) break
                val segTable = ByteArray(segCount)
                raf.readFully(segTable)
                for (i in 0 until segCount) {
                    val segLen = segTable[i].toInt() and 0xFF
                    if (raf.filePointer + segLen > limit) break
                    val chunk = ByteArray(segLen)
                    if (segLen > 0) raf.readFully(chunk)
                    currentPacket.add(chunk)
                    if (segLen < 255) {
                        packets.add(concatBytes(currentPacket))
                        currentPacket = ArrayList()
                        if (packets.size >= 2) break
                    }
                }
            }

            val idPacket = packets.getOrNull(0) ?: return
            var isOpus = false
            var opusPreSkip = 0L
            when {
                idPacket.size >= 30 && matchesAscii(idPacket, 0, "\u0001vorbis") -> {
                    tags.codec = "VORBIS"
                    tags.sampleRateHz = readLe32(idPacket, 12)
                    val nominalBitrate = readLe32(idPacket, 20)
                    if (nominalBitrate > 0) {
                        tags.bitrateKbps = nominalBitrate / 1000
                    }
                }
                idPacket.size >= 19 && matchesAscii(idPacket, 0, "OpusHead") -> {
                    isOpus = true
                    tags.codec = "OPUS"
                    tags.sampleRateHz = 48_000
                    opusPreSkip = (readLe16(idPacket, 10) and 0xFFFF).toLong()
                }
                else -> return
            }

            val commentPacket = packets.getOrNull(1)
            if (commentPacket != null) {
                when {
                    matchesAscii(commentPacket, 0, "\u0003vorbis") -> {
                        parseVorbisComments(commentPacket, 7, tags, wantCover)
                    }
                    matchesAscii(commentPacket, 0, "OpusTags") -> {
                        parseVorbisComments(commentPacket, 8, tags, wantCover)
                    }
                }
            }

            val tailLen = minOf(fileLength, MAX_OGG_TAIL_SCAN.toLong()).toInt()
            raf.seek(fileLength - tailLen)
            val tail = ByteArray(tailLen)
            raf.readFully(tail)
            val lastGranule = findLastOggGranule(tail)
            if (lastGranule > 0L && tags.sampleRateHz > 0) {
                val samples = if (isOpus) (lastGranule - opusPreSkip).coerceAtLeast(0L) else lastGranule
                tags.durationMs = (samples * 1000L) / tags.sampleRateHz.toLong()
                if (tags.bitrateKbps <= 0 && tags.durationMs > 0L) {
                    tags.bitrateKbps = ((fileLength * 8L) / tags.durationMs).toInt()
                }
            }
        }
    }

    fun parseMp4(file: File, tags: MutableAudioTags, wantCover: Boolean) {
        val fileLength = file.length()
        if (fileLength < 16L) return
        tags.codec = "AAC"
        RandomAccessFile(file, "r").use { raf ->
            walkMp4Boxes(raf, 0L, fileLength, tags, wantCover)
        }
        if (tags.bitrateKbps <= 0 && tags.durationMs > 0L) {
            tags.bitrateKbps = ((fileLength * 8L) / tags.durationMs).toInt()
        }
    }

    fun parseAdtsAac(file: File, tags: MutableAudioTags) {
        val fileLength = file.length()
        if (fileLength < 7L) return
        tags.codec = "AAC"
        RandomAccessFile(file, "r").use { raf ->
            val scanLen = minOf(fileLength, 32 * 1024L).toInt()
            val buf = ByteArray(scanLen)
            raf.readFully(buf)
            var offset = 0
            if (scanLen >= 10 && matchesAscii(buf, 0, "ID3")) {
                val id3Size = ((buf[6].toInt() and 0x7F) shl 21) or
                    ((buf[7].toInt() and 0x7F) shl 14) or
                    ((buf[8].toInt() and 0x7F) shl 7) or
                    (buf[9].toInt() and 0x7F)
                offset = (10 + id3Size).coerceAtMost(scanLen)
            }
            var frames = 0
            var totalFrameBytes = 0L
            while (offset + 7 <= scanLen) {
                val b0 = buf[offset].toInt() and 0xFF
                val b1 = buf[offset + 1].toInt() and 0xFF
                if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) {
                    offset++
                    continue
                }
                val b2 = buf[offset + 2].toInt() and 0xFF
                val sampleIdx = (b2 ushr 2) and 0x0F
                val frameLen = (((buf[offset + 3].toInt() and 0x03) shl 11) or
                    ((buf[offset + 4].toInt() and 0xFF) shl 3) or
                    ((buf[offset + 5].toInt() and 0xE0) ushr 5))
                if (frameLen < 7 || sampleIdx !in ADTS_SAMPLE_RATES.indices) break
                if (tags.sampleRateHz == 0) {
                    tags.sampleRateHz = ADTS_SAMPLE_RATES[sampleIdx]
                }
                frames++
                totalFrameBytes += frameLen.toLong()
                offset += frameLen
                if (frames >= 20) break
            }
            if (frames > 0 && tags.sampleRateHz > 0) {
                val avgFrameBytes = totalFrameBytes.toDouble() / frames.toDouble()
                val estFrames = (fileLength.toDouble() / avgFrameBytes)
                val durationSec = (estFrames * 1024.0) / tags.sampleRateHz.toDouble()
                tags.durationMs = (durationSec * 1000.0).toLong()
                if (tags.durationMs > 0L) {
                    tags.bitrateKbps = ((fileLength * 8L) / tags.durationMs).toInt()
                }
            }
        }
    }

    fun parseVorbisComments(
        payload: ByteArray,
        startOffset: Int,
        tags: MutableAudioTags,
        wantCover: Boolean,
    ) {
        var pos = startOffset
        if (pos + 8 > payload.size) return
        val vendorLen = readLe32(payload, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > payload.size) return
        pos += vendorLen
        val count = readLe32(payload, pos)
        pos += 4
        if (count < 0 || count > 4096) return
        repeat(count) {
            if (pos + 4 > payload.size) return
            val len = readLe32(payload, pos)
            pos += 4
            if (len < 0 || pos + len > payload.size) return
            val raw = String(payload, pos, len, Charsets.UTF_8)
            pos += len
            val eq = raw.indexOf('=')
            if (eq <= 0) return@repeat
            val key = raw.substring(0, eq).uppercase(Locale.ROOT)
            val value = raw.substring(eq + 1).trim()
            if (value.isEmpty()) return@repeat
            when (key) {
                "TITLE" -> if (tags.title.isEmpty()) tags.title = value
                "ARTIST" -> if (tags.artist.isEmpty()) tags.artist = value
                "ALBUM" -> if (tags.album.isEmpty()) tags.album = value
                "ALBUMARTIST", "ALBUM ARTIST" -> if (tags.albumArtist.isEmpty()) tags.albumArtist = value
                "TRACKNUMBER" -> if (tags.trackNumber == 0) {
                    tags.trackNumber = value.substringBefore('/').toIntOrNull() ?: 0
                }
                "DATE", "YEAR" -> if (tags.year == null) {
                    tags.year = value.take(4).toIntOrNull()
                }
                "METADATA_BLOCK_PICTURE" -> if (wantCover && tags.coverArt == null) {
                    runCatching { Base64.getMimeDecoder().decode(value) }.getOrNull()?.let { pic ->
                        extractFlacPictureBytes(pic)?.let { tags.coverArt = it }
                    }
                }
            }
        }
    }

    fun extractFlacPictureBytes(payload: ByteArray): ByteArray? {
        if (payload.size < 32) return null
        var pos = 4 // Skip picture type.
        val mimeLen = readBe32(payload, pos)
        pos += 4
        if (mimeLen < 0 || pos + mimeLen + 4 > payload.size) return null
        pos += mimeLen
        val descLen = readBe32(payload, pos)
        pos += 4
        if (descLen < 0 || pos + descLen + 20 > payload.size) return null
        pos += descLen + 16 // Skip width, height, depth, indexed colors.
        val dataLen = readBe32(payload, pos)
        pos += 4
        if (dataLen <= 0 || pos + dataLen > payload.size) return null
        return payload.copyOfRange(pos, pos + dataLen)
    }

    private fun walkMp4Boxes(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        tags: MutableAudioTags,
        wantCover: Boolean,
    ) {
        var pos = start
        val header = ByteArray(8)
        while (pos + 8L <= end) {
            raf.seek(pos)
            raf.readFully(header)
            var boxSize = readBe32Unsigned(header, 0)
            val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
            var headerSize = 8L
            if (boxSize == 1L) {
                if (pos + 16L > end) break
                val ext = ByteArray(8)
                raf.readFully(ext)
                boxSize = readBe64(ext, 0)
                headerSize = 16L
            } else if (boxSize == 0L) {
                boxSize = end - pos
            }
            if (boxSize < headerSize || pos + boxSize > end) break
            val contentStart = pos + headerSize
            val contentEnd = pos + boxSize
            val contentSize = contentEnd - contentStart

            when (boxType) {
                "moov", "trak", "mdia", "minf", "stbl", "udta" -> {
                    walkMp4Boxes(raf, contentStart, contentEnd, tags, wantCover)
                }
                "meta" -> {
                    if (contentSize > 4L) {
                        walkMp4Boxes(raf, contentStart + 4L, contentEnd, tags, wantCover)
                    }
                }
                "ilst" -> parseMp4Ilst(raf, contentStart, contentEnd, tags, wantCover)
                "mvhd" -> parseMp4Mvhd(raf, contentStart, contentSize, tags)
                "stsd" -> parseMp4Stsd(raf, contentStart, contentSize, tags)
            }
            pos = contentEnd
        }
    }

    private fun parseMp4Mvhd(raf: RandomAccessFile, start: Long, size: Long, tags: MutableAudioTags) {
        if (size < 24L || size > MAX_MP4_BOX_READ) return
        val buf = ByteArray(minOf(size, 40L).toInt())
        raf.seek(start)
        raf.readFully(buf)
        val version = buf[0].toInt() and 0xFF
        val timescale: Long
        val duration: Long
        if (version == 0 && buf.size >= 20) {
            timescale = readBe32Unsigned(buf, 12)
            duration = readBe32Unsigned(buf, 16)
        } else if (version == 1 && buf.size >= 32) {
            timescale = readBe32Unsigned(buf, 20)
            duration = readBe64(buf, 24)
        } else {
            return
        }
        if (timescale > 0L && duration > 0L && tags.durationMs == 0L) {
            tags.durationMs = (duration * 1000L) / timescale
        }
    }

    private fun parseMp4Stsd(raf: RandomAccessFile, start: Long, size: Long, tags: MutableAudioTags) {
        if (size < 44L || size > MAX_MP4_BOX_READ) return
        val buf = ByteArray(minOf(size, 64L).toInt())
        raf.seek(start)
        raf.readFully(buf)
        val codecTag = String(buf, 12, 4, Charsets.ISO_8859_1)
        when (codecTag) {
            "alac" -> tags.codec = "ALAC"
            "fLaC" -> tags.codec = "FLAC"
            "mp4a" -> tags.codec = "AAC"
            "Opus" -> tags.codec = "OPUS"
        }
        if (buf.size >= 44) {
            val sampleSize = readBe16(buf, 34)
            val sampleRate = readBe16(buf, 40)
            if (sampleRate in 8_000..768_000 && tags.sampleRateHz == 0) {
                tags.sampleRateHz = sampleRate
            }
            if (sampleSize in 8..32 && tags.codec in setOf("ALAC", "FLAC")) {
                tags.bitDepth = sampleSize
            }
        }
    }

    private fun parseMp4Ilst(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        tags: MutableAudioTags,
        wantCover: Boolean,
    ) {
        var pos = start
        val header = ByteArray(8)
        while (pos + 8L <= end) {
            raf.seek(pos)
            raf.readFully(header)
            val atomSize = readBe32Unsigned(header, 0)
            val atomType = String(header, 4, 4, Charsets.ISO_8859_1)
            if (atomSize < 8L || pos + atomSize > end) break
            val dataBytes = readIlstDataAtom(raf, pos + 8L, pos + atomSize)
            if (dataBytes != null) {
                applyIlstAtom(atomType, dataBytes, tags, wantCover)
            }
            pos += atomSize
        }
    }

    private fun readIlstDataAtom(raf: RandomAccessFile, start: Long, end: Long): ByteArray? {
        var pos = start
        val header = ByteArray(8)
        while (pos + 8L <= end) {
            raf.seek(pos)
            raf.readFully(header)
            val size = readBe32Unsigned(header, 0)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            if (size < 8L || pos + size > end) break
            if (type == "data" && size > 16L && size <= MAX_MP4_BOX_READ) {
                val payloadLen = (size - 16L).toInt()
                val payload = ByteArray(payloadLen)
                raf.seek(pos + 16L)
                raf.readFully(payload)
                return payload
            }
            pos += size
        }
        return null
    }

    private fun applyIlstAtom(
        atomType: String,
        payload: ByteArray,
        tags: MutableAudioTags,
        wantCover: Boolean,
    ) {
        when (atomType) {
            "\u00A9nam" -> tags.title = String(payload, Charsets.UTF_8).trim()
            "\u00A9ART" -> tags.artist = String(payload, Charsets.UTF_8).trim()
            "\u00A9alb" -> tags.album = String(payload, Charsets.UTF_8).trim()
            "aART" -> tags.albumArtist = String(payload, Charsets.UTF_8).trim()
            "\u00A9day" -> tags.year = String(payload, Charsets.UTF_8).trim().take(4).toIntOrNull()
            "trkn" -> if (payload.size >= 4) {
                tags.trackNumber = readBe16(payload, 2)
            }
            "covr" -> if (wantCover && payload.isNotEmpty()) {
                tags.coverArt = payload
            }
        }
    }

    private fun findLastOggGranule(tail: ByteArray): Long {
        for (i in tail.size - 14 downTo 0) {
            if (tail[i] == 'O'.code.toByte() &&
                tail[i + 1] == 'g'.code.toByte() &&
                tail[i + 2] == 'g'.code.toByte() &&
                tail[i + 3] == 'S'.code.toByte()
            ) {
                val granule = readLe64(tail, i + 6)
                if (granule >= 0L) return granule
            }
        }
        return -1L
    }

    private fun concatBytes(chunks: List<ByteArray>): ByteArray {
        val total = chunks.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    fun matchesAscii(buf: ByteArray, offset: Int, expected: String): Boolean {
        if (offset < 0 || offset + expected.length > buf.size) return false
        for (i in expected.indices) {
            if ((buf[offset + i].toInt() and 0xFF) != expected[i].code) return false
        }
        return true
    }

    fun readLe16(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    fun readLe32(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)

    fun readLe64(buf: ByteArray, off: Int): Long {
        var result = 0L
        for (i in 0 until 8) {
            result = result or ((buf[off + i].toLong() and 0xFFL) shl (8 * i))
        }
        return result
    }

    fun readBe16(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

    fun readBe32(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF) shl 24) or
            ((buf[off + 1].toInt() and 0xFF) shl 16) or
            ((buf[off + 2].toInt() and 0xFF) shl 8) or
            (buf[off + 3].toInt() and 0xFF)

    fun readBe32Unsigned(buf: ByteArray, off: Int): Long = readBe32(buf, off).toLong() and 0xFFFFFFFFL

    fun readBe64(buf: ByteArray, off: Int): Long {
        var result = 0L
        for (i in 0 until 8) {
            result = (result shl 8) or (buf[off + i].toLong() and 0xFFL)
        }
        return result
    }
}
