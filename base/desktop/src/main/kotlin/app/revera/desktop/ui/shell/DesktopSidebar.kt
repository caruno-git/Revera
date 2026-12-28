/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal val SidebarExpandedDefaultWidth = 248.dp
internal val SidebarCollapsedWidth = 72.dp
internal val SidebarItemShape = RoundedCornerShape(10.dp)
internal val SidebarChipShape = RoundedCornerShape(10.dp)
internal val SidebarIconButtonShape = RoundedCornerShape(8.dp)
internal val SidebarBadgeShape = RoundedCornerShape(8.dp)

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
    modifier: Modifier = Modifier,
    expandedWidthDp: Dp = SidebarExpandedDefaultWidth,
    instantResize: Boolean = false,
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
    val libraryLoading by services.library.libraryLoading.collectAsState()
    val whatsNew by services.library.whatsNew.collectAsState()
    val downloads by services.downloads.items.collectAsState()

    val collapsed = settings.sidebarCollapsed
    val animatedWidth by animateDpAsState(
        targetValue = if (collapsed) SidebarCollapsedWidth else expandedWidthDp,
        animationSpec = if (palette.liteGpuMode || instantResize) {
            snap()
        } else {
            tween(durationMillis = 180, easing = ReveraEaseOut)
        },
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
    val isHomeSelected = route is DesktopRoute.Home
    val isSearchSelected = route is DesktopRoute.Search
    val isLibrarySelected = route is DesktopRoute.Library
    val showDiscover = settings.showSidebarRecents ||
        settings.showSidebarLiveRadio ||
        settings.showSidebarWhatsNew ||
        settings.showSidebarRecap
    val separatorColor = if (palette.isAmoled) palette.border else palette.separator

    BoxWithConstraints(
        modifier = modifier
            .width(animatedWidth)
            .fillMaxHeight(),
    ) {
        // Switch cleanly to icon rail before width animates too narrow for text labels.
        val railCollapsed = collapsed || maxWidth < 168.dp

        Column(modifier = Modifier.fillMaxSize()) {
            if (palette.isImmersive) {
                SidebarImmersiveBrandBar(
                    collapsed = railCollapsed,
                    onBrandClick = { navigator.navigate(DesktopRoute.Home) },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 8.dp,
                        end = 8.dp,
                        top = if (palette.isImmersive) 2.dp else 10.dp,
                        bottom = 2.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SidebarNavItem(
                    label = strings.t("nav.home"),
                    icon = if (isHomeSelected) DesktopReveraIcons.HomeFilled else DesktopReveraIcons.Home,
                    selected = isHomeSelected,
                    collapsed = railCollapsed,
                    primary = true,
                    onClick = { navigator.navigate(DesktopRoute.Home) },
                )
                SidebarNavItem(
                    label = strings.t("search.title"),
                    icon = if (isSearchSelected) DesktopReveraIcons.SearchFilled else DesktopReveraIcons.Search,
                    selected = isSearchSelected,
                    collapsed = railCollapsed,
                    primary = true,
                    onClick = { navigator.requestSearchFocus() },
                )
                SidebarNavItem(
                    label = strings.t("nav.library"),
                    icon = if (isLibrarySelected) DesktopReveraIcons.LibraryFilled else DesktopReveraIcons.Library,
                    selected = isLibrarySelected,
                    collapsed = railCollapsed,
                    primary = true,
                    onClick = { navigator.navigate(DesktopRoute.Library()) },
                )
            }

            if (showDiscover) {
                SidebarDiscoverBlock(
                    collapsed = railCollapsed,
                    currentRoute = currentRoute,
                    settings = settings,
                    whatsNewUnseen = whatsNew.unseenCount,
                    navigator = navigator,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (railCollapsed) 14.dp else 12.dp,
                        vertical = 6.dp,
                    )
                    .height(1.dp)
                    .background(separatorColor),
            )

            ClassicLibraryCardHeader(
                collapsed = railCollapsed,
                librarySelected = isLibrarySelected,
                onOpenLibrary = { navigator.navigate(DesktopRoute.Library()) },
                onToggleCollapse = toggleCollapse,
                onCreatePlaylist = { navigator.openCreatePlaylistDialog() },
            )

            if (!railCollapsed) {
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
                )
            }

            SidebarLibraryMediaList(
                filter = if (railCollapsed) SidebarLibraryFilter.ALL else activeFilter,
                searchQuery = if (railCollapsed) "" else searchQuery.trim(),
                playlists = orderedPlaylists,
                savedArtists = savedArtists,
                savedAlbums = savedAlbums,
                savedPodcasts = savedPodcasts,
                pinnedUris = pinnedUriSet,
                likedCount = likedTracks.size,
                localTracksCount = localLibrary.tracks.size,
                downloadsCount = completedDownloadsCount,
                downloadBadge = downloadBadge,
                libraryLoading = libraryLoading,
                collapsed = railCollapsed,
                isClassicCard = true,
                currentRoute = currentRoute,
                services = services,
                navigator = navigator,
                scope = scope,
                onCreatePlaylist = { navigator.openCreatePlaylistDialog() },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        }
    }
}
