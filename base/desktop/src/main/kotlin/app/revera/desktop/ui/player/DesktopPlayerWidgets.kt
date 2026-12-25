/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.rememberDesktopArtwork
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlin.math.roundToInt

private val LiveBadgeRed = Color(0xFFFF4557)

internal fun copyPlayerTextToClipboard(text: String): Boolean {
    if (text.isEmpty()) return false
    return try {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        clipboard.setContents(StringSelection(text), null)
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
        .let { m -> if (shadowElevation > 0.dp) m.shadow(shadowElevation, shape, clip = false) else m }
        .clip(shape)
        .background(palette.surfaceRaised)
        .border(1.dp, strokeColor, shape)
        .let { m ->
            if (onClick != null) {
                m.pointerHoverIcon(PointerIcon.Hand).clickable(role = Role.Button, onClick = onClick)
            } else {
                m
            }
        }

    Box(modifier = baseModifier, contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = contentDescription,
                tint = palette.textMuted,
                modifier = Modifier.size((size * 0.42f).coerceIn(18.dp, 64.dp)),
            )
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
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val resolvedActiveTint = activeTint ?: palette.accent
    val resolvedTint = when {
        !enabled -> palette.textMuted.copy(alpha = 0.42f)
        active -> resolvedActiveTint
        hovered -> palette.textPrimary
        else -> tint ?: palette.textSecondary
    }
    val bgColor = when {
        !enabled -> if (glassSurface) Color.White.copy(alpha = 0.05f) else Color.Transparent
        active && !showActiveDot -> if (glassSurface) {
            resolvedActiveTint.copy(alpha = 0.22f)
        } else {
            resolvedActiveTint.copy(alpha = 0.14f)
        }
        hovered -> if (glassSurface) Color.White.copy(alpha = 0.16f) else palette.surfaceHover
        glassSurface -> Color.White.copy(alpha = 0.09f)
        else -> Color.Transparent
    }
    val shape = if (glassSurface) CircleShape else RoundedCornerShape(8.dp)

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bgColor)
            .let { m ->
                if (glassSurface) {
                    val edge = if (active) resolvedActiveTint.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.14f)
                    m.border(1.dp, edge, shape)
                } else {
                    m
                }
            }
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .let { if (enabled) it.pointerHoverIcon(PointerIcon.Hand) else it }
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
            contentDescription = contentDescription,
            tint = resolvedTint,
            modifier = Modifier.size(iconSize),
        )
        if (showActiveDot && active && enabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(resolvedActiveTint),
            )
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
    val shape = RoundedCornerShape(6.dp)

    val liveDotAlpha = if (isLive && !palette.liteGpuMode) {
        val pulse = rememberInfiniteTransition(label = "liveDotPulse")
        val animated by pulse.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "liveDotAlpha",
        )
        animated
    } else {
        1f
    }

    val bg = when {
        isLive -> LiveBadgeRed.copy(alpha = if (hovered) 0.24f else 0.16f)
        active -> palette.accent.copy(alpha = 0.16f)
        hovered -> if (palette.isImmersive) Color.White.copy(alpha = 0.14f) else palette.surfaceHover
        palette.isImmersive -> Color.White.copy(alpha = 0.08f)
        else -> palette.surfaceRaised
    }
    val borderColor = when {
        isLive -> LiveBadgeRed.copy(alpha = 0.65f)
        active -> palette.accent.copy(alpha = 0.7f)
        palette.isImmersive -> palette.glassEdge
        else -> palette.border
    }
    val textColor = when {
        isLive -> LiveBadgeRed
        active -> palette.accent
        else -> palette.textSecondary
    }

    Surface(
        modifier = modifier
            .clip(shape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        color = bg,
        shape = shape,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (isLive) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(LiveBadgeRed.copy(alpha = liveDotAlpha)),
                )
            }
            Text(
                text = if (isLive) "LIVE" else label,
                color = textColor,
                fontSize = 11.sp,
                fontWeight = if (isLive) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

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
            .clip(shape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                color = palette.accent,
                style = TextStyle(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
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
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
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
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            actions()
            if (showCloseButton) {
                DesktopIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Close panel",
                    onClick = onClose,
                    size = 30.dp,
                    iconSize = 18.dp,
                )
            }
        }
        HorizontalDivider(
            color = if (palette.isImmersive) palette.glassEdge else palette.border,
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
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                color = if (enabled) palette.textPrimary else palette.textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                )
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                color = if (enabled) palette.textSecondary else palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = valueText,
                color = if (enabled) palette.textPrimary else palette.textMuted,
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
            )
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
                val mapped = (valueRange.start + snappedFraction * span)
                    .coerceIn(valueRange.start, valueRange.endInclusive)
                onValueChange(mapped)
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
