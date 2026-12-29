/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/screens/DetailScreen.kt at edc1e6f. Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.api.LikedGenre
import com.music.spotui.data.api.LikedGenres
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.components.FastScrollbar
import com.music.spotui.ui.components.LikedGenreChips
import com.music.spotui.ui.components.ShareTarget
import com.music.spotui.ui.components.SpotifyCode
import com.music.spotui.ui.components.matchesFind
import com.music.spotui.ui.components.rememberLikedGenres
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.components.withRowKeys
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveSearchField
import com.music.spotui.ui.immersive.components.ImmersiveShimmerBox
import com.music.spotui.ui.immersive.components.immersiveDetailSkeleton
import com.music.spotui.ui.immersive.shell.ImmersiveBarAction
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveChromeScroll
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.ui.screens.PlaylistReorder
import com.music.spotui.ui.screens.SmartShuffle
import com.music.spotui.ui.screens.TrackOrder
import com.music.spotui.ui.screens.rememberPlaylistDrag
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** The framed sleeve on a release page, as a fraction of the page width. */
private const val SLEEVE_FRACTION = 0.76f

/** ...and of its height, so a landscape window still shows the title under it. */
private const val SLEEVE_MAX_HEIGHT = 0.5f

/** ...on a large window (see [albumSleeve]). */
private const val SLEEVE_MAX_HEIGHT_LARGE = 0.4f
private val SLEEVE_MAX_LARGE = 400.dp

/** Where the find field sits once open: right under the header, which is item zero. */
private const val FIND_ITEM_INDEX = 1

/**
 * Album / playlist / Liked Songs page of the Immersive look: a large centred sleeve over a wash of
 * its own colour, the title, the owner in the accent, the meta line, Play and Shuffle, a row of
 * round buttons (save, download, smart shuffle) and the track list. The data and every action are
 * the Classic page's (same [ContextViewModel], same sheets).
 *
 * @param type "album", "playlist", "liked" or "liked-artist", as for the Classic page.
 */
@Composable
fun ImmersiveContextScreen(navController: NavController, type: String, id: String) {
    val vm: ContextViewModel = viewModel(key = "$type:$id")
    // During composition, so a cached page is there for the very first frame.
    remember(type, id) { vm.load(type, id) }
    val resp by vm.page.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize().background(Immersive.PageFill)) {
        val sleeve = albumSleeve(maxWidth, maxHeight, windowSize().large)
        when (val r = resp) {
            is Response.Loading -> ContextLoading(navController, sleeve)
            is Response.Error -> {
                Box(Modifier.fillMaxSize()) {
                    ImmersiveMessageState(
                        message = r.error,
                        actionLabel = stringResource(R.string.retry_button),
                        onAction = { vm.reload() },
                        modifier = Modifier.padding(top = immersiveTopContentPadding()),
                    )
                    ImmersiveTopBar(title = "", collapse = { 0f }, onBack = { navController.navigateUp() })
                }
            }
            is Response.Success -> ImmersiveContextContent(navController, vm, r.data, sleeve)
        }
    }
}

/**
 * The sleeve's side on a page of this size. On a [large] window at most 40 % of the height and
 * [SLEEVE_MAX_LARGE]: at half the height (400-540 dp) the header filled the whole first screen.
 */
internal fun albumSleeve(maxWidth: Dp, maxHeight: Dp, large: Boolean = false): Dp =
    if (large) minOf(maxWidth * SLEEVE_FRACTION, maxHeight * SLEEVE_MAX_HEIGHT_LARGE, SLEEVE_MAX_LARGE)
    else (maxWidth * SLEEVE_FRACTION).coerceAtMost(maxHeight * SLEEVE_MAX_HEIGHT)

