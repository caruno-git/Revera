/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/MeshGradient.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 *
 * Changes: the artwork is loaded with Glide and quantised with androidx Palette, as the rest
 * of Myspoti does (di/Palette); "reduce animation" is the system's animator scale; the motion
 * artwork frame, the watch export and BitChord's own welcome palettes are left out.
 */
package com.music.spotui.ui.look

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Build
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.palette.graphics.Palette
import kotlinx.coroutines.launch
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.music.spotui.di.COVER_DECODE_PX
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val FallbackColors = listOf(
    Color(0xFF3A1C71),
    Color(0xFFD76D77),
    Color(0xFF2B5876),
    Color(0xFFFFAF7B),
)

/** Where the four blobs sit, and how fast each orbits (irrational multiples, so they never line up). */
private val MeshAnchors = listOf(
    Offset(0.20f, 0.25f),
    Offset(0.80f, 0.20f),
    Offset(0.75f, 0.80f),
    Offset(0.25f, 0.75f),
)
private val MeshSpeeds = listOf(1f, -0.7f, 0.85f, -1.15f)

private val MeshScrim = Brush.verticalGradient(
    colors = listOf(Color.Black.copy(alpha = 0.04f), Color.Black.copy(alpha = 0.22f)),
)

private const val MESH_OVERSCAN_SCALE = 1.3f
private const val MESH_BLUR_SCALE = 0.25f
private const val MESH_DOWNSCALE_MIN_PX = 256

/** Measured child size and effective resolution factor for [MeshGradientBackground]. */
internal data class MeshBlurLayout(
    val childSize: IntSize,
    val resolutionScale: Float,
    val displayScale: Float,
)

/**
 * Large mesh backdrops render their radial blobs + Gaussian blur at quarter resolution (16x fewer
 * blurred pixels) and upscale smoothly with bilinear filtering; small previews stay full resolution.
 */
internal fun computeMeshBlurLayout(fullWidth: Int, fullHeight: Int): MeshBlurLayout {
    if (fullWidth <= 0 || fullHeight <= 0) {
        return MeshBlurLayout(IntSize.Zero, 1f, MESH_OVERSCAN_SCALE)
    }
    val downscale = fullWidth >= MESH_DOWNSCALE_MIN_PX && fullHeight >= MESH_DOWNSCALE_MIN_PX
    if (!downscale) {
        return MeshBlurLayout(IntSize(fullWidth, fullHeight), 1f, MESH_OVERSCAN_SCALE)
    }
    val childW = ceil(fullWidth * MESH_BLUR_SCALE).toInt().coerceAtLeast(1)
    val childH = ceil(fullHeight * MESH_BLUR_SCALE).toInt().coerceAtLeast(1)
    val effectiveScale = min(childW.toFloat() / fullWidth.toFloat(), childH.toFloat() / fullHeight.toFloat())
    return MeshBlurLayout(
        childSize = IntSize(childW, childH),
        resolutionScale = effectiveScale,
        displayScale = MESH_OVERSCAN_SCALE / effectiveScale,
    )
}

internal class MeshBlurCache {
    private var lastRadius = Float.NaN
    private var lastEffect: BlurEffect? = null

    fun get(radiusPx: Float): BlurEffect? {
        if (!radiusPx.isFinite() || radiusPx <= 0f) {
            lastRadius = Float.NaN
            lastEffect = null
            return null
        }
        val cached = lastEffect
        if (cached != null && lastRadius == radiusPx) return cached
        return BlurEffect(radiusPx, radiusPx, TileMode.Clamp).also {
            lastRadius = radiusPx
            lastEffect = it
        }
    }
}

/** The four mesh colours, wrapped so the backdrop can skip recomposition. */
@Immutable
data class MeshPalette(val colors: List<Color>)

/** [from] blended into [to] by [fraction], colour by colour (a crossfade between two songs). */
fun lerp(from: MeshPalette, to: MeshPalette, fraction: Float): MeshPalette {
    fun four(p: MeshPalette) = (p.colors.ifEmpty { FallbackColors } + FallbackColors).take(4)
    return MeshPalette(four(from).zip(four(to)) { a, b -> androidx.compose.ui.graphics.lerp(a, b, fraction) })
}

