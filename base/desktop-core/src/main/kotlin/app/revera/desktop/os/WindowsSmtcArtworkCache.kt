/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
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
            val localFile = File(localTrimmed)
            if (isValidImageFile(localFile)) {
                return localFile
            }
            if (cacheDir != null && localFile.isFile) {
                val extracted = File(File(cacheDir, SMTC_ARTWORK_DIR), "${sha256Hex(localTrimmed)}.img")
                if (isNonEmptyBoundedFile(extracted)) {
                    return extracted
                }
            }
        }
        val urlTrimmed = coverUrl?.trim().orEmpty()
        if (urlTrimmed.isNotEmpty()) {
            if (urlTrimmed.startsWith("file://")) {
                val file = File(urlTrimmed.removePrefix("file://"))
                if (isNonEmptyBoundedFile(file)) return file
            } else if (!urlTrimmed.startsWith("http://") && !urlTrimmed.startsWith("https://") &&
                !urlTrimmed.startsWith("spotify:image:", ignoreCase = true)
            ) {
                val file = File(urlTrimmed)
                if (isValidImageFile(file)) return file
            } else if (cacheDir != null) {
                val artworkDir = File(cacheDir, SHARED_ARTWORK_DIR)
                for (candidate in resolveArtworkUrlCandidates(urlTrimmed)) {
                    val diskFile = File(artworkDir, "${sha256Hex(candidate)}.img")
                    if (isNonEmptyBoundedFile(diskFile)) {
                        return diskFile
                    }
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
            val localFile = File(localTrimmed)
            if (localFile.isFile) {
                val bytes = try {
                    coverArtExtractor.invoke(localTrimmed)
                } catch (e: Exception) {
                    logger?.debug(TAG, "SMTC cover art extraction skipped: ${e.message}")
                    null
                }
                if (bytes != null && bytes.isNotEmpty() && bytes.size <= MAX_ARTWORK_BYTES) {
                    val dir = File(root, SMTC_ARTWORK_DIR).apply { mkdirs() }
                    val target = File(dir, "${sha256Hex(localTrimmed)}.img")
                    if (writeAtomically(dir, target, bytes)) {
                        return target
                    }
                }
            }
        }

        val urlTrimmed = coverUrl?.trim().orEmpty()
        if (urlTrimmed.isEmpty()) return null
        val candidates = resolveArtworkUrlCandidates(urlTrimmed)
            .filter { it.startsWith("http://") || it.startsWith("https://") }
        if (candidates.isEmpty()) return null

        val artworkDir = File(root, SHARED_ARTWORK_DIR).apply { mkdirs() }
        for (candidate in candidates) {
            val target = File(artworkDir, "${sha256Hex(candidate)}.img")
            if (isNonEmptyBoundedFile(target)) return target
            val downloaded = if (artworkDownloader != null) {
                artworkDownloader.invoke(candidate, target)
            } else {
                downloadUrlToFile(candidate, artworkDir, target)
            }
            if (downloaded != null && isNonEmptyBoundedFile(downloaded)) {
                return downloaded
            }
        }
        return null
    }

    private fun downloadUrlToFile(url: String, dir: File, target: File): File? {
        return try {
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return@use null
                if (writeAtomically(dir, target, bytes)) target else null
            }
        } catch (e: IOException) {
            logger?.debug(TAG, "SMTC artwork download failed for $url: ${e.message}")
            null
        } catch (e: IllegalArgumentException) {
            logger?.debug(TAG, "SMTC artwork URL invalid ($url): ${e.message}")
            null
        }
    }

    private fun writeAtomically(dir: File, target: File, bytes: ByteArray): Boolean {
        val tmp = File(dir, "${target.name}.${Thread.currentThread().id}.tmp")
        return try {
            tmp.writeBytes(bytes)
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: IOException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (e: IOException) {
            logger?.debug(TAG, "SMTC artwork cache write failed: ${e.message}")
            false
        } finally {
            if (tmp.exists()) {
                tmp.delete()
            }
        }
    }

    companion object {
        private const val TAG = "WindowsSmtcArt"
        private const val SHARED_ARTWORK_DIR = "artwork"
        private const val SMTC_ARTWORK_DIR = "smtc-artwork"
        private const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp")

        internal fun isValidImageFile(file: File): Boolean =
            isNonEmptyBoundedFile(file) && file.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

        private fun isNonEmptyBoundedFile(file: File): Boolean =
            file.isFile && file.length() in 1L..MAX_ARTWORK_BYTES

        internal fun resolveArtworkUrlCandidates(rawUrl: String): List<String> {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.startsWith("spotify:image:", ignoreCase = true)) {
                val id = trimmed.substringAfter("spotify:image:")
                return listOf("https://i.scdn.co/image/$id", "https://image-cdn-ak.spotifycdn.com/image/$id")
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
