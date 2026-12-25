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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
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
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val TopBarSearchShape = RoundedCornerShape(10.dp)
private val TopBarActionShape = RoundedCornerShape(8.dp)
private val TopBarTooltipShape = RoundedCornerShape(6.dp)
private val TopBarKeycapShape = RoundedCornerShape(5.dp)

@Composable
fun DesktopTopBar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenAccountSwitcher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val canGoBack by navigator.canGoBack.collectAsState()
    val canGoForward by navigator.canGoForward.collectAsState()
    val activePanel by navigator.rightPanel.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val searchState by services.library.searchState.collectAsState()
    val whatsNew by services.library.whatsNew.collectAsState()

    var draftQuery by remember { mutableStateOf("") }
    var searchFocused by remember { mutableStateOf(false) }

    LaunchedEffect(currentRoute, searchState.query) {
        if (searchFocused) return@LaunchedEffect
        draftQuery = if (currentRoute is DesktopRoute.Search) {
            searchState.query
        } else {
            ""
        }
    }

    LaunchedEffect(draftQuery) {
        val trimmed = draftQuery.trim()
        if (trimmed.isEmpty() || !searchFocused) return@LaunchedEffect
        delay(240L)
        try {
            services.library.search(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopTopBar", "Quick search failed: ${e.message}", e)
        }
    }

    val submitSearch: () -> Unit = {
        val trimmed = draftQuery.trim()
        navigator.navigate(DesktopRoute.Search(initialQuery = trimmed))
        if (trimmed.isNotEmpty()) {
            scope.launch {
                try {
                    services.library.search(trimmed)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    services.logger.warn("DesktopTopBar", "Search submit failed: ${e.message}", e)
                }
            }
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(Color.Transparent)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TopBarHistoryButton(
            icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            label = "Back (Alt+Left)",
            enabled = canGoBack,
            onClick = { navigator.back() },
        )
        TopBarHistoryButton(
            icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            label = "Forward (Alt+Right)",
            enabled = canGoForward,
            onClick = { navigator.forward() },
        )

        Box(
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            TopBarSearchInput(
                query = draftQuery,
                focused = searchFocused,
                onFocusedChange = { searchFocused = it },
                onQueryChange = { next ->
                    draftQuery = next
                    if (next.isNotBlank() && currentRoute !is DesktopRoute.Search) {
                        navigator.navigate(DesktopRoute.Search(initialQuery = next))
                    }
                },
                onSubmit = submitSearch,
                onClear = { draftQuery = "" },
                modifier = Modifier.fillMaxWidth().widthIn(min = 180.dp, max = 420.dp),
            )
        }

        if (settings.liteGpuMode) {
            LiteGpuIndicatorChip(onClick = { navigator.navigate(DesktopRoute.Settings) })
        }

        val whatsNewTooltip = if (whatsNew.unseenCount > 0) {
            "What's New (${whatsNew.unseenCount} unread)"
        } else {
            "What's New"
        }
        TopBarActionButton(
            text = "Updates",
            tooltip = whatsNewTooltip,
            icon = Icons.Rounded.Notifications,
            active = currentRoute is DesktopRoute.WhatsNew,
            showUnreadDot = whatsNew.unseenCount > 0,
            onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
        )
        TopBarActionButton(
            text = "Friends",
            tooltip = "Friend Activity",
            icon = DesktopReveraIcons.Friends,
            active = activePanel == DesktopRightPanel.FRIENDS,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.FRIENDS) },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopBarTooltip(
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
private fun TopBarHistoryButton(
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
        !enabled -> palette.textMuted.copy(alpha = 0.40f)
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val bg = when {
        !enabled -> Color.Transparent
        hovered -> Color.White.copy(alpha = 0.12f)
        palette.isImmersive -> Color.White.copy(alpha = 0.06f)
        else -> Color.White.copy(alpha = 0.07f)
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
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun TopBarSearchInput(
    query: String,
    focused: Boolean,
    onFocusedChange: (Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focusRequester = remember { FocusRequester() }

    val bgColor = when {
        focused || hovered -> Color.White.copy(alpha = if (palette.isImmersive) 0.14f else 0.13f)
        palette.isImmersive -> Color.White.copy(alpha = 0.08f)
        else -> palette.surfaceRaised
    }
    val borderModifier = if (focused) {
        Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), TopBarSearchShape)
    } else {
        Modifier.border(1.dp, palette.border, TopBarSearchShape)
    }

    Row(
        modifier = modifier
            .height(36.dp)
            .clip(TopBarSearchShape)
            .background(bgColor)
            .then(borderModifier)
            .clickable(interactionSource = interaction, indication = null) {
                runCatching { focusRequester.requestFocus() }
            }
            .padding(horizontal = 12.dp),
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
                    text = "Search music, artists, local files\u2026",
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
                textStyle = TextStyle(color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Normal),
                cursorBrush = SolidColor(palette.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { onFocusedChange(it.isFocused) }
                    .semantics { contentDescription = "Search music, artists, local files" }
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
            TopBarTooltip(text = "Clear search (Esc)") {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (clearHovered) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                        .hoverable(clearInteraction)
                        .semantics { contentDescription = "Clear search" }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(
                            pressedScale = 0.90f,
                            liteGpuMode = palette.liteGpuMode,
                            onClick = onClear,
                        ),
                ) {
                    Icon(imageVector = Icons.Rounded.Close, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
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
                    .background(palette.surfaceRaised)
                    .border(1.dp, palette.border, TopBarKeycapShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun LiteGpuIndicatorChip(onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    TopBarTooltip(text = "Lite GPU mode enabled. Open Settings") {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(TopBarActionShape)
                .background(if (hovered) palette.warning.copy(alpha = 0.24f) else palette.warning.copy(alpha = 0.15f))
                .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), TopBarActionShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = "Lite GPU mode enabled. Open Settings" }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(
                    pressedScale = 0.95f,
                    liteGpuMode = palette.liteGpuMode,
                    onClick = onClick,
                )
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(imageVector = Icons.Rounded.Memory, contentDescription = null, tint = palette.warning, modifier = Modifier.size(14.dp))
            Text(text = "Lite GPU", color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun TopBarActionButton(
    text: String,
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
        focused -> Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), TopBarActionShape)
        active -> Modifier.border(1.dp, palette.accent.copy(alpha = 0.65f), TopBarActionShape)
        else -> Modifier
    }

    TopBarTooltip(text = tooltip) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(TopBarActionShape)
                .background(bg)
                .then(borderModifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = tooltip
                    selected = active
                }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = contentTint, modifier = Modifier.size(16.dp))
            Text(
                text = text,
                color = contentTint,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
            if (showUnreadDot) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(palette.accent))
            }
        }
    }
}
