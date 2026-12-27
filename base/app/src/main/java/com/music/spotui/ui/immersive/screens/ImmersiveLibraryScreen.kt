/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/LibraryScreen.kt and
 * app/src/main/java/com/music/bitchord/ui/screens/LibraryPhoneParts.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.YtmScreens
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.LibraryChip
import com.music.spotui.data.local.LibraryChips
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.MediaLibrary
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.LocalFilesPref
import com.music.spotui.data.preferences.isLibraryGridView
import com.music.spotui.data.preferences.setLibraryGridView
import com.music.spotui.di.YtmRuntime
import com.music.spotui.radio.RadioFeaturePref
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveSearchField
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.shell.ImmersiveBarAction
import com.music.spotui.ui.immersive.shell.ImmersiveLargeTitle
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.rememberTopBarCollapse
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.folderRoute
import com.music.spotui.ui.navigation.localPlaylistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.ui.screens.LOCAL_PLAYLIST_PREFIX
import com.music.spotui.ui.screens.LibraryCreateSheet
import com.music.spotui.ui.screens.LibraryItemSheet
import com.music.spotui.ui.viewmodel.LibraryViewModel

/** The chips under the title, in the Classic order; their logic is the shared [LibraryChips]. */
private val LibraryChipLabels = listOf(
    LibraryChip.PLAYLISTS to R.string.library_chip_playlists,
    LibraryChip.BY_ME to R.string.library_chip_by_me,
    LibraryChip.ARTISTS to R.string.library_chip_artists,
    LibraryChip.ALBUMS to R.string.library_chip_albums,
    LibraryChip.PODCASTS to R.string.library_chip_podcasts,
    LibraryChip.SONGS to R.string.library_chip_songs,
)

/** The library rows that hold songs rather than a playlist, for [LibraryChips.apply]. */
private val LIBRARY_SONG_IDS = setOf(
    Api.HomeCache.LIKED_SONGS_ID,
    YtmScreens.LIKED_MUSIC_URI,
    Api.HomeCache.LOCAL_FILES_ID,
    Api.HomeCache.DOWNLOADS_ID,
    RadioFeaturePref.LIBRARY_ENTRY_ID,
)

/**
 * Your Library in the Immersive look: the page's large title, the sort and list/grid controls,
 * kind pills and an optional search, then the saved playlists and albums (Liked Songs, Local
 * Files, Downloaded and the phone's own playlists pinned on top) and the followed artists. The
 * data, ordering, drag-to-reorder, sheets and re-tap-to-top are those of the Classic screen.
 */
