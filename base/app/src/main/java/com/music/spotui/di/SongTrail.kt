package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel

/**
 * Which song comes before and after which in the list playing, as last seen. Spotify tells the
 * neighbours of the song it plays only, and those late: while a skip is on its way the song shown is
 * another one, and what comes around that one is looked up here.
 */
internal class SongTrail {
    private var list = ""
    private val before = HashMap<Int, SongsModel>()
    private val after = HashMap<Int, SongsModel>()

    /** [songs] follow each other in [context]; another list, or its songs dealt anew ([shuffled]), forgets the ones known. */
    fun learn(context: String, shuffled: Boolean, songs: List<SongsModel?>) {
        val key = "$context|$shuffled"
        if (key != list || before.size > MAX) { before.clear(); after.clear(); list = key }
        for (i in 1 until songs.size) {
            val a = songs[i - 1] ?: continue
            val b = songs[i] ?: continue
            if (a.id == b.id) continue
            after[a.id] = b
            before[b.id] = a
        }
    }

    /** The [queue] on screen, unless it is still another list's: the song playing ([nowId]) is not in that. */
    fun learn(context: String, shuffled: Boolean, queue: SongPlayer.EngineQueue, nowId: Int) {
        val songs = listOf(queue.current) + (queue.queued + queue.nextUp).map { it.song }
        if (songs.any { it?.id == nowId }) learn(context, shuffled, songs)
    }

    fun before(songId: Int?): SongsModel? = before[songId]
    fun after(songId: Int?): SongsModel? = after[songId]

    /**
     * The songs around [shownId], the one on screen, while [now] (the song [nowId]) plays: [now]'s own
     * neighbours, or during a skip the ones of the song it goes to. Never the song on screen itself.
     */
    fun around(shownId: Int, now: SongPlayer.NowPlaying, nowId: Int): Pair<SongsModel?, SongsModel?> {
        val skipping = shownId != nowId && (shownId in before || shownId in after)
        val previous = now.prev.takeIf { !skipping } ?: before[shownId]
        val next = now.next.takeIf { !skipping } ?: after[shownId]
        return previous?.takeIf { it.id != shownId } to next?.takeIf { it.id != shownId }
    }

    private companion object { const val MAX = 2_000 }
}

/** What [SongPlayer.playSong] plays this song of the list by. */
internal fun SongsModel.playKey(): String =
    url.takeIf { it.startsWith("spotify:") || it.startsWith("episode:") || it.startsWith("chapter:") } ?: "spotify:track:$spotifyTrackId"
