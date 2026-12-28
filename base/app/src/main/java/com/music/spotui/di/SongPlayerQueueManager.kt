/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import app.myspoti.api.NowPlaying as ApiNowPlaying
import app.myspoti.api.Queue as ApiQueue
import app.myspoti.engine.BuildConfig
import app.myspoti.host.android.AppLog
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalFileMatch
import com.music.spotui.data.local.LocalFileMatch.isDeviceFile
import com.music.spotui.data.local.LocalFileMatch.isUnmatchedLocal
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.LastSession
import com.music.spotui.extensions.ExtensionAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns queue state ([engineQueue], [apiQueue]) and serialized queue edit operations across
 * Spotify, LocalPlayer, MixedPlaylistQueue, and YouTube Music.
 */
internal class SongPlayerQueueManager(private val core: SongPlayerState) {

    private companion object {
        const val QUEUE_READY_MS = 12_000L
        const val QUEUE_ECHO_MS = 2_500L
        /** Songs per call of Spotify's queue: a whole playlist in one call is a long wait for the page. */
        const val QUEUE_BATCH = 100
        const val STALE_MS = 1_500L
    }

    private val _queue = mutableStateOf(SongPlayer.EngineQueue())
    val engineQueue: State<SongPlayer.EngineQueue> get() = _queue

    var apiQueue: ApiQueue? = null
        private set

    /**
     * The queue saved at the last exit is on screen and nothing has played since: an empty queue
     * from Spotify (its session ended while the app was away, after a while) does not wipe it.
     */
    @Volatile var restoredQueuePending: Boolean = false

    /**
     * Queue edits, one at a time and each after Spotify has shown the one before. Sent together
     * they raced in the Web Player: "move up into the queue" (add + remove) lost its remove and
     * left the song twice.
     */
    private val queueLock = Mutex()
    private val queueMovesInFlight = AtomicInteger()
    private val staleOrders = Collections.synchronizedSet(HashSet<Pair<List<String>, List<String>>>())
    @Volatile private var staleUntil = 0L

    /**
     * Debug builds: a queue drawn with no player behind it (QueueProbeActivity, to drag rows on an
     * emulator); its moves are applied to it at once, as the local player reports them.
     */
    @Volatile private var probeQueue = false

    fun setQueue(q: SongPlayer.EngineQueue) {
        _queue.value = q
    }

    fun setRestoredQueue(q: SongPlayer.EngineQueue) {
        restoredQueuePending = true
        _queue.value = q
    }

    // -- Queue observation & helpers --

    fun publishMixedQueue() {
        core.main.post { MixedPlaylistQueue.toEngineQueue()?.let { _queue.value = it } }
    }

    /** Back from the local player: the Spotify queue again. */
    fun restoreEngineQueue() {
        core.main.post {
            if (MixedPlaylistQueue.active) {
                MixedPlaylistQueue.toEngineQueue()?.let { _queue.value = it }
                return@post
            }
            val q = apiQueue
            if (q == null || (restoredQueuePending && q.current == null && q.queued.isEmpty() && q.nextUp.isEmpty())) {
                return@post
            }
            _queue.value = SongPlayer.EngineQueue()
            applyQueue(q)
        }
    }

