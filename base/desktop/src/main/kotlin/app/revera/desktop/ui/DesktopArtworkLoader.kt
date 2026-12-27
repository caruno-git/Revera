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
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/** Byte-bounded LRU artwork cache + deduplicated Skia decoder + 48x48 downsampled color extractor. */
object DesktopArtworkLoader {
    internal const val DEFAULT_MAX_MEMORY_BYTES = 16L * 1024L * 1024L
    internal const val DEFAULT_MAX_DISK_CACHE_BYTES = DesktopArtworkDiskStore.DEFAULT_MAX_DISK_CACHE_BYTES
    internal const val MAX_COVER_DIMENSION_PX = 384
    internal const val MAX_WALLPAPER_DIMENSION_PX = 1920
    internal const val COLOR_EXTRACTION_MAX_DIM = DesktopArtworkColorExtractor.COLOR_EXTRACTION_MAX_DIM

    private const val MAX_PALETTE_ENTRIES = 128
    private const val MAX_CONCURRENT_DECODES = 2
    private const val FAST_SCROLL_DECODE_DELAY_MS = 28L

    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val decodeSemaphore = Semaphore(MAX_CONCURRENT_DECODES)
    private val inFlightLoads = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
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
        memoryCache.remove(key)
        accentCache.remove(key)
        meshPaletteCache.remove(key)
    }

    internal fun clearMemoryCache() {
        memoryCache.clear()
        accentCache.clear()
        meshPaletteCache.clear()
    }

    internal fun trimForBackground() {
        memoryCache.clear()
        DesktopArtworkDiskStore.evictIdleConnections()
    }

    internal fun shutdown() {
        loaderScope.coroutineContext.cancelChildren()
        inFlightLoads.clear()
        clearMemoryCache()
        DesktopArtworkDiskStore.shutdown()
    }

    fun peekCached(coverUrl: String?, localPath: String?, maxDimensionPx: Int = MAX_COVER_DIMENSION_PX): ImageBitmap? {
        val base = buildKey(coverUrl, localPath) ?: return null
        val cap = maxDimensionPx.coerceIn(32, MAX_COVER_DIMENSION_PX)
        if (cap < MAX_COVER_DIMENSION_PX) memoryCache["$base@$cap"]?.let { return it }
        return memoryCache[base]
    }

    internal fun peekFileImage(path: String?): ImageBitmap? {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return memoryCache["file-img:$trimmed"]
    }

    internal fun seedArtworkCache(coverUrl: String, bitmap: ImageBitmap) {
        memoryCache["url:$coverUrl"] = bitmap
    }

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
                !coverUrl.isNullOrBlank() -> DesktopArtworkDiskStore.loadRemoteOrFileBytes(
                    url = coverUrl,
                    cacheRoot = services.os.paths.cacheDir,
                    preferHighRes = cap > 128,
                    pruneScope = loaderScope,
                )
                else -> null
            } ?: return@loadOrPut null
            decodeSemaphore.withPermit {
                withContext(Dispatchers.Default) { DesktopArtworkDiskStore.decodeSkiaBitmap(bytes, cap) }
            }
        }
    }

    suspend fun loadFileImage(path: String?): ImageBitmap? {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val key = "file-img:$trimmed"
        memoryCache[key]?.let { return it }
        return loadOrPut(key) {
            val bytes = withContext(Dispatchers.IO) { DesktopArtworkDiskStore.readBoundedFile(File(trimmed)) }
                ?: return@loadOrPut null
            decodeSemaphore.withPermit {
                withContext(Dispatchers.Default) { DesktopArtworkDiskStore.decodeSkiaBitmap(bytes, MAX_WALLPAPER_DIMENSION_PX) }
            }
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
        val tuned = DesktopArtworkColorExtractor.extractAccentColor(bitmap)
        if (!key.isNullOrBlank()) accentCache[key] = tuned ?: Color.Unspecified
        return tuned
    }

    /** Samples 4 quadrant dominant colors for Revera's animated MeshGradientBackground. */
    fun extractMeshColors(key: String?, bitmap: ImageBitmap?): List<Color> {
        if (bitmap == null) return emptyList()
        if (!key.isNullOrBlank()) meshPaletteCache[key]?.let { return it }
        val result = DesktopArtworkColorExtractor.extractMeshColors(bitmap)
        if (!key.isNullOrBlank() && result.isNotEmpty()) meshPaletteCache[key] = result
        return result
    }

    /** Header tint darkened toward black so titles remain legible over full-bleed heroes. */
    fun headerTint(color: Color, darkenAmount: Float = 0.52f): Color =
        DesktopArtworkColorExtractor.headerTint(color, darkenAmount)

    internal fun toSampledPixelMap(bitmap: ImageBitmap): PixelMap? =
        DesktopArtworkColorExtractor.toSampledPixelMap(bitmap)

    internal fun pruneDiskCache(artworkDir: File, maxBytes: Long = DEFAULT_MAX_DISK_CACHE_BYTES) =
        DesktopArtworkDiskStore.pruneDiskCache(artworkDir, maxBytes)

    internal fun resolveArtworkUrlCandidates(rawUrl: String, preferHighRes: Boolean = true): List<String> =
        DesktopArtworkDiskStore.resolveArtworkUrlCandidates(rawUrl, preferHighRes)

    internal fun decodeSkiaBitmap(bytes: ByteArray, maxDimensionPx: Int = MAX_COVER_DIMENSION_PX): ImageBitmap? =
        DesktopArtworkDiskStore.decodeSkiaBitmap(bytes, maxDimensionPx)

    private fun buildKey(coverUrl: String?, localPath: String?): String? = when {
        !localPath.isNullOrBlank() -> "local:$localPath"
        !coverUrl.isNullOrBlank() -> "url:$coverUrl"
        else -> null
    }

    internal suspend fun delayIfFastScrolling() {
        delay(FAST_SCROLL_DECODE_DELAY_MS)
    }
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
    var bitmap by remember(path) { mutableStateOf(DesktopArtworkLoader.peekFileImage(path)) }
    LaunchedEffect(path) {
        if (bitmap == null) {
            bitmap = DesktopArtworkLoader.loadFileImage(path)
        }
    }
    return bitmap
}

@Composable
fun DesktopQrCode(
    data: String,
    modifier: Modifier = Modifier,
    darkColor: Color = Color(0xFF0A0A0C),
    lightColor: Color = Color.White,
) {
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
