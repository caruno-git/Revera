/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.local

import app.revera.desktop.contracts.DesktopLocalTrack
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.pow

/**
 * Pure-JVM audio header, tag, and cover-art reader for FLAC, MP3, WAV, AIFF, OGG, Opus, M4A, and AAC.
 */
object DesktopAudioTagReader {
    val SUPPORTED_EXTENSIONS: Set<String> = setOf(
        "flac",
        "mp3",
        "wav",
        "ogg",
        "opus",
        "m4a",
        "aac",
        "aiff",
        "aif",
    )

    private const val MAX_METADATA_READ = 16 * 1024 * 1024
    private val TRACK_PREFIX_RE = Regex("""^\d{1,3}[\s._-]+(.+)$""")

    fun isSupportedAudioFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in SUPPORTED_EXTENSIONS

    fun readTrack(file: File): DesktopLocalTrack {
        val attrs = runCatching {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        }.getOrNull()
        val sizeBytes = attrs?.size() ?: file.length()
        val lastModifiedMs = attrs?.lastModifiedTime()?.toMillis() ?: file.lastModified()
        return readTrack(
            file = file,
            canonicalPath = null,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
            sidecarLrcPath = null,
            sidecarResolved = false,
        )
    }

    fun readTrack(
        file: File,
        canonicalPath: String?,
        sizeBytes: Long,
        lastModifiedMs: Long,
        sidecarLrcPath: String?,
        sidecarResolved: Boolean,
    ): DesktopLocalTrack {
        val tags = MutableAudioTags()
        val ext = file.extension.lowercase(Locale.ROOT)
        runCatching { parseInto(file, ext, sizeBytes, tags, wantCover = false) }
        applyFallbacks(file, ext, tags)
        val resolvedCanonical = canonicalPath
            ?: runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        val resolvedLrc = if (sidecarResolved) {
            sidecarLrcPath
        } else {
            findSidecarLrc(file)?.absolutePath
        }
        return DesktopLocalTrack(
            id = stableTrackId(resolvedCanonical),
            path = resolvedCanonical,
            title = tags.title,
            artist = tags.artist,
            album = tags.album,
            albumArtist = tags.albumArtist,
            durationMs = tags.durationMs,
            trackNumber = tags.trackNumber,
            year = tags.year,
            folder = file.parentFile?.absolutePath.orEmpty(),
            codec = tags.codec,
            sampleRateHz = tags.sampleRateHz,
            bitDepth = tags.bitDepth,
            bitrateKbps = tags.bitrateKbps,
            lrcPath = resolvedLrc,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        )
    }

    fun readCoverArt(file: File): ByteArray? {
        val attrs = runCatching {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        }.getOrNull() ?: return null
        if (!attrs.isRegularFile) return null
        val tags = MutableAudioTags()
        val ext = file.extension.lowercase(Locale.ROOT)
        runCatching { parseInto(file, ext, attrs.size(), tags, wantCover = true) }
        return tags.coverArt
    }

    fun findSidecarLrc(audioFile: File): File? {
        val parent = audioFile.parentFile ?: return null
        val base = audioFile.nameWithoutExtension
        val direct = File(parent, "$base.lrc")
        if (direct.isFile) return direct
        return parent.listFiles { f ->
            f.isFile &&
                f.extension.equals("lrc", ignoreCase = true) &&
                f.nameWithoutExtension.equals(base, ignoreCase = true)
        }?.firstOrNull()
    }

    private fun parseInto(
        file: File,
        ext: String,
        fileLen: Long,
        tags: MutableAudioTags,
        wantCover: Boolean,
    ) {
        when (ext) {
            "flac" -> parseFlac(file, fileLen, tags, wantCover)
            "mp3" -> DesktopId3Parser.parseMp3(file, tags, wantCover)
            "wav" -> parseWav(file, fileLen, tags, wantCover)
            "aiff", "aif" -> parseAiff(file, fileLen, tags, wantCover)
            "ogg", "opus" -> DesktopContainerParsers.parseOggOrOpus(file, tags, wantCover)
            "m4a" -> DesktopContainerParsers.parseMp4(file, tags, wantCover)
            "aac" -> DesktopContainerParsers.parseAdtsAac(file, tags)
        }
    }

