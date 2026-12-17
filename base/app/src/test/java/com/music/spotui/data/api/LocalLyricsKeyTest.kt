package com.music.spotui.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LocalLyricsKeyTest {
    private val studio = LyricsApi.Track("", "Song", "Artist", "Studio", 180000)

    @Test fun versionsDoNotShareLyrics() {
        assertNotEquals(studio.key, studio.copy(album = "Live").key)
        assertNotEquals(studio.key, studio.copy(durationMs = 240000).key)
        assertNotEquals(studio.copy(artist = "Artist, B").key, studio.copy(artist = "Artist, C").key)
    }

    @Test fun knownCatalogIdRemainsStable() {
        assertEquals("catalog-id", studio.copy(trackId = "catalog-id").key)
    }

    @Test fun ytmRecordingKeepsItsLyricsWhenThePlayerReportsItsExactDuration() {
        val track = studio.copy(offlineKey = "ytm-rymYToIEL9o", durationMs = 238000)
        assertEquals("ytmusic:track:rymYToIEL9o", track.key)
        assertEquals(track.key, track.copy(durationMs = 237821).key)
        assertNotEquals(track.key, track.copy(offlineKey = "ytm-oTiuKwepOhc").key)
    }
}
