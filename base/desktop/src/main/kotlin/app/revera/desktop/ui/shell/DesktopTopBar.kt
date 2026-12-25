/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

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
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Lyrics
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    val authState by services.auth.state.collectAsState()

    var draftQuery by remember { mutableStateOf("") }
    var searchFocused by remember { mutableStateOf(false) }

    LaunchedEffect(currentRoute, searchState.query) {
        if (!searchFocused && currentRoute is DesktopRoute.Search && searchState.query != draftQuery) {
            draftQuery = searchState.query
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
            .height(54.dp)
            .background(Color.Transparent)
            .padding(horizontal = 16.dp),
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
            TopBarSearchPill(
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

        TopBarActionIconButton(
            label = if (whatsNew.unseenCount > 0) "What's New (${whatsNew.unseenCount} unread)" else "What's New",
            icon = Icons.Rounded.Notifications,
            active = currentRoute is DesktopRoute.WhatsNew,
            showUnreadDot = whatsNew.unseenCount > 0,
            onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
        )
        TopBarActionIconButton(
            label = "Friend Activity panel",
            icon = DesktopReveraIcons.Friends,
            active = activePanel == DesktopRightPanel.FRIENDS,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.FRIENDS) },
        )
        TopBarActionIconButton(
            label = "Lyrics panel",
            icon = Icons.Rounded.Lyrics,
            active = activePanel == DesktopRightPanel.LYRICS,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.LYRICS) },
        )
        TopBarActionIconButton(
            label = "Queue panel",
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            active = activePanel == DesktopRightPanel.QUEUE,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.QUEUE) },
        )
        TopBarActionIconButton(
            label = "Audio and DSP panel",
            icon = Icons.Rounded.Equalizer,
            active = activePanel == DesktopRightPanel.DSP,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.DSP) },
        )
        TopBarActionIconButton(
            label = "Devices and Jam panel",
            icon = DesktopReveraIcons.Devices,
            active = activePanel == DesktopRightPanel.DEVICES,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.DEVICES) },
        )

        TopBarAccountTrigger(authState = authState, services = services, onClick = onOpenAccountSwitcher)
    }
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
    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = CircleShape,
            tint = if (enabled) palette.glassFill else palette.glassFill.copy(alpha = 0.35f),
            hovered = hovered && enabled,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        val bg = when {
            !enabled -> Color.Black.copy(alpha = 0.22f)
            hovered -> Color.White.copy(alpha = 0.14f)
            else -> Color.Black.copy(alpha = 0.42f)
        }
        Modifier.clip(CircleShape).background(bg)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .then(surfaceModifier)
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

@Composable
private fun TopBarSearchPill(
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

    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = CircleShape,
            tint = if (focused) palette.glassFill else palette.glassFill.copy(alpha = 0.58f),
            hovered = hovered || focused,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        val bgColor = if (focused || hovered) palette.surfaceHover else palette.surfaceRaised
        Modifier.clip(CircleShape).background(bgColor)
    }

    Row(
        modifier = modifier
            .height(36.dp)
            .then(surfaceModifier)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), CircleShape) else Modifier)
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
                    text = "What do you want to play?",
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
        } else if (!focused) {
            Text(
                text = "Ctrl+K",
                color = palette.textMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(TopBarKeycapShape)
                    .background(Color.White.copy(alpha = 0.08f))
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

    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(CircleShape)
            .background(if (hovered) palette.warning.copy(alpha = 0.24f) else palette.warning.copy(alpha = 0.15f))
            .hoverable(interaction)
            .semantics { contentDescription = "Lite GPU mode enabled. Open settings" }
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
        Icon(imageVector = Icons.Rounded.Memory, contentDescription = null, tint = palette.warning, modifier = Modifier.size(13.dp))
        Text(text = "Lite GPU", color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun TopBarActionIconButton(
    label: String,
    icon: ImageVector,
    active: Boolean,
    onClick: () -> Unit,
    showUnreadDot: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val tint = when {
        active -> palette.accent
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = CircleShape,
            tint = if (active) palette.accent.copy(alpha = 0.20f) else palette.glassFill.copy(alpha = 0.45f),
            hovered = hovered || active,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        val bg = when {
            active -> Color.White.copy(alpha = 0.13f)
            hovered -> Color.White.copy(alpha = 0.09f)
            else -> Color.Transparent
        }
        Modifier.clip(CircleShape).background(bg)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .then(surfaceModifier)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.55f), CircleShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label; selected = active }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        if (showUnreadDot) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp).size(7.dp).clip(CircleShape).background(palette.accent))
        } else if (active) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(4.dp).clip(CircleShape).background(palette.accent))
        }
    }
}

@Composable
private fun TopBarAccountTrigger(
    authState: DesktopAuthState,
    services: DesktopAppServices,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val connected = authState as? DesktopAuthState.Connected
    val avatarBitmap = rememberDesktopArtwork(coverUrl = connected?.avatarUrl, services = services)
    val initial = connected?.accountName?.trim()?.firstOrNull()?.uppercaseChar()?.toString()
    val accentBg = if (connected != null) palette.accent else palette.surfaceRaised
    val label = if (connected != null) "Account: ${connected.accountName}. Open account switcher" else "Open account switcher"
    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(CircleShape, palette.glassFill.copy(alpha = 0.65f), hovered = hovered, liteGpuMode = palette.liteGpuMode)
    } else {
        Modifier.clip(CircleShape).background(if (hovered) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.35f))
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .then(surfaceModifier)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.65f), CircleShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        AccountAvatarBadge(bitmap = avatarBitmap, initial = initial, accentColor = accentBg, sizeDp = 28)
    }
}
