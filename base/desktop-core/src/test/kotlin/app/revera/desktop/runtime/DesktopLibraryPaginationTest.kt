/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Page
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class DesktopLibraryPaginationTest {

    @Test
    fun fetchAllIndexedPagesLoadsOverTwoThousandLikedSongsInExactOrder() = runBlocking {
        val totalTracks = 2_150
        val allTracks = (0 until totalTracks).map { idx -> "spotify:track:track_${idx.toString().padStart(4, '0')}" }
        val batchSizes = CopyOnWriteArrayList<Int>()

        val (loaded, reportedTotal) = DesktopLibraryRemoteLoaders.fetchAllIndexedPages(
            pageSize = 100,
            maxItems = DesktopLibraryRemoteLoaders.MAX_PAGINATED_TRACKS,
            onBatch = { accumulated, _ -> batchSizes += accumulated.size },
        ) { offset, limit ->
            val end = (offset + limit).coerceAtMost(allTracks.size)
            val slice = if (offset < allTracks.size) allTracks.subList(offset, end) else emptyList()
            Page(
                items = slice,
                offset = offset,
                total = totalTracks,
                nextOffset = end.takeIf { slice.isNotEmpty() && it < totalTracks },
            )
        }

        assertEquals(totalTracks, reportedTotal)
        assertEquals(totalTracks, loaded.size)
        assertEquals(allTracks, loaded)
        assertTrue(batchSizes.size >= 4, "Expected progressive batch callbacks for 2150 items, got $batchSizes")
        assertEquals(totalTracks, batchSizes.last())
    }

    @Test
    fun fetchAllIndexedPagesResumesCleanlyFromPreloadedFirstPageAndRespectsMaxItems() = runBlocking {
        val totalTracks = 650
        val allTracks = (0 until totalTracks).map { "item-$it" }
        val firstPage = Page(items = allTracks.subList(0, 100), offset = 0, total = totalTracks, nextOffset = 100)
        val requestedOffsets = CopyOnWriteArrayList<Int>()

        val (loaded, reportedTotal) = DesktopLibraryRemoteLoaders.fetchAllIndexedPages(
            pageSize = 100,
            maxItems = 350,
            firstPage = firstPage,
        ) { offset, limit ->
            requestedOffsets += offset
            val end = (offset + limit).coerceAtMost(allTracks.size)
            val slice = if (offset < allTracks.size) allTracks.subList(offset, end) else emptyList()
            Page(
                items = slice,
                offset = offset,
                total = totalTracks,
                nextOffset = end.takeIf { slice.isNotEmpty() && it < totalTracks },
            )
        }

        assertEquals(totalTracks, reportedTotal)
        assertEquals(350, loaded.size)
        assertEquals(allTracks.take(350), loaded)
        assertTrue(0 !in requestedOffsets, "First page must not be re-fetched when supplied")
    }

    @Test
    fun fetchAllSequentialPagesLoadsAllPagesAndStopsOnNonAdvancingNextOffset() = runBlocking {
        val allTracks = (0 until 260).map { "ytm-$it" }

        val (loaded, total) = DesktopLibraryRemoteLoaders.fetchAllSequentialPages(pageSize = 100) { offset, limit ->
            val end = (offset + limit).coerceAtMost(allTracks.size)
            val slice = if (offset < allTracks.size) allTracks.subList(offset, end) else emptyList()
            Page(
                items = slice,
                offset = offset,
                total = allTracks.size,
                nextOffset = end.takeIf { slice.isNotEmpty() && it < allTracks.size },
            )
        }

        assertEquals(260, total)
        assertEquals(allTracks, loaded)

        val (guarded, _) = DesktopLibraryRemoteLoaders.fetchAllSequentialPages(pageSize = 100) { offset, _ ->
            Page(items = listOf("only"), offset = offset, total = 500, nextOffset = offset)
        }
        assertEquals(listOf("only"), guarded)
    }
}
