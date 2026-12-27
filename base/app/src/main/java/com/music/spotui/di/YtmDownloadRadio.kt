package com.music.spotui.di

import app.myspoti.engine.R
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.freshYtmAutoplay
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.YtmPlaylistAutoplayPref
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** An online radio tail beside the local queue. Audio stays local until a radio row is reached. */
internal object YtmDownloadRadio {
    const val PROVIDER = "ytmusic-download-radio"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var seed: SongsModel? = null
    private var songs = emptyList<SongsModel>()
    private var waiting = false
    private var failed = false
    private var tried = false
    private var watching: Job? = null
    private val request = YtmAutoplayRequest(scope, ::allowed,
        { uri -> YtmRuntime.account.actions.radio(uri).map(Graph.api::songOf) })

    private fun uri(s: SongsModel) = s.url.removePrefix("catalog:")
    private fun allowed() = ytmDownloadRadioAllowed(YtmRuntime.chosen,
        AutoplayPref.on, SongPlayer.repeatMode.value, DataSaver.active, OfflineStore.isOnline(Graph.app)) &&
        ytmContinueAfterPlaylist(LocalPlayer.contextUri, YtmPlaylistAutoplayPref.on)
    private fun currentSeed(): SongsModel? = LocalPlayer.current()?.let { SongPlayer.localSong(it) }
        ?.takeIf { OfflineSongKey.ytmUri(OfflineSongKey.of(it)) != null }
    private fun matches() = LocalPlayer.active.value && currentSeed()?.url == seed?.url
    private fun notifyQueue() = LocalPlayer.current()?.let { SongPlayer.onLocalQueue(it, LocalPlayer.upcoming(), LocalPlayer.queuedCount()) }

    fun clear() {
        request.cancel(); watching?.cancel(); watching = null
        seed = null; songs = emptyList(); waiting = false; failed = false; tried = false
    }

    /** Called with the local queue; never starts audio or replaces manually queued tracks. */
    fun refresh() {
        val current = currentSeed()
        if (current?.url != seed?.url) { clear(); seed = current }
        if (current == null) return
        if (watching?.isActive != true) watching = scope.launch {
            // Android's online status is not Compose state. Poll only while this download owns a queue.
            try {
                while (LocalPlayer.active.value && seed != null) { delay(2_000); refresh(); notifyQueue() }
            } finally {
                if (watching?.isActive != true) watching = null
            }
        }
        if (!allowed()) {
            request.cancel(); songs = emptyList(); waiting = false; failed = false; tried = false
            return
        }
        if (LocalPlayer.upcoming().isNotEmpty() || tried || request.pending) return
        tried = true; failed = false
        val wanted = current.url
        request.start(uri(current),
            current = { matches() && seed?.url == wanted },
            completed = { candidates ->
                songs = freshYtmAutoplay(uri(current), listOf(current), candidates)
                notifyQueue()
                val advance = waiting && LocalPlayer.upcoming().isEmpty()
                waiting = false
                if (advance) play(songs.firstOrNull()?.url)
            },
            stopped = { waiting = false; notifyQueue() },
            failed = { failed = true; waiting = false; notifyQueue() })
    }

    fun queue(base: SongPlayer.EngineQueue): SongPlayer.EngineQueue {
        if (!matches() || !allowed()) return base
        val rows = songs.map { SongPlayer.QueueItem(it, uri(it), uri(it), PROVIDER) }
        return base.copy(nextUp = base.nextUp + rows,
            nextUpLabel = if (rows.isNotEmpty()) Graph.app.getString(R.string.next_from, seed?.title.orEmpty()) else base.nextUpLabel,
            loadingMore = request.pending, recommendationsFailed = failed)
    }

    /** Explicit Next, or natural EOF. A pause during loading clears the waiting intent. */
    fun atEnd(): Boolean {
        refresh()
        if (!matches() || !allowed() || LocalPlayer.upcoming().isNotEmpty()) return false
        if (songs.isNotEmpty()) { play(songs.first().url); return true }
        waiting = request.pending
        return waiting
    }

    fun replaceRecommendations(candidates: List<SongsModel>): Int {
        refresh()
        val origin = seed ?: return 0
        if (!matches() || !allowed()) return 0
        request.cancel(); waiting = false; tried = true; failed = false
        songs = freshYtmAutoplay(uri(origin), listOf(origin), candidates)
        notifyQueue()
        return songs.size
    }

    fun pause() { waiting = false }
    fun retry() { tried = false; refresh(); notifyQueue() }
    fun remove(uid: String) { songs = songs.filterNot { uri(it) == uid }; notifyQueue() }
    fun move(uid: String, target: String?, after: Boolean) {
        val row = songs.firstOrNull { uri(it) == uid } ?: return
        val more = songs.filterNot { uri(it) == uid }.toMutableList()
        val at = more.indexOfFirst { uri(it) == target }
        more.add(if (at < 0) 0 else at + if (after) 1 else 0, row)
        songs = more; notifyQueue()
    }
    fun play(key: String?) {
        val row = songs.firstOrNull { uri(it) == key?.removePrefix("catalog:") } ?: return
        if (!matches() || !allowed()) return
        // Copy before start stops the local player (and clears this bridge).
        val tail = songs
        val origin = seed ?: return
        YtmWebPlayback.start(row.url, tail, "ytmusic:radio:${uri(origin).substringAfterLast(':')}", origin.title)
    }
}
