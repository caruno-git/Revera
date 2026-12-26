/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import app.revera.desktop.contracts.DesktopAppServices
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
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

    fun clear() = synchronized(lock) { map.clear(); currentBytes = 0L }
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

/** Byte-bounded LRU artwork cache + deduplicated Skia decoder + 48x48 downsampled color extractor. */
object DesktopArtworkLoader {
    internal const val DEFAULT_MAX_MEMORY_BYTES = 32L * 1024L * 1024L
    internal const val DEFAULT_MAX_DISK_CACHE_BYTES = 150L * 1024L * 1024L
    internal const val MAX_COVER_DIMENSION_PX = 384
    internal const val MAX_WALLPAPER_DIMENSION_PX = 1920
    internal const val COLOR_EXTRACTION_MAX_DIM = 48

    private const val MAX_PALETTE_ENTRIES = 256
    private const val MAX_CONCURRENT_DOWNLOADS = 6
    private const val MAX_CONCURRENT_DECODES = 2
    private const val FAST_SCROLL_DECODE_DELAY_MS = 28L
    private const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
    private const val DISK_TOUCH_INTERVAL_MS = 60_000L
    private const val DISK_PRUNE_WRITE_INTERVAL = 16
    private const val HUE_BIN_COUNT = 18
    private const val HUE_BIN_DEGREES = 360f / HUE_BIN_COUNT
    private const val ACCENT_GRID_SIZE = 24
    private const val MESH_GRID_SIZE = 16
    private const val MIN_OPAQUE_ALPHA = 0.7f
    private const val MIN_CHROMATIC_CHROMA = 0.12f
    private const val MIN_CHROMATIC_LUMA = 0.08f
    private const val MAX_CHROMATIC_LUMA = 0.92f
    private const val MIN_CHROMATIC_RATIO = 0.06f
    private const val MIN_WINNING_BIN_RATIO = 0.03f

    private val httpClient = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()

    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private val decodeSemaphore = Semaphore(MAX_CONCURRENT_DECODES)
    private val inFlightLoads = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
    private val diskWriteCounter = AtomicInteger(0)
    private val diskPruneRunning = AtomicBoolean(false)
    private val memoryCache = ByteBoundedBitmapLruCache(DEFAULT_MAX_MEMORY_BYTES)
    private val accentCache: MutableMap<String, Color> = boundedLruMap(MAX_PALETTE_ENTRIES)
    private val meshPaletteCache: MutableMap<String, List<Color>> = boundedLruMap(MAX_PALETTE_ENTRIES)

