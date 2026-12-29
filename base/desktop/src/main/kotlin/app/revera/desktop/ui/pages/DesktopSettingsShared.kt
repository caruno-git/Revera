/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private val GroupShape = RoundedCornerShape(14.dp)
private val RowFocusShape = RoundedCornerShape(10.dp)
private val ActionButtonShape = RoundedCornerShape(10.dp)

@Composable
internal fun SettingsGroup(
    title: String? = null,
    footer: String? = null,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    val groupFill = if (palette.isImmersive) palette.surface.copy(alpha = 0.78f) else palette.surface

    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 4.dp, bottom = if (subtitle.isNullOrBlank()) 8.dp else 3.dp),
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                color = palette.textMuted,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(GroupShape)
                .background(groupFill)
                .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, GroupShape) else Modifier),
            content = content,
        )
        if (!footer.isNullOrBlank()) {
            Text(
                text = footer,
                color = palette.textMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(start = 4.dp, top = 7.dp),
            )
        }
    }
}

@Composable
internal fun SettingsAdvancedAccordion(
    title: String,
    subtitle: String = "",
    forceExpand: Boolean = false,
    icon: ImageVector = Icons.Rounded.Tune,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    var userExpanded by remember { mutableStateOf(false) }
    val expanded = userExpanded || forceExpand
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else tween(170, easing = ReveraEaseOut),
        label = "advancedAccordionChevron",
    )

    SettingsGroup(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .background(if (hovered) palette.surfaceHover.copy(alpha = 0.55f) else Color.Transparent)
                .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, RowFocusShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = title }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(
                    pressedScale = 0.99f,
                    liteGpuMode = palette.liteGpuMode,
                    onClick = { userExpanded = !expanded },
                )
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsIconBadge(icon = icon, tint = palette.textSecondary)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = chevronRotation },
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = if (palette.liteGpuMode) {
                EnterTransition.None
            } else {
                expandVertically(tween(180, easing = ReveraEaseOut)) +
                    fadeIn(tween(150, easing = ReveraEaseOut))
            },
            exit = if (palette.liteGpuMode) {
                ExitTransition.None
            } else {
                shrinkVertically(tween(130, easing = ReveraStandardEasing)) +
                    fadeOut(tween(100, easing = ReveraStandardEasing))
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                SettingsRowDivider(insetStart = 16.dp)
                content()
            }
        }
    }
}

@Composable
internal fun SettingsRowDivider(insetStart: Dp = 48.dp) {
    val palette = LocalReveraPalette.current
    HorizontalDivider(
        modifier = Modifier.padding(start = insetStart, end = 16.dp),
        thickness = 0.5.dp,
        color = palette.separator,
    )
}

@Composable
internal fun SettingsIconBadge(
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val monochromeTint = if (tint == palette.textMuted || tint.alpha < 0.5f) {
        palette.textMuted
    } else {
        palette.textSecondary
    }
    val iconModifier = if (icon.defaultWidth > icon.defaultHeight) {
        Modifier.size(width = 18.dp, height = 10.dp)
    } else {
        Modifier.size(18.dp)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(20.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = monochromeTint,
            modifier = iconModifier,
        )
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val rowModifier = Modifier
        .fillMaxWidth()
        .background(if (hovered && enabled) palette.surfaceHover.copy(alpha = 0.55f) else Color.Transparent)
        .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, RowFocusShape) else Modifier)
        .hoverable(interaction)
        .onFocusChanged { focused = it.isFocused }
        .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
        .toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            interactionSource = interaction,
            indication = null,
            onValueChange = onCheckedChange,
        )

    SettingsItemRowShell(
        title = title,
        description = description,
        icon = icon,
        iconTint = iconTint,
        enabled = enabled,
        modifier = rowModifier,
    ) {
        SettingsCompactSwitch(
            checked = checked,
            enabled = enabled,
            liteGpuMode = palette.liteGpuMode,
        )
    }
}

@Composable
private fun SettingsCompactSwitch(
    checked: Boolean,
    enabled: Boolean,
    liteGpuMode: Boolean,
) {
    val palette = LocalReveraPalette.current
    val trackColor by animateColorAsState(
        targetValue = when {
            !enabled && checked -> palette.accent.copy(alpha = 0.42f)
            !enabled -> palette.page
            checked -> palette.accent
            else -> palette.surfaceRaised
        },
        animationSpec = if (liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "settingsSwitchTrack",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 18.dp else 0.dp,
        animationSpec = if (liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "settingsSwitchThumb",
    )
    val thumbColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.7f)
        checked -> palette.onAccent
        else -> palette.textSecondary
    }

    Box(
        modifier = Modifier
            .size(width = 40.dp, height = 22.dp)
            .clip(CircleShape)
            .background(trackColor)
            .then(if (!checked) Modifier.border(1.dp, palette.border, CircleShape) else Modifier)
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

@Composable
internal fun SettingsActionRow(
    title: String,
    description: String = "",
    icon: ImageVector? = null,
    iconTint: Color? = null,
    trailing: @Composable () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    SettingsItemRowShell(
        title = title,
        description = description,
        icon = icon,
        iconTint = iconTint,
        enabled = true,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (hovered) palette.surfaceHover.copy(alpha = 0.42f) else Color.Transparent)
            .hoverable(interaction),
        trailing = trailing,
    )
}

@Composable
private fun SettingsItemRowShell(
    title: String,
    description: String,
    icon: ImageVector?,
    iconTint: Color?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val resolvedTint = iconTint ?: palette.textSecondary

    Row(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            SettingsIconBadge(icon = icon, tint = if (enabled) resolvedTint else palette.textMuted)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (enabled) palette.textPrimary else palette.textMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (description.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    color = if (enabled) palette.textSecondary else palette.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

@Composable
internal fun SettingsControlBlock(
    title: String,
    description: String = "",
    icon: ImageVector? = null,
    iconTint: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (icon != null) {
                SettingsIconBadge(icon = icon, tint = iconTint ?: palette.textSecondary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                if (description.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = description,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = if (icon != null) 32.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsStatusIndicator(
    label: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
    textColor: Color? = null,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            color = textColor ?: palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SettingsActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    primary: Boolean = false,
    destructive: Boolean = false,
    height: Dp = 36.dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val contentColor = when {
        !enabled -> palette.textMuted
        primary -> palette.onAccent
        destructive -> palette.destructive
        else -> palette.textPrimary
    }
    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceRaised.copy(alpha = 0.45f)
            primary && hovered -> palette.accent.copy(alpha = 0.88f)
            primary -> palette.accent
            destructive && hovered -> palette.destructive.copy(alpha = 0.22f)
            destructive -> palette.destructive.copy(alpha = 0.14f)
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(130, easing = ReveraEaseOut),
        label = "settingsActionBtnBg",
    )
    val focusColor = if (primary) palette.textPrimary else palette.accent

    Row(
        modifier = modifier
            .height(height)
            .clip(ActionButtonShape)
            .background(bgColor)
            .then(
                when {
                    isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, focusColor, ActionButtonShape)
                    !primary && !destructive && palette.isAmoled -> Modifier.border(1.dp, palette.border, ActionButtonShape)
                    else -> Modifier
                },
            )
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .reveraPressable(pressedScale = 0.98f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = label,
            color = contentColor,
            fontSize = 12.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
