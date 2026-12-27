package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.LikedGenre
import com.music.spotui.data.api.LikedGenres
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Haptics
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.di.trackSaved
import com.music.spotui.ui.components.AddSongsScreen
import com.music.spotui.ui.components.AlbumOptionsSheet
import com.music.spotui.ui.components.BlendPanel
import com.music.spotui.ui.components.ErrorRetry
import com.music.spotui.ui.components.FastScrollbar
import com.music.spotui.ui.components.FindInListEmpty
import com.music.spotui.ui.components.FindInListField
import com.music.spotui.ui.components.LikedGenreChips
import com.music.spotui.ui.components.LoadedFade
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.PlaylistOptionsSheet
import com.music.spotui.ui.components.SavedInSheet
import com.music.spotui.ui.components.SkeletonKind
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SwipeToQueue
import com.music.spotui.ui.components.animatedRow
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.matchesFind
import com.music.spotui.ui.components.rememberLikedGenres
import com.music.spotui.ui.components.withRowKeys
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppDestructive
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFade
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.headerTint
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@Composable
fun ContextScreen(navController: NavController, type: String, id: String) {
    val vm: ContextViewModel = viewModel(key = "$type:$id")
    remember(type, id) { vm.load(type, id) }
    val resp by vm.page.collectAsState()
    LoadedFade(resp is Response.Loading, Modifier.fillMaxSize().background(PageFill)) { loading ->
        Box(modifier = Modifier.fillMaxSize()) {
            if (loading) Loader(SkeletonKind.Header)
            else when (val r = resp) {
                is Response.Error -> ErrorRetry(
                    stringResource(R.string.page_load_failed),
                    Modifier.align(Alignment.Center),
                ) { vm.reload() }
                is Response.Success -> ContextContent(navController, vm, r.data)
                is Response.Loading -> Loader(SkeletonKind.Header)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContextContent(navController: NavController, vm: ContextViewModel, p: ContextPageModel) {
    val context = LocalContext.current
    val playerVm: PlayerViewModel = viewModel()
    val currentSongId = playerVm.currentSongId.value
    val playing = playerVm.currentSongPlayingState.value
    val shuffle = playerVm.shuffleState.value
    val np by SongPlayer.nowPlaying
    val isThisContext = SongPlayer.isPlayingContext(p.uri) ||
        ((p.type == "liked" || p.type == "liked-artist") && np.contextUri.contains(":collection"))
    val saved by vm.savedUris
    val contextSaved by vm.contextSaved

    var tintTarget by remember { mutableStateOf(Palette.cachedSecond(p.coverUri) ?: tone(0xFF3A3A3A)) }
    LaunchedEffect(p.coverUri) {
        if (p.coverUri.isNotBlank()) Palette().extractSecondColorFromCoverUrl(context, p.coverUri) { tintTarget = it }
    }
    val tint by animateColorAsState(tintTarget, tween(350), label = "tint")
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    var savedInSong by remember { mutableStateOf<SongsModel?>(null) }
    var find by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val dismissKeyboard = { keyboard?.hide(); focusManager.clearFocus() }
    var sort by remember(p.uri) { mutableStateOf(TrackOrder.load(context, p.uri)) }
    var askRemoveDownloads by remember { mutableStateOf(false) }
    var playlistMenu by remember { mutableStateOf(false) }
    var albumMenu by remember { mutableStateOf(false) }
    var addingSongs by remember { mutableStateOf(false) }
    var leaveAsk by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { ProfileCache.ensure(context) }
    val ownPlaylist = ProfileCache.let { cache ->
        cache.name
        cache.id?.let { id -> p.ownerUri == "spotify:user:$id" } == true
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun removeFromThisPlaylist(song: SongsModel) {
        val playlistId = p.uri.substringAfterLast(':')
        vm.dropTrack(song)
        SpotifySync.removeRowFromPlaylist(context, playlistId, song.spotifyTrackId, song.rowUid) { ok ->
            if (!ok) {
                vm.reload()
                Toast.makeText(context, context.getString(R.string.playlist_change_refused), Toast.LENGTH_SHORT).show()
            } else scope.launch {
                val chosen = snackbar.showSnackbar(
                    message = context.getString(R.string.removed_from, p.name),
                    actionLabel = context.getString(R.string.undo),
                    withDismissAction = false,
                    duration = SnackbarDuration.Long,
                )
                if (chosen == SnackbarResult.ActionPerformed) {
                    SpotifySync.addTrackToPlaylist(context, playlistId, song.spotifyTrackId) { back ->
                        if (back) vm.reload()
                        else Toast.makeText(context, context.getString(R.string.playlist_change_refused), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    if (leaveAsk) AlertDialog(
        onDismissRequest = { leaveAsk = false },
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.playlist_leave), color = AppText) },
        text = { Text(stringResource(R.string.playlist_leave_confirm, p.name), color = AppMuted) },
        confirmButton = {
            TextButton(onClick = {
                leaveAsk = false
                LibraryEdits.run(
                    context,
                    null,
                    write = { MyspotiRuntime.api.playlists.leave(p.uri) },
                    onDone = { ok -> if (ok) LibraryEdits.reloadSoon() },
                )
                navController.navigateUp()
            }) { Text(stringResource(R.string.playlist_leave_button), color = AppDestructive) }
        },
        dismissButton = { TextButton(onClick = { leaveAsk = false }) { Text(stringResource(R.string.cancel), color = AppText) } },
    )
    if (addingSongs) AddSongsScreen(p) { added -> addingSongs = false; if (added) vm.reload() }
    if (albumMenu) AlbumOptionsSheet(p.uri, p.name, known = p) { albumMenu = false }
    if (playlistMenu) PlaylistOptionsSheet(
        page = p,
        onAddSongs = if (p.type == "playlist" && vm.editableContext.value && !p.isBlend) ({ addingSongs = true }) else null,
        onDismiss = { playlistMenu = false },
        onChanged = { vm.reload() },
        onEdited = { name, description -> vm.showDetails(name, description) },
        onDeleted = { navController.navigateUp() },
        onProfile = { navController.navigate(profileRoute(it, p.ownerName)) },
    )
    if (askRemoveDownloads) AlertDialog(
        onDismissRequest = { askRemoveDownloads = false },
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_title), color = AppText) },
        text = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_description), color = AppMuted) },
        confirmButton = {
            TextButton(onClick = {
                askRemoveDownloads = false
                OfflineCollections.remove(p.uri)
                Toast.makeText(context, context.getString(R.string.toast_undownload), Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.playlist_entity_remove_download_dialog_positive_button), color = AppAccent) }
        },
        dismissButton = {
            TextButton(onClick = { askRemoveDownloads = false }) {
                Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
            }
        },
    )
    savedInSong?.let { sel ->
        SavedInSheet(song = sel, context = context, onDismiss = { savedInSong = null })
    }
    LaunchedEffect(p.uri) {
        if (p.uri.startsWith("ytmusic:")) YtmRuntime.account.home.version.drop(1).collect { vm.reload() }
    }
    menuSong?.let { sel ->
        val inPlaylist = p.type == "playlist"
        val canRemove = inPlaylist && vm.editableContext.value
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
            onRemoveFromPlaylist = if (canRemove) ({ removeFromThisPlaylist(sel) }) else null,
            currentPlaylistId = if (inPlaylist) p.uri.substringAfterLast(':') else null,
        )
    }

    val findable = p.type == "liked" || p.type == "playlist"
    val all by remember(p) {
        derivedStateOf {
            if (p.type == "liked" || p.type == "liked-artist") p.tracks.filter { SongPlayer.library["spotify:track:${it.spotifyTrackId}"] != false } else p.tracks
        }
    }
    var selectedGenre by remember(p.uri) { mutableStateOf<LikedGenre?>(null) }
    var playedGenre by remember(p.uri) { mutableStateOf<LikedGenre?>(null) }
    val genreState = rememberLikedGenres(if (p.type == "liked" && p.complete) all else emptyList())
    val playTracks = remember(all, selectedGenre, genreState.byArtist) {
        if (p.type == "liked") LikedGenres.filter(all, selectedGenre, genreState.byArtist) else all
    }
    val playPage = if (selectedGenre != null) p.copy(tracks = playTracks, complete = true) else p
    fun playGenreSong(song: SongsModel) {
        vm.play(playPage, song, sort, forceOrder = selectedGenre != null)
        playedGenre = selectedGenre
    }

    var moving by remember(p.uri) { mutableStateOf(false) }
    val canMove = remember(p, vm.editableContext.value, sort, find) {
        PlaylistReorder.allowed(p.type, vm.editableContext.value, p.isBlend, sort.isCustom, p.complete, find, p.tracks.map { it.rowUid })
    }
    val reordering = moving && canMove
    val shown by remember(p, find, sort, reordering, playTracks) {
        derivedStateOf {
            val found = if (findable) playTracks.filter { matchesFind(find, it.title, it.singer, it.album) } else playTracks
            withRowKeys(if (findable) sort.apply(found) else found) { if (reordering) PlaylistReorder.key(it) else it.id.toString() }
        }
    }
    val rows = shown.first

    val listState = rememberLazyListState()
    val drag = rememberPlaylistDrag(listState)
    drag.rows = rows
    drag.onDrop = { move ->
        vm.moveRow(move) { ok ->
            if (!ok) Toast.makeText(context, context.getString(R.string.playlist_change_refused), Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(p, reordering) { drag.settle() }

    val pullState = rememberPullToRefreshState()
    val refreshing by vm.refreshing
    val hasExtras = (findable && all.isNotEmpty()) || p.isBlend
    var extrasShown by remember(p.uri) { mutableStateOf(false) }
    val revealPull = remember(p.uri) { ExtrasReveal() }
    revealPull.enabled = hasExtras && !extrasShown
    revealPull.onReveal = { extrasShown = true; Haptics.toggle(true) }
    val findNow by rememberUpdatedState(find)
    LaunchedEffect(p.uri, listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { first ->
            if (first > 3 && findNow.isBlank()) extrasShown = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { vm.refresh() },
            state = pullState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = refreshing,
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding(),
                    containerColor = tone(0xFF282828),
                    color = AppAccent,
                )
            },
        ) {
            val headerBg = remember(tint, PageFade) {
                Brush.verticalGradient(listOf(headerTint(tint, 0.25f), PageFade))
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().nestedScroll(revealPull)) {
                item(key = "context_header", contentType = "header") {
                    ContextHeader(
                        navController = navController,
                        vm = vm,
                        playerVm = playerVm,
                        context = context,
                        p = p,
                        headerBg = headerBg,
                        ownPlaylist = ownPlaylist,
                        contextSaved = contextSaved,
                        findable = findable,
                        all = all,
                        playTracks = playTracks,
                        sort = sort,
                        onSort = { sort = it; TrackOrder.save(context, p.uri, it) },
                        canMove = canMove,
                        moving = moving,
                        onToggleMoving = { moving = !moving },
                        shuffle = shuffle,
                        isThisContext = isThisContext,
                        playing = playing,
                        currentSongId = currentSongId,
                        selectedGenre = selectedGenre,
                        playedGenre = playedGenre,
                        onPlayGenreSong = ::playGenreSong,
                        onOpenAddSongs = { addingSongs = true },
                        onAskRemoveDownloads = { askRemoveDownloads = true },
                        onOpenPlaylistMenu = { playlistMenu = true },
                        onOpenAlbumMenu = { albumMenu = true },
                        onAskLeave = { leaveAsk = true },
                    )
                }
                if (p.type == "liked" && p.complete && all.isNotEmpty()) item(key = "liked-genres") {
                    LikedGenreChips(
                        all,
                        genreState,
                        selectedGenre,
                        { genre ->
                            if (genre != selectedGenre) {
                                val next = LikedGenres.filter(all, genre, genreState.byArtist)
                                selectedGenre = genre
                                if (genre != null) SmartShuffle.on.value = null
                                if (isThisContext && playing && next.isNotEmpty()) {
                                    vm.play(
                                        if (genre == null) p else p.copy(tracks = next, complete = true),
                                        next.firstOrNull { it.id == currentSongId } ?: if (shuffle) next.random() else sort.apply(next).first(),
                                        sort,
                                        forceOrder = genre != null,
                                    )
                                    playedGenre = genre
                                }
                            }
                        },
                        Modifier.padding(vertical = 4.dp),
                    )
                }
                if (vm.collabLocked.value && !vm.editableContext.value) item(key = "collab-locked") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp)).background(AppText.copy(alpha = 0.06f)).padding(12.dp),
                    ) {
                        Icon(Icons.Outlined.Group, contentDescription = null, tint = AppMuted, modifier = Modifier.size(20.dp))
                        Text(
                            stringResource(R.string.playlist_collab_locked, p.ownerName.ifBlank { stringResource(R.string.playlist_collab_owner) }),
                            color = AppMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 10.dp),
                        )
                    }
                }
                if (p.isBlend) item(key = "blend") {
                    AnimatedVisibility(extrasShown, enter = UnfoldIn, exit = FoldOut) {
                        BlendPanel(p.uri)
                    }
                }
                if (findable && all.isNotEmpty()) item(key = "find") {
                    var findFocused by remember { mutableStateOf(false) }
                    AnimatedVisibility(extrasShown || find.isNotBlank() || findFocused, enter = UnfoldIn, exit = FoldOut) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                            FindInListField(
                                find,
                                { find = it },
                                stringResource(if (p.type == "liked") R.string.find_in_context_edit_text_liked_songs_hint else R.string.find_in_context_edit_text_playlist_hint),
                                Modifier.weight(1f),
                                onFocused = { findFocused = it },
                            )
                        }
                    }
                }
                if (shown.first.isEmpty() && (find.isNotBlank() || selectedGenre != null)) item(key = "find-empty") {
                    FindInListEmpty(
                        if (find.isNotBlank()) stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim())
                        else stringResource(R.string.liked_genre_empty),
                    )
                }
                if (reordering) item(key = "reorder-hint") {
                    Text(
                        stringResource(R.string.playlist_reorder_hint),
                        color = AppMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                val (listed, keys) = drag.order?.takeIf { reordering }?.let { o -> o to o.map(PlaylistReorder::key) } ?: shown
                itemsIndexed(listed, key = { i, _ -> keys[i] }, contentType = { _, _ -> "track_row" }) { _, song ->
                    SwipeToQueue(song, if (reordering) movableRow(drag, song, tone(0xFF2A2A2A)) else animatedRow()) {
                        TrackRow(
                            song = song,
                            showCover = p.type != "album",
                            isCurrent = song.id == currentSongId,
                            saved = trackSaved(song, saved),
                            offline = OfflineStore.playbackStatus(song),
                            addedBy = vm.adders.value.let { a -> a["row:" + song.rowUid] ?: a["song:" + song.spotifyTrackId] },
                            onClick = {
                                dismissKeyboard()
                                if (selectedGenre == null && SmartShuffle.on.value == p.uri) vm.playSmart(p, song) else playGenreSong(song)
                            },
                            onMore = { menuSong = song },
                            onSaved = { savedInSong = song },
                            handle = if (reordering) drag.handle(song.rowUid) else null,
                        )
                    }
                }
                if (p.type == "playlist" && vm.editableContext.value && find.isBlank() && !p.isBlend) recommendedItems(vm, p, context, currentSongId)
                if (p.type == "playlist") {
                    val playlistId = p.uri.substringAfterLast(":")
                    val additions = LocalPlaylists.additions[playlistId].orEmpty()
                    if (additions.isNotEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.local_added_section),
                                color = AppText,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
                            )
                        }
                        localItems(additions, p.name) { LocalPlaylists.removeFromSpotify(playlistId, it.key) }
                    }
                }
                if (p.type == "album" && p.footer.isNotEmpty() && find.isBlank()) item(key = "album-footer") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        p.footer.forEachIndexed { i, line ->
                            Text(line, color = if (i == 0) AppText else AppMuted, fontSize = if (i == 0) 14.sp else 12.sp, modifier = Modifier.padding(vertical = 1.dp))
                        }
                    }
                }
                if (p.type == "album") item(key = "similar") { SimilarAlbums(navController, p.tracks.firstOrNull()?.spotifyTrackId.orEmpty(), p.uri) }
                item { Spacer(Modifier.height(bottomBarsSpace())) }
            }
        }
        FastScrollbar(listState, Modifier.align(Alignment.CenterEnd))
        ContextPinnedTopBar(listState = listState, tint = tint, title = p.name, navController = navController)
        ContextInviteBanner(p = p, vm = vm, context = context)
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomBarsSpace()),
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = tone(0xFF282828),
                contentColor = AppText,
                actionContentColor = AppAccent,
            )
        }
    }
}
