package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Queue
import app.myspoti.spotify.PageRecoveryRules.PageBack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PageRecoveryRulesTest {
    @Test fun aMirroringPagePlaysNothingAfterOurReload() {
        assertFalse(PageRecoveryRules.playsAfterOwnReload(mirrored = true))
        assertTrue(PageRecoveryRules.playsAfterOwnReload(mirrored = false))
    }

    @Test fun theMirrorsPlayIsNoPickBeforeAnAd() {
        assertFalse(PageRecoveryRules.keepsPickBeforeAd(mirrored = true))
        assertTrue(PageRecoveryRules.keepsPickBeforeAd(mirrored = false))
    }

    @Test fun aPageBackWhileMirroringResumesNothing() {
        // Log seen: a pick held, the song before the ad lost, the reload ours but over by then.
        assertEquals(PageBack.MIRROR, PageRecoveryRules.pageBack(ownReload = false, mirrored = true, pickHeld = true, lost = true, intent = true))
        assertEquals(PageBack.MIRROR, PageRecoveryRules.pageBack(ownReload = true, mirrored = true, pickHeld = false, lost = true, intent = false))
    }

    @Test fun aPageBackOnSpotifyAloneIsUnchanged() {
        assertEquals(PageBack.NOTHING, PageRecoveryRules.pageBack(ownReload = true, mirrored = false, pickHeld = true, lost = true, intent = true))
        assertEquals(PageBack.PICK, PageRecoveryRules.pageBack(ownReload = false, mirrored = false, pickHeld = true, lost = true, intent = true))
        assertEquals(PageBack.RESUME, PageRecoveryRules.pageBack(ownReload = false, mirrored = false, pickHeld = false, lost = true, intent = true))
        assertEquals(PageBack.INTENT, PageRecoveryRules.pageBack(ownReload = false, mirrored = false, pickHeld = false, lost = false, intent = true))
        assertEquals(PageBack.NOTHING, PageRecoveryRules.pageBack(ownReload = false, mirrored = false, pickHeld = false, lost = false, intent = false))
    }

    @Test fun theUsersQueueIsAddedAgainAfterOurReload() {
        val q = listOf("t:a", "t:b", "t:c")
        // Played on from the queue's first song: the others come again, in their order.
        assertEquals(listOf("t:b", "t:c"), PageRecoveryRules.requeued(q, playing = "t:a", has = emptySet()))
        // Another song played on (not from the queue): all of it.
        assertEquals(q, PageRecoveryRules.requeued(q, playing = "t:x", has = emptySet()))
        // What the new page lists already is not added twice.
        assertEquals(listOf("t:c"), PageRecoveryRules.requeued(q, playing = "t:a", has = setOf("t:b")))
        assertEquals(emptyList<String>(), PageRecoveryRules.requeued(q, playing = "t:c", has = emptySet()))
    }

    @Test fun aJustLoadedPageReportsABlankQueue() {
        fun track(uri: String) = NowPlaying(ItemKind.TRACK, uri, null, uri, emptyList(), null, null, 0)
        assertTrue(PageRecoveryRules.isBlankQueue(Queue(null, emptyList(), emptyList())))
        assertFalse(PageRecoveryRules.isBlankQueue(Queue(track("t:a"), emptyList(), emptyList())))
        assertFalse(PageRecoveryRules.isBlankQueue(Queue(null, listOf(track("t:a")), emptyList())))
        assertFalse(PageRecoveryRules.isBlankQueue(Queue(null, emptyList(), listOf(track("t:a")))))
    }

    @Test fun restoredSongsGoBeforeTheListsOwnNextSong() {
        fun track(uri: String) = NowPlaying(ItemKind.TRACK, uri, null, uri, emptyList(), null, null, 0)
        val queued = listOf(track("t:q1"), track("t:q2"))
        val nextUp = listOf(track("t:n1"), track("t:n2"))
        
        // still queued songs, restored ones play after the current song, before them
        assertEquals("t:q1", PageRecoveryRules.queueHead(queued, nextUp)?.uri)
        
        // none queued (a play just reset the queue), before the list's own next song, not the tail
        assertEquals("t:n1", PageRecoveryRules.queueHead(emptyList(), nextUp)?.uri)
        assertEquals(null, PageRecoveryRules.queueHead(emptyList(), emptyList())?.uri)
    }

    @Test fun aQueuedOnwardSongPlaysFromTheRestoredQueue() {
        val queued = listOf("t:b", "t:c")
        
        // the song after the stuck one is the users queued song, played from the restored queue
        assertTrue(PageRecoveryRules.playsQueuedOnward(queued, onward = "t:b", repeatTrack = false, pickHeld = false))
        
        // a song of the list itself (or none) plays as before
        assertFalse(PageRecoveryRules.playsQueuedOnward(queued, onward = "t:x", repeatTrack = false, pickHeld = false))
        assertFalse(PageRecoveryRules.playsQueuedOnward(queued, onward = null, repeatTrack = false, pickHeld = false))
        
        // repeat one and a pick made during the ad decide instead
        assertFalse(PageRecoveryRules.playsQueuedOnward(queued, onward = "t:b", repeatTrack = true, pickHeld = false))
        assertFalse(PageRecoveryRules.playsQueuedOnward(queued, onward = "t:b", repeatTrack = false, pickHeld = true))
    }

    @Test fun aRestoredOccurrenceDoesNotRemoveEveryDuplicateFromTheQueue() {
        val q = listOf("t:a", "t:b", "t:b", "t:c")
        assertEquals(listOf("t:b", "t:c"), PageRecoveryRules.requeued(q, playing = "t:a", has = listOf("t:b")))
        assertEquals(listOf("t:c"), PageRecoveryRules.requeued(q, playing = "t:a", has = listOf("t:b", "t:b")))
        assertEquals(listOf("t:b", "t:b", "t:c"), PageRecoveryRules.requeued(q, playing = "t:a", has = emptyList()))
    }
}
