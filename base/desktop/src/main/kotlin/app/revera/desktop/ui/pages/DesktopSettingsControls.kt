/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable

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
        verticalArrangement = Arrangement.spacedBy(5.dp),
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
                color = if (enabled) palette.accent else palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        DesktopThinSlider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            activeColor = palette.accent,
            inactiveColor = Color.White.copy(alpha = 0.16f),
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
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val swatchColor = Color(preset.argb.toInt())
    val checkTint = if (swatchColor.luminance() >= 0.24f) Color(0xFF08080A) else Color.White

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(30.dp)
            .reveraHoverLift(hovered = hovered, hoverScale = 1.12f)
            .clip(CircleShape)
            .then(
                if (selected) {
                    Modifier.border(2.dp, Color.White, CircleShape).padding(3.dp)
                } else {
                    Modifier.padding(2.dp)
                },
            )
            .clip(CircleShape)
            .background(swatchColor)
            .hoverable(interaction)
            .semantics {
                contentDescription = "${preset.name} accent"
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.90f, onClick = onClick),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = checkTint,
                modifier = Modifier.size(13.dp),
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
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val bg by animateColorAsState(
                targetValue = when {
                    isSelected -> palette.accent
                    hovered -> Color.White.copy(alpha = 0.14f)
                    else -> Color.White.copy(alpha = 0.08f)
                },
                animationSpec = tween(130),
                label = "segPillBg",
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(bg)
                    .hoverable(interaction)
                    .semantics { this.selected = isSelected }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.95f, onClick = { onSelect(option) })
                    .padding(horizontal = 13.dp, vertical = 6.dp),
            ) {
                Text(
                    text = labelOf(option),
                    color = if (isSelected) palette.onAccent else palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun CollapsibleAdvancedSection(
    title: String,
    subtitle: String,
    forceExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    var userExpanded by remember { mutableStateOf(false) }
    val expanded = userExpanded || forceExpanded
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(180),
        label = "advancedChevron",
    )

    SettingsGroup {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (hovered) Color.White.copy(alpha = 0.04f) else Color.Transparent)
                .hoverable(interaction)
                .semantics { contentDescription = if (expanded) "Collapse $title" else "Expand $title" }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(
                    pressedScale = 0.99f,
                    onClick = { userExpanded = !expanded },
                )
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsIconBadge(icon = Icons.Rounded.Tune, tint = palette.textSecondary)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = palette.textMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp).rotate(chevronRotation),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(170)) + fadeOut(tween(130)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                SettingsRowDivider(insetStart = 16.dp)
                content()
            }
        }
    }
}
