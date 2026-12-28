/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val SegmentedTrackShape = RoundedCornerShape(10.dp)
private val SegmentedThumbShape = RoundedCornerShape(8.dp)

internal data class AccentPreset(
    val name: String,
    val argb: Long,
)

internal val DESKTOP_ACCENT_PRESETS: List<AccentPreset> = listOf(
    AccentPreset("Revera Rose", 0xFFFF4F7BL),
    AccentPreset("Coral", 0xFFFB7185L),
    AccentPreset("Ocean Blue", 0xFF3B82F6L),
    AccentPreset("Amber", 0xFFF59E0BL),
    AccentPreset("Teal", 0xFF14B8A6L),
    AccentPreset("Emerald", 0xFF1DB954L),
    AccentPreset("Mint", 0xFF34D399L),
    AccentPreset("Violet", 0xFF8B5CF6L),
)

@Composable
internal fun SettingsSliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                color = if (enabled) palette.textPrimary else palette.textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = valueLabel,
                color = if (enabled) palette.textPrimary else palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
            )
        }
        DesktopThinSlider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            activeColor = palette.accent,
            inactiveColor = palette.surfaceHover,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun CompactAccentDot(
    preset: AccentPreset,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val swatchColor = Color(preset.argb.toInt())
    val checkTint = if (swatchColor.luminance() >= 0.24f) Color(0xFF08080A) else Color.White
    val ringModifier = when {
        isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, CircleShape).padding(4.dp)
        selected -> Modifier.border(2.dp, palette.textPrimary, CircleShape).padding(4.dp)
        hovered -> Modifier.border(1.dp, palette.textSecondary.copy(alpha = 0.55f), CircleShape).padding(4.dp)
        else -> Modifier.padding(4.dp)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .then(ringModifier)
            .clip(CircleShape)
            .background(swatchColor)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = "${preset.name} accent"
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = checkTint,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
internal fun <T> SettingsSegmentedPills(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val trackFill = if (palette.isImmersive) palette.page.copy(alpha = 0.65f) else palette.page

    FlowRow(
        modifier = modifier
            .clip(SegmentedTrackShape)
            .background(trackFill)
            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, SegmentedTrackShape) else Modifier)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            var focused by remember { mutableStateOf(false) }
            val bg by animateColorAsState(
                targetValue = when {
                    isSelected -> palette.surfaceHover
                    hovered -> palette.surfaceRaised.copy(alpha = 0.72f)
                    else -> Color.Transparent
                },
                animationSpec = if (palette.liteGpuMode) snap() else tween(120, easing = ReveraEaseOut),
                label = "segThumbBg",
            )
            val labelColor = when {
                isSelected -> palette.textPrimary
                hovered -> palette.textPrimary
                else -> palette.textSecondary
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .clip(SegmentedThumbShape)
                    .background(bg)
                    .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, SegmentedThumbShape) else Modifier)
                    .hoverable(interaction)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { this.selected = isSelected }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = { onSelect(option) })
                    .padding(horizontal = 13.dp, vertical = 7.dp),
            ) {
                Text(
                    text = labelOf(option),
                    color = labelColor,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    maxLines = 1,
                )
            }
        }
    }
}
