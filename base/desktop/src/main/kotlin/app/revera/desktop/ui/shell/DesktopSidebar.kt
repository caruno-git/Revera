/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.DesktopLibraryTab
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val SidebarExpandedWidth = 248.dp
private val SidebarCollapsedWidth = 72.dp
internal val SidebarItemShape = RoundedCornerShape(10.dp)
internal val SidebarBadgeShape = RoundedCornerShape(10.dp)

internal data class SidebarBadge(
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
    expandedWidthDp: Dp = SidebarExpandedWidth,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val settings by services.settings.settings.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val playlists by services.library.playlists.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val localLibrary by services.library.localLibrary.collectAsState()
    val whatsNew by services.library.whatsNew.collectAsState()
    val downloads by services.downloads.items.collectAsState()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()

    val collapsed = settings.sidebarCollapsed
    // Animate only collapse/expand fraction so manual resize drags snap immediately with zero lag.
    val expandFraction by animateFloatAsState(
        targetValue = if (collapsed) 0f else 1f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 190),
        label = "sidebarExpandFraction",
    )
    val width = lerp(SidebarCollapsedWidth, expandedWidthDp, expandFraction)

    val downloadBadge = remember(downloads, palette) {
        val activeCount = downloads.count { item ->
            item.state == DesktopDownloadState.QUEUED ||
                item.state == DesktopDownloadState.RESOLVING ||
                item.state == DesktopDownloadState.DOWNLOADING ||
                item.state == DesktopDownloadState.TAGGING
        }
        val failedCount = downloads.count { it.state == DesktopDownloadState.FAILED }
        when {
            activeCount > 0 -> SidebarBadge(activeCount.toString(), palette.surfaceHover, palette.textPrimary)
            failedCount > 0 -> SidebarBadge(
                failedCount.toString(),
                palette.destructive,
                readableInkOn(palette.destructive),
            )
            else -> null
        }
    }
    val completedDownloadsCount = remember(downloads) {
        downloads.count { it.state == DesktopDownloadState.COMPLETED }
    }

    val pinnedUriSet = remember(settings.pinnedPlaylistUris) { settings.pinnedPlaylistUris.toSet() }
    val orderedPlaylists = remember(playlists, pinnedUriSet) {
        playlists.sortedByDescending { it.pinned || it.uri in pinnedUriSet }
    }

    val toggleCollapse: () -> Unit = {
        scope.launch {
            try {
                services.settings.update { it.copy(sidebarCollapsed = !it.sidebarCollapsed) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopSidebar", "Failed to save sidebar state: ${e.message}", e)
            }
        }
    }

    val togglePlaylistsCollapsed: () -> Unit = {
        scope.launch {
            try {
                services.settings.update { it.copy(playlistsSectionCollapsed = !it.playlistsSectionCollapsed) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopSidebar", "Failed to save playlists collapse state: ${e.message}", e)
            }
        }
    }

    val route = currentRoute
    val isLibrarySelected = route is DesktopRoute.Library && route.tab != DesktopLibraryTab.LIKED
    val showDiscover = settings.showSidebarWhatsNew ||
        settings.showSidebarLiveRadio ||
        settings.showSidebarRecents ||
        settings.showSidebarRecap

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

        // Primary music navigation.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            SidebarNavItem(
                label = strings.t("nav.home"),
                icon = DesktopReveraIcons.Home,
                selected = currentRoute is DesktopRoute.Home,
                collapsed = collapsed,
                primary = true,
                onClick = { navigator.navigate(DesktopRoute.Home) },
            )
            SidebarNavItem(
                label = strings.t("nav.library"),
                icon = DesktopReveraIcons.Library,
                selected = isLibrarySelected,
                collapsed = collapsed,
                primary = true,
                onClick = { navigator.navigate(DesktopRoute.Library()) },
            )
        }

        if (showDiscover) {
            // Optional discovery shortcuts.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Spacer(Modifier.height(if (collapsed) 4.dp else 8.dp))
                if (!collapsed) {
                    SidebarSectionLabel(strings.t("nav.discover"))
                }
                if (settings.showSidebarWhatsNew) {
                    val whatsNewLabel = strings.t("nav.whats_new")
                    val whatsNewA11y = if (whatsNew.unseenCount > 0) {
                        strings.tf("topbar.whats_new_unread", whatsNew.unseenCount)
                    } else {
                        whatsNewLabel
                    }
                    SidebarNavItem(
                        label = whatsNewLabel,
                        icon = Icons.Rounded.Notifications,
                        selected = currentRoute is DesktopRoute.WhatsNew,
                        collapsed = collapsed,
                        primary = false,
                        showUnreadDot = whatsNew.unseenCount > 0,
                        accessibilityLabel = whatsNewA11y,
                        onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
                    )
                }
                if (settings.showSidebarLiveRadio) {
                    SidebarNavItem(
                        label = strings.t("nav.live_radio"),
                        icon = DesktopReveraIcons.Radio,
                        selected = currentRoute is DesktopRoute.LiveRadio,
                        collapsed = collapsed,
                        primary = false,
                        onClick = { navigator.navigate(DesktopRoute.LiveRadio) },
                    )
                }
                if (settings.showSidebarRecents) {
                    SidebarNavItem(
                        label = strings.t("nav.recents"),
                        icon = Icons.Rounded.History,
                        selected = currentRoute is DesktopRoute.Recents,
                        collapsed = collapsed,
                        primary = false,
                        onClick = { navigator.navigate(DesktopRoute.Recents) },
                    )
                }
                if (settings.showSidebarRecap) {
                    SidebarNavItem(
                        label = strings.t("nav.recap"),
                        icon = Icons.Rounded.Insights,
                        selected = currentRoute is DesktopRoute.Recap,
                        collapsed = collapsed,
                        primary = false,
                        onClick = { navigator.navigate(DesktopRoute.Recap) },
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .height(0.5.dp)
                .background(palette.separator),
        )

        SidebarPlaylistsSection(
            playlists = orderedPlaylists,
            pinnedUris = pinnedUriSet,
            likedCount = likedTracks.size,
            localTracksCount = localLibrary.tracks.size,
            downloadsCount = completedDownloadsCount,
            downloadBadge = downloadBadge,
            collapsed = collapsed,
            playlistsCollapsed = settings.playlistsSectionCollapsed,
            onTogglePlaylistsCollapsed = togglePlaylistsCollapsed,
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
            settingsSelected = currentRoute is DesktopRoute.Settings,
            collapsed = collapsed,
            services = services,
            onAccountClick = onOpenAccountSwitcher,
            onSettingsClick = { navigator.navigate(DesktopRoute.Settings) },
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
    val strings = LocalReveraStrings.current
    val toggleInteraction = remember { MutableInteractionSource() }
    val toggleHovered by toggleInteraction.collectIsHoveredAsState()
    var toggleFocused by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.SpaceBetween,
    ) {
        if (!collapsed) {
            var brandFocused by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .clip(SidebarItemShape)
                    .then(
                        if (brandFocused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape)
                        else Modifier,
                    )
                    .onFocusChanged { brandFocused = it.isFocused }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(
                        pressedScale = 0.96f,
                        liteGpuMode = palette.liteGpuMode,
                        onClick = onBrandClick,
                    )
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                DesktopReveraBrandLogo(
                    accent = palette.accent,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    text = "Revera",
                    color = palette.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val toggleLabel = if (collapsed) strings.t("nav.expand_sidebar") else strings.t("nav.collapse_sidebar")
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(if (toggleHovered) Color.White.copy(alpha = 0.10f) else Color.Transparent)
                .then(
                    if (toggleFocused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                    else Modifier,
                )
                .hoverable(toggleInteraction)
                .onFocusChanged { toggleFocused = it.isFocused }
                .semantics { contentDescription = toggleLabel }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(
                    pressedScale = 0.92f,
                    liteGpuMode = palette.liteGpuMode,
                    onClick = onToggleCollapse,
                ),
        ) {
            ReveraGlyphSwap(
                targetState = collapsed,
                liteGpuMode = palette.liteGpuMode,
            ) { isCollapsed ->
                Icon(
                    imageVector = if (isCollapsed) Icons.Rounded.Menu else Icons.AutoMirrored.Rounded.MenuOpen,
                    contentDescription = null,
                    tint = if (toggleHovered) palette.textPrimary else palette.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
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
        text = text,
        color = palette.textSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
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
    primary: Boolean,
    onClick: () -> Unit,
    showUnreadDot: Boolean = false,
    accessibilityLabel: String = label,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> Color.White.copy(alpha = 0.12f)
            hovered -> Color.White.copy(alpha = 0.06f)
            else -> Color.Transparent
        },
        animationSpec = tween(if (palette.liteGpuMode) 0 else 140),
        label = "sidebarNavBg",
    )
    val iconTint = when {
        selected || hovered -> palette.textPrimary
        primary -> palette.textPrimary.copy(alpha = 0.85f)
        else -> palette.textSecondary
    }
    val labelColor = when {
        selected || hovered -> palette.textPrimary
        primary -> palette.textPrimary.copy(alpha = 0.88f)
        else -> palette.textSecondary
    }
    val rowHeight = if (primary) 38.dp else 32.dp
    val surfaceModifier = Modifier
        .clip(SidebarItemShape)
        .background(bgColor)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(rowHeight)
            .then(surfaceModifier)
            .then(
                if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape)
                else Modifier,
            )
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = accessibilityLabel
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(
                pressedScale = 0.97f,
                liteGpuMode = palette.liteGpuMode,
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
                    modifier = Modifier.size(if (primary) 20.dp else 18.dp),
                )
                if (showUnreadDot) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 12.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(palette.textPrimary),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(if (primary) 19.dp else 17.dp),
                )
                Text(
                    text = label,
                    color = labelColor,
                    fontSize = if (primary) 14.sp else 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else if (primary) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (showUnreadDot) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(palette.textPrimary),
                    )
                }
            }
        }
    }
}
