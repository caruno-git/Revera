package com.music.spotui.di

import app.myspoti.engine.R
import app.myspoti.web.PageState
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.freshYtmAutoplay
import com.music.spotui.data.entity.freshYtmRecommendations
import com.music.spotui.di.SongPlayer.QueueItem
import com.music.spotui.extensions.AudioRoute
import java.util.UUID

/** Queue state and mutations for [YtmWebPlayback] (manual items, shuffle order, and radio tail). */
internal class YtmWebQueue {
    var sourceMode: Boolean = false
    val sourceVideos = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 256
    }
    var list: List<SongsModel> = emptyList()
        private set
    var index: Int = 0
    var queueIds: List<String> = emptyList()
        private set
    val manual = mutableSetOf<String>()
    val radioOrigins = mutableMapOf<String, String>()
    var context: String = ""
    var name: String = ""
    var shuffle: Boolean = false

    val picked: SongsModel? get() = list.getOrNull(index)
    val hasNext: Boolean get() = index < list.lastIndex
    val atLast: Boolean get() = index == list.lastIndex

    fun uri(song: SongsModel): String =
        if (song.spotifyTrackId.isNotBlank()) "spotify:track:${song.spotifyTrackId}" else song.url.removePrefix("catalog:")

    fun videoId(song: SongsModel): String =
        if (sourceMode) sourceVideos[song.spotifyTrackId].orEmpty() else uri(song).substringAfterLast(':')

    private fun newId(): String = UUID.randomUUID().toString()

    fun radioSeedTitle(): String {
        val seed = queueIds.drop(index + 1).firstNotNullOfOrNull { uid ->
            if (uid in manual) null else radioOrigins[uid]
        } ?: return if (context.startsWith("ytmusic:radio:")) name else ""
        return list.firstOrNull { uri(it) == seed }?.title.orEmpty()
    }

    fun clear() {
        list = emptyList()
        queueIds = emptyList()
        manual.clear()
        radioOrigins.clear()
    }

    /** Select immediately so another Next tap advances from the requested row, not the old song. */
    fun select(song: SongsModel, songs: List<SongsModel>) {
        val candidates = songs.filter {
            if (sourceMode) it.spotifyTrackId.isNotBlank() else uri(it).startsWith("ytmusic:track:")
        }.ifEmpty { listOf(song) }
        list = if (shuffle) listOf(song) + candidates.filter { uri(it) != uri(song) }.shuffled() else candidates
        queueIds = list.map { newId() }
        index = list.indexOfFirst { uri(it) == uri(song) }.coerceAtLeast(0)
    }

    fun matchSourceQueue(song: SongsModel, songs: List<SongsModel>, contextUri: String): Pair<Boolean, Int?> {
        val sameQueue = sourceMode && context == contextUri && list.map(::uri) == songs.map(::uri)
        val at = if (sameQueue) {
            (index.takeIf { list.getOrNull(it)?.spotifyTrackId == song.spotifyTrackId }
                ?: list.indexOfFirst { it.spotifyTrackId == song.spotifyTrackId }).takeIf { it >= 0 }
        } else {
            null
        }
        return sameQueue to at
    }

    fun preserveManualQueued(originalQueued: List<QueueItem>): Boolean {
        if (originalQueued.isEmpty()) return false
        val expected = originalQueued.map { uri(it.song) }
        if (list.drop(index + 1).take(expected.size).map(::uri) != expected) return false
        manual += queueIds.drop(index + 1).take(expected.size)
        return true
    }

    fun appendRadio(seed: String, candidates: List<SongsModel>) {
        if (!atLast) return
        val fresh = if (sourceMode) {
            AudioRoute.continuation(candidates, list.take(index + 1).map { it.spotifyTrackId })
        } else {
            freshYtmAutoplay(seed, list.take(index + 1), candidates)
        }
        val ids = fresh.map { newId() }
        list = list + fresh
        queueIds = queueIds + ids
        ids.forEach { radioOrigins[it] = seed }
    }

    fun applyRadioContextFor(at: Int) {
        queueIds.getOrNull(at)?.let(radioOrigins::get)?.let { seed ->
            val title = list.firstOrNull { uri(it) == seed }?.title.orEmpty()
            context = if (sourceMode) "" else "ytmusic:radio:${seed.substringAfterLast(':')}"
            name = if (sourceMode) Graph.app.getString(R.string.song_radio_name, title) else title
        }
    }

    fun dropRadioTail() {
        val keep = ytmWithoutAutoplayTail(index, queueIds, radioOrigins.keys, manual)
        list = keep.map { list[it] }
        queueIds = keep.map { queueIds[it] }
        radioOrigins.keys.retainAll(queueIds.toSet())
    }

    fun applyShuffle(on: Boolean) {
        shuffle = on
        if (on) {
            val tail = list.zip(queueIds).drop(index + 1).shuffled()
            list = list.take(index + 1) + tail.map { it.first }
            queueIds = queueIds.take(index + 1) + tail.map { it.second }
        }
    }

    fun queueItems(): Pair<List<QueueItem>, List<QueueItem>> {
        val rows = list.drop(index + 1).mapIndexed { i, song ->
            QueueItem(song, uri(song), queueIds.getOrElse(index + 1 + i) { "" }, "ytmusic")
        }
        return rows.filter { it.uid in manual } to rows.filter { it.uid !in manual }
    }

    fun filterEnqueueable(songs: List<SongsModel>): List<SongsModel> = songs.filter {
        if (sourceMode) it.spotifyTrackId.isNotBlank() && !it.isEpisode && !it.isChapter
        else uri(it).startsWith("ytmusic:track:")
    }

    fun enqueueFiltered(valid: List<SongsModel>, next: Boolean): Int {
        if (valid.isEmpty()) return 0
        val ids = valid.map { newId() }
        val at = if (next) index + 1 else (queueIds.indexOfLast { it in manual } + 1).coerceAtLeast(index + 1)
        list = list.take(at) + valid + list.drop(at)
        queueIds = queueIds.take(at) + ids + queueIds.drop(at)
        manual += ids
        return valid.size
    }

    fun replaceRecommendations(songs: List<SongsModel>): Int {
        val current = picked ?: return 0
        val kept = list.zip(queueIds).drop(index + 1).filter { it.second in manual }
        val fresh = if (sourceMode) {
            AudioRoute.continuation(songs, (listOf(current) + kept.map { it.first }).map { it.spotifyTrackId })
        } else {
            freshYtmRecommendations(uri(current), kept.map { it.first }, songs)
        }
        list = list.take(index + 1) + kept.map { it.first } + fresh
        queueIds = queueIds.take(index + 1) + kept.map { it.second } + fresh.map { newId() }
        manual.retainAll(kept.map { it.second }.toSet())
        radioOrigins.keys.retainAll(queueIds.take(index + 1).toSet())
        return fresh.size
    }

    fun restoreFromEngineQueue(): PageState? {
        val previous = SongPlayer.engineQueue.value
        val current = previous.current ?: return null
        if (!uri(current).startsWith("ytmusic:track:")) return null
        val at = SongPlayer.getCurrentPosition()
        val duration = SongPlayer.getDuration()
        list = listOf(current) + previous.queued.map { it.song } + previous.nextUp.map { it.song }
        queueIds = list.map { newId() }
        manual.clear()
        manual += queueIds.drop(1).take(previous.queued.size)
        index = 0
        context = SongPlayer.nowPlaying.value.contextUri
        name = SongPlayer.nowPlaying.value.contextName
        return PageState(videoId(current), true, false, at, System.currentTimeMillis(), duration)
    }

    fun indexOfUid(uid: String): Int = queueIds.indexOf(uid)

    fun remove(uid: String): Boolean {
        val at = queueIds.indexOf(uid)
        if (at <= index) return false
        list = list.filterIndexed { i, _ -> i != at }
        queueIds = queueIds.filterIndexed { i, _ -> i != at }
        manual -= uid
        radioOrigins.remove(uid)
        return true
    }

    fun clearQueued() {
        val keep = queueIds.indices.filter { it <= index || queueIds[it] !in manual }
        list = keep.map { list[it] }
        queueIds = keep.map { queueIds[it] }
        manual.clear()
    }

    fun move(uid: String, target: String?, after: Boolean, intoQueue: Boolean): Boolean {
        val at = queueIds.indexOf(uid)
        if (at <= index) return false
        val rows = list.zip(queueIds).toMutableList()
        val row = rows.removeAt(at)
        val anchor = rows.indexOfFirst { it.second == target }
        val destination = if (target == null) index + 1 else if (anchor > index) anchor + (if (after) 1 else 0) else return false
        rows.add(destination.coerceAtMost(rows.size), row)
        list = rows.map { it.first }
        queueIds = rows.map { it.second }
        if (intoQueue) {
            manual += uid
            radioOrigins.remove(uid)
        }
        return true
    }
}
