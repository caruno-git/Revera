/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.LocalReveraPalette

private const val PAUSED_ARTWORK_SCALE = 0.94f
private const val ARTWORK_FADE_MS = 240

val LocalDesktopWindowVisible = compositionLocalOf { true }
val LocalDesktopWindowFocused = compositionLocalOf { true }

/**
 * Tracks whether the user is navigating via keyboard (Tab / arrow keys) versus pointer input.
 * Focus rings bind to this state so mouse clicks never paint persistent focus outlines.
 */
val LocalDesktopKeyboardNavActive = compositionLocalOf { false }

@Composable
fun isKeyboardFocusVisible(focused: Boolean): Boolean =
    focused && LocalDesktopKeyboardNavActive.current

fun Modifier.desktopKeyboardFocusBorder(
    focused: Boolean,
    shape: Shape,
    color: Color? = null,
    width: Dp = 2.dp,
): Modifier = composed {
    if (focused && LocalDesktopKeyboardNavActive.current) {
        val resolvedColor = color ?: LocalReveraPalette.current.accent
        border(width, resolvedColor, shape)
    } else {
        this
    }
}

val ReveraEaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
val ReveraStandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private val PressSpringSpec = spring<Float>(
    dampingRatio = 0.90f,
    stiffness = 480f,
)

private val HoverSpringSpec = spring<Float>(
    dampingRatio = 0.92f,
    stiffness = 380f,
)

private val PauseShrinkSpringSpec = spring<Float>(
    dampingRatio = 0.92f,
    stiffness = 260f,
)

private val GlyphEnterSpec = scaleIn(
    animationSpec = tween(durationMillis = 150, easing = ReveraEaseOut),
    initialScale = 0.82f,
) + fadeIn(tween(durationMillis = 130, easing = ReveraEaseOut))

private val GlyphExitSpec = scaleOut(
    animationSpec = tween(durationMillis = 110, easing = ReveraStandardEasing),
    targetScale = 0.86f,
) + fadeOut(tween(durationMillis = 95, easing = ReveraStandardEasing))

private val PageEnterSpec = fadeIn(tween(durationMillis = 190, easing = ReveraEaseOut)) +
    slideInVertically(
        animationSpec = tween(durationMillis = 210, easing = ReveraEaseOut),
        initialOffsetY = { fullHeight -> fullHeight / 36 },
    )

private val PageExitSpec = fadeOut(tween(durationMillis = 120, easing = ReveraStandardEasing))

private val ArtworkEnterSpec = fadeIn(tween(durationMillis = ARTWORK_FADE_MS, easing = ReveraEaseOut))
private val ArtworkExitSpec = fadeOut(tween(durationMillis = ARTWORK_FADE_MS, easing = ReveraEaseOut))

private val BarsActivitySpec = tween<Float>(durationMillis = 220, easing = ReveraEaseOut)

private val BarRestHeights = floatArrayOf(0.26f, 0.40f, 0.22f)
private val BarStaticPlayingHeights = floatArrayOf(0.54f, 0.92f, 0.68f)
private val BarMinHeights = floatArrayOf(0.24f, 0.34f, 0.20f)
private val BarMaxHeights = floatArrayOf(0.92f, 1.00f, 0.84f)
private val BarDurationsMs = intArrayOf(480, 620, 540)
private val BarStartOffsetsMs = intArrayOf(0, 190, 340)

fun Modifier.reveraPressable(
    pressedScale: Float = 0.96f,
    enabled: Boolean = true,
    liteGpuMode: Boolean = false,
    onClick: () -> Unit,
): Modifier = composed {
    val effectiveLite = liteGpuMode || LocalReveraPalette.current.liteGpuMode
    val interactionSource = remember { MutableInteractionSource() }
    val scaledModifier = if (effectiveLite) {
        Modifier
    } else {
        val pressed by interactionSource.collectIsPressedAsState()
        val scale = animateFloatAsState(
            targetValue = if (enabled && pressed) pressedScale else 1f,
            animationSpec = PressSpringSpec,
            label = "reveraPressScale",
        )
        Modifier.graphicsLayer {
            val s = scale.value
            scaleX = s
            scaleY = s
        }
    }
    scaledModifier
        .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
}

fun Modifier.reveraHoverLift(
    hovered: Boolean,
    hoverScale: Float = 1.022f,
    liteGpuMode: Boolean = false,
): Modifier = composed {
    val effectiveLite = liteGpuMode || LocalReveraPalette.current.liteGpuMode
    if (effectiveLite) {
        Modifier
    } else {
        val scale = animateFloatAsState(
            targetValue = if (hovered) hoverScale else 1f,
            animationSpec = HoverSpringSpec,
            label = "reveraHoverLift",
        )
        Modifier.graphicsLayer {
            val s = scale.value
            scaleX = s
            scaleY = s
        }
    }
}

@Composable
fun <T> ReveraGlyphSwap(
    targetState: T,
    modifier: Modifier = Modifier,
    liteGpuMode: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    val effectiveLite = liteGpuMode || LocalReveraPalette.current.liteGpuMode
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            val transition = if (effectiveLite) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                GlyphEnterSpec togetherWith GlyphExitSpec
            }
            transition using SizeTransform(clip = false)
        },
        contentAlignment = Alignment.Center,
        label = "reveraGlyphSwap",
    ) { state ->
        content(state)
    }
}

