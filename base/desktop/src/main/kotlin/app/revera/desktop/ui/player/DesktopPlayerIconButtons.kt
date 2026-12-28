/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private const val TOOLTIP_DELAY_MS = 350
private val IconButtonShape = RoundedCornerShape(8.dp)

@Composable
internal fun DesktopIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    showActiveDot: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 34.dp,
    iconSize: Dp = 20.dp,
    tint: Color? = null,
    activeTint: Color? = null,
    glassSurface: Boolean = false,
    label: String? = null,
    activeFill: Boolean? = null,
    forceActiveDot: Boolean = false,
) {
    DesktopIconButtonFrame(
        tooltipLabel = contentDescription,
        onClick = onClick,
        modifier = modifier,
        active = active,
        showActiveDot = showActiveDot,
        enabled = enabled,
        size = size,
        tint = tint,
        activeTint = activeTint,
        glassSurface = glassSurface,
        label = label,
        activeFill = activeFill,
        forceActiveDot = forceActiveDot,
    ) { resolvedTint ->
        Icon(icon, contentDescription = null, tint = resolvedTint, modifier = Modifier.size(iconSize))
    }
}

@Composable
internal fun DesktopChromeIconButton(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showLabel: Boolean = true,
    active: Boolean = false,
    showActiveDot: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 32.dp,
    iconSize: Dp = 18.dp,
    tint: Color? = null,
    activeTint: Color? = null,
    glassSurface: Boolean = false,
    activeFill: Boolean? = null,
) {
    DesktopIconButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        active = active,
        showActiveDot = showActiveDot,
        enabled = enabled,
        size = size,
        iconSize = iconSize,
        tint = tint,
        activeTint = activeTint,
        glassSurface = glassSurface,
        label = if (showLabel) label else null,
        activeFill = activeFill,
    )
}

@Composable
internal fun <T> DesktopSwapIconButton(
    targetState: T,
    iconFor: (T) -> ImageVector,
    contentDescriptionFor: (T) -> String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    showActiveDot: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 34.dp,
    iconSize: Dp = 20.dp,
    tint: Color? = null,
    activeTint: Color? = null,
    glassSurface: Boolean = false,
    liteGpuMode: Boolean? = null,
    label: String? = null,
    activeFill: Boolean? = null,
    forceActiveDot: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val effectiveLite = liteGpuMode ?: palette.liteGpuMode
    val currentDescription = contentDescriptionFor(targetState)
    DesktopIconButtonFrame(
        tooltipLabel = currentDescription,
        onClick = onClick,
        modifier = modifier,
        active = active,
        showActiveDot = showActiveDot,
        enabled = enabled,
        size = size,
        tint = tint,
        activeTint = activeTint,
        glassSurface = glassSurface,
        liteGpuOverride = effectiveLite,
        label = label,
        activeFill = activeFill,
        forceActiveDot = forceActiveDot,
    ) { resolvedTint ->
        ReveraGlyphSwap(targetState = targetState, liteGpuMode = effectiveLite) { current ->
            Icon(iconFor(current), contentDescription = null, tint = resolvedTint, modifier = Modifier.size(iconSize))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DesktopIconButtonFrame(
    tooltipLabel: String,
    onClick: () -> Unit,
    modifier: Modifier,
    active: Boolean,
    showActiveDot: Boolean,
    enabled: Boolean,
    size: Dp,
    tint: Color?,
    activeTint: Color?,
    glassSurface: Boolean,
    liteGpuOverride: Boolean? = null,
    label: String? = null,
    activeFill: Boolean? = null,
    forceActiveDot: Boolean = false,
    glyph: @Composable (Color) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val effectiveLite = liteGpuOverride ?: palette.liteGpuMode
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val cleanLabel = label?.trim().takeIf { !it.isNullOrEmpty() }
    val hasLabel = cleanLabel != null
    val showTooltip = tooltipLabel.isNotBlank() && tooltipLabel != cleanLabel
    val dotColor = activeTint ?: palette.accent
    val resolvedActiveTint = if (showActiveDot && activeTint == null) {
        palette.textPrimary
    } else {
        activeTint ?: palette.accent
    }
    val resolvedTint = when {
        !enabled -> palette.textMuted.copy(alpha = 0.42f)
        active -> resolvedActiveTint
        hovered -> palette.textPrimary
        else -> tint ?: palette.textSecondary
    }
    val labelColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.55f)
        active -> resolvedActiveTint
        hovered -> palette.textPrimary
        else -> tint ?: palette.textSecondary
    }
    val showNeutralActiveFill = activeFill ?: (!showActiveDot && activeTint == null)
    val bgColor = if (glassSurface) {
        when {
            !enabled -> Color.White.copy(alpha = 0.04f)
            active -> Color.White.copy(alpha = 0.16f)
            hovered -> Color.White.copy(alpha = 0.12f)
            else -> Color.White.copy(alpha = 0.08f)
        }
    } else {
        when {
            !enabled -> Color.Transparent
            active && showNeutralActiveFill && hovered -> Color.White.copy(alpha = 0.14f)
            active && showNeutralActiveFill -> Color.White.copy(alpha = 0.10f)
            hovered -> Color.White.copy(alpha = 0.07f)
            else -> Color.Transparent
        }
    }
    val renderDot = ((showActiveDot && active) || forceActiveDot) && enabled

    val buttonContent: @Composable (Modifier) -> Unit = { targetModifier ->
        val boundsModifier = if (hasLabel) targetModifier.height(size) else targetModifier.size(size)
        Box(
            modifier = boundsModifier
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    if (tooltipLabel.isNotBlank()) {
                        this.contentDescription = tooltipLabel
                    }
                    if (active) {
                        this.selected = true
                    }
                }
                .reveraPressable(pressedScale = 0.94f, enabled = enabled, liteGpuMode = effectiveLite, onClick = onClick)
                .clip(IconButtonShape)
                .background(bgColor)
                .then(if (showFocus && enabled) Modifier.border(2.dp, palette.accent, IconButtonShape) else Modifier)
                .hoverable(interactionSource = interactionSource, enabled = enabled)
                .let { if (enabled) it.pointerHoverIcon(PointerIcon.Hand) else it },
            contentAlignment = Alignment.Center,
        ) {
            if (cleanLabel != null) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    glyph(resolvedTint)
                    Text(
                        text = cleanLabel,
                        color = labelColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                glyph(resolvedTint)
            }
            if (renderDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 2.dp)
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
        }
    }

    if (showTooltip) {
        TooltipArea(
            tooltip = { DesktopTooltipCard(text = tooltipLabel) },
            modifier = modifier,
            delayMillis = TOOLTIP_DELAY_MS,
            tooltipPlacement = TooltipPlacement.ComponentRect(
                anchor = Alignment.TopCenter,
                alignment = Alignment.TopCenter,
                offset = DpOffset(0.dp, (-6).dp),
            ),
            content = { buttonContent(Modifier) },
        )
    } else {
        buttonContent(modifier)
    }
}

@Composable
private fun DesktopTooltipCard(text: String) {
    val palette = LocalReveraPalette.current
    Surface(
        color = palette.surfaceRaised,
        shape = IconButtonShape,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
        shadowElevation = if (palette.liteGpuMode) 0.dp else 4.dp,
    ) {
        Text(
            text = text,
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 280.dp).padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}
