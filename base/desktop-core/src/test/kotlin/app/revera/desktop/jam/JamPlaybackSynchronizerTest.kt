/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.RecordingDesktopLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class JamPlaybackSynchronizerTest {

    @Test
    fun `drift inside 150ms deadband keeps sync multiplier at 1_0f and avoids seeks`() = runTest {
        var nowMs = 10_000L
        val track = sampleTrack("spotify:track:sync1")
        val bridge = FakeJamPlaybackBridge(
            state = DesktopPlaybackState(
                currentTrack = track,
                isPlaying = true,
                positionMs = 30_120L,
                durationMs = 200_000L,
            ),
        )
        val sync = JamPlaybackSynchronizer(
            scope = backgroundScope,
            playbackBridge = bridge,
            logger = RecordingDesktopLogger(),
            clockMs = { nowMs },
        )
        sync.start(useServerClockDelta = false)

        sync.onTargetUpdated(
            JamSyncTarget(
                trackUri = track.uri,
                title = track.title,
                artist = track.artist,
                durationMs = 200_000L,
                positionMs = 30_000L,
                serverTimestampMs = nowMs,
                isPlaying = true,
                revision = 1L,
            ),
            observedAtMs = nowMs,
        )

        assertEquals(1.0f, bridge.lastRateMultiplier, 0.0001f)
        assertEquals("Synced", sync.status.value.statusText)
        assertEquals(120L, sync.status.value.driftMs)
        assertTrue(bridge.seekCalls.isEmpty())

        bridge.state = bridge.state.copy(positionMs = 29_860L)
        sync.reconcileTick()
        assertEquals(1.0f, bridge.lastRateMultiplier, 0.0001f)
        assertEquals("Synced", sync.status.value.statusText)
        assertTrue(bridge.seekCalls.isEmpty())
        sync.stop()
    }

    @Test
    fun `moderate drift nudges sync rate within 0_98 to 1_02 and respects remote tv seek threshold`() = runTest {
        val nowMs = 20_000L
        val track = sampleTrack("spotify:track:sync2")
        val bridge = FakeJamPlaybackBridge(
            state = DesktopPlaybackState(
                currentTrack = track,
                isPlaying = true,
                positionMs = 50_300L,
                durationMs = 200_000L,
            ),
        )
        val sync = JamPlaybackSynchronizer(
            scope = backgroundScope,
            playbackBridge = bridge,
            logger = RecordingDesktopLogger(),
            clockMs = { nowMs },
        )
        sync.start(useServerClockDelta = false)

        // Local is +300ms ahead -> slows slightly within 0.98..1.00.
        sync.onTargetUpdated(
            JamSyncTarget(
                trackUri = track.uri,
                title = track.title,
                artist = track.artist,
                durationMs = 200_000L,
                positionMs = 50_000L,
                serverTimestampMs = nowMs,
                isPlaying = true,
                revision = 1L,
            ),
            observedAtMs = nowMs,
        )
        assertTrue(bridge.lastRateMultiplier in 0.98f..0.999f, "Expected slowdown, got ${bridge.lastRateMultiplier}")
        assertTrue(bridge.seekCalls.isEmpty())
        assertEquals("Adjusting (300ms)", sync.status.value.statusText)

        // Local is -300ms behind -> speeds up slightly within 1.00..1.02.
        bridge.state = bridge.state.copy(positionMs = 49_700L)
        sync.reconcileTick()
        assertTrue(bridge.lastRateMultiplier in 1.001f..1.02f, "Expected speedup, got ${bridge.lastRateMultiplier}")
        assertTrue(bridge.seekCalls.isEmpty())

        // At +950ms drift with remote Spotify TV active (threshold 1100ms), stay in rate nudge without seeking.
        bridge.remoteTvActive = true
        bridge.state = bridge.state.copy(positionMs = 50_950L)
        sync.reconcileTick()
        assertTrue(bridge.seekCalls.isEmpty())
        assertEquals(0.98f, bridge.lastRateMultiplier, 0.0001f)
        sync.stop()
    }

    @Test
    fun `large drift triggers hard seek and honors 2500ms cooldown`() = runTest {
        var nowMs = 50_000L
        val track = sampleTrack("spotify:track:sync3")
        val bridge = FakeJamPlaybackBridge(
            state = DesktopPlaybackState(
                currentTrack = track,
                isPlaying = true,
                positionMs = 61_200L,
                durationMs = 240_000L,
            ),
        )
        val sync = JamPlaybackSynchronizer(
            scope = backgroundScope,
            playbackBridge = bridge,
            logger = RecordingDesktopLogger(),
            clockMs = { nowMs },
        )
        sync.start(useServerClockDelta = false)

        sync.onTargetUpdated(
            JamSyncTarget(
                trackUri = track.uri,
                title = track.title,
                artist = track.artist,
                durationMs = 240_000L,
                positionMs = 60_000L,
                serverTimestampMs = nowMs,
                isPlaying = true,
                revision = 1L,
            ),
            observedAtMs = nowMs,
        )

        assertEquals(listOf(60_000L), bridge.seekCalls)
        assertEquals(1.0f, bridge.lastRateMultiplier, 0.0001f)
        assertEquals("Resynced", sync.status.value.statusText)

        // 1000ms later (< 2500ms cooldown) still 1200ms off: must NOT seek again yet.
        nowMs += 1_000L
        bridge.state = bridge.state.copy(positionMs = 62_200L)
        sync.reconcileTick()
        assertEquals(1, bridge.seekCalls.size)

        // 1600ms later (total 2600ms >= 2500ms cooldown): hard seek executes again.
        nowMs += 1_600L
        bridge.state = bridge.state.copy(positionMs = 63_800L)
        sync.reconcileTick()
        assertEquals(2, bridge.seekCalls.size)
        assertEquals(62_600L, bridge.seekCalls.last())
        sync.stop()
    }

    @Test
    fun `ad track pauses local mirror without calling playTrack`() = runTest {
        val nowMs = 15_000L
        val bridge = FakeJamPlaybackBridge(
            state = DesktopPlaybackState(
                currentTrack = sampleTrack("spotify:track:music"),
                isPlaying = true,
                positionMs = 12_000L,
                durationMs = 180_000L,
            ),
        )
        val sync = JamPlaybackSynchronizer(
            scope = backgroundScope,
            playbackBridge = bridge,
            logger = RecordingDesktopLogger(),
            clockMs = { nowMs },
        )
        sync.start(useServerClockDelta = true)

        sync.onTargetUpdated(
            JamSyncTarget(
                trackUri = "spotify:ad:promo99",
                title = "Advertisement",
                artist = "Sponsor",
                durationMs = 30_000L,
                positionMs = 2_000L,
                serverTimestampMs = nowMs,
                isPlaying = true,
                isAd = true,
            ),
            observedAtMs = nowMs,
        )

        assertEquals(1, bridge.pauseCount)
        assertTrue(bridge.playCalls.isEmpty())
        assertEquals(1.0f, bridge.lastRateMultiplier, 0.0001f)
        assertEquals("Host playing ad", sync.status.value.statusText)
        sync.stop()
    }

    @Test
    fun `track change forwards isrc and queue and stop restores rate and listen sync`() = runTest {
        val nowMs = 30_000L
        val bridge = FakeJamPlaybackBridge(state = DesktopPlaybackState())
        val sync = JamPlaybackSynchronizer(
            scope = backgroundScope,
            playbackBridge = bridge,
            logger = RecordingDesktopLogger(),
            clockMs = { nowMs },
        )
        sync.start(useServerClockDelta = false)
        assertEquals(listOf(true), bridge.listenSyncSuppressedCalls)

        sync.onTargetUpdated(
            JamSyncTarget(
                trackUri = "spotify:track:abc123",
                isrc = "USRC17607839",
                title = "Song A",
                artist = "Artist A",
                album = "Album A",
                coverUrl = "https://i.scdn.co/image/cover1",
                durationMs = 210_000L,
                positionMs = 14_500L,
                serverTimestampMs = nowMs,
                isPlaying = true,
                queue = listOf(
                    JamQueueItem(trackUri = "spotify:track:next1", title = "Song B", artist = "Artist B"),
                    JamQueueItem(trackUri = "spotify:track:next2", title = "Song C", artist = "Artist C"),
                ),
                revision = 1L,
            ),
            observedAtMs = nowMs,
        )

        assertEquals(1, bridge.playCalls.size)
        val (playedTrack, playedQueue, startPos) = bridge.playCalls.single()
        assertEquals("spotify:track:abc123", playedTrack.uri)
        assertEquals("USRC17607839", playedTrack.isrc)
        assertEquals(14_500L, startPos)
        assertEquals(3, playedQueue.size)

        sync.stop()
        assertEquals(1.0f, bridge.lastRateMultiplier, 0.0001f)
        assertEquals(listOf(true, false), bridge.listenSyncSuppressedCalls)
    }

    @Test
    fun `cluster observer parses plain json gzipped base64 dealer frames and base62 track ids`() {
        val clusterJson = """
            {
              "cluster": {
                "active_device_id": "host-dev-1",
                "timestamp": "1700000005000",
                "player_state": {
                  "timestamp": "1700000005000",
                  "position_as_of_timestamp": "42500",
                  "duration": "195000",
                  "is_playing": true,
                  "is_paused": false,
                  "playback_speed": 1.0,
                  "track": {
                    "uri": "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
                    "metadata": {
                      "title": "Never Gonna Give You Up",
                      "artist_name": "Rick Astley",
                      "artist_name:1": "Featured Guest",
                      "album_title": "Whenever You Need Somebody",
                      "image_large_url": "spotify:image:ab67616d0000b273123456"
                    }
                  },
                  "next_tracks": [
                    {
                      "uri": "spotify:track:nextTrack1",
                      "metadata": {
                        "title": "Up Next",
                        "artist_name": "Next Artist"
                      }
                    },
                    {
                      "uri": "spotify:delimiter",
                      "metadata": {}
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val plainObj = Json.parseToJsonElement(clusterJson).jsonObject
        val plain = SpotifyClusterObserver.parseClusterJson(plainObj, observedAtMs = 1_700_000_005_100L)
        assertNotNull(plain)
        assertEquals("host-dev-1", plain?.activeDeviceId)
        assertEquals("spotify:track:4cOdK2wGLETKBW3PvgPWqT", plain?.trackUri)
        assertEquals("Never Gonna Give You Up", plain?.title)
        assertEquals("Rick Astley, Featured Guest", plain?.artist)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273123456", plain?.coverUrl)
        assertEquals(42_500L, plain?.positionMs)
        assertEquals(195_000L, plain?.durationMs)
        assertTrue(plain?.isPlaying == true)
        assertFalse(plain?.isPaused == true)
        assertFalse(plain?.isAd == true)
        assertEquals(1, plain?.nextTracks?.size)

        // Wrap identical cluster JSON inside gzipped Base64 Dealer WebSocket frame.
        val gzipBytes = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { gz ->
                gz.write(clusterJson.toByteArray(StandardCharsets.UTF_8))
            }
            out.toByteArray()
        }
        val b64 = Base64.getEncoder().encodeToString(gzipBytes)
        val dealerFrame = """
            {
              "type": "message",
              "uri": "hm://connect-state/v1/cluster",
              "headers": { "Transfer-Encoding": "gzip" },
              "payloads": ["$b64"]
            }
        """.trimIndent()
        val decompressed = SpotifyClusterObserver.parseDealerFrame(dealerFrame, observedAtMs = 1_700_000_005_200L)
        assertNotNull(decompressed)
        assertEquals(plain?.trackUri, decompressed?.trackUri)
        assertEquals(plain?.positionMs, decompressed?.positionMs)
        assertEquals(plain?.artist, decompressed?.artist)

        val hex = SpotifyClusterObserver.spotifyIdToHex32("4cOdK2wGLETKBW3PvgPWqT")
        assertNotNull(hex)
        assertEquals(32, hex?.length)
        assertTrue(hex?.all { it in '0'..'9' || it in 'a'..'f' } == true)
    }

    @Test
    fun `buildHobsDeviceId appends unique per-instance suffix within 40 characters`() {
        val rawId = "12345678-90ab-cdef-1234-567890abcdef-extra-long"
        val ids = (1..8).map { SpotifyClusterObserver.buildHobsDeviceId(rawId) }
        assertTrue(ids.all { it.startsWith("hobs_") && it.length <= 40 })
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `soundcloud uris map to EXTENSION track source in protocol and synchronizer`() = runTest {
        val item = JamQueueItem(
            trackUri = "soundcloud:track:987654",
            title = "SC Track",
            artist = "SC Artist",
            durationMs = 180_000L,
        )
        assertEquals(DesktopTrackSource.EXTENSION, item.toDesktopAudioTrack().source)

        val nowMs = 10_000L
        val bridge = FakeJamPlaybackBridge(state = DesktopPlaybackState())
        val sync = JamPlaybackSynchronizer(
            scope = backgroundScope,
            playbackBridge = bridge,
            logger = RecordingDesktopLogger(),
            clockMs = { nowMs },
        )
        sync.start(useServerClockDelta = false)
        sync.onTargetUpdated(
            JamSyncTarget(
                trackUri = "soundcloud:track:987654",
                title = "SC Track",
                artist = "SC Artist",
                durationMs = 180_000L,
                positionMs = 5_000L,
                serverTimestampMs = nowMs,
                isPlaying = true,
                revision = 1L,
            ),
            observedAtMs = nowMs,
        )
        assertEquals(1, bridge.playCalls.size)
        assertEquals(DesktopTrackSource.EXTENSION, bridge.playCalls.single().first.source)
        sync.stop()
    }

    private fun sampleTrack(uri: String): DesktopAudioTrack = DesktopAudioTrack(
        id = uri.substringAfterLast(':'),
        uri = uri,
        title = "Sample Track",
        artist = "Sample Artist",
        durationMs = 200_000L,
        source = DesktopTrackSource.SPOTIFY_WEB,
    )

    private class FakeJamPlaybackBridge(
        var state: DesktopPlaybackState,
    ) : DesktopJamPlaybackBridge {
        val playCalls = ArrayList<Triple<DesktopAudioTrack, List<DesktopAudioTrack>, Long>>()
        val seekCalls = ArrayList<Long>()
        val listenSyncSuppressedCalls = ArrayList<Boolean>()
        var pauseCount: Int = 0
        var resumeCount: Int = 0
        var lastRateMultiplier: Float = 1.0f
        var remoteTvActive: Boolean = false

        override fun currentState(): DesktopPlaybackState = state

        override fun playTrack(track: DesktopAudioTrack, queue: List<DesktopAudioTrack>, positionMs: Long) {
            playCalls += Triple(track, queue, positionMs)
            state = state.copy(currentTrack = track, queue = queue, positionMs = positionMs, isPlaying = true)
        }

        override fun pause() {
            pauseCount++
            state = state.copy(isPlaying = false)
        }

        override fun resume() {
            resumeCount++
            state = state.copy(isPlaying = true)
        }

        override fun seekTo(positionMs: Long) {
            seekCalls += positionMs
            state = state.copy(positionMs = positionMs)
        }

        override fun next() = Unit

        override fun previous() = Unit

        override fun enqueue(track: DesktopAudioTrack) = Unit

        override fun setSyncRateMultiplier(multiplier: Float) {
            lastRateMultiplier = multiplier
        }

        override fun setListenSyncSuppressed(suppressed: Boolean) {
            listenSyncSuppressedCalls += suppressed
        }

        override fun isRemoteSpotifyTvActive(): Boolean = remoteTvActive
    }
}
