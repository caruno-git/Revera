package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalFileMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixedPlaylistQueueTest {
    private fun spotifySong(id: Int, trackId: String, playable: Boolean = true) = SongsModel(
        id = id,
        title = "Spotify $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:$trackId",
        spotifyTrackId = trackId,
        playable = playable,
    )

    private fun localSong(id: Int) = SongsModel(
        id = id,
        title = "Local $id",
        album = "Local",
        singer = "Local Artist",
        coverUri = "",
        url = "${LocalFileMatch.DEVICE_PREFIX}content://media/external/audio/media/$id",
        spotifyTrackId = "",
        playable = true,
    )

    private fun unmatchedLocal(id: Int) = SongsModel(
        id = id,
        title = "Missing $id",
        album = "",
        singer = "",
        coverUri = "",
        url = "${LocalFileMatch.SPOTIFY_PREFIX}Artist:Album:Title:180",
        spotifyTrackId = "",
        playable = false,
    )

    @Test fun sourceHandoffsKeepTheCatalogIdentityDespiteDecoratedPlayKeys() {
        val song = spotifySong(1, "saved").copy(url = "spotify:track:saved|Song|Artist")
        val plan = MixedQueuePlan("list", "List", listOf(song), 0)
        assertEquals("spotify:track:saved", plan.currentUri())
        assertTrue(plan.owns(song.copy(url = "spotify:track:saved")))
        assertFalse(plan.owns(spotifySong(2, "another")))
        val ytm = song.copy(spotifyTrackId = "", url = "catalog:ytmusic:track:vidAAAAAAA1")
        assertEquals("ytmusic:track:vidAAAAAAA1", MixedQueuePlan("list", "List", listOf(ytm), 0).currentUri())
    }

    @Test fun ytmQueuesKeepOrderAndManualDuplicatesAcrossProviderChanges() {
        fun ytm(id: String) = spotifySong(1, "").copy(url = "catalog:ytmusic:track:$id")
        val a = ytm("fnZ-34AQTVE")
        val b = ytm("ABCDEFGHIJK")
        val c = ytm("12345678901")
        val plan = MixedQueuePlan("ytmusic:playlist:list", "YTM", listOf(a, b, c), 0) { it == b }
        assertEquals(listOf(a, b, c), MixedQueuePlan.playableEntries(plan.entries))
        plan.enqueue(listOf(c, c), next = true)
        assertTrue(plan.queued(1))
        assertEquals(c, plan.stepForward(0))
        assertEquals(c, plan.stepForward(0))
        assertEquals(b, plan.stepForward(0))
        assertTrue(plan.isLocal(b))
        assertEquals(c, plan.stepForward(0))
        assertNull(plan.stepForward(0))
        assertEquals(a, plan.stepForward(1))
        assertEquals("ytmusic:track:fnZ-34AQTVE", plan.currentUri())
    }

    @Test fun streamingDoesNotPreloadPastTheCurrentSongInADownloadPriorityQueue() {
        val saved = spotifySong(1, "saved")
        val a = spotifySong(2, "a")
        val b = spotifySong(3, "b")
        val plan = MixedQueuePlan("list", "List", listOf(saved, a, b), 1) { it == saved }
        assertEquals(listOf(a), plan.spotifyRunFrom())
        assertTrue(plan.isLastInSpotifyRun())
        assertFalse(plan.syncToSpotifyTrackId("b"))
        assertEquals(b, plan.stepForward(0))
        assertTrue(plan.isLastInSpotifyRun())
    }

    @Test fun queuedDuplicatesKeepTheirIdentityAcrossMovesRemovalAndClear() {
        val a = spotifySong(1, "a")
        val b = spotifySong(2, "b")
        val c = spotifySong(3, "c")
        val plan = MixedQueuePlan("list", "List", listOf(a, b, c), 0) { it == b }
        val originalB = plan.uidAt(1)!!
        plan.enqueue(listOf(b, b), next = true)
        val queuedB = plan.uidAt(1)!!
        val otherB = plan.uidAt(2)!!
        assertTrue(plan.queued(1))
        assertTrue(plan.move(otherB, queuedB, after = false, intoQueue = false))
        assertEquals(otherB, plan.uidAt(1))
        assertTrue(plan.remove(queuedB))
        assertTrue(plan.indexOfUid(originalB) > 0)
        plan.clearQueued()
        assertEquals(listOf(a, b, c), plan.entries)
        assertEquals(originalB, plan.uidAt(1))
        assertEquals(0, plan.index)
    }

    @Test fun downloadedRecordingBreaksTheStreamingRunAndKeepsTheRestOfTheList() {
        val a = spotifySong(1, "a")
        val b = spotifySong(2, "b")
        val c = spotifySong(3, "c")
        val plan = MixedQueuePlan("list", "List", listOf(a, b, c), 0) { it.spotifyTrackId == "b" }
        assertEquals(listOf(a), plan.spotifyRunFrom())
        assertTrue(plan.isLastInSpotifyRun())
        assertFalse(plan.syncToSpotifyTrackId("c"))
        assertEquals(b, plan.stepForward(0))
        assertTrue(plan.isLocal(b))
        assertEquals(emptyList<SongsModel>(), plan.spotifyRunFrom())
        assertEquals(c, plan.stepForward(0))
        assertEquals(listOf(c), plan.spotifyRunFrom())
        assertEquals(b, plan.stepBackward(0))
        assertEquals(listOf(c), plan.upcoming())
    }

    @Test fun losingInternetSkipsOnlyUnsavedEntriesWithoutLosingRepeatOrOrder() {
        val a = spotifySong(1, "a")
        val b = spotifySong(2, "b")
        val c = spotifySong(3, "c")
        val plan = MixedQueuePlan("list", "List", listOf(a, b, c), 0) { it != b }
        assertEquals(c, plan.stepForward(0) { plan.isLocal(it) })
        assertNull(plan.stepForward(0) { plan.isLocal(it) })
        assertEquals(a, plan.stepForward(1) { plan.isLocal(it) })
        assertEquals(c, plan.stepBackward(1) { plan.isLocal(it) })
    }

    @Test fun aDownloadedUnplayableCatalogEntryAndYtmEntriesRemainInTheQueue() {
        val saved = spotifySong(1, "saved", playable = false)
        val ytm = saved.copy(id = 2, spotifyTrackId = "", url = "ytmusic:track:vidAAAAAAA1", playable = true)
        assertEquals(listOf(saved, ytm), MixedQueuePlan.playableEntries(listOf(saved, ytm)) { it == saved })
    }

    @Test
    fun detectsMixedPlaylistsAccurately() {
        val sp1 = spotifySong(1, "4cOdK2wGLETKBW3PvgPWqT")
        val spUnplayable = spotifySong(10, "3n3Ppam7vgaVa1iaRUc9Lp", playable = false)
        val loc1 = localSong(2)
        val missing = unmatchedLocal(3)

        assertTrue(MixedQueuePlan.isMixed(listOf(sp1, loc1)))
        assertTrue(MixedQueuePlan.isMixed(listOf(loc1, sp1, missing)))
        assertFalse(MixedQueuePlan.isMixed(emptyList()))
        assertFalse(MixedQueuePlan.isMixed(listOf(sp1)))
        assertFalse(MixedQueuePlan.isMixed(listOf(loc1)))
        assertFalse(MixedQueuePlan.isMixed(listOf(sp1, missing)))
        assertFalse(MixedQueuePlan.isMixed(listOf(loc1, spUnplayable)))
        assertFalse(MixedQueuePlan.isMixed(listOf(loc1, spUnplayable, missing)))
    }

    @Test
    fun buildsContiguousSpotifyRunsAndKeepsLocalFilesInUpcomingQueue() {
        val sp1 = spotifySong(1, "4cOdK2wGLETKBW3PvgPWqT")
        val sp2 = spotifySong(2, "3n3Ppam7vgaVa1iaRUc9Lp")
        val loc1 = localSong(3)
        val sp3 = spotifySong(4, "7ouMYWpwJ422jRcDASZB7P")
        val missing = unmatchedLocal(5)
        val unplayable = spotifySong(6, "0VjIjW4GlUZAMYd2vXMi3b", playable = false)

        val entries = MixedQueuePlan.playableEntries(listOf(sp1, sp2, loc1, sp3, missing, unplayable))
        assertEquals(listOf(sp1, sp2, loc1, sp3), entries)

        val plan = MixedQueuePlan("spotify:playlist:mix", "Mix", entries, 0)
        assertEquals(listOf(sp1, sp2), plan.spotifyRunFrom(0))
        assertEquals(listOf(sp2, loc1, sp3), plan.upcoming())
        assertFalse(plan.isLastInSpotifyRun())

        assertTrue(plan.syncToSpotifyTrackId("3n3Ppam7vgaVa1iaRUc9Lp"))
        assertEquals(1, plan.index)
        assertTrue(plan.isLastInSpotifyRun())
        assertEquals(listOf(loc1, sp3), plan.upcoming())

        val next = plan.stepForward(repeatMode = 0)
        assertEquals(loc1, next)
        assertEquals(listOf(sp3), plan.upcoming())

        val afterLocal = plan.stepForward(repeatMode = 0)
        assertEquals(sp3, afterLocal)
        assertEquals(listOf(sp3), plan.spotifyRunFrom())
        assertTrue(plan.isLastInSpotifyRun())
        assertNull(plan.stepForward(repeatMode = 0))
    }

    @Test
    fun doesNotJumpAcrossLocalBoundaryWhenDuplicateSpotifyTrackAppearsLater() {
        val sp1 = spotifySong(1, "4cOdK2wGLETKBW3PvgPWqT")
        val loc1 = localSong(2)
        val sp1Again = spotifySong(3, "4cOdK2wGLETKBW3PvgPWqT")
        val sp2 = spotifySong(4, "3n3Ppam7vgaVa1iaRUc9Lp")

        val plan = MixedQueuePlan("spotify:playlist:dup", "Dup", listOf(sp1, loc1, sp1Again, sp2), 0)
        assertEquals(listOf(sp1), plan.spotifyRunFrom(0))
        assertTrue(plan.isLastInSpotifyRun())
        assertFalse(plan.syncToSpotifyTrackId("3n3Ppam7vgaVa1iaRUc9Lp"))
        assertEquals(0, plan.index)
        assertFalse(plan.syncToSpotifyTrackId(""))
        assertEquals(0, plan.index)
        assertEquals(loc1, plan.stepForward(repeatMode = 0))
        assertFalse(plan.isLastInSpotifyRun())
        assertEquals(emptyList<SongsModel>(), plan.spotifyRunFrom())
        assertEquals(sp1Again, plan.stepForward(repeatMode = 0))
        assertEquals(listOf(sp1Again, sp2), plan.spotifyRunFrom())
    }

    @Test
    fun handlesConsecutiveLocalsAndMiddleStartIndex() {
        val loc1 = localSong(1)
        val loc2 = localSong(2)
        val sp1 = spotifySong(3, "4cOdK2wGLETKBW3PvgPWqT")
        val sp2 = spotifySong(4, "3n3Ppam7vgaVa1iaRUc9Lp")
        val sp3 = spotifySong(5, "7ouMYWpwJ422jRcDASZB7P")

        val plan = MixedQueuePlan("spotify:playlist:mid", "Mid", listOf(loc1, loc2, sp1, sp2, sp3), 3)
        assertEquals(sp2, plan.current())
        assertEquals(listOf(sp2, sp3), plan.spotifyRunFrom())
        assertFalse(plan.isLastInSpotifyRun())
        assertEquals(listOf(sp3), plan.upcoming())

        assertEquals(sp1, plan.stepBackward(repeatMode = 0))
        assertEquals(loc2, plan.stepBackward(repeatMode = 0))
        assertEquals(loc1, plan.stepBackward(repeatMode = 0))
        assertNull(plan.stepBackward(repeatMode = 0))
        assertEquals(0, plan.index)
    }

    @Test
    fun handlesJumpToBoundsAndEmptyPlanSafely() {
        val sp1 = spotifySong(1, "4cOdK2wGLETKBW3PvgPWqT")
        val loc1 = localSong(2)
        val plan = MixedQueuePlan("spotify:playlist:jmp", "Jmp", listOf(sp1, loc1), 99)
        assertEquals(1, plan.index)
        assertEquals(loc1, plan.current())

        assertNull(plan.jumpTo(-1))
        assertNull(plan.jumpTo(2))
        assertEquals(1, plan.index)
        assertEquals(sp1, plan.jumpTo(0))
        assertEquals(0, plan.index)

        val empty = MixedQueuePlan("spotify:playlist:empty", "Empty", emptyList(), 0)
        assertNull(empty.current())
        assertEquals(emptyList<SongsModel>(), empty.upcoming())
        assertEquals(emptyList<SongsModel>(), empty.spotifyRunFrom())
        assertFalse(empty.isLastInSpotifyRun())
        assertNull(empty.stepForward(repeatMode = 1))
        assertNull(empty.stepBackward(repeatMode = 1))
        assertNull(empty.jumpTo(0))
    }

    @Test
    fun wrapsOnRepeatAllAndStepsBackward() {
        val sp1 = spotifySong(1, "4cOdK2wGLETKBW3PvgPWqT")
        val loc1 = localSong(2)
        val plan = MixedQueuePlan("spotify:playlist:mix", "Mix", listOf(sp1, loc1), 1)

        assertEquals(sp1, plan.stepForward(repeatMode = 1))
        assertEquals(0, plan.index)
        assertEquals(loc1, plan.stepBackward(repeatMode = 1))
        assertEquals(1, plan.index)
        assertEquals(sp1, plan.stepBackward(repeatMode = 0))
        assertNull(plan.stepBackward(repeatMode = 0))
    }
}
