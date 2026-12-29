/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopLibraryTab
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.look.DesktopLibrarySkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DesktopLibraryPage(
    route: DesktopRoute.Library,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val playlists by services.library.playlists.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val savedAlbums by services.library.savedAlbums.collectAsState()
    val savedArtists by services.library.savedArtists.collectAsState()
    val savedPodcasts by services.library.savedPodcasts.collectAsState()
    val libraryLoading by services.library.libraryLoading.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val authState by services.auth.state.collectAsState()

    var filterQuery by remember { mutableStateOf("") }
    var loadError by remember { mutableStateOf<String?>(null) }
    val activeTab = route.tab
    val pinnedSet = remember(settings.pinnedPlaylistUris) { settings.pinnedPlaylistUris.toSet() }

    LaunchedEffect(accountMode) {
        if (accountMode != DesktopAccountMode.NONE && playlists.isEmpty() && likedTracks.isEmpty() && savedAlbums.isEmpty()) {
            loadError = null
            try {
                services.library.refreshLibrary(force = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loadError = if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0443." else "Could not load your library."
            }
        }
    }

    val trimmedFilter = filterQuery.trim()
    val filteredPlaylists = remember(playlists, pinnedSet, trimmedFilter) {
        val base = if (trimmedFilter.isBlank()) playlists else playlists.filter { pl ->
            pl.name.contains(trimmedFilter, true) || (pl.owner?.contains(trimmedFilter, true) == true)
        }
        base.sortedByDescending { it.pinned || it.uri in pinnedSet }
    }
    val filteredLiked = remember(likedTracks, trimmedFilter) {
        if (trimmedFilter.isBlank()) likedTracks else likedTracks.filter { tr ->
            tr.title.contains(trimmedFilter, true) || tr.artist.contains(trimmedFilter, true) || tr.album.contains(trimmedFilter, true)
        }
    }
    val filteredAlbums = remember(savedAlbums, trimmedFilter) { filterMediaItems(savedAlbums, trimmedFilter) }
    val filteredArtists = remember(savedArtists, trimmedFilter) { filterMediaItems(savedArtists, trimmedFilter) }
    val filteredPodcasts = remember(savedPodcasts, trimmedFilter) { filterMediaItems(savedPodcasts, trimmedFilter) }

    val refreshLibraryAction: () -> Unit = {
        scope.launch {
            loadError = null
            try {
                services.library.refreshLibrary(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loadError = if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0443." else "Library refresh failed."
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.pageFill)
            .padding(start = 26.dp, end = 20.dp, top = 22.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(strings.t("library.title"), color = palette.textPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Spacer(Modifier.height(2.dp))
                Text(accountModeLabel(accountMode), color = palette.textSecondary, fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                HeroTooltip(text = strings.t("library.create_playlist")) {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.Add,
                        contentDescription = strings.t("library.create_playlist"),
                        onClick = { navigator.openCreatePlaylistDialog() },
                        size = 38.dp,
                        iconSize = 20.dp,
                    )
                }
                DesktopSearchInput(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = strings.t("library.filter_placeholder"),
                    modifier = Modifier.width(230.dp),
                )
                HeroTooltip(text = strings.t("common.refresh")) {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.Refresh,
                        contentDescription = strings.t("common.refresh"),
                        enabled = !libraryLoading && accountMode != DesktopAccountMode.NONE,
                        onClick = refreshLibraryAction,
                        size = 38.dp,
                        iconSize = 20.dp,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
        ) {
            DesktopLibraryTab.entries.forEach { tab ->
                val count = when (tab) {
                    DesktopLibraryTab.PLAYLISTS -> playlists.size
                    DesktopLibraryTab.LIKED -> likedTracks.size
                    DesktopLibraryTab.ALBUMS -> savedAlbums.size
                    DesktopLibraryTab.ARTISTS -> savedArtists.size
                    DesktopLibraryTab.PODCASTS -> savedPodcasts.size
                }
                DesktopFilterPill(
                    label = strings.libraryTabLabel(tab),
                    count = count.takeIf { it > 0 },
                    selected = activeTab == tab,
                    onClick = { navigator.navigate(DesktopRoute.Library(tab)) },
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        val rawEmpty = when (activeTab) {
            DesktopLibraryTab.PLAYLISTS -> playlists.isEmpty() && likedTracks.isEmpty()
            DesktopLibraryTab.LIKED -> likedTracks.isEmpty()
            DesktopLibraryTab.ALBUMS -> savedAlbums.isEmpty()
            DesktopLibraryTab.ARTISTS -> savedArtists.isEmpty()
            DesktopLibraryTab.PODCASTS -> savedPodcasts.isEmpty()
        }

        val isSignedIn = accountMode != DesktopAccountMode.NONE && authState is DesktopAuthState.Connected
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                accountMode == DesktopAccountMode.NONE && rawEmpty -> DesktopEmptyState(
                    title = strings.t("library.signin_title"),
                    detail = strings.t("library.signin_detail"),
                    actionLabel = strings.t("library.connect_account"),
                    onAction = onOpenWelcome,
                    secondaryActionLabel = strings.t("library.open_local_files"),
                    onSecondaryAction = { navigator.navigate(DesktopRoute.LocalFiles) },
                    icon = DesktopReveraIcons.Library,
                )

                loadError != null && rawEmpty -> DesktopErrorState(
                    title = strings.libraryTabLabel(activeTab),
                    message = loadError.orEmpty(),
                    onRetry = refreshLibraryAction,
                    retryLabel = strings.t("common.retry"),
                    secondaryLabel = strings.t("library.connect_account"),
                    onSecondary = onOpenWelcome,
                )

                (libraryLoading || authState is DesktopAuthState.LaunchingBrowser) && rawEmpty -> DesktopLibrarySkeleton()

                else -> when (activeTab) {
                    DesktopLibraryTab.PLAYLISTS -> PlaylistsGridView(
                        filteredPlaylists, likedTracks, playlists.isEmpty() && likedTracks.isEmpty(), trimmedFilter,
                        pinnedSet, accountMode, isSignedIn, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.LIKED -> LikedSongsView(
                        filteredLiked, likedTracks.isEmpty(), trimmedFilter, isSignedIn, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.ALBUMS -> MediaItemsGridView(
                        strings.t("library.tab_albums"), filteredAlbums, savedAlbums.isEmpty(), trimmedFilter, isSignedIn, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.ARTISTS -> MediaItemsGridView(
                        strings.t("library.tab_artists"), filteredArtists, savedArtists.isEmpty(), trimmedFilter, isSignedIn, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.PODCASTS -> MediaItemsGridView(
                        strings.t("library.tab_podcasts"), filteredPodcasts, savedPodcasts.isEmpty(), trimmedFilter, isSignedIn, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                }
            }
        }
    }
}

private fun ReveraStrings.libraryTabLabel(tab: DesktopLibraryTab): String = when (tab) {
    DesktopLibraryTab.PLAYLISTS -> t("library.tab_playlists")
    DesktopLibraryTab.LIKED -> t("library.tab_liked")
    DesktopLibraryTab.ALBUMS -> t("library.tab_albums")
    DesktopLibraryTab.ARTISTS -> t("library.tab_artists")
    DesktopLibraryTab.PODCASTS -> t("library.tab_podcasts")
}

private fun filterMediaItems(items: List<DesktopMediaItem>, query: String): List<DesktopMediaItem> {
    if (query.isBlank()) return items
    return items.filter { it.title.contains(query, true) || (it.subtitle?.contains(query, true) == true) }
}