    private fun parseFlac(file: File, fileLen: Long, tags: MutableAudioTags, wantCover: Boolean) {
        if (fileLen < 42L) return
        tags.codec = "FLAC"
        var frontCover: ByteArray? = null
        var anyCover: ByteArray? = null

        RandomAccessFile(file, "r").use { raf ->
            val magic = ByteArray(4)
            raf.readFully(magic)
            if (!DesktopContainerParsers.matchesAscii(magic, 0, "fLaC")) return
            var isLast = false
            while (!isLast && raf.filePointer + 4L <= fileLen) {
                val head = ByteArray(4)
                raf.readFully(head)
                val first = head[0].toInt() and 0xFF
                isLast = (first and 0x80) != 0
                val blockType = first and 0x7F
                val len = ((head[1].toInt() and 0xFF) shl 16) or
                    ((head[2].toInt() and 0xFF) shl 8) or
                    (head[3].toInt() and 0xFF)
                if (len < 0 || raf.filePointer + len > fileLen) break

                when (blockType) {
                    0 -> if (len >= 34) {
                        val info = ByteArray(34)
                        raf.readFully(info)
                        val packed = DesktopContainerParsers.readBe64(info, 10)
                        val sampleRate = ((packed ushr 44) and 0xFFFFFL).toInt()
                        val bitDepth = (((packed ushr 36) and 0x1FL).toInt()) + 1
                        val totalSamples = packed and 0xFFFFFFFFFL
                        tags.sampleRateHz = sampleRate
                        tags.bitDepth = bitDepth
                        if (sampleRate > 0 && totalSamples > 0L) {
                            tags.durationMs = (totalSamples * 1000L) / sampleRate.toLong()
                            if (tags.durationMs > 0L) {
                                tags.bitrateKbps = ((fileLen * 8L) / tags.durationMs).toInt()
                            }
                        }
                        if (len > 34) raf.skipBytes(len - 34)
                    } else {
                        raf.skipBytes(len)
                    }
                    4 -> if (len <= MAX_METADATA_READ) {
                        val payload = ByteArray(len)
                        raf.readFully(payload)
                        DesktopContainerParsers.parseVorbisComments(payload, 0, tags, wantCover)
                    } else {
                        raf.skipBytes(len)
                    }
                    6 -> if (wantCover && len <= MAX_METADATA_READ) {
                        val payload = ByteArray(len)
                        raf.readFully(payload)
                        val picType = if (payload.size >= 4) DesktopContainerParsers.readBe32(payload, 0) else -1
                        val img = DesktopContainerParsers.extractFlacPictureBytes(payload)
                        if (img != null) {
                            if (picType == 3 && frontCover == null) frontCover = img
                            if (anyCover == null) anyCover = img
                        }
                    } else {
                        raf.skipBytes(len)
                    }
                    else -> raf.skipBytes(len)
                }
            }
        }
        if (wantCover && tags.coverArt == null) {
            tags.coverArt = frontCover ?: anyCover
        }
    }

