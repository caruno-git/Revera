/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.delay

private const val SHEEN_BAND_FRACTION = 0.34f
private const val MORPH_MS = 220
private const val LOADING_MIN_MS = 600L
private const val DISABLED_ALPHA = 0.42f
private const val KEYBOARD_STEP = 0.05f
private const val KEY_REPEAT_ACCUM_NS = 250_000_000L
private val ThumbDiameter = 12.dp

@Composable
fun DesktopThinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    onValueChangeCancelled: (() -> Unit)? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    idleHeight: Dp = 4.dp,
    activeHeight: Dp = 6.dp,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color.White.copy(alpha = 0.20f),
    showThumbOnHover: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val liteGpuMode = palette.liteGpuMode
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val clampedValue = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    val latestValue by rememberUpdatedState(clampedValue)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    val latestOnCancelled by rememberUpdatedState(onValueChangeCancelled)
    val latestEnabled by rememberUpdatedState(enabled)
    var lastKeySeekNs by remember { mutableLongStateOf(0L) }
    var lastKeySeekValue by remember { mutableFloatStateOf(clampedValue) }

    val expanded = enabled && (hovered || dragging || showFocus)
    val barHeight by animateDpAsState(
        targetValue = if (expanded) activeHeight else idleHeight,
        animationSpec = if (liteGpuMode) snap() else tween(durationMillis = 140, easing = ReveraEaseOut),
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
        animationSpec = if (liteGpuMode) snap() else tween(durationMillis = MORPH_MS, easing = ReveraEaseOut),
        label = "desktopThinSliderFill",
    )
    val thumbScale by animateFloatAsState(
        targetValue = if (expanded && showThumbOnHover && !shownLoading) 1f else 0f,
        animationSpec = if (liteGpuMode) snap() else tween(durationMillis = 130, easing = ReveraEaseOut),
        label = "desktopThinSliderThumb",
    )

    val touchHeight = maxOf(activeHeight + 22.dp, 28.dp)
    val canvasHeight = maxOf(activeHeight + 10.dp, ThumbDiameter + 8.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(touchHeight)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(clampedValue, 0f..1f)
                if (enabled) {
                    setProgress { target ->
                        val next = if (target.isFinite()) target.coerceIn(0f, 1f) else 0f
                        latestOnChange(next)
                        latestOnFinished?.invoke()
                        true
                    }
                }
            }
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .onFocusChanged { focused = it.isFocused }
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (!latestEnabled || event.type != KeyEventType.KeyDown) {
                    return@onKeyEvent false
                }
                val nowNs = System.nanoTime()
                val base = if ((nowNs - lastKeySeekNs) < KEY_REPEAT_ACCUM_NS) lastKeySeekValue else latestValue
                val next = when (event.key) {
                    Key.DirectionLeft -> (base - KEYBOARD_STEP).coerceIn(0f, 1f)
                    Key.DirectionRight -> (base + KEYBOARD_STEP).coerceIn(0f, 1f)
                    Key.MoveHome -> 0f
                    Key.MoveEnd -> 1f
                    else -> return@onKeyEvent false
                }
                lastKeySeekNs = nowNs
                lastKeySeekValue = next
                latestOnChange(next)
                latestOnFinished?.invoke()
                true
            }
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestEnabled || size.width <= 0) return@awaitEachGesture
                    if (currentEvent.buttons.isSecondaryPressed || currentEvent.buttons.isTertiaryPressed) {
                        return@awaitEachGesture
                    }
                    dragging = true
                    down.consume()
                    var lastEmitted = (down.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    latestOnChange(lastEmitted)

                    var finishedNormally = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            val next = (pointer.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            if (!pointer.pressed) {
                                if (next != lastEmitted) {
                                    lastEmitted = next
                                    latestOnChange(next)
                                }
                                pointer.consume()
                                finishedNormally = true
                                break
                            }
                            if (pointer.positionChanged()) {
                                if (next != lastEmitted) {
                                    lastEmitted = next
                                    latestOnChange(next)
                                }
                                pointer.consume()
                            }
                        }
                    } finally {
                        dragging = false
                        if (!finishedNormally) {
                            latestOnCancelled?.invoke()
                        }
                    }
                    if (finishedNormally) {
                        latestOnFinished?.invoke()
                    }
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
            val resolvedInactive = if (enabled) {
                inactiveColor
            } else {
                inactiveColor.copy(alpha = inactiveColor.alpha * DISABLED_ALPHA)
            }

            drawRoundRect(
                color = resolvedInactive,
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
                    color = if (enabled) activeColor else activeColor.copy(alpha = DISABLED_ALPHA),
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
                val thumbCenter = Offset(centerX, centerY)
                // Crisp dark contact rim keeps the white thumb legible against bright active fills.
                drawCircle(
                    color = Color.Black.copy(alpha = 0.42f),
                    radius = thumbRadius + 0.75.dp.toPx(),
                    center = thumbCenter,
                )
                drawCircle(
                    color = Color.White,
                    radius = thumbRadius,
                    center = thumbCenter,
                )
                if (showFocus) {
                    drawCircle(
                        color = palette.accent,
                        radius = thumbRadius + 2.5.dp.toPx(),
                        center = thumbCenter,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            } else if (showFocus) {
                val pad = 2.5.dp.toPx()
                drawRoundRect(
                    color = palette.accent,
                    topLeft = Offset(0f, top - pad),
                    size = Size(size.width, trackPx + pad * 2f),
                    cornerRadius = CornerRadius((trackPx + pad * 2f) / 2f),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }

        AnimatedVisibility(
            visible = shownLoading,
            enter = if (liteGpuMode) {
                EnterTransition.None
            } else {
                fadeIn(tween(durationMillis = MORPH_MS, easing = ReveraEaseOut)) +
                    scaleIn(
                        animationSpec = tween(durationMillis = MORPH_MS, easing = ReveraEaseOut),
                        initialScale = 0f,
                        transformOrigin = TransformOrigin(0f, 0.5f),
                    )
            },
            exit = if (liteGpuMode) {
                ExitTransition.None
            } else {
                fadeOut(tween(durationMillis = 150, easing = ReveraStandardEasing))
            },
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
    val windowFocused = LocalDesktopWindowFocused.current
    val phase = if (liteGpuMode || !windowVisible || !windowFocused) {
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