    private fun <V> boundedLruMap(maxEntries: Int): MutableMap<String, V> = Collections.synchronizedMap(
        object : LinkedHashMap<String, V>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>): Boolean = size > maxEntries
        },
    )

    internal fun estimateBitmapBytes(bitmap: ImageBitmap): Long =
        max(4L, bitmap.width.toLong() * bitmap.height.toLong() * 4L)

    internal fun memoryCacheBytes(): Long = memoryCache.sizeBytes()
    internal fun memoryCacheEntryCount(): Int = memoryCache.entryCount()

    internal fun evictMemoryKey(key: String) {
        memoryCache.remove(key); accentCache.remove(key); meshPaletteCache.remove(key)
    }

    internal fun clearMemoryCache() {
        memoryCache.clear(); accentCache.clear(); meshPaletteCache.clear()
    }

    fun peekCached(coverUrl: String?, localPath: String?, maxDimensionPx: Int = MAX_COVER_DIMENSION_PX): ImageBitmap? {
        val base = buildKey(coverUrl, localPath) ?: return null
        val cap = maxDimensionPx.coerceIn(32, MAX_COVER_DIMENSION_PX)
        if (cap < MAX_COVER_DIMENSION_PX) memoryCache["$base@$cap"]?.let { return it }
        return memoryCache[base]
    }

    internal fun seedArtworkCache(coverUrl: String, bitmap: ImageBitmap) { memoryCache["url:$coverUrl"] = bitmap }

    suspend fun load(
        coverUrl: String?,
        localPath: String?,
        services: DesktopAppServices,
        maxDimensionPx: Int = MAX_COVER_DIMENSION_PX,
    ): ImageBitmap? {
        val base = buildKey(coverUrl, localPath) ?: return null
        val cap = maxDimensionPx.coerceIn(32, MAX_COVER_DIMENSION_PX)
        memoryCache[base]?.let { return it }
        val key = if (cap < MAX_COVER_DIMENSION_PX) "$base@$cap" else base
        memoryCache[key]?.let { return it }
        return loadOrPut(key) {
            val bytes = when {
                !localPath.isNullOrBlank() -> withContext(Dispatchers.IO) { services.localMusic.readCoverArt(localPath) }
                !coverUrl.isNullOrBlank() -> loadRemoteOrFileBytes(coverUrl, services.os.paths.cacheDir, preferHighRes = cap > 128)
                else -> null
            } ?: return@loadOrPut null
            decodeSemaphore.withPermit {
                withContext(Dispatchers.Default) { decodeSkiaBitmap(bytes, cap) }
            }
        }
    }

    suspend fun loadFileImage(path: String?): ImageBitmap? {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val key = "file-img:$trimmed"
        memoryCache[key]?.let { return it }
        return loadOrPut(key) {
            val bytes = withContext(Dispatchers.IO) { readBoundedFile(File(trimmed)) } ?: return@loadOrPut null
            decodeSemaphore.withPermit { withContext(Dispatchers.Default) { decodeSkiaBitmap(bytes, MAX_WALLPAPER_DIMENSION_PX) } }
        }
    }

    internal suspend fun loadOrPut(key: String, fetcher: suspend () -> ImageBitmap?): ImageBitmap? {
        memoryCache[key]?.let { return it }
        var isOwner = false
        val deferred = inFlightLoads.computeIfAbsent(key) {
            isOwner = true
            loaderScope.async(start = CoroutineStart.LAZY) {
                memoryCache[key]?.let { return@async it }
                val loaded = try {
                    fetcher()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (loaded != null) memoryCache[key] = loaded
                loaded
            }
        }
        if (isOwner) deferred.invokeOnCompletion { inFlightLoads.remove(key, deferred) }
        deferred.start()
        return deferred.await()
    }

    fun extractAccentColor(key: String?, bitmap: ImageBitmap?): Color? {
        if (bitmap == null) return null
        if (!key.isNullOrBlank()) {
            accentCache[key]?.let { cached -> return cached.takeUnless { it == Color.Unspecified } }
        }
        val pixels = toSampledPixelMap(bitmap) ?: return null
        if (pixels.width <= 0 || pixels.height <= 0) return null
        val dominant = sampleRegionDominantColor(pixels, 0, pixels.width, 0, pixels.height, ACCENT_GRID_SIZE, false)
        val tuned = dominant?.let(::boostAccentReadability)
        if (!key.isNullOrBlank()) accentCache[key] = tuned ?: Color.Unspecified
        return tuned
    }

    /** Samples 4 quadrant dominant colors for Revera's animated MeshGradientBackground. */
    fun extractMeshColors(key: String?, bitmap: ImageBitmap?): List<Color> {
        if (bitmap == null) return emptyList()
        if (!key.isNullOrBlank()) meshPaletteCache[key]?.let { return it }
        val pixels = toSampledPixelMap(bitmap) ?: return emptyList()
        val w = pixels.width
        val h = pixels.height
        if (w <= 0 || h <= 0) return emptyList()

        val halfW = max(1, w / 2)
        val halfH = max(1, h / 2)
        val nonNull = listOfNotNull(
            sampleRegionVibrant(pixels, 0, halfW, 0, halfH),
            sampleRegionVibrant(pixels, halfW, w, 0, halfH),
            sampleRegionVibrant(pixels, halfW, w, halfH, h),
            sampleRegionVibrant(pixels, 0, halfW, halfH, h),
        )
        val result = when {
            nonNull.size >= 4 -> nonNull.take(4)
            nonNull.isNotEmpty() -> List(4) { idx -> nonNull[idx % nonNull.size] }
            else -> emptyList()
        }
        if (!key.isNullOrBlank() && result.isNotEmpty()) meshPaletteCache[key] = result
        return result
    }

    /** Header tint darkened toward black so titles remain legible over full-bleed heroes. */
    fun headerTint(color: Color, darkenAmount: Float = 0.52f): Color =
        lerp(color, Color.Black, darkenAmount.coerceIn(0f, 1f))

    internal fun toSampledPixelMap(bitmap: ImageBitmap): PixelMap? = runCatching {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW <= 0 || srcH <= 0) return@runCatching null
        if (srcW <= COLOR_EXTRACTION_MAX_DIM && srcH <= COLOR_EXTRACTION_MAX_DIM) return@runCatching bitmap.toPixelMap()
        val dstW = min(srcW, COLOR_EXTRACTION_MAX_DIM)
        val dstH = min(srcH, COLOR_EXTRACTION_MAX_DIM)
        val skiaImage = SkiaImage.makeFromBitmap(bitmap.asSkiaBitmap())
        try {
            scaleSkiaImageToComposeBitmap(skiaImage, srcW, srcH, dstW, dstH).toPixelMap()
        } finally {
            skiaImage.close()
        }
    }.getOrNull()

    private fun sampleRegionVibrant(pixels: PixelMap, x0: Int, x1: Int, y0: Int, y1: Int): Color? =
        sampleRegionDominantColor(pixels, x0, x1, y0, y1, MESH_GRID_SIZE, fallbackToAverage = true)

    private fun sampleRegionDominantColor(
        pixels: PixelMap,
        x0: Int,
        x1: Int,
        y0: Int,
        y1: Int,
        maxGridSize: Int,
        fallbackToAverage: Boolean,
    ): Color? {
        val width = x1 - x0
        val height = y1 - y0
        if (width <= 0 || height <= 0) return null
        val sampleW = min(width, maxGridSize.coerceAtLeast(1))
        val sampleH = min(height, maxGridSize.coerceAtLeast(1))
        val binWeight = FloatArray(HUE_BIN_COUNT)
        val binRed = FloatArray(HUE_BIN_COUNT)
        val binGreen = FloatArray(HUE_BIN_COUNT)
        val binBlue = FloatArray(HUE_BIN_COUNT)
        val binCount = IntArray(HUE_BIN_COUNT)
        var avgR = 0f
        var avgG = 0f
        var avgB = 0f
        var opaqueCount = 0
        var chromaticCount = 0

        for (sy in 0 until sampleH) {
            val y = (y0 + ((sy + 0.5f) * height / sampleH).toInt()).coerceIn(y0, y1 - 1)
            for (sx in 0 until sampleW) {
                val x = (x0 + ((sx + 0.5f) * width / sampleW).toInt()).coerceIn(x0, x1 - 1)
                val c = pixels[x, y]
                if (c.alpha < MIN_OPAQUE_ALPHA) continue
                avgR += c.red; avgG += c.green; avgB += c.blue; opaqueCount++

                val mx = max(c.red, max(c.green, c.blue))
                val mn = min(c.red, min(c.green, c.blue))
                val chroma = mx - mn
                val luma = 0.5f * (mx + mn)
                if (chroma < MIN_CHROMATIC_CHROMA || luma < MIN_CHROMATIC_LUMA || luma > MAX_CHROMATIC_LUMA) continue
                val bin = (rgbToHue(c.red, c.green, c.blue, mx, chroma) / HUE_BIN_DEGREES)
                    .toInt()
                    .coerceIn(0, HUE_BIN_COUNT - 1)
                val weight = chroma * (1f - abs(luma - 0.5f))
                binWeight[bin] += weight
                binRed[bin] += c.red * weight
                binGreen[bin] += c.green * weight
                binBlue[bin] += c.blue * weight
                binCount[bin]++
                chromaticCount++
            }
        }

        if (opaqueCount == 0) return null
        if (chromaticCount.toFloat() / opaqueCount >= MIN_CHROMATIC_RATIO) {
            var bestBin = -1
            var bestWeight = 0f
            for (bin in 0 until HUE_BIN_COUNT) {
                if (binCount[bin].toFloat() / opaqueCount >= MIN_WINNING_BIN_RATIO && binWeight[bin] > bestWeight) {
                    bestWeight = binWeight[bin]
                    bestBin = bin
                }
            }
            if (bestBin >= 0 && bestWeight > 0f) {
                return Color(
                    (binRed[bestBin] / bestWeight).coerceIn(0f, 1f),
                    (binGreen[bestBin] / bestWeight).coerceIn(0f, 1f),
                    (binBlue[bestBin] / bestWeight).coerceIn(0f, 1f),
                    1f,
                )
            }
        }
        return if (fallbackToAverage) {
            Color((avgR / opaqueCount).coerceIn(0f, 1f), (avgG / opaqueCount).coerceIn(0f, 1f), (avgB / opaqueCount).coerceIn(0f, 1f), 1f)
        } else {
            null
        }
    }

    private fun rgbToHue(r: Float, g: Float, b: Float, mx: Float, delta: Float): Float {
        if (delta <= 0f) return 0f
        val raw = when (mx) {
            r -> 60f * (((g - b) / delta) % 6f)
            g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        return ((raw % 360f) + 360f) % 360f
    }

    private fun boostAccentReadability(color: Color): Color {
        val r = color.red
        val g = color.green
        val b = color.blue
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val delta = mx - mn
        if (delta <= 0f) return color
        val l = (mx + mn) * 0.5f
        val s = delta / (1f - abs(2f * l - 1f)).coerceAtLeast(1e-4f)
        val h = rgbToHue(r, g, b, mx, delta)
        return hslToColor(h, (s * 1.15f).coerceIn(0.32f, 0.85f), l.coerceIn(0.54f, 0.66f))
    }

    private fun hslToColor(h: Float, s: Float, l: Float): Color {
        val c = (1f - abs(2f * l - 1f)) * s; val x = c * (1f - abs(((h / 60f) % 2f) - 1f)); val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f); h < 120f -> Triple(x, c, 0f); h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c); h < 300f -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        return Color((r1 + m).coerceIn(0f, 1f), (g1 + m).coerceIn(0f, 1f), (b1 + m).coerceIn(0f, 1f), 1f)
    }

    private suspend fun loadRemoteOrFileBytes(url: String, cacheRoot: File, preferHighRes: Boolean = true): ByteArray? {
        val candidates = resolveArtworkUrlCandidates(url, preferHighRes)
        val first = candidates.firstOrNull() ?: return null
        if (first.startsWith("file://")) return withContext(Dispatchers.IO) { readBoundedFile(File(first.removePrefix("file://"))) }
        if (!first.startsWith("http://") && !first.startsWith("https://")) return withContext(Dispatchers.IO) { readBoundedFile(File(first)) }
        val artworkDir = withContext(Dispatchers.IO) { File(cacheRoot, "artwork").apply { mkdirs() } }
        for (candidate in candidates) {
            val diskFile = File(artworkDir, "${sha256Hex(candidate)}.img")
            val cached = withContext(Dispatchers.IO) { readDiskCacheHit(diskFile) }
            if (cached != null) return cached
            val downloaded = downloadSemaphore.withPermit {
                withContext(Dispatchers.IO) { readDiskCacheHit(diskFile) ?: downloadAndPersistCandidate(candidate, artworkDir, diskFile) }
            }
            if (downloaded != null) return downloaded
        }
        return null
    }

    private fun readBoundedFile(file: File): ByteArray? =
        if (file.isFile && file.length() in 1L..MAX_IMAGE_BYTES) runCatching { file.readBytes() }.getOrNull() else null

    private fun readDiskCacheHit(diskFile: File): ByteArray? {
        val bytes = readBoundedFile(diskFile) ?: return null
        val now = System.currentTimeMillis()
        if (now - diskFile.lastModified() > DISK_TOUCH_INTERVAL_MS) runCatching { diskFile.setLastModified(now) }
        return bytes
    }

    private fun downloadAndPersistCandidate(candidate: String, artworkDir: File, diskFile: File): ByteArray? =
        runCatching {
            val req = Request.Builder().url(candidate).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return@use null
                writeDiskCacheAtomically(artworkDir, diskFile, bytes)
                scheduleDiskCachePruneIfNeeded(artworkDir)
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

    private fun scheduleDiskCachePruneIfNeeded(artworkDir: File) {
        val writes = diskWriteCounter.incrementAndGet()
        if (writes != 1 && writes % DISK_PRUNE_WRITE_INTERVAL != 0) return
        if (!diskPruneRunning.compareAndSet(false, true)) return
        loaderScope.launch {
            try {
                pruneDiskCache(artworkDir, DEFAULT_MAX_DISK_CACHE_BYTES)
            } finally {
                diskPruneRunning.set(false)
            }
        }
    }

    internal fun pruneDiskCache(artworkDir: File, maxBytes: Long = DEFAULT_MAX_DISK_CACHE_BYTES) {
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

    internal fun resolveArtworkUrlCandidates(rawUrl: String, preferHighRes: Boolean = true): List<String> {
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

    internal fun decodeSkiaBitmap(bytes: ByteArray, maxDimensionPx: Int = MAX_COVER_DIMENSION_PX): ImageBitmap? = runCatching {
        val decoded = SkiaImage.makeFromEncoded(bytes)
        try {
            val srcW = decoded.width; val srcH = decoded.height
            if (srcW <= 0 || srcH <= 0) return@runCatching null
            val cap = maxDimensionPx.coerceAtLeast(1)
            if (srcW <= cap && srcH <= cap) return@runCatching decoded.toComposeImageBitmap()
            val scale = min(cap.toFloat() / srcW.toFloat(), cap.toFloat() / srcH.toFloat())
            scaleSkiaImageToComposeBitmap(decoded, srcW, srcH, (srcW * scale).roundToInt().coerceIn(1, cap), (srcH * scale).roundToInt().coerceIn(1, cap))
        } finally { decoded.close() }
    }.getOrNull()

    private fun scaleSkiaImageToComposeBitmap(src: SkiaImage, srcW: Int, srcH: Int, dstW: Int, dstH: Int): ImageBitmap {
        val surface = Surface.makeRasterN32Premul(dstW, dstH)
        try {
            surface.canvas.drawImageRect(src, Rect.makeWH(srcW.toFloat(), srcH.toFloat()), Rect.makeWH(dstW.toFloat(), dstH.toFloat()), SamplingMode.LINEAR, null, true)
            val snapshot = surface.makeImageSnapshot()
            try { return snapshot.toComposeImageBitmap() } finally { snapshot.close() }
        } finally { surface.close() }
    }

    private fun buildKey(coverUrl: String?, localPath: String?): String? = when {
        !localPath.isNullOrBlank() -> "local:$localPath"
        !coverUrl.isNullOrBlank() -> "url:$coverUrl"
        else -> null
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
        return sb.toString()
    }
    internal suspend fun delayIfFastScrolling() { delay(FAST_SCROLL_DECODE_DELAY_MS) }
}

@Composable
fun rememberDesktopArtwork(
    coverUrl: String?,
    localPath: String? = null,
    services: DesktopAppServices,
    maxDimensionPx: Int = DesktopArtworkLoader.MAX_COVER_DIMENSION_PX,
): ImageBitmap? {
    var bitmap by remember(coverUrl, localPath, maxDimensionPx) {
        mutableStateOf(DesktopArtworkLoader.peekCached(coverUrl, localPath, maxDimensionPx))
    }
    LaunchedEffect(coverUrl, localPath, maxDimensionPx) {
        if (bitmap == null) {
            // Brief cancelable pause avoids decoding transient off-screen covers during fast scroll.
            DesktopArtworkLoader.delayIfFastScrolling()
            bitmap = DesktopArtworkLoader.load(coverUrl, localPath, services, maxDimensionPx)
        }
    }
    return bitmap
}

@Composable
fun rememberDesktopFileImage(path: String?): ImageBitmap? {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) { bitmap = DesktopArtworkLoader.loadFileImage(path) }
    return bitmap
}

@Composable
fun DesktopQrCode(data: String, modifier: Modifier = Modifier, darkColor: Color = Color(0xFF0A0A0C), lightColor: Color = Color.White) {
    val matrix = remember(data) {
        if (data.isBlank()) null
        else runCatching { QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 64, 64, mapOf(EncodeHintType.MARGIN to 1)) }.getOrNull()
    }
    Canvas(modifier = modifier.background(lightColor)) {
        val m = matrix ?: return@Canvas
        if (m.width <= 0 || m.height <= 0) return@Canvas
        val cellW = size.width / m.width
        val cellH = size.height / m.height
        for (y in 0 until m.height) {
            for (x in 0 until m.width) {
                if (m.get(x, y)) drawRect(darkColor, Offset(x * cellW, y * cellH), Size(cellW + 0.5f, cellH + 0.5f))
            }
        }
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L)) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
}
