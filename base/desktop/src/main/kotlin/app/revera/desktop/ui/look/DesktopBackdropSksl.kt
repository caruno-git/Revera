/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Surface as SkiaSurface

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

internal const val RefractionWithDispersionSksl = """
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

internal const val DefaultHighlightSksl = """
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

internal class BoundedShaderLruCache<K : Any, V : Any>(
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