/**
 * The Immersive player's backdrop: four luminous colour blobs sampled from
 * the album art, drawn as soft radial gradients and blurred into a mesh.
 * Colour changes on track skip crossfade over ~1.4s instead of snapping.
 *
 * The blobs drift when there is a reason to — the player opening, or
 * [trackKey] changing — and then come to rest. Orbiting forever would mean
 * re-blurring a full-screen layer at display refresh rate for as long as the
 * player is up: the most expensive thing on screen, for motion that reads as
 * ambient at best. The settled frame looks the same; only the battery drain is gone.
 */
@Composable
fun MeshGradientBackground(
    palette: MeshPalette,
    modifier: Modifier = Modifier,
    trackKey: Any? = null,
    driftMillis: Int = 8_000,
    /**
     * Keep the blobs orbiting instead of letting them settle. Off wherever the
     * mesh fills a screen, for the reason in the note above.
     */
    continuous: Boolean = false,
    /**
     * How far the blobs are smeared. The default is sized for a full screen;
     * a small surface needs proportionally less, or the four colours blend into
     * one wash before they reach its edges.
     */
    blurRadius: Dp = 64.dp,
    /**
     * Off for a surface that should read as a still image: colours snap
     * straight to target instead of crossfading, and the blobs never drift
     * on a [trackKey] change, only settling once on first composition.
     */
    animated: Boolean = true,
    /**
     * How long a palette change takes to crossfade. A track skip wants it
     * brisk; a surface that changes colour on a timer wants it long enough
     * that one fade runs into the next and the colour never sits still.
     */
    colorFadeMillis: Int = 1400,
) {
    val reduceAnimation = rememberReduceMotion()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val tuned = remember(palette) {
        (palette.colors.ifEmpty { FallbackColors } + FallbackColors)
            .take(4)
            .map { it.tuned() }
    }

    // Each colour slot crossfades independently when the track (palette) changes,
    // unless animations are off, in which case colours snap straight to target.
    val colorSpec: AnimationSpec<Color> = if (reduceAnimation || !animated) snap() else tween(colorFadeMillis)
    val animatedColors = tuned.mapIndexed { index, color ->
        animateColorAsState(color, colorSpec, label = "meshColor$index")
    }
    val baseColorState = animateColorAsState(tuned.first().dimmed(), colorSpec, label = "meshBase")

    // Read in the draw lambda, not here: an Animatable read during draw
    // invalidates only the drawing, leaving composition out of the loop.
    val phase = remember { Animatable(0f) }
    LaunchedEffect(trackKey, reduceAnimation, continuous, animated, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            when {
                !animated || reduceAnimation -> phase.snapTo(0f)
                // A full turn at a time, restarted rather than looped with an
                // infinite spec: the blobs' speeds are irrational multiples of each
                // other, so the pattern never repeats, and a linear phase keeps the
                // orbit even instead of easing to a halt each lap.
                continuous -> while (isActive) {
                    phase.animateTo(
                        targetValue = phase.value + (2 * PI).toFloat(),
                        animationSpec = tween(driftMillis * 4, easing = LinearEasing),
                    )
                }
                else -> phase.animateTo(
                    targetValue = phase.value + DRIFT_RADIANS,
                    animationSpec = tween(driftMillis, easing = FastOutSlowInEasing),
                )
            }
        }
    }

    // Cache radial gradient brushes per blob keyed by (color, radius) and translate
    // the canvas per frame so settled-color drift frames allocate no Brush or Shader.
    val cachedColors = remember { LongArray(4) { -1L } }
    val cachedRadii = remember { FloatArray(4) { Float.NaN } }
    val cachedBrushes = remember { arrayOfNulls<Brush>(4) }

    // Render large mesh backdrops at quarter resolution (16x fewer blurred pixels) and upscale
    // smoothly: a 64 dp blur over smooth radial gradients has no high-frequency detail to lose.
    val meshScale = remember { FloatArray(1) { 1f } }
    val blurCache = remember { MeshBlurCache() }

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val fullW = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
                    val fullH = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
                    val spec = computeMeshBlurLayout(fullW, fullH)
                    meshScale[0] = spec.resolutionScale
                    val childConstraints = if (spec.childSize.width > 0 && spec.childSize.height > 0) {
                        Constraints.fixed(spec.childSize.width, spec.childSize.height)
                    } else {
                        constraints
                    }
                    val placeable = measurable.measure(childConstraints)
                    layout(fullW, fullH) {
                        placeable.placeRelativeWithLayer(
                            x = (fullW - placeable.width) / 2,
                            y = (fullH - placeable.height) / 2,
                        ) {
                            scaleX = spec.displayScale
                            scaleY = spec.displayScale
                        }
                    }
                }
                .graphicsLayer {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        renderEffect = blurCache.get(blurRadius.toPx() * meshScale[0])
                    }
                },
        ) {
            drawRect(baseColorState.value)
            val drift = phase.value
            val radius = size.maxDimension * 0.68f

            animatedColors.forEachIndexed { index, colorState ->
                val color = colorState.value
                val colorBits = color.value.toLong()
                var brush = cachedBrushes[index]
                if (brush == null || cachedColors[index] != colorBits || cachedRadii[index] != radius) {
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = 0.94f), color.copy(alpha = 0f)),
                        center = Offset.Zero,
                        radius = radius,
                    )
                    cachedColors[index] = colorBits
                    cachedRadii[index] = radius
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

            // Gentle scrim so white text stays legible over bright art.
            drawRect(brush = MeshScrim)
        }
    }
}

