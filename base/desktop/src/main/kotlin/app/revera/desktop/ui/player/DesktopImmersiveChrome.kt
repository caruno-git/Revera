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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable

private val ImmersiveTooltipShape = RoundedCornerShape(6.dp)

internal enum class ImmersiveRightView {
    LYRICS,
    QUEUE,
    DSP,
    CREDITS,
}

@Composable
internal fun ImmersiveTopBar(
    activeView: ImmersiveRightView,
    liteGpu: Boolean,
    onSelectView: (ImmersiveRightView) -> Unit,
    onClose: () -> Unit,
) {
    val s = LocalReveraStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.28f))
                .border(1.dp, Color.White.copy(alpha = 0.10f), CircleShape)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ImmersiveModeIcon(
                icon = Icons.Rounded.Lyrics,
                tooltip = s.t("player.lyrics"),
                selected = activeView == ImmersiveRightView.LYRICS,
                liteGpu = liteGpu,
                onClick = { onSelectView(ImmersiveRightView.LYRICS) },
            )
            ImmersiveModeIcon(
                icon = DesktopReveraIcons.Queue,
                tooltip = s.t("player.queue"),
                selected = activeView == ImmersiveRightView.QUEUE,
                liteGpu = liteGpu,
                onClick = { onSelectView(ImmersiveRightView.QUEUE) },
            )
            ImmersiveModeIcon(
                icon = Icons.Rounded.Tune,
                tooltip = s.t("player.dsp"),
                selected = activeView == ImmersiveRightView.DSP,
                liteGpu = liteGpu,
                onClick = { onSelectView(ImmersiveRightView.DSP) },
            )
            ImmersiveModeIcon(
                icon = DesktopReveraIcons.Info,
                tooltip = s.t("now_playing.credits"),
                selected = activeView == ImmersiveRightView.CREDITS,
                liteGpu = liteGpu,
                onClick = { onSelectView(ImmersiveRightView.CREDITS) },
            )
        }

        Spacer(Modifier.width(10.dp))

        ImmersiveTooltip(text = s.t("player.fullscreen_exit")) {
            val closeInteraction = remember { MutableInteractionSource() }
            val closeHovered by closeInteraction.collectIsHoveredAsState()
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = if (closeHovered) 0.48f else 0.28f))
                    .border(1.dp, Color.White.copy(alpha = if (closeHovered) 0.22f else 0.10f), CircleShape)
                    .hoverable(closeInteraction)
                    .reveraPressable(pressedScale = 0.92f, liteGpuMode = liteGpu, onClick = onClose)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DesktopReveraIcons.FullscreenExit,
                    contentDescription = s.t("player.fullscreen_exit"),
                    tint = Color.White.copy(alpha = if (closeHovered) 1f else 0.88f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ImmersiveModeIcon(
    icon: ImageVector,
    tooltip: String,
    selected: Boolean,
    liteGpu: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        targetValue = when {
            selected -> Color.White.copy(alpha = 0.20f)
            hovered -> Color.White.copy(alpha = 0.10f)
            else -> Color.Transparent
        },
        animationSpec = if (liteGpu) snap() else tween(140),
        label = "immersiveModeBg",
    )
    ImmersiveTooltip(text = tooltip) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(bg)
                .hoverable(interaction)
                .reveraPressable(pressedScale = 0.92f, liteGpuMode = liteGpu, onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = tooltip,
                tint = if (selected || hovered) Color.White else Color.White.copy(alpha = 0.64f),
                modifier = Modifier.size(17.dp),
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
    iconSize: Dp = 20.dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint = when {
        !enabled -> Color.White.copy(alpha = 0.30f)
        active -> palette.accent
        hovered -> Color.White
        else -> Color.White.copy(alpha = 0.76f)
    }
    ImmersiveTooltip(text = tooltip) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (hovered && enabled) Color.White.copy(alpha = 0.12f) else Color.Transparent)
                .hoverable(interaction)
                .reveraPressable(pressedScale = 0.90f, enabled = enabled, liteGpuMode = liteGpu, onClick = onClick)
                .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = tooltip, tint = tint, modifier = Modifier.size(iconSize))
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
                color = Color(0xE816161C),
                shape = ImmersiveTooltipShape,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                shadowElevation = 6.dp,
            ) {
                Text(
                    text = text,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        },
        delayMillis = 380,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 16.dp)),
        content = content,
    )
}
