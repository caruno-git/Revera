package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.offline.LocalPlayPlan
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections

/** LRU cache and paged flow helpers for Android Auto browse and playback contexts. */
internal object AutoBrowserPages {
    const val TIMEOUT_MS = 15_000L
    const val READY_WAIT_MS = 25_000L
    const val LIKED_URI = "spotify:collection:tracks"
    const val SHOW = "show"

    private const val MAX_PAGES = 30
    private const val FULL_LIST_MS = 120_000L

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Contexts recently listed, so a tap plays with the right queue: the last few only, in LRU order.
    private val pages: MutableMap<String, ContextPageModel> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ContextPageModel>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ContextPageModel>) =
                size > MAX_PAGES
        },
    )

    fun get(uri: String): ContextPageModel? = pages[uri]

    fun put(page: ContextPageModel) {
        pages[page.uri] = page
    }

    fun clear() {
        pages.clear()
    }

    /** [MyspotiRuntime.api.ready], waited for (bounded) — the page loads after the car connects. */
    suspend fun awaitPlayer(): Boolean =
        MyspotiRuntime.api.ready.value ||
            withTimeoutOrNull(READY_WAIT_MS) { MyspotiRuntime.api.ready.first { it } } != null

    /** The first non-loading answer of [load] within [TIMEOUT_MS]. */
    suspend fun <T> firstResult(load: suspend () -> Flow<Response<T>>): T? =
        withTimeoutOrNull(TIMEOUT_MS) {
            (load().first { it !is Response.Loading } as? Response.Success)?.data
        }

    /** The last answer of [load] within [TIMEOUT_MS] (a flow that answers in steps); null when none came. */
    suspend fun <T> lastResult(load: suspend () -> Flow<Response<T>>): T? {
        var last: T? = null
        withTimeoutOrNull(TIMEOUT_MS) { load().collect { if (it is Response.Success) last = it.data } }
        return last
    }

    /**
     * The songs of a list node ("liked", "pl:<id>", "al:<id>"): its first answer, to show at once.
     * A long playlist comes in steps; the rest keeps coming after, and the list kept for a tap
     * ([pages]) grows with it so the song tapped queues the whole list, not just its first page.
     */
    suspend fun contextPage(node: String): ContextPageModel? {
        val load: suspend () -> Flow<Response<ContextPageModel>> = when {
            node == "liked" -> { { Graph.api.getLikedPage() } }
            node.startsWith("pl:") -> { { Graph.api.getPlaylistPage(node.removePrefix("pl:")) } }
            node.startsWith("al:") -> { { Graph.api.getAlbumPage(node.removePrefix("al:")) } }
            else -> return null
        }
        val first = CompletableDeferred<ContextPageModel?>()
        scope.launch {
            var latest: ContextPageModel? = null
            withTimeoutOrNull(FULL_LIST_MS) {
                load().collect { r ->
                    when (r) {
                        is Response.Success -> {
                            latest = r.data
                            pages[r.data.uri] = r.data
                            if (r.data.tracks.isNotEmpty()) {
                                SongPlayer.updateCarFallbackSongs(r.data.uri, r.data.tracks)
                            }
                            if (!first.isCompleted && (r.data.tracks.isNotEmpty() || r.data.complete)) {
                                first.complete(r.data)
                            }
                        }
                        is Response.Error -> if (!first.isCompleted) first.complete(latest)
                        else -> Unit
                    }
                }
            }
            if (!first.isCompleted) first.complete(latest)
        }
        return withTimeoutOrNull(TIMEOUT_MS) { first.await() }
    }

    /** The list node of a context uri a song's media id names, to read it again ([contextPage]). */
    fun nodeOf(contextUri: String): String? = when {
        contextUri == LIKED_URI -> "liked"
        contextUri.startsWith("spotify:playlist:") -> "pl:" + contextUri.removePrefix("spotify:playlist:")
        contextUri.startsWith("spotify:album:") -> "al:" + contextUri.removePrefix("spotify:album:")
        else -> null
    }
}

/** Handles playback commands triggered from Android Auto media items. */
internal object AutoBrowserPlayback {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun play(mediaId: String) {
        val parts = mediaId.split("|", limit = 3)
        if (parts.size < 3) return
        when (parts[0]) {
            "t" -> playTrack(parts[1].ifBlank { null }, parts[2])
            "shuf" -> playShuffled(parts[1].ifBlank { null }, parts[2])
            "d" -> playDownloaded(parts[1], parts[2])
            "radio" -> startRadio(parts[1], parts[2])
        }
    }

    private fun onMain(block: () -> Unit) {
        mainHandler.post(block)
    }

