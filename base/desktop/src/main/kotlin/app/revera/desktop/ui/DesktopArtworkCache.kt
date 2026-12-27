/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt

internal class ByteBoundedBitmapLruCache(private val maxBytes: Long) {
    private data class Entry(val bitmap: ImageBitmap, val byteSize: Long)

    private val lock = Any()
    private val map = LinkedHashMap<String, Entry>(64, 0.75f, true)
    private var currentBytes: Long = 0L

    operator fun get(key: String): ImageBitmap? = synchronized(lock) { map[key]?.bitmap }
    operator fun set(key: String, bitmap: ImageBitmap) = put(key, bitmap)

    fun put(key: String, bitmap: ImageBitmap) {
        val entryBytes = DesktopArtworkLoader.estimateBitmapBytes(bitmap)
        val budget = maxBytes.coerceAtLeast(0L)
        synchronized(lock) {
            map.remove(key)?.let { prev -> currentBytes -= prev.byteSize }
            if (entryBytes > budget) {
                evictToBudgetLocked(budget)
                return
            }
            map[key] = Entry(bitmap, entryBytes)
            currentBytes += entryBytes
            evictToBudgetLocked(budget)
        }
    }

    fun remove(key: String): ImageBitmap? = synchronized(lock) {
        val removed = map.remove(key) ?: return null
        currentBytes = if (map.isEmpty()) 0L else (currentBytes - removed.byteSize).coerceAtLeast(0L)
        removed.bitmap
    }

    fun clear() = synchronized(lock) {
        map.clear()
        currentBytes = 0L
    }

    fun sizeBytes(): Long = synchronized(lock) { currentBytes }
    fun entryCount(): Int = synchronized(lock) { map.size }

    private fun evictToBudgetLocked(budget: Long) {
        val iterator = map.entries.iterator()
        while (currentBytes > budget && iterator.hasNext()) {
            val eldest = iterator.next()
            currentBytes -= eldest.value.byteSize
            iterator.remove()
        }
        if (map.isEmpty() || currentBytes < 0L) currentBytes = 0L
    }
}

internal object DesktopArtworkDiskStore {
    const val DEFAULT_MAX_DISK_CACHE_BYTES = 150L * 1024L * 1024L
    private const val MAX_CONCURRENT_DOWNLOADS = 6
    private const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
    private const val DISK_TOUCH_INTERVAL_MS = 60_000L
    private const val DISK_PRUNE_WRITE_INTERVAL = 16

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private val diskWriteCounter = AtomicInteger(0)
    private val diskPruneRunning = AtomicBoolean(false)

    suspend fun loadRemoteOrFileBytes(
        url: String,
        cacheRoot: File,
        preferHighRes: Boolean,
        pruneScope: CoroutineScope,
    ): ByteArray? {
        val candidates = resolveArtworkUrlCandidates(url, preferHighRes)
        val first = candidates.firstOrNull() ?: return null
        if (first.startsWith("file://")) {
            return withContext(Dispatchers.IO) { readBoundedFile(File(first.removePrefix("file://"))) }
        }
        if (!first.startsWith("http://") && !first.startsWith("https://")) {
            return withContext(Dispatchers.IO) { readBoundedFile(File(first)) }
        }
        val artworkDir = withContext(Dispatchers.IO) { File(cacheRoot, "artwork").apply { mkdirs() } }
        for (candidate in candidates) {
            val diskFile = File(artworkDir, "${sha256Hex(candidate)}.img")
            val cached = withContext(Dispatchers.IO) { readDiskCacheHit(diskFile) }
            if (cached != null) return cached
            val downloaded = downloadSemaphore.withPermit {
                withContext(Dispatchers.IO) {
                    readDiskCacheHit(diskFile) ?: downloadAndPersistCandidate(candidate, artworkDir, diskFile, pruneScope)
                }
            }
            if (downloaded != null) return downloaded
        }
        return null
    }

    fun readBoundedFile(file: File): ByteArray? =
        if (file.isFile && file.length() in 1L..MAX_IMAGE_BYTES) runCatching { file.readBytes() }.getOrNull() else null

    fun pruneDiskCache(artworkDir: File, maxBytes: Long = DEFAULT_MAX_DISK_CACHE_BYTES) {
        if (!artworkDir.isDirectory) return
        data class DiskEntry(val file: File, val length: Long, val lastModified: Long)
        val rawFiles = artworkDir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return
        val entries = rawFiles.map { f -> DiskEntry(f, f.length().coerceAtLeast(0L), f.lastModified()) }
        val budget = maxBytes.coerceAtLeast(0L)
        var totalBytes = entries.sumOf { it.length }
        if (totalBytes <= budget) return

        for (entry in entries.sortedWith(compareBy<DiskEntry> { it.lastModified }.thenBy { it.file.name })) {
            if (totalBytes <= budget) break
            if (runCatching { entry.file.delete() }.getOrDefault(false) || !entry.file.exists()) {
                totalBytes -= entry.length
            }
        }
    }

