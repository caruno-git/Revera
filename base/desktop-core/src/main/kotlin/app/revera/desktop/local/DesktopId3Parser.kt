/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.local

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * Pure-JVM ID3v2.2 / ID3v2.3 / ID3v2.4, ID3v1, and MPEG Layer III frame header + Xing VBR parser.
 */
internal object DesktopId3Parser {
    private const val MAX_METADATA_READ = 16 * 1024 * 1024

    private val MPEG1_L3_BITRATES = intArrayOf(
        0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0,
    )
    private val MPEG2_L3_BITRATES = intArrayOf(
        0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0,
    )
    private val MPEG1_SAMPLE_RATES = intArrayOf(44_100, 48_000, 32_000, 0)
    private val MPEG2_SAMPLE_RATES = intArrayOf(22_050, 24_000, 16_000, 0)
    private val MPEG25_SAMPLE_RATES = intArrayOf(11_025, 12_000, 8_000, 0)

    fun parseMp3(file: File, tags: MutableAudioTags, wantCover: Boolean) {
        val fileLen = file.length()
        if (fileLen < 16L) return
        tags.codec = "MP3"
        RandomAccessFile(file, "r").use { raf ->
            var audioOffset = 0L
            val head = ByteArray(10)
            raf.readFully(head)
            if (DesktopContainerParsers.matchesAscii(head, 0, "ID3")) {
                val major = head[3].toInt() and 0xFF
                val flags = head[5].toInt() and 0xFF
                val tagSize = readSynchsafe(head, 6)
                if (tagSize > 0 && tagSize <= MAX_METADATA_READ && 10L + tagSize <= fileLen) {
                    val body = ByteArray(tagSize)
                    raf.readFully(body)
                    parseId3v2Body(body, major, flags, tags, wantCover)
                    val footer = if ((flags and 0x10) != 0) 10L else 0L
                    audioOffset = 10L + tagSize.toLong() + footer
                }
            }
            if (!wantCover) {
                parseMpegHeader(raf, audioOffset, fileLen, tags)
                if (tags.title.isEmpty() || tags.artist.isEmpty() || tags.album.isEmpty()) {
                    parseId3v1(raf, fileLen, tags)
                }
            }
        }
    }

    fun parseEmbeddedId3Chunk(id3Bytes: ByteArray, tags: MutableAudioTags, wantCover: Boolean) {
        if (id3Bytes.size <= 10 || !DesktopContainerParsers.matchesAscii(id3Bytes, 0, "ID3")) return
        val major = id3Bytes[3].toInt() and 0xFF
        val flags = id3Bytes[5].toInt() and 0xFF
        val tagLen = readSynchsafe(id3Bytes, 6).coerceAtMost(id3Bytes.size - 10)
        if (tagLen > 0) {
            parseId3v2Body(id3Bytes.copyOfRange(10, 10 + tagLen), major, flags, tags, wantCover)
        }
    }

    fun parseId3v2Body(
        body: ByteArray,
        majorVersion: Int,
        headerFlags: Int,
        tags: MutableAudioTags,
        wantCover: Boolean,
    ) {
        var pos = 0
        if ((headerFlags and 0x40) != 0 && body.size >= 4) {
            val extSize = if (majorVersion >= 4) readSynchsafe(body, 0) else DesktopContainerParsers.readBe32(body, 0)
            pos = if (majorVersion >= 4) extSize else extSize + 4
        }
        val headerSize = if (majorVersion == 2) 6 else 10
        while (pos + headerSize <= body.size) {
            if (body[pos].toInt() == 0) break
            val frameId: String
            val frameSize: Int
            if (majorVersion == 2) {
                frameId = String(body, pos, 3, Charsets.ISO_8859_1)
                frameSize = ((body[pos + 3].toInt() and 0xFF) shl 16) or
                    ((body[pos + 4].toInt() and 0xFF) shl 8) or
                    (body[pos + 5].toInt() and 0xFF)
            } else {
                frameId = String(body, pos, 4, Charsets.ISO_8859_1)
                frameSize = if (majorVersion >= 4) {
                    readSynchsafe(body, pos + 4)
                } else {
                    DesktopContainerParsers.readBe32(body, pos + 4)
                }
            }
            pos += headerSize
            if (frameSize <= 0 || pos + frameSize > body.size) break
            when (frameId) {
                "TIT2", "TT2" -> tags.title = decodeId3Text(body, pos, frameSize)
                "TPE1", "TP1" -> tags.artist = decodeId3Text(body, pos, frameSize)
                "TALB", "TAL" -> tags.album = decodeId3Text(body, pos, frameSize)
                "TPE2", "TP2" -> tags.albumArtist = decodeId3Text(body, pos, frameSize)
                "TRCK", "TRK" -> {
                    tags.trackNumber = decodeId3Text(body, pos, frameSize).substringBefore('/').toIntOrNull() ?: 0
                }
                "TYER", "TDRC", "TYE" -> {
                    tags.year = decodeId3Text(body, pos, frameSize).take(4).toIntOrNull() ?: tags.year
                }
                "APIC" -> if (wantCover && tags.coverArt == null) {
                    tags.coverArt = extractApic(body, pos, frameSize)
                }
                "PIC" -> if (wantCover && tags.coverArt == null) {
                    tags.coverArt = extractV22Pic(body, pos, frameSize)
                }
            }
            pos += frameSize
        }
    }

