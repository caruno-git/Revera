package com.music.spotui.extensions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class YtmExtensionLookupTest {
    private val uri = "ytmusic:track:fnZ-34AQTVE"

    @Test fun downloadsAndPlaybackCanAskProvidersWithTheMatchingRecording() = runBlocking {
        val result = YtmExtensionLookup.find(uri, lookup = {
            assertEquals(uri, it)
            "spotify-id"
        }, lookupIsrc = {
            assertEquals("spotify-id", it)
            "US-ABC-12-12345"
        })
        assertEquals("spotify-id", result.spotifyId)
        assertEquals("spotify:track:spotify-id", result.uri)
        assertEquals("USABC1212345", result.isrc)
    }

    @Test fun aTrackMissingFromSpotifyStillReachesProvidersWithItsYtmIdentity() = runBlocking {
        val result = YtmExtensionLookup.find(uri, lookup = { null }, lookupIsrc = { throw AssertionError("no recording to look up") })
        assertNull(result.spotifyId)
        assertNull(result.isrc)
        assertEquals(uri, result.uri)
    }

    @Test fun aCatalogueFailureDoesNotPreventMetadataSearchByExtensions() = runBlocking {
        val result = YtmExtensionLookup.find(uri, lookup = { throw java.io.IOException("offline") })
        assertEquals(uri, result.uri)
        assertNull(result.spotifyId)
    }

    @Test fun cancellationOfAnOldPickStopsItsLookup() = runBlocking {
        try {
            YtmExtensionLookup.find(uri, lookup = { throw CancellationException("new pick") })
            fail("cancellation swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun anUnloadedSpotifyPlayerDoesNotDelayYtmPlayback() = runBlocking {
        val result = YtmExtensionLookup.find(uri,
            lookup = { throw AssertionError("must not wait for Spotify catalogue startup") },
            lookupIsrc = { throw AssertionError("must not wait for Spotify ISRC startup") },
            spotifyReady = false)
        assertEquals(YtmExtensionLookup.Recording(null, null, uri), result)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun playbackBudgetIncludesBothTheRecordingMatchAndItsIsrc() = runTest {
        var cancelled = false
        val result = YtmExtensionLookup.find(uri,
            lookup = { delay(1_000); "spotify-id" },
            lookupIsrc = { try { delay(5_000); "USABC1212345" } finally { cancelled = true } },
            timeoutMs = 1_500)
        assertEquals(1_500L, testScheduler.currentTime)
        assertTrue(cancelled)
        assertEquals(YtmExtensionLookup.Recording(null, null, uri), result)
    }
}