@Composable
fun <T> ReveraPageTransition(
    targetState: T,
    modifier: Modifier = Modifier,
    liteGpuMode: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    val effectiveLite = liteGpuMode || LocalReveraPalette.current.liteGpuMode
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            if (effectiveLite) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                PageEnterSpec togetherWith PageExitSpec
            }
        },
        label = "reveraPageTransition",
    ) { state ->
        content(state)
    }
}

@Composable
fun ReveraNowPlayingBars(
    playing: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val liteGpu = LocalReveraPalette.current.liteGpuMode
    val windowVisible = LocalDesktopWindowVisible.current
    val windowFocused = LocalDesktopWindowFocused.current
    val animateBars = playing && !liteGpu && windowVisible && windowFocused
    // Keep the last live heights so pausing eases smoothly back down without holding an infinite loop open.
    val lastLiveHeights = remember { BarRestHeights.copyOf() }
    val activitySpec: AnimationSpec<Float> = if (liteGpu || !windowVisible || !windowFocused) snap() else BarsActivitySpec
    val activity = animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = activitySpec,
        label = "reveraNowPlayingActivity",
    )

    val liveBars = if (animateBars) {
        val transition = rememberInfiniteTransition(label = "reveraNowPlayingBars")
        List(3) { index ->
            transition.animateFloat(
                initialValue = BarMinHeights[index],
                targetValue = BarMaxHeights[index],
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = BarDurationsMs[index],
                        easing = FastOutSlowInEasing,
                    ),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(
                        offsetMillis = BarStartOffsetsMs[index],
                        offsetType = StartOffsetType.FastForward,
                    ),
                ),
                label = "reveraNowPlayingBar$index",
            )
        }
    } else {
        null
    }

    Canvas(
        modifier = modifier.defaultMinSize(minWidth = 14.dp, minHeight = 14.dp),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val barWidth = (size.width * 0.22f).coerceAtLeast(1.5f)
        val gap = ((size.width - barWidth * 3f) / 2f).coerceAtLeast(1f)
        val totalWidth = barWidth * 3f + gap * 2f
        val startX = ((size.width - totalWidth) / 2f).coerceAtLeast(0f)
        val corner = CornerRadius(barWidth / 2f)
        val activeWeight = activity.value

        for (index in 0 until 3) {
            val fraction = when {
                liveBars != null -> {
                    val live = liveBars[index].value
                    lastLiveHeights[index] = live
                    lerpFloat(BarRestHeights[index], live, activeWeight)
                }

                liteGpu || !windowVisible || !windowFocused -> if (playing) BarStaticPlayingHeights[index] else BarRestHeights[index]

                else -> lerpFloat(BarRestHeights[index], lastLiveHeights[index], activeWeight)
            }.coerceIn(0.12f, 1f)

            val barHeight = (size.height * fraction).coerceAtLeast(barWidth)
            val left = startX + index * (barWidth + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(left, size.height - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = corner,
            )
        }
    }
}

@Composable
fun ReveraAnimatedArtwork(
    bitmap: ImageBitmap?,
    artworkKey: Any?,
    isPlaying: Boolean,
    contentDescription: String?,
    shape: Shape,
    modifier: Modifier = Modifier,
    pauseShrink: Boolean = false,
    liteGpuMode: Boolean = false,
    fallback: @Composable () -> Unit,
) {
    val effectiveLite = liteGpuMode || LocalReveraPalette.current.liteGpuMode
    val shrinkModifier = if (!pauseShrink) {
        Modifier
    } else if (effectiveLite) {
        if (isPlaying) {
            Modifier
        } else {
            Modifier.graphicsLayer {
                scaleX = PAUSED_ARTWORK_SCALE
                scaleY = PAUSED_ARTWORK_SCALE
            }
        }
    } else {
        val scale = animateFloatAsState(
            targetValue = if (isPlaying) 1f else PAUSED_ARTWORK_SCALE,
            animationSpec = PauseShrinkSpringSpec,
            label = "reveraArtworkPauseShrink",
        )
        Modifier.graphicsLayer {
            val s = scale.value
            scaleX = s
            scaleY = s
        }
    }

    val frame = remember(artworkKey, bitmap) { ArtworkFrame(key = artworkKey, bitmap = bitmap) }

    Box(
        modifier = modifier
            .then(shrinkModifier)
            .clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = frame,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (effectiveLite) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    ArtworkEnterSpec togetherWith ArtworkExitSpec
                }
            },
            contentAlignment = Alignment.Center,
            label = "reveraAnimatedArtwork",
        ) { target ->
            val currentBitmap = target.bitmap
            if (currentBitmap != null) {
                Image(
                    bitmap = currentBitmap,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    fallback()
                }
            }
        }
    }
}

private data class ArtworkFrame(
    val key: Any?,
    val bitmap: ImageBitmap?,
)

@Composable
fun ReveraLoadingSpinner(
    color: Color,
    size: Dp = 18.dp,
    strokeWidth: Dp = 2.dp,
    modifier: Modifier = Modifier,
) {
    val liteGpu = LocalReveraPalette.current.liteGpuMode
    val windowVisible = LocalDesktopWindowVisible.current
    if (!liteGpu && windowVisible) {
        CircularProgressIndicator(
            modifier = modifier.size(size),
            strokeWidth = strokeWidth,
            color = color,
        )
    } else {
        Canvas(modifier = modifier.size(size)) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(
                (this.size.width - strokePx).coerceAtLeast(1f),
                (this.size.height - strokePx).coerceAtLeast(1f),
            )
            drawArc(
                color = color.copy(alpha = 0.24f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 210f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
    }
}

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction
