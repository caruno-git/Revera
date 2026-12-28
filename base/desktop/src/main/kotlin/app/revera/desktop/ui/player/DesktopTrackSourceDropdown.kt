/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.isKeyboardFocusVisible

private val SourceMenuShape = RoundedCornerShape(10.dp)
private val SourceMenuRowShape = RoundedCornerShape(8.dp)

@Composable
internal fun DesktopTrackSourceDropdownMenu(
    expanded: Boolean,
    options: List<DesktopTrackSourceOption>,
    effectiveOverrideId: String?,
    statsActive: Boolean,
    onDismiss: () -> Unit,
    onSelectOption: (DesktopTrackSourceOption) -> Unit,
    onOpenStats: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val isLight = !palette.isImmersive && palette.surfaceRaised.luminance() > 0.5f
    val containerFill = if (palette.isImmersive) Color(0xF215151C) else palette.surfaceRaised
    val menuRim = if (isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.09f)
    val dividerColor = if (isLight) Color.Black.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.06f)
    val sections = remember(options) { groupTrackSourceOptions(options) }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = containerFill,
        shape = SourceMenuShape,
        border = BorderStroke(0.5.dp, menuRim),
        modifier = Modifier.widthIn(min = 248.dp, max = 312.dp),
    ) {
        sections.forEachIndexed { sectionIndex, section ->
            if (sectionIndex > 0) {
                HorizontalDivider(
                    color = dividerColor,
                    thickness = 0.5.dp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Text(
                text = section.group.label,
                color = palette.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(
                    start = 12.dp,
                    end = 12.dp,
                    top = if (sectionIndex == 0) 2.dp else 4.dp,
                    bottom = 3.dp,
                ),
            )
            section.options.forEach { option ->
                val isSelected = normalizeTrackSourceId(option.sourceId) == effectiveOverrideId
                TrackSourceDropdownRow(
                    option = option,
                    isSelected = isSelected,
                    isLight = isLight,
                    onClick = { onSelectOption(option) },
                )
            }
        }

        HorizontalDivider(
            color = dividerColor,
            thickness = 0.5.dp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
        TrackSourceStatsFooterRow(
            statsActive = statsActive,
            isLight = isLight,
            onClick = onOpenStats,
        )
    }
}

@Composable
private fun TrackSourceDropdownRow(
    option: DesktopTrackSourceOption,
    isSelected: Boolean,
    isLight: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val rowBg = when {
        isSelected && hovered -> if (isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.11f)
        isSelected -> if (isLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.08f)
        hovered -> if (isLight) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    val authTextColor = if (isLight) Color(0xFFB45309) else Color(0xFFFBBF24)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(SourceMenuRowShape)
            .background(rowBg)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, SourceMenuRowShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { selected = isSelected }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = option.title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = option.subtitle
            if (!sub.isNullOrBlank()) {
                Text(
                    text = sub,
                    color = if (option.requiresLibrespotAuth) authTextColor else palette.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        when {
            isSelected -> {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(15.dp),
                )
            }
            option.isAuthorizing -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = palette.accent,
                    strokeWidth = 1.8.dp,
                    trackColor = palette.border,
                    gapSize = 0.dp,
                )
            }
        }
    }
}

@Composable
private fun TrackSourceStatsFooterRow(
    statsActive: Boolean,
    isLight: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val rowBg = when {
        hovered -> if (isLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.07f)
        statsActive -> if (isLight) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.06f)
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(SourceMenuRowShape)
            .background(rowBg)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, SourceMenuRowShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { selected = statsActive }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            tint = if (statsActive) palette.accent else palette.textSecondary,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = s.t("player.stats"),
            color = if (statsActive) palette.accent else palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = if (statsActive) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
