/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork

private val TopBarControlShape = RoundedCornerShape(8.dp)
private val TopBarKeycapShape = RoundedCornerShape(4.dp)

@Composable
fun DesktopTopBar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenAccountSwitcher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val canGoBack by navigator.canGoBack.collectAsState()
    val canGoForward by navigator.canGoForward.collectAsState()
    val activePanel by navigator.rightPanel.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val searchState by services.library.searchState.collectAsState()
    val authState by services.auth.state.collectAsState()

    val activeQuery = if (currentRoute is DesktopRoute.Search && searchState.query.isNotBlank()) {
        searchState.query
    } else {
        null
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(palette.page)
            .padding(horizontal = 14.dp),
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
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            TopBarSearchTrigger(
                activeQuery = activeQuery,
                onClick = { navigator.requestSearchFocus() },
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(min = 180.dp, max = 420.dp),
            )
        }

        if (settings.liteGpuMode) {
            LiteGpuIndicatorChip(
                onClick = { navigator.navigate(DesktopRoute.Settings) },
            )
        }

        TopBarPanelToggle(
            label = "Lyrics",
            icon = Icons.Rounded.Lyrics,
            active = activePanel == DesktopRightPanel.LYRICS,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.LYRICS) },
        )
        TopBarPanelToggle(
            label = "Queue",
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            active = activePanel == DesktopRightPanel.QUEUE,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.QUEUE) },
        )
        TopBarPanelToggle(
            label = "DSP",
            icon = Icons.Rounded.Equalizer,
            active = activePanel == DesktopRightPanel.DSP,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.DSP) },
        )
        TopBarPanelToggle(
            label = "Devices",
            icon = Icons.Rounded.Devices,
            active = activePanel == DesktopRightPanel.DEVICES,
            onClick = { navigator.toggleRightPanel(DesktopRightPanel.DEVICES) },
        )

        TopBarAccountTrigger(
            authState = authState,
            services = services,
            onClick = onOpenAccountSwitcher,
        )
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
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val background = when {
        !enabled -> palette.surface.copy(alpha = 0.45f)
        hovered -> palette.surfaceHover
        else -> palette.surface
    }
    val tint = when {
        !enabled -> palette.textMuted.copy(alpha = 0.45f)
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(TopBarControlShape)
            .background(background)
            .border(
                width = if (focused && enabled) 1.5.dp else 1.dp,
                color = if (focused && enabled) palette.accent else palette.border.copy(alpha = if (enabled) 1f else 0.5f),
                shape = TopBarControlShape,
            )
            .semantics { contentDescription = label }
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun TopBarSearchTrigger(
    activeQuery: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = modifier
            .height(34.dp)
            .clip(TopBarControlShape)
            .background(if (hovered) palette.surfaceRaised else palette.surface)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) palette.accent else palette.border,
                shape = TopBarControlShape,
            )
            .semantics {
                contentDescription = "Search tracks, albums, local files. Shortcut Ctrl+K"
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = if (hovered || activeQuery != null) palette.textPrimary else palette.textMuted,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = activeQuery ?: "Search tracks, albums, local files...",
            color = if (activeQuery != null) palette.textPrimary else palette.textMuted,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "Ctrl+K",
            color = palette.textSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(TopBarKeycapShape)
                .background(palette.surfaceRaised)
                .border(1.dp, palette.border, TopBarKeycapShape)
                .padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun LiteGpuIndicatorChip(
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(TopBarControlShape)
            .background(if (hovered) palette.surfaceHover else palette.surfaceRaised)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) palette.accent else palette.warning.copy(alpha = 0.65f),
                shape = TopBarControlShape,
            )
            .semantics { contentDescription = "Lite GPU mode enabled. Open settings" }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Memory,
            contentDescription = null,
            tint = palette.warning,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = "Lite GPU",
            color = palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun TopBarPanelToggle(
    label: String,
    icon: ImageVector,
    active: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val bg = when {
        active -> palette.surfaceRaised
        hovered -> palette.surfaceHover
        else -> Color.Transparent
    }
    val borderColor = when {
        focused -> palette.accent
        active -> palette.accent.copy(alpha = 0.7f)
        hovered -> palette.border
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(TopBarControlShape)
            .background(bg)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = borderColor,
                shape = TopBarControlShape,
            )
            .semantics {
                contentDescription = "$label panel"
                selected = active
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch,
                onClick = onClick,
            )
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) palette.accent else if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            color = if (active || hovered) palette.textPrimary else palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun TopBarAccountTrigger(
    authState: DesktopAuthState,
    services: DesktopAppServices,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val connected = authState as? DesktopAuthState.Connected
    val avatarUrl = connected?.avatarUrl
    val avatarBitmap = rememberDesktopArtwork(coverUrl = avatarUrl, services = services)
    val initial = connected?.accountName?.trim()?.firstOrNull()?.uppercaseChar()?.toString()
    val accentBg = if (connected != null) palette.accent else palette.surfaceRaised
    val label = if (connected != null) {
        "Account: ${connected.accountName}. Open account switcher"
    } else {
        "Open account switcher"
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> palette.accent
                    hovered -> palette.textSecondary
                    else -> palette.border
                },
                shape = CircleShape,
            )
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        AccountAvatarBadge(
            bitmap = avatarBitmap,
            initial = initial,
            accentColor = accentBg,
            sizeDp = 30,
        )
    }
}
