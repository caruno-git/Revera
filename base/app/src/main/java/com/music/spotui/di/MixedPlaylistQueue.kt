package com.music.spotui.di

import android.widget.Toast
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalFileMatch
import com.music.spotui.data.local.LocalFileMatch.isDeviceFile
import com.music.spotui.data.local.LocalFileMatch.isUnmatchedLocal
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.MediaLibrary
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.AutoplayPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

internal class MixedQueuePlan(
    val contextUri: String,
    val contextName: String,
    entries: List<SongsModel>,
    initialIndex: Int,
    private val downloaded: (SongsModel) -> Boolean = { false },
) {
    var entries: List<SongsModel> = entries
        private set
    private var uids = entries.map { UUID.randomUUID().toString() }
    private val manual = mutableSetOf<String>()
    val downloadPriority = entries.any(downloaded)
    var index: Int = initialIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        private set

    fun uidAt(at: Int): String? = uids.getOrNull(at)
    fun indexOfUid(uid: String): Int = uids.indexOf(uid)
    fun queued(at: Int): Boolean = uids.getOrNull(at) in manual

    fun enqueue(songs: List<SongsModel>, next: Boolean): Int {
        val at = if (next) index + 1 else (index + 1 until entries.size).firstOrNull { !queued(it) } ?: entries.size
        val added = songs.map { UUID.randomUUID().toString() }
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

    fun clearQueued() {
        val keep = uids.indices.filter { it <= index || uids[it] !in manual }
        if (keep.size == uids.size) return
        val removed = uids.indices.filter { it > index && uids[it] in manual }.map { uids[it] }
        entries = keep.map { entries[it] }
        uids = keep.map { uids[it] }
        manual -= removed.toSet()
    }

    fun move(uid: String, target: String?, after: Boolean, intoQueue: Boolean): Boolean {
        val from = indexOfUid(uid)
        if (from <= index || target == uid) return false
        if (target != null && indexOfUid(target) <= index) return false
        val nextEntries = entries.toMutableList()
        val nextUids = uids.toMutableList()
        val song = nextEntries.removeAt(from)
        nextUids.removeAt(from)
        val at = if (target == null) index + 1 else nextUids.indexOf(target) + if (after) 1 else 0
        nextEntries.add(at, song)
        nextUids.add(at, uid)
        entries = nextEntries
        uids = nextUids
        if (intoQueue) manual += uid
        return true
    }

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
        while (i + 1 < entries.size && !isLocal(entries[i + 1]) && entries[i + 1].spotifyTrackId.isNotBlank()) i++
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
            tracks.filter {
                !it.isUnmatchedLocal && (
                    it.isDeviceFile || downloaded(it) ||
                        ((it.spotifyTrackId.isNotBlank() || it.url.removePrefix("catalog:").startsWith("ytmusic:track:")) && it.playable)
                    )
            }
    }
}

object MixedPlaylistQueue {
    private const val END_WINDOW_MS = 2_500L

    @Volatile private var version = 0L
    @Volatile private var plan: MixedQueuePlan? = null
    @Volatile private var deviceFiles: Map<String, LocalTrack> = emptyMap()
    @Volatile internal var dispatching: Boolean = false
    @Volatile private var spotifyRunUris: Set<String> = emptySet()
    @Volatile private var mappedSpotifyId: String? = null
    @Volatile private var sawPlayingCurrentSpotify: Boolean = false
    @Volatile private var lastAdvancedKey: String = ""

    private fun saved(song: SongsModel): Boolean =
        OfflineStore.isDownloaded(OfflineSongKey.of(song)) || MediaLibrary.match(song) != null

    private fun savedTrack(song: SongsModel): LocalTrack? =
        OfflineStore.tracks[OfflineSongKey.of(song)]?.let(OfflineStore::toLocalTrack) ?: MediaLibrary.match(song)

    private fun sameRow(a: SongsModel, b: SongsModel): Boolean =
        a.id == b.id && a.rowUid == b.rowUid && a.url == b.url