    private fun parseWav(file: File, fileLen: Long, tags: MutableAudioTags, wantCover: Boolean) {
        if (fileLen < 44L) return
        tags.codec = "WAV"
        var byteRate = 0L
        var dataSize = 0L

        RandomAccessFile(file, "r").use { raf ->
            val riff = ByteArray(12)
            raf.readFully(riff)
            if (!DesktopContainerParsers.matchesAscii(riff, 0, "RIFF") ||
                !DesktopContainerParsers.matchesAscii(riff, 8, "WAVE")
            ) {
                return
            }
            val chunkHead = ByteArray(8)
            while (raf.filePointer + 8L <= fileLen) {
                raf.readFully(chunkHead)
                val chunkId = String(chunkHead, 0, 4, Charsets.ISO_8859_1)
                val chunkSize = DesktopContainerParsers.readLe32(chunkHead, 4).toLong() and 0xFFFFFFFFL
                val chunkStart = raf.filePointer
                val nextPos = chunkStart + chunkSize + (chunkSize and 1L)
                if (nextPos > fileLen + 1L) break

                when (chunkId) {
                    "fmt " -> if (chunkSize >= 16L) {
                        val fmt = ByteArray(16)
                        raf.readFully(fmt)
                        tags.sampleRateHz = DesktopContainerParsers.readLe32(fmt, 4)
                        byteRate = DesktopContainerParsers.readLe32(fmt, 8).toLong() and 0xFFFFFFFFL
                        tags.bitDepth = DesktopContainerParsers.readLe16(fmt, 14)
                        if (byteRate > 0L) {
                            tags.bitrateKbps = ((byteRate * 8L) / 1000L).toInt()
                        }
                    }
                    "data" -> dataSize = chunkSize
                    "LIST" -> if (chunkSize >= 4L && chunkSize <= MAX_METADATA_READ) {
                        val listBuf = ByteArray(chunkSize.toInt())
                        raf.readFully(listBuf)
                        if (DesktopContainerParsers.matchesAscii(listBuf, 0, "INFO")) {
                            parseRiffInfo(listBuf, tags)
                        }
                    }
                    "id3 ", "ID3 " -> if (chunkSize > 10L && chunkSize <= MAX_METADATA_READ) {
                        val id3Bytes = ByteArray(chunkSize.toInt())
                        raf.readFully(id3Bytes)
                        DesktopId3Parser.parseEmbeddedId3Chunk(id3Bytes, tags, wantCover)
                    }
                }
                if (nextPos <= chunkStart || nextPos > fileLen) break
                raf.seek(nextPos)
            }
        }
        if (byteRate > 0L && dataSize > 0L) {
            tags.durationMs = (dataSize * 1000L) / byteRate
        }
    }

    private fun parseRiffInfo(listBuf: ByteArray, tags: MutableAudioTags) {
        var pos = 4
        while (pos + 8 <= listBuf.size) {
            val id = String(listBuf, pos, 4, Charsets.ISO_8859_1)
            val len = DesktopContainerParsers.readLe32(listBuf, pos + 4)
            pos += 8
            if (len < 0 || pos + len > listBuf.size) break
            val value = String(listBuf, pos, len, Charsets.UTF_8).trim('\u0000', ' ')
            when (id) {
                "INAM" -> if (tags.title.isEmpty()) tags.title = value
                "IART" -> if (tags.artist.isEmpty()) tags.artist = value
                "IPRD" -> if (tags.album.isEmpty()) tags.album = value
                "ICRD" -> if (tags.year == null) tags.year = value.take(4).toIntOrNull()
                "ITRK" -> if (tags.trackNumber == 0) tags.trackNumber = value.toIntOrNull() ?: 0
            }
            pos += len + (len and 1)
        }
    }

