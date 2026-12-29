/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toPixelMap
import org.jetbrains.skia.Image as SkiaImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 48x48 downsampled dominant accent & 4-quadrant mesh color extractor for album artwork. */
internal object DesktopArtworkColorExtractor {
    const val COLOR_EXTRACTION_MAX_DIM = 48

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

    fun extractAccentColor(bitmap: ImageBitmap): Color? {
        val pixels = toSampledPixelMap(bitmap) ?: return null
        if (pixels.width <= 0 || pixels.height <= 0) return null
        val dominant = sampleRegionDominantColor(pixels, 0, pixels.width, 0, pixels.height, ACCENT_GRID_SIZE, false)
        return dominant?.let(::boostAccentReadability)
    }

    fun extractMeshColors(bitmap: ImageBitmap): List<Color> {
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
        return when {
            nonNull.size >= 4 -> nonNull.take(4)
            nonNull.isNotEmpty() -> List(4) { idx -> nonNull[idx % nonNull.size] }
            else -> emptyList()
        }
    }

    fun headerTint(color: Color, darkenAmount: Float = 0.52f): Color =
        lerp(color, Color.Black, darkenAmount.coerceIn(0f, 1f))

    fun toSampledPixelMap(bitmap: ImageBitmap): PixelMap? = runCatching {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW <= 0 || srcH <= 0) return@runCatching null
        if (srcW <= COLOR_EXTRACTION_MAX_DIM && srcH <= COLOR_EXTRACTION_MAX_DIM) return@runCatching bitmap.toPixelMap()
        val dstW = min(srcW, COLOR_EXTRACTION_MAX_DIM)
        val dstH = min(srcH, COLOR_EXTRACTION_MAX_DIM)
        val skiaImage = SkiaImage.makeFromBitmap(bitmap.asSkiaBitmap())
        try {
            DesktopArtworkDiskStore.scaleSkiaImageToComposeBitmap(skiaImage, srcW, srcH, dstW, dstH).toPixelMap()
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
                avgR += c.red
                avgG += c.green
                avgB += c.blue
                opaqueCount++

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
            Color(
                (avgR / opaqueCount).coerceIn(0f, 1f),
                (avgG / opaqueCount).coerceIn(0f, 1f),
                (avgB / opaqueCount).coerceIn(0f, 1f),
                1f,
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
        return hslToColor(h, (s * 1.15f).coerceIn(0.32f, 0.85f), l.coerceIn(0.54f, 0.66f))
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
        return Color((r1 + m).coerceIn(0f, 1f), (g1 + m).coerceIn(0f, 1f), (b1 + m).coerceIn(0f, 1f), 1f)
    }
}
