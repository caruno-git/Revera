/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback

private val TopBarSearchShape = RoundedCornerShape(8.dp)
private val TopBarTooltipShape = RoundedCornerShape(4.dp)
private val TopBarKeycapShape = RoundedCornerShape(3.dp)

@Composable
internal fun TopBarBrandButton(onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (hovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.55f), CircleShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "Revera" }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        DesktopReveraBrandLogo(accent = palette.accent, modifier = Modifier.size(28.dp))
    }
}

@Composable
internal fun TopBarHomePillButton(
    tooltip: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        hovered -> Color(0xFF2A2A2A)
        palette.isAmoled -> Color(0xFF141418)
        else -> Color(0xFF1F1F1F)
    }

    TopBarTooltip(text = tooltip) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(bg)
                .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), CircleShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = tooltip
                    selected = active
                }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
        ) {
            Icon(
                imageVector = if (active) DesktopReveraIcons.HomeFilled else DesktopReveraIcons.Home,
                contentDescription = null,
                tint = if (active || hovered) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
internal fun TopBarAccountAvatarButton(
    tooltip: String,
    avatarBitmap: ImageBitmap?,
    initial: String?,
    statusColor: Color,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    TopBarTooltip(text = tooltip) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (hovered) Color(0xFF2A2A2A) else Color(0xFF1F1F1F))
                .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), CircleShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = tooltip }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.93f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
        ) {
            AccountAvatarBadge(bitmap = avatarBitmap, initial = initial, accentColor = statusColor, sizeDp = 28)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TopBarTooltip(
    text: String,
    content: @Composable () -> Unit,
) {
    val palette = LocalReveraPalette.current
    TooltipArea(
        tooltip = {
            Box(
                modifier = Modifier
                    .shadow(elevation = 4.dp, shape = TopBarTooltipShape)
                    .clip(TopBarTooltipShape)
                    .background(palette.surfaceRaised)
                    .border(1.dp, palette.border, TopBarTooltipShape)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    text = text,
                    color = palette.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        },
        delayMillis = 400,
        tooltipPlacement = TooltipPlacement.ComponentRect(
            anchor = Alignment.BottomCenter,
            alignment = Alignment.BottomCenter,
            offset = DpOffset(0.dp, 6.dp),
        ),
        content = content,
    )
}

@Composable
internal fun TopBarHistoryButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val tint = when {
        !enabled -> palette.textMuted.copy(alpha = 0.36f)
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val bg = when {
        !enabled -> Color.Transparent
        hovered -> Color.White.copy(alpha = 0.12f)
        palette.isImmersive -> Color.White.copy(alpha = 0.06f)
        else -> Color.Transparent
    }

    TopBarTooltip(text = label) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(bg)
                .then(if (focused && enabled) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.55f), CircleShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label }
                .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .reveraPressable(pressedScale = 0.92f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun TopBarSearchInput(
    query: String,
    focused: Boolean,
    onFocusedChange: (Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    classicPill: Boolean,
    onBrowseClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val searchPlaceholder = strings.t("topbar.search_placeholder")
    val clearSearchLabel = strings.t("topbar.clear_search")
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focusRequester = remember { FocusRequester() }
    val trackFocus = rememberDesktopTextInputFocusCallback(onFocusedChange)

    val bgColor = when {
        classicPill -> when {
            focused -> Color(0xFF282828)
            hovered -> Color(0xFF262626)
            palette.isAmoled -> Color(0xFF141418)
            else -> Color(0xFF1F1F1F)
        }
        focused || hovered -> Color.White.copy(alpha = 0.14f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val borderModifier = when {
        focused -> Modifier.border(1.5.dp, Color.White.copy(alpha = 0.78f), TopBarSearchShape)
        hovered && classicPill -> Modifier.border(1.dp, Color.White.copy(alpha = 0.16f), TopBarSearchShape)
        classicPill -> Modifier.border(1.dp, Color.White.copy(alpha = 0.06f), TopBarSearchShape)
        else -> Modifier.border(1.dp, palette.border, TopBarSearchShape)
    }

    Row(
        modifier = modifier
            .height(if (classicPill) 40.dp else 34.dp)
            .clip(TopBarSearchShape)
            .background(bgColor)
            .then(borderModifier)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) {
                runCatching { focusRequester.requestFocus() }
            }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = DesktopReveraIcons.Search,
            contentDescription = null,
            tint = if (focused || hovered || query.isNotEmpty()) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = searchPlaceholder,
                    color = palette.textMuted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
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
                    .focusRequester(focusRequester)
                    .onFocusChanged { trackFocus(it.isFocused) }
                    .semantics { contentDescription = searchPlaceholder }
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type != KeyEventType.KeyDown) {
                            false
                        } else {
                            when (keyEvent.key) {
                                Key.Enter, Key.NumPadEnter -> {
                                    onSubmit()
                                    true
                                }

                                Key.Escape -> if (query.isNotEmpty()) {
                                    onClear()
                                    true
                                } else {
                                    false
                                }

                                else -> false
                            }
                        }
                    },
            )
        }
        if (query.isNotEmpty()) {
            val clearInteraction = remember { MutableInteractionSource() }
            val clearHovered by clearInteraction.collectIsHoveredAsState()
            TopBarTooltip(text = clearSearchLabel) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (clearHovered) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                        .hoverable(clearInteraction)
                        .semantics { contentDescription = clearSearchLabel }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode, onClick = onClear),
                ) {
                    Icon(DesktopReveraIcons.Close, null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
                }
            }
        } else if (!focused) {
            Text(
                text = "Ctrl+K",
                color = palette.textMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(TopBarKeycapShape)
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), TopBarKeycapShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (classicPill && onBrowseClick != null) {
            Box(Modifier.width(1.dp).height(18.dp).background(Color.White.copy(alpha = 0.14f)))
            val browseInteraction = remember { MutableInteractionSource() }
            val browseHovered by browseInteraction.collectIsHoveredAsState()
            TopBarTooltip(text = strings.t("search.browse_categories")) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .hoverable(browseInteraction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onBrowseClick),
                ) {
                    Icon(
                        imageVector = DesktopReveraIcons.Library,
                        contentDescription = strings.t("search.browse_categories"),
                        tint = if (browseHovered) palette.textPrimary else palette.textSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun TopBarActionButton(
    tooltip: String,
    icon: ImageVector,
    active: Boolean,
    onClick: () -> Unit,
    showUnreadDot: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val contentTint = if (active || hovered) palette.textPrimary else palette.textSecondary
    val bg = when {
        active -> Color.White.copy(alpha = 0.14f)
        hovered -> Color.White.copy(alpha = 0.10f)
        else -> Color.Transparent
    }
    val borderModifier = when {
        focused -> Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), CircleShape)
        active -> Modifier.border(1.dp, palette.accent.copy(alpha = 0.65f), CircleShape)
        else -> Modifier
    }

    TopBarTooltip(text = tooltip) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(bg)
                .then(borderModifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = tooltip
                    selected = active
                }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = contentTint, modifier = Modifier.size(18.dp))
            if (showUnreadDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(palette.accent),
                )
            }
        }
    }
}
