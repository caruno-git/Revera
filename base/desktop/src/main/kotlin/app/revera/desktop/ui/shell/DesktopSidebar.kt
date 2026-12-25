/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuOpen
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.DesktopLibraryTab
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val SidebarExpandedWidth = 244.dp
private val SidebarCollapsedWidth = 70.dp
internal val SidebarItemShape = RoundedCornerShape(8.dp)
private val SidebarBadgeShape = RoundedCornerShape(10.dp)

private data class SidebarBadge(
    val text: String,
    val background: Color,
    val content: Color,
)

@Composable
fun DesktopSidebar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenAccountSwitcher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val settings by services.settings.settings.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val playlists by services.library.playlists.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val whatsNew by services.library.whatsNew.collectAsState()
    val downloads by services.downloads.items.collectAsState()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()

    val collapsed = settings.sidebarCollapsed
    val targetWidth = if (collapsed) SidebarCollapsedWidth else SidebarExpandedWidth
    val width by animateDpAsState(
        targetValue = targetWidth,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 180),
        label = "sidebarWidth",
    )

    val downloadBadge = remember(downloads, palette) {
        val activeCount = downloads.count { item ->
            item.state == DesktopDownloadState.QUEUED ||
                item.state == DesktopDownloadState.RESOLVING ||
                item.state == DesktopDownloadState.DOWNLOADING ||
                item.state == DesktopDownloadState.TAGGING
        }
        val failedCount = downloads.count { it.state == DesktopDownloadState.FAILED }
        when {
            activeCount > 0 -> SidebarBadge(activeCount.toString(), palette.accent, palette.onAccent)
            failedCount > 0 -> SidebarBadge(failedCount.toString(), palette.destructive, Color.White)
            else -> null
        }
    }

    val whatsNewBadge = remember(whatsNew.unseenCount, palette.accent, palette.onAccent) {
        if (whatsNew.unseenCount > 0) {
            SidebarBadge(
                text = if (whatsNew.unseenCount > 99) "99+" else whatsNew.unseenCount.toString(),
                background = palette.accent,
                content = palette.onAccent,
            )
        } else {
            null
        }
    }

    val pinnedUriSet = remember(settings.pinnedPlaylistUris) { settings.pinnedPlaylistUris.toSet() }
    val orderedPlaylists = remember(playlists, pinnedUriSet) {
        playlists.sortedByDescending { it.pinned || it.uri in pinnedUriSet }
    }

    val toggleCollapse: () -> Unit = {
        scope.launch {
            try {
                services.settings.update { it.copy(sidebarCollapsed = !collapsed) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopSidebar", "Failed to save sidebar state: ${e.message}", e)
            }
        }
    }

    val route = currentRoute
    val isLibrarySelected = route is DesktopRoute.Library && route.tab != DesktopLibraryTab.LIKED

    Column(
        modifier = modifier
            .width(width)
            .fillMaxHeight(),
    ) {
        SidebarHeader(
            collapsed = collapsed,
            onToggleCollapse = toggleCollapse,
            onBrandClick = { navigator.navigate(DesktopRoute.Home) },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SidebarNavItem(
                label = "Home",
                icon = Icons.Rounded.Home,
                selected = currentRoute is DesktopRoute.Home,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.Home) },
            )
            SidebarNavItem(
                label = "Search",
                icon = Icons.Rounded.Search,
                selected = currentRoute is DesktopRoute.Search,
                collapsed = collapsed,
                shortcutHint = "Ctrl+K",
                onClick = { navigator.requestSearchFocus() },
            )
            SidebarNavItem(
                label = "What's New",
                icon = Icons.Rounded.Notifications,
                selected = currentRoute is DesktopRoute.WhatsNew,
                collapsed = collapsed,
                badge = whatsNewBadge,
                onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
            )
            SidebarNavItem(
                label = "Live Radio",
                icon = Icons.Rounded.Radio,
                selected = currentRoute is DesktopRoute.LiveRadio,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.LiveRadio) },
            )
            SidebarNavItem(
                label = "Recents",
                icon = Icons.Rounded.History,
                selected = currentRoute is DesktopRoute.Recents,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.Recents) },
            )
            SidebarNavItem(
                label = "Recap",
                icon = Icons.Rounded.Insights,
                selected = currentRoute is DesktopRoute.Recap,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.Recap) },
            )

            Spacer(Modifier.height(if (collapsed) 6.dp else 10.dp))
            if (!collapsed) {
                SidebarSectionLabel("Library")
            }

            SidebarNavItem(
                label = "Your Library",
                icon = Icons.Rounded.LibraryMusic,
                selected = isLibrarySelected,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.Library()) },
            )
            SidebarNavItem(
                label = "Local Files",
                icon = Icons.Rounded.Folder,
                selected = currentRoute is DesktopRoute.LocalFiles,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.LocalFiles) },
            )
            SidebarNavItem(
                label = "Downloads",
                icon = Icons.Rounded.Download,
                selected = currentRoute is DesktopRoute.Downloads,
                collapsed = collapsed,
                badge = downloadBadge,
                onClick = { navigator.navigate(DesktopRoute.Downloads) },
            )
            SidebarNavItem(
                label = "Extensions",
                icon = Icons.Rounded.Extension,
                selected = currentRoute is DesktopRoute.Extensions,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.Extensions) },
            )
            SidebarNavItem(
                label = "Settings",
                icon = Icons.Rounded.Settings,
                selected = currentRoute is DesktopRoute.Settings,
                collapsed = collapsed,
                onClick = { navigator.navigate(DesktopRoute.Settings) },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .height(1.dp)
                .background(palette.separator),
        )

        SidebarPlaylistsSection(
            playlists = orderedPlaylists,
            pinnedUris = pinnedUriSet,
            likedCount = likedTracks.size,
            collapsed = collapsed,
            currentRoute = currentRoute,
            services = services,
            navigator = navigator,
            scope = scope,
            onCreatePlaylist = { navigator.openCreatePlaylistDialog() },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        )

        SidebarAccountFooter(
            authState = authState,
            accountMode = accountMode,
            onboardingCompleted = settings.onboardingCompleted,
            collapsed = collapsed,
            services = services,
            onClick = onOpenAccountSwitcher,
        )
    }
}

