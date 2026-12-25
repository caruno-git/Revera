/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.delay

private const val SHEEN_BAND_FRACTION = 0.34f
private const val MORPH_MS = 450
private const val LOADING_MIN_MS = 600L
private val ThumbDiameter = 12.dp

@Composable
fun DesktopThinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    idleHeight: Dp = 5.dp,
    activeHeight: Dp = 9.dp,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color.White.copy(alpha = 0.22f),
    showThumbOnHover: Boolean = true,
) {
    val liteGpuMode = LocalReveraPalette.current.liteGpuMode
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }

    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    val latestEnabled by rememberUpdatedState(enabled)

    val expanded = enabled && (hovered || dragging)
    val barHeight by animateDpAsState(
        targetValue = if (expanded) activeHeight else idleHeight,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "desktopThinSliderHeight",
    )

    // Hold the sheen briefly so quick loading transitions morph smoothly instead of flashing.
    var shownLoading by remember { mutableStateOf(loading) }
    var sheenStartNs by remember { mutableLongStateOf(System.nanoTime()) }
    LaunchedEffect(loading) {
        if (loading) {
            sheenStartNs = System.nanoTime()
            shownLoading = true
        } else {
            val elapsedMs = (System.nanoTime() - sheenStartNs) / 1_000_000L
            val remaining = LOADING_MIN_MS - elapsedMs
            if (remaining > 0L) {
                delay(remaining)
            }
            shownLoading = false
        }
    }

    val fillFactor by animateFloatAsState(
        targetValue = if (shownLoading) 0f else 1f,
        animationSpec = tween(durationMillis = MORPH_MS, easing = FastOutSlowInEasing),
        label = "desktopThinSliderFill",
    )
    val thumbScale by animateFloatAsState(
        targetValue = if (expanded && showThumbOnHover && !shownLoading) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "desktopThinSliderThumb",
    )

    val clampedValue = value.coerceIn(0f, 1f)
    val touchHeight = maxOf(activeHeight + 14.dp, ThumbDiameter + 10.dp)
    val canvasHeight = maxOf(activeHeight + 6.dp, ThumbDiameter + 4.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(touchHeight)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(clampedValue, 0f..1f)
            }
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestEnabled || size.width <= 0) return@awaitEachGesture
                    dragging = true
                    down.consume()
                    latestOnChange((down.position.x / size.width.toFloat()).coerceIn(0f, 1f))

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!pointer.pressed) {
                                pointer.consume()
                                break
                            }
                            if (pointer.positionChanged()) {
                                latestOnChange((pointer.position.x / size.width.toFloat()).coerceIn(0f, 1f))
                                pointer.consume()
                            }
                        }
                    } finally {
                        dragging = false
                    }
                    latestOnFinished?.invoke()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(canvasHeight),
        ) {
            val trackPx = barHeight.toPx().coerceAtMost(size.height)
            val top = (size.height - trackPx) / 2f
            val radius = CornerRadius(trackPx / 2f)

            drawRoundRect(
                color = inactiveColor,
                topLeft = Offset(0f, top),
                size = Size(size.width, trackPx),
                cornerRadius = radius,
            )

            val filled = size.width * clampedValue * fillFactor
            if (filled > 0f) {
                val activeWidth = filled
                    .coerceAtLeast(trackPx * fillFactor)
                    .coerceAtMost(size.width)
                drawRoundRect(
                    color = if (enabled) activeColor else activeColor.copy(alpha = 0.45f),
                    topLeft = Offset(0f, top),
                    size = Size(activeWidth, trackPx),
                    cornerRadius = radius,
                )
            }

            if (thumbScale > 0.01f) {
                val thumbRadius = (ThumbDiameter.toPx() / 2f) * thumbScale
                val centerY = size.height / 2f
                val maxCenterX = (size.width - thumbRadius).coerceAtLeast(thumbRadius)
                val centerX = (size.width * clampedValue).coerceIn(thumbRadius, maxCenterX)
                drawCircle(
                    color = Color.Black.copy(alpha = 0.28f),
                    radius = thumbRadius + 1.dp.toPx(),
                    center = Offset(centerX, centerY + 1.dp.toPx()),
                )
                drawCircle(
                    color = Color.White,
                    radius = thumbRadius,
                    center = Offset(centerX, centerY),
                )
            }
        }

        AnimatedVisibility(
            visible = shownLoading,
            enter = fadeIn(tween(durationMillis = MORPH_MS, easing = FastOutSlowInEasing)) +
                scaleIn(
                    animationSpec = tween(durationMillis = MORPH_MS, easing = FastOutSlowInEasing),
                    initialScale = 0f,
                    transformOrigin = TransformOrigin(0f, 0.5f),
                ),
            exit = fadeOut(tween(durationMillis = MORPH_MS, easing = FastOutSlowInEasing)),
        ) {
            DesktopSliderLoadingSheen(
                height = barHeight,
                color = activeColor,
                liteGpuMode = liteGpuMode,
            )
        }
    }
}

@Composable
private fun DesktopSliderLoadingSheen(
    height: Dp,
    color: Color,
    liteGpuMode: Boolean,
) {
    val windowVisible = LocalDesktopWindowVisible.current
    val phase = if (liteGpuMode || !windowVisible) {
        null
    } else {
        rememberInfiniteTransition(label = "desktopSliderSheen").animateFloat(
            initialValue = -SHEEN_BAND_FRACTION,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_000, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "desktopSliderSheenPhase",
        )
    }

    Spacer(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .drawWithCache {
                val radius = CornerRadius(size.height / 2f)
                val band = size.width * SHEEN_BAND_FRACTION
                val clip = Path().apply {
                    addRoundRect(RoundRect(0f, 0f, size.width, size.height, radius))
                }
                val brush = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0f to Color.Transparent,
                        0.5f to color,
                        1f to Color.Transparent,
                    ),
                    startX = 0f,
                    endX = band.coerceAtLeast(1f),
                )
                onDrawBehind {
                    if (phase == null) {
                        drawRoundRect(
                            color = color.copy(alpha = color.alpha * 0.45f),
                            cornerRadius = radius,
                        )
                    } else {
                        val x = phase.value * size.width
                        clipPath(clip) {
                            translate(left = x) {
                                drawRect(
                                    brush = brush,
                                    topLeft = Offset.Zero,
                                    size = Size(band, size.height),
                                )
                            }
                        }
                    }
                }
            },
    )
}
