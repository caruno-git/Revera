/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asSkiaColorFilter
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface as SkiaSurface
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
private const val GLASS_BRIGHTNESS = -0.06f
private const val GLASS_SATURATION = 1.55f
private const val HIGHLIGHT_ANGLE_DEG = 45f
private const val HIGHLIGHT_FALLOFF = 1.15f
private val HIGHLIGHT_LIGHT_NORMAL_X: Float = cos(HIGHLIGHT_ANGLE_DEG * (PI / 180.0)).toFloat()
private val HIGHLIGHT_LIGHT_NORMAL_Y: Float = sin(HIGHLIGHT_ANGLE_DEG * (PI / 180.0)).toFloat()

private const val RoundedRectGradSdfSksl = """
float radiusAt(float2 coord, float4 radii) {
    float2 r = (coord.x >= 0.0) ? radii.yz : radii.xw;
    return (coord.y <= 0.0) ? r.x : r.y;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x > 0.0 || cornerCoord.y > 0.0) {
        float2 v = max(cornerCoord, 0.0);
        return sign(coord) * (v * inversesqrt(max(dot(v, v), 1e-12)));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}"""

private const val RoundedRectSdfSksl = """
$RoundedRectGradSdfSksl

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}"""

private const val RefractionWithDispersionSksl = """
uniform shader content;

uniform float2 halfSize;
uniform float minHalfSize;
uniform float2 coordShift;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float invRefractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float dispersionScale;
uniform float hasColorControls;
uniform float colorSaturation;
uniform float colorBrightness;
uniform float blurRadius;

$RoundedRectSdfSksl

half4 applyColorControls(half4 c) {
    if (hasColorControls > 0.5) {
        half luma = dot(c.rgb, half3(0.213, 0.715, 0.072));
        c.rgb = clamp(mix(half3(luma), c.rgb, half(colorSaturation)) + half(colorBrightness) * c.a, half3(0.0), half3(c.a));
    }
    return c;
}

half4 sampleBackdrop(float2 p) {
    if (blurRadius <= 0.0) {
        return content.eval(p);
    }
    float2 d = float2(blurRadius, blurRadius);
    half4 c = content.eval(p) * 0.28;
    c += content.eval(p + float2(-d.x, -d.y)) * 0.18;
    c += content.eval(p + float2( d.x, -d.y)) * 0.18;
    c += content.eval(p + float2(-d.x,  d.y)) * 0.18;
    c += content.eval(p + float2( d.x,  d.y)) * 0.18;
    return c;
}

float circleMap(float x) {
    float clamped = clamp(x, 0.0, 1.0);
    return 1.0 - sqrt(max(0.0, 1.0 - clamped * clamped));
}

half4 main(float2 coord) {
    float2 centeredCoord = coord + coordShift;
    float radius = radiusAt(centeredCoord, cornerRadii);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return applyColorControls(sampleBackdrop(coord));
    }
    sd = min(sd, 0.0);

    float d = circleMap(1.0 + sd * invRefractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, minHalfSize);
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    if (depthEffect != 0.0) {
        float cLen2 = dot(centeredCoord, centeredCoord);
        if (cLen2 > 1e-6) {
            float2 normal = grad + depthEffect * centeredCoord * inversesqrt(cLen2);
            grad = normal * inversesqrt(max(dot(normal, normal), 1e-12));
        }
    }

    float2 refractedDelta = d * grad;
    float2 refractedCoord = coord + refractedDelta;
    float dispersionIntensity = (centeredCoord.x * centeredCoord.y) * dispersionScale;
    float2 dispersedCoord = refractedDelta * dispersionIntensity;

    if (dot(dispersedCoord, dispersedCoord) < 1e-4) {
        return applyColorControls(sampleBackdrop(refractedCoord));
    }

    if (blurRadius > 0.0) {
        half4 base = sampleBackdrop(refractedCoord);
        half red = content.eval(refractedCoord + dispersedCoord).r;
        half blue = content.eval(refractedCoord - dispersedCoord).b;
        half4 mixed = half4(mix(base.r, red, half(0.75)), base.g, mix(base.b, blue, half(0.75)), base.a);
        mixed.rgb = clamp(mixed.rgb, half3(0.0), half3(mixed.a));
        return applyColorControls(mixed);
    }

    const half INV_3 = 1.0 / 3.0;
    half4 red = content.eval(refractedCoord + dispersedCoord);
    half4 green = content.eval(refractedCoord);
    half4 blue = content.eval(refractedCoord - dispersedCoord);

    half4 color = half4(
        red.r,
        green.g,
        blue.b,
        (red.a + green.a + blue.a) * INV_3
    );
    color.rgb = clamp(color.rgb, half3(0.0), half3(color.a));
    return applyColorControls(color);
}"""

private const val DefaultHighlightSksl = """
uniform float2 halfSize;
uniform float minHalfSize;
uniform float4 cornerRadii;
uniform float4 color;
uniform float2 lightNormal;
uniform float falloff;

$RoundedRectGradSdfSksl

half4 main(float2 coord) {
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);
    float gradRadius = min(radius * 1.5, minHalfSize);
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float d = dot(grad, lightNormal);
    float absD = clamp(abs(d), 0.0, 1.0);
    float intensity = (falloff <= 0.0) ? 1.0 : ((falloff == 1.0) ? absD : pow(max(absD, 1e-5), falloff));
    half4 premul = half4(color.rgb * color.a, color.a);
    return premul * half(intensity);
}"""

internal data class DesktopShaderCacheStats(
    val size: Int,
    val maxEntries: Int,
    val hits: Long,
    val misses: Long,
    val evictions: Long,
)

private class BoundedShaderLruCache<K : Any, V : Any>(
    private val maxEntries: Int,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<K, V>(maxEntries + 1, 0.75f, true)
    private var hits = 0L
    private var misses = 0L
    private var evictions = 0L

    fun getOrPut(key: K, create: () -> V?): V? = synchronized(lock) {
        val cached = entries[key]
        if (cached != null) {
            hits += 1L
            return cached
        }
        misses += 1L
        val created = create() ?: return null
        entries[key] = created
        if (entries.size > maxEntries) {
            val iterator = entries.entries.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
                evictions += 1L
            }
        }
        created
    }

    fun stats(): DesktopShaderCacheStats = synchronized(lock) {
        DesktopShaderCacheStats(
            size = entries.size,
            maxEntries = maxEntries,
            hits = hits,
            misses = misses,
            evictions = evictions,
        )
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        hits = 0L
        misses = 0L
        evictions = 0L
    }
}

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

internal class DesktopGlassRasterCache {
    private val drawScope = CanvasDrawScope()
    private var rawSurface: SkiaSurface? = null
    private var blurSurface: SkiaSurface? = null
    private var width = 0
    private var height = 0

    fun rasterizeBlurredBackdrop(
        w: Int,
        h: Int,
        density: Density,
        layoutDir: LayoutDirection,
        clearColor: Color,
        scaleFactor: Float,
        filter: ImageFilter?,
        backdrop: DesktopLayerBackdrop,
        coords: LayoutCoordinates,
    ): ImageBitmap? = runCatching {
        val (raw, blurred) = ensureSurfaces(w, h) ?: return@runCatching null
        raw.canvas.clear(0)
        drawScope.draw(density, layoutDir, raw.canvas.asComposeCanvas(), Size(w.toFloat(), h.toFloat())) {
            drawRect(color = clearColor)
            scale(scaleFactor, scaleFactor, Offset.Zero) { backdrop.drawInto(this, coords) }
        }
        val rawSnap = raw.makeImageSnapshot()
        try {
            blurred.canvas.clear(0)
            val paint = SkiaPaint().apply { imageFilter = filter }
            try { blurred.canvas.drawImage(rawSnap, 0f, 0f, paint) } finally { paint.close() }
            val outSnap = blurred.makeImageSnapshot()
            try { outSnap.toComposeImageBitmap() } finally { outSnap.close() }
        } finally {
            rawSnap.close()
        }
    }.getOrNull()

    fun rasterizeHighlight(w: Int, h: Int, clipPath: Path, outline: Outline, paint: Paint): ImageBitmap? = runCatching {
        val rimSurface = SkiaSurface.makeRasterN32Premul(w, h)
        try {
            val canvas = rimSurface.canvas.asComposeCanvas()
            canvas.save()
            canvas.translate(1f, 1f)
            canvas.clipPath(clipPath)
            canvas.drawOutline(outline, paint)
            canvas.restore()
            val snap = rimSurface.makeImageSnapshot()
            try { snap.toComposeImageBitmap() } finally { snap.close() }
        } finally {
            rimSurface.close()
        }
    }.getOrNull()

    fun release() {
        runCatching { rawSurface?.close() }
        runCatching { blurSurface?.close() }
        rawSurface = null; blurSurface = null; width = 0; height = 0
    }

    private fun ensureSurfaces(w: Int, h: Int): Pair<SkiaSurface, SkiaSurface>? {
        if (rawSurface != null && blurSurface != null && width == w && height == h) {
            return rawSurface?.let { r -> blurSurface?.let { b -> r to b } }
        }
        release()
        val r = runCatching { SkiaSurface.makeRasterN32Premul(w, h) }.getOrNull() ?: return null
        val b = runCatching { SkiaSurface.makeRasterN32Premul(w, h) }.getOrNull()
        if (b == null) { runCatching { r.close() }; return null }
        rawSurface = r; blurSurface = b; width = w; height = h
        return r to b
    }
}
