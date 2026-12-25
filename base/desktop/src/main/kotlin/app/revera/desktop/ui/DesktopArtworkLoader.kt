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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import app.revera.desktop.contracts.DesktopAppServices
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Bounded LRU artwork cache + Skia decoder + 4-color mesh/header color extractor.
 */
object DesktopArtworkLoader {
    private const val MAX_MEMORY_ENTRIES = 180
    private const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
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

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val memoryCache: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>): Boolean =
                size > MAX_MEMORY_ENTRIES
        },
    )

    private val accentCache: MutableMap<String, Color> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Color>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>): Boolean =
                size > MAX_MEMORY_ENTRIES
        },
    )

    private val meshPaletteCache: MutableMap<String, List<Color>> = Collections.synchronizedMap(
        object : LinkedHashMap<String, List<Color>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Color>>): Boolean =
                size > MAX_MEMORY_ENTRIES
        },
    )

    fun peekCached(coverUrl: String?, localPath: String?): ImageBitmap? {
        val key = buildKey(coverUrl, localPath) ?: return null
        return memoryCache[key]
    }

    internal fun seedArtworkCache(coverUrl: String, bitmap: ImageBitmap) {
        memoryCache["url:$coverUrl"] = bitmap
    }

    suspend fun load(
        coverUrl: String?,
        localPath: String?,
        services: DesktopAppServices,
    ): ImageBitmap? {
        val key = buildKey(coverUrl, localPath) ?: return null
        memoryCache[key]?.let { return it }

        val bytes = withContext(Dispatchers.IO) {
            when {
                !localPath.isNullOrBlank() -> services.localMusic.readCoverArt(localPath)
                !coverUrl.isNullOrBlank() -> loadRemoteOrFileBytes(coverUrl, services.os.paths.cacheDir)
                else -> null
            }
        } ?: return null

        val bitmap = withContext(Dispatchers.Default) {
            decodeSkiaBitmap(bytes)
        } ?: return null

        memoryCache[key] = bitmap
        return bitmap
    }

    suspend fun loadFileImage(path: String?): ImageBitmap? {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val key = "file-img:$trimmed"
        memoryCache[key]?.let { return it }
        val file = File(trimmed)
        if (!file.isFile || file.length() !in 1L..MAX_IMAGE_BYTES) return null
        val bytes = withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() } ?: return null
        val bitmap = withContext(Dispatchers.Default) { decodeSkiaBitmap(bytes) } ?: return null
        memoryCache[key] = bitmap
        return bitmap
    }

    fun extractAccentColor(key: String?, bitmap: ImageBitmap?): Color? {
        if (bitmap == null) return null
        if (!key.isNullOrBlank()) {
            accentCache[key]?.let { cached ->
                return cached.takeUnless { it == Color.Unspecified }
            }
        }
        val pixels = runCatching { bitmap.toPixelMap() }.getOrNull() ?: return null
        val w = pixels.width
        val h = pixels.height
        if (w <= 0 || h <= 0) return null
        // Sample the full bitmap so sparse edge or JPEG artifacts cannot hijack the header tint.
        val dominant = sampleRegionDominantColor(
            pixels = pixels,
            x0 = 0,
            x1 = w,
            y0 = 0,
            y1 = h,
            maxGridSize = ACCENT_GRID_SIZE,
            fallbackToAverage = false,
        )
        val tuned = dominant?.let(::boostAccentReadability)
        if (!key.isNullOrBlank()) {
            accentCache[key] = tuned ?: Color.Unspecified
        }
        return tuned
    }

    /** Samples 4 quadrant dominant colors for Revera's animated MeshGradientBackground. */
    fun extractMeshColors(key: String?, bitmap: ImageBitmap?): List<Color> {
        if (bitmap == null) return emptyList()
        if (!key.isNullOrBlank()) {
            meshPaletteCache[key]?.let { return it }
        }
        val pixels = runCatching { bitmap.toPixelMap() }.getOrNull() ?: return emptyList()
        val w = pixels.width
        val h = pixels.height
        if (w <= 0 || h <= 0) return emptyList()

        val halfW = max(1, w / 2)
        val halfH = max(1, h / 2)
        val quadrants = listOf(
            sampleRegionVibrant(pixels, 0, halfW, 0, halfH),
            sampleRegionVibrant(pixels, halfW, w, 0, halfH),
            sampleRegionVibrant(pixels, halfW, w, halfH, h),
            sampleRegionVibrant(pixels, 0, halfW, halfH, h),
        )
        val nonNull = quadrants.filterNotNull()
        val result = when {
            nonNull.size >= 4 -> nonNull.take(4)
            nonNull.isNotEmpty() -> List(4) { idx -> nonNull[idx % nonNull.size] }
            else -> emptyList()
        }
        if (!key.isNullOrBlank() && result.isNotEmpty()) {
            meshPaletteCache[key] = result
        }
        return result
    }

    /** Header tint darkened toward black so titles remain legible over full-bleed heroes. */
    fun headerTint(color: Color, darkenAmount: Float = 0.52f): Color =
        lerp(color, Color.Black, darkenAmount.coerceIn(0f, 1f))

    private fun sampleRegionVibrant(
        pixels: PixelMap,
        x0: Int,
        x1: Int,
        y0: Int,
        y1: Int,
    ): Color? = sampleRegionDominantColor(
        pixels = pixels,
        x0 = x0,
        x1 = x1,
        y0 = y0,
        y1 = y1,
        maxGridSize = MESH_GRID_SIZE,
        fallbackToAverage = true,
    )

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
                avgR += c.red
                avgG += c.green
                avgB += c.blue
                opaqueCount++

                val mx = max(c.red, max(c.green, c.blue))
                val mn = min(c.red, min(c.green, c.blue))
                val chroma = mx - mn
                val luma = 0.5f * (mx + mn)
                if (chroma < MIN_CHROMATIC_CHROMA || luma < MIN_CHROMATIC_LUMA || luma > MAX_CHROMATIC_LUMA) {
                    continue
                }
                val hue = rgbToHue(c.red, c.green, c.blue, mx, chroma)
                val bin = (hue / HUE_BIN_DEGREES).toInt().coerceIn(0, HUE_BIN_COUNT - 1)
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
                val countRatio = binCount[bin].toFloat() / opaqueCount
                if (countRatio >= MIN_WINNING_BIN_RATIO && binWeight[bin] > bestWeight) {
                    bestWeight = binWeight[bin]
                    bestBin = bin
                }
            }
            if (bestBin >= 0 && bestWeight > 0f) {
                return Color(
                    red = (binRed[bestBin] / bestWeight).coerceIn(0f, 1f),
                    green = (binGreen[bestBin] / bestWeight).coerceIn(0f, 1f),
                    blue = (binBlue[bestBin] / bestWeight).coerceIn(0f, 1f),
                    alpha = 1f,
                )
            }
        }
        return if (fallbackToAverage) {
            Color(
                red = (avgR / opaqueCount).coerceIn(0f, 1f),
                green = (avgG / opaqueCount).coerceIn(0f, 1f),
                blue = (avgB / opaqueCount).coerceIn(0f, 1f),
                alpha = 1f,
            )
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

        val targetS = (s * 1.15f).coerceIn(0.32f, 0.85f)
        val targetL = l.coerceIn(0.54f, 0.66f)
        return hslToColor(h, targetS, targetL)
    }

    private fun hslToColor(h: Float, s: Float, l: Float): Color {
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color(
            red = (r1 + m).coerceIn(0f, 1f),
            green = (g1 + m).coerceIn(0f, 1f),
            blue = (b1 + m).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }

    private fun loadRemoteOrFileBytes(url: String, cacheRoot: File): ByteArray? {
        val candidates = resolveArtworkUrlCandidates(url)
        val first = candidates.firstOrNull() ?: return null
        if (first.startsWith("file://")) {
            val f = File(first.removePrefix("file://"))
            return if (f.isFile && f.length() <= MAX_IMAGE_BYTES) f.readBytes() else null
        }
        if (!first.startsWith("http://") && !first.startsWith("https://")) {
            val f = File(first)
            return if (f.isFile && f.length() <= MAX_IMAGE_BYTES) f.readBytes() else null
        }
        val artworkDir = File(cacheRoot, "artwork").apply { mkdirs() }
        for (candidate in candidates) {
            val diskFile = File(artworkDir, "${sha256Hex(candidate)}.img")
            if (diskFile.isFile && diskFile.length() in 1L..MAX_IMAGE_BYTES) {
                val cached = runCatching { diskFile.readBytes() }.getOrNull()
                if (cached != null) return cached
            }
            val downloaded = runCatching {
                val req = Request.Builder().url(candidate).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bytes = resp.body.bytes()
                    if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return@use null
                    runCatching { diskFile.writeBytes(bytes) }
                    bytes
                }
            }.getOrNull()
            if (downloaded != null) return downloaded
        }
        return null
    }

    internal fun resolveArtworkUrlCandidates(rawUrl: String): List<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("spotify:image:", ignoreCase = true)) {
            val id = trimmed.substringAfter("spotify:image:")
            val primary = "https://i.scdn.co/image/$id"
            val cdnFallback = "https://image-cdn-ak.spotifycdn.com/image/$id"
            return listOf(primary, cdnFallback)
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

    private fun decodeSkiaBitmap(bytes: ByteArray): ImageBitmap? = runCatching {
        SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()

    private fun buildKey(coverUrl: String?, localPath: String?): String? = when {
        !localPath.isNullOrBlank() -> "local:$localPath"
        !coverUrl.isNullOrBlank() -> "url:$coverUrl"
        else -> null
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(java.util.Locale.ROOT, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }
}

@Composable
fun rememberDesktopArtwork(
    coverUrl: String?,
    localPath: String? = null,
    services: DesktopAppServices,
): ImageBitmap? {
    var bitmap by remember(coverUrl, localPath) {
        mutableStateOf(DesktopArtworkLoader.peekCached(coverUrl, localPath))
    }
    LaunchedEffect(coverUrl, localPath) {
        if (bitmap == null) {
            bitmap = DesktopArtworkLoader.load(coverUrl, localPath, services)
        }
    }
    return bitmap
}

@Composable
fun rememberDesktopFileImage(path: String?): ImageBitmap? {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = DesktopArtworkLoader.loadFileImage(path)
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
        if (data.isBlank()) {
            null
        } else {
            runCatching {
                val hints = mapOf(EncodeHintType.MARGIN to 1)
                QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 64, 64, hints)
            }.getOrNull()
        }
    }
    Canvas(modifier = modifier.background(lightColor)) {
        val m = matrix ?: return@Canvas
        val cols = m.width
        val rows = m.height
        if (cols <= 0 || rows <= 0) return@Canvas
        val cellW = size.width / cols
        val cellH = size.height / rows
        for (y in 0 until rows) {
            for (x in 0 until cols) {
                if (m.get(x, y)) {
                    drawRect(
                        color = darkColor,
                        topLeft = Offset(x * cellW, y * cellH),
                        size = Size(cellW + 0.5f, cellH + 0.5f),
                    )
                }
            }
        }
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L)) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(java.util.Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}
