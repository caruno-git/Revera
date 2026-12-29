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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val ButtonShape = RoundedCornerShape(10.dp)
private val InputShape = RoundedCornerShape(10.dp)
private val FilterChipShape = RoundedCornerShape(8.dp)
private val StatusTagShape = RoundedCornerShape(6.dp)

@Composable
internal fun DesktopPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val container by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceRaised
            hovered -> palette.accent.copy(alpha = 0.88f)
            else -> palette.accent
        },
        animationSpec = tween(150, easing = ReveraEaseOut),
        label = "primaryBtnBg",
    )
    val content = if (enabled) palette.onAccent else palette.textMuted

    Surface(
        shape = ButtonShape,
        color = container,
        contentColor = content,
        modifier = modifier
            .height(40.dp)
            .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, content.copy(alpha = 0.90f), ButtonShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(label, color = content, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun DesktopSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val textColor = when {
        !enabled -> palette.textMuted
        destructive -> palette.destructive
        else -> palette.textPrimary
    }
    val container by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surface
            destructive && hovered -> palette.destructive.copy(alpha = 0.22f)
            destructive -> palette.destructive.copy(alpha = 0.13f)
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        animationSpec = tween(150, easing = ReveraEaseOut),
        label = "secondaryBtnBg",
    )
    val borderMod = when {
        isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, ButtonShape)
        palette.isAmoled -> Modifier.border(1.dp, palette.border, ButtonShape)
        else -> Modifier
    }
    val surfaceMod = Modifier
        .clip(ButtonShape)
        .background(container)
        .then(borderMod)

    Row(
        modifier = modifier
            .height(40.dp)
            .onFocusChanged { focused = it.isFocused }
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .then(surfaceMod)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = textColor, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, color = textColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun DesktopFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
    shape: Shape = FilterChipShape,
    onRemove: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = when {
            selected && hovered -> palette.textPrimary.copy(alpha = 0.90f)
            selected -> palette.textPrimary
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(150, easing = ReveraEaseOut),
        label = "filterPillBg",
    )
    val textColor = if (selected) palette.page else palette.textPrimary
    val borderMod = when {
        isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, shape)
        !selected && palette.isAmoled -> Modifier.border(1.dp, palette.border, shape)
        else -> Modifier
    }
    val pillSurface = Modifier.clip(shape).background(bg).then(borderMod)

    Row(
        modifier = modifier
            .height(36.dp)
            .onFocusChanged { focused = it.isFocused }
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .then(pillSurface)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(start = 14.dp, end = if (onRemove != null) 8.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null) {
            Text(
                text = count.toString(),
                color = if (selected) palette.page.copy(alpha = 0.78f) else palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
            )
        }
        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode, onClick = onRemove)
                    .clip(CircleShape)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DesktopReveraIcons.Close,
                    contentDescription = "Remove $label",
                    tint = if (selected) palette.page else palette.textSecondary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
internal fun DesktopFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
) {
    DesktopFilterPill(label = label, selected = selected, onClick = onClick, modifier = modifier, count = count)
}

@Composable
internal fun DesktopSearchInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "Find in list\u2026",
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onSubmit: () -> Unit = {},
    onClear: () -> Unit = { onValueChange("") },
) {
    val palette = LocalReveraPalette.current
    var focused by remember { mutableStateOf(false) }
    val trackFocus = rememberDesktopTextInputFocusCallback { focused = it }
    val displayPlaceholder = placeholder.replace("...", "\u2026")
    val accessibleLabel = displayPlaceholder.trimEnd('\u2026', '.', ' ').ifBlank { "Filter list" }
    val fillColor by animateColorAsState(
        targetValue = if (focused) palette.surfaceHover else palette.surfaceRaised,
        animationSpec = tween(150, easing = ReveraEaseOut),
        label = "searchInputBg",
    )
    val baseModifier = if (focusRequester != null) modifier.focusRequester(focusRequester) else modifier
    val borderMod = when {
        focused -> Modifier.border(2.dp, palette.accent, InputShape)
        palette.isAmoled -> Modifier.border(1.dp, palette.border, InputShape)
        else -> Modifier
    }
    val inputSurface = Modifier.clip(InputShape).background(fillColor).then(borderMod)

    Row(
        modifier = baseModifier
            .height(40.dp)
            .then(inputSurface)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = DesktopReveraIcons.Search,
            contentDescription = null,
            tint = if (focused) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(displayPlaceholder, color = palette.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                ),
                cursorBrush = SolidColor(palette.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = accessibleLabel }
                    .onFocusChanged { trackFocus(it.isFocused) }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown) {
                            when (event.key) {
                                Key.Enter, Key.NumPadEnter -> {
                                    onSubmit()
                                    true
                                }
                                Key.Escape -> if (value.isNotEmpty()) {
                                    onClear()
                                    true
                                } else {
                                    false
                                }
                                else -> false
                            }
                        } else {
                            false
                        }
                    },
            )
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            DesktopIconButton(icon = DesktopReveraIcons.Close, contentDescription = "Clear search", onClick = onClear, size = 32.dp)
        }
    }
}

@Composable
internal fun DesktopSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = palette.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
internal fun DesktopIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    enabled: Boolean = true,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val effectiveTint = when {
        !enabled -> palette.textMuted
        tint != null -> tint
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val bg by animateColorAsState(
        targetValue = if (hovered && enabled) palette.surfaceHover else Color.Transparent,
        animationSpec = tween(140, easing = ReveraEaseOut),
        label = "iconBtnBg",
    )
    Box(
        modifier = modifier
            .size(size)
            .onFocusChanged { focused = it.isFocused }
            .reveraPressable(pressedScale = 0.94f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(ButtonShape)
            .background(bg)
            .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, ButtonShape) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = effectiveTint, modifier = Modifier.size(iconSize))
    }
}

@Composable
internal fun DesktopStatusTag(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(StatusTagShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
