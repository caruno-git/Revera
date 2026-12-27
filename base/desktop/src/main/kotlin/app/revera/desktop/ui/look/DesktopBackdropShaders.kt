/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asSkiaColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Frosted glass is heavily blurred, so a quarter-resolution backdrop is visually identical and ~4x cheaper.
internal const val DESKTOP_GLASS_SCALE = 0.25f
internal const val THIN_SURFACE_DP = 56f
internal const val LARGE_SURFACE_DP = 200f
internal const val SHADER_CACHE_MAX_ENTRIES = 32
internal const val INLINE_BLUR_MAX_DEPTH = 0f
internal const val INLINE_BLUR_SPREAD = 0.85f
private const val GLASS_BRIGHTNESS = -0.03f
private const val GLASS_SATURATION = 1.18f
private const val HIGHLIGHT_ANGLE_DEG = 45f
private const val HIGHLIGHT_FALLOFF = 1.15f
private val HIGHLIGHT_LIGHT_NORMAL_X: Float = cos(HIGHLIGHT_ANGLE_DEG * (PI / 180.0)).toFloat()
private val HIGHLIGHT_LIGHT_NORMAL_Y: Float = sin(HIGHLIGHT_ANGLE_DEG * (PI / 180.0)).toFloat()

internal data class DesktopShaderCacheStats(
    val size: Int,
    val maxEntries: Int,
    val hits: Long,
    val misses: Long,
    val evictions: Long,
)

private data class CornerRadiiPx(
    val tl: Float,
    val tr: Float,
    val br: Float,
    val bl: Float,
)

private val ZeroCornerRadii = CornerRadiiPx(0f, 0f, 0f, 0f)

private data class GlassFilterCacheKey(
    val refractionActive: Boolean,
    val widthQ: Int = 0,
    val heightQ: Int = 0,
    val r0Q: Int = 0,
    val r1Q: Int = 0,
    val r2Q: Int = 0,
    val r3Q: Int = 0,
    val blurSigmaQ: Int = 0,
    val inlineBlur: Boolean = false,
    val refractionHeightQ: Int = 0,
    val refractionAmountQ: Int = 0,
)

private data class HighlightShaderCacheKey(
    val widthQ: Int,
    val heightQ: Int,
    val r0Q: Int,
    val r1Q: Int,
    val r2Q: Int,
    val r3Q: Int,
)

private fun quantizeParam(value: Float): Int =
    if (value.isFinite()) (value * 100f).roundToInt() else 0

internal object DesktopLiquidGlassShaders {
    private val glassFilterCache = BoundedShaderLruCache<GlassFilterCacheKey, ImageFilter>(SHADER_CACHE_MAX_ENTRIES)
    private val highlightShaderCache = BoundedShaderLruCache<HighlightShaderCacheKey, Shader>(SHADER_CACHE_MAX_ENTRIES)

    val refractionEffect: RuntimeEffect? by lazy {
        runCatching { RuntimeEffect.makeForShader(RefractionWithDispersionSksl) }.getOrNull()
    }

    val highlightEffect: RuntimeEffect? by lazy {
        runCatching { RuntimeEffect.makeForShader(DefaultHighlightSksl) }.getOrNull()
    }

    val fallbackColorFilter: org.jetbrains.skia.ColorFilter by lazy {
        val matrix = ColorMatrix().apply { setToSaturation(GLASS_SATURATION) }
        val offset = GLASS_BRIGHTNESS * 255f
        matrix.values[4] = offset
        matrix.values[9] = offset
        matrix.values[14] = offset
        ColorFilter.colorMatrix(matrix).asSkiaColorFilter()
    }

    fun isRefractionShaderAvailable(): Boolean = refractionEffect != null

    fun isHighlightShaderAvailable(): Boolean = highlightEffect != null

    fun glassFilterCacheStats(): DesktopShaderCacheStats = glassFilterCache.stats()

    fun highlightShaderCacheStats(): DesktopShaderCacheStats = highlightShaderCache.stats()

