/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable

private val ImmersiveTooltipShape = RoundedCornerShape(8.dp)
private val TopCapsuleGlassTint = Color(0x46101016)
private val TopCapsuleLiteBg = Color(0x88101016)
private val TopChromeFrostFill = Color.White.copy(alpha = 0.07f)
private val TopChromeHairline = Color.White.copy(alpha = 0.12f)
private val LiveContextDotColor = Color(0xFFFF4D5E)

internal enum class ImmersiveRightView {
    LYRICS,
    QUEUE,
    DSP,
    DEVICES,
    NOW_PLAYING,
    CREDITS,
    STATS,
    FRIENDS,
    DEBUG,
}

@Composable
internal fun ImmersiveTopBar(
    isLive: Boolean,
    activeView: ImmersiveRightView?,
    liteGpu: Boolean,
    compact: Boolean,
    onToggleView: (ImmersiveRightView) -> Unit,
    onClose: () -> Unit,
) {
    val s = LocalReveraStrings.current
    val soundLabel = if (s.isRussian) "\u0417\u0432\u0443\u043A" else "Sound"

    val glassCircleSurface: Modifier = if (liteGpu) {
        Modifier
            .clip(CircleShape)
            .background(TopCapsuleLiteBg, CircleShape)
            .background(TopChromeFrostFill, CircleShape)
            .border(0.5.dp, TopChromeHairline, CircleShape)
    } else {
        Modifier
            .reveraLiquidGlass(
                shape = CircleShape,
                tint = TopCapsuleGlassTint,
                elevated = false,
                refraction = false,
                rim = false,
                useBackdrop = true,
                liteGpuMode = false,
            )
            .background(TopChromeFrostFill, CircleShape)
            .border(0.5.dp, TopChromeHairline, CircleShape)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(horizontal = if (compact) 16.dp else 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (isLive) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(TopChromeFrostFill, CircleShape)
                    .border(0.5.dp, TopChromeHairline, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(LiveContextDotColor),
                )
                Text(
                    text = "LIVE",
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        } else {
            Spacer(Modifier.size(1.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Focal glass surface #1 (R-10 cap: top-right switcher + floating drawer refract live mesh).
            Row(
                modifier = glassCircleSurface.padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ImmersiveCapsuleIcon(
                    icon = DesktopReveraIcons.Lyrics,
                    tooltip = s.t("player.lyrics"),
                    selected = activeView == ImmersiveRightView.LYRICS,
                    liteGpu = liteGpu,
                    onClick = { onToggleView(ImmersiveRightView.LYRICS) },
                )
                ImmersiveCapsuleIcon(
                    icon = DesktopReveraIcons.Queue,
                    tooltip = s.t("player.queue"),
                    selected = activeView == ImmersiveRightView.QUEUE,
                    liteGpu = liteGpu,
                    onClick = { onToggleView(ImmersiveRightView.QUEUE) },
                )
                ImmersiveCapsuleIcon(
                    icon = DesktopReveraIcons.Dsp,
                    tooltip = soundLabel,
                    selected = activeView == ImmersiveRightView.DSP,
                    liteGpu = liteGpu,
                    onClick = { onToggleView(ImmersiveRightView.DSP) },
                )
            }

            Box(
                modifier = glassCircleSurface.padding(4.dp),
                contentAlignment = Alignment.Center,
            ) {
                ImmersiveCapsuleIcon(
                    icon = DesktopReveraIcons.FullscreenExit,
                    tooltip = s.t("player.fullscreen_exit"),
                    selected = false,
                    liteGpu = liteGpu,
                    emphasizeRest = true,
                    onClick = onClose,
                )
            }
        }
    }
}

@Composable
private fun ImmersiveCapsuleIcon(
    icon: ImageVector,
    tooltip: String,
    selected: Boolean,
    liteGpu: Boolean,
    onClick: () -> Unit,
    emphasizeRest: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val bg by animateColorAsState(
        targetValue = when {
            selected -> Color.White.copy(alpha = 0.20f)
            hovered -> Color.White.copy(alpha = 0.11f)
            else -> Color.Transparent
        },
        animationSpec = if (liteGpu) snap() else tween(140, easing = ReveraEaseOut),
        label = "immersiveCapsuleBg",
    )
    val tint = when {
        selected || hovered -> Color.White
        emphasizeRest -> Color.White.copy(alpha = 0.90f)
        else -> Color.White.copy(alpha = 0.72f)
    }

    ImmersiveTooltip(text = tooltip) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(bg, CircleShape)
                .then(if (showFocus) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = tooltip
                    this.selected = selected
                }
                .reveraPressable(pressedScale = 0.94f, liteGpuMode = liteGpu, onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun ImmersiveGhostIconButton(
    icon: ImageVector,
    tooltip: String,
    active: Boolean,
    enabled: Boolean,
    liteGpu: Boolean,
    onClick: () -> Unit,
    iconSize: Dp = 18.dp,
    buttonSize: Dp = 36.dp,
    subtleCircle: Boolean = false,
    activeTint: Color? = null,
    showActiveDot: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> if (subtleCircle) Color.White.copy(alpha = 0.04f) else Color.Transparent
            active -> Color.White.copy(alpha = 0.18f)
            hovered -> Color.White.copy(alpha = 0.14f)
            subtleCircle -> Color.White.copy(alpha = 0.07f)
            else -> Color.Transparent
        },
        animationSpec = if (liteGpu) snap() else tween(140, easing = ReveraEaseOut),
        label = "immersiveActionBg",
    )
    val tint = when {
        !enabled -> Color.White.copy(alpha = 0.30f)
        active -> activeTint ?: Color.White
        hovered -> Color.White
        else -> Color.White.copy(alpha = 0.80f)
    }

    ImmersiveTooltip(text = tooltip) {
        Box(
            modifier = Modifier
                .size(buttonSize)
                .clip(CircleShape)
                .background(bg, CircleShape)
                .then(if (showFocus && enabled) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
                .hoverable(interaction, enabled = enabled)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = tooltip
                    selected = active
                }
                .reveraPressable(pressedScale = 0.94f, enabled = enabled, liteGpuMode = liteGpu, onClick = onClick)
                .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(iconSize),
            )
            if (showActiveDot && active && enabled) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 3.dp)
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(activeTint ?: palette.accent),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ImmersiveTooltip(text: String, content: @Composable () -> Unit) {
    val palette = LocalReveraPalette.current
    TooltipArea(
        tooltip = {
            Surface(
                color = Color(0xEB14141A),
                shape = ImmersiveTooltipShape,
                border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f)),
                shadowElevation = if (palette.liteGpuMode) 0.dp else 6.dp,
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        },
        delayMillis = 360,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 16.dp)),
        content = content,
    )
}