/**
 * How long each palette in a [cyclingMeshPalette] is held, which is also how
 * long the fade into it takes — pass it as `colorFadeMillis` so one crossfade
 * runs straight into the next and the colour is never at rest.
 */
const val MESH_CYCLE_MILLIS = 3_600

/**
 * Steps through [palettes] for as long as the caller is composed, one every
 * [stepMillis]. With animations off every step would be a snap, so there it
 * stays on the first palette instead.
 */
@Composable
fun cyclingMeshPalette(palettes: List<MeshPalette>, stepMillis: Int = MESH_CYCLE_MILLIS): MeshPalette {
    val reduceAnimation = rememberReduceMotion()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(reduceAnimation, stepMillis, lifecycle) {
        if (reduceAnimation) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(stepMillis.toLong())
                step++
            }
        }
    }
    return palettes[step % palettes.size]
}

/**
 * Loads the artwork with Glide (software bitmap, thumbnail-sized) and pulls a
 * 4-colour palette out of it. Recomputes when [imageUrl] changes.
 */
@Composable
fun rememberArtworkColors(imageUrl: String?): MeshPalette {
    val context = LocalContext.current
    // Not reset when the url changes: the last cover's colours stay until the new ones are known,
    // so a song change goes straight from one palette to the next, not through the stock purple.
    var palette by remember { mutableStateOf(MeshPalette(FallbackColors)) }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    DisposableEffect(imageUrl) {
        if (imageUrl == null) palette = MeshPalette(FallbackColors)
        var job: kotlinx.coroutines.Job? = null
        val target = if (imageUrl == null) null else loadArtwork(context, imageUrl) { bitmap ->
            // The quantising off the main thread (it held it ~160 ms at each song change), on a
            // small copy of its own: Glide may recycle its bitmap once the target is cleared.
            val small = Bitmap.createScaledBitmap(bitmap, PALETTE_PX, PALETTE_PX, true)
            job = scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                val colors = try {
                    artworkMeshColors(small)
                } finally {
                    if (small !== bitmap) small.recycle()
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { palette = MeshPalette(colors) }
            }
        }
        onDispose { job?.cancel(); target?.let { Glide.with(context.applicationContext).clear(it) } }
    }
    return palette
}

