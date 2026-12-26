/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.downloads

import app.revera.desktop.extensions.DesktopAtomicFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

class DesktopTrackTagMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val lyricsText: String? = null,
    val lrcContent: String? = null,
    val coverBytes: ByteArray? = null,
    val coverMimeType: String? = null,
)

data class DesktopTagEmbedResult(
    val audioFile: File,
    val lrcFile: File?,
    val embeddedTags: Boolean,
)

/**
 * Pure-JVM metadata, cover-art, and `.lrc` sidecar embedder.
 *
 * Writes Vorbis comments + PICTURE metadata blocks into FLAC, ID3v2.3 (`TIT2`/`TPE1`/`TALB`/
 * `USLT`/`APIC`) into MP3, and preserves all other containers untouched. All audio rewrites go
 * through an atomic temp-file swap so the original file is never corrupted on error.
 */
object DesktopTagEmbedder {
    private const val VENDOR_STRING = "Revera Desktop"
    private const val FLAC_BLOCK_VORBIS_COMMENT = 4
    private const val FLAC_BLOCK_PICTURE = 6
    private const val MAX_METADATA_BLOCK_BYTES = 16 * 1024 * 1024

    fun embed(audioFile: File, metadata: DesktopTrackTagMetadata): DesktopTagEmbedResult {
        val lrcFile = writeLrcSidecar(audioFile, metadata.lrcContent)
        if (!audioFile.isFile || audioFile.length() < 4L) {
            return DesktopTagEmbedResult(audioFile, lrcFile, embeddedTags = false)
        }
        val header = readHeaderBytes(audioFile, 12)
        val ext = audioFile.extension.lowercase(Locale.ROOT)
        val embedded = when {
            isFlac(header) -> runCatching { embedFlac(audioFile, metadata) }.getOrDefault(false)
            isMp3(header, ext) -> runCatching { embedMp3(audioFile, metadata) }.getOrDefault(false)
            else -> false
        }
        return DesktopTagEmbedResult(audioFile, lrcFile, embeddedTags = embedded)
    }

    fun writeLrcSidecar(audioFile: File, lrcContent: String?): File? {
        val text = lrcContent?.takeIf { it.isNotBlank() } ?: return null
        val parent = audioFile.parentFile ?: File(".")
        val lrcFile = File(parent, "${audioFile.nameWithoutExtension}.lrc")
        return runCatching {
            DesktopAtomicFiles.writeText(lrcFile, text)
            lrcFile
        }.getOrNull()
    }

    fun detectImageMime(bytes: ByteArray): String = when {
        bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() -> "image/png"
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte() -> "image/jpeg"
        bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte() -> "image/webp"
        else -> "image/jpeg"
    }

