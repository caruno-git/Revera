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
 * Bounded LRU artwork cache + Skia image decoder for remote HTTPS covers and local audio embedded art.
 */
object DesktopArtworkLoader {
    private const val MAX_MEMORY_ENTRIES = 160
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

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

    fun extractAccentColor(key: String?, bitmap: ImageBitmap?): Color? {
        if (bitmap == null) return null
        if (!key.isNullOrBlank()) {
            accentCache[key]?.let { return it }
        }
        val pixels = runCatching { bitmap.toPixelMap() }.getOrNull() ?: return null
        if (pixels.width <= 0 || pixels.height <= 0) return null

        val stepX = max(1, pixels.width / 24)
        val stepY = max(1, pixels.height / 24)
        var bestColor: Color? = null
        var bestScore = 0f

        var y = 0
        while (y < pixels.height) {
            var x = 0
            while (x < pixels.width) {
                val c = pixels[x, y]
                if (c.alpha >= 0.8f) {
                    val mx = max(c.red, max(c.green, c.blue))
                    val mn = min(c.red, min(c.green, c.blue))
                    val chroma = mx - mn
                    val luma = 0.5f * (mx + mn)
                    if (chroma >= 0.12f && luma in 0.15f..0.85f) {
                        val score = chroma * (1f - abs(luma - 0.52f))
                        if (score > bestScore) {
                            bestScore = score
                            bestColor = c
                        }
                    }
                }
                x += stepX
            }
            y += stepY
        }

        val tuned = bestColor?.let(::boostAccentReadability) ?: return null
        if (!key.isNullOrBlank()) {
            accentCache[key] = tuned
        }
        return tuned
    }

    private fun boostAccentReadability(color: Color): Color {
        val r = color.red
        val g = color.green
        val b = color.blue
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val delta = mx - mn
        val l = (mx + mn) / 2f
        val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f))
        val h = when {
            delta == 0f -> 0f
            mx == r -> 60f * (((g - b) / delta) % 6f)
            mx == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val targetS = (s * 1.35f).coerceIn(0.60f, 0.90f)
        val targetL = l.coerceIn(0.56f, 0.68f)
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
        if (url.startsWith("file://")) {
            val f = File(url.removePrefix("file://"))
            return if (f.isFile && f.length() <= MAX_IMAGE_BYTES) f.readBytes() else null
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            val f = File(url)
            return if (f.isFile && f.length() <= MAX_IMAGE_BYTES) f.readBytes() else null
        }
        val artworkDir = File(cacheRoot, "artwork").apply { mkdirs() }
        val diskFile = File(artworkDir, "${sha256Hex(url)}.img")
        if (diskFile.isFile && diskFile.length() in 1L..MAX_IMAGE_BYTES) {
            return runCatching { diskFile.readBytes() }.getOrNull()
        }
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return@use null
                runCatching { diskFile.writeBytes(bytes) }
                bytes
            }
        }.getOrNull()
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
    var bitmap by remember(coverUrl, localPath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(coverUrl, localPath) {
        bitmap = DesktopArtworkLoader.load(coverUrl, localPath, services)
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