@Composable
fun ImmersiveLibraryScreen(navController: NavController) {
    val vm: LibraryViewModel = viewModel()
    val entries by vm.entries.collectAsState()
    val account by vm.account.collectAsState()
    val followedArtists by vm.followedArtists.collectAsState()
    val showsLoad by vm.followedShows.collectAsState()
    val followedShows = (showsLoad as? Response.Success)?.data.orEmpty()
    val context = LocalContext.current
    LaunchedEffect(YtmRuntime.chosen) { if (!YtmRuntime.chosen) ProfileCache.ensure(context) }

    // The first lists of the library load in the background, ready before a tap.
    LaunchedEffect((entries as? Response.Success)?.data?.take(8)?.map { it.spotifyId }) {
        val top = (entries as? Response.Success)?.data.orEmpty().take(8).mapNotNull { e ->
            when {
                e.isFolder || e.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX) -> null
                e.spotifyId in setOf(Api.HomeCache.LOCAL_FILES_ID, Api.HomeCache.DOWNLOADS_ID, Api.HomeCache.EPISODES_ID) -> null
                e.spotifyId == Api.HomeCache.LIKED_SONGS_ID -> "liked" to ""
                e.isPlaylist -> "playlist" to e.spotifyId
                else -> "album" to e.spotifyId
            }
        }
        if (top.isNotEmpty()) ContextViewModel.prefetchSoon(top)
    }

    var showAccount by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var itemMenu by remember { mutableStateOf<LibraryEntry?>(null) }
    // Rows or a grid of covers, persisted across runs.
    var gridView by remember { mutableStateOf(isLibraryGridView(context)) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(LibraryChip.ALL) }
    val podcastsShown = Features.PODCASTS && !YtmRuntime.chosen
    LaunchedEffect(podcastsShown, kind, YtmRuntime.chosen) {
        if (!LibraryChips.supported(kind, YtmRuntime.chosen, podcastsShown)) kind = LibraryChip.ALL
        else if (podcastsShown && kind == LibraryChip.PODCASTS) vm.loadFollowedShows()
    }

    if (showAccount) {
        ImmersiveAccountSheet(
            account = (account as? Response.Success)?.data ?: AccountModel(),
            navController = navController,
            onDismiss = { showAccount = false },
        )
    }
    if (creating) LibraryCreateSheet(navController, onDismiss = { creating = false }, onLibraryChanged = { vm.load() })
    if (sorting) ImmersiveLibrarySortSheet(onDismiss = { sorting = false })
    itemMenu?.let { LibraryItemSheet(it, onDismiss = { itemMenu = null }, onChanged = { vm.load() }) }

    val loading = entries is Response.Loading
    val (allEntries, pinned) = libraryEntries(entries)
    // The kind and search filters only run again when their inputs change, not on every recomposition.
    // Read through the name, which redraws the screen once the account is known.
    val myId = ProfileCache.name?.let { ProfileCache.id }
    val artistSort = LibraryOrder.sort
    val (shownEntries, shownArtists) = remember(kind, allEntries, followedArtists, followedShows, searchQuery, myId, artistSort, podcastsShown) {
        val (byKind, artists) = LibraryChips.apply(
            kind,
            allEntries,
            LibraryOrder.arrangeArtists(followedArtists, artistSort),
            LIBRARY_SONG_IDS,
            myId,
            followedShows,
            setOf(Api.HomeCache.EPISODES_ID, Api.HomeCache.NEW_EPISODES_ID),
            podcastsShown,
        )
        if (searchQuery.isBlank()) byKind to artists
        else byKind.filter {
            it.name.contains(searchQuery, ignoreCase = true) || it.subtitle.contains(searchQuery, ignoreCase = true)
        } to artists.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }
    // Only the whole library, unfiltered, can be put in a new order.
    val reorderLevel = if (kind == LibraryChip.ALL && searchQuery.isBlank()) LibraryOrder.ROOT else null
    // The Podcasts chip waits for the shows, and says when none is followed or they could not be read (#136).
    val podcasts = kind == LibraryChip.PODCASTS
    val showsLoading = podcasts && showsLoad is Response.Loading
    val showsFailed = podcasts && showsLoad is Response.Error
    val chipEmpty = if (podcasts && showsLoad is Response.Success && followedShows.isEmpty() && searchQuery.isBlank()) {
        stringResource(R.string.library_podcasts_empty)
    } else null
    val chipError = if (showsFailed) stringResource(R.string.library_podcasts_error) else null
    val retry: () -> Unit = { if (showsFailed) vm.loadFollowedShows(); if (entries !is Response.Success) vm.load() }

    val title = stringResource(R.string.navigationbar_musicappitems_yourlibrary_title)
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val header: @Composable () -> Unit = {
        LibraryHeader(
            title = title,
            gridView = gridView,
            onToggleGrid = {
                gridView = !gridView
                setLibraryGridView(context, gridView)
            },
            onSort = { sorting = true },
            searchActive = searchActive,
            query = searchQuery,
            onQuery = { searchQuery = it },
            kind = kind,
            onKind = { kind = LibraryChips.toggle(kind, it) },
        )
    }
    val avatar = (account as? Response.Success)?.data

    val refreshing by vm.refreshing.collectAsState()
    Box(Modifier.fillMaxSize().background(Immersive.PageFill)) {
        // Pull down to read the library again, as in the Classic look.
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { vm.refresh() },
            modifier = Modifier.fillMaxSize(),
        ) {
            if (gridView && !loading && !showsLoading) {
                LibraryGrid(
                    gridState = gridState,
                    header = header,
                    entries = shownEntries,
                    artists = shownArtists,
                    loadFailed = entries !is Response.Success || showsFailed,
                    onRetry = retry,
                    navController = navController,
                    reorderLevel = reorderLevel,
                    pinned = pinned,
                    emptyText = chipEmpty,
                    errorText = chipError,
                )
            } else {
                LibraryList(
                    listState = listState,
                    header = header,
                    loading = loading || showsLoading,
                    entries = shownEntries,
                    artists = shownArtists,
                    loadFailed = !loading && (entries !is Response.Success || showsFailed),
                    onRetry = retry,
                    navController = navController,
                    reorderLevel = reorderLevel,
                    pinned = pinned,
                    onMenu = { itemMenu = it },
                    emptyText = chipEmpty,
                    errorText = chipError,
                )
            }
        }
        val collapse = if (gridView && !loading) gridCollapse(gridState) else rememberTopBarCollapse(listState)
        ImmersiveTopBar(title, collapse) {
            ImmersiveBarAction(
                Icons.Rounded.Add,
                stringResource(R.string.create_playlist_content_description),
                onClick = { creating = true },
            )
            ImmersiveBarAction(
                Icons.Rounded.Search,
                stringResource(R.string.library_search_text_hint),
                onClick = {
                    searchActive = !searchActive
                    if (!searchActive) searchQuery = ""
                },
                tint = if (searchActive) Immersive.Accent else Immersive.Text,
            )
            // The whole 44 dp slot takes the tap, not only the 36 dp disc in it.
            Box(
                Modifier.size(44.dp).immersiveClickable(
                    onClick = { if (YtmRuntime.chosen) navController.navigate(Routes.Settings.route) else showAccount = true },
                ),
                contentAlignment = Alignment.Center,
            ) {
                AvatarDisc(
                    url = avatar?.imageUrl,
                    initial = avatar?.name?.trim()?.firstOrNull()?.uppercase() ?: "•",
                    contentDescription = stringResource(R.string.account_title),
                    onClick = null,
                )
            }
        }
    }

    // Re-tap on the Library tab: an animated scroll back to the top of the rows already loaded.
    LaunchedEffect(gridView, loading) {
        TabReselect.library.collect {
            if (gridView && !loading) {
                if (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0) gridState.animateScrollToItem(0)
            } else if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }
}

/** The collapse fraction (0..1) of a grid page, as [rememberTopBarCollapse] gives a list's. */
@Composable
internal fun gridCollapse(state: LazyGridState): () -> Float {
    val distancePx = with(LocalDensity.current) { 40.dp.toPx() }
    return remember(state, distancePx) {
        val fraction: () -> Float = {
            if (state.firstVisibleItemIndex > 0) 1f
            else (state.firstVisibleItemScrollOffset / distancePx).coerceIn(0f, 1f)
        }
        fraction
    }
}

/**
 * The library's entries with the app's own folders in: Liked Songs, Local Files and Downloaded
 * stay on top, then the phone's own playlists, the rest following the chosen sort. The second
 * value is how many entries at the top never move.
 */
@Composable
private fun libraryEntries(entries: Response<List<LibraryEntry>>): Pair<List<LibraryEntry>, Int> {
    val localName = stringResource(R.string.local_files_title)
    val downloadsName = stringResource(R.string.collection_downloaded)
    val localSubtitle = stringResource(R.string.assisted_curation_search_playlist) + " • " + stringResource(R.string.local_playlist_subtitle)
    val likedName = stringResource(R.string.collection_liked_songs_title)
    val radioName = stringResource(R.string.live_radio_title)
    val packageName = LocalContext.current.packageName
    val hasDownloads = MediaLibrary.hasIndexedTracks ||
        OfflineStore.tracks.isNotEmpty() ||
        OfflineDownloader.requests.isNotEmpty()
    val radioOn = RadioFeaturePref.on
    val base = (entries as? Response.Success)?.data ?: emptyList()
    val localShown = LocalFilesPref.shown
    val rootPinned = base.indexOfFirst { it.spotifyId == Api.HomeCache.LIKED_SONGS_ID || it.uri == YtmScreens.LIKED_MUSIC_URI } +
        (if (localShown) 2 else 1) +
        (if (radioOn) 1 else 0) + (if (hasDownloads) 1 else 0)
    val assembled = base.map {
        if (it.spotifyId == Api.HomeCache.LIKED_SONGS_ID) it.copy(name = likedName, subtitle = "") else it
    }.let { list ->
        val local = LibraryEntry(
            spotifyId = Api.HomeCache.LOCAL_FILES_ID,
            name = localName,
            subtitle = "",
            coverUri = "android.resource://$packageName/drawable/local_files_cover",
            isPlaylist = true,
        )
        // Live Radio, right under Local Files — behind the Settings > Library toggle.
        val radio = LibraryEntry(
            spotifyId = RadioFeaturePref.LIBRARY_ENTRY_ID,
            name = radioName,
            subtitle = "",
            coverUri = "android.resource://$packageName/drawable/live_radio_cover",
            isPlaylist = true,
        )
        val downloads = LibraryEntry(
            spotifyId = Api.HomeCache.DOWNLOADS_ID,
            name = downloadsName,
            subtitle = "",
            coverUri = "",
            isPlaylist = true,
        )
        val at = list.indexOfFirst { it.spotifyId == Api.HomeCache.LIKED_SONGS_ID || it.uri == YtmScreens.LIKED_MUSIC_URI } + 1
        // The phone's own playlists: files of this phone, not on the account.
        val localLists = LocalPlaylists.list().map { p ->
            LibraryEntry(
                spotifyId = LOCAL_PLAYLIST_PREFIX + p.id,
                name = p.name,
                subtitle = localSubtitle,
                coverUri = "",
                isPlaylist = true,
            )
        }
        list.take(at) + (if (localShown) listOf(local) else emptyList()) + (if (radioOn) listOf(radio) else emptyList()) +
            (if (hasDownloads) listOf(downloads) else emptyList()) + localLists + list.drop(at)
    }
    val all = remember(assembled, LibraryOrder.sort, LibraryOrder.version, rootPinned) {
        LibraryOrder.arrange(assembled, LibraryOrder.sort, LibraryOrder.custom(LibraryOrder.ROOT), rootPinned)
    }
    return all to rootPinned
}

/** Title, sort and view controls, the optional search field and the kind pills: one list item. */
@Composable
private fun LibraryHeader(
    title: String,
    gridView: Boolean,
    onToggleGrid: () -> Unit,
    onSort: () -> Unit,
    searchActive: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    kind: LibraryChip,
    onKind: (LibraryChip) -> Unit,
) {
    Column {
        // The title itself scrolls the list to its top.
        Box(
            Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                TabReselect.emit(Routes.Library.route)
            },
        ) { ImmersiveLargeTitle(title) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter).padding(bottom = 2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.immersiveClickable(onClick = onSort).padding(vertical = 6.dp),
            ) {
                Icon(Icons.Rounded.SwapVert, contentDescription = null, tint = Immersive.Text, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(libraryOrderLabel(LibraryOrder.sort)),
                    style = Immersive.Subhead.copy(color = Immersive.Text, fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Icon(
                painter = painterResource(if (gridView) R.drawable.ic_view_list else R.drawable.ic_view_grid),
                contentDescription = stringResource(if (gridView) R.string.list_view else R.string.grid_view),
                tint = Immersive.Text,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleGrid)
                    .padding(7.dp),
            )
        }
        AnimatedVisibility(
            visible = searchActive,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            ImmersiveSearchField(
                query = query,
                onQueryChange = onQuery,
                onSubmit = {},
                placeholder = stringResource(R.string.library_search_text_hint),
                modifier = Modifier.padding(horizontal = Immersive.Gutter).padding(top = 4.dp, bottom = 4.dp),
            )
        }
        ImmersiveChipRow {
            LibraryChipLabels.filter { LibraryChips.supported(it.first, YtmRuntime.chosen, Features.PODCASTS) }.forEach { (k, label) ->
                ImmersiveChip(stringResource(label), selected = k == kind) { onKind(k) }
            }
        }
    }
}