    fun applyQueue(q: ApiQueue?) {
        apiQueue = q
        if (MixedPlaylistQueue.active) {
            MixedPlaylistQueue.toEngineQueue()?.let { _queue.value = it }
            return
        }
        if (restoredQueuePending && q != null && q.current == null && q.queued.isEmpty() && q.nextUp.isEmpty()) return
        if (q == null || LocalPlayer.active.value) return
        if (queueMovesInFlight.get() > 0) return
        if (SystemClock.elapsedRealtime() < staleUntil && order(q) in staleOrders) return
        fun items(list: List<ApiNowPlaying>) = list
            .filter { core.isPlayableUri(it.uri) }
            .map { SongPlayer.QueueItem(core.songOf(it), it.uri, it.uid.orEmpty(), "") }
        val queuedItems = items(q.queued)
        val nextUpItems = items(q.nextUp)
        val hasRealUpcoming = q.queued.any { core.isPlayableUri(it.uri) } ||
            q.nextUp.any { core.isPlayableUri(it.uri) && it.provider != "autoplay" }
        SongPlayer.skipController.updatePlayableTailFromQueue(
            currentQueueUri = q.current?.uri.orEmpty(),
            hasUpcoming = hasRealUpcoming,
        )
        _queue.value = SongPlayer.EngineQueue(
            current = q.current?.let(core::songOf),
            queued = queuedItems,
            nextUp = nextUpItems,
        )
        SongPlayer.sessionStore.saveSpotifyQueue()
    }

    /** The page's queue from the song [id] on, for the saved session. */
    fun spotifyQueueOf(id: String): List<SongsModel> {
        val q = _queue.value
        if (LocalPlayer.active.value || id.isBlank()) return emptyList()
        return LastSession.queueFor(id, listOfNotNull(q.current) + (q.queued + q.nextUp).map { it.song })
    }

    fun hasUpcomingPlayable(): Boolean {
        val raw = apiQueue
        if (raw != null) {
            return raw.queued.any { core.isPlayableUri(it.uri) } || raw.nextUp.any { core.isPlayableUri(it.uri) }
        }
        val q = _queue.value
        return q.queued.isNotEmpty() || q.nextUp.isNotEmpty()
    }

    fun hasNonAutoplayUpcomingPlayable(): Boolean {
        val raw = apiQueue ?: return _queue.value.let { it.queued.isNotEmpty() || it.nextUp.isNotEmpty() }
        return raw.queued.any { core.isPlayableUri(it.uri) } ||
            raw.nextUp.any { core.isPlayableUri(it.uri) && it.provider != "autoplay" }
    }

    fun nonAutoplayUpcomingCount(): Int {
        val raw = apiQueue ?: return -1
        return raw.queued.count { core.isPlayableUri(it.uri) } +
            raw.nextUp.count { core.isPlayableUri(it.uri) && it.provider != "autoplay" }
    }

    fun hasNonAutoplaySongAfter(): Boolean {
        if (apiQueue != null) return hasNonAutoplayUpcomingPlayable()
        if (core.api.player.state.value?.next?.provider == "autoplay") return _queue.value.queued.isNotEmpty()
        return hasSongAfter()
    }

    fun upcomingTailSongs(current: SongsModel?): List<SongsModel> {
        val raw = apiQueue
        val tail = if (raw != null) {
            (raw.queued + raw.nextUp.filter { it.provider != "autoplay" })
                .filter { core.isPlayableUri(it.uri) }.takeLast(4).map(core::songOf)
        } else {
            (_queue.value.queued + _queue.value.nextUp).takeLast(4).map { it.song }
        }
        return if (tail.isEmpty() && current != null) listOf(current) else tail
    }

    /** A song comes after the one playing (the next one, or something queued): a skip has somewhere to go. */
    fun hasSongAfter(): Boolean =
        core.nowPlayingState.value.next != null || (_queue.value.queued + _queue.value.nextUp).isNotEmpty()

    /** [first] then the engine's songs after it, for the extensions' list. */
    fun upcomingSongs(first: SongsModel): List<SongsModel> {
        val up = _queue.value.let { it.queued + it.nextUp }
            .map { it.song }
            .filter { it.spotifyTrackId.isNotBlank() }
        val from = up.indexOfFirst { it.spotifyTrackId == first.spotifyTrackId }
        return listOf(first) + if (from >= 0) up.drop(from + 1) else up.filter { it.spotifyTrackId != first.spotifyTrackId }
    }

    // -- Queue mutations --

