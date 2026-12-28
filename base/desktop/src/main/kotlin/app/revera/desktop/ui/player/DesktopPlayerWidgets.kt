/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlin.math.roundToInt

private val LiveBadgeDotColor = Color(0xFFFF4D5E)
private val LiveBadgeTextColor = Color(0xFFFF6675)
private val PlayerChipShape = RoundedCornerShape(8.dp)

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
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val strokeColor = borderColor ?: if (palette.isImmersive) palette.glassEdge else Color.White.copy(alpha = 0.08f)
    val baseModifier = modifier
        .size(size)
        .let { m ->
            if (onClick != null) {
                m.onFocusChanged { focused = it.isFocused }
                    .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                    .pointerHoverIcon(PointerIcon.Hand)
            } else {
                m
            }
        }
        .let { m -> if (shadowElevation > 0.dp && !palette.liteGpuMode) m.shadow(shadowElevation, shape, clip = false) else m }
        .clip(shape)
        .background(palette.surfaceRaised)
        .then(
            if (showFocus && onClick != null) {
                Modifier.border(2.dp, palette.accent, shape)
            } else {
                Modifier.border(0.5.dp, strokeColor, shape)
            },
        )

    Box(modifier = baseModifier, contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap = bitmap, contentDescription = contentDescription, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(DesktopReveraIcons.ReveraLogo, contentDescription, tint = palette.textMuted, modifier = Modifier.size((size * 0.42f).coerceIn(18.dp, 64.dp)))
        }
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
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val isLossless = !isLive && isLosslessQualityLabel(label)
    val badgeText = if (isLive) "LIVE" else label
    val textColor = when {
        isLive -> LiveBadgeTextColor
        active || hovered || isLossless -> palette.textPrimary
        else -> palette.textSecondary
    }
    val bg = when {
        isLive -> LiveBadgeDotColor.copy(alpha = if (hovered) 0.16f else 0.12f)
        active -> Color.White.copy(alpha = 0.12f)
        hovered -> Color.White.copy(alpha = 0.10f)
        else -> Color.White.copy(alpha = 0.07f)
    }

    Row(
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = badgeText
                selected = active
            }
            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(PlayerChipShape)
            .background(bg)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, PlayerChipShape) else Modifier)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (isLive) {
            Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(LiveBadgeDotColor))
        } else if (isLossless) {
            Icon(DesktopReveraIcons.Lossless, null, tint = palette.textPrimary, modifier = Modifier.size(width = 17.dp, height = 9.dp))
        }
        Text(
            text = badgeText,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = if (isLive || isLossless) FontWeight.SemiBold else FontWeight.Medium,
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
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val bg = when {
        hovered -> Color.White.copy(alpha = 0.14f)
        active -> Color.White.copy(alpha = 0.12f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    Surface(
        color = bg,
        shape = PlayerChipShape,
        border = if (showFocus) BorderStroke(2.dp, palette.accent) else null,
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = label
                selected = active
            }
            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(PlayerChipShape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active || hovered) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                color = palette.textPrimary,
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = DesktopTabularNumsFeature),
                maxLines = 1,
            )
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
    val s = LocalReveraStrings.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        style = TextStyle(fontSize = 12.sp, fontFeatureSettings = DesktopTabularNumsFeature),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            actions()
            if (showCloseButton) {
                DesktopIconButton(DesktopReveraIcons.Close, s.t("panel.close"), onClose, size = 34.dp, iconSize = 18.dp)
            }
        }
        HorizontalDivider(
            color = if (palette.isImmersive) palette.glassEdge else palette.separator,
            thickness = 1.dp,
        )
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
                Text(subtitle, color = if (enabled) palette.textSecondary else palette.textMuted, fontSize = 11.sp)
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
    val sliderInteraction = remember { MutableInteractionSource() }
    val sliderHovered by sliderInteraction.collectIsHoveredAsState()
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val fraction = ((clamped - valueRange.start) / span).coerceIn(0f, 1f)
    val activeFill by animateColorAsState(
        targetValue = when {
            !enabled -> palette.textMuted.copy(alpha = 0.35f)
            sliderHovered -> palette.accent
            else -> Color.White
        },
        animationSpec = tween(if (palette.liteGpuMode) 0 else 140, easing = ReveraEaseOut),
        label = "labeledSliderFill",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = if (enabled) palette.textSecondary else palette.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(valueText, color = if (enabled) palette.textPrimary else palette.textMuted, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = DesktopTabularNumsFeature))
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
            activeHeight = 6.dp,
            activeColor = activeFill,
            inactiveColor = Color.White.copy(alpha = if (enabled) 0.18f else 0.08f),
            showThumbOnHover = true,
            modifier = Modifier
                .fillMaxWidth()
                .hoverable(sliderInteraction, enabled = enabled),
        )
    }
}
