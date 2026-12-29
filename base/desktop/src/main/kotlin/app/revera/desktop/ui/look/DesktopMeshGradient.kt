/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.isActive
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val FallbackMeshColors = listOf(
    Color(0xFF18181D),
    Color(0xFF222228),
    Color(0xFF111115),
    Color(0xFF1C1C22),
)

private val AchromaticMeshColors = listOf(
    Color(0xFF1A1A1F),
    Color(0xFF24242A),
    Color(0xFF121216),
    Color(0xFF1E1E24),
)

// Irrational relative speeds prevent the four blobs from settling into a visible loop.
private val MeshAnchors = listOf(
    Offset(0.18f, 0.24f),
    Offset(0.82f, 0.20f),
    Offset(0.76f, 0.80f),
    Offset(0.24f, 0.78f),
)
private val MeshSpeeds = listOf(1f, -0.7f, 0.85f, -1.15f)

private const val COLOR_FADE_MILLIS = 1_400
private const val DRIFT_MILLIS = 9_000
private const val MAX_MESH_SATURATION = 0.50f
private const val MIN_MESH_LIGHTNESS = 0.12f
private const val MAX_MESH_LIGHTNESS = 0.28f
private const val MONOCHROME_HUE_SPREAD_DEG = 24f
private const val MONOCHROME_LUMA_SPREAD = 0.14f
private val DriftRadians = (PI * 0.45).toFloat()

private const val FilmGrainSksl = """
half4 main(float2 coord) {
    float2 p = fract(coord * float2(0.1031, 0.1030));
    p += dot(p, p.yx + 33.33);
    float n = fract((p.x + p.y) * p.x) - 0.5;
    half v = half(n * 0.042);
    return half4(v, v, v, half(0.032));
}"""

private object DesktopMeshGrainShader {
    val paint: SkiaPaint? by lazy {
        runCatching {
            val effect = RuntimeEffect.makeForShader(FilmGrainSksl)
            SkiaPaint().apply {
                shader = RuntimeShaderBuilder(effect).makeShader()
            }
        }.getOrNull()
    }
}

/**
 * Normalizes extracted album-cover colors into 4 deep, atmospheric, WCAG-safe mesh stops.
 * Clamps extreme saturation/brightness and synthesizes harmonic tonal depth when all 4 quadrants
 * collapse to one flat hue (such as solid bright-red or pure-white album artwork).
 */
internal fun normalizeMeshPalette(rawColors: List<Color>): List<Color> {
    val source = if (rawColors.isEmpty()) FallbackMeshColors else (rawColors + rawColors).take(4)
    val hslList = source.map(::colorToHsl)

    val maxSat = hslList.maxOf { it[1] }
    if (maxSat < 0.08f) {
        return AchromaticMeshColors
    }

    val hueSpread = computeMaxHueSpread(hslList)
    val lumaSpread = hslList.maxOf { it[2] } - hslList.minOf { it[2] }
    if (hueSpread < MONOCHROME_HUE_SPREAD_DEG && lumaSpread < MONOCHROME_LUMA_SPREAD) {
        val anchor = hslList.maxByOrNull { it[1] } ?: hslList.first()
        val h0 = anchor[0]
        val s0 = anchor[1].coerceIn(0.20f, MAX_MESH_SATURATION)
        return listOf(
            hslToColor(h0, (s0 * 0.78f).coerceAtMost(0.46f), 0.15f),
            hslToColor((h0 + 18f) % 360f, (s0 * 0.85f).coerceAtMost(0.48f), 0.24f),
            hslToColor((h0 - 20f + 360f) % 360f, (s0 * 0.45f).coerceAtMost(0.28f), 0.13f),
            hslToColor((h0 + 8f) % 360f, (s0 * 0.65f).coerceAtMost(0.40f), 0.19f),
        )
    }

    val lightnessSlots = floatArrayOf(0.22f, 0.26f, 0.15f, 0.19f)
    return hslList.mapIndexed { index, hsl ->
        val rawSat = hsl[1]
        val targetSat = if (rawSat < 0.08f) {
            rawSat
        } else {
            (rawSat * 0.84f).coerceIn(0.18f, MAX_MESH_SATURATION)
        }
        val blendedL = (hsl[2] * 0.50f + lightnessSlots[index] * 0.50f)
            .coerceIn(MIN_MESH_LIGHTNESS, MAX_MESH_LIGHTNESS)
        hslToColor(hsl[0], targetSat, blendedL)
    }
}

