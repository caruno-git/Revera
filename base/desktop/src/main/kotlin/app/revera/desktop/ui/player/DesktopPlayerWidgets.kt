/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlin.math.roundToInt

private val LiveBadgeRed = Color(0xFFFF4557)
private const val TOOLTIP_DELAY_MS = 350

internal fun copyPlayerTextToClipboard(text: String): Boolean {
    if (text.isEmpty()) return false
    return try {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        true
    } catch (_: Exception) {
        false
    }
}

internal fun desktopScrollbarStyle(palette: DesktopUiPalette): ScrollbarStyle = ScrollbarStyle(
    minimalHeight = 28.dp,
    thickness = 6.dp,
    shape = RoundedCornerShape(3.dp),
    hoverDurationMillis = 250,
    unhoverColor = palette.textMuted.copy(alpha = 0.35f),
    hoverColor = palette.textSecondary.copy(alpha = 0.65f),
)

@Composable
internal fun DesktopTrackArtwork(
    coverUrl: String?,
    localPath: String?,
    services: DesktopAppServices,
    size: Dp,
    cornerRadius: Dp,
    contentDescription: String,
    modifier: Modifier = Modifier,
    shadowElevation: Dp = 0.dp,
    borderColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val bitmap = rememberDesktopArtwork(coverUrl = coverUrl, localPath = localPath, services = services)
    val shape = RoundedCornerShape(cornerRadius)
    val strokeColor = borderColor ?: if (palette.isImmersive) palette.glassEdge else palette.border.copy(alpha = 0.6f)
    val baseModifier = modifier
        .size(size)
        .let { m -> if (onClick != null) m.reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick).pointerHoverIcon(PointerIcon.Hand) else m }
        .let { m -> if (shadowElevation > 0.dp) m.shadow(shadowElevation, shape, clip = false) else m }
        .clip(shape)
        .background(palette.surfaceRaised)
        .border(1.dp, strokeColor, shape)

    Box(modifier = baseModifier, contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap = bitmap, contentDescription = contentDescription, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(DesktopReveraIcons.ReveraLogo, contentDescription, tint = palette.textMuted, modifier = Modifier.size((size * 0.42f).coerceIn(18.dp, 64.dp)))
        }
    }
}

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
    glyph: @Composable (Color) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val effectiveLite = liteGpuOverride ?: palette.liteGpuMode
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val cleanLabel = label?.trim().takeIf { !it.isNullOrEmpty() }
    val hasLabel = cleanLabel != null
    val showTooltip = tooltipLabel.isNotBlank() && tooltipLabel != cleanLabel
    val resolvedActiveTint = activeTint ?: palette.accent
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
    val shape = if (glassSurface && !hasLabel) CircleShape else RoundedCornerShape(8.dp)
    val surfaceModifier = if (glassSurface) {
        val bgColor = when {
            !enabled -> Color.White.copy(alpha = 0.04f)
            active -> resolvedActiveTint.copy(alpha = 0.24f)
            hovered -> Color.White.copy(alpha = 0.16f)
            else -> Color.White.copy(alpha = 0.10f)
        }
        Modifier.clip(shape).background(bgColor)
    } else {
        val bgColor = when {
            !enabled -> Color.Transparent
            active && !showActiveDot -> resolvedActiveTint.copy(alpha = 0.14f)
            hovered -> palette.surfaceHover
            else -> Color.Transparent
        }
        Modifier.clip(shape).background(bgColor)
    }

    val buttonContent: @Composable (Modifier) -> Unit = { targetModifier ->
        val boundsModifier = if (hasLabel) targetModifier.height(size) else targetModifier.size(size)
        Box(
            modifier = boundsModifier
                .semantics {
                    if (tooltipLabel.isNotBlank()) {
                        this.contentDescription = tooltipLabel
                    }
                }
                .reveraPressable(pressedScale = 0.92f, enabled = enabled, liteGpuMode = effectiveLite, onClick = onClick)
                .then(surfaceModifier)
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
            if (showActiveDot && active && enabled) {
                Box(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp).size(4.dp).clip(CircleShape).background(resolvedActiveTint))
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
    val shape = RoundedCornerShape(8.dp)
    Surface(
        color = palette.surfaceRaised,
        shape = shape,
        border = BorderStroke(1.dp, palette.border),
        shadowElevation = if (palette.liteGpuMode) 0.dp else 6.dp,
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

@Composable
internal fun DesktopQualityBadge(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isLive: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(6.dp)
    val isLossless = !isLive && isLosslessQualityLabel(label)
    val textColor = when {
        isLive -> LiveBadgeRed
        active -> palette.accent
        isLossless -> palette.textPrimary
        else -> palette.textSecondary
    }
    val bg = when {
        isLive -> LiveBadgeRed.copy(alpha = if (hovered) 0.24f else 0.16f)
        active -> palette.accent.copy(alpha = 0.16f)
        hovered -> palette.surfaceHover
        else -> Color.White.copy(alpha = 0.08f)
    }
    val borderColor = when {
        isLive -> LiveBadgeRed.copy(alpha = 0.55f)
        active -> palette.accent.copy(alpha = 0.65f)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val surfaceMod = Modifier.clip(shape).background(bg).border(1.dp, borderColor, shape)

    Row(
        modifier = modifier
            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .then(surfaceMod)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (isLive) {
            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(LiveBadgeRed))
        } else if (isLossless) {
            Icon(DesktopReveraIcons.Lossless, null, tint = if (active) palette.accent else palette.textPrimary, modifier = Modifier.size(width = 17.dp, height = 9.dp))
        }
        Text(
            text = if (isLive) "LIVE" else label,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = if (isLive || isLossless) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun isLosslessQualityLabel(label: String): Boolean =
    label.contains("FLAC", ignoreCase = true) ||
        label.contains("Lossless", ignoreCase = true) ||
        label.contains("Hi-Res", ignoreCase = true) ||
        label.contains("ALAC", ignoreCase = true) ||
        label.contains("WAV", ignoreCase = true) ||
        label.contains("24-bit", ignoreCase = true)

@Composable
internal fun DesktopCompactStatusPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(999.dp)
    val bg = when {
        hovered -> palette.accent.copy(alpha = 0.24f)
        active -> palette.accent.copy(alpha = 0.16f)
        else -> palette.surfaceRaised
    }
    Surface(
        color = bg,
        shape = shape,
        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.55f)),
        modifier = modifier
            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(shape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, contentDescription = null, tint = palette.accent, modifier = Modifier.size(13.dp))
            Text(label, color = palette.accent, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), maxLines = 1)
        }
    }
}

@Composable
internal fun DesktopDrawerHeader(
    title: String,
    subtitle: String? = null,
    showCloseButton: Boolean = true,
    onClose: () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val palette = LocalReveraPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = palette.textMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            actions()
            if (showCloseButton) {
                DesktopIconButton(Icons.Rounded.Close, "Close panel", onClose, size = 30.dp, iconSize = 18.dp)
            }
        }
        HorizontalDivider(color = if (palette.isImmersive) palette.glassEdge else palette.border, thickness = 1.dp)
    }
}

