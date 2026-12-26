/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.downloads

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.ExtensionMediaHttp
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.extensions.DesktopAtomicFiles
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

class DesktopFetchedStream(
    val statusCode: Int,
    val contentLength: Long,
    val contentType: String?,
    val inputStream: InputStream,
    private val resource: Closeable,
) : Closeable {
    override fun close() {
        resource.close()
    }
}

fun interface DesktopStreamFetcher {
    @Throws(IOException::class)
    fun open(url: String, headers: Map<String, String>): DesktopFetchedStream
}

/**
 * File-naming, audio-header verification, cover fetching, and persistence helpers for
 * [DesktopDownloadManagerImpl].
 */
internal object DesktopDownloadIo {
    private const val DOWNLOADS_FILE = "downloads.json"
    private const val MAX_COVER_BYTES = 4 * 1024 * 1024
    private const val MAX_FILENAME_CHARS = 140
    private val INVALID_FILE_CHARS = Regex("""[<>:"/\\|?*\u0000-\u001F]""")
    private val WHITESPACE_RE = Regex("""\s+""")
    private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val LIST_SERIALIZER = ListSerializer(DesktopDownloadItem.serializer())

    fun defaultMediaFetcher(mediaHttp: ExtensionMediaHttp = ExtensionMediaHttp()): DesktopStreamFetcher =
        DesktopStreamFetcher { url, headers ->
            val opened = mediaHttp.open(url = url, headers = headers)
            val body = opened.response.body
            DesktopFetchedStream(
                statusCode = opened.response.code,
                contentLength = body.contentLength(),
                contentType = opened.response.header("Content-Type"),
                inputStream = body.byteStream(),
                resource = opened,
            )
        }