    fun hasDownloads(tracks: List<SongsModel>): Boolean = tracks.any(::saved)
    private fun canPlay(song: SongsModel): Boolean = saved(song) || song.isDeviceFile || OfflineStore.isOnline(Graph.app)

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
        val online = OfflineStore.isOnline(Graph.app)
        val playable = MixedQueuePlan.playableEntries(tracks, ::saved).filter { online || it.isDeviceFile || saved(it) }
        if (picked !in playable) {
            if (!online) Toast.makeText(Graph.app, R.string.no_internet_connection, Toast.LENGTH_SHORT).show()
            return
        }
        val ordered = if (shuffle) {
            listOf(picked) + playable.filterNot { sameRow(it, picked) }.shuffled()
        } else {
            playable
        }
        val startIndex = ordered.indexOfFirst { sameRow(it, picked) }.coerceAtLeast(0)
        MyspotiRuntime.scope.launch {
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
                    val local = ordered.mapNotNull { song -> if (song.isDeviceFile) files[song.url] else savedTrack(song) }
                    val pickedTrack = if (picked.isDeviceFile) files[picked.url] else savedTrack(picked)
                    plan = null
                    val at = local.indexOf(pickedTrack).coerceAtLeast(0)
                    LocalPlayer.play(local, at, shuffle = shuffle, context = contextName, contextUri = contextUri, startMs = startMs)
                    return@withContext
                }
                val nextPlan = MixedQueuePlan(contextUri, contextName, ordered, startIndex, ::saved)
                plan = nextPlan
                lastAdvancedKey = ""
                MobileAutoplay.onContextStarted(contextUri, ordered, startIndex)
                playCurrent(nextPlan, startMs)
            }
        }
    }

    fun clear() {
        if (dispatching) return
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
        return SongPlayer.EngineQueue(
            current = cur,
            queued = nextItems.filter { it.second }.map { it.first },
            nextUp = nextItems.filterNot { it.second }.map { it.first },
        )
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
            if (!forward) { SongPlayer.seekTo(0L); return false }
            return continueWithAutoplay(p)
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
        if (!p.isLocal(cur) && LocalPlayer.current()?.id != OfflineStore.localIdOf(OfflineSongKey.of(cur))) return false
        val next = p.stepForward(SongPlayer.repeatMode.value, ::canPlay)
        if (next == null) return continueWithAutoplay(p)
        lastAdvancedKey = ""
        playCurrent(p)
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

    private fun reachedTrackEnd(wasPlaying: Boolean, isPaused: Boolean, positionMs: Long, predictedMs: Long, durationMs: Long): Boolean =
        sawPlayingCurrentSpotify && wasPlaying && isPaused &&
            (positionMs == 0L || (durationMs > 0L && predictedMs >= durationMs - END_WINDOW_MS))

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
                if (reachedTrackEnd(wasPlaying, isPaused, positionMs, predictedMs, durationMs)) {
                    advanceFromSpotify(p, "mapped-end:${p.index}:$mapped")
                }
            } else if (sawPlayingCurrentSpotify && uri.startsWith("spotify:track:")) {
                advanceFromSpotify(p, "mapped-next:${p.index}:$mapped")
            }
            return
        }
        val inRun = trackId.isNotBlank() && ("spotify:track:$trackId" in spotifyRunUris)
        if (inRun) {
            if (p.syncToSpotifyTrackId(trackId)) SongPlayer.publishMixedQueue()
            if (!isPaused) sawPlayingCurrentSpotify = true
            if (p.isLastInSpotifyRun() && reachedTrackEnd(wasPlaying, isPaused, positionMs, predictedMs, durationMs)) {
                advanceFromSpotify(p, "end:${p.index}:$trackId")
            }
            return
        }
        val jumpedToAutoplay = sawPlayingCurrentSpotify &&
            p.isLastInSpotifyRun() &&
            (provider == "autoplay" || (uri.startsWith("spotify:track:") && uri !in spotifyRunUris))
        if (jumpedToAutoplay) advanceFromSpotify(p, "autoplay:${p.index}:$uri")
    }

    private fun advanceFromSpotify(p: MixedQueuePlan, key: String) {
        if (lastAdvancedKey == key) return
        lastAdvancedKey = key
        val next = p.stepForward(SongPlayer.repeatMode.value, ::canPlay)
        if (next == null) {
            continueWithAutoplay(p)
            return
        }
        playCurrent(p)
    }

    private fun continueWithAutoplay(p: MixedQueuePlan): Boolean {
        val last = p.current()
        val ctx = p.contextUri
        val tail = p.entries.takeLast(4)
        clear()
        if (last == null || last.spotifyTrackId.isBlank() ||
            !AutoplayPref.on || DataSaver.active ||
            SongPlayer.repeatMode.value != LocalRepeat.OFF ||
            !OfflineStore.isOnline(Graph.app)
        ) {
            return false
        }
        val seedUri = SongPlayerConst.SPOTIFY_TRACK_PREFIX + last.spotifyTrackId
        val mine = version
        MyspotiRuntime.scope.launch {
            val resolved = runCatching {
                MobileAutoplay.resolveRadioBatch(seedUri, last, ctx, queueTail = tail)
            }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return@launch
            val (stationUri, batch) = resolved
            val uris = batch.mapNotNull { t ->
                t.spotifyTrackId.takeIf(String::isNotBlank)?.let { SongPlayerConst.SPOTIFY_TRACK_PREFIX + it }
            }
            if (uris.isEmpty()) return@launch
            withContext(Dispatchers.Main) {
                if (mine != version || plan != null || !AutoplayPref.on) return@withContext
                SongPlayer.registerContextName(
                    stationUri,
                    Graph.app.getString(R.string.song_radio_name, last.title.ifBlank { batch.first().title }),
                )
                SongPlayer.playSong(
                    uris.first(),
                    contextUri = stationUri,
                    order = uris,
                    songs = batch,
                    askExtensions = true,
                )
            }
        }
        return true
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
                val localTrack = if (entry.isDeviceFile) deviceFiles[entry.url] else savedTrack(entry)
                if (localTrack == null) {
                    dispatching = false
                    if (!step(forward = true)) clear()
                    return
                }
                LocalPlayer.play(listOf(localTrack), 0, shuffle = false, context = p.contextName, contextUri = p.contextUri, startMs = startMs)
            } else if (entry.url.removePrefix("catalog:").startsWith("ytmusic:track:")) {
                spotifyRunUris = emptySet()
                SongPlayer.playSong(entry.url, songs = listOf(entry), contextUri = p.contextUri, positionMs = startMs)
            } else {
                val run = p.spotifyRunFrom(p.index)
                val uris = run.map { "spotify:track:${it.spotifyTrackId}" }
                spotifyRunUris = uris.toSet()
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