    fun clearCaches() {
        glassFilterCache.clear()
        highlightShaderCache.clear()
    }

    fun buildGlassImageFilter(
        scope: DrawScope,
        shape: Shape,
        scaledSize: Size,
        blurSigma: Float,
        depth: Float,
        minDp: Float,
        scaleFactor: Float,
        refraction: Boolean,
    ): ImageFilter? {
        if (!scaledSize.width.isFinite() || !scaledSize.height.isFinite() ||
            scaledSize.width <= 0.5f || scaledSize.height <= 0.5f ||
            !blurSigma.isFinite() || blurSigma < 0f
        ) {
            return null
        }
        val safeBlurSigma = blurSigma.coerceAtLeast(0.5f)
        val effect = if (refraction && shape is CornerBasedShape) refractionEffect else null
        val cornerRadii = if (effect != null) computeCornerRadii(scope, shape, scaledSize, scaleFactor) else null
        val blurSigmaQ = quantizeParam(safeBlurSigma)
        if (effect == null || cornerRadii == null) {
            val fallbackKey = GlassFilterCacheKey(refractionActive = false, blurSigmaQ = blurSigmaQ)
            return glassFilterCache.getOrPut(fallbackKey) {
                val blurFilter = ImageFilter.makeBlur(safeBlurSigma, safeBlurSigma, FilterTileMode.CLAMP, null, null)
                ImageFilter.makeColorFilter(fallbackColorFilter, blurFilter, null)
            }
        }
        val clampedDepth = depth.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f
        val inlineBlur = clampedDepth < INLINE_BLUR_MAX_DEPTH
        // Calm Apple-style glass: strong frosted blur, refraction only in a thin edge band.
        val refractionHeightDp = lerpGlassFloat((minDp * 0.22f).coerceAtMost(10f), 16f, clampedDepth)
        val refractionAmountDp = refractionHeightDp * lerpGlassFloat(0.70f, 0.55f, clampedDepth)
        val refractionHeightPx = refractionHeightDp * scope.density * scaleFactor
        val refractionAmountPx = refractionAmountDp * scope.density * scaleFactor
        val key = GlassFilterCacheKey(
            refractionActive = true,
            widthQ = quantizeParam(scaledSize.width),
            heightQ = quantizeParam(scaledSize.height),
            r0Q = quantizeParam(cornerRadii.tl),
            r1Q = quantizeParam(cornerRadii.tr),
            r2Q = quantizeParam(cornerRadii.br),
            r3Q = quantizeParam(cornerRadii.bl),
            blurSigmaQ = blurSigmaQ,
            inlineBlur = inlineBlur,
            refractionHeightQ = quantizeParam(refractionHeightPx),
            refractionAmountQ = quantizeParam(refractionAmountPx),
        )

        return glassFilterCache.getOrPut(key) {
            val inputFilter = if (inlineBlur) {
                null
            } else {
                ImageFilter.makeBlur(safeBlurSigma, safeBlurSigma, FilterTileMode.CLAMP, null, null)
            }
            val halfW = scaledSize.width * 0.5f
            val halfH = scaledSize.height * 0.5f
            val area = halfW * halfH
            runCatching {
                val builder = RuntimeShaderBuilder(effect).apply {
                    uniform("halfSize", halfW, halfH)
                    uniform("minHalfSize", minOf(halfW, halfH))
                    uniform("coordShift", -halfW, -halfH)
                    uniform("cornerRadii", cornerRadii.tl, cornerRadii.tr, cornerRadii.br, cornerRadii.bl)
                    uniform("refractionHeight", refractionHeightPx)
                    uniform("invRefractionHeight", if (refractionHeightPx > 0f) 1f / refractionHeightPx else 0f)
                    uniform("refractionAmount", -refractionAmountPx)
                    uniform("depthEffect", 1f)
                    uniform("dispersionScale", if (area > 0f) 0.35f / area else 0f)
                    uniform("hasColorControls", 1f)
                    uniform("colorSaturation", GLASS_SATURATION)
                    uniform("colorBrightness", GLASS_BRIGHTNESS)
                    uniform("blurRadius", if (inlineBlur) safeBlurSigma * INLINE_BLUR_SPREAD else 0f)
                }
                ImageFilter.makeRuntimeShader(builder, "content", inputFilter)
            }.getOrElse {
                val fallbackBlur = inputFilter
                    ?: ImageFilter.makeBlur(safeBlurSigma, safeBlurSigma, FilterTileMode.CLAMP, null, null)
                ImageFilter.makeColorFilter(fallbackColorFilter, fallbackBlur, null)
            }
        }
    }

