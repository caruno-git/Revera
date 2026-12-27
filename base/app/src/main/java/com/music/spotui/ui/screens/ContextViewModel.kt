package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.myspoti.api.PlaylistAccess
import app.myspoti.api.PlaylistMember
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.Glide
import com.music.spotui.data.DataSaver
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.PagePrefetch
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.ScreenCache
import com.music.spotui.data.api.YtmScreens
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalFileMatch
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.offline.LocalPlayPlan
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.getCachedLibraryEntries
import com.music.spotui.di.AppShuffle
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.MixedPlaylistQueue
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.di.YtmWebPlayback
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

internal const val RECS_COUNT = 10

/** Album / playlist page, loaded by Spotify id and laid out like the official app. */
class ContextViewModel(
    private val api: Api = Graph.api,
    private val state: CurrentSongState = Graph.currentSongState,
) : ViewModel() {
    companion object {
        // Last pages shown, process-wide (back / forward / reopen are instant).
        private val recent = object : LinkedHashMap<String, Response<ContextPageModel>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Response<ContextPageModel>>?) = size > 12
        }.let { Collections.synchronizedMap(it) }

        /** Signed out: the pages shown belong to the old account. */
        fun clearCache() {
            recent.clear()
            inflight.values.forEach { it.cancel() }
            inflight.clear()
        }

        // Look-ups started by a touch (see pressHint), joined by the page when it opens.
        private val inflight = ConcurrentHashMap<String, Deferred<Unit>>()
        private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** A playlist up to this long is prefetched whole, longer ones by their first page. */
        private const val WHOLE_PLAYLIST_MAX = 200

        /** Pages likely to be opened next (top of the library, home shortcuts), loaded quietly. */
        fun prefetchSoon(pages: List<Pair<String, String>>) {
            prefetchScope.launch {
                delay(1_000)
                for ((type, id) in pages) {
                    prefetch(type, id)
                    inflight["$type:$id"]?.await()
                }
            }
        }

        /** Start loading a page the user is about to open (first page of tracks). */
        fun prefetch(type: String, id: String) {
            if (id.isBlank() && type != "liked") return
            val key = "$type:$id"
            if (recent[key] is Response.Success || inflight.containsKey(key)) return
            inflight[key] = prefetchScope.async {
                try {
                    val api = Graph.api
                    val flow = when (type) {
                        "album" -> api.getAlbumPage(id)
                        "liked" -> api.getLikedPage()
                        else -> api.getPlaylistPage(id)
                    }
                    var first: Response<ContextPageModel>? = null
                    val settled = flow.first { r ->
                        if (r is Response.Loading) return@first false
                        if (first == null) first = r
                        r !is Response.Success || type != "playlist" || r.data.complete || r.data.tracks.size > WHOLE_PLAYLIST_MAX
                    }
                    val shown = (settled as? Response.Success)?.takeIf { it.data.complete } ?: first
                    if (shown is Response.Success) {
                        recent[key] = shown
                        val p = shown.data
                        if (!p.uri.startsWith("ytmusic:") && p.type != "liked" && p.type != "liked-artist") {
                            SongPlayer.libraryContains(
                                p.tracks.mapNotNull { s -> s.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } } + p.uri,
                            )
                        }
                        if (p.coverUri.startsWith("http") && !DataSaver.metered) {
                            runCatching { Glide.with(Graph.app).downloadOnly().load(p.coverUri).submit() }
                        }
                    }
                } catch (t: CancellationException) {
                    throw t
                } catch (e: Exception) {
                    AppLog.d("context prefetch failed for $key: ${e.message}")
                } finally {
                    inflight.remove(key)
                }
            }
        }
    }

    private val _page = MutableStateFlow<Response<ContextPageModel>>(Response.Loading())
    val page: StateFlow<Response<ContextPageModel>> = _page
    val savedUris = mutableStateOf<Set<String>>(emptySet())
    val contextSaved = mutableStateOf(false)
    /** The page is a playlist the user may change: only there can a track be removed. */
    val editableContext = mutableStateOf(false)
    /** Who can change this playlist: more than one when it is collaborative (their faces in the header). */
    val members = mutableStateOf<List<PlaylistMember>>(emptyList())
    /** On a collaborative playlist: who added each row (by row id, then by song). */
    val adders = mutableStateOf<Map<String, PlaylistMember>>(emptyMap())
    /** Someone else's collaborative playlist this account was never invited to: it can't add to it. */
    val collabLocked = mutableStateOf(false)
    private var key: String? = null
    private var savedChecked = 0

    internal fun seedStateForTest(cacheKey: String, response: Response<ContextPageModel>) {
        key = cacheKey
        _page.value = response
    }

    private var lastType = ""
    private var lastId = ""

    /** A pull-to-refresh is reading the page again. */
    val refreshing = mutableStateOf(false)

    /** "Recommended songs" under an own playlist; null until asked. */
    val recs = mutableStateOf<List<SongsModel>?>(null)
    /** Suggested already (shown, added or refreshed away): not suggested again on this page. */
    private val recsSeen = LinkedHashSet<String>()
    private var recsJob: Job? = null

    /** Asks Spotify for songs that fit [p] (its name when it is empty), [refresh] for new ones. */
    fun loadRecs(p: ContextPageModel, refresh: Boolean = false) {
        if (recsJob?.isActive == true) return
        if (!refresh && recs.value != null) return
        recsJob = viewModelScope.launch(Dispatchers.IO) {
            val inList = p.tracks.mapTo(HashSet()) { it.spotifyTrackId }
            val skip = (inList + recsSeen).map { "spotify:track:$it" }
            val got = runCatching { MyspotiRuntime.api.playlists.recommended(p.uri, limit = RECS_COUNT, skip = skip) }
                .getOrDefault(emptyList()).map(api::songOf)
                .filter { it.spotifyTrackId !in inList && it.spotifyTrackId !in recsSeen }
            got.forEach { recsSeen += it.spotifyTrackId }
            recs.value = got
        }
    }

    /** [song] added to the playlist: it leaves the suggestions at once, and one more is asked for when few remain. */
    fun takeRec(p: ContextPageModel, song: SongsModel) {
        val left = recs.value.orEmpty().filter { it.spotifyTrackId != song.spotifyTrackId }
        recs.value = left
        if (left.size < 3) loadRecs(p, refresh = true)
    }

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        reload()
    }

    /** Set by [reload]: the next load skips the short-lived caches (whole Liked list, playlist songs). */
    private var fresh = false

    /** After an edit (name, cover, description): the page from the server again. */
    fun reload() {
        val k = key ?: return
        recent.remove(k)
        key = null
        fresh = true
        savedChecked = 0
        load(lastType, lastId)
    }

    private var warmedFor = ""

    fun load(type: String, id: String) {
        lastType = type
        lastId = id
        val cacheKey = "$type:$id"
        if (key == cacheKey) return
        key = cacheKey
        recent[cacheKey]?.let { _page.value = it }
        val pending = inflight[cacheKey]
        viewModelScope.launch(Dispatchers.IO) {
            var fromDisk = false
            val youtubeMusic = id.startsWith("ytmusic:") || (type == "liked" && YtmRuntime.chosen)
            val offlineUri = if (youtubeMusic) {
                if (type == "liked") YtmScreens.LIKED_MUSIC_URI else id
            } else when (type) {
                "album", "playlist" -> "spotify:$type:$id"
                "liked" -> "spotify:collection:tracks"
                else -> null
            }
            if (_page.value !is Response.Success && offlineUri != null) {
                OfflineCollections.offlinePage(offlineUri)?.let { fromDisk = true; _page.value = Response.Success(it) }
            }
            if (!youtubeMusic && _page.value !is Response.Success && type == "playlist") {
                ScreenCache.page(id).read()?.let { fromDisk = true; _page.value = Response.Success(it) }
            }
            if (pending != null && _page.value !is Response.Success && NetworkStatus.awaitOnline()) {
                runCatching { pending.await() }
                recent[cacheKey]?.let { _page.value = it }
            }
            val force = fresh.also { fresh = false }
            val flow = when (type) {
                "album" -> api.getAlbumPage(id)
                "liked" -> api.getLikedPage(full = force)
                "liked-artist" -> api.getLikedByArtistPage(id.substringBefore('|'), id.substringAfter('|', ""))
                else -> api.getPlaylistPage(id, force = force)
            }
            if (type == "liked" && !youtubeMusic) {
                fun show(songs: List<SongsModel>) {
                    val current = (_page.value as? Response.Success)?.data ?: return
                    val updated = Response.Success(
                        current.copy(
                            tracks = songs,
                            metaLine = Graph.app.resources.getQuantityString(R.plurals.liked_songs_header_metadata_text, songs.size, songs.size),
                        ),
                    )
                    _page.value = updated
                    recent[cacheKey] = updated
                }
                viewModelScope.launch(Dispatchers.IO) {
                    SongPlayer.likedTaps.collect { (trackId, liked) ->
                        if (liked) return@collect
                        val current = (_page.value as? Response.Success)?.data ?: return@collect
                        if (current.tracks.any { it.spotifyTrackId == trackId }) show(current.tracks.filterNot { it.spotifyTrackId == trackId })
                    }
                }
                viewModelScope.launch(Dispatchers.IO) {
                    SongPlayer.likedChanges.drop(1).collectLatest {
                        api.mergeLikedHead()?.let(::show)
                        delay(2_500)
                        api.mergeLikedHead()?.let(::show)
                    }
                }
            }
            try {
                flow.collect { r ->
                    if (r is Response.Loading && _page.value is Response.Success) return@collect
                    if (r is Response.Error && fromDisk && _page.value is Response.Success) return@collect
                    if (r is Response.Success && !r.data.complete &&
                        (_page.value as? Response.Success)?.data?.let { it.uri == r.data.uri && it.tracks.size > r.data.tracks.size } == true
                    ) return@collect
                    _page.value = r
                    if (r is Response.Success) {
                        recent[cacheKey] = r
                        val p = r.data
                        if (warmedFor != p.uri) {
                            warmedFor = p.uri
                            viewModelScope.launch { runCatching { ExtensionAudio.warm(p.tracks) } }
                        }
                        if (type == "playlist" && p.complete) PagePrefetch.refreshed(id, p)
                        if (p.complete) viewModelScope.launch { runCatching { ExtensionAudio.listGrew(p.uri, playedSort.apply(p.tracks)) } }
                        if ((savedChecked == 0 && p.tracks.isNotEmpty()) || (p.complete && savedChecked < 2)) {
                            savedChecked = if (p.complete) 2 else 1
                            refreshSaved(p)
                        }
                    }
                }
            } finally {
                refreshing.value = false
            }
        }
    }

    private fun refreshSaved(p: ContextPageModel) = viewModelScope.launch {
        if (p.uri.startsWith("ytmusic:")) return@launch
        if (p.type == "liked" || p.type == "liked-artist") {
            savedUris.value = p.tracks.map { "spotify:track:${it.spotifyTrackId}" }.toSet()
            return@launch
        }
        val uris = p.tracks.mapNotNull { s -> s.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } } + p.uri
        launch {
            val saved = SongPlayer.libraryContains(uris)
            savedUris.value = saved
            contextSaved.value = p.uri in saved
            if (p.type == "playlist") {
                val listed = withContext(Dispatchers.IO) { getCachedLibraryEntries(Graph.app) }
                if (LibraryEdits.listedButNotSaved(p.uri, saved, listed)) {
                    AppLog.d("library: ${p.uri} listed but not saved, the list is read again")
                    LibraryEdits.reloadSoon()
                }
            }
        }
        if (p.type == "playlist") editableContext.value = withContext(Dispatchers.IO) {
            runCatching { EditablePlaylists.load().any { it.id == p.uri.substringAfterLast(':') } }.getOrDefault(false)
        }
        if (p.type == "playlist" && !p.isBlend) members.value = withContext(Dispatchers.IO) {
            runCatching { MyspotiRuntime.api.playlists.members(p.uri) }.getOrDefault(emptyList())
        }
        val crew = members.value.associateBy { it.username }
        adders.value = if (crew.size < 2) emptyMap() else withContext(Dispatchers.IO) {
            runCatching {
                val out = HashMap<String, PlaylistMember>()
                MyspotiRuntime.api.playlists.addedBy(p.uri).forEach { r ->
                    val m = crew[r.username] ?: return@forEach
                    if (r.rowUid.isNotBlank()) out["row:" + r.rowUid] = m
                    out.putIfAbsent("song:" + r.trackUri.substringAfterLast(':'), m)
                }
                out
            }.getOrDefault(emptyMap())
        }
        collabLocked.value = p.type == "playlist" && !p.isBlend && !editableContext.value && withContext(Dispatchers.IO) {
            runCatching { MyspotiRuntime.api.playlists.access(p.uri) == PlaylistAccess.COLLABORATIVE }.getOrDefault(false)
        }
    }

    /**
     * Owner, from the "Shared with" list: a member becomes a collaborator or a listener, or leaves
     * the playlist ([collaborator] null). The list answers at once; a refusal puts back what Spotify has.
     */
    fun changeMember(p: ContextPageModel, m: PlaylistMember, collaborator: Boolean?, onDone: (Boolean) -> Unit) {
        val before = members.value
        members.value = if (collaborator == null) before.filter { it.username != m.username }
        else before.map { if (it.username == m.username) it.copy(isCollaborator = collaborator) else it }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    if (collaborator == null) MyspotiRuntime.api.playlists.removeMember(p.uri, m.username)
                    else MyspotiRuntime.api.playlists.setMemberCollaborator(p.uri, m.username, collaborator)
                }.isSuccess
            }
            if (!ok) members.value = withContext(Dispatchers.IO) {
                runCatching { MyspotiRuntime.api.playlists.members(p.uri) }.getOrDefault(before)
            }
            onDone(ok)
        }
    }

    fun toggleContextSaved(p: ContextPageModel) {
        if (p.uri.startsWith("ytmusic:")) return
        val on = !(SongPlayer.library[p.uri] ?: contextSaved.value)
        Haptics.toggle(on)
        contextSaved.value = on
        SongPlayer.setSaved(p.uri, on)
    }

    /**
     * The track left this page's playlist: its row goes at once, so the list answers the tap
     * without waiting for Spotify (the write reads every page of the playlist first). A
     * failure puts the page back from the server.
     */
    fun dropTrack(song: SongsModel) {
        val k = key ?: return
        val current = (_page.value as? Response.Success)?.data ?: return
        val at = if (song.rowUid.isNotBlank()) current.tracks.indexOfFirst { it.rowUid == song.rowUid }
        else current.tracks.indexOfFirst { it.id == song.id }
        if (at < 0) return
        val updated = Response.Success(current.copy(tracks = current.tracks.toMutableList().apply { removeAt(at) }))
        _page.value = updated
        recent[k] = updated
    }

    private val moveWrites = Mutex()

    /**
     * A row of this page's playlist moved by hand: the list takes its new order at once, then
     * Spotify is told. A refusal puts the order back as it was and [onDone] gets false. Returns
     * false when the page could not take the move (its rows changed under the drag).
     */
    fun moveRow(move: PlaylistReorder.RowMove, onDone: (Boolean) -> Unit): Boolean {
        val k = key ?: return false
        val current = (_page.value as? Response.Success)?.data ?: return false
        val tracks = PlaylistReorder.applied(current.tracks, move) { it.rowUid } ?: return false
        val updated = Response.Success(current.copy(tracks = tracks))
        _page.value = updated
        recent[k] = updated
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                moveWrites.withLock {
                    runCatching { MyspotiRuntime.api.playlists.moveTracks(current.uri, listOf(move.uid), move.beforeUid) }.isSuccess
                }
            }
            val id = current.uri.substringAfterLast(':')
            if (ok) withContext(Dispatchers.IO) {
                Api.invalidatePlaylist(id)
                val now = (_page.value as? Response.Success)?.data?.takeIf { it.uri == current.uri } ?: return@withContext
                PagePrefetch.refreshed(id, now)
                OfflineCollections.sync(now)
            } else if (_page.value === updated) {
                _page.value = Response.Success(current)
                recent[k] = Response.Success(current)
            } else reload()
            onDone(ok)
        }
        return true
    }

    /** A name or description just saved shows in the header at once; the page is read again behind it. */
    fun showDetails(name: String, description: String) {
        val k = key ?: return
        val current = (_page.value as? Response.Success)?.data ?: return
        val updated = Response.Success(current.copy(name = name, description = description))
        _page.value = updated
        recent[k] = updated
    }

    /**
     * Smart shuffle (Spotify keeps its own for Premium): the playlist shuffled, with one of
     * Spotify's recommendations for it after every [SmartShuffle.EVERY] songs.
     */
    fun playSmart(p: ContextPageModel, first: SongsModel?) {
        viewModelScope.launch {
            val whole = if (p.complete) p else wholeList(page) ?: p
            if (SmartShuffle.on.value != p.uri) return@launch
            SmartShuffle.start(whole, first)
        }
    }

    /** The order the list was last played in from this page, for the songs that load after the pick. */
    private var playedSort = TrackOrder()

    fun play(p: ContextPageModel, song: SongsModel, sort: TrackOrder = TrackOrder(), forceOrder: Boolean = false) {
        if (YtmRuntime.chosen && song.url.startsWith("catalog:ytmusic:track:")) {
            YtmWebPlayback.start(song.url, sort.apply(p.tracks), p.uri, p.name, shuffle = state.shuffle.value)
            return
        }
        playedSort = sort
        val app = Graph.app
        val store = OfflineStore
        val limited = DataSaver.active || !store.isOnline(app)
        if (!limited && SongPlayer.activeDevice.value != null && !LocalFileMatch.run { song.isDeviceFile || song.isUnmatchedLocal }) {
            playOnSpotify(p, song, sort, forceOrder)
            return
        }
        val orderedDownloads = sort.apply(p.tracks)
        if (SongPlayer.activeDevice.value == null && MixedPlaylistQueue.hasDownloads(orderedDownloads)) {
            MixedPlaylistQueue.start(orderedDownloads, song, state.shuffle.value, p.name, p.uri)
            return
        }
        with(LocalFileMatch) {
            val sorted = sort.apply(p.tracks)
            if (song.isUnmatchedLocal) {
                val after = sorted.drop(sorted.indexOfFirst { it.id == song.id && it.rowUid == song.rowUid } + 1)
                val next = (after + sorted).firstOrNull { !it.isUnmatchedLocal } ?: return
                return play(p, next, sort, forceOrder)
            }
            if (!limited && !Extensions.hasAudioSource() && MixedPlaylistQueue.isMixed(sorted)) {
                MixedPlaylistQueue.start(sorted, song, state.shuffle.value, p.name, p.uri)
                return
            }
            if (song.isDeviceFile) {
                viewModelScope.launch {
                    val files = LocalMusic.tracks(Graph.app).associateBy { key(it) }
                    val list = sorted.mapNotNull { files[it.url] }
                    val at = list.indexOfFirst { key(it) == song.url }.coerceAtLeast(0)
                    if (list.isNotEmpty()) LocalPlayer.play(list, at, shuffle = state.shuffle.value, context = p.name, contextUri = p.uri)
                }
                return
            }
        }
        val ids = LocalPlayPlan.localIds(
            sort.apply(p.tracks).map { it.spotifyTrackId },
            song.spotifyTrackId,
            p.complete,
            offline = !store.isOnline(app),
            dataSaver = DataSaver.active,
            isDownloaded = store::isDownloaded,
        )
        if (ids != null) {
            val local = ids.mapNotNull { store.tracks[it] }
            val at = local.indexOfFirst { it.trackId == song.spotifyTrackId }.coerceAtLeast(0)
            if (limited && local.size < p.tracks.size) {
                Toast.makeText(app, app.getString(R.string.offline_only_downloaded, local.size, p.tracks.size), Toast.LENGTH_SHORT).show()
            }
            LocalPlayer.play(local.map(store::toLocalTrack), at, shuffle = state.shuffle.value, context = p.name, contextUri = p.uri)
            return
        }
        if (!limited && Extensions.hasAudioSource()) {
            val shuffle = state.shuffle.value
            val ordered = sort.apply(p.tracks)
            SongPlayer.playThroughExtensions(song.spotifyTrackId, song, p.name, { playOnSpotify(p, song, sort, forceOrder) }, songs = ordered, contextUri = p.uri) { isLatest, _ ->
                ExtensionAudio.playList(ordered, song, p.name, shuffle, p.uri, isLatest).also { played ->
                    val whole = (_page.value as? Response.Success)?.data?.takeIf { it.uri == p.uri && it.complete && !p.complete }
                    if (played && whole != null) ExtensionAudio.listGrew(p.uri, sort.apply(whole.tracks))
                }
            }
            return
        }
        playOnSpotify(p, song, sort, forceOrder)
    }

    private fun playOnSpotify(p: ContextPageModel, song: SongsModel, sort: TrackOrder, forceOrder: Boolean) {
        state.updateQueue(p.tracks)
        SongPlayer.registerContextName(p.uri, p.name)
        if (p.type == "liked" || p.type == "liked-artist") SongPlayer.registerLikedSongs(p.tracks.map { it.url })
        val order = if (sort.isCustom && p.type != "liked-artist" && !forceOrder) null
        else sort.apply(p.tracks).filter { it.spotifyTrackId.isNotBlank() }.map { "spotify:track:${it.spotifyTrackId}" }
        if (AppShuffle.play(p, song, order)) {
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
            return
        }
        if (order != null) state.updateQueue(sort.apply(p.tracks))
        SongPlayer.playSong(song.url, contextUri = p.uri, order = order, askExtensions = false)
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
    }
}
