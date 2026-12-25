/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.DesktopLibraryTab
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal val SidebarExpandedDefaultWidth = 280.dp
internal val SidebarCollapsedWidth = 72.dp
internal val SidebarItemShape = RoundedCornerShape(8.dp)
internal val SidebarChipShape = RoundedCornerShape(999.dp)
internal val SidebarBadgeShape = RoundedCornerShape(10.dp)

internal enum class SidebarLibraryFilter {
    ALL,
    PLAYLISTS,
    ARTISTS,
    ALBUMS,
    PODCASTS,
}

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
    expandedWidthDp: Dp = SidebarExpandedDefaultWidth,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val settings by services.settings.settings.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val playlists by services.library.playlists.collectAsState()
    val savedArtists by services.library.savedArtists.collectAsState()
    val savedAlbums by services.library.savedAlbums.collectAsState()
    val savedPodcasts by services.library.savedPodcasts.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val localLibrary by services.library.localLibrary.collectAsState()
    val whatsNew by services.library.whatsNew.collectAsState()
    val downloads by services.downloads.items.collectAsState()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()

    val collapsed = settings.sidebarCollapsed
    val animatedWidth by animateDpAsState(
        targetValue = if (collapsed) SidebarCollapsedWidth else expandedWidthDp,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 180),
        label = "sidebarWidth",
    )

    var activeFilter by remember { mutableStateOf(SidebarLibraryFilter.ALL) }
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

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

    val route = currentRoute
    val isLibrarySelected = route is DesktopRoute.Library && route.tab != DesktopLibraryTab.LIKED
    val showDiscover = settings.showSidebarWhatsNew ||
        settings.showSidebarLiveRadio ||
        settings.showSidebarRecents ||
        settings.showSidebarRecap

    Column(
        modifier = modifier
            .width(animatedWidth)
            .fillMaxHeight(),
    ) {
        if (palette.isImmersive) {
            ImmersiveSidebarHeader(
                collapsed = collapsed,
                onToggleCollapse = toggleCollapse,
                onBrandClick = { navigator.navigate(DesktopRoute.Home) },
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                val homeSelected = currentRoute is DesktopRoute.Home
                SidebarNavItem(
                    label = strings.t("nav.home"),
                    icon = if (homeSelected) DesktopReveraIcons.HomeFilled else DesktopReveraIcons.Home,
                    selected = homeSelected,
                    collapsed = collapsed,
                    primary = true,
                    onClick = { navigator.navigate(DesktopRoute.Home) },
                )
                SidebarNavItem(
                    label = strings.t("nav.library"),
                    icon = if (isLibrarySelected) DesktopReveraIcons.LibraryFilled else DesktopReveraIcons.Library,
                    selected = isLibrarySelected,
                    collapsed = collapsed,
                    primary = true,
                    onClick = { navigator.navigate(DesktopRoute.Library()) },
                )
            }
            if (showDiscover) {
                SidebarDiscoverBlock(
                    collapsed = collapsed,
                    currentRoute = currentRoute,
                    settings = settings,
                    whatsNewUnseen = whatsNew.unseenCount,
                    navigator = navigator,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .height(0.5.dp)
                    .background(palette.separator),
            )
        } else {
            ClassicLibraryCardHeader(
                collapsed = collapsed,
                librarySelected = isLibrarySelected,
                onOpenLibrary = { navigator.navigate(DesktopRoute.Library()) },
                onToggleCollapse = toggleCollapse,
                onCreatePlaylist = { navigator.openCreatePlaylistDialog() },
            )
        }

        if (!collapsed) {
            SidebarFilterChipsRow(
                activeFilter = activeFilter,
                hasArtists = savedArtists.isNotEmpty(),
                hasAlbums = savedAlbums.isNotEmpty(),
                hasPodcasts = savedPodcasts.isNotEmpty(),
                onSelectFilter = { next ->
                    activeFilter = if (activeFilter == next) SidebarLibraryFilter.ALL else next
                },
            )
            SidebarQuickFilterBar(
                query = searchQuery,
                expanded = searchExpanded,
                onToggleExpand = {
                    if (searchExpanded) searchQuery = ""
                    searchExpanded = !searchExpanded
                },
                onQueryChange = { searchQuery = it },
                showDiscoverShortcuts = !palette.isImmersive && showDiscover,
                settings = settings,
                currentRoute = currentRoute,
                whatsNewUnseen = whatsNew.unseenCount,
                navigator = navigator,
            )
        }

        SidebarLibraryMediaList(
            filter = if (collapsed) SidebarLibraryFilter.ALL else activeFilter,
            searchQuery = if (collapsed) "" else searchQuery.trim(),
            playlists = orderedPlaylists,
            savedArtists = savedArtists,
            savedAlbums = savedAlbums,
            savedPodcasts = savedPodcasts,
            pinnedUris = pinnedUriSet,
            likedCount = likedTracks.size,
            localTracksCount = localLibrary.tracks.size,
            downloadsCount = completedDownloadsCount,
            downloadBadge = downloadBadge,
            collapsed = collapsed,
            isClassicCard = !palette.isImmersive,
            currentRoute = currentRoute,
            services = services,
            navigator = navigator,
            scope = scope,
            onCreatePlaylist = { navigator.openCreatePlaylistDialog() },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        )

        if (palette.isImmersive) {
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
}
