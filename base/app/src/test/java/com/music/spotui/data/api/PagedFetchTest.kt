/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.api

import app.myspoti.api.Page
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PagedFetchTest {
    /** Rows [offset, offset + size) of a [total]-row list, as the Spotify layer pages it. */
    private fun page(offset: Int, size: Int, total: Int): Page<Int> {
        val end = minOf(total, offset + size)
        return Page((offset until end).toList(), offset, total, end.takeIf { it > offset && it < total })
    }

    @Test fun pagesComeInOrderFourAtATime() = runBlocking {
        val total = 523
        val running = AtomicInteger(); var most = 0
        val batches = mutableListOf<Int>()
        val all = PagedFetch.inOrder(page(0, 50, total), total, 50, fetch = { o ->
            most = maxOf(most, running.incrementAndGet())
            delay((50 - o % 50 + (o / 50) * 7 % 13).toLong()) // answers out of order
            running.decrementAndGet()
            page(o, 50, total)
        }, onBatch = { batches += it.size })
        assertEquals((0 until total).toList(), all)
        assertTrue("at most 4 at a time, saw $most", most in 2..4)
        // The first page, then one update per round of four: 1 + ceil(10 / 4).
        assertEquals(listOf(50, 250, 450, 523), batches)
    }

    @Test fun aLostRequestIsAskedAgain() = runTest {
        var asked = 0
        val page = PagedFetch.retried { if (++asked < 3) throw java.io.IOException("no signal") else page(100, 50, 300) }
        assertEquals((100 until 150).toList(), page.getOrThrow().items)
        assertEquals(3, asked)
        assertEquals(2_500L, currentTime)
    }

    @Test fun aRequestThatKeepsFailingEnds() = runTest {
        var asked = 0
        assertTrue(PagedFetch.retried<Int> { asked++; throw java.io.IOException("offline") }.isFailure)
        assertEquals(3, asked)
    }

    @Test fun aRequestThatTimesOutIsAFailureAndAListNoLongerAskedForEnds() = runTest {
        // A timeout is a CancellationException too: it must not end the list's own reading.
        assertTrue(PagedFetch.retried(listOf(10L)) { withTimeout(5) { delay(1_000) } }.isFailure)
        var asked = 0
        val job = launch { PagedFetch.retried { asked++; throw java.io.IOException("offline") } }
        runCurrent(); job.cancel(); advanceUntilIdle()
        assertEquals(1, asked)
    }

    @Test fun aShortFirstPageIsTheWholeList() = runBlocking {
        var asked = 0
        val all = PagedFetch.inOrder(page(0, 50, 30), total = 400, pageSize = 50, fetch = { asked++; page(0, 0, 0) })
        assertEquals(30, all.size); assertEquals(0, asked)
    }

    @Test fun pagesWithDroppedRowsStillReadToTheEnd() = runBlocking {
        // Rows of an unknown kind are dropped: every page keeps fewer items than it read (reported:
        // a 344-row library stopped after its first page).
        fun thinned(o: Int) = page(o, 50, 344).let { it.copy(items = it.items.filter { i -> i % 5 != 0 }) }
        val all = PagedFetch.inOrder(thinned(0), total = 344, pageSize = 50, fetch = { o -> thinned(o) })
        assertEquals((0 until 344).filter { it % 5 != 0 }, all)
    }

    @Test fun aListShorterThanItsTotalStops() = runBlocking {
        val all = PagedFetch.inOrder(page(0, 50, 120), total = 1000, pageSize = 50, fetch = { o -> page(o, 50, 120) })
        assertEquals((0 until 120).toList(), all)
    }
}