    private fun parseAiff(file: File, fileLen: Long, tags: MutableAudioTags, wantCover: Boolean) {
        if (fileLen < 12L) return
        tags.codec = "AIFF"
        RandomAccessFile(file, "r").use { raf ->
            val form = ByteArray(12)
            raf.readFully(form)
            if (!DesktopContainerParsers.matchesAscii(form, 0, "FORM")) return
            val chunkHead = ByteArray(8)
            while (raf.filePointer + 8L <= fileLen) {
                raf.readFully(chunkHead)
                val id = String(chunkHead, 0, 4, Charsets.ISO_8859_1)
                val size = DesktopContainerParsers.readBe32Unsigned(chunkHead, 4)
                val start = raf.filePointer
                val next = start + size + (size and 1L)
                if (next > fileLen + 1L) break
                when (id) {
                    "COMM" -> if (size >= 18L) {
                        val comm = ByteArray(18)
                        raf.readFully(comm)
                        val channels = DesktopContainerParsers.readBe16(comm, 0)
                        val frames = DesktopContainerParsers.readBe32Unsigned(comm, 2)
                        val bitDepth = DesktopContainerParsers.readBe16(comm, 6)
                        val sampleRate = readExtended80(comm, 8)
                        tags.bitDepth = bitDepth
                        tags.sampleRateHz = sampleRate
                        if (sampleRate > 0) {
                            tags.durationMs = (frames * 1000L) / sampleRate.toLong()
                            tags.bitrateKbps = (sampleRate.toLong() * channels.toLong() * bitDepth.toLong() / 1000L).toInt()
                        }
                    }
                    "NAME" -> if (size <= 4096L) {
                        val buf = ByteArray(size.toInt())
                        raf.readFully(buf)
                        if (tags.title.isEmpty()) tags.title = String(buf, Charsets.UTF_8).trim('\u0000', ' ')
                    }
                    "AUTH" -> if (size <= 4096L) {
                        val buf = ByteArray(size.toInt())
                        raf.readFully(buf)
                        if (tags.artist.isEmpty()) tags.artist = String(buf, Charsets.UTF_8).trim('\u0000', ' ')
                    }
                    "ID3 " -> if (size > 10L && size <= MAX_METADATA_READ) {
                        val id3Bytes = ByteArray(size.toInt())
                        raf.readFully(id3Bytes)
                        DesktopId3Parser.parseEmbeddedId3Chunk(id3Bytes, tags, wantCover)
                    }
                }
                if (next <= start || next > fileLen) break
                raf.seek(next)
            }
        }
    }

    private fun readExtended80(buf: ByteArray, offset: Int): Int {
        val exponent = ((buf[offset].toInt() and 0x7F) shl 8) or (buf[offset + 1].toInt() and 0xFF)
        val mantissa = DesktopContainerParsers.readBe32Unsigned(buf, offset + 2)
        if (exponent == 0 && mantissa == 0L) return 0
        val value = mantissa.toDouble() * 2.0.pow((exponent - 16383 - 31).toDouble())
        return value.toInt().coerceAtLeast(0)
    }

    private fun applyFallbacks(file: File, ext: String, tags: MutableAudioTags) {
        val baseName = file.nameWithoutExtension.trim()
        if (tags.title.isBlank() || tags.artist.isBlank()) {
            val splitIdx = baseName.indexOf(" - ")
            if (splitIdx > 0 && splitIdx + 3 < baseName.length) {
                val left = baseName.substring(0, splitIdx).trim()
                val right = baseName.substring(splitIdx + 3).trim()
                if (left.all { it.isDigit() } && left.length <= 3) {
                    if (tags.trackNumber == 0) tags.trackNumber = left.toIntOrNull() ?: 0
                    if (tags.title.isBlank()) tags.title = right
                } else {
                    if (tags.artist.isBlank()) tags.artist = stripTrackPrefix(left)
                    if (tags.title.isBlank()) tags.title = right
                }
            } else if (tags.title.isBlank()) {
                tags.title = stripTrackPrefix(baseName).ifBlank { baseName }
            }
        }
        if (tags.artist.isBlank()) tags.artist = "Unknown Artist"
        if (tags.album.isBlank()) tags.album = file.parentFile?.name?.takeIf { it.isNotBlank() } ?: "Unknown Album"
        if (tags.codec.isBlank()) tags.codec = ext.uppercase(Locale.ROOT)
    }

    private fun stripTrackPrefix(text: String): String =
        TRACK_PREFIX_RE.matchEntire(text)?.groupValues?.getOrNull(1)?.trim().orEmpty().ifEmpty { text }

    private fun stableTrackId(canonicalPath: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(canonicalPath.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { b -> String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF) }
    }
}