    fun loadPersistedItems(paths: DesktopPaths): List<DesktopDownloadItem> {
        val file = File(paths.dataDir, DOWNLOADS_FILE)
        if (!file.isFile) return emptyList()
        val restored = runCatching {
            JSON.decodeFromString(LIST_SERIALIZER, file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
        return restored.map { item ->
            when (item.state) {
                DesktopDownloadState.QUEUED,
                DesktopDownloadState.RESOLVING,
                DesktopDownloadState.DOWNLOADING,
                DesktopDownloadState.TAGGING,
                -> item.copy(
                    state = DesktopDownloadState.FAILED,
                    failureReason = item.failureReason ?: "Interrupted before completion",
                )
                else -> item
            }
        }
    }

    fun persistItems(paths: DesktopPaths, items: List<DesktopDownloadItem>, logger: DesktopLogger?) {
        runCatching {
            paths.ensureDirectories()
            DesktopAtomicFiles.writeText(
                File(paths.dataDir, DOWNLOADS_FILE),
                JSON.encodeToString(LIST_SERIALIZER, items),
            )
        }.onFailure { err ->
            logger?.warn("DesktopDownloads", "Failed to persist downloads state", err)
        }
    }

    fun fetchCoverBytes(fetcher: DesktopStreamFetcher, url: String): ByteArray? = runCatching {
        fetcher.open(url, emptyMap()).use { fetched ->
            if (fetched.statusCode !in 200..299) return null
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val n = fetched.inputStream.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_COVER_BYTES) return null
                out.write(buf, 0, n)
            }
            out.toByteArray().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    fun validateAudioHeader(file: File, stream: AudioStream, contentType: String?) {
        val head = readHeader(file, 64)
        val ascii = String(head, Charsets.ISO_8859_1).trimStart()
        if ((contentType?.contains("text/html", ignoreCase = true) == true) ||
            ascii.startsWith("<!DOCTYPE", ignoreCase = true) ||
            ascii.startsWith("<html", ignoreCase = true)
        ) {
            throw IOException("Source did not send an audio file")
        }
        val expectsFlac = stream.codec.equals("flac", ignoreCase = true) ||
            stream.mimeType.equals("audio/flac", ignoreCase = true)
        if (expectsFlac && !startsWithAscii(head, "fLaC")) {
            throw IOException("Source did not send a FLAC file")
        }
    }

    fun detectFileExtension(file: File, stream: AudioStream): String {
        val head = readHeader(file, 64)
        return when {
            startsWithAscii(head, "fLaC") -> "flac"
            startsWithAscii(head, "ID3") -> "mp3"
            head.size >= 2 && (head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xE0) == 0xE0 -> "mp3"
            startsWithAscii(head, "OggS") -> {
                if (String(head, Charsets.ISO_8859_1).contains("OpusHead")) "opus" else "ogg"
            }
            startsWithAscii(head, "RIFF") && head.size >= 12 &&
                String(head, 8, 4, Charsets.ISO_8859_1) == "WAVE" -> "wav"
            startsWithAscii(head, "FORM") && head.size >= 12 &&
                String(head, 8, 4, Charsets.ISO_8859_1) in setOf("AIFF", "AIFC") -> "aiff"
            head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "m4a"
            else -> extensionFromMetadata(stream)
        }
    }

    fun allocateFinalFile(
        dir: File,
        track: DesktopAudioTrack,
        extension: String,
        existingItems: List<DesktopDownloadItem>,
    ): File {
        val baseLabel = when {
            track.artist.isNotBlank() && track.title.isNotBlank() -> "${track.artist} - ${track.title}"
            track.title.isNotBlank() -> track.title
            else -> track.id
        }
        val cleanBase = sanitizeFileName(baseLabel).take(MAX_FILENAME_CHARS).ifBlank { "track" }
        val candidate = File(dir, "$cleanBase.$extension")
        val existingOwner = existingItems.firstOrNull {
            it.outputPath != null && File(it.outputPath).absolutePath == candidate.absolutePath
        }
        if (existingOwner != null && existingOwner.trackId != track.id) {
            val suffix = sanitizeFileName(track.id).take(8).ifBlank { "dup" }
            return File(dir, "$cleanBase ($suffix).$extension")
        }
        return candidate
    }

    fun sanitizeFileName(raw: String): String = raw
        .replace(INVALID_FILE_CHARS, "_")
        .replace(WHITESPACE_RE, " ")
        .trim()
        .trimEnd('.', ' ')
        .ifBlank { "untitled" }

    fun moveReplacing(source: File, target: File) {
        val src = source.toPath()
        val dst = target.toPath()
        try {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun extensionFromMetadata(stream: AudioStream): String {
        val codec = stream.codec?.lowercase(Locale.ROOT).orEmpty()
        return when {
            codec == "flac" || codec == "dash-flac" -> "flac"
            codec == "mp3" -> "mp3"
            codec == "m4a" || codec == "aac" || codec == "alac" -> "m4a"
            codec == "opus" -> "opus"
            codec == "ogg" || codec == "vorbis" -> "ogg"
            codec == "wav" -> "wav"
            stream.mimeType?.contains("flac", ignoreCase = true) == true -> "flac"
            stream.mimeType?.contains("mpeg", ignoreCase = true) == true -> "mp3"
            stream.mimeType?.contains("mp4", ignoreCase = true) == true -> "m4a"
            stream.mimeType?.contains("ogg", ignoreCase = true) == true -> "ogg"
            stream.mimeType?.contains("wav", ignoreCase = true) == true -> "wav"
            else -> "mp3"
        }
    }

    private fun readHeader(file: File, maxBytes: Int): ByteArray {
        val len = minOf(file.length(), maxBytes.toLong()).toInt()
        if (len <= 0) return ByteArray(0)
        val buf = ByteArray(len)
        RandomAccessFile(file, "r").use { it.readFully(buf) }
        return buf
    }

    private fun startsWithAscii(bytes: ByteArray, prefix: String): Boolean {
        if (bytes.size < prefix.length) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i].code.toByte()) return false
        }
        return true
    }
}
