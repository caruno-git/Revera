/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.local

import java.io.File
import java.io.RandomAccessFile

/**
 * Pure-JVM ISO BMFF / MP4 / M4A box walker for duration, audio codec/sample rate, and `ilst` tags.
 */
internal object DesktopMp4BoxParser {
    private const val MAX_MP4_BOX_READ = 8 * 1024 * 1024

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
            var boxSize = DesktopContainerParsers.readBe32Unsigned(header, 0)
            val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
            var headerSize = 8L
            if (boxSize == 1L) {
                if (pos + 16L > end) break
                val ext = ByteArray(8)
                raf.readFully(ext)
                boxSize = DesktopContainerParsers.readBe64(ext, 0)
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
            timescale = DesktopContainerParsers.readBe32Unsigned(buf, 12)
            duration = DesktopContainerParsers.readBe32Unsigned(buf, 16)
        } else if (version == 1 && buf.size >= 32) {
            timescale = DesktopContainerParsers.readBe32Unsigned(buf, 20)
            duration = DesktopContainerParsers.readBe64(buf, 24)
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
            val sampleSize = DesktopContainerParsers.readBe16(buf, 34)
            val sampleRate = DesktopContainerParsers.readBe16(buf, 40)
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
            val atomSize = DesktopContainerParsers.readBe32Unsigned(header, 0)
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
            val size = DesktopContainerParsers.readBe32Unsigned(header, 0)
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
                tags.trackNumber = DesktopContainerParsers.readBe16(payload, 2)
            }
            "covr" -> if (wantCover && payload.isNotEmpty()) {
                tags.coverArt = payload
            }
        }
    }
}
