package com.music.spotui.di

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.ExtensionAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.IdentityHashMap

internal data class LocalPreparedQueue(
    val order: List<LocalTrack>,
    val startIndex: Int,
    val shuffledWhole: Boolean,
)

/**
 * Manages the active local playback queue, user-queued rows, shuffle order, timeline reordering,
 * and song-radio continuation after the last track for [LocalPlayer].
 */
internal class LocalPlayerQueue(
    private val ioScope: CoroutineScope,
    private val isActive: () -> Boolean,
    private val mainPlayer: () -> ExoPlayer?,
    private val repeatMode: () -> Int,
    private val buildMediaItem: (LocalTrack) -> MediaItem,
    private val spotifyIdOf: (LocalTrack) -> String,
    private val onEndFade: () -> Unit,
    private val onCancelOnce: (String) -> Unit,
    private val onPrefetchNext: (ExoPlayer) -> Unit,
    private val onPublish: () -> Unit,
    private val log: (String) -> Unit,
) {
    /** Play order kept in sync with ExoPlayer's timeline (shuffle reorders items after current). */
    private val tracks = mutableListOf<LocalTrack>()

    /** Original list order before shuffle, restored when shuffle is turned off. */
    private var unshuffled: List<LocalTrack>? = null

    /**
     * User-queued songs ("Play next", "Add to queue") kept immediately after the current track
     * by object identity (see [LocalQueueOrder]). A song leaves this set when it starts playing.
     */
    private val queued: MutableSet<LocalTrack> = Collections.newSetFromMap(IdentityHashMap())
    private val isQueued: (LocalTrack) -> Boolean = { it in queued }

    /** The queued song currently playing, if any ("Playing from the queue"). */
    private var playingQueued: LocalTrack? = null

    private var listName: String = ""

    /** Song-radio continuation tracks appended after the original list, and their display name. */
    private val radioSongs: MutableSet<LocalTrack> = Collections.newSetFromMap(IdentityHashMap())
    private var radioName: String = ""
    var listUri: String = ""
        private set

    /** True while [arrange] is moving ExoPlayer items, suppressing intermediate UI queue flickers. */
    var arranging: Boolean = false
        private set

    /** True when extension playback should auto-continue with song radio after the last track. */
    var continues: Boolean = false

    private var radioOf: String? = null
    private var radio: Job? = null
    private var radioEmpty = false
    private var moveOnWhenReady = false

    val contextName: String
        get() = if (current()?.let { it in radioSongs } == true) radioName else listName

    val contextUri: String
        get() = if (current()?.let { it in radioSongs } == true) "" else listUri

    val shuffled: Boolean
        get() = unshuffled != null

    val size: Int
        get() = tracks.size

    fun current(): LocalTrack? = mainPlayer()?.currentMediaItemIndex?.let { tracks.getOrNull(it) }

    fun trackAt(index: Int): LocalTrack? = tracks.getOrNull(index)

    fun snapshot(): List<LocalTrack> = tracks.toList()

    fun albumOrderSource(): List<LocalTrack> = unshuffled ?: tracks

    fun prepareSession(
        list: List<LocalTrack>,
        index: Int,
        shuffle: Boolean,
        context: String?,
        contextUri: String,
        continues: Boolean,
    ): LocalPreparedQueue {
        forgetRadio()
        this.continues = continues
        val isStation = list.singleOrNull()?.isRadio == true
        val start = index.coerceIn(0, list.lastIndex)
        // Remote Spotify queue items play first unless playing a radio station, mixed queue, or offline.
        val (all, fromSpotify) = if (isStation || MixedPlaylistQueue.active || !OfflineStore.isOnline(Graph.app)) {
            list to emptyList()
        } else {
            AccountSync.withRemoteQueue(list, start)
        }
        tracks.clear()
        tracks.addAll(all)
        unshuffled = null
        queued.clear()
        playingQueued = null
        radioSongs.clear()
        queued += fromSpotify

        val whole = shuffle && !isStation && all.size > 1
        val order = if (whole) LocalQueueOrder.shuffledWhole(all, start, isQueued) { it.shuffled() } else all
        if (whole) {
            tracks.clear()
            tracks.addAll(order)
            unshuffled = all.filterNot(isQueued)
        }
        listName = context ?: Graph.app.getString(R.string.local_files_title)
        listUri = contextUri
        val preparedStart = if (whole) 0 else start
        if (continues && !MixedPlaylistQueue.active && !isStation) {
            MobileAutoplay.onContextStarted(contextUri, order.map { SongPlayer.localSong(it) }, preparedStart)
        }
        return LocalPreparedQueue(order = order, startIndex = preparedStart, shuffledWhole = whole)
    }

    fun clearAll() {
        forgetRadio()
        continues = false
        tracks.clear()
        unshuffled = null
        queued.clear()
        playingQueued = null
        radioSongs.clear()
    }

    /** Marks the current track (and anything passed before it) as having left the user queue. */
    fun markDequeued(current: LocalTrack, currentIndex: Int?) {
        if (current in queued) playingQueued = current
        if (currentIndex != null) {
            for (i in 0..minOf(currentIndex, tracks.lastIndex)) {
                queued -= tracks[i]
            }
        }
    }

    /** The Spotify ids of the songs before and after the current one ("" when none or no id). */
    fun neighbourIds(): Pair<String, String> {
        val i = mainPlayer()?.currentMediaItemIndex ?: return "" to ""
        return spotifyId(tracks.getOrNull(i - 1)) to spotifyId(tracks.getOrNull(i + 1))
    }

    /**
     * Shuffle reorders the songs after the current one (and off restores the original order),
     * keeping the visible queue in lockstep with ExoPlayer's actual timeline.
     */
    fun setShuffle(on: Boolean) {
        val p = mainPlayer() ?: return
        if (on == (unshuffled != null) || tracks.isEmpty()) return
        val cur = p.currentMediaItemIndex.coerceIn(0, tracks.lastIndex)
        if (on) {
            unshuffled = tracks.filterNot(isQueued)
            arrange(LocalQueueOrder.shuffled(tracks.toList(), cur, isQueued) { it.shuffled() })
        } else {
            val before = unshuffled.orEmpty()
            unshuffled = null
            arrange(LocalQueueOrder.unshuffled(tracks.toList(), cur, before, isQueued))
        }
    }

    /** The songs after the current one, in play order, paired with their timeline index. */
    fun upcoming(): List<Pair<Int, LocalTrack>> {
        val i = mainPlayer()?.currentMediaItemIndex ?: return emptyList()
        return (i + 1 until tracks.size).map { it to tracks[it] }
    }

    /** How many entries in [upcoming] were explicitly queued by the user (they come first). */
    fun queuedCount(): Int = mainPlayer()?.let { LocalQueueOrder.queuedAfter(tracks, it.currentMediaItemIndex, isQueued) } ?: 0

    /** The user-queued songs after the current one, in order. */
    fun queuedTracks(): List<LocalTrack> {
        val i = mainPlayer()?.currentMediaItemIndex ?: return emptyList()
        val from = (i + 1).coerceAtMost(tracks.size)
        return tracks.subList(from, (from + queuedCount()).coerceAtMost(tracks.size)).toList()
    }

    /** True when the currently playing song came from the user's explicit queue. */
    fun fromQueue(): Boolean = playingQueued?.let { it === current() } == true

    /** Jumps directly to [index] in the queue while preserving songs queued ahead of it. */
    fun skipTo(index: Int) {
        val p = mainPlayer() ?: return
        if (index !in tracks.indices) return
        if (continues && index > p.currentMediaItemIndex) {
            current()?.let { cur ->
                MobileAutoplay.onManualSkip(SongPlayer.localSong(cur, p.duration.takeIf { it > 0L } ?: cur.durationMs), p.currentPosition, p.duration)
            }
        }
        onEndFade()
        if (index != p.currentMediaItemIndex) onCancelOnce("another song picked in the queue")
        val (order, at) = LocalQueueOrder.skip(tracks.toList(), p.currentMediaItemIndex, index, isQueued)
        if (order != tracks) arrange(order)
        p.seekTo(at, 0L)
        p.play()
    }

    /** Moves the song at [from] before or [after] [target], adopting [target]'s queued section. */
    fun moveBeside(from: Int, target: Int, after: Boolean) {
        val p = mainPlayer() ?: return
        val (order, toQueue) = LocalQueueOrder.moveBeside(tracks.toList(), p.currentMediaItemIndex, from, target, after, isQueued) ?: return
        val t = tracks[from]
        if (toQueue) queued += t else queued -= t
        arrange(order)
    }

    /** Moves the song at [from] into the user queue: at the front if [target] is null, else beside it. */
    fun moveIntoQueue(from: Int, target: Int?, after: Boolean) {
        val p = mainPlayer() ?: return
        if (target != null) {
            moveBeside(from, target, after)
            return
        }
        val order = LocalQueueOrder.moveToFront(tracks.toList(), p.currentMediaItemIndex, from) ?: return
        queued += tracks[from]
        arrange(order)
    }

    /** Inserts [t] at the front ([next]) or tail of the user-queued block. */
    fun enqueue(t: LocalTrack, next: Boolean) {
        val p = mainPlayer() ?: return
        val at = LocalQueueOrder.insertIndex(tracks, p.currentMediaItemIndex, next, isQueued)
        queued += t
        p.addMediaItem(at, buildMediaItem(t))
        tracks.add(at, t)
        onPrefetchNext(p)
        onPublish()
    }

    /** Bulk [enqueue] preserving list order with one ExoPlayer insertion and one publish. */
    fun enqueueAll(list: List<LocalTrack>, next: Boolean) {
        val p = mainPlayer() ?: return
        if (list.isEmpty()) return
        val songs = list.map { it.copy() }
        val at = LocalQueueOrder.insertIndex(tracks, p.currentMediaItemIndex, next, isQueued)
        queued += songs
        p.addMediaItems(at, songs.map(buildMediaItem))
        tracks.addAll(at, songs)
        onPrefetchNext(p)
        onPublish()
    }

    /** Removes all upcoming user-queued songs while keeping the underlying list intact. */
    fun clearQueued() {
        val p = mainPlayer() ?: return
        for (i in tracks.indices.reversed()) {
            if (i > p.currentMediaItemIndex && tracks[i] in queued) {
                p.removeMediaItem(i)
                queued -= tracks.removeAt(i)
            }
        }
        onPrefetchNext(p)
        onPublish()
    }

    fun remove(index: Int) {
        val p = mainPlayer() ?: return
        if (index !in tracks.indices || index == p.currentMediaItemIndex) return
        p.removeMediaItem(index)
        val t = tracks.removeAt(index)
        queued -= t
        unshuffled = unshuffled?.filterNot { it === t }
        onPrefetchNext(p)
        onPublish()
    }

    /** Replaces the track at [index] in place across ExoPlayer, shuffle order, queue, and radio sets. */
    fun swap(p: ExoPlayer, index: Int, t: LocalTrack) {
        val old = tracks[index]
        p.replaceMediaItem(index, buildMediaItem(t))
        tracks[index] = t
        if (queued.remove(old)) queued += t
        if (radioSongs.remove(old)) radioSongs += t
        if (playingQueued === old) playingQueued = t
        unshuffled = unshuffled?.map { if (it === old) t else it }
    }

    /** Drops the track at [index] when its offline download was deleted while offline. */
    fun dropAt(p: ExoPlayer, index: Int) {
        p.removeMediaItem(index)
        val t = tracks.removeAt(index)
        queued -= t
        radioSongs -= t
        unshuffled = unshuffled?.filterNot { it === t }
    }

    /** Reorders ExoPlayer's timeline to match [target] without interrupting the currently playing item. */
    private fun arrange(target: List<LocalTrack>) {
        val p = mainPlayer() ?: return
        arranging = true
        try {
            val cur = p.currentMediaItemIndex
            val playing = tracks.getOrNull(cur)
            val at = target.indexOfFirst { it === playing }
            val moved = target.indices.count { k -> tracks.getOrNull(k) !== target[k] }
            if (moved > FEW_MOVES && playing != null && at >= 0 && target.size == tracks.size && p.mediaItemCount == tracks.size) {
                // Bulk reorder (shuffle toggle): replace items around the playing song in 4 operations
                // instead of thousands of moveMediaItem timeline rebuilds on the main thread.
                if (cur + 1 < p.mediaItemCount) p.removeMediaItems(cur + 1, p.mediaItemCount)
                if (cur > 0) p.removeMediaItems(0, cur)
                if (at > 0) p.addMediaItems(0, target.subList(0, at).map(buildMediaItem))
                if (at + 1 < target.size) p.addMediaItems(at + 1, target.subList(at + 1, target.size).map(buildMediaItem))
                tracks.clear()
                tracks.addAll(target)
            } else {
                // Small drag-reorder: move items one by one so the next song's buffer stays warm.
                for (k in target.indices) {
                    val j = (k until tracks.size).firstOrNull { tracks[it] === target[k] } ?: continue
                    if (j != k) {
                        p.moveMediaItem(j, k)
                        tracks.add(k, tracks.removeAt(j))
                    }
                }
            }
        } finally {
            arranging = false
        }
        onPrefetchNext(p)
        onPublish()
    }

    /** Appends late-arriving playlist pages to an active extension queue ahead of any song radio. */
    fun listGrew(uri: String, songs: List<LocalTrack>) {
        val p = mainPlayer() ?: return
        if (!isActive() || !continues || uri.isBlank() || listUri != uri) return
        val have = tracks.mapTo(HashSet(), ::spotifyId)
        val more = songs.filter { t -> spotifyId(t).let { it.isNotBlank() && have.add(it) } }
        if (more.isEmpty()) return
        val at = tracks.indexOfFirst { it in radioSongs }.takeIf { it >= 0 } ?: tracks.size
        val added = if (shuffled) more.shuffled() else more
        p.addMediaItems(at, added.map(buildMediaItem))
        tracks.addAll(at, added)
        unshuffled = unshuffled?.plus(more)
        if (radioSongs.isEmpty()) forgetRadio()
        MobileAutoplay.mergeContextAnchors(uri, more.map { SongPlayer.localSong(it) })
        log("the list finished loading: ${more.size} more songs in the queue")
        onPrefetchNext(p)
        onPublish()
    }

    // ── Song-radio continuation ──

    fun forgetRadio() {
        radio?.cancel()
        radio = null
        radioOf = null
        radioEmpty = false
        moveOnWhenReady = false
    }

    /** Proactively prefills Fusion song-radio batches once <= [RADIO_PREFILL_REMAINING] tracks remain. */
    fun continueIfLast(p: ExoPlayer) {
        YtmDownloadRadio.refresh()
        if (p.mediaItemCount == 0) return
        val curIdx = p.currentMediaItemIndex
        if (curIdx < 0) return
        val remaining = (p.mediaItemCount - 1) - curIdx
        if (remaining > RADIO_PREFILL_REMAINING) return
        val curTrack = current()
        val tailTrack = tracks.lastOrNull() ?: curTrack
        val id = spotifyId(curTrack).ifBlank { spotifyId(tailTrack) }
        if (!radioAllowed(id)) {
            forgetRadio()
            return
        }
        val anchorKey = "$id|${p.mediaItemCount}"
        if (anchorKey == radioOf) return
        forgetRadio()
        radioOf = anchorKey
        val seedSong = (curTrack ?: tailTrack)?.let { SongPlayer.localSong(it) }
        val existingIds = tracks.mapNotNull { spotifyId(it).takeIf(String::isNotBlank) }
        val tailSongs = tracks.takeLast(4).map { SongPlayer.localSong(it) }
        val activeCtx = listUri.ifBlank { null }
        radio = ioScope.launch {
            val songs = withTimeoutOrNull(RADIO_TIMEOUT_MS) {
                try {
                    MobileAutoplay.nextBatch(
                        seedTrack = seedSong,
                        contextUri = activeCtx,
                        extraExcludeIds = existingIds,
                        queueTail = tailSongs,
                        limit = RADIO_BATCH_SIZE,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("song radio request failed: ${e.message}")
                    null
                }
            }.orEmpty()
            withContext(Dispatchers.Main) { radioCame(p, anchorKey, id, songs) }
        }
    }

    private fun radioAllowed(id: String): Boolean = AudioRoute.continues(
        continues,
        id,
        repeatAll = repeatMode() == LocalRepeat.ALL,
        autoplay = AutoplayPref.on,
    )

    private fun radioCame(p: ExoPlayer, anchorKey: String, seedId: String, songs: List<SongsModel>) {
        if (!isActive() || radioOf != anchorKey) return
        if (p !== mainPlayer() || !radioAllowed(seedId)) {
            forgetRadio()
            return
        }
        val more = AudioRoute.continuation(songs, tracks.map(::spotifyId))
        if (more.isEmpty()) {
            radioEmpty = true
            if (moveOnWhenReady) spotifyContinues()
            return
        }
        val added = more.map(ExtensionAudio::localTrack)
        val from = tracks.size
        radioName = Graph.app.getString(
            R.string.song_radio_name,
            tracks.lastOrNull { spotifyId(it) == seedId }?.title ?: current()?.title.orEmpty(),
        )
        radioSongs += added
        tracks.addAll(added)
        p.addMediaItems(added.map(buildMediaItem))
        radioOf = null
        radioEmpty = false
        log("continuing with ${added.size} songs (Fusion song radio)")
        if (moveOnWhenReady) {
            moveOnWhenReady = false
            skipTo(from)
        } else {
            onPrefetchNext(p)
        }
        onPublish()
    }

    /** Handles reaching the end of the queue (mixed playlist, YTM download radio, song radio, or Spotify). */
    fun atEnd(p: ExoPlayer): Boolean {
        if (p.hasNextMediaItem()) return false
        if (MixedPlaylistQueue.onLocalEnded()) return true
        if (YtmDownloadRadio.atEnd()) return true
        continueIfLast(p)
        val id = spotifyId(current())
        if (radioOf == null || radioOf?.startsWith("$id|") != true) return false
        if (radioEmpty) spotifyContinues() else moveOnWhenReady = true
        return true
    }

    private fun spotifyContinues() {
        moveOnWhenReady = false
        val t = current() ?: return
        SongPlayer.continueOnSpotify(t, spotifyId(t))
    }

    private fun spotifyId(track: LocalTrack?): String = track?.let(spotifyIdOf).orEmpty()

    private companion object {
        const val FEW_MOVES = 16
        const val RADIO_TIMEOUT_MS = 10_000L
        const val RADIO_PREFILL_REMAINING = 3
        const val RADIO_BATCH_SIZE = 12
    }
}