    fun resolveArtworkUrlCandidates(rawUrl: String, preferHighRes: Boolean = true): List<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("spotify:image:", ignoreCase = true)) {
            val id = trimmed.substringAfter("spotify:image:")
            return listOf("https://i.scdn.co/image/$id", "https://image-cdn-ak.spotifycdn.com/image/$id")
        }
        if (!preferHighRes) return listOf(trimmed)
        val upgraded = when {
            trimmed.contains("/ab67616d00004851") -> trimmed.replace("/ab67616d00004851", "/ab67616d0000b273")
            trimmed.contains("/ab67616d00001e02") -> trimmed.replace("/ab67616d00001e02", "/ab67616d0000b273")
            trimmed.contains("/ab6761610000f178") -> trimmed.replace("/ab6761610000f178", "/ab6761610000e5eb")
            trimmed.contains("/ab67616100005174") -> trimmed.replace("/ab67616100005174", "/ab6761610000e5eb")
            else -> null
        }
        return if (upgraded != null && upgraded != trimmed) listOf(upgraded, trimmed) else listOf(trimmed)
    }

    fun decodeSkiaBitmap(bytes: ByteArray, maxDimensionPx: Int): ImageBitmap? = runCatching {
        val decoded = SkiaImage.makeFromEncoded(bytes)
        try {
            val srcW = decoded.width
            val srcH = decoded.height
            if (srcW <= 0 || srcH <= 0) return@runCatching null
            val cap = maxDimensionPx.coerceAtLeast(1)
            if (srcW <= cap && srcH <= cap) return@runCatching decoded.toComposeImageBitmap()
            val scale = min(cap.toFloat() / srcW.toFloat(), cap.toFloat() / srcH.toFloat())
            scaleSkiaImageToComposeBitmap(
                decoded,
                srcW,
                srcH,
                (srcW * scale).roundToInt().coerceIn(1, cap),
                (srcH * scale).roundToInt().coerceIn(1, cap),
            )
        } finally {
            decoded.close()
        }
    }.getOrNull()

    fun scaleSkiaImageToComposeBitmap(src: SkiaImage, srcW: Int, srcH: Int, dstW: Int, dstH: Int): ImageBitmap {
        val surface = Surface.makeRasterN32Premul(dstW, dstH)
        try {
            surface.canvas.drawImageRect(
                src,
                Rect.makeWH(srcW.toFloat(), srcH.toFloat()),
                Rect.makeWH(dstW.toFloat(), dstH.toFloat()),
                SamplingMode.LINEAR,
                null,
                true,
            )
            val snapshot = surface.makeImageSnapshot()
            try {
                return snapshot.toComposeImageBitmap()
            } finally {
                snapshot.close()
            }
        } finally {
            surface.close()
        }
    }

    fun evictIdleConnections() {
        runCatching { httpClient.connectionPool.evictAll() }
    }

    fun shutdown() {
        runCatching { httpClient.dispatcher.cancelAll() }
        runCatching { httpClient.connectionPool.evictAll() }
        runCatching { httpClient.dispatcher.executorService.shutdown() }
    }

    private fun readDiskCacheHit(diskFile: File): ByteArray? {
        val bytes = readBoundedFile(diskFile) ?: return null
        val now = System.currentTimeMillis()
        if (now - diskFile.lastModified() > DISK_TOUCH_INTERVAL_MS) {
            runCatching { diskFile.setLastModified(now) }
        }
        return bytes
    }

    private fun downloadAndPersistCandidate(
        candidate: String,
        artworkDir: File,
        diskFile: File,
        pruneScope: CoroutineScope,
    ): ByteArray? = runCatching {
        val req = Request.Builder().url(candidate).get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val bytes = resp.body.bytes()
            if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return@use null
            writeDiskCacheAtomically(artworkDir, diskFile, bytes)
            scheduleDiskCachePruneIfNeeded(artworkDir, pruneScope)
            bytes
        }
    }.getOrNull()

    private fun writeDiskCacheAtomically(artworkDir: File, diskFile: File, bytes: ByteArray) {
        val tmpFile = File(artworkDir, "${diskFile.name}.${Thread.currentThread().id}.tmp")
        try {
            tmpFile.writeBytes(bytes)
            Files.move(tmpFile.toPath(), diskFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            runCatching {
                if (tmpFile.isFile) Files.move(tmpFile.toPath(), diskFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                else diskFile.writeBytes(bytes)
            }
        } finally {
            if (tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    private fun scheduleDiskCachePruneIfNeeded(artworkDir: File, pruneScope: CoroutineScope) {
        val writes = diskWriteCounter.incrementAndGet()
        if (writes != 1 && writes % DISK_PRUNE_WRITE_INTERVAL != 0) return
        if (!diskPruneRunning.compareAndSet(false, true)) return
        pruneScope.launch {
            try {
                pruneDiskCache(artworkDir, DEFAULT_MAX_DISK_CACHE_BYTES)
            } finally {
                diskPruneRunning.set(false)
            }
        }
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
        return sb.toString()
    }
}