/** Nothing is known of the page yet: the sleeve and the track list stand as shimmer. */
@Composable
internal fun ContextLoading(navController: NavController, sleeve: Dp) {
    val listState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            userScrollEnabled = false,
            contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
            modifier = Modifier.fillMaxSize().immersiveHazeSource(),
        ) {
            item(key = "skeleton:context:header") {
                Column(Modifier.fillMaxWidth().padding(bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ImmersiveShimmerBox(Modifier.size(sleeve), ContextSleeveShape)
                    Spacer(Modifier.height(20.dp))
                    ImmersiveShimmerBox(Modifier.fillMaxWidth(0.55f).height(26.dp), RoundedCornerShape(6.dp))
                    Spacer(Modifier.height(10.dp))
                    ImmersiveShimmerBox(Modifier.fillMaxWidth(0.35f).height(16.dp), RoundedCornerShape(6.dp))
                }
            }
            immersiveDetailSkeleton(isArtist = false)
        }
        ImmersiveTopBar(title = "", listState = listState, onBack = { navController.navigateUp() })
    }
}

@Composable
private fun ImmersiveContextContent(navController: NavController, vm: ContextViewModel, p: ContextPageModel, sleeve: Dp) {
    val context = LocalContext.current
    val playerVm: PlayerViewModel = viewModel()
    val currentSongId = playerVm.currentSongId.value
    val playing = playerVm.currentSongPlayingState.value
    val shuffle = playerVm.shuffleState.value
    val np by SongPlayer.nowPlaying
    val isLiked = p.type == "liked" || p.type == "liked-artist"
    val isThisContext = SongPlayer.isPlayingContext(p.uri) || (isLiked && np.contextUri.contains(":collection"))
    val contextSaved by vm.contextSaved
    val savedTracks by vm.savedUris
    val smart = SmartShuffle.on.value == p.uri
    val tapper = rememberTrackTapper()

    // The wash behind the header: the cover's second colour, the Classic page's own extraction.
    var tintTarget by remember { mutableStateOf(Palette.cachedSecond(p.coverUri) ?: Color(0xFF3A3A3A)) }
    LaunchedEffect(p.coverUri) {
        if (p.coverUri.isNotBlank()) Palette().extractSecondColorFromCoverUrl(context, p.coverUri) { tintTarget = it }
    }
    val tint by animateColorAsState(if (isLiked) ContextLikedTint else tintTarget, tween(350), label = "context tint")

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    // "Find in Liked Songs / in playlist", opened from the top bar.
    var find by rememberSaveable { mutableStateOf("") }
    var finding by rememberSaveable { mutableStateOf(false) }
    // A song tapped in the found rows puts the keyboard away; the search and the list stay as they are.
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val dismissKeyboard = { keyboard?.hide(); focusManager.clearFocus() }
    // "Sort by" for the list, kept per list (also after leaving it or restarting the app).
    var sort by remember(p.uri) { mutableStateOf(TrackOrder.load(context, p.uri)) }
    var sortMenu by remember { mutableStateOf(false) }
    var askRemoveDownloads by remember { mutableStateOf(false) }
    var playlistMenu by remember { mutableStateOf(false) }
    var addingSongs by remember { mutableStateOf(false) }
    var albumMenu by remember { mutableStateOf(false) }
    // Collaborative playlists, as on the Classic page: the people, leaving, who added what.
    var showMembers by remember { mutableStateOf(false) }
    var leaveAsk by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { ProfileCache.ensure(context) }
    val ownPlaylist = remember(ProfileCache.name, p.ownerUri) {
        ProfileCache.id?.let { me -> p.ownerUri == "spotify:user:$me" } == true
    }
    val crew = vm.members.value
    // Confirmations (and their Undo) float above the list, not inside a menu that closes.
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // The row goes at once, then the removal is written. The snackbar keeps the mistake
    // reversible: Undo adds the track back and the page is read again.
    fun removeFromThisPlaylist(song: SongsModel) {
        val playlistId = p.uri.substringAfterLast(':')
        vm.dropTrack(song)
        SpotifySync.removeTrackFromPlaylist(context, playlistId, song.spotifyTrackId) { ok ->
            if (!ok) {
                vm.reload()
                Toast.makeText(context, context.getString(R.string.playlist_change_refused), Toast.LENGTH_SHORT).show()
            } else scope.launch {
                val chosen = snackbar.showSnackbar(
                    message = context.getString(R.string.removed_from, p.name),
                    actionLabel = context.getString(R.string.undo),
                    withDismissAction = false,
                    // Long: the write has just gone through, the mistake deserves time to be undone.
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

    LaunchedEffect(p.uri) {
        if (p.uri.startsWith("ytmusic:")) YtmRuntime.account.home.version.drop(1).collect { vm.reload() }
    }
    ContextDialogsAndSheets(
        navController = navController,
        vm = vm,
        p = p,
        ownPlaylist = ownPlaylist,
        crew = crew,
        showMembers = showMembers,
        onDismissMembers = { showMembers = false },
        onRequestLeave = { leaveAsk = true },
        leaveAsk = leaveAsk,
        onDismissLeave = { leaveAsk = false },
        addingSongs = addingSongs,
        onDismissAddingSongs = { addingSongs = false },
        onOpenAddingSongs = { addingSongs = true },
        sortMenu = sortMenu,
        sort = sort,
        onDismissSort = { sortMenu = false },
        onSelectSort = {
            sort = it
            TrackOrder.save(context, p.uri, it)
        },
        albumMenu = albumMenu,
        onDismissAlbumMenu = { albumMenu = false },
        playlistMenu = playlistMenu,
        onDismissPlaylistMenu = { playlistMenu = false },
        askRemoveDownloads = askRemoveDownloads,
        onDismissRemoveDownloads = { askRemoveDownloads = false },
        menuSong = menuSong,
        onDismissMenuSong = { menuSong = null },
        onRemoveFromPlaylist = ::removeFromThisPlaylist,
    )

    // Liked Songs: a track unliked anywhere leaves the list right away. Derived state:
    // recomputed when the page, the search, the sort or a like changes, while a recomposition
    // with nothing new in them re-sorts nothing (a 900-track list is real work).
    val findable = p.type == "liked" || p.type == "playlist"
    val all by remember(p) {
        derivedStateOf {
            if (isLiked) p.tracks.filter { SongPlayer.library["spotify:track:${it.spotifyTrackId}"] != false } else p.tracks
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
    // An own playlist in its own order: its songs can be moved by hand, a handle on each while
    // "Move" is on, as on the Classic page.
    var moving by remember(p.uri) { mutableStateOf(false) }
    val canMove = remember(p, vm.editableContext.value, sort, find) {
        PlaylistReorder.allowed(p.type, vm.editableContext.value, p.isBlend, sort.isCustom, p.complete, find, p.tracks.map { it.rowUid })
    }
    val reordering = moving && canMove
    // The rows and their keys in one derived state: the list re-reads its rows outside composition
    // (a search letter, the "×" of the search), and keys remembered apart from them were one list
    // behind (a list that grows on the "×" ran out of keys: a crash). Rows that move are keyed by
    // their own id, which goes with them wherever they are put.
    val shown by remember(p, find, sort, reordering, playTracks) {
        derivedStateOf {
            val found = if (findable) playTracks.filter { matchesFind(find, it.title, it.singer, it.album) } else playTracks
            withRowKeys(if (findable) sort.apply(found) else found) { if (reordering) PlaylistReorder.key(it) else it.id.toString() }
        }
    }
    val rows = shown.first

    // What the Play pill does: pause / resume this list, else start it (smart shuffle if it is on).
    fun onPlay() = when {
        selectedGenre != null && playedGenre != selectedGenre && playTracks.isNotEmpty() -> {
            playGenreSong(if (shuffle) playTracks.random() else sort.apply(playTracks).first())
        }
        isThisContext && playing -> SongPlayer.pause()
        isThisContext -> SongPlayer.play()
        playTracks.isNotEmpty() && SmartShuffle.on.value == p.uri -> vm.playSmart(p, null)
        playTracks.isNotEmpty() -> playGenreSong(if (shuffle) playTracks.random() else sort.apply(playTracks).first())
        else -> Unit
    }
    fun toggleSmart() {
        if (selectedGenre != null) return
        if (smart) {
            SmartShuffle.on.value = null
            playerVm.updateShuffleState(false)
        } else {
            SmartShuffle.on.value = p.uri
            Toast.makeText(context, context.getString(R.string.immersive_detail_smart_shuffle_on), Toast.LENGTH_SHORT).show()
            if (isThisContext) vm.playSmart(p, p.tracks.firstOrNull { it.id == currentSongId })
        }
    }
    // Start another list shuffled from a random song. For the selection already playing, keep the
    // current song and only toggle shuffle; smart shuffle has its own button under the pill.
    fun onShuffle() {
        if (playTracks.isEmpty()) return
        if (isThisContext && playedGenre == selectedGenre) {
            if (smart) SmartShuffle.on.value = null
            playerVm.updateShuffleState(if (smart) true else !shuffle)
            return
        }
        if (smart) return vm.playSmart(p, null)
        playerVm.updateShuffleState(true)
        playGenreSong(playTracks.random())
    }

    val listState = rememberLazyListState()
    val drag = rememberPlaylistDrag(listState)
    drag.rows = rows
    drag.onDrop = { move ->
        vm.moveRow(move) { ok ->
            if (!ok) Toast.makeText(context, context.getString(R.string.playlist_change_refused), Toast.LENGTH_SHORT).show()
        }
    }
    // The page has the new order (or had it put back): its own rows are shown again.
    LaunchedEffect(p, reordering) { drag.settle() }
    val findFocus = remember { FocusRequester() }
    val findStop = with(LocalDensity.current) { immersiveTopContentPadding().roundToPx() }
    // Opening the search carries the page up to it, so the field lands just clear of the bar with
    // the tracks under it. Done as an effect so the row it scrolls to is already in the list.
    LaunchedEffect(finding) {
        if (finding) {
            listState.animateScrollToItem(FIND_ITEM_INDEX, -findStop)
            runCatching { findFocus.requestFocus() }
        } else find = ""
    }

    val refreshing by vm.refreshing
    Box(Modifier.fillMaxSize()) {
        // Pull down to read the page again, as in the Classic look.
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { vm.refresh() },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = Immersive.BottomChrome),
                modifier = Modifier.fillMaxSize().immersiveHazeSource().immersiveChromeScroll(),
            ) {
                item(key = "header") {
                    ContextHeader(
                        navController = navController,
                        p = p,
                        tint = tint,
                        sleeve = sleeve,
                        isLiked = isLiked,
                        isThisContext = isThisContext,
                        playing = playing,
                        saved = SongPlayer.library[p.uri] ?: contextSaved,
                        smart = smart,
                        shuffled = isThisContext && (shuffle || smart),
                        genreFiltered = selectedGenre != null,
                        onPlay = ::onPlay,
                        onShuffle = ::onShuffle,
                        onToggleSaved = { vm.toggleContextSaved(p) },
                        onToggleSmart = ::toggleSmart,
                        onAskRemoveDownloads = { askRemoveDownloads = true },
                        onShare = if ((p.type == "playlist" || p.type == "album") && p.uri.isNotBlank()) {
                            { SpotifyCode.show(ShareTarget(p.uri, p.name, p.ownerName, p.coverUri)) }
                        } else null,
                        members = crew,
                        onMembers = { showMembers = true },
                        moving = moving.takeIf { canMove },
                        onMove = { moving = !moving },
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
                if (vm.collabLocked.value && !vm.editableContext.value) contextCollabLockedBanner(p)
                if (finding && findable) item(key = "find") {
                    ImmersiveSearchField(
                        query = find,
                        onQueryChange = { find = it },
                        onSubmit = {},
                        focusRequester = findFocus,
                        placeholder = stringResource(
                            if (p.type == "liked") R.string.find_in_context_edit_text_liked_songs_hint else R.string.find_in_context_edit_text_playlist_hint,
                        ),
                        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                    )
                }
                if (rows.isEmpty() && (find.isNotBlank() || selectedGenre != null)) item(key = "find-empty") {
                    ImmersiveMessageState(
                        if (find.isNotBlank()) stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim())
                        else stringResource(R.string.liked_genre_empty),
                    )
                }
                if (reordering) item(key = "reorder-hint") {
                    Text(
                        stringResource(R.string.playlist_reorder_hint),
                        style = Immersive.Caption.copy(color = Immersive.TextSecondary),
                        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                    )
                }
                val numbered = p.type == "album"
                // While a song is moved: the rows in the order under the finger.
                val (listed, keys) = drag.order?.takeIf { reordering }?.let { o -> o to o.map(PlaylistReorder::key) } ?: shown
                contextTrackRows(
                    vm = vm,
                    drag = drag,
                    listed = listed,
                    keys = keys,
                    totalRows = rows.size,
                    numbered = numbered,
                    reordering = reordering,
                    currentSongId = currentSongId,
                    playing = playing,
                    savedTracks = savedTracks,
                    onSongClick = { song ->
                        dismissKeyboard()
                        tapper.tap(song) {
                            if (selectedGenre == null && SmartShuffle.on.value == p.uri) vm.playSmart(p, song)
                            else playGenreSong(song)
                        }
                    },
                    onSongMore = { menuSong = it },
                )
                if (p.type == "playlist") contextLocalAdditions(p, np.uri)
                // "Recommended songs", as under an own playlist in the official apps (an empty one too).
                if (p.type == "playlist" && vm.editableContext.value && find.isBlank() && !p.isBlend) {
                    immersiveRecommended(vm, p, context, currentSongId)
                }
                if (p.type == "album" && p.footer.isNotEmpty() && find.isBlank()) contextAlbumFooter(p.footer)
                // An album: "More like this", albums close to its first song.
                if (p.type == "album") item(key = "similar") {
                    SimilarAlbums(navController, p.tracks.firstOrNull()?.spotifyTrackId.orEmpty(), p.uri)
                }
            }
        }
        FastScrollbar(listState, Modifier.align(Alignment.CenterEnd))

        // Search, sort and the playlist's menu live in the bar, as the header is the sleeve's.
        val hasActions = findable || p.type == "playlist"
        ImmersiveTopBar(
            title = p.name,
            listState = listState,
            onBack = { navController.navigateUp() },
            actions = if (hasActions) {
                {
                    if (findable && all.isNotEmpty()) ImmersiveBarAction(
                        icon = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.immersive_detail_find),
                        onClick = { finding = !finding },
                        tint = if (finding) Immersive.Accent else Immersive.Text,
                    )
                    if (findable) ImmersiveBarAction(
                        icon = Icons.Rounded.SwapVert,
                        contentDescription = stringResource(R.string.filter_and_sort_sort_section_title),
                        onClick = { sortMenu = true },
                        tint = if (sort.isCustom) Immersive.Text else Immersive.Accent,
                    )
                    if (p.type == "playlist" || (!CatalogRuntime.isCatalogUri(p.uri) &&
                            (p.type == "album" || p.type == "liked" || p.type == "liked-artist"))
                    ) ImmersiveBarAction(
                        icon = Icons.Rounded.MoreHoriz,
                        contentDescription = stringResource(R.string.content_description_context_menu),
                        onClick = { if (p.type == "playlist") playlistMenu = true else albumMenu = true },
                    )
                }
            } else null,
        )
        // Opened from a collaborative-playlist invitation (…?pt=): the playlist is joined from here.
        InviteJoinBar(
            vm,
            p,
            Modifier.align(Alignment.BottomCenter).padding(start = Immersive.Gutter, end = Immersive.Gutter, bottom = Immersive.BottomChrome),
        )
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = Immersive.BottomChrome),
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = Immersive.Raised,
                contentColor = Immersive.Text,
                actionContentColor = Immersive.Accent,
            )
        }
    }
}
