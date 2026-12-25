/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val FallbackMeshColors = listOf(
    Color(0xFF3A1C71),
    Color(0xFFD76D77),
    Color(0xFF2B5876),
    Color(0xFFFFAF7B),
)

// Irrational relative speeds prevent the four blobs from settling into a visible loop.
private val MeshAnchors = listOf(
    Offset(0.20f, 0.25f),
    Offset(0.80f, 0.20f),
    Offset(0.75f, 0.80f),
    Offset(0.25f, 0.75f),
)
private val MeshSpeeds = listOf(1f, -0.7f, 0.85f, -1.15f)

private const val COLOR_FADE_MILLIS = 1_400
private const val DRIFT_MILLIS = 8_000
private val DriftRadians = (PI * 0.45).toFloat()

@Composable
fun DesktopMeshGradient(
    colors: List<Color>,
    modifier: Modifier = Modifier,
    trackKey: Any? = null,
    liteGpuMode: Boolean = false,
    continuous: Boolean = false,
    blurRadius: Dp = 64.dp,
    scrimAlpha: Float = 0.22f,
) {
    val tuned = remember(colors) {
        (colors.ifEmpty { FallbackMeshColors } + FallbackMeshColors)
            .take(4)
            .map { it.tunedForMesh() }
    }

    val colorSpec: AnimationSpec<Color> = if (liteGpuMode) snap() else tween(COLOR_FADE_MILLIS)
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

    // Phase is read inside Canvas draw so orbit updates invalidate drawing rather than recomposition.
    val windowVisible = LocalDesktopWindowVisible.current
    val phase = remember { Animatable(0f) }
    LaunchedEffect(trackKey, liteGpuMode, continuous, windowVisible) {
        when {
            liteGpuMode -> phase.snapTo(0f)
            !windowVisible -> Unit
            continuous -> while (isActive) {
                phase.animateTo(
                    targetValue = phase.value + (2.0 * PI).toFloat(),
                    animationSpec = tween(DRIFT_MILLIS * 4, easing = LinearEasing),
                )
            }

            else -> phase.animateTo(
                targetValue = phase.value + DriftRadians,
                animationSpec = tween(DRIFT_MILLIS, easing = FastOutSlowInEasing),
            )
        }
    }

    // Cache radial brushes per blob to avoid shader allocations while drifting with settled colors.
    val cachedColorBits = remember { LongArray(4) { Long.MIN_VALUE } }
    val cachedRadii = remember { FloatArray(4) { Float.NaN } }
    val cachedLiteFlags = remember { BooleanArray(4) }
    val cachedBrushes = remember { arrayOfNulls<Brush>(4) }

    val useBlur = !liteGpuMode && blurRadius > 0.dp
    val canvasModifier = Modifier
        .fillMaxSize()
        .then(
            if (useBlur) {
                Modifier
                    .graphicsLayer {
                        scaleX = 1.3f
                        scaleY = 1.3f
                    }
                    .drawBehind { drawRect(baseColorState.value) }
                    .blur(blurRadius)
            } else {
                Modifier.drawBehind { drawRect(baseColorState.value) }
            },
        )

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        Canvas(modifier = canvasModifier) {
            val drift = phase.value
            val radius = size.maxDimension * if (useBlur) 0.68f else 0.86f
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
                            colors = listOf(color.copy(alpha = 0.94f), color.copy(alpha = 0f)),
                            center = Offset.Zero,
                            radius = radius,
                        )
                    } else {
                        // Multi-stop falloff keeps Lite GPU mode smooth without an offscreen Skia blur pass.
                        Brush.radialGradient(
                            colorStops = arrayOf(
                                0f to color.copy(alpha = 0.72f),
                                0.45f to color.copy(alpha = 0.34f),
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
                val cx = (anchor.x + 0.16f * cos(drift * MeshSpeeds[index] + index * 1.7f)) * size.width
                val cy = (anchor.y + 0.16f * sin(drift * MeshSpeeds[index] * 0.9f + index * 2.3f)) * size.height
                translate(left = cx, top = cy) {
                    drawCircle(
                        brush = brush,
                        radius = radius,
                        center = Offset.Zero,
                    )
                }
            }
        }

        val clampedScrim = scrimAlpha.coerceIn(0f, 1f)
        if (clampedScrim > 0f) {
            val scrimBrush = remember(clampedScrim) {
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Black.copy(alpha = (clampedScrim * 0.20f).coerceIn(0f, 1f)),
                        Color.Black.copy(alpha = clampedScrim),
                    ),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimBrush),
            )
        }
    }
}

private fun Color.tunedForMesh(): Color {
    val hsl = colorToHsl(this)
    val minSat = if (hsl[1] >= 0.06f) 0.42f else hsl[1]
    val s = (hsl[1] * 1.65f).coerceIn(minSat, 1f)
    val l = hsl[2].coerceIn(0.32f, 0.58f)
    return hslToColor(hsl[0], s, l)
}

private fun Color.dimmedBase(): Color {
    val hsl = colorToHsl(this)
    val s = (hsl[1] * 1.45f).coerceAtMost(0.92f)
    return hslToColor(hsl[0], s, 0.22f)
}

private fun colorToHsl(color: Color): FloatArray {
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