private fun loadArtwork(context: Context, imageUrl: String, onLoaded: (Bitmap) -> Unit): CustomTarget<Bitmap> =
    Glide.with(context.applicationContext)
        .asBitmap()
        .load(imageUrl)
        .override(COVER_DECODE_PX, COVER_DECODE_PX) // the same decode as the colours of the player: Glide reuses it
        .disallowHardwareConfig() // Palette needs pixel access
        .into(object : CustomTarget<Bitmap>() {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) = onLoaded(resource)
            override fun onLoadCleared(placeholder: Drawable?) = Unit
        })

/**
 * How far the blobs travel in one settle. A shade under half a turn: enough
 * that the backdrop visibly reacts to a track change, short of a full orbit
 * that would land the blobs back where they started.
 */
/** The side of the copy the colours are taken from (Palette scales to about this anyway). */
private const val PALETTE_PX = 112

private const val DRIFT_RADIANS = (PI * 0.45f).toFloat()

/**
 * Four mesh colours drawn from the artwork.
 *
 * The named swatches — vibrant, muted and friends — are a convenience over the
 * full set, and on dark or desaturated sleeves every vibrant slot comes back
 * null. Topping the rest up from [FallbackColors] is what left those covers
 * sitting under the stock purple. So the whole swatch list is read instead, and
 * any shortfall is derived from the art's own colours rather than borrowed.
 */
fun artworkMeshColors(bitmap: Bitmap): List<Color> {
    fun pull(clearFilters: Boolean): Palette =
        Palette.from(bitmap).maximumColorCount(24)
            .apply { if (clearFilters) clearFilters() }
            .generate()

    val pal = pull(clearFilters = false).let { if (it.swatches.isEmpty()) pull(clearFilters = true) else it }
    val priority = listOfNotNull(
        pal.vibrantSwatch,
        pal.darkVibrantSwatch,
        pal.lightVibrantSwatch,
        pal.dominantSwatch,
        pal.mutedSwatch,
    ).map { Color(it.rgb) }

    val scored = pal.swatches
        .sortedByDescending { sw ->
            val hsl = sw.hsl
            sw.population.toFloat() * (0.30f + 2.2f * hsl[1])
        }
        .map { Color(it.rgb) }

    val distinct = (priority + scored).distinctEnough()
    return when {
        distinct.isEmpty() -> FallbackColors
        distinct.size >= 4 -> distinct.take(4)
        else -> distinct.expandedToFour()
    }
}

/** Drop near-duplicates, so the four blobs don't collapse into one wash. */
private fun List<Color>.distinctEnough(): List<Color> {
    val kept = mutableListOf<Color>()
    forEach { color -> if (kept.none { it.isCloseTo(color) }) kept += color }
    return kept
}

private fun Color.isCloseTo(other: Color): Boolean {
    val a = hsl()
    val b = other.hsl()
    val hueGap = abs(a[0] - b[0]).let { min(it, 360f - it) }
    return hueGap < 15f && abs(a[2] - b[2]) < 0.12f
}

/** Fill the empty slots off the art itself, fanning hue and lightness out. */
private fun List<Color>.expandedToFour(): List<Color> {
    val out = toMutableList()
    var step = 1
    while (out.size < 4) {
        out += this[(out.size - size) % size].shifted(24f * step, 0.12f * step)
        step++
    }
    return out
}

private fun Color.shifted(hue: Float, lightness: Float): Color {
    val hsl = hsl()
    hsl[0] = (hsl[0] + hue) % 360f
    hsl[2] = (hsl[2] + lightness).coerceIn(0.2f, 0.7f)
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun Color.hsl(): FloatArray =
    FloatArray(3).also { ColorUtils.colorToHSL(toArgb(), it) }

private fun Color.tuned(): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    val minSat = if (hsl[1] >= 0.06f) 0.42f else hsl[1]
    hsl[1] = (hsl[1] * 1.65f).coerceIn(minSat, 1f)
    hsl[2] = hsl[2].coerceIn(0.32f, 0.58f)
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun Color.dimmed(): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    hsl[1] = (hsl[1] * 1.45f).coerceAtMost(0.92f)
    hsl[2] = 0.22f
    return Color(ColorUtils.HSLToColor(hsl))
}