@Composable
private fun SidebarHeader(
    collapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onBrandClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val toggleInteraction = remember { MutableInteractionSource() }
    val toggleHovered by toggleInteraction.collectIsHoveredAsState()
    val toggleFocused by toggleInteraction.collectIsFocusedAsState()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.SpaceBetween,
    ) {
        if (!collapsed) {
            val brandInteraction = remember { MutableInteractionSource() }
            val brandFocused by brandInteraction.collectIsFocusedAsState()
            Row(
                modifier = Modifier
                    .clip(SidebarItemShape)
                    .then(
                        if (brandFocused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape)
                        else Modifier,
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(
                        interactionSource = brandInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onBrandClick,
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                ReveraBrandMark(
                    accent = palette.accent,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = "Revera",
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val toggleLabel = if (collapsed) "Expand sidebar" else "Collapse sidebar"
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(if (toggleHovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                .then(
                    if (toggleFocused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                    else Modifier,
                )
                .semantics { contentDescription = toggleLabel }
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(
                    interactionSource = toggleInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onToggleCollapse,
                ),
        ) {
            Icon(
                imageVector = if (collapsed) Icons.Rounded.Menu else Icons.AutoMirrored.Rounded.MenuOpen,
                contentDescription = null,
                tint = if (toggleHovered) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun SidebarSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Text(
        text = text.uppercase(),
        color = palette.textMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.7.sp,
        maxLines = 1,
        modifier = modifier.padding(start = 10.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
    )
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    collapsed: Boolean,
    onClick: () -> Unit,
    shortcutHint: String? = null,
    badge: SidebarBadge? = null,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val background = when {
        selected -> Color.White.copy(alpha = 0.10f)
        hovered -> Color.White.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    val iconTint = when {
        selected -> palette.accent
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val labelColor = if (selected || hovered) palette.textPrimary else palette.textSecondary

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(SidebarItemShape)
            .background(background)
            .then(
                if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape)
                else Modifier,
            )
            .semantics {
                contentDescription = if (badge != null) "$label (${badge.text})" else label
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
    ) {
        if (collapsed) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(19.dp),
                )
                if (badge != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 5.dp, end = 12.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(badge.background),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = label,
                    color = labelColor,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (badge != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(SidebarBadgeShape)
                            .background(badge.background)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = badge.text,
                            color = badge.content,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 13.sp,
                        )
                    }
                } else if (shortcutHint != null) {
                    Text(
                        text = shortcutHint,
                        color = palette.textMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.07f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}
