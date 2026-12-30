package com.music.spotui.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryTapsTest {
    private val outbox = LinkedHashMap<String, Boolean>()
    private val taps = LibraryTaps(outbox::get) { uri, saved -> outbox[uri] = saved }
    private fun tap(saved: Boolean, uri: String = A): Long = requireNotNull(taps.tapped(uri, saved, online = true))
    private val timeout = Exception("timeout after 20000 ms: library.add")

    @Test fun aLikeSpotifyDidNotAnswerIsKept() {
        for (error in listOf(timeout, Exception("not ready"), Exception("page reloaded"), java.io.IOException("reset"))) {
            outbox.clear()
            assertEquals(LibraryTaps.Failed.KEPT, taps.failed(A, tap(true), true, error))
            assertEquals(mapOf(A to true), outbox)
        }
    }

    @Test fun aLikeSpotifyRefusedIsUndone() {
        assertEquals(LibraryTaps.Failed.UNDO, taps.failed(A, tap(true), true, Exception("HTTP 404: not found")))
        assertEquals(emptyMap<String, Boolean>(), outbox)
    }

    @Test fun aNewerTapOnTheItemDecides() {
        val like = tap(true)
        val unlike = tap(false)
        assertEquals(LibraryTaps.Failed.REPLACED, taps.failed(A, like, true, timeout))
        assertEquals(emptyMap<String, Boolean>(), outbox)
        assertEquals(LibraryTaps.Failed.KEPT, taps.failed(A, unlike, false, timeout))
        assertEquals(mapOf(A to false), outbox)
    }

    @Test fun aTapOnAnotherItemChangesNothing() {
        val like = tap(true)
        tap(true, "spotify:track:b")
        assertEquals(LibraryTaps.Failed.UNDO, taps.failed(A, like, true, Exception("HTTP 404: not found")))
    }

    @Test fun aTapWaitsBehindTheOneStillKept() {
        assertNull(taps.tapped(A, true, online = false))
        assertNull(taps.tapped(A, false, online = true)) // back online, the like not sent yet
        assertEquals(mapOf(A to false), outbox)
        outbox.clear() // sent
        assertNotNull(taps.tapped(A, true, online = true))
    }

    @Test fun aWriteUnderWayGivesWayToATapMadeOffline() {
        val like = tap(true)
        assertNull(taps.tapped(A, false, online = false))
        assertEquals(LibraryTaps.Failed.REPLACED, taps.failed(A, like, true, timeout))
        assertEquals(mapOf(A to false), outbox)
    }

    private companion object { const val A = "spotify:track:a" }
}
