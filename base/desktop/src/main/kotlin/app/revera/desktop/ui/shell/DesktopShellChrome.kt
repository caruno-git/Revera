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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.Cursor
import kotlin.math.abs

internal val FloatingPanelShape = RoundedCornerShape(16.dp)
private val ToastShape = RoundedCornerShape(22.dp)
private val ToastDarkSurface = Color(0xF017171E)
private val ToastAmoledSurface = Color(0xF2121217)
private val ToastDefaultBorder = Color.White.copy(alpha = 0.13f)
private val HorizontalResizeCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR))

private enum class StatusToastTone {
    SUCCESS,
    NEUTRAL,
    ERROR,
}

private fun resolveStatusToastTone(message: String): StatusToastTone {
    val lower = message.lowercase()
    return when {
        lower.contains("could not") ||
            lower.contains("failed") ||
            lower.contains("unavailable") ||
            lower.contains("error") ||
            lower.contains("\u043D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C") ||
            lower.contains("\u043E\u0448\u0438\u0431\u043A") ||
            lower.contains("\u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F") -> StatusToastTone.ERROR
        lower.contains("removed") ||
            lower.contains("unfollowed") ||
            lower.contains("deleted") ||
            lower.contains("unpinned") ||
            lower.contains("\u0443\u0434\u0430\u043B\u0435\u043D") ||
            lower.contains("\u043E\u0442\u043F\u0438\u0441\u0430\u043B") ||
            lower.contains("\u043E\u0442\u043C\u0435\u043D\u0435\u043D") -> StatusToastTone.NEUTRAL
        else -> StatusToastTone.SUCCESS
    }
}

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
    restingLineColor: Color = Color.Transparent,
    lineAlignment: Alignment = Alignment.Center,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val idleLineColor = when {
        restingLineColor != Color.Transparent -> restingLineColor
        subtle -> Color.Transparent
        else -> palette.separator
    }
    if (!enabled) {
        Box(
            contentAlignment = lineAlignment,
            modifier = modifier.width(gutterWidth).fillMaxHeight(),
        ) {
            if (idleLineColor != Color.Transparent) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(idleLineColor))
            }
        }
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
        else -> idleLineColor
    }

    Box(
        contentAlignment = lineAlignment,
        modifier = modifier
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
        if (idleLineColor != Color.Transparent && (hovered || dragging)) {
            Box(Modifier.width(1.dp).fillMaxHeight().background(idleLineColor))
        }
        Box(
            Modifier
                .width(if (hovered || dragging) 2.dp else 1.dp)
                .fillMaxHeight(if (hovered || dragging) 0.4f else 1f)
                .then(if (hovered || dragging) Modifier.clip(CircleShape) else Modifier)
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
    hairlineColor: Color,
    palette: DesktopUiPalette,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onResetWidth: () -> Unit,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    val railContent: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .width(panelWidthDp)
                .fillMaxHeight()
                .background(cardBg),
        ) {
            content(panel)
            DesktopResizeHandle(
                enabled = true,
                gutterWidth = 6.dp,
                subtle = false,
                restingLineColor = hairlineColor,
                lineAlignment = Alignment.CenterStart,
                onDragDeltaDp = onDragDeltaDp,
                onDragEnd = onDragEnd,
                onReset = onResetWidth,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
    }
    if (palette.liteGpuMode) {
        if (visible) railContent()
        return
    }
    AnimatedVisibility(
        visible = visible,
        enter = expandHorizontally(tween(200, easing = ReveraEaseOut), expandFrom = Alignment.End) +
            fadeIn(tween(160, easing = ReveraEaseOut)),
        exit = shrinkHorizontally(tween(170, easing = ReveraStandardEasing), shrinkTowards = Alignment.End) +
            fadeOut(tween(130, easing = ReveraStandardEasing)),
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
                gutterWidth = 12.dp,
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
        enter = slideInHorizontally(tween(210, easing = ReveraEaseOut)) { it / 2 } +
            fadeIn(tween(180, easing = ReveraEaseOut)),
        exit = slideOutHorizontally(tween(170, easing = ReveraStandardEasing)) { it / 2 } +
            fadeOut(tween(140, easing = ReveraStandardEasing)),
        modifier = modifier,
    ) { railContent() }
}

@Composable
internal fun StatusToastBanner(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val tone = remember(message) { resolveStatusToastTone(message) }
    val surfaceColor = when {
        palette.isAmoled -> ToastAmoledSurface
        palette.isImmersive -> ToastDarkSurface
        else -> palette.surfaceRaised.copy(alpha = 0.96f)
    }
    val borderColor = when (tone) {
        StatusToastTone.ERROR -> palette.destructive.copy(alpha = 0.34f)
        StatusToastTone.NEUTRAL -> ToastDefaultBorder
        StatusToastTone.SUCCESS -> ToastDefaultBorder
    }
    val statusIcon = when (tone) {
        StatusToastTone.ERROR -> Icons.Rounded.ErrorOutline
        StatusToastTone.NEUTRAL -> Icons.Rounded.Info
        StatusToastTone.SUCCESS -> Icons.Rounded.CheckCircle
    }
    val iconTint = when (tone) {
        StatusToastTone.ERROR -> palette.destructive
        StatusToastTone.NEUTRAL -> palette.textSecondary
        StatusToastTone.SUCCESS -> palette.accent
    }
    Surface(
        color = surfaceColor,
        shape = ToastShape,
        border = BorderStroke(0.75.dp, borderColor),
        shadowElevation = if (palette.liteGpuMode || palette.isAmoled) 0.dp else 10.dp,
        modifier = modifier
            .widthIn(min = 160.dp, max = 440.dp)
            .clip(ToastShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = message,
                color = palette.textPrimary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            ShellCloseIconButton(label = strings.t("panel.close"), onClick = onDismiss)
        }
    }
}

@Composable
private fun ShellCloseIconButton(label: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (hovered) Color.White.copy(alpha = 0.12f) else Color.Transparent)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(
            DesktopReveraIcons.Close,
            null,
            tint = if (hovered) palette.textPrimary else palette.textMuted,
            modifier = Modifier.size(14.dp),
        )
    }
}
