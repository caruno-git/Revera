package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalFileMatch.isDeviceFile
import com.music.spotui.data.local.LocalFileMatch.isUnmatchedLocal
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.LocalFileMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MixedQueuePlan(
    val contextUri: String,
    val contextName: String,
    entries: List<SongsModel>,
    initialIndex: Int,
    private val downloaded: (SongsModel) -> Boolean = { false },
) {
    var entries: List<SongsModel> = entries
        private set
    private var uids = entries.map { java.util.UUID.randomUUID().toString() }
    private val manual = mutableSetOf<String>()
    val downloadPriority = entries.any(downloaded)
    fun uidAt(at: Int): String? = uids.getOrNull(at)
    fun indexOfUid(uid: String): Int = uids.indexOf(uid)
    fun queued(at: Int): Boolean = uids.getOrNull(at) in manual

    fun enqueue(songs: List<SongsModel>, next: Boolean): Int {
        val at = if (next) index + 1 else (index + 1 until entries.size).firstOrNull { !queued(it) } ?: entries.size
        val added = songs.map { java.util.UUID.randomUUID().toString() }
        entries = entries.toMutableList().apply { addAll(at, songs) }
        uids = uids.toMutableList().apply { addAll(at, added) }
        manual += added
        return songs.size
    }

    fun remove(uid: String): Boolean {
        val at = indexOfUid(uid)
        if (at <= index) return false
        entries = entries.toMutableList().apply { removeAt(at) }
        uids = uids.toMutableList().apply { removeAt(at) }
        manual -= uid
        return true
    }

    fun clearQueued() { uids.drop(index + 1).filter { it in manual }.forEach(::remove) }

    fun move(uid: String, target: String?, after: Boolean, intoQueue: Boolean): Boolean {
        val from = indexOfUid(uid)
        if (from <= index || target == uid) return false
        if (target != null && indexOfUid(target) <= index) return false
        val song = entries[from]
        entries = entries.toMutableList().apply { removeAt(from) }
        uids = uids.toMutableList().apply { removeAt(from) }
        val at = if (target == null) index + 1 else indexOfUid(target) + if (after) 1 else 0
        entries = entries.toMutableList().apply { add(at, song) }
        uids = uids.toMutableList().apply { add(at, uid) }
        if (intoQueue) manual += uid
        return true
    }

    var index: Int = initialIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        private set

    fun isLocal(song: SongsModel): Boolean = song.isDeviceFile || downloaded(song)

    fun current(): SongsModel? = entries.getOrNull(index)
    fun owns(song: SongsModel): Boolean = current()?.let { uri(it) == uri(song) } == true
    fun currentUri(): String? = current()?.let(::uri)

    fun upcoming(): List<SongsModel> =
        if (index + 1 < entries.size) entries.subList(index + 1, entries.size) else emptyList()

    fun spotifyRunFrom(startIndex: Int = index): List<SongsModel> {
        if (startIndex !in entries.indices) return emptyList()
        val out = ArrayList<SongsModel>()
        var i = startIndex
        while (i < entries.size && !isLocal(entries[i]) && entries[i].spotifyTrackId.isNotBlank() && (out.isEmpty() || !downloadPriority)) {
            out += entries[i]
            i++
        }
        return out
    }

    /**
     * What Spotify is given when it takes over the song [trackId]: that song (and the streamed ones
     * after it, without downloads in the list). Null: this queue is not on that song, or it plays from a file.
     */
    fun spotifyTakes(trackId: String): List<String>? {
        val cur = current()?.takeIf { trackId.isNotBlank() && it.spotifyTrackId == trackId } ?: return null
        if (isLocal(cur) || cur.url.removePrefix("catalog:").startsWith("ytmusic:track:")) return null
        return spotifyRunFrom().map { "spotify:track:${it.spotifyTrackId}" }
    }

    fun stepForward(repeatMode: Int, canPlay: (SongsModel) -> Boolean = { true }): SongsModel? = step(1, repeatMode, canPlay)

    fun stepBackward(repeatMode: Int, canPlay: (SongsModel) -> Boolean = { true }): SongsModel? = step(-1, repeatMode, canPlay)

    private fun step(direction: Int, repeatMode: Int, canPlay: (SongsModel) -> Boolean): SongsModel? {
        if (entries.isEmpty()) return null
        var candidate = index
        repeat(entries.size) {
            candidate += direction
            if (candidate !in entries.indices) {
                if (repeatMode != 1) return null
                candidate = if (direction > 0) 0 else entries.lastIndex
            }
            if (canPlay(entries[candidate])) {
                index = candidate
                return entries[index]
            }
        }
        return null
    }

    fun jumpTo(targetIndex: Int): SongsModel? {
        if (targetIndex !in entries.indices) return null
        index = targetIndex
        return entries[index]
    }

    fun syncToSpotifyTrackId(trackId: String): Boolean {
        if (trackId.isBlank()) return false
        val cur = current()
        if (cur != null && !isLocal(cur) && cur.spotifyTrackId == trackId) return true
        val runEnd = runEndIndex()
        for (i in index..runEnd) {
            if (!isLocal(entries[i]) && entries[i].spotifyTrackId == trackId) {
                index = i
                return true
            }
        }
        return false
    }

    fun isLastInSpotifyRun(): Boolean {
        val cur = current() ?: return false
        if (isLocal(cur) || cur.spotifyTrackId.isBlank()) return false
        return index == runEndIndex()
    }

    private fun runEndIndex(): Int {
        var i = index
        if (downloadPriority || entries.getOrNull(i)?.let(::isLocal) != false) return i
        while (i + 1 < entries.size && !isLocal(entries[i + 1]) && entries[i + 1].spotifyTrackId.isNotBlank()) {
            i++
        }
        return i
    }

    companion object {
        fun uri(song: SongsModel): String = if (song.spotifyTrackId.isNotBlank()) "spotify:track:${song.spotifyTrackId}"
            else song.url.removePrefix("catalog:").substringBefore('|')
        fun isMixed(tracks: List<SongsModel>): Boolean {
            var hasLocal = false
            var hasSpotify = false
            for (t in tracks) {
                if (t.isUnmatchedLocal) continue
                if (t.isDeviceFile) hasLocal = true
                else if (t.spotifyTrackId.isNotBlank() && t.playable) hasSpotify = true
                if (hasLocal && hasSpotify) return true
            }
            return false
        }

        fun playableEntries(tracks: List<SongsModel>, downloaded: (SongsModel) -> Boolean = { false }): List<SongsModel> =
            tracks.filter { !it.isUnmatchedLocal && (it.isDeviceFile || downloaded(it) ||
                ((it.spotifyTrackId.isNotBlank() || it.url.removePrefix("catalog:").startsWith("ytmusic:track:")) && it.playable)) }
    }
}

