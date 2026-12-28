/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ArtistRef
import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.host.DesktopSpotifyTvBridgeScript
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopSpotifyTvQueueMetadataTest {

    @Test
    fun enrichesUnresolvedSpotifyTvQueueItemsFromSeedAndExistingQueueWithoutBurningWidevineLicenses() {
        val script = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT
        assertTrue(script.contains("warmQueueMeta"), "Direct Spotify TV engine must prefetch visible queue metadata")
        assertTrue(
            script.contains("batch.map(u => fetchMediaEntry(mse, u)"),
            "Visible queue metadata prefetch must only call track-playback/v1/media without mse.preload/load",
        )

        val currentNp = NowPlaying(
            kind = ItemKind.TRACK,
            uri = "spotify:track:t1",
            uid = "t1",
            name = "Unknown Track",
            artists = emptyList(),
            album = null,
            imageUrl = null,
            durationMs = 0L,
        )
        val unresolvedNext3 = NowPlaying(
            kind = ItemKind.TRACK,
            uri = "spotify:track:t3",
            uid = "t3",
            name = "Unknown Track",
            artists = emptyList(),
            album = null,
            imageUrl = null,
            durationMs = 0L,
        )
        val unresolvedQueued4 = NowPlaying(
            kind = ItemKind.TRACK,
            uri = "spotify:track:t4",
            uid = "t4",
            name = "Unknown Track",
            artists = emptyList(),
            album = null,
            imageUrl = null,
            durationMs = 0L,
            provider = "queue",
        )
        val resolvedNext2 = NowPlaying(
            kind = ItemKind.TRACK,
            uri = "spotify:track:t2",
            uid = "t2",
            name = "Warm Track Two",
            artists = listOf(ArtistRef("spotify:artist:a2", "Artist Two")),
            album = null,
            imageUrl = "https://i.scdn.co/image/c2",
            durationMs = 195_000L,
        )

        val seedTracks = listOf(
            DesktopAudioTrack(
                id = "t1",
                uri = "spotify:track:t1",
                title = "Opening Signal",
                artist = "Kino Synth",
                artists = listOf("Kino Synth"),
                primaryArtistUri = "spotify:artist:a1",
                album = "Northern Lights",
                albumUri = "spotify:album:al1",
                durationMs = 210_000L,
                coverUrl = "https://i.scdn.co/image/c1",
                source = DesktopTrackSource.SPOTIFY_WEB,
            ),
            DesktopAudioTrack(
                id = "t3",
                uri = "spotify:track:t3",
                title = "Third Horizon",
                artist = "Rust Wave",
                artists = listOf("Rust Wave"),
                album = "Deep Glass",
                durationMs = 184_000L,
                coverUrl = "https://i.scdn.co/image/c3",
                source = DesktopTrackSource.SPOTIFY_WEB,
            ),
        )
        val priorQueue = listOf(
            DesktopAudioTrack(
                id = "t4",
                uri = "spotify:track:t4",
                title = "Queued From Search",
                artist = "Night Bus",
                artists = listOf("Night Bus"),
                durationMs = 172_000L,
                coverUrl = "https://i.scdn.co/image/c4",
                source = DesktopTrackSource.SPOTIFY_WEB,
            ),
        )

        val remote = PlayerState(
            item = currentNp,
            contextUri = "spotify:playlist:pl1",
            next = resolvedNext2,
            isPaused = false,
            isBuffering = true,
            positionMs = 0L,
            timestampMs = 1_000L,
            speed = 1.0,
            shuffle = false,
            repeat = Repeat.OFF,
            restrictions = PlayerRestrictions(),
        )
        val queue = Queue(
            current = currentNp,
            queued = emptyList(),
            nextUp = listOf(resolvedNext2, unresolvedNext3, unresolvedQueued4),
        )

        val mapped = buildSpotifyTvPlaybackState(
            remote = remote,
            effectiveQueue = queue,
            cur = DesktopPlaybackState(queue = priorQueue),
            dsp = DesktopDspConfig(),
            seedTracks = seedTracks,
        )

        assertEquals("Opening Signal", mapped.currentTrack?.title)
        assertEquals("Kino Synth", mapped.currentTrack?.artist)
        assertEquals(DesktopSlimChromiumAudioHost.PROVIDER_ID, mapped.currentTrack?.sourceExtensionId)
        assertEquals(
            listOf("Opening Signal", "Warm Track Two", "Third Horizon", "Queued From Search"),
            mapped.queue.map { it.title },
        )
        assertEquals("Rust Wave", mapped.queue[2].artist)
        assertEquals("https://i.scdn.co/image/c3", mapped.queue[2].coverUrl)
        assertEquals("Night Bus", mapped.queue[3].artist)
    }
}