    private fun apiItem(item: SongPlayer.QueueItem): ApiNowPlaying? =
        apiQueue?.let { q ->
            val all = q.queued + q.nextUp
            all.firstOrNull { it.uri == item.uri && (item.uid.isBlank() || it.uid == item.uid) }
                ?: all.firstOrNull { it.uri == item.uri }
        }

    private suspend fun liveItem(item: SongPlayer.QueueItem): ApiNowPlaying? {
        apiItem(item)?.let { return it }
        val q = withTimeoutOrNull(QUEUE_READY_MS) {
            core.api.player.queue.first { q -> q != null && (q.queued + q.nextUp).any { it.uri == item.uri } }
        } ?: return null.also { AppLog.d("queue edit: ${item.uri} not in the page's queue, edit dropped") }
        val all = q.queued + q.nextUp
        return all.firstOrNull { it.uri == item.uri && it.uid == item.uid } ?: all.firstOrNull { it.uri == item.uri }
    }

    private fun queueCommand(block: suspend () -> Unit) {
        core.scope.launch {
            queueLock.withLock {
                runCatching { block() }.onFailure {
                    if (it is CancellationException) throw it
                    Log.w(SongPlayerConst.TAG, "queue edit failed: ${it.message}")
                }
            }
        }
    }

    /** Waits (at most [QUEUE_ECHO_MS]) for Spotify's queue to show [done]; the queue then, or null. */
    private suspend fun awaitQueue(done: (ApiQueue) -> Boolean): ApiQueue? =
        withTimeoutOrNull(QUEUE_ECHO_MS) { core.api.player.queue.first { it != null && done(it) } }

    /** "Play next": first in the queue, right after the current track. */
    fun playNext(trackId: String) {
        if (trackId.isBlank()) return
        Haptics.confirm()
        if (MixedPlaylistQueue.active) {
            mixedQueue(trackId, next = true)
            return
        }
        if (LocalPlayer.active.value) {
            localQueue(trackId, next = true)
            return
        }
        SongPlayer.spotifyWebBackend.command {
            core.api.player.playNext(listOf(SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId))
        }
    }

    fun addToQueue(trackId: String) {
        if (trackId.isBlank()) return
        Haptics.confirm()
        if (MixedPlaylistQueue.active) {
            mixedQueue(trackId, next = false)
            return
        }
        if (LocalPlayer.active.value) {
            localQueue(trackId, next = false)
            return
        }
        SongPlayer.spotifyWebBackend.command {
            core.api.player.addToQueue(listOf(SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId))
        }
    }