    private fun playShuffled(contextUri: String?, fallbackKey: String, reread: Boolean = true) {
        val page = contextUri?.let(AutoBrowserPages::get)
        val node = contextUri?.takeIf { page == null && reread }?.let(AutoBrowserPages::nodeOf)
        if (node != null) {
            AutoBrowserPages.scope.launch {
                AutoBrowserPages.contextPage(node)?.let(AutoBrowserPages::put)
                onMain { playShuffled(contextUri, fallbackKey, reread = false) }
            }
            return
        }
        if (page != null) SongPlayer.registerContextName(page.uri, page.name)
        playTrack(contextUri, page?.tracks?.randomOrNull()?.url ?: fallbackKey, reread = false)
        onMain { SongPlayer.setShuffle(true) }
    }

    private fun playTrack(contextUri: String?, key: String, reread: Boolean = true) {
        val page = contextUri?.let(AutoBrowserPages::get)
        // A list the car showed before this process started (or one listed long ago): read again,
        // so the song plays on in its list and not alone, then its radio (BUG-15).
        val node = contextUri?.takeIf { page == null && reread }?.let(AutoBrowserPages::nodeOf)
        if (node != null) {
            AutoBrowserPages.scope.launch {
                AutoBrowserPages.contextPage(node)?.let(AutoBrowserPages::put)
                onMain { playTrack(contextUri, key, reread = false) }
            }
            return
        }
        val song = page?.tracks?.firstOrNull { it.url == key }
        // A downloaded song plays its file, not the stream (the phone's rule, see LocalPlayPlan):
        // offline or on the data saver the list's downloaded songs, online the whole list when it
        // is all downloaded; a lone downloaded song (search) always.
        val store = OfflineStore
        val id = song?.spotifyTrackId?.ifBlank { null } ?: key.removePrefix("spotify:track:")
        val ids = if (page != null) {
            LocalPlayPlan.localIds(
                page.tracks.map { it.spotifyTrackId.ifBlank { it.url } },
                id,
                page.complete,
                offline = !store.isOnline(Graph.app),
                dataSaver = DataSaver.active,
                isDownloaded = store::isDownloaded,
            )
        } else if (store.isDownloaded(id)) {
            listOf(id)
        } else {
            null
        }
        if (ids != null) {
            val local = ids.mapNotNull { store.tracks[it] }
            val at = local.indexOfFirst { it.trackId == id }
            if (at >= 0) {
                onMain {
                    LocalPlayer.play(
                        local.map(store::toLocalTrack),
                        at,
                        shuffle = Graph.currentSongState.shuffle.value,
                        context = page?.name ?: local[at].title,
                        contextUri = page?.uri.orEmpty(),
                    )
                }
                return
            }
        }
        if (page != null) {
            Graph.currentSongState.updateQueue(page.tracks)
            SongPlayer.registerContextName(page.uri, page.name)
            if (page.type == "liked") SongPlayer.registerLikedSongs(page.tracks.map { it.url })
        }
        // The list's songs: an audio-source extension then plays the list on from the song, as on
        // the phone, instead of the song alone and its radio. Spotify plays the context anyway.
        // A show's episodes play in the show, as on its screen: Spotify's queue, never the extensions'.
        SongPlayer.playSong(key, contextUri = contextUri, songs = page?.tracks?.takeIf { page.type != AutoBrowserPages.SHOW })
        song?.let { Graph.currentSongState.updateSongState(it.coverUri, it.title, it.singer, true, it.id, 0, it.album) }
    }

    /** The Downloads tab: always the files, from the tapped song on. */
    private fun playDownloaded(listUri: String, trackId: String) {
        val store = OfflineStore
        val local = AutoBrowserTree.downloadedIds(listUri).mapNotNull { store.tracks[it] }
        val at = local.indexOfFirst { it.trackId == trackId }
        if (at < 0) return
        val name = OfflineCollections.collections[listUri]?.name ?: Graph.app.getString(R.string.aa_downloaded_songs)
        onMain {
            LocalPlayer.play(
                local.map(store::toLocalTrack),
                at,
                shuffle = Graph.currentSongState.shuffle.value,
                context = name,
                contextUri = listUri,
            )
        }
    }

    /**
     * "Start radio": Spotify's radio playlist for the song / artist / list, played from its first
     * song. A list that has no radio of its own falls back to the radio of [fallbackSong].
     */
    private fun startRadio(seed: String, fallbackSong: String) {
        AutoBrowserPages.scope.launch {
            val id = Graph.api.radioPlaylistId(seed)
                ?: fallbackSong.takeIf { it.startsWith("spotify:track:") }?.let { Graph.api.radioPlaylistId(it) }
                ?: return@launch
            val page = AutoBrowserPages.contextPage("pl:$id")?.takeIf { it.tracks.isNotEmpty() } ?: return@launch
            AutoBrowserPages.put(page)
            play("t|${page.uri}|${page.tracks.first().url}")
        }
    }
}
