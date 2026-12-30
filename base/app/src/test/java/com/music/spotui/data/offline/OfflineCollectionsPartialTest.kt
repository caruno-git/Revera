/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline

import android.app.Application
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A playlist a page of which failed: the songs it misses are not gone from the list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OfflineCollectionsPartialTest {
    private val uri = "spotify:playlist:partialtest"
    private fun page(songs: Int, complete: Boolean = true, partial: Boolean = false) = ContextPageModel(
        uri = uri, type = "playlist", name = "List", coverUri = "", complete = complete, partial = partial,
        tracks = (1..songs).map { SongsModel(id = it, title = "s$it", album = "", singer = "", coverUri = "", url = "spotify:track:$it", spotifyTrackId = "$it") })

    @After fun forget() { OfflineCollections.collections.remove(uri) }

    @Test fun aDownloadedListKeepsItsSongsWhenAPageOfItFailed() {
        val downloaded = OfflineCollection(uri, "playlist", "List", (1..600).map { "$it" }.toSet(), syncedAt = 1)
        OfflineCollections.collections[uri] = downloaded
        OfflineCollections.sync(page(200, partial = true))
        assertEquals(downloaded, OfflineCollections.collections[uri])
    }

    @Test fun onlyAListReadToItsEndIsWhole() {
        assertTrue(page(200).whole)
        assertFalse(page(200, partial = true).whole)
        assertFalse(page(200, complete = false).whole)
    }

    @Test fun theFullerListStaysOnScreen() {
        assertTrue("a page failed", page(600).isFullerThan(page(200, partial = true)))
        assertTrue("still loading", page(600).isFullerThan(page(100, complete = false)))
        assertFalse("songs really left the list", page(600).isFullerThan(page(599)))
        assertFalse("the list it is read into, never to be completed", page(300, complete = false).isFullerThan(page(200, partial = true)))
        assertFalse(page(200).isFullerThan(page(200, partial = true)))
    }
}
