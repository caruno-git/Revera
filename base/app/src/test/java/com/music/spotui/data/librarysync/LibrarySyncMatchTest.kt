package com.music.spotui.data.librarysync

import org.junit.Assert.*
import org.junit.Test

class LibrarySyncMatchTest {
    private val source = SourceTrack("spotify:track:a", "Song - 2011 Remaster", "song", "Artist", "spotify:album:a", "Album", 180_000, true)
    private fun candidate(title: String = "Song", artist: String = "Artist", duration: Long = 180_000, explicit: Boolean? = true, playable: Boolean = true) =
        SyncCandidate("ytmusic:track:a", title, artist, duration, "ytmusic:album:a", "Album", explicit, playable)
    @Test fun `remaster may fall back to the original recording`() {
        assertNotNull(LibrarySyncMatch.choose(source, listOf(candidate())))
    }
    @Test fun `rejects covers live versions wrong artists explicit mismatches and unavailable tracks`() {
        listOf(candidate("Song (Live)"), candidate("Song (Cover)"), candidate(artist = "Other"),
            candidate(explicit = false), candidate(explicit = null), candidate(playable = false), candidate(duration = 184_000))
            .forEach { assertNull(it.toString(), LibrarySyncMatch.choose(source, listOf(it))) }
    }
    @Test fun `unknown or zero duration never auto matches`() {
        assertNull(LibrarySyncMatch.choose(source.copy(durationMs = 0), listOf(candidate())))
        assertNull(LibrarySyncMatch.choose(source, listOf(candidate(duration = 0))))
    }
    @Test fun `prefix reconciliation preserves intentional duplicate occurrences`() {
        assertTrue(LibrarySyncEngine.isPrefix(listOf("a", "a"), listOf("a", "a", "b")))
        assertFalse(LibrarySyncEngine.isPrefix(listOf("a", "b"), listOf("a", "a", "b")))
        assertFalse(LibrarySyncEngine.isPrefix(listOf("a", "a", "a"), listOf("a", "a")))
    }
    @Test fun `archive rejects a mapping into the wrong provider`() {
        val job = SyncJob(source = "spotify", target = "ytmusic", sourceAccount = "s", targetAccount = "y")
        val archive = SyncArchive(job = job, tracks = listOf(source), playlists = emptyList(), items = emptyList(),
            mappings = listOf(TrackMapping(source.sourceId, "spotify:track:wrong", "EXACT_ALBUM", "RESOLVED")), albums = emptyList(), operations = emptyList())
        assertThrows(IllegalArgumentException::class.java) { archive.validate() }
    }
}
