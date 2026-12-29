package com.music.spotui.data.offline

import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.writeTextSafely
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.random.Random

/**
 * Shared LRC formatting, sidecar writing, cover magic detection, and binary/file I/O helpers
 * used across the container-specific [LyricsEmbedder] writers. Pure JVM (no `android.*` imports).
 */
internal object LyricsEmbedderLrc {
    /** A cover bigger than this is skipped: a phone cover is a few hundred kB. */
    private const val MAX_COVER_BYTES = 8 * 1024 * 1024
    internal const val COPY_CHUNK = 256 * 1024
    private const val STALE_TEMP_AGE_MS = 10L * 60 * 1000
    private const val TEMP_SUFFIX = ".orpheon.tmp"

    /** JPEG/PNG by magic bytes, or null when the bytes are not a cover image. */
    fun coverImage(bytes: ByteArray?): LyricsEmbedder.CoverImage? {
        if (bytes == null || bytes.size < 10 || bytes.size > MAX_COVER_BYTES) return null
        return when {
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() ->
                LyricsEmbedder.CoverImage(bytes, "image/jpeg")
            bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte() &&
                bytes[3] == 'G'.code.toByte() && bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte() ->
                LyricsEmbedder.CoverImage(bytes, "image/png")
            else -> null
        }
    }

    /** `[mm:ss.cc]`, the form LRC and the sync editor use. Minutes are not capped at 99. */
    fun lrcTimestamp(ms: Long): String {
        val m = maxOf(0L, ms)
        val minutes = (m / 60_000).toString().padStart(2, '0')
        val seconds = ((m / 1000) % 60).toString().padStart(2, '0')
        val centis = ((m % 1000) / 10).toString().padStart(2, '0')
        return "$minutes:$seconds.$centis"
    }

    /**
     * The lyrics as text for a tag: `[mm:ss.cc]line` per line when synchronised,
     * plain lines otherwise. Word timings are line-level only here — the words live
     * in the JSON kept beside the download, not in the file.
     */
    fun lrcText(lyrics: Lyrics): String =
        if (lyrics.synced) lyrics.lines.joinToString("\n") { "[${lrcTimestamp(it.timeMs)}]${it.text}" }
        else lyrics.lines.joinToString("\n") { it.text }

    /** `<basename>.lrc` next to the audio file — what Musync reads for a FLAC. */
    fun writeSidecarLrc(file: File, lrc: String) {
        val base = file.name.substringBeforeLast('.')
        val sidecar = File(file.parentFile, "$base.lrc")
        writeTextSafely(sidecar, lrc, sync = false)
    }

    // ── Shared binary helpers ──

    fun u8(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and 0xFF

    fun be32(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl 24) or (u8(bytes, offset + 1) shl 16) or
            (u8(bytes, offset + 2) shl 8) or u8(bytes, offset + 3)

    fun le32(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or (u8(bytes, offset + 1) shl 8) or
            (u8(bytes, offset + 2) shl 16) or (u8(bytes, offset + 3) shl 24)

    fun synch(bytes: ByteArray, offset: Int): Int =
        ((u8(bytes, offset) and 0x7F) shl 21) or ((u8(bytes, offset + 1) and 0x7F) shl 14) or
            ((u8(bytes, offset + 2) and 0x7F) shl 7) or (u8(bytes, offset + 3) and 0x7F)

    fun be32Bytes(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    fun le32Bytes(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )

    fun synchBytes(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )

    fun startsWithAscii(bytes: ByteArray, text: String, offset: Int = 0): Boolean {
        if (bytes.size < offset + text.length) return false
        return text.indices.all { bytes[offset + it] == text[it].code.toByte() }
    }

    // ── Shared safe file I/O helpers ──

    fun readFully(input: InputStream, size: Int): ByteArray? {
        val buf = ByteArray(size)
        var off = 0
        while (off < size) {
            val n = input.read(buf, off, size - off)
            if (n < 0) return null
            off += n
        }
        return buf
    }

    fun skipFully(input: InputStream, n: Long): Boolean {
        var remaining = n
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                if (input.read() < 0) return false
                remaining -= 1
            }
        }
        return true
    }

    fun copyRemaining(input: InputStream, output: OutputStream) {
        val chunk = ByteArray(COPY_CHUNK)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            output.write(chunk, 0, n)
        }
        output.flush()
    }

    fun uniqueTemp(file: File): File {
        val stamp = System.currentTimeMillis()
        val rand = Random.nextInt().toString(16)
        val parent = file.parentFile ?: File(".")
        return File(parent, "${file.name}.$stamp-$rand$TEMP_SUFFIX")
    }

    /** Deletes temp files of earlier writes on this track that a kill or crash left behind (older than ten minutes). */
    fun deleteStaleTemps(file: File) {
        runCatching {
            val parent = file.parentFile ?: return
            val prefix = "${file.name}."
            val cutoff = System.currentTimeMillis() - STALE_TEMP_AGE_MS
            parent.listFiles()?.forEach { f ->
                if (f.name.startsWith(prefix) && f.name.endsWith(TEMP_SUFFIX) && f.lastModified() < cutoff) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    fun replaceAtomically(temp: File, target: File) {
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
