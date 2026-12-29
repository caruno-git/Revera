/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopKeyboardNavActive
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

internal val SidePanelRowShape = RoundedCornerShape(10.dp)
internal val SidePanelButtonShape = RoundedCornerShape(8.dp)
internal val SidePanelArtworkCorner = 8.dp

private const val SIDE_PANEL_TOOLTIP_DELAY_MS = 350

internal fun sidePanelHairlineColor(palette: DesktopUiPalette): Color =
    if (palette.isImmersive) palette.glassEdge else palette.separator

internal fun sidePanelHoverFill(): Color = Color.White.copy(alpha = 0.06f)

internal fun sidePanelPressedFill(): Color = Color.White.copy(alpha = 0.10f)

internal fun sidePanelTonalFill(palette: DesktopUiPalette): Color =
    if (palette.isImmersive) Color.White.copy(alpha = 0.06f) else palette.surface

internal fun sidePanelTonalHoverFill(palette: DesktopUiPalette): Color =
    if (palette.isImmersive) Color.White.copy(alpha = 0.12f) else palette.surfaceHover

internal fun Modifier.sidePanelFocusRing(focused: Boolean, shape: Shape, accentColor: Color): Modifier = composed {
    if (focused && LocalDesktopKeyboardNavActive.current) border(2.dp, accentColor, shape) else this
}

@Composable
internal fun SidePanelHairline(modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    HorizontalDivider(
        modifier = modifier.fillMaxWidth(),
        thickness = 1.dp,
        color = sidePanelHairlineColor(palette),
    )
}

@Composable
internal fun SidePanelHeader(
    title: String,
    subtitle: String? = null,
    showCloseButton: Boolean = false,
    onClose: () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = palette.textMuted,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontFeatureSettings = DesktopTabularNumsFeature,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            actions()
            if (showCloseButton) {
                SidePanelIconButton(
                    icon = DesktopReveraIcons.Close,
                    contentDescription = s.t("panel.close"),
                    onClick = onClose,
                    size = 34.dp,
                    iconSize = 18.dp,
                )
            }
        }
        SidePanelHairline()
    }
}

@Composable
internal fun SidePanelSectionHeader(
    label: String,
    trailing: String? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                color = palette.textMuted,
                style = TextStyle(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun SidePanelActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val baseFill = if (palette.isImmersive) Color.White.copy(alpha = 0.08f) else palette.surfaceRaised
    val bgColor = when {
        !enabled -> baseFill.copy(alpha = baseFill.alpha * 0.55f)
        pressed -> sidePanelPressedFill()
        hovered || showFocus -> sidePanelTonalHoverFill(palette)
        else -> baseFill
    }
    val fgColor = if (enabled) palette.textPrimary else palette.textMuted.copy(alpha = 0.5f)

    Row(
        modifier = modifier
            .height(34.dp)
            .clip(SidePanelButtonShape)
            .background(bgColor)
            .sidePanelFocusRing(focused, SidePanelButtonShape, palette.accent)
            .hoverable(interactionSource, enabled = enabled)
            .let { if (enabled) it.pointerHoverIcon(PointerIcon.Hand) else it }
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(15.dp),
            )
        }
        Text(
            text = label,
            color = fgColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SidePanelGhostTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bgColor = when {
        !enabled -> Color.Transparent
        pressed -> sidePanelPressedFill()
        hovered || showFocus -> sidePanelHoverFill()
        else -> Color.Transparent
    }
    val fgColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.42f)
        hovered || showFocus -> palette.textPrimary
        else -> palette.textSecondary
    }

    Box(
        modifier = modifier
            .height(32.dp)
            .clip(SidePanelButtonShape)
            .background(bgColor)
            .sidePanelFocusRing(focused, SidePanelButtonShape, palette.accent)
            .hoverable(interactionSource, enabled = enabled)
            .let { if (enabled) it.pointerHoverIcon(PointerIcon.Hand) else it }
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fgColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SidePanelIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 32.dp,
    iconSize: Dp = 17.dp,
    tint: Color? = null,
    hoverTint: Color? = null,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val resolvedTint = when {
        !enabled -> palette.textMuted.copy(alpha = 0.36f)
        hovered || showFocus -> hoverTint ?: palette.textPrimary
        else -> tint ?: palette.textSecondary
    }
    val bgColor = when {
        !enabled -> Color.Transparent
        pressed -> sidePanelPressedFill()
        hovered || showFocus -> sidePanelHoverFill()
        else -> Color.Transparent
    }

    val buttonContent: @Composable (Modifier) -> Unit = { targetMod ->
        Box(
            modifier = targetMod
                .size(size)
                .clip(SidePanelButtonShape)
                .background(bgColor)
                .sidePanelFocusRing(focused, SidePanelButtonShape, palette.accent)
                .semantics { this.contentDescription = contentDescription }
                .hoverable(interactionSource, enabled = enabled)
                .let { if (enabled) it.pointerHoverIcon(PointerIcon.Hand) else it }
                .onFocusChanged { focused = it.isFocused }
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = resolvedTint,
                modifier = Modifier.size(iconSize),
            )
        }
    }

    if (contentDescription.isNotBlank()) {
        TooltipArea(
            tooltip = { SidePanelTooltip(contentDescription) },
            modifier = modifier,
            delayMillis = SIDE_PANEL_TOOLTIP_DELAY_MS,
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
private fun SidePanelTooltip(text: String) {
    val palette = LocalReveraPalette.current
    Surface(
        color = palette.surfaceRaised,
        shape = SidePanelButtonShape,
        border = BorderStroke(0.5.dp, sidePanelHairlineColor(palette)),
        shadowElevation = if (palette.liteGpuMode) 0.dp else 4.dp,
    ) {
        Text(
            text = text,
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = 240.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
internal fun SidePanelInlineErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SidePanelButtonShape)
            .background(palette.destructive.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = palette.destructive,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = message,
            color = palette.textPrimary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f),
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            SidePanelGhostTextButton(label = actionLabel, onClick = onAction)
        }
    }
}

@Composable
internal fun SidePanelEmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    loading: Boolean = false,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = modifier.padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = palette.accent,
                strokeWidth = 2.dp,
                trackColor = sidePanelHairlineColor(palette),
                gapSize = 0.dp,
            )
            Spacer(Modifier.height(12.dp))
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(12.dp))
        }
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = body,
            color = palette.textMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(14.dp))
            SidePanelActionButton(
                label = actionLabel,
                leadingIcon = actionIcon,
                enabled = actionEnabled,
                onClick = onAction,
            )
        }
    }
}
