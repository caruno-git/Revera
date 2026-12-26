package com.music.spotui.di

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** After a song no extension had, the rest of a playlist with downloads was lost and a song radio followed: the list stays now. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MixedQueueHandOverTest {
    private fun song(at: Int, id: String) = SongsModel(id = at, title = id, album = "Album", singer = "Artist", coverUri = "",
        url = "spotify:track:$id", spotifyTrackId = id, playable = true)

    private fun plan(index: Int, saved: Set<String> = setOf("saved")) = MixedQueuePlan("spotify:playlist:p", "List",
        listOf("saved", "a", "b", "c").mapIndexed(::song), index) { it.spotifyTrackId in saved }

    private fun use(plan: MixedQueuePlan?) = MixedPlaylistQueue::class.java.getDeclaredField("plan")
        .apply { isAccessible = true }.set(MixedPlaylistQueue, plan)

    @After fun reset() = use(null)

    @Test fun theListStaysWhenSpotifyTakesOverItsSong() {
        val plan = plan(1); use(plan)
        var given: List<String>? = null
        // What SongPlayer.playSong does first: end the queue, unless the play is the queue's own.
        MixedPlaylistQueue.handOver("a") { given = it; MixedPlaylistQueue.clear() }
        assertTrue(MixedPlaylistQueue.active)
        assertEquals(listOf("spotify:track:a"), given)
        assertEquals(listOf("b", "c"), plan.upcoming().map { it.spotifyTrackId })
        assertFalse(MixedPlaylistQueue.dispatching)
    }

    @Test fun anotherSongStillEndsTheList() {
        use(plan(1))
        var given: List<String>? = listOf("unset")
        MixedPlaylistQueue.handOver("elsewhere") { given = it; MixedPlaylistQueue.clear() }
        assertFalse(MixedPlaylistQueue.active)
        assertNull(given)
    }

    @Test fun spotifyTakesOnlyTheStreamedSongTheListIsOn() {
        assertNull(plan(0).spotifyTakes("saved"))
        assertNull(plan(1).spotifyTakes("b"))
        assertNull(plan(1).spotifyTakes(""))
        assertEquals(listOf("spotify:track:a"), plan(1).spotifyTakes("a"))
        // No download in the list: Spotify plays on through the streamed songs after it.
        assertEquals(listOf("a", "b", "c").map { "spotify:track:$it" }, plan(1, saved = emptySet()).spotifyTakes("a"))
    }
}