object MixedPlaylistQueue {
    @Volatile private var version = 0L
    @Volatile private var plan: MixedQueuePlan? = null
    @Volatile private var deviceFiles: Map<String, LocalTrack> = emptyMap()
    @Volatile internal var dispatching: Boolean = false
    @Volatile private var spotifyRunUris: Set<String> = emptySet()
    @Volatile private var mappedSpotifyId: String? = null
    @Volatile private var sawPlayingCurrentSpotify: Boolean = false
    @Volatile private var lastAdvancedKey: String = ""

    private fun saved(song: SongsModel): Boolean =
        com.music.spotui.data.offline.OfflineStore.isDownloaded(com.music.spotui.data.offline.OfflineSongKey.of(song)) ||
            com.music.spotui.data.local.MediaLibrary.match(song) != null

    private fun savedTrack(song: SongsModel): LocalTrack? {
        val store = com.music.spotui.data.offline.OfflineStore
        return store.tracks[com.music.spotui.data.offline.OfflineSongKey.of(song)]?.let(store::toLocalTrack)
            ?: com.music.spotui.data.local.MediaLibrary.match(song)
    }

    fun hasDownloads(tracks: List<SongsModel>): Boolean = tracks.any(::saved)

    private fun canPlay(song: SongsModel): Boolean = saved(song) || song.isDeviceFile ||
        com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app)

    val active: Boolean get() = plan != null
    fun owns(song: SongsModel): Boolean = plan?.owns(song) == true

    fun isMixed(tracks: List<SongsModel>): Boolean = MixedQueuePlan.isMixed(tracks)

    fun start(
        tracks: List<SongsModel>,
        picked: SongsModel,
        shuffle: Boolean,
        contextName: String,
        contextUri: String,
        startMs: Long = 0L,
    ) {
        val mine = ++version
        val online = com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app)
        val playable = MixedQueuePlan.playableEntries(tracks, ::saved).filter { online || it.isDeviceFile || saved(it) }
        if (picked !in playable) {
            if (!online) android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.no_internet_connection, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (playable.isEmpty()) return
        val ordered = if (shuffle) {
            val rest = playable.filterNot { it.id == picked.id && it.rowUid == picked.rowUid && it.url == picked.url }.shuffled()
            listOf(picked) + rest
        } else {
            playable
        }
        val startIndex = ordered.indexOfFirst { it.id == picked.id && it.rowUid == picked.rowUid && it.url == picked.url }.coerceAtLeast(0)
        app.myspoti.host.android.MyspotiRuntime.scope.launch {
            val files = withContext(Dispatchers.IO) {
                if (ordered.none { it.isDeviceFile }) emptyMap()
                else runCatching { LocalMusic.tracks(Graph.app) }.getOrDefault(emptyList()).associateBy { LocalFileMatch.key(it) }
            }
            withContext(Dispatchers.Main) {
                if (mine != version) return@withContext
                deviceFiles = files
                if (ordered.all { it.isDeviceFile || saved(it) }) {
                    // A wholly local list stays in the existing player: gapless playback, crossfade,
                    // shuffle and repeat work over its full queue, with no web handoffs.
                    val local = ordered.mapNotNull { song ->
                        if (song.isDeviceFile) files[song.url] else savedTrack(song)
                    }
                    val pickedTrack = if (picked.isDeviceFile) files[picked.url] else savedTrack(picked)
                    plan = null
                    val at = local.indexOf(pickedTrack).coerceAtLeast(0)
                    LocalPlayer.play(local, at, shuffle = shuffle, context = contextName, contextUri = contextUri, startMs = startMs)
                    return@withContext
                }
                val nextPlan = MixedQueuePlan(contextUri, contextName, ordered, startIndex, ::saved)
                plan = nextPlan
                log("${ordered.size} songs, from song ${startIndex + 1}, downloads=${nextPlan.downloadPriority}")
                lastAdvancedKey = ""
                playCurrent(nextPlan, startMs)
            }
        }
    }

    fun clear() {
        if (dispatching) return
        plan?.let { log("ended at song ${it.index + 1}/${it.entries.size}") }
        version++
        plan = null
        spotifyRunUris = emptySet()
        mappedSpotifyId = null
        sawPlayingCurrentSpotify = false
        lastAdvancedKey = ""
    }

    fun toEngineQueue(): SongPlayer.EngineQueue? {
        val p = plan ?: return null
        val cur = p.current() ?: return null
        val nextItems = (p.index + 1 until p.entries.size).map { at ->
            val song = p.entries[at]
            val uri = if (song.spotifyTrackId.isNotBlank()) "spotify:track:${song.spotifyTrackId}" else song.url.removePrefix("catalog:")
            SongPlayer.QueueItem(song, uri, "mixed:${p.uidAt(at)}", "mixed") to p.queued(at)
        }
        return SongPlayer.EngineQueue(current = cur, queued = nextItems.filter { it.second }.map { it.first },
            nextUp = nextItems.filterNot { it.second }.map { it.first })
    }

    fun enqueue(songs: List<SongsModel>, next: Boolean): Int {
        val p = plan ?: return 0
        val rows = MixedQueuePlan.playableEntries(songs, ::saved).filter(::canPlay)
        val count = p.enqueue(rows, next)
        SongPlayer.publishMixedQueue()
        return count
    }

    fun clearQueued() { plan?.clearQueued(); SongPlayer.publishMixedQueue() }
    fun remove(uid: String) { plan?.remove(uid.removePrefix("mixed:")); SongPlayer.publishMixedQueue() }
    fun move(uid: String, target: String?, after: Boolean, intoQueue: Boolean = false) {
        plan?.move(uid.removePrefix("mixed:"), target?.removePrefix("mixed:"), after, intoQueue)
        SongPlayer.publishMixedQueue()
    }

    fun step(forward: Boolean): Boolean {
        val p = plan ?: return false
        val repeatMode = SongPlayer.repeatMode.value
        val next = if (forward) p.stepForward(repeatMode, ::canPlay) else p.stepBackward(repeatMode, ::canPlay)
        if (next == null) {
            if (!forward) {
                SongPlayer.seekTo(0L)
                return false
            }
            clear()
            return false
        }
        lastAdvancedKey = ""
        playCurrent(p)
        return true
    }

    fun jumpToQueueItem(uid: String): Boolean {
        val p = plan ?: return false
        if (!uid.startsWith("mixed:")) return false
        val target = p.indexOfUid(uid.removePrefix("mixed:"))
        if (p.jumpTo(target) == null) return false
        lastAdvancedKey = ""
        playCurrent(p)
        return true
    }

    fun onLocalEnded(): Boolean {
        val p = plan ?: return false
        val cur = p.current() ?: return false
        if (!p.isLocal(cur) && LocalPlayer.current()?.id !=
                com.music.spotui.data.offline.OfflineStore.localIdOf(com.music.spotui.data.offline.OfflineSongKey.of(cur))) return false
        val next = p.stepForward(SongPlayer.repeatMode.value, ::canPlay)
        if (next == null) {
            clear()
            return false
        }
        lastAdvancedKey = ""
        playCurrent(p)
        return true
    }

    /** The queue is on the streamed song [trackId]. */
    fun isOn(trackId: String): Boolean = plan?.spotifyTakes(trackId) != null

    /**
     * Spotify takes over the song [trackId] (no extension had it, its stream failed, or Spotify was
     * picked for it): when it is this queue's song, [play] is this queue's own play, with the order
     * to give Spotify, and the list goes on after it. Taken for a new pick, it ended the queue:
     * the rest of the playlist was lost and a song radio came after the one song left.
     */
    fun handOver(trackId: String, play: (order: List<String>?) -> Unit) {
        val p = plan
        val order = p?.spotifyTakes(trackId) ?: return play(null)
        log("Spotify takes over song ${p.index + 1}/${p.entries.size}, the list goes on after it")
        mappedSpotifyId = null
        spotifyRunUris = order.toSet()
        sawPlayingCurrentSpotify = false
        lastAdvancedKey = ""
        val before = dispatching
        dispatching = true
        try { play(order); SongPlayer.publishMixedQueue() } finally { dispatching = before }
    }

    /** Neither the extensions nor Spotify played the song [trackId]: the list goes on. False: not this queue's song, or its last. */
    fun skipFailed(trackId: String, title: String): Boolean {
        if (!isOn(trackId) || !step(forward = true)) return false
        log("$title played nowhere, skipped")
        android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable_skipped, title), android.widget.Toast.LENGTH_SHORT).show()
        return true
    }

    private fun log(line: String) = app.myspoti.host.android.AppLog.d("mixed queue: $line")

    /** A source was picked for the song [trackId]: it is asked again from [startMs], in this queue. False: not this queue's song. */
    fun replay(trackId: String, startMs: Long): Boolean {
        val p = plan?.takeIf { it.downloadPriority && it.spotifyTakes(trackId) != null } ?: return false
        lastAdvancedKey = ""
        playCurrent(p, startMs)
        return true
    }

    /** The queue keeps its original YTM identity while Spotify plays the matched recording. */
    fun playSpotifySource(song: SongsModel, spotifyId: String, startMs: Long) {
        val p = plan?.takeIf { it.owns(song) } ?: return
        mappedSpotifyId = spotifyId
        spotifyRunUris = setOf("spotify:track:$spotifyId")
        sawPlayingCurrentSpotify = false
        dispatching = true
        try {
            SongPlayer.playSong("spotify:track:$spotifyId", askExtensions = false, alone = true, positionMs = startMs)
            SongPlayer.publishMixedQueue()
        } finally { dispatching = false }
    }

    fun onSpotifyState(
        uri: String,
        trackId: String,
        provider: String,
        isPaused: Boolean,
        wasPlaying: Boolean,
        positionMs: Long,
        predictedMs: Long,
        durationMs: Long,
    ) {
        val p = plan ?: return
        if (SongPlayer.repeatMode.value in 2..3) return
        if (dispatching || LocalPlayer.active.value || YtmWebPlayback.active) return
        val cur = p.current() ?: return
        if (p.isLocal(cur)) return

        val mapped = mappedSpotifyId
        if (mapped != null) {
            if (trackId == mapped) {
                if (!isPaused) sawPlayingCurrentSpotify = true
                if (sawPlayingCurrentSpotify && wasPlaying && isPaused &&
                    (positionMs == 0L || durationMs > 0L && predictedMs >= durationMs - 2_500L))
                    advanceFromSpotify(p, "mapped-end:${p.index}:$mapped")
            } else if (sawPlayingCurrentSpotify && uri.startsWith("spotify:track:")) {
                advanceFromSpotify(p, "mapped-next:${p.index}:$mapped")
            }
            return
        }
        val inRun = trackId.isNotBlank() && ("spotify:track:$trackId" in spotifyRunUris)
        if (inRun) {
            if (p.syncToSpotifyTrackId(trackId)) {
                SongPlayer.publishMixedQueue()
            }
            if (!isPaused) {
                sawPlayingCurrentSpotify = true
            }
            val endedAtSliceTail = p.isLastInSpotifyRun() &&
                sawPlayingCurrentSpotify &&
                wasPlaying &&
                isPaused &&
                (positionMs == 0L || (durationMs > 0L && predictedMs >= durationMs - 2_500L))
            if (endedAtSliceTail) {
                advanceFromSpotify(p, "end:${p.index}:$trackId")
            }
            return
        }

        val jumpedToAutoplay = sawPlayingCurrentSpotify &&
            p.isLastInSpotifyRun() &&
            (provider == "autoplay" || (uri.startsWith("spotify:track:") && uri !in spotifyRunUris))
        if (jumpedToAutoplay) {
            advanceFromSpotify(p, "autoplay:${p.index}:$uri")
        }
    }

    private fun advanceFromSpotify(p: MixedQueuePlan, key: String) {
        if (lastAdvancedKey == key) return
        lastAdvancedKey = key
        val next = p.stepForward(SongPlayer.repeatMode.value, ::canPlay)
        if (next == null) {
            clear()
            return
        }
        playCurrent(p)
    }

    /** The web YTM run contains one recording; its end advances the same mixed queue. */
    fun onYtmEnded(uri: String): Boolean {
        val p = plan ?: return false
        if (p.currentUri() != uri) return false
        if (SongPlayer.repeatMode.value in 2..3) return false
        val next = p.stepForward(SongPlayer.repeatMode.value, ::canPlay)
        if (next == null) { clear(); return false }
        playCurrent(p)
        return true
    }

    private fun playCurrent(p: MixedQueuePlan, startMs: Long = 0L) {
        val entry = p.current() ?: return
        mappedSpotifyId = null
        sawPlayingCurrentSpotify = false
        SongPlayer.registerContextName(p.contextUri, p.contextName)
        dispatching = true
        try {
            if (p.isLocal(entry)) {
                spotifyRunUris = emptySet()
                sawPlayingCurrentSpotify = false
                val localTrack = if (entry.isDeviceFile) deviceFiles[entry.url] else savedTrack(entry)
                if (localTrack == null) {
                    dispatching = false
                    if (!step(forward = true)) clear()
                    return
                }
                LocalPlayer.play(
                    listOf(localTrack),
                    0,
                    shuffle = false,
                    context = p.contextName,
                    contextUri = p.contextUri,
                    startMs = startMs,
                )
            } else if (entry.url.removePrefix("catalog:").startsWith("ytmusic:track:")) {
                spotifyRunUris = emptySet()
                SongPlayer.playSong(entry.url, songs = listOf(entry), contextUri = p.contextUri, positionMs = startMs)
            } else {
                val run = p.spotifyRunFrom(p.index)
                val uris = run.map { "spotify:track:${it.spotifyTrackId}" }
                spotifyRunUris = uris.toSet()
                sawPlayingCurrentSpotify = false
                SongPlayer.playSong(
                    entry.url,
                    contextUri = p.contextUri,
                    order = uris,
                    askExtensions = p.downloadPriority,
                    songs = if (p.downloadPriority) listOf(entry) else null,
                    positionMs = startMs,
                )
            }
            SongPlayer.publishMixedQueue()
        } finally {
            dispatching = false
        }
    }
}