@Composable
internal fun DesktopSectionToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = if (enabled) palette.textPrimary else palette.textMuted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = palette.textMuted, fontSize = 11.sp)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onAccent,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceRaised,
                uncheckedBorderColor = palette.border,
            ),
        )
    }
}

@Composable
internal fun DesktopLabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val fraction = ((clamped - valueRange.start) / span).coerceIn(0f, 1f)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = if (enabled) palette.textSecondary else palette.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(valueText, color = if (enabled) palette.textPrimary else palette.textMuted, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"))
        }
        Spacer(Modifier.height(2.dp))
        DesktopThinSlider(
            value = fraction,
            onValueChange = { raw ->
                val clampedFraction = raw.coerceIn(0f, 1f)
                val snappedFraction = if (steps > 0) {
                    val segments = steps + 1
                    ((clampedFraction * segments).roundToInt().toFloat() / segments).coerceIn(0f, 1f)
                } else {
                    clampedFraction
                }
                onValueChange((valueRange.start + snappedFraction * span).coerceIn(valueRange.start, valueRange.endInclusive))
            },
            enabled = enabled,
            idleHeight = 4.dp,
            activeHeight = 7.dp,
            activeColor = when {
                !enabled -> palette.textMuted.copy(alpha = 0.35f)
                palette.isImmersive -> Color.White
                else -> palette.accent
            },
            inactiveColor = Color.White.copy(alpha = if (enabled) 0.18f else 0.08f),
            showThumbOnHover = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