private fun computeMaxHueSpread(hslList: List<FloatArray>): Float {
    var maxDiff = 0f
    for (i in hslList.indices) {
        if (hslList[i][1] < 0.08f) continue
        for (j in i + 1 until hslList.size) {
            if (hslList[j][1] < 0.08f) continue
            val rawDiff = abs(hslList[i][0] - hslList[j][0]) % 360f
            val circular = min(rawDiff, 360f - rawDiff)
            if (circular > maxDiff) maxDiff = circular
        }
    }
    return maxDiff
}

@Composable
fun DesktopMeshGradient(
    colors: List<Color>,
    modifier: Modifier = Modifier,
    trackKey: Any? = null,
    artwork: ImageBitmap? = null,
    liteGpuMode: Boolean = false,
    continuous: Boolean = false,
    blurRadius: Dp = 68.dp,
    scrimAlpha: Float = 0.42f,
) {
    val effectiveLite = liteGpuMode || LocalReveraPalette.current.liteGpuMode
    val windowVisible = LocalDesktopWindowVisible.current
    val tuned = remember(colors) { normalizeMeshPalette(colors) }

    val colorSpec: AnimationSpec<Color> = if (effectiveLite || !windowVisible) {
        snap()
    } else {
        tween(COLOR_FADE_MILLIS, easing = ReveraEaseOut)
    }
    val animatedColors = tuned.mapIndexed { index, color ->
        animateColorAsState(
            targetValue = color,
            animationSpec = colorSpec,
            label = "desktopMeshColor$index",
        )
    }
    val baseColorState = animateColorAsState(
        targetValue = tuned.first().dimmedBase(),
        animationSpec = colorSpec,
        label = "desktopMeshBase",
    )

    val phase = remember { Animatable(0f) }
    var lastDriftedTrackKey by remember { mutableStateOf<Any?>(Any()) }
    LaunchedEffect(trackKey, effectiveLite, continuous, windowVisible) {
        when {
            effectiveLite -> phase.snapTo(0f)
            !windowVisible -> Unit
            continuous -> while (isActive) {
                phase.animateTo(
                    targetValue = phase.value + (2.0 * PI).toFloat(),
                    animationSpec = tween(DRIFT_MILLIS * 4, easing = LinearEasing),
                )
            }

            else -> if (lastDriftedTrackKey != trackKey) {
                lastDriftedTrackKey = trackKey
                phase.animateTo(
                    targetValue = phase.value + DriftRadians,
                    animationSpec = tween(DRIFT_MILLIS, easing = ReveraEaseOut),
                )
            }
        }
    }

    val cachedColorBits = remember { LongArray(4) { Long.MIN_VALUE } }
    val cachedRadii = remember { FloatArray(4) { Float.NaN } }
    val cachedLiteFlags = remember { BooleanArray(4) }
    val cachedBrushes = remember { arrayOfNulls<Brush>(4) }

    val useBlur = !effectiveLite && blurRadius > 0.dp
    val canvasModifier = Modifier
        .fillMaxSize()
        .then(
            if (useBlur) {
                Modifier
                    .graphicsLayer {
                        scaleX = 1.28f
                        scaleY = 1.28f
                    }
                    .blur(blurRadius)
            } else {
                Modifier
            },
        )

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .drawBehind { drawRect(baseColorState.value) },
    ) {
        if (artwork != null && !effectiveLite) {
            Image(
                bitmap = artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val drift = phase.value
                        val breath = 1.44f + 0.03f * sin(drift)
                        scaleX = breath
                        scaleY = breath
                        rotationZ = 3f * sin(drift * 0.45f)
                        alpha = 0.22f
                    }
                    .blur(54.dp),
            )
        }

        Canvas(modifier = canvasModifier) {
            val drift = phase.value
            val radius = size.maxDimension * if (useBlur) 0.66f else 0.84f
            if (radius <= 0f) return@Canvas

            animatedColors.forEachIndexed { index, colorState ->
                val color = colorState.value
                val bits = color.toArgb().toLong()
                var brush = cachedBrushes[index]
                if (
                    brush == null ||
                    cachedColorBits[index] != bits ||
                    cachedRadii[index] != radius ||
                    cachedLiteFlags[index] != liteGpuMode
                ) {
                    brush = if (useBlur) {
                        Brush.radialGradient(
                            colors = listOf(color.copy(alpha = 0.68f), color.copy(alpha = 0f)),
                            center = Offset.Zero,
                            radius = radius,
                        )
                    } else {
                        Brush.radialGradient(
                            colorStops = arrayOf(
                                0f to color.copy(alpha = 0.56f),
                                0.48f to color.copy(alpha = 0.24f),
                                1f to color.copy(alpha = 0f),
                            ),
                            center = Offset.Zero,
                            radius = radius,
                        )
                    }
                    cachedColorBits[index] = bits
                    cachedRadii[index] = radius
                    cachedLiteFlags[index] = liteGpuMode
                    cachedBrushes[index] = brush
                }
                val anchor = MeshAnchors[index]
                val cx = (anchor.x + 0.14f * cos(drift * MeshSpeeds[index] + index * 1.7f)) * size.width
                val cy = (anchor.y + 0.14f * sin(drift * MeshSpeeds[index] * 0.9f + index * 2.3f)) * size.height
                translate(left = cx, top = cy) {
                    drawCircle(brush = brush, radius = radius, center = Offset.Zero)
                }
            }
        }

        // Vignette and vertical scrim guarantee WCAG AA contrast over bright album covers.
        val clampedScrim = scrimAlpha.coerceIn(0f, 0.85f)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val vignetteRadius = size.maxDimension * 0.78f
            if (vignetteRadius > 0f) {
                drawRect(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Black.copy(alpha = clampedScrim * 0.32f),
                            0.62f to Color.Black.copy(alpha = clampedScrim * 0.62f),
                            1.0f to Color.Black.copy(alpha = (clampedScrim + 0.28f).coerceAtMost(0.84f)),
                        ),
                        center = Offset(size.width * 0.45f, size.height * 0.45f),
                        radius = vignetteRadius,
                    ),
                )
            }
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Black.copy(alpha = (clampedScrim * 0.45f).coerceAtMost(0.50f)),
                        0.45f to Color.Black.copy(alpha = (clampedScrim * 0.25f).coerceAtMost(0.35f)),
                        1.0f to Color.Black.copy(alpha = (clampedScrim + 0.14f).coerceAtMost(0.76f)),
                    ),
                ),
            )
            // Film-grain dither removes 8-bit banding in dark gradients.
            if (!liteGpuMode) {
                DesktopMeshGrainShader.paint?.let { grainPaint ->
                    drawIntoCanvas { canvas ->
                        canvas.skiaCanvas.drawRect(SkiaRect.makeWH(size.width, size.height), grainPaint)
                    }
                }
            }
        }
    }
}

private fun Color.dimmedBase(): Color {
    val hsl = colorToHsl(this)
    val s = (hsl[1] * 0.65f).coerceAtMost(0.45f)
    return hslToColor(hsl[0], s, 0.10f)
}

internal fun colorToHsl(color: Color): FloatArray {
    val r = color.red
    val g = color.green
    val b = color.blue
    val mx = max(r, max(g, b))
    val mn = min(r, min(g, b))
    val delta = mx - mn
    val l = (mx + mn) / 2f
    val s = if (delta == 0f) 0f else (delta / (1f - abs(2f * l - 1f))).coerceIn(0f, 1f)
    val rawHue = when {
        delta == 0f -> 0f
        mx == r -> 60f * (((g - b) / delta) % 6f)
        mx == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    val h = if (rawHue < 0f) rawHue + 360f else rawHue
    return floatArrayOf(h, s, l)
}

internal fun hslToColor(h: Float, s: Float, l: Float): Color {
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
