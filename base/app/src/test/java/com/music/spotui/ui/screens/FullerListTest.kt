package com.music.spotui.ui.screens

import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** A song picked in a sorted list that is still loading: the order sent holds the whole list. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FullerListTest {
    private fun page(vararg titles: String, complete: Boolean, uri: String = "spotify:playlist:p") = ContextPageModel(
        uri = uri, type = "playlist", name = "List", coverUri = "", complete = complete,
        tracks = titles.map { SongsModel(id = it.hashCode(), title = it, album = "", singer = "", coverUri = "", url = "spotify:track:$it", spotifyTrackId = it) })
    private val started = page("m", "c", complete = false)

    @Test fun theSongsThatComeLaterAreSortedInWithTheFirst() = runTest {
        val pages = flow {
            emit(Response.Success(started)); delay(2_000)
            emit(Response.Success(page("m", "c", "a", complete = false))); delay(2_000)
            emit(Response.Success(page("m", "c", "a", "k", complete = true)))
        }
        val list = fullerList(started, pages)
        assertEquals(listOf("a", "c", "k", "m"), TrackOrder(TrackSort.TITLE).apply(list.tracks).map { it.title })
        assertEquals(4_000L, currentTime)
    }

    @Test fun aListReadInFullWaitsForNothing() = runTest {
        val whole = page("m", complete = true)
        assertSame(whole, fullerList(whole, flow { awaitCancellation() }))
    }

    @Test fun aNewerPickMeanwhileWins() = runTest {
        var picks = 1
        val whole = page("m", "c", "a", complete = true)
        val pages = flow { delay(1_000); emit(Response.Success(whole)) }
        assertSame(whole, fullerListIfStillAsked(started, pages) { picks })
        val first = async { fullerListIfStillAsked(started, pages) { picks } }
        delay(500); picks++
        val second = async { fullerListIfStillAsked(started, pages) { picks } }
        assertNull(first.await())
        assertSame(whole, second.await())
    }

    @Test fun aListThatDoesNotComeInPlaysAsFarAsItGot() = runTest {
        assertSame(started, fullerList(started, flow { awaitCancellation() }, waitMs = 5_000))
        assertEquals(5_000L, currentTime)
        assertSame(started, fullerList(started, flowOf(Response.Error("offline"))))
        assertSame("another list's page", started, fullerList(started, flowOf(Response.Success(page("x", complete = true, uri = "spotify:playlist:other")))))
    }
}