    fun buildHighlightShader(
        scope: DrawScope,
        shape: Shape,
        surfaceSize: Size,
    ): Shader? {
        val effect = highlightEffect ?: return null
        val radii = computeCornerRadii(scope, shape, surfaceSize, 1f) ?: ZeroCornerRadii
        val key = HighlightShaderCacheKey(
            widthQ = quantizeParam(surfaceSize.width),
            heightQ = quantizeParam(surfaceSize.height),
            r0Q = quantizeParam(radii.tl),
            r1Q = quantizeParam(radii.tr),
            r2Q = quantizeParam(radii.br),
            r3Q = quantizeParam(radii.bl),
        )
        return highlightShaderCache.getOrPut(key) {
            val halfW = surfaceSize.width * 0.5f
            val halfH = surfaceSize.height * 0.5f
            runCatching {
                RuntimeShaderBuilder(effect).apply {
                    uniform("halfSize", halfW, halfH)
                    uniform("minHalfSize", minOf(halfW, halfH))
                    uniform("cornerRadii", radii.tl, radii.tr, radii.br, radii.bl)
                    uniform("color", 1f, 1f, 1f, 0.54f)
                    uniform("lightNormal", HIGHLIGHT_LIGHT_NORMAL_X, HIGHLIGHT_LIGHT_NORMAL_Y)
                    uniform("falloff", HIGHLIGHT_FALLOFF)
                }.makeShader()
            }.getOrNull()
        }
    }

    private fun computeCornerRadii(
        scope: DrawScope,
        shape: Shape,
        targetSize: Size,
        scaleFactor: Float,
    ): CornerRadiiPx? {
        val maxRadius = targetSize.minDimension * 0.5f
        val fullSize = Size(targetSize.width / scaleFactor, targetSize.height / scaleFactor)
        return when (shape) {
            is AbsoluteRoundedCornerShape -> CornerRadiiPx(
                tl = (shape.topStart.toPx(fullSize, scope) * scaleFactor).coerceAtMost(maxRadius),
                tr = (shape.topEnd.toPx(fullSize, scope) * scaleFactor).coerceAtMost(maxRadius),
                br = (shape.bottomEnd.toPx(fullSize, scope) * scaleFactor).coerceAtMost(maxRadius),
                bl = (shape.bottomStart.toPx(fullSize, scope) * scaleFactor).coerceAtMost(maxRadius),
            )

            is CornerBasedShape -> {
                val isLtr = scope.layoutDirection == LayoutDirection.Ltr
                val tl = (if (isLtr) shape.topStart else shape.topEnd).toPx(fullSize, scope)
                val tr = (if (isLtr) shape.topEnd else shape.topStart).toPx(fullSize, scope)
                val br = (if (isLtr) shape.bottomEnd else shape.bottomStart).toPx(fullSize, scope)
                val bl = (if (isLtr) shape.bottomStart else shape.bottomEnd).toPx(fullSize, scope)
                CornerRadiiPx(
                    tl = (tl * scaleFactor).coerceAtMost(maxRadius),
                    tr = (tr * scaleFactor).coerceAtMost(maxRadius),
                    br = (br * scaleFactor).coerceAtMost(maxRadius),
                    bl = (bl * scaleFactor).coerceAtMost(maxRadius),
                )
            }

            else -> null
        }
    }
}

internal fun lerpGlassFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction
