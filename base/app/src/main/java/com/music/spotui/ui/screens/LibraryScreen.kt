package com.music.spotui.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.LibraryEdits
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
import com.music.spotui.ui.components.SearchClearButton
import com.music.spotui.ui.components.Snackbar
import com.music.spotui.ui.components.cappedPageWidth
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.folderRoute
import com.music.spotui.ui.navigation.localPlaylistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.viewmodel.LibraryViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(navController: NavController) {
    val libraryViewModel: LibraryViewModel = viewModel()
    val entries by libraryViewModel.entries.collectAsState()
    LaunchedEffect((entries as? Response.Success)?.data?.take(8)?.map { it.spotifyId }) {
        val top = (entries as? Response.Success)?.data.orEmpty().take(8).mapNotNull { e ->
            when {
                e.isFolder || LibraryEdits.isPending(e.spotifyId) || e.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX) -> null
                e.spotifyId in setOf(Api.HomeCache.LOCAL_FILES_ID, Api.HomeCache.DOWNLOADS_ID, Api.HomeCache.EPISODES_ID) -> null
                e.spotifyId == Api.HomeCache.LIKED_SONGS_ID -> "liked" to ""
                e.isPlaylist -> "playlist" to e.spotifyId
                else -> "album" to e.spotifyId
            }
        }
        if (top.isNotEmpty()) ContextViewModel.prefetchSoon(top)
    }
    val account by libraryViewModel.account.collectAsState()
    var showAccount by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(YtmRuntime.chosen) { if (!YtmRuntime.chosen) ProfileCache.ensure(context) }
    var gridView by remember { mutableStateOf(isLibraryGridView(context)) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var chip by rememberSaveable { mutableStateOf(LibraryChip.ALL) }

    if (showAccount) {
        LibraryAccountSheet(
            account = (account as? Response.Success)?.data ?: AccountModel(),
            navController = navController,
            onDismiss = { showAccount = false },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(if (gridView) Modifier else Modifier.cappedPageWidth())
            .background(PageFill)
            .statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp, 12.dp, 16.dp, 8.dp),
        ) {
            Text(
                text = stringResource(R.string.navigationbar_musicappitems_yourlibrary_title),
                fontWeight = FontWeight.Bold,
                color = AppText,
                fontSize = 22.sp,
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { TabReselect.emit(Routes.Library.route) },
            )
            var creating by remember { mutableStateOf(false) }
            if (creating) LibraryCreateSheet(navController, onDismiss = { creating = false }, onLibraryChanged = { libraryViewModel.load() })
            Icon(
                painter = painterResource(R.drawable.ic_add),
                contentDescription = stringResource(R.string.create_playlist_content_description),
                tint = AppText,
                modifier = Modifier.pressable(0.96f) { creating = true }.padding(end = 14.dp).size(22.dp),
            )
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = stringResource(R.string.library_search_text_hint),
                tint = if (searchActive) Color(AppPalette.toArgb()) else AppText,
                modifier = Modifier.pressable(0.96f) {
                    searchActive = !searchActive
                    if (!searchActive) searchQuery = ""
                }.padding(end = 14.dp).size(22.dp),
            )
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(tone(0xFF3A3A3A))
                    .clickable { if (YtmRuntime.chosen) navController.navigate(Routes.Settings.route) else showAccount = true },
                contentAlignment = Alignment.Center,
            ) {
                val avatar = (account as? Response.Success)?.data?.imageUrl.orEmpty()
                if (avatar.isNotBlank()) AccountAvatar(avatar, 34.dp)
                else Icon(Icons.Default.Person, contentDescription = stringResource(R.string.account_title), tint = AppText, modifier = Modifier.size(20.dp))
            }
        }

        LibraryChipRow(chip) { chip = LibraryChips.toggle(chip, it) }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp, 0.dp, 16.dp, 4.dp),
        ) {
            var sorting by remember { mutableStateOf(false) }
            if (sorting) LibrarySortSheet(onDismiss = { sorting = false })
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.pressable(0.96f) { sorting = true }.padding(vertical = 4.dp),
            ) {
                Icon(Icons.Default.SwapVert, contentDescription = null, tint = AppText, modifier = Modifier.size(18.dp))
                Text(
                    stringResource(sortLabel(LibraryOrder.sort)),
                    color = AppText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Icon(
                painter = painterResource(if (gridView) R.drawable.ic_view_list else R.drawable.ic_view_grid),
                contentDescription = if (gridView) stringResource(R.string.list_view) else stringResource(R.string.grid_view),
                tint = AppText,
                modifier = Modifier.pressable(0.96f) {
                    gridView = !gridView
                    setLibraryGridView(context, gridView)
                }.size(18.dp),
            )
        }

        AnimatedVisibility(visible = searchActive) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 0.dp, 16.dp, 6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(tone(0xFF252525))
                    .padding(horizontal = 12.dp),
            ) {
                Icon(Icons.Default.Search, contentDescription = null, tint = Color(0xFF888888), modifier = Modifier.size(18.dp))
                val searchFocus = remember { FocusRequester() }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = AppText, fontSize = 15.sp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(8.dp, 10.dp)
                        .focusRequester(searchFocus),
                    decorationBox = { inner ->
                        Box {
                            if (searchQuery.isEmpty()) Text(stringResource(R.string.navigationbar_musicappitems_search_title), color = Color(0xFF888888), fontSize = 15.sp)
                            inner()
                        }
                    },
                )
                if (searchQuery.isNotEmpty()) SearchClearButton(searchFocus, Color(0xFF888888)) { searchQuery = "" }
            }
        }

        val followedArtists by libraryViewModel.followedArtists.collectAsState()
        val showsLoad by libraryViewModel.followedShows.collectAsState()
        val followedShows = (showsLoad as? Response.Success)?.data.orEmpty()
        val podcastsShown = Features.PODCASTS && !YtmRuntime.chosen
        LaunchedEffect(podcastsShown, chip, YtmRuntime.chosen) {
            if (!LibraryChips.supported(chip, YtmRuntime.chosen, podcastsShown)) chip = LibraryChip.ALL
            else if (podcastsShown && chip == LibraryChip.PODCASTS) libraryViewModel.loadFollowedShows()
        }
        val refreshing by libraryViewModel.refreshing.collectAsState()
        when (entries) {
            is Response.Loading -> LibrarySkeleton(PaddingValues(0.dp))
            else -> PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { libraryViewModel.refresh() },
                modifier = Modifier.fillMaxSize(),
            ) {
                val localName = stringResource(R.string.local_files_title)
                val downloadsName = stringResource(R.string.collection_downloaded)
                val localSubtitle = stringResource(R.string.assisted_curation_search_playlist) + " • " + stringResource(R.string.local_playlist_subtitle)
                val hasDownloads = MediaLibrary.hasIndexedTracks || OfflineStore.tracks.isNotEmpty() || OfflineDownloader.requests.isNotEmpty()
                val likedName = stringResource(R.string.collection_liked_songs_title)
                val radioOn = RadioFeaturePref.on
                val radioName = stringResource(R.string.live_radio_title)
                val rootPinned = ((entries as? Response.Success)?.data ?: emptyList())
                    .indexOfFirst { it.spotifyId == Api.HomeCache.LIKED_SONGS_ID || it.uri == YtmScreens.LIKED_MUSIC_URI } +
                    (if (LocalFilesPref.shown) 2 else 1) + (if (hasDownloads) 1 else 0) + (if (radioOn) 1 else 0)
                val allEntries = ((entries as? Response.Success)?.data ?: emptyList()).map {
                    if (it.spotifyId == Api.HomeCache.LIKED_SONGS_ID) it.copy(name = likedName, subtitle = "") else it
                }.let { list ->
                    val local = LibraryEntry(
                        spotifyId = Api.HomeCache.LOCAL_FILES_ID,
                        name = localName,
                        subtitle = "",
                        coverUri = "android.resource://${context.packageName}/drawable/local_files_cover",
                        isPlaylist = true,
                    )
                    val radio = LibraryEntry(
                        spotifyId = RadioFeaturePref.LIBRARY_ENTRY_ID,
                        name = radioName,
                        subtitle = "",
                        coverUri = "android.resource://${context.packageName}/drawable/live_radio_cover",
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
                    val localLists = LocalPlaylists.list().map { p ->
                        LibraryEntry(
                            spotifyId = LOCAL_PLAYLIST_PREFIX + p.id,
                            name = p.name,
                            subtitle = localSubtitle,
                            coverUri = "",
                            isPlaylist = true,
                        )
                    }
                    list.take(at) + (if (LocalFilesPref.shown) listOf(local) else emptyList()) + (if (radioOn) listOf(radio) else emptyList()) +
                        (if (hasDownloads) listOf(downloads) else emptyList()) + localLists + list.drop(at)
                }.let { list ->
                    LibraryOrder.version
                    LibraryOrder.arrange(list, LibraryOrder.sort, LibraryOrder.custom(LibraryOrder.ROOT), rootPinned)
                }
                val myId = ProfileCache.name?.let { ProfileCache.id }
                val (chipEntries, chipArtists) = remember(chip, allEntries, followedArtists, myId, followedShows, podcastsShown) {
                    LibraryChips.apply(
                        chip,
                        allEntries,
                        followedArtists,
                        LIBRARY_SPECIAL_IDS,
                        myId,
                        followedShows,
                        LIBRARY_PODCAST_IDS,
                        podcastsShown,
                    )
                }
                val filteredEntries = remember(chipEntries, searchQuery) {
                    if (searchQuery.isBlank()) chipEntries
                    else chipEntries.filter {
                        it.name.contains(searchQuery, ignoreCase = true) ||
                            it.subtitle.contains(searchQuery, ignoreCase = true)
                    }
                }
                val sortMode = LibraryOrder.sort
                val filteredArtists = remember(chipArtists, sortMode, searchQuery) {
                    LibraryOrder.arrangeArtists(chipArtists, sortMode).let { sorted ->
                        if (searchQuery.isBlank()) sorted else sorted.filter { it.name.contains(searchQuery, ignoreCase = true) }
                    }
                }
                val movable = searchQuery.isBlank() && chip == LibraryChip.ALL
                val podcasts = chip == LibraryChip.PODCASTS
                val chipNote = when {
                    !podcasts -> null
                    showsLoad is Response.Error -> stringResource(R.string.library_podcasts_error)
                    showsLoad is Response.Success && followedShows.isEmpty() && searchQuery.isBlank() -> stringResource(R.string.library_podcasts_empty)
                    else -> null
                }
                val chipRetry: (() -> Unit)? = if (podcasts && showsLoad is Response.Error) { { libraryViewModel.loadFollowedShows() } } else null
                if (podcasts && showsLoad is Response.Loading) LibrarySkeleton(PaddingValues(0.dp))
                else if (gridView) LibraryGridScreen(
                    PaddingValues(0.dp),
                    filteredEntries,
                    filteredArtists,
                    navController,
                    reorderLevel = if (movable) LibraryOrder.ROOT else null,
                    pinned = rootPinned,
                    note = chipNote,
                    onRetry = chipRetry,
                )
                else SumUpLibraryScreen(
                    PaddingValues(0.dp),
                    filteredEntries,
                    filteredArtists,
                    navController,
                    reorderLevel = if (movable) LibraryOrder.ROOT else null,
                    pinned = rootPinned,
                    onChanged = { libraryViewModel.load() },
                    note = chipNote,
                    onRetry = chipRetry,
                )
                if (entries !is Response.Success) Box(modifier = Modifier.padding(20.dp, 100.dp)) { Snackbar(showMessage = stringResource(R.string.library_error)) }
            }
        }
    }
}