    private fun decodeId3Text(buf: ByteArray, offset: Int, length: Int): String {
        if (length <= 1) return ""
        val encoding = buf[offset].toInt() and 0xFF
        val start = offset + 1
        val len = length - 1
        val raw = when (encoding) {
            0 -> String(buf, start, len, Charsets.ISO_8859_1)
            1 -> decodeUtf16WithBom(buf, start, len)
            2 -> String(buf, start, len, Charsets.UTF_16BE)
            3 -> String(buf, start, len, Charsets.UTF_8)
            else -> String(buf, start, len, Charsets.UTF_8)
        }
        return raw.trim('\u0000', ' ', '\r', '\n', '\t')
    }

    private fun decodeUtf16WithBom(buf: ByteArray, offset: Int, length: Int): String {
        if (length < 2) return ""
        val b0 = buf[offset].toInt() and 0xFF
        val b1 = buf[offset + 1].toInt() and 0xFF
        val charset: Charset
        val dataStart: Int
        val dataLen: Int
        when {
            b0 == 0xFF && b1 == 0xFE -> {
                charset = Charsets.UTF_16LE
                dataStart = offset + 2
                dataLen = length - 2
            }
            b0 == 0xFE && b1 == 0xFF -> {
                charset = Charsets.UTF_16BE
                dataStart = offset + 2
                dataLen = length - 2
            }
            else -> {
                charset = Charsets.UTF_16LE
                dataStart = offset
                dataLen = length
            }
        }
        return if (dataLen <= 0) "" else String(buf, dataStart, dataLen, charset)
    }

    private fun extractApic(buf: ByteArray, offset: Int, length: Int): ByteArray? {
        if (length < 6) return null
        val end = offset + length
        val encoding = buf[offset].toInt() and 0xFF
        var pos = offset + 1
        while (pos < end && buf[pos].toInt() != 0) pos++
        pos += 2 // Skip NUL + picture type byte.
        if (pos >= end) return null
        pos = skipNullTerminated(buf, pos, end, encoding == 1 || encoding == 2)
        return if (pos < end) buf.copyOfRange(pos, end) else null
    }

    private fun extractV22Pic(buf: ByteArray, offset: Int, length: Int): ByteArray? {
        if (length < 7) return null
        val end = offset + length
        val encoding = buf[offset].toInt() and 0xFF
        val pos = skipNullTerminated(buf, offset + 5, end, encoding == 1 || encoding == 2)
        return if (pos < end) buf.copyOfRange(pos, end) else null
    }

    private fun skipNullTerminated(buf: ByteArray, start: Int, end: Int, wide: Boolean): Int {
        var pos = start
        if (wide) {
            while (pos + 1 < end) {
                if (buf[pos].toInt() == 0 && buf[pos + 1].toInt() == 0) return pos + 2
                pos += 2
            }
            return end
        }
        while (pos < end && buf[pos].toInt() != 0) pos++
        return (pos + 1).coerceAtMost(end)
    }

