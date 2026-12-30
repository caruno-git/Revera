package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Next and Previous on the native engine: the song shown at once, and no song radio in the middle of a list. */
class NativeSkipsTest {
    private fun song(id: String) = SongsModel(id = id.hashCode(), title = id, album = "", singer = "", coverUri = "", url = "spotify:track:$id", spotifyTrackId = id)
    private fun queue(current: String, vararg next: String) = SongPlayer.EngineQueue(
        current = song(current), nextUp = next.map { SongPlayer.QueueItem(song(it), "spotify:track:$it", it, "") })
    private fun playing(id: String, prev: String? = null, next: String? = null) =
        SongPlayer.NowPlaying(uri = "spotify:track:$id", prev = prev?.let(::song), next = next?.let(::song))

    @Test fun aListJustStartedSkipsThoughItsQueueIsNotShownYet() = assertFalse(skipStartsRadio(endsList = false, songAfter = false))

    @Test fun theEndStartsARadioThoughThePageShowsTheFirstSongAgain() = assertTrue(skipStartsRadio(endsList = true, songAfter = true))

    @Test fun theQueueDecidesWhenTheEngineCannotTell() {
        assertFalse(skipStartsRadio(endsList = null, songAfter = true))
        assertTrue(skipStartsRadio(endsList = null, songAfter = false))
    }

    @Test fun tapsInARowCountOnFromTheFirst() {
        val skips = NativeSkips(SongTrail())
        val list = queue("a", "b", "c", "d")
        assertEquals("b", skips.next(false, playing("a"), list)?.title)
        assertEquals("c", skips.next(true, playing("a"), list)?.title)
        // The engine got to b meanwhile: still the third tap, not one from b.
        assertEquals("d", skips.next(true, playing("b"), list)?.title)
        assertNull(skips.next(true, playing("b"), list))
    }

    @Test fun aLaterTapCountsFromTheSongPlayingThoughThePageIsBehind() {
        val skips = NativeSkips(SongTrail())
        val list = queue("a", "b", "c")
        assertEquals("b", skips.next(false, playing("a"), list)?.title)
        assertEquals("c", skips.next(false, playing("b"), list)?.title)
    }

    @Test fun anotherListsQueueNamesNoSong() {
        assertEquals(emptyList<SongsModel>(), songsAfter(playing("x"), queue("a", "b")))
        assertEquals(listOf("y"), songsAfter(playing("x", next = "y"), queue("a", "b")).map { it.title })
    }

    @Test fun previousShowsTheSongBeforeOnlyWhenItGoesThere() {
        val skips = NativeSkips(SongTrail())
        val now = playing("b", prev = "a")
        assertEquals("a", skips.previous(false, 1_000, now, "b".hashCode())?.title)
        assertNull("starts the song again", skips.previous(false, 30_000, now, "b".hashCode()))
        assertNull("steps on their way to a song not known", skips.previous(true, 0, now, "b".hashCode()))
    }

    private val trail = SongTrail().apply { learn("list", false, queue("a", "b", "c", "d", "e"), "a".hashCode()) }

    @Test fun backAndForthInARowFollowsTheList() {
        val skips = NativeSkips(trail)
        val now = playing("c", prev = "b", next = "d")
        val id = "c".hashCode()
        assertEquals("b", skips.previous(false, 0, now, id)?.title)
        assertEquals("a", skips.previous(true, 0, now, id)?.title)
        assertEquals("b", skips.next(true, now, queue("c", "d", "e"))?.title)
        assertEquals("c", skips.next(true, now, queue("c", "d", "e"))?.title)
    }

    @Test fun aPreviousAfterANextStillOnItsWayIsTheSongPlaying() {
        val skips = NativeSkips(trail)
        val now = playing("b", prev = "a", next = "c")
        assertEquals("c", skips.next(false, now, queue("b", "c", "d"))?.title)
        assertEquals("b", skips.previous(true, 0, now, "b".hashCode())?.title)
    }

    @Test fun theSongsAroundTheOneOnScreenAreItsOwnDuringASkip() {
        fun titles(shown: String, now: SongPlayer.NowPlaying, playing: String) =
            trail.around(shown.hashCode(), now, playing.hashCode()).let { it.first?.title to it.second?.title }
        assertEquals("a" to "c", titles("b", playing("b", prev = "a", next = "c"), "b"))
        // c is on screen, b plays on: its next song is c itself.
        assertEquals("b" to "d", titles("c", playing("b", prev = "a", next = "c"), "b"))
        // The page behind says nothing about the song playing.
        assertEquals("b" to "d", titles("c", playing("c"), "c"))
        assertEquals(null to null, titles("x", playing("x", next = "x"), "x"))
    }

    @Test fun anotherListForgetsTheSongsOfTheLast() {
        val trail = SongTrail().apply { learn("list", false, queue("a", "b"), "a".hashCode()) }
        trail.learn("other", false, queue("a", "b"), "z".hashCode())
        assertEquals("a queue that is not the playing song's says nothing", "b", trail.after("a".hashCode())?.title)
        trail.learn("other", false, queue("z", "y"), "z".hashCode())
        assertNull(trail.after("a".hashCode()))
        assertEquals("y", trail.after("z".hashCode())?.title)
    }
}
