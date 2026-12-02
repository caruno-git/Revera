package com.music.spotui.data.local

import android.app.Application
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalMusicCollectionsTest {
    private fun track(id: Long, artist: String, album: String, albumId: Long, n: Int = 0) =
        LocalTrack(id, Uri.EMPTY, "Track $id", artist, album, 60000, Uri.EMPTY, trackNo = n, albumId = albumId)

    @Test fun compilationStaysTogetherAndSameNamedRecordsStaySeparate() {
        val a = track(1, "Singer A", "Greatest Hits", 11, 1002)
        val b = track(2, "Singer B", "Greatest Hits", 11, 1001)
        val c = track(3, "Singer C", "Greatest Hits", 12)
        val albums = LocalMusicCollections.albums(listOf(a, b, c), "Unknown album")
        assertEquals(2, albums.size)
        val compilation = albums.single { it.tracks.size == 2 }
        assertEquals(listOf(b, a), compilation.tracks)
        assertEquals(compilation, LocalMusicCollections.album(listOf(a, b, c), compilation.key, "Unknown album"))
        assertNull(LocalMusicCollections.album(listOf(c), compilation.key, "Unknown album"))
    }

    @Test fun artistTagsAreNormalizedAndUntaggedSongsStayReachable() {
        val tracks = listOf(track(1,"Bowie","Low",1), track(2," bowie ","Low",1), track(3,"<unknown>","",0))
        val artists = LocalMusicCollections.artists(tracks, "Unknown artist")
        assertEquals(listOf("Bowie","Unknown artist"), artists.map { it.name })
        assertEquals(2, artists.first().tracks.size)
    }
}
