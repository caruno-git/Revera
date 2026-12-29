/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

internal class WindowsSmtcArtworkCache(
    private val cacheDir: File?,
    private val logger: DesktopLogger? = null,
    private val coverArtExtractor: ((String) -> ByteArray?)? = null,
    private val httpClient: OkHttpClient? = null,
    private val artworkDownloader: ((String, File) -> File?)? = null,
    private val typedExtensions: Boolean = false,
    private val localArtworkSubdir: String = SMTC_ARTWORK_DIR,
    private val remoteArtworkSubdir: String = SHARED_ARTWORK_DIR,
) {
    private val client: OkHttpClient by lazy {
        httpClient ?: OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun resolveCachedImageFile(coverUrl: String?, coverLocalPath: String?): File? {
        val localTrimmed = coverLocalPath?.trim().orEmpty()
        if (localTrimmed.isNotEmpty()) {
            val localFile = if (localTrimmed.startsWith("file:", ignoreCase = true)) {
                fileFromUri(localTrimmed)
            } else {
                File(localTrimmed)
            }
            if (localFile != null) {
                if (isValidImageFile(localFile)) {
                    return localFile
                }
                if (cacheDir != null && localFile.isFile) {
                    val localDir = File(cacheDir, localArtworkSubdir)
                    val hash = sha256Hex(localCacheKey(localTrimmed, localFile))
                    findCachedFile(localDir, hash)?.let { return it }
                }
            }
        }
        val urlTrimmed = coverUrl?.trim().orEmpty()
        if (urlTrimmed.isNotEmpty()) {
            if (urlTrimmed.startsWith("file:", ignoreCase = true)) {
                val file = fileFromUri(urlTrimmed)
                if (file != null && if (typedExtensions) isValidImageFile(file) else isNonEmptyBoundedFile(file)) {
                    return file
                }
            } else if (!urlTrimmed.startsWith("http://", ignoreCase = true) &&
                !urlTrimmed.startsWith("https://", ignoreCase = true) &&
                !urlTrimmed.startsWith("spotify:image:", ignoreCase = true)
            ) {
                val file = File(urlTrimmed)
                if (isValidImageFile(file)) return file
            } else if (cacheDir != null) {
                val artworkDir = File(cacheDir, remoteArtworkSubdir)
                for (candidate in resolveArtworkUrlCandidates(urlTrimmed)) {
                    findCachedFile(artworkDir, sha256Hex(candidate))?.let { return it }
                }
            }
        }
        return null
    }

    fun fetchImageFile(coverUrl: String?, coverLocalPath: String?): File? {
        resolveCachedImageFile(coverUrl, coverLocalPath)?.let { return it }
        val root = cacheDir ?: return null

        val localTrimmed = coverLocalPath?.trim().orEmpty()
        if (localTrimmed.isNotEmpty() && coverArtExtractor != null) {
            val localFile = if (localTrimmed.startsWith("file:", ignoreCase = true)) {
                fileFromUri(localTrimmed)
            } else {
                File(localTrimmed)
            }
            if (localFile != null && localFile.isFile) {
                val bytes = try {
                    coverArtExtractor.invoke(localFile.absolutePath)
                } catch (e: Exception) {
                    logger?.debug(TAG, "OS media cover art extraction skipped: ${e.message}")
                    null
                }
                if (bytes != null && bytes.isNotEmpty() && bytes.size <= MAX_ARTWORK_BYTES) {
                    val dir = File(root, localArtworkSubdir).apply { mkdirs() }
                    val hash = sha256Hex(localCacheKey(localTrimmed, localFile))
                    val target = buildCacheFile(dir, hash, bytes, contentType = null)
                    if (writeAtomically(dir, target, bytes)) {
                        if (typedExtensions) pruneTypedCacheIfNeeded(dir, target)
                        return target
                    }
                }
            }
        }

        val urlTrimmed = coverUrl?.trim().orEmpty()
        if (urlTrimmed.isEmpty()) return null
        val candidates = resolveArtworkUrlCandidates(urlTrimmed)
            .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
        if (candidates.isEmpty()) return null

        val artworkDir = File(root, remoteArtworkSubdir).apply { mkdirs() }
        val sharedDir = File(root, SHARED_ARTWORK_DIR)
        for (candidate in candidates) {
            val hash = sha256Hex(candidate)
            findCachedFile(artworkDir, hash)?.let { return it }
            if (typedExtensions && remoteArtworkSubdir != SHARED_ARTWORK_DIR) {
                promoteSharedImgToTyped(sharedDir, artworkDir, hash)?.let { return it }
            }
            val downloaded = if (artworkDownloader != null) {
                runCustomDownloader(candidate, artworkDir, hash)
            } else {
                downloadUrlToFile(candidate, artworkDir, hash)
            }
            if (downloaded != null && isNonEmptyBoundedFile(downloaded)) {
                if (typedExtensions) pruneTypedCacheIfNeeded(artworkDir, downloaded)
                return downloaded
            }
        }
        return null
    }

    private fun localCacheKey(rawLocal: String, localFile: File): String =
        if (typedExtensions) "$rawLocal|${localFile.length()}|${localFile.lastModified()}" else rawLocal

    private fun findCachedFile(dir: File, hash: String): File? {
        if (!typedExtensions) {
            val file = File(dir, "$hash.img")
            return if (isNonEmptyBoundedFile(file)) file else null
        }
        for (ext in TYPED_IMAGE_EXTENSIONS) {
            val file = File(dir, "$hash.$ext")
            if (isNonEmptyBoundedFile(file)) return file
        }
        return null
    }

    private fun buildCacheFile(dir: File, hash: String, bytes: ByteArray, contentType: String?): File {
        val ext = if (typedExtensions) detectImageExtension(bytes, contentType) ?: DEFAULT_IMAGE_EXT else "img"
        return File(dir, "$hash.$ext")
    }

    private fun promoteSharedImgToTyped(sharedDir: File, targetDir: File, hash: String): File? {
        val sharedFile = File(sharedDir, "$hash.img")
        if (!isNonEmptyBoundedFile(sharedFile)) return null
        val bytes = try {
            Files.readAllBytes(sharedFile.toPath())
        } catch (e: IOException) {
            logger?.debug(TAG, "Shared artwork read failed: ${e.message}")
            return null
        }
        if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return null
        val target = buildCacheFile(targetDir, hash, bytes, contentType = null)
        if (!writeAtomically(targetDir, target, bytes)) return null
        pruneTypedCacheIfNeeded(targetDir, target)
        return target
    }

    private fun runCustomDownloader(candidate: String, dir: File, hash: String): File? {
        val downloader = artworkDownloader ?: return null
        if (!typedExtensions) {
            return downloader.invoke(candidate, File(dir, "$hash.img"))
        }
        val stage = File(dir, "$hash.${Thread.currentThread().id}.dl.tmp")
        return try {
            val produced = downloader.invoke(candidate, stage) ?: return null
            if (!isNonEmptyBoundedFile(produced)) return null
            val header = readHeaderBytes(produced, 16)
            val ext = detectImageExtension(header) ?: DEFAULT_IMAGE_EXT
            val target = File(dir, "$hash.$ext")
            if (produced.absolutePath == target.absolutePath) return target
            if (produced.absolutePath == stage.absolutePath) {
                moveReplacing(stage, target)
                target
            } else {
                val bytes = Files.readAllBytes(produced.toPath())
                if (bytes.isNotEmpty() && bytes.size <= MAX_ARTWORK_BYTES && writeAtomically(dir, target, bytes)) {
                    target
                } else {
                    null
                }
            }
        } catch (e: IOException) {
            logger?.debug(TAG, "Custom artwork download staging failed for $candidate: ${e.message}")
            null
        } finally {
            if (stage.exists()) stage.delete()
        }
    }

    private fun downloadUrlToFile(url: String, dir: File, hash: String): File? {
        return try {
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val contentType = resp.header("Content-Type")
                val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                if (mime != null && (mime.startsWith("text/") || mime == "application/json")) {
                    return@use null
                }
                val bytes = resp.body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return@use null
                val target = buildCacheFile(dir, hash, bytes, contentType)
                if (writeAtomically(dir, target, bytes)) target else null
            }
        } catch (e: IOException) {
            logger?.debug(TAG, "OS media artwork download failed for $url: ${e.message}")
            null
        } catch (e: IllegalArgumentException) {
            logger?.debug(TAG, "OS media artwork URL invalid ($url): ${e.message}")
            null
        }
    }

    private fun writeAtomically(dir: File, target: File, bytes: ByteArray): Boolean {
        val tmp = File(dir, "${target.name}.${Thread.currentThread().id}.tmp")
        return try {
            tmp.writeBytes(bytes)
            moveReplacing(tmp, target)
            true
        } catch (e: IOException) {
            logger?.debug(TAG, "OS media artwork cache write failed: ${e.message}")
            false
        } finally {
            if (tmp.exists()) {
                tmp.delete()
            }
        }
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun readHeaderBytes(file: File, maxLen: Int): ByteArray =
        file.inputStream().use { input ->
            val buf = ByteArray(maxLen)
            val read = input.read(buf)
            if (read <= 0) ByteArray(0) else if (read == maxLen) buf else buf.copyOf(read)
        }

    private fun pruneTypedCacheIfNeeded(dir: File, keepFile: File) {
        val files = dir.listFiles { f ->
            f.isFile && f.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
        } ?: return
        var remainingCount = files.size
        var remainingBytes = files.sumOf { it.length() }
        if (remainingCount <= MAX_TYPED_CACHE_FILES && remainingBytes <= MAX_TYPED_CACHE_BYTES) return
        val keepPath = keepFile.absolutePath
        for (entry in files.sortedBy { it.lastModified() }) {
            if (remainingCount <= MAX_TYPED_CACHE_FILES && remainingBytes <= MAX_TYPED_CACHE_BYTES) break
            if (entry.absolutePath == keepPath) continue
            val len = entry.length()
            if (entry.delete() || !entry.exists()) {
                remainingCount -= 1
                remainingBytes -= len
            }
        }
    }

    companion object {
        private const val TAG = "OsMediaArtCache"
        internal const val SHARED_ARTWORK_DIR = "artwork"
        internal const val SMTC_ARTWORK_DIR = "smtc-artwork"
        internal const val MPRIS_ARTWORK_DIR = "mpris-artwork"
        private const val DEFAULT_IMAGE_EXT = "jpg"
        private const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024
        private const val MAX_TYPED_CACHE_FILES = 64
        private const val MAX_TYPED_CACHE_BYTES = 32L * 1024L * 1024L
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
        private val TYPED_IMAGE_EXTENSIONS = listOf("jpg", "png", "webp", "bmp", "gif")

        internal fun hasImageExtension(pathOrUri: String): Boolean {
            val trimmed = pathOrUri.trim()
            if (trimmed.isEmpty()) return false
            val withoutQuery = trimmed.substringBefore('#').substringBefore('?')
            val lastSlash = maxOf(withoutQuery.lastIndexOf('/'), withoutQuery.lastIndexOf('\\'))
            val fileName = if (lastSlash >= 0) withoutQuery.substring(lastSlash + 1) else withoutQuery
            val dot = fileName.lastIndexOf('.')
            if (dot <= 0 || dot >= fileName.lastIndex) return false
            return fileName.substring(dot + 1).lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
        }

        internal fun isValidImageFile(file: File): Boolean =
            isNonEmptyBoundedFile(file) && file.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

        private fun isNonEmptyBoundedFile(file: File): Boolean =
            file.isFile && file.length() in 1L..MAX_ARTWORK_BYTES

        internal fun toFileUri(file: File): String =
            file.toPath().toUri().toASCIIString()

        internal fun normalizeFileUri(rawUri: String): String {
            val trimmed = rawUri.trim()
            if (!trimmed.startsWith("file:", ignoreCase = true)) return trimmed
            val rest = trimmed.substring(5)
            return when {
                rest.startsWith("//") -> "file:$rest"
                rest.startsWith("/") -> "file://$rest"
                else -> "file:///$rest"
            }
        }

        internal fun fileFromUri(rawUri: String): File? {
            val normalized = normalizeFileUri(rawUri)
            if (!normalized.startsWith("file://", ignoreCase = true)) return null
            return runCatching { File(URI(normalized)) }.getOrElse {
                val rawPath = normalized.substring("file://".length)
                rawPath.takeIf { it.isNotBlank() }?.let(::File)
            }
        }

        internal fun detectImageExtension(bytes: ByteArray, contentType: String? = null): String? {
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte() &&
                bytes[4] == 0x0D.toByte() &&
                bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() &&
                bytes[7] == 0x0A.toByte()
            ) {
                return "png"
            }
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return "jpg"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            ) {
                return "webp"
            }
            if (bytes.size >= 2 &&
                bytes[0] == 'B'.code.toByte() &&
                bytes[1] == 'M'.code.toByte()
            ) {
                return "bmp"
            }
            if (bytes.size >= 6 &&
                bytes[0] == 'G'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == '8'.code.toByte() &&
                (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
                bytes[5] == 'a'.code.toByte()
            ) {
                return "gif"
            }
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            return when (mime) {
                "image/png" -> "png"
                "image/jpeg", "image/jpg" -> "jpg"
                "image/webp" -> "webp"
                "image/bmp", "image/x-ms-bmp" -> "bmp"
                "image/gif" -> "gif"
                else -> null
            }
        }

        private fun upgradeSpotifyImageId(id: String): String? = when {
            id.startsWith("ab67616d00004851") -> "ab67616d0000b273" + id.removePrefix("ab67616d00004851")
            id.startsWith("ab67616d00001e02") -> "ab67616d0000b273" + id.removePrefix("ab67616d00001e02")
            id.startsWith("ab6761610000f178") -> "ab6761610000e5eb" + id.removePrefix("ab6761610000f178")
            id.startsWith("ab67616100005174") -> "ab6761610000e5eb" + id.removePrefix("ab67616100005174")
            else -> null
        }

        internal fun resolveArtworkUrlCandidates(rawUrl: String): List<String> {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.startsWith("spotify:image:", ignoreCase = true)) {
                val id = trimmed.substring("spotify:image:".length).trim()
                if (id.isEmpty()) return emptyList()
                val upgradedId = upgradeSpotifyImageId(id)
                return buildList {
                    if (upgradedId != null && upgradedId != id) {
                        add("https://i.scdn.co/image/$upgradedId")
                    }
                    add("https://i.scdn.co/image/$id")
                    if (upgradedId != null && upgradedId != id) {
                        add("https://image-cdn-ak.spotifycdn.com/image/$upgradedId")
                    }
                    add("https://image-cdn-ak.spotifycdn.com/image/$id")
                }
            }
            val upgraded = when {
                trimmed.contains("/ab67616d00004851") -> trimmed.replace("/ab67616d00004851", "/ab67616d0000b273")
                trimmed.contains("/ab67616d00001e02") -> trimmed.replace("/ab67616d00001e02", "/ab67616d0000b273")
                trimmed.contains("/ab6761610000f178") -> trimmed.replace("/ab6761610000f178", "/ab6761610000e5eb")
                trimmed.contains("/ab67616100005174") -> trimmed.replace("/ab67616100005174", "/ab6761610000e5eb")
                else -> null
            }
            return if (upgraded != null && upgraded != trimmed) listOf(upgraded, trimmed) else listOf(trimmed)
        }

        internal fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
            return sb.toString()
        }
    }
}