    private fun embedFlac(audioFile: File, metadata: DesktopTrackTagMetadata): Boolean {
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        val existingComments = ArrayList<Pair<String, String>>()
        val audioOffset: Long

        RandomAccessFile(audioFile, "r").use { raf ->
            val magic = ByteArray(4)
            raf.readFully(magic)
            if (!isFlac(magic)) return false
            var isLast = false
            while (!isLast) {
                val head = ByteArray(4)
                raf.readFully(head)
                val first = head[0].toInt() and 0xFF
                isLast = (first and 0x80) != 0
                val blockType = first and 0x7F
                val length = ((head[1].toInt() and 0xFF) shl 16) or
                    ((head[2].toInt() and 0xFF) shl 8) or
                    (head[3].toInt() and 0xFF)
                if (length < 0 || length > MAX_METADATA_BLOCK_BYTES) return false
                val payload = ByteArray(length)
                raf.readFully(payload)
                when (blockType) {
                    FLAC_BLOCK_VORBIS_COMMENT -> parseVorbisComments(payload, existingComments)
                    FLAC_BLOCK_PICTURE -> {
                        if (metadata.coverBytes == null || metadata.coverBytes.isEmpty()) {
                            blocks.add(blockType to payload)
                        }
                    }
                    else -> blocks.add(blockType to payload)
                }
            }
            audioOffset = raf.filePointer
        }

        val overriddenKeys = buildSet {
            if (metadata.title.isNotBlank()) add("TITLE")
            if (metadata.artist.isNotBlank()) add("ARTIST")
            if (metadata.album.isNotBlank()) add("ALBUM")
            if (!metadata.lyricsText.isNullOrBlank()) add("LYRICS")
        }
        val mergedComments = ArrayList<Pair<String, String>>()
        for ((k, v) in existingComments) {
            if (k.uppercase(Locale.ROOT) !in overriddenKeys) {
                mergedComments.add(k to v)
            }
        }
        if (metadata.title.isNotBlank()) mergedComments.add("TITLE" to metadata.title)
        if (metadata.artist.isNotBlank()) mergedComments.add("ARTIST" to metadata.artist)
        if (metadata.album.isNotBlank()) mergedComments.add("ALBUM" to metadata.album)
        if (!metadata.lyricsText.isNullOrBlank()) mergedComments.add("LYRICS" to metadata.lyricsText)

        blocks.add(FLAC_BLOCK_VORBIS_COMMENT to buildVorbisCommentBlock(mergedComments))
        val cover = metadata.coverBytes?.takeIf { it.isNotEmpty() }
        if (cover != null) {
            val mime = metadata.coverMimeType?.takeIf { it.isNotBlank() } ?: detectImageMime(cover)
            blocks.add(FLAC_BLOCK_PICTURE to buildFlacPictureBlock(cover, mime))
        }

        val tmp = tempFileFor(audioFile)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()))
                for (i in blocks.indices) {
                    val (blockType, payload) = blocks[i]
                    if (payload.size > 0xFFFFFF) return false
                    val flag = if (i == blocks.lastIndex) 0x80 else 0x00
                    out.write(flag or (blockType and 0x7F))
                    out.write((payload.size ushr 16) and 0xFF)
                    out.write((payload.size ushr 8) and 0xFF)
                    out.write(payload.size and 0xFF)
                    out.write(payload)
                }
                copySlice(audioFile, audioOffset, out)
            }
            moveReplacing(tmp, audioFile)
            return true
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun parseVorbisComments(payload: ByteArray, out: MutableList<Pair<String, String>>) {
        var pos = 0
        if (payload.size < 8) return
        val vendorLen = readLeInt(payload, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > payload.size) return
        pos += vendorLen
        val count = readLeInt(payload, pos)
        pos += 4
        if (count < 0 || count > 4096) return
        repeat(count) {
            if (pos + 4 > payload.size) return
            val len = readLeInt(payload, pos)
            pos += 4
            if (len < 0 || pos + len > payload.size) return
            val raw = String(payload, pos, len, Charsets.UTF_8)
            pos += len
            val eq = raw.indexOf('=')
            if (eq > 0) {
                out.add(raw.substring(0, eq) to raw.substring(eq + 1))
            }
        }
    }

    private fun buildVorbisCommentBlock(comments: List<Pair<String, String>>): ByteArray {
        val out = ByteArrayOutputStream()
        val vendorBytes = VENDOR_STRING.toByteArray(Charsets.UTF_8)
        writeLeInt(out, vendorBytes.size)
        out.write(vendorBytes)
        writeLeInt(out, comments.size)
        for ((key, value) in comments) {
            val entry = "$key=$value".toByteArray(Charsets.UTF_8)
            writeLeInt(out, entry.size)
            out.write(entry)
        }
        return out.toByteArray()
    }

    private fun buildFlacPictureBlock(imageBytes: ByteArray, mimeType: String): ByteArray {
        val out = ByteArrayOutputStream(32 + mimeType.length + imageBytes.size)
        val mimeBytes = mimeType.toByteArray(Charsets.ISO_8859_1)
        writeBeInt(out, 3) // Picture type 3: Cover (front).
        writeBeInt(out, mimeBytes.size)
        out.write(mimeBytes)
        writeBeInt(out, 0) // Empty description.
        writeBeInt(out, 0) // Width.
        writeBeInt(out, 0) // Height.
        writeBeInt(out, 0) // Color depth.
        writeBeInt(out, 0) // Indexed colors.
        writeBeInt(out, imageBytes.size)
        out.write(imageBytes)
        return out.toByteArray()
    }

    private fun embedMp3(audioFile: File, metadata: DesktopTrackTagMetadata): Boolean {
        val audioOffset = findMp3AudioOffset(audioFile)
        val frames = ByteArrayOutputStream()
        if (metadata.title.isNotBlank()) writeId3TextFrame(frames, "TIT2", metadata.title)
        if (metadata.artist.isNotBlank()) writeId3TextFrame(frames, "TPE1", metadata.artist)
        if (metadata.album.isNotBlank()) writeId3TextFrame(frames, "TALB", metadata.album)
        if (!metadata.lyricsText.isNullOrBlank()) writeId3UsltFrame(frames, metadata.lyricsText)
        val cover = metadata.coverBytes?.takeIf { it.isNotEmpty() }
        if (cover != null) {
            val mime = metadata.coverMimeType?.takeIf { it.isNotBlank() } ?: detectImageMime(cover)
            writeId3ApicFrame(frames, cover, mime)
        }
        val bodyBytes = frames.toByteArray()
        if (bodyBytes.isEmpty()) return false

        val tmp = tempFileFor(audioFile)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0))
                writeSynchsafeInt(out, bodyBytes.size)
                out.write(bodyBytes)
                copySlice(audioFile, audioOffset, out)
            }
            moveReplacing(tmp, audioFile)
            return true
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun findMp3AudioOffset(file: File): Long {
        val head = readHeaderBytes(file, 10)
        if (head.size < 10) return 0L
        if (head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) {
            return 0L
        }
        val b6 = head[6].toInt() and 0xFF
        val b7 = head[7].toInt() and 0xFF
        val b8 = head[8].toInt() and 0xFF
        val b9 = head[9].toInt() and 0xFF
        if ((b6 or b7 or b8 or b9) and 0x80 != 0) return 0L
        val tagSize = (b6 shl 21) or (b7 shl 14) or (b8 shl 7) or b9
        val flags = head[5].toInt() and 0xFF
        val footerSize = if ((flags and 0x10) != 0) 10 else 0
        val end = 10L + tagSize.toLong() + footerSize.toLong()
        return if (end <= file.length()) end else 0L
    }

    private fun writeId3TextFrame(out: ByteArrayOutputStream, frameId: String, value: String) {
        val encoded = value.toByteArray(Charsets.UTF_16LE)
        val payload = ByteArrayOutputStream(3 + encoded.size)
        payload.write(0x01) // UTF-16 with BOM.
        payload.write(0xFF)
        payload.write(0xFE)
        payload.write(encoded)
        writeId3Frame(out, frameId, payload.toByteArray())
    }

    private fun writeId3UsltFrame(out: ByteArrayOutputStream, lyrics: String) {
        val encoded = lyrics.toByteArray(Charsets.UTF_16LE)
        val payload = ByteArrayOutputStream(10 + encoded.size)
        payload.write(0x01) // UTF-16 with BOM.
        payload.write("eng".toByteArray(Charsets.ISO_8859_1))
        payload.write(0xFF)
        payload.write(0xFE)
        payload.write(0x00)
        payload.write(0x00)
        payload.write(0xFF)
        payload.write(0xFE)
        payload.write(encoded)
        writeId3Frame(out, "USLT", payload.toByteArray())
    }

    private fun writeId3ApicFrame(out: ByteArrayOutputStream, imageBytes: ByteArray, mimeType: String) {
        val mimeBytes = mimeType.toByteArray(Charsets.ISO_8859_1)
        val payload = ByteArrayOutputStream(4 + mimeBytes.size + imageBytes.size)
        payload.write(0x00) // ISO-8859-1.
        payload.write(mimeBytes)
        payload.write(0x00)
        payload.write(0x03) // Front cover.
        payload.write(0x00) // Empty description.
        payload.write(imageBytes)
        writeId3Frame(out, "APIC", payload.toByteArray())
    }

    private fun writeId3Frame(out: ByteArrayOutputStream, frameId: String, payload: ByteArray) {
        out.write(frameId.toByteArray(Charsets.ISO_8859_1))
        writeBeInt(out, payload.size)
        out.write(0x00)
        out.write(0x00)
        out.write(payload)
    }

    private fun copySlice(source: File, startOffset: Long, out: FileOutputStream) {
        RandomAccessFile(source, "r").use { raf ->
            raf.seek(startOffset)
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = raf.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
    }

    private fun readHeaderBytes(file: File, maxBytes: Int): ByteArray {
        val length = minOf(file.length(), maxBytes.toLong()).toInt()
        if (length <= 0) return ByteArray(0)
        val buf = ByteArray(length)
        RandomAccessFile(file, "r").use { it.readFully(buf) }
        return buf
    }

    private fun isFlac(header: ByteArray): Boolean =
        header.size >= 4 &&
            header[0] == 'f'.code.toByte() &&
            header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() &&
            header[3] == 'C'.code.toByte()

    private fun isMp3(header: ByteArray, ext: String): Boolean {
        if (ext == "mp3") return true
        val hasId3 = header.size >= 3 &&
            header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        val hasSync = header.size >= 2 &&
            (header[0].toInt() and 0xFF) == 0xFF &&
            (header[1].toInt() and 0xE0) == 0xE0
        return hasId3 || hasSync
    }

    private fun tempFileFor(target: File): File {
        val parent = target.parentFile ?: File(".")
        return File(parent, "${target.name}.${UUID.randomUUID()}.tagtmp")
    }

    private fun moveReplacing(source: File, target: File) {
        val src = source.toPath()
        val dst = target.toPath()
        try {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun readLeInt(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)

    private fun writeLeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeBeInt(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeSynchsafeInt(out: OutputStream, value: Int) {
        out.write((value ushr 21) and 0x7F)
        out.write((value ushr 14) and 0x7F)
        out.write((value ushr 7) and 0x7F)
        out.write(value and 0x7F)
    }
}