/** Lays the content out [inset] wider on each side, for a full-width row inside a padded grid. */
internal fun Modifier.immersiveBleed(inset: Dp): Modifier = layout { measurable, constraints ->
    val px = inset.roundToPx()
    val width = constraints.maxWidth + 2 * px
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-px, 0) }
}

/** Albums, playlists and folders start loading under the finger. */
internal fun prefetchLibraryEntry(entry: LibraryEntry) = when {
    entry.isFolder || entry.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX) || entry.spotifyId.startsWith(Api.HomeCache.SHOW_PREFIX) -> Unit
    entry.spotifyId == Api.HomeCache.LOCAL_FILES_ID || entry.spotifyId == Api.HomeCache.DOWNLOADS_ID ||
        entry.spotifyId == Api.HomeCache.EPISODES_ID || entry.spotifyId == Api.HomeCache.NEW_EPISODES_ID -> Unit
    entry.spotifyId == RadioFeaturePref.LIBRARY_ENTRY_ID -> Unit
    entry.spotifyId == Api.HomeCache.LIKED_SONGS_ID -> ContextViewModel.prefetch("liked", "")
    entry.isPlaylist -> ContextViewModel.prefetch("playlist", entry.spotifyId)
    else -> ContextViewModel.prefetch("album", entry.spotifyId)
}

internal fun openLibraryEntry(entry: LibraryEntry, navController: NavController) {
    if (entry.isFolder) navController.navigate(folderRoute(entry.folderUri, entry.name))
    else if (entry.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX)) {
        navController.navigate(localPlaylistRoute(entry.spotifyId.removePrefix(LOCAL_PLAYLIST_PREFIX)))
    } else if (entry.spotifyId.startsWith(Api.HomeCache.SHOW_PREFIX)) {
        val showKey = entry.uri.takeIf { it.startsWith("spotify:audiobook:") || it.startsWith("spotify:show:") }
            ?: entry.spotifyId.removePrefix(Api.HomeCache.SHOW_PREFIX)
        navController.navigate(showRoute(showKey, entry.name))
    } else if (entry.spotifyId == Api.HomeCache.DOWNLOADS_ID) navController.navigate(Routes.Downloads.route)
    else if (entry.spotifyId == Api.HomeCache.LOCAL_FILES_ID) navController.navigate(Routes.LocalFiles.route)
    else if (entry.spotifyId == RadioFeaturePref.LIBRARY_ENTRY_ID) navController.navigate(Routes.LiveRadio.route)
    else if (entry.spotifyId == Api.HomeCache.LIKED_SONGS_ID) navController.navigate(Routes.Liked.route)
    else if (entry.spotifyId == Api.HomeCache.EPISODES_ID) navController.navigate(Routes.Episodes.route)
    else if (entry.spotifyId == Api.HomeCache.NEW_EPISODES_ID) navController.navigate(Routes.NewEpisodes.route)
    else if (entry.isPlaylist) navController.navigate(playlistRoute(entry.spotifyId, entry.name))
    else navController.navigate(albumRoute(entry.name, entry.artists, entry.spotifyId))
}