    private fun parseId3v1(raf: RandomAccessFile, fileLen: Long, tags: MutableAudioTags) {
        if (fileLen < 128L) return
        raf.seek(fileLen - 128L)
        val block = ByteArray(128)
        raf.readFully(block)
        if (!DesktopContainerParsers.matchesAscii(block, 0, "TAG")) return
        fun field(off: Int, len: Int): String =
            String(block, off, len, Charsets.ISO_8859_1).trim('\u0000', ' ')
        if (tags.title.isEmpty()) tags.title = field(3, 30)
        if (tags.artist.isEmpty()) tags.artist = field(33, 30)
        if (tags.album.isEmpty()) tags.album = field(63, 30)
        if (tags.year == null) tags.year = field(93, 4).toIntOrNull()
        if (tags.trackNumber == 0 && block[125].toInt() == 0 && block[126].toInt() != 0) {
            tags.trackNumber = block[126].toInt() and 0xFF
        }
    }

    private fun parseMpegHeader(raf: RandomAccessFile, startOffset: Long, fileLen: Long, tags: MutableAudioTags) {
        val scanLen = minOf(fileLen - startOffset, 16 * 1024L).toInt()
        if (scanLen < 4) return
        raf.seek(startOffset)
        val buf = ByteArray(scanLen)
        raf.readFully(buf)
        for (i in 0 until scanLen - 4) {
            val b0 = buf[i].toInt() and 0xFF
            val b1 = buf[i + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) continue
            val versionBits = (b1 ushr 3) and 0x03
            val layerBits = (b1 ushr 1) and 0x03
            if (versionBits == 1 || layerBits != 1) continue
            val b2 = buf[i + 2].toInt() and 0xFF
            val b3 = buf[i + 3].toInt() and 0xFF
            val bitrateIdx = (b2 ushr 4) and 0x0F
            val sampleIdx = (b2 ushr 2) and 0x03
            if (bitrateIdx == 0 || bitrateIdx == 15 || sampleIdx == 3) continue
            val bitrate = if (versionBits == 3) MPEG1_L3_BITRATES[bitrateIdx] else MPEG2_L3_BITRATES[bitrateIdx]
            val sampleRate = when (versionBits) {
                3 -> MPEG1_SAMPLE_RATES[sampleIdx]
                2 -> MPEG2_SAMPLE_RATES[sampleIdx]
                0 -> MPEG25_SAMPLE_RATES[sampleIdx]
                else -> 0
            }
            if (bitrate <= 0 || sampleRate <= 0) continue

            tags.sampleRateHz = sampleRate
            tags.bitrateKbps = bitrate
            val samplesPerFrame = if (versionBits == 3) 1152 else 576
            val channelMode = (b3 ushr 6) and 0x03
            val sideInfoSize = when {
                versionBits == 3 && channelMode != 3 -> 32
                versionBits == 3 -> 17
                channelMode != 3 -> 17
                else -> 9
            }
            val xingFrames = readXingFrames(buf, i + 4 + sideInfoSize)
            val audioBytes = (fileLen - startOffset - i).coerceAtLeast(0L)
            if (xingFrames != null && xingFrames > 0L) {
                tags.durationMs = (xingFrames * samplesPerFrame.toLong() * 1000L) / sampleRate.toLong()
                if (tags.durationMs > 0L) {
                    tags.bitrateKbps = ((audioBytes * 8L) / tags.durationMs).toInt()
                }
            } else {
                tags.durationMs = (audioBytes * 8L) / bitrate.toLong()
            }
            return
        }
    }

    private fun readXingFrames(buf: ByteArray, offset: Int): Long? {
        if (offset + 12 > buf.size) return null
        val isXing = DesktopContainerParsers.matchesAscii(buf, offset, "Xing") ||
            DesktopContainerParsers.matchesAscii(buf, offset, "Info")
        if (!isXing) return null
        val flags = DesktopContainerParsers.readBe32(buf, offset + 4)
        return if ((flags and 0x01) != 0) DesktopContainerParsers.readBe32Unsigned(buf, offset + 8) else null
    }

    fun readSynchsafe(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0x7F) shl 21) or
            ((buf[off + 1].toInt() and 0x7F) shl 14) or
            ((buf[off + 2].toInt() and 0x7F) shl 7) or
            (buf[off + 3].toInt() and 0x7F)
}
