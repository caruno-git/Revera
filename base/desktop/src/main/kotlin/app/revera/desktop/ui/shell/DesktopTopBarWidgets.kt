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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalFocusManager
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
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback

private val TopBarSearchShape = RoundedCornerShape(10.dp)
private val TopBarButtonShape = RoundedCornerShape(10.dp)
private val TopBarInnerIconShape = RoundedCornerShape(8.dp)
private val TopBarTooltipShape = RoundedCornerShape(8.dp)
private val TopBarKeycapShape = RoundedCornerShape(6.dp)

@Composable
internal fun TopBarBrandButton(onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(TopBarButtonShape)
            .background(if (hovered) palette.surfaceHover else Color.Transparent)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, TopBarButtonShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "Revera" }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        DesktopReveraBrandLogo(accent = palette.accent, modifier = Modifier.size(26.dp))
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
    val showFocus = isKeyboardFocusVisible(focused)
    val buttonSize = if (palette.isImmersive) 36.dp else 38.dp
    val bg = when {
        active && hovered -> palette.surfaceHover
        active -> palette.surfaceRaised
        hovered -> palette.surfaceHover.copy(alpha = 0.72f)
        else -> palette.surface
    }
    val borderMod = if (showFocus) {
        Modifier.border(2.dp, palette.accent, TopBarButtonShape)
    } else {
        Modifier
    }

    TopBarTooltip(text = tooltip) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(buttonSize)
                .clip(TopBarButtonShape)
                .background(bg)
                .then(borderMod)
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
                tint = if (active) palette.accent else if (hovered) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.size(20.dp),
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
    val showFocus = isKeyboardFocusVisible(focused)

    TopBarTooltip(text = tooltip) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(TopBarButtonShape)
                .background(if (hovered) palette.surfaceHover else Color.Transparent)
                .then(if (showFocus) Modifier.border(2.dp, palette.accent, TopBarButtonShape) else Modifier)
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
                    .then(if (palette.liteGpuMode) Modifier else Modifier.shadow(elevation = 4.dp, shape = TopBarTooltipShape))
                    .clip(TopBarTooltipShape)
                    .background(palette.surfaceRaised)
                    .border(1.dp, Color.White.copy(alpha = 0.10f), TopBarTooltipShape)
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
    val showFocus = isKeyboardFocusVisible(focused)

    val tint = when {
        !enabled -> palette.textMuted.copy(alpha = 0.36f)
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val bg = when {
        !enabled -> Color.Transparent
        hovered -> palette.surfaceHover
        palette.isImmersive -> Color.White.copy(alpha = 0.05f)
        else -> Color.Transparent
    }

    TopBarTooltip(text = label) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(TopBarButtonShape)
                .background(bg)
                .then(if (showFocus && enabled) Modifier.border(2.dp, palette.accent, TopBarButtonShape) else Modifier)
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
    focusSignal: Int = 0,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val focusManager = LocalFocusManager.current
    val searchPlaceholder = strings.t("topbar.search_placeholder")
    val clearSearchLabel = strings.t("topbar.clear_search")
    val browseLabel = strings.t("search.browse_categories")
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focusRequester = remember { FocusRequester() }
    val trackFocus = rememberDesktopTextInputFocusCallback(onFocusedChange)

    LaunchedEffect(focusSignal) {
        if (focusSignal > 0) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    val useTranslucent = palette.isImmersive || !classicPill
    val bgColor = when {
        useTranslucent -> when {
            focused -> Color.White.copy(alpha = 0.12f)
            hovered -> Color.White.copy(alpha = 0.09f)
            else -> Color.White.copy(alpha = 0.07f)
        }
        focused -> palette.surfaceRaised
        hovered -> palette.surfaceHover
        else -> palette.surface
    }
    val borderModifier = when {
        focused -> Modifier.border(2.dp, palette.accent, TopBarSearchShape)
        hovered -> Modifier.border(1.dp, palette.border, TopBarSearchShape)
        else -> Modifier
    }

    Row(
        modifier = modifier
            .height(if (palette.isImmersive) 38.dp else 40.dp)
            .clip(TopBarSearchShape)
            .background(bgColor)
            .then(borderModifier)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) {
                runCatching { focusRequester.requestFocus() }
            }
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = DesktopReveraIcons.Search,
            contentDescription = null,
            tint = if (focused || hovered || query.isNotEmpty()) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(17.dp),
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = searchPlaceholder,
                    color = palette.textSecondary,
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

                                Key.Escape -> {
                                    if (query.isNotEmpty()) {
                                        onClear()
                                    } else {
                                        focusManager.clearFocus()
                                    }
                                    true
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
            var clearFocused by remember { mutableStateOf(false) }
            val showClearFocus = isKeyboardFocusVisible(clearFocused)
            TopBarTooltip(text = clearSearchLabel) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(TopBarInnerIconShape)
                        .background(if (clearHovered) Color.White.copy(alpha = 0.10f) else Color.Transparent)
                        .then(if (showClearFocus) Modifier.border(2.dp, palette.accent, TopBarInnerIconShape) else Modifier)
                        .hoverable(clearInteraction)
                        .onFocusChanged { clearFocused = it.isFocused }
                        .semantics { contentDescription = clearSearchLabel }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode, onClick = onClear),
                ) {
                    Icon(DesktopReveraIcons.Close, null, tint = palette.textSecondary, modifier = Modifier.size(15.dp))
                }
            }
        } else if (!focused) {
            Text(
                text = "Ctrl+K",
                color = palette.textSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(TopBarKeycapShape)
                    .background(Color.White.copy(alpha = 0.07f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (onBrowseClick != null) {
            Box(Modifier.width(1.dp).height(18.dp).background(palette.separator))
            val browseInteraction = remember { MutableInteractionSource() }
            val browseHovered by browseInteraction.collectIsHoveredAsState()
            var browseFocused by remember { mutableStateOf(false) }
            val showBrowseFocus = isKeyboardFocusVisible(browseFocused)
            TopBarTooltip(text = browseLabel) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(TopBarInnerIconShape)
                        .background(if (browseHovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                        .then(if (showBrowseFocus) Modifier.border(2.dp, palette.accent, TopBarInnerIconShape) else Modifier)
                        .hoverable(browseInteraction)
                        .onFocusChanged { browseFocused = it.isFocused }
                        .semantics { contentDescription = browseLabel }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onBrowseClick),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Explore,
                        contentDescription = null,
                        tint = if (browseHovered) palette.textPrimary else palette.textSecondary,
                        modifier = Modifier.size(18.dp),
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
    val showFocus = isKeyboardFocusVisible(focused)

    val contentTint = when {
        active -> palette.accent
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val bg = when {
        active && hovered -> palette.surfaceHover
        active -> palette.surfaceRaised
        hovered -> palette.surfaceHover.copy(alpha = 0.72f)
        else -> Color.Transparent
    }
    val borderModifier = if (showFocus) {
        Modifier.border(2.dp, palette.accent, TopBarButtonShape)
    } else {
        Modifier
    }

    TopBarTooltip(text = tooltip) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(TopBarButtonShape)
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
                        .padding(top = 7.dp, end = 7.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(palette.accent),
                )
            }
        }
    }
}
