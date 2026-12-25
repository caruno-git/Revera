/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.Cursor
import kotlin.math.abs

internal val FloatingPanelShape = RoundedCornerShape(22.dp)
internal val ClassicCardShape = RoundedCornerShape(10.dp)
private val ToastShape = RoundedCornerShape(14.dp)
private val HorizontalResizeCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR))

internal fun persistShellSetting(
    scope: CoroutineScope,
    services: DesktopAppServices,
    label: String,
    transform: (DesktopSettings) -> DesktopSettings,
) {
    scope.launch {
        try {
            services.settings.update(transform)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopShell", "Failed to save $label: ${e.message}", e)
        }
    }
}

@Composable
internal fun DesktopResizeHandle(
    enabled: Boolean,
    gutterWidth: Dp = 8.dp,
    subtle: Boolean = true,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onReset: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    if (!enabled) {
        Box(modifier = Modifier.width(gutterWidth).fillMaxHeight())
        return
    }

    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    val latestOnDragDeltaDp by rememberUpdatedState(onDragDeltaDp)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)
    val latestOnReset by rememberUpdatedState(onReset)
    val latestDensity by rememberUpdatedState(density.density)
    val lineColor = when {
        dragging -> palette.accent.copy(alpha = 0.85f)
        hovered -> Color.White.copy(alpha = 0.36f)
        subtle -> Color.Transparent
        else -> palette.separator
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(gutterWidth)
            .fillMaxHeight()
            .hoverable(interaction)
            .pointerHoverIcon(HorizontalResizeCursor)
            .pointerInput(Unit) {
                var lastTapMs = 0L
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var moved = false
                    var accumPx = 0f
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (moved) change.consume()
                                break
                            }
                            val dx = change.positionChange().x
                            accumPx += dx
                            if (!moved && abs(accumPx) >= 2f) {
                                moved = true
                                dragging = true
                            }
                            if (moved && dx != 0f) {
                                change.consume()
                                latestOnDragDeltaDp(dx / latestDensity)
                            }
                        }
                    } finally {
                        if (dragging) dragging = false
                    }
                    if (moved) {
                        lastTapMs = 0L
                        latestOnDragEnd()
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs <= viewConfiguration.doubleTapTimeoutMillis) {
                            lastTapMs = 0L
                            latestOnReset()
                        } else {
                            lastTapMs = now
                        }
                    }
                }
            },
    ) {
        Box(
            Modifier
                .width(if (hovered || dragging) 2.dp else 1.dp)
                .fillMaxHeight(if (hovered || dragging) 0.4f else 1f)
                .clip(CircleShape)
                .background(lineColor),
        )
    }
}

@Composable
internal fun ClassicRightPanelContainer(
    visible: Boolean,
    panel: DesktopRightPanel,
    panelWidthDp: Dp,
    cardBg: Color,
    cardBorder: Color,
    palette: DesktopUiPalette,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onResetWidth: () -> Unit,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    val railContent: @Composable () -> Unit = {
        Row(modifier = Modifier.fillMaxHeight()) {
            DesktopResizeHandle(
                enabled = true,
                gutterWidth = 8.dp,
                subtle = true,
                onDragDeltaDp = onDragDeltaDp,
                onDragEnd = onDragEnd,
                onReset = onResetWidth,
            )
            Box(
                modifier = Modifier
                    .width(panelWidthDp)
                    .fillMaxHeight()
                    .clip(ClassicCardShape)
                    .background(cardBg)
                    .border(1.dp, cardBorder, ClassicCardShape),
            ) {
                content(panel)
            }
        }
    }
    if (palette.liteGpuMode) {
        if (visible) railContent()
        return
    }
    AnimatedVisibility(
        visible = visible,
        enter = expandHorizontally(tween(200), expandFrom = Alignment.End) + fadeIn(tween(160)),
        exit = shrinkHorizontally(tween(170), shrinkTowards = Alignment.End) + fadeOut(tween(130)),
    ) { railContent() }
}

@Composable
internal fun ImmersiveRightPanelOverlay(
    visible: Boolean,
    panel: DesktopRightPanel,
    panelWidthDp: Dp,
    palette: DesktopUiPalette,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onResetWidth: () -> Unit,
    content: @Composable (DesktopRightPanel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val railContent: @Composable () -> Unit = {
        Row(modifier = Modifier.fillMaxHeight()) {
            DesktopResizeHandle(
                enabled = true,
                gutterWidth = 8.dp,
                subtle = true,
                onDragDeltaDp = onDragDeltaDp,
                onDragEnd = onDragEnd,
                onReset = onResetWidth,
            )
            Box(
                modifier = Modifier
                    .width(panelWidthDp)
                    .fillMaxHeight()
                    .reveraLiquidGlass(
                        shape = FloatingPanelShape,
                        elevated = true,
                        refraction = true,
                        rim = true,
                        liteGpuMode = palette.liteGpuMode,
                    ),
            ) {
                content(panel)
            }
        }
    }
    if (palette.liteGpuMode) {
        if (visible) Box(modifier = modifier) { railContent() }
        return
    }
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(tween(210)) { it / 2 } + fadeIn(tween(180)),
        exit = slideOutHorizontally(tween(170)) { it / 2 } + fadeOut(tween(140)),
        modifier = modifier,
    ) { railContent() }
}

@Composable
internal fun StatusToastBanner(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = ToastShape,
            elevated = true,
            refraction = true,
            rim = true,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        Modifier
            .clip(ToastShape)
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, ToastShape)
    }
    Row(
        modifier = modifier
            .widthIn(min = 200.dp, max = 420.dp)
            .then(surfaceModifier)
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(palette.accent))
        Text(
            text = message,
            color = palette.textPrimary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        ShellCloseIconButton(label = strings.t("panel.close"), onClick = onDismiss)
    }
}

@Composable
private fun ShellCloseIconButton(label: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (hovered) Color.White.copy(alpha = 0.12f) else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, palette.accent, CircleShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(
            DesktopReveraIcons.Close,
            null,
            tint = if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(15.dp),
        )
    }
}