private val LIBRARY_SPECIAL_IDS = setOf(
    Api.HomeCache.LIKED_SONGS_ID,
    YtmScreens.LIKED_MUSIC_URI,
    Api.HomeCache.LOCAL_FILES_ID,
    Api.HomeCache.DOWNLOADS_ID,
    RadioFeaturePref.LIBRARY_ENTRY_ID,
)

private val LIBRARY_PODCAST_IDS = setOf(Api.HomeCache.EPISODES_ID, Api.HomeCache.NEW_EPISODES_ID)

/** Playlists / By me / Artists / Albums / Podcasts / Songs: one chip chosen at a time; the chosen one again clears it. */
@Composable
private fun LibraryChipRow(chosen: LibraryChip, onTap: (LibraryChip) -> Unit) {
    val ytm = YtmRuntime.chosen
    val podcasts = Features.PODCASTS
    val chips = remember(ytm, podcasts) {
        ALL_LIBRARY_CHIPS.filter { LibraryChips.supported(it.first, ytm, podcasts) }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(16.dp, 0.dp, 16.dp, 6.dp),
    ) {
        for ((chip, label) in chips) {
            val on = chip == chosen
            Text(
                stringResource(label),
                color = if (on) Color.Black else AppText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (on) AppAccent else tone(0xFF2A2A2A))
                    .clickable { onTap(chip) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun AccountAvatar(url: String, size: Dp) {
    GlideImage(
        modifier = Modifier.size(size).clip(CircleShape),
        model = url,
        contentScale = ContentScale.Crop,
        contentDescription = "",
    )
}

/** An entry's artwork: Spotify's image, or the drawn cover of the app's own folders. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun LibraryEntryCover(entry: LibraryEntry, modifier: Modifier) {
    val drawn = when {
        entry.spotifyId == Api.HomeCache.DOWNLOADS_ID -> R.drawable.downloads_cover
        entry.spotifyId == Api.HomeCache.LOCAL_FILES_ID || entry.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX) -> R.drawable.local_files_cover
        entry.spotifyId == RadioFeaturePref.LIBRARY_ENTRY_ID -> R.drawable.live_radio_cover
        entry.isFolder -> R.drawable.folder_cover
        else -> 0
    }
    if (drawn != 0) Image(painterResource(drawn), contentDescription = null, modifier = modifier)
    else GlideImage(model = entry.coverUri, contentScale = ContentScale.Crop, contentDescription = "", modifier = modifier)
}

/** Library ids of the phone's own playlists (see LocalPlaylists). */
const val LOCAL_PLAYLIST_PREFIX = "local-playlist:"

internal fun prefetchLibraryEntry(entry: LibraryEntry) = when {
    LibraryEdits.isPending(entry.spotifyId) -> Unit
    entry.isFolder || entry.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX) || entry.spotifyId.startsWith(Api.HomeCache.SHOW_PREFIX) -> Unit
    entry.spotifyId == Api.HomeCache.LOCAL_FILES_ID || entry.spotifyId == Api.HomeCache.DOWNLOADS_ID || entry.spotifyId == Api.HomeCache.EPISODES_ID || entry.spotifyId == Api.HomeCache.NEW_EPISODES_ID -> Unit
    entry.spotifyId == RadioFeaturePref.LIBRARY_ENTRY_ID -> Unit
    entry.spotifyId == Api.HomeCache.LIKED_SONGS_ID -> ContextViewModel.prefetch("liked", "")
    entry.isPlaylist -> ContextViewModel.prefetch("playlist", entry.spotifyId)
    else -> ContextViewModel.prefetch("album", entry.spotifyId)
}

internal fun openLibraryEntry(entry: LibraryEntry, navController: NavController) {
    if (LibraryEdits.isPending(entry.spotifyId)) return
    if (entry.isFolder) navController.navigate(folderRoute(entry.folderUri, entry.name))
    else if (entry.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX)) navController.navigate(localPlaylistRoute(entry.spotifyId.removePrefix(LOCAL_PLAYLIST_PREFIX)))
    else if (entry.spotifyId.startsWith(Api.HomeCache.SHOW_PREFIX)) navController.navigate(showRoute(entry.uri.takeIf { it.startsWith("spotify:audiobook:") || it.startsWith("spotify:show:") } ?: entry.spotifyId.removePrefix(Api.HomeCache.SHOW_PREFIX), entry.name))
    else if (entry.spotifyId == Api.HomeCache.DOWNLOADS_ID) navController.navigate(Routes.Downloads.route)
    else if (entry.spotifyId == Api.HomeCache.LOCAL_FILES_ID) navController.navigate(Routes.LocalFiles.route)
    else if (entry.spotifyId == RadioFeaturePref.LIBRARY_ENTRY_ID) navController.navigate(Routes.LiveRadio.route)
    else if (entry.spotifyId == Api.HomeCache.LIKED_SONGS_ID) navController.navigate(Routes.Liked.route)
    else if (entry.spotifyId == Api.HomeCache.EPISODES_ID) navController.navigate(Routes.Episodes.route)
    else if (entry.spotifyId == Api.HomeCache.NEW_EPISODES_ID) navController.navigate(Routes.NewEpisodes.route)
    else if (entry.isPlaylist) navController.navigate(playlistRoute(entry.spotifyId, entry.name))
    else navController.navigate(albumRoute(entry.name, entry.artists, entry.spotifyId))
}

/** A line under the library's rows: why a chip shows nothing, with "Try again" when it failed. */
@Composable
internal fun LibraryNote(text: String, onRetry: (() -> Unit)?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(20.dp, 24.dp),
    ) {
        Text(text = text, color = AppText, fontSize = 15.sp, textAlign = TextAlign.Center)
        if (onRetry != null) TextButton(onClick = onRetry) {
            Text(stringResource(R.string.home_retry), color = AppAccent)
        }
    }
}

@Composable
private fun LibrarySkeleton(padding: PaddingValues) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .background(PageFill),
    ) {
        Spacer(modifier = Modifier.height(10.dp))
        repeat(8) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp, 6.dp),
            ) {
                Box(modifier = Modifier.size(55.dp).clip(RoundedCornerShape(4.dp)).background(tone(0xFF1E1E1E)))
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Box(modifier = Modifier.height(14.dp).width(160.dp).clip(RoundedCornerShape(3.dp)).background(tone(0xFF1E1E1E)))
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(modifier = Modifier.height(11.dp).width(90.dp).clip(RoundedCornerShape(3.dp)).background(tone(0xFF1E1E1E)))
                }
            }
        }
    }
}

internal fun sortLabel(sort: LibraryOrder.Sort) = when (sort) {
    LibraryOrder.Sort.CUSTOM -> R.string.your_library_sort_order_custom
    LibraryOrder.Sort.RECENTS -> R.string.library_sort_recents
    LibraryOrder.Sort.RECENTLY_ADDED -> R.string.library_sort_recently_added
    LibraryOrder.Sort.ALPHABETICAL -> R.string.your_library_sort_order_alphabetical
    LibraryOrder.Sort.CREATOR -> R.string.your_library_sort_order_creator
}
