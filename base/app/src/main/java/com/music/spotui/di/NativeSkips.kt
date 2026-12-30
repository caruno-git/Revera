package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel

/** The songs that taps in a row on Next and Previous land on while the native engine plays: shown before it has loaded them. */
internal class NativeSkips(private val trail: SongTrail) {
    /** The skip on screen (the token SongPlayer.showSkipTarget gave), 0 when none is. */
    var token = 0
    private var upcoming: List<SongsModel> = emptyList()
    private var taps = 0
    /** The song the last tap was said to land on: the next one counts on from there while it is on its way. */
    private var target: SongsModel? = null

    /** The song a Next lands on, null when unknown. [goesOn]: the taps before it are still on their way, it counts on from theirs. */
    fun next(goesOn: Boolean, now: SongPlayer.NowPlaying, queue: SongPlayer.EngineQueue): SongsModel? {
        // After a Previous still on its way: the song after the one that goes to.
        if (goesOn && taps == 0) return trail.after(target?.id).also { target = it }
        if (!goesOn) {
            upcoming = songsAfter(now, queue)
            taps = 0
        }
        return upcoming.getOrNull(taps++).also { target = it }
    }

    /** The song a Previous lands on, back from the one steps still [onTheirWay] go to; null when it starts the song again, or is not known. */
    fun previous(onTheirWay: Boolean, positionMs: Long, now: SongPlayer.NowPlaying, nowId: Int): SongsModel? {
        taps = 0
        target = when {
            onTheirWay -> trail.before(target?.id)
            positionMs > 3_000L -> null
            else -> now.prev ?: trail.before(nowId)
        }
        return target
    }
}

/**
 * The songs after the one playing. The page's [queue] can still be on the song before it, so they
 * are counted from [now]; a queue that does not have it (none yet, another list's) says nothing.
 */
internal fun songsAfter(now: SongPlayer.NowPlaying, queue: SongPlayer.EngineQueue): List<SongsModel> {
    val rest = queue.queued + queue.nextUp
    val inStep = queue.current?.spotifyTrackId == now.uri.substringAfterLast(':')
    val at = rest.indexOfFirst { it.uri == now.uri }
    val after = if (inStep) rest else if (at >= 0) rest.drop(at + 1) else emptyList()
    return after.map { it.song }.ifEmpty { listOfNotNull(now.next) }
}

/**
 * Whether Next starts a song radio instead of a skip. The engine's word on the end of the list
 * (NativeEngine.skipEndsList) comes first: the queue on screen ([songAfter]) comes from the page,
 * seconds late, and is empty at the start of a list. It decides only when the engine cannot tell.
 */
internal fun skipStartsRadio(endsList: Boolean?, songAfter: Boolean): Boolean = endsList ?: !songAfter