    private fun mixedQueue(trackId: String, next: Boolean) {
        core.scope.launch {
            val store = OfflineStore
            val song = store.tracks[trackId]?.let(store::toSong) ?: try {
                NetworkStatus.read {
                    withTimeoutOrNull(10_000) {
                        core.api.ready.first { it }
                        Graph.api.songOf(core.api.catalog.track(SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (song != null && MixedPlaylistQueue.active) MixedPlaylistQueue.enqueue(listOf(song), next)
        }
    }

    private fun localQueue(trackId: String, next: Boolean) {
        core.scope.launch {
            if (ExtensionAudio.enqueue(trackId, next)) return@launch
            val uris = listOf(SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId)
            SongPlayer.spotifyWebBackend.command {
                if (next) core.api.player.playNext(uris) else core.api.player.addToQueue(uris)
            }
        }
    }

    /** "Add to queue" for a podcast episode (its uri, not a track id). */
    fun addEpisodeToQueue(url: String) {
        if (!url.startsWith("episode:") && !url.startsWith("chapter:")) return
        Haptics.confirm()
        SongPlayer.spotifyWebBackend.command { core.api.player.addToQueue(listOf("spotify:$url")) }
    }

    /**
     * "Play next" / "Add to queue" for a whole list, in the list's order; [done] is told how many
     * songs joined a queue (on the main thread).
     */
    fun queueSongs(songs: List<SongsModel>, next: Boolean, done: (Int) -> Unit) {
        if (MixedPlaylistQueue.active) {
            core.main.post { done(MixedPlaylistQueue.enqueue(songs, next)) }
            return
        }
        if (YtmWebPlayback.active || core.nowPlayingState.value.uri.startsWith("ytmusic:track:")) {
            core.main.post { done(YtmWebPlayback.enqueue(songs, next)) }
            return
        }
        Haptics.confirm()
        core.scope.launch {
            val local = LocalPlayer.active.value
            val rows = songs.filter { it.playable && !it.isUnmatchedLocal }
            val files = if (local && rows.any { it.isDeviceFile }) {
                runCatching { LocalMusic.tracks(Graph.app) }
                    .getOrDefault(emptyList())
                    .associateBy { LocalFileMatch.key(it) }
            } else {
                emptyMap()
            }
            val toLocal = ArrayList<LocalTrack>()
            val toSpotify = ArrayList<String>()
            for (s in rows) {
                val uri = when {
                    s.isDeviceFile -> {
                        if (local) files[s.url]?.let { toLocal += it }
                        continue
                    }
                    s.url.startsWith("episode:") || s.url.startsWith("chapter:") -> "spotify:${s.url}"
                    s.spotifyTrackId.isNotBlank() -> SongPlayerConst.SPOTIFY_TRACK_PREFIX + s.spotifyTrackId
                    else -> continue
                }
                val own = if (local && !s.url.startsWith("episode:") && !s.url.startsWith("chapter:")) {
                    ExtensionAudio.queueTrack(s)
                } else {
                    null
                }
                if (own != null) toLocal += own else toSpotify += uri
            }
            if (toLocal.isNotEmpty()) withContext(Dispatchers.Main) { LocalPlayer.enqueueAll(toLocal, next) }
            if (toSpotify.isNotEmpty()) {
                val batches = toSpotify.chunked(QUEUE_BATCH)
                queueCommand {
                    if (!next) {
                        batches.forEach { core.api.player.addToQueue(it) }
                    } else {
                        batches.asReversed().forEachIndexed { i, batch ->
                            val before = core.api.player.queue.value
                            core.api.player.playNext(batch)
                            if (i < batches.lastIndex) awaitQueue { it !== before }
                        }
                    }
                }
            }
            val count = toLocal.size + toSpotify.size
            withContext(Dispatchers.Main) { done(count) }
        }
    }

    fun skipTo(item: SongPlayer.QueueItem) {
        if (item.provider == SongPlayerConst.CONTEXT_FALLBACK_PROVIDER) {
            val ctx = item.uid.ifBlank { null }
            SongPlayer.playSong(
                item.song.url,
                contextUri = ctx,
                songs = SongPlayer.serviceBridge.carFallbackList(),
                alone = ctx == null,
            )
            return
        }
        if (item.provider == YtmDownloadRadio.PROVIDER) {
            YtmDownloadRadio.play(item.uri)
            return
        }
        if (item.provider == "ytmusic") {
            YtmWebPlayback.skipTo(item.uid)
            return
        }
        SongPlayer.userActed()
        if (MixedPlaylistQueue.jumpToQueueItem(item.uid)) return
        SongPlayer.extensionRouter.cancelRouting()
        if (item.provider == SongPlayer.LOCAL) {
            localIndex(item)?.let(LocalPlayer::skipTo)
            return
        }
        SongPlayer.skipController.cancelBurst()
        core.playedByHand = item.uri
        val id = core.trackIdOf(item.uri)
        if (id.isNotBlank()) SongPlayer.spotifyWebBackend.markPending(id)
        core.boundState?.updateSongState(
            item.song.coverUri,
            item.song.title,
            item.song.singer,
            true,
            item.song.id,
            0,
            item.song.album,
        )
        core.durationMs = item.song.durationMs.toLong()
        SongPlayer.serviceBridge.pushNotification(item.song, false)
        val target = apiItem(item) ?: return
        SongPlayer.spotifyWebBackend.transport(waitReady = !core.stateSeen) { core.api.player.skipTo(target) }
    }

    /** "Clear queue": drops the tracks the user queued (not the context's next ones). */
    fun clearQueue() {
        if (MixedPlaylistQueue.active) {
            MixedPlaylistQueue.clearQueued()
            return
        }
        SongPlayer.activeQueueBackend().clearQueue()
    }

    fun clearSpotifyQueueState() {
        _queue.value = _queue.value.copy(queued = emptyList())
    }

    private fun localIndex(item: SongPlayer.QueueItem): Int? {
        val up = LocalPlayer.upcoming().filter { "local:${it.second.id}" == item.uri }
        return (up.firstOrNull { it.first.toString() == item.uid } ?: up.firstOrNull())?.first
    }

    private fun order(q: ApiQueue) = q.queued.map { it.uri } to q.nextUp.map { it.uri }

    /** Shows [queued] / [nextUp] at once: the order a drop made, kept while the move that makes it so runs. */
    fun showQueueOrder(queued: List<SongPlayer.QueueItem>, nextUp: List<SongPlayer.QueueItem>) {
        if (LocalPlayer.active.value) return
        val shown = _queue.value
        if (shown.queued == queued && shown.nextUp == nextUp) return
        if (queueMovesInFlight.get() == 0) staleOrders.clear()
        staleOrders += shown.queued.map { it.uri } to shown.nextUp.map { it.uri }
        _queue.value = shown.copy(queued = queued, nextUp = nextUp)
    }

    private fun queueMove(block: suspend () -> Unit) {
        queueMovesInFlight.incrementAndGet()
        queueCommand {
            try {
                block()
            } finally {
                if (queueMovesInFlight.decrementAndGet() == 0) {
                    staleUntil = SystemClock.elapsedRealtime() + STALE_MS
                    core.api.player.queue.value?.let { staleOrders -= order(it) }
                    core.main.post {
                        if (core.acceptsSessionUpdates()) applyQueue(core.api.player.queue.value ?: apiQueue)
                    }
                }
            }
        }
    }

    private fun placed(q: ApiQueue, uri: String, target: String, after: Boolean): Boolean =
        listOf(q.queued, q.nextUp).any { part ->
            val uris = part.map { it.uri }
            val i = uris.indexOf(uri)
            val t = uris.indexOf(target)
            i >= 0 && t >= 0 && i == (if (after) t + 1 else t - 1)
        }

    fun showProbeQueue(q: SongPlayer.EngineQueue) {
        if (!BuildConfig.DEBUG) return
        probeQueue = true
        _queue.value = q
    }

    private fun probeMove(item: SongPlayer.QueueItem, target: SongPlayer.QueueItem?, after: Boolean, intoQueue: Boolean) {
        core.main.postDelayed({
            val q = _queue.value
            val queued = q.queued.filter { it.uri != item.uri }.toMutableList()
            val next = q.nextUp.filter { it.uri != item.uri }.toMutableList()
            val part = when {
                intoQueue -> queued
                target != null && queued.any { it.uri == target.uri } -> queued
                else -> next
            }
            val at = target?.let { t ->
                part.indexOfFirst { it.uri == t.uri }.takeIf { it >= 0 }?.let { if (after) it + 1 else it }
            } ?: 0
            part.add(at.coerceIn(0, part.size), item)
            _queue.value = q.copy(queued = queued, nextUp = next)
        }, 300)
    }

    /** Move [item] just before / after [target]. */
    fun reorder(item: SongPlayer.QueueItem, target: SongPlayer.QueueItem, after: Boolean) {
        if (item.provider == "mixed") {
            MixedPlaylistQueue.move(item.uid, target.uid, after)
            return
        }
        if (item.provider == YtmDownloadRadio.PROVIDER) {
            YtmDownloadRadio.move(item.uid, target.uid, after)
            return
        }
        if (item.provider == "ytmusic") {
            YtmWebPlayback.move(item.uid, target.uid, after)
            return
        }
        if (probeQueue) {
            probeMove(item, target, after, intoQueue = false)
            return
        }
        if (item.provider == SongPlayer.LOCAL) {
            val from = localIndex(item) ?: return
            val t = localIndex(target) ?: return
            LocalPlayer.moveBeside(from, t, after)
            return
        }
        queueMove {
            val a = liveItem(item) ?: return@queueMove
            val b = liveItem(target) ?: return@queueMove
            core.api.player.moveInQueue(a, b, after)
            awaitQueue { placed(it, a.uri, b.uri, after) }
        }
    }

    /** Move a "next up" track into the queue, right after the current one. */
    fun moveToQueueFront(item: SongPlayer.QueueItem) = moveIntoQueue(item, null, after = false)

    /** A "next up" track moved up into the queue, before / after [target] (a queued row; null: first). */
    fun moveIntoQueue(item: SongPlayer.QueueItem, target: SongPlayer.QueueItem?, after: Boolean) {
        if (item.provider == "mixed") {
            MixedPlaylistQueue.move(item.uid, target?.uid, after, intoQueue = true)
            return
        }
        if (item.provider == YtmDownloadRadio.PROVIDER) {
            YtmDownloadRadio.move(item.uid, target?.uid, after)
            return
        }
        if (item.provider == "ytmusic") {
            YtmWebPlayback.move(item.uid, target?.uid, after, intoQueue = true)
            return
        }
        if (probeQueue) {
            probeMove(item, target, after, intoQueue = true)
            return
        }
        if (item.provider == SongPlayer.LOCAL) {
            val from = localIndex(item) ?: return
            LocalPlayer.moveIntoQueue(from, target?.let { localIndex(it) ?: return }, after)
            return
        }
        queueMove {
            val a = liveItem(item) ?: return@queueMove
            val first = apiQueue?.queued?.firstOrNull()
            core.api.player.removeFromQueue(listOf(a))
            awaitQueue { q -> q.nextUp.none { it.uid == a.uid } }
            core.api.player.addToQueue(listOf(a.uri))
            val added = awaitQueue { q -> q.queued.any { it.uri == a.uri } }?.queued?.lastOrNull { it.uri == a.uri }
                ?: return@queueMove
            val t = target?.let(::apiItem) ?: first?.takeIf { it.uid != added.uid } ?: return@queueMove
            val placeAfter = if (target == null) false else after
            if (core.api.player.queue.value?.let { placed(it, added.uri, t.uri, placeAfter) } == true) return@queueMove
            core.api.player.moveInQueue(added, t, placeAfter)
            awaitQueue { placed(it, added.uri, t.uri, placeAfter) }
        }
    }

    fun removeFromQueue(item: SongPlayer.QueueItem) {
        if (item.provider == "mixed") {
            MixedPlaylistQueue.remove(item.uid)
            return
        }
        if (item.provider == YtmDownloadRadio.PROVIDER) {
            YtmDownloadRadio.remove(item.uid)
            return
        }
        if (item.provider == "ytmusic") {
            YtmWebPlayback.remove(item.uid)
            return
        }
        if (item.provider == SongPlayer.LOCAL) {
            localIndex(item)?.let(LocalPlayer::remove)
            return
        }
        _queue.value = _queue.value.let { q -> q.copy(queued = q.queued - item, nextUp = q.nextUp - item) }
        queueCommand {
            val a = liveItem(item) ?: return@queueCommand
            core.api.player.removeFromQueue(listOf(a))
            awaitQueue { q -> (q.queued + q.nextUp).none { it.uid == a.uid && it.uri == a.uri } }
        }
    }

    fun clearSession() {
        _queue.value = SongPlayer.EngineQueue()
        apiQueue = null
        restoredQueuePending = false
    }
}
