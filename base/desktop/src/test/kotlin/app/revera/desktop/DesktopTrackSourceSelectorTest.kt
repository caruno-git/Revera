/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.DesktopLosslessAudioResolver
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopSlimChromiumStatus
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.ui.player.buildTrackSourceOptions
import app.revera.desktop.ui.player.canSwitchTrackSource
import app.revera.desktop.ui.player.formatTrackSourceBadgeLabel
import app.revera.desktop.ui.player.resolveEffectiveSelectedSourceId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopTrackSourceSelectorTest {

    private val spotifyTrack = DesktopAudioTrack(
        id = "6yZzK6O3NRSv5TxcQMFmX3",
        uri = "spotify:track:6yZzK6O3NRSv5TxcQMFmX3",
        title = "they'll post it online",
        artist = "overtonight",
        source = DesktopTrackSource.SPOTIFY_WEB,
    )

    private val installedExtensions = listOf(
        DesktopExtensionRecord("ext.qobuz", "Qobuz", "1.0.0", 1, "Community", "Hi-Res", true, false, "h1", listOf("audio.source"), false),
        DesktopExtensionRecord("ext.tidal", "Tidal", "1.0.0", 1, "Community", "FLAC", false, false, "h2", listOf("audio.source"), false),
    )

    @Test
    fun skipsSourceDropdownForLocalFilesOfflineDownloadsAndLiveRadio() {
        assertTrue(canSwitchTrackSource(spotifyTrack))
        assertFalse(canSwitchTrackSource(spotifyTrack.copy(localPath = "C:/Music/song.flac")))
        assertFalse(canSwitchTrackSource(spotifyTrack.copy(isLive = true, source = DesktopTrackSource.LIVE_RADIO)))
    }

    @Test
    fun buildsOptionsForPremiumLinkedUnlinkedAndFreeAccounts() {
        val premiumAuth = DesktopAuthState.Connected(DesktopAccountMode.SPOTIFY, "User", "user", isPremium = true)
        val readyStatus = DesktopLibrespotStatus(nativeAvailable = true, connected = true, premium = true)
        val unlinkedStatus = DesktopLibrespotStatus(nativeAvailable = true, connected = false, premium = false)

        val linkedOptions = buildTrackSourceOptions(
            track = spotifyTrack,
            authState = premiumAuth,
            librespotStatus = readyStatus,
            extensions = installedExtensions,
            audioSourceIds = listOf("ext.qobuz", "ext.tidal"),
            currentOverrideId = null,
            activeSourceName = "Spotify Direct",
        )
        assertEquals(
            listOf(
                null,
                DesktopLibrespotService.PROVIDER_ID,
                DesktopSlimChromiumAudioHost.PROVIDER_ID,
                "ext.qobuz",
                DesktopLosslessAudioResolver.PROVIDER_ID,
                DesktopSoundCloudAudioFallback.PROVIDER_ID,
                DesktopBuiltinAudioResolver.PROVIDER_ID,
            ),
            linkedOptions.map { it.sourceId },
        )
        assertEquals("Direct Spotify CDN · 320 kbps", linkedOptions[1].subtitle)
        assertFalse(linkedOptions[1].requiresLibrespotAuth)
        assertEquals("Spotify TV (128k AAC)", linkedOptions[2].title)
        assertEquals("Qobuz", linkedOptions[3].title)

        val unlinkedOptions = buildTrackSourceOptions(
            track = spotifyTrack,
            authState = premiumAuth,
            librespotStatus = unlinkedStatus,
            extensions = installedExtensions,
            audioSourceIds = listOf("ext.qobuz"),
        )
        assertEquals("Click to authorize 320 kbps", unlinkedOptions[1].subtitle)
        assertTrue(unlinkedOptions[1].requiresLibrespotAuth)

        val freeAuth = DesktopAuthState.Connected(DesktopAccountMode.SPOTIFY, "Free", "free", isPremium = false)
        val freeOptions = buildTrackSourceOptions(
            track = spotifyTrack,
            authState = freeAuth,
            librespotStatus = unlinkedStatus,
            extensions = installedExtensions,
            audioSourceIds = listOf("ext.qobuz"),
            slimChromiumStatus = DesktopSlimChromiumStatus(enabled = true, running = true, ready = true),
            slimChromiumEnabled = true,
        )
        assertEquals(
            listOf(
                null,
                DesktopSlimChromiumAudioHost.PROVIDER_ID,
                "ext.qobuz",
                DesktopLosslessAudioResolver.PROVIDER_ID,
                DesktopSoundCloudAudioFallback.PROVIDER_ID,
                DesktopBuiltinAudioResolver.PROVIDER_ID,
            ),
            freeOptions.map { it.sourceId },
        )
        assertEquals("Spotify TV · 128 kbps AAC", freeOptions[1].subtitle)
        assertTrue(freeOptions[0].subtitle.orEmpty().contains("Spotify TV"))
        // Stale Premium override on a Free account falls back to Auto (null) for checkmark selection.
        assertNull(resolveEffectiveSelectedSourceId(DesktopLibrespotService.PROVIDER_ID, freeOptions))
        assertEquals(
            DesktopSlimChromiumAudioHost.PROVIDER_ID,
            resolveEffectiveSelectedSourceId(DesktopSlimChromiumAudioHost.PROVIDER_ID, freeOptions),
        )
    }

    @Test
    fun formatsSourceBadgeLabelClearlyInWideAndCompactModes() {
        val librespotTrack = spotifyTrack.copy(
            sourceExtensionId = DesktopLibrespotService.PROVIDER_ID,
            streamUrl = "librespot://spotify:track:6yZzK6O3NRSv5TxcQMFmX3",
            codec = "vorbis",
            bitrateKbps = 320,
        )
        assertEquals("Spotify 320 kbps", formatTrackSourceBadgeLabel(librespotTrack, installedExtensions, compact = false))
        assertEquals("Spotify", formatTrackSourceBadgeLabel(librespotTrack, installedExtensions, compact = true))

        val qobuzTrack = spotifyTrack.copy(
            source = DesktopTrackSource.EXTENSION,
            sourceExtensionId = "ext.qobuz",
            codec = "flac",
        )
        assertEquals("Qobuz · FLAC", formatTrackSourceBadgeLabel(qobuzTrack, installedExtensions, compact = false))
        assertEquals("Qobuz", formatTrackSourceBadgeLabel(qobuzTrack, installedExtensions, compact = true))

        val builtinLossless = spotifyTrack.copy(
            source = DesktopTrackSource.EXTENSION,
            sourceExtensionId = DesktopLosslessAudioResolver.PROVIDER_ID,
            codec = "flac",
            bitDepth = 24,
        )
        assertEquals("Hi-Fi · 24-bit FLAC", formatTrackSourceBadgeLabel(builtinLossless, installedExtensions, compact = false))
        assertEquals("Hi-Fi", formatTrackSourceBadgeLabel(builtinLossless, installedExtensions, compact = true))

        val builtinYtm = spotifyTrack.copy(
            source = DesktopTrackSource.EXTENSION,
            sourceExtensionId = DesktopBuiltinAudioResolver.PROVIDER_ID,
            codec = "aac",
        )
        assertEquals("YT Music · AAC", formatTrackSourceBadgeLabel(builtinYtm, installedExtensions, compact = false))
        assertEquals("YT Music", formatTrackSourceBadgeLabel(builtinYtm, installedExtensions, compact = true))

        val spotifyTvTrack = spotifyTrack.copy(
            source = DesktopTrackSource.SPOTIFY_WEB,
            sourceExtensionId = DesktopSlimChromiumAudioHost.PROVIDER_ID,
            codec = "AAC",
            bitrateKbps = 128,
        )
        assertEquals("Spotify TV · AAC", formatTrackSourceBadgeLabel(spotifyTvTrack, installedExtensions, compact = false))
        assertEquals("Spotify TV", formatTrackSourceBadgeLabel(spotifyTvTrack, installedExtensions, compact = true))

        val builtinSc = spotifyTrack.copy(
            source = DesktopTrackSource.EXTENSION,
            sourceExtensionId = DesktopSoundCloudAudioFallback.PROVIDER_ID,
            codec = "mp3",
        )
        assertEquals("SoundCloud · MP3", formatTrackSourceBadgeLabel(builtinSc, installedExtensions, compact = false))
        assertEquals("SoundCloud", formatTrackSourceBadgeLabel(builtinSc, installedExtensions, compact = true))
    }
}
