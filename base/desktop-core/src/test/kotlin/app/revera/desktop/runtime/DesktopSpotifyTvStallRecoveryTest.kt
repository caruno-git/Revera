/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ArtistRef
import app.myspoti.api.ItemKind
import app.myspoti.api.MediaKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.host.DesktopSpotifyTvBridgeScript
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.SpotifyTvDrmError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DesktopSpotifyTvStallRecoveryTest {

    @Test
    fun bridgeScriptGuardsHarmonyRejectedInitBufferPromiseAndIncludesDirectAdFreeEngine() {
        val script = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT
        assertTrue(script.contains("guardContentInitPromise"))
        assertTrue(script.contains("_initBufferPromise = null"))
        assertTrue(script.contains("proto.getInitBufferSet"))
        assertTrue(script.contains("__reveraTvInstallHarmonyCacheGuard"))
        assertTrue(script.contains("resetContentCache: async () =>"))
        assertTrue(script.contains("__reveraTvCreateDirectEngine"))
        assertTrue(script.contains("@webgate/track-playback/v1/media/"))
        assertTrue(script.contains("tp.deregister()"))
        assertTrue(script.contains("mse.load(loadTrack"))
        assertTrue(script.contains("widevine-license"))
        assertTrue(script.contains("/v1/audio/license"))
        assertTrue(script.contains("license_net_error"))
        assertTrue(script.contains("abortOnDrmError"))
        assertTrue(script.contains("__reveraOnKeyTimeout"))
        assertTrue(script.contains("playMirror"))
        assertTrue(script.contains("__reveraMirrorMuted"))
        assertTrue(script.contains("tv_drm_error"))
        assertTrue(script.contains("waitingforkey"))
        assertTrue(script.contains("seektables.spotifycdn.com/v1/seektable/"))
        assertTrue(script.contains("@webgate/storage-resolve/v2/files/audio/interactive/10/"))
        assertTrue(script.contains("bytes=0-262143"))
        assertTrue(script.contains("maybePreloadNext"))
        val tokenProviderIdx = script.indexOf("setupSessionWithTokenProvider")
        val refreshLoginIdx = script.indexOf("loginAccessAndRefreshToken")
        assertTrue(tokenProviderIdx in 0 until refreshLoginIdx)
    }

    @Test
    fun playContextResolvesFullPlaylistOrderForDirectAdFreeSpotifyTvEngine(@TempDir tmpDir: Path) = runBlocking {
        val player = StallingSpotifyTvPlayer().apply { emitStallOnPlay = false }
        val transport = StallingRemoteTransport(player)
        val settings = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
        )
        val t1 = sampleTrack("7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
        val t2 = sampleTrack("6xuU641VsO42KonLF0A4mb", "stalk ur socials", "s0rrow")
        val playlistUri = "spotify:playlist:3ooskW1EpPmmdGuxIz4Ih5"
        val library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(
            DesktopContextPage(playlistUri, MediaKind.PLAYLIST, "peaaaak", tracks = listOf(t1, t2)),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val root = tmpDir.toFile()
        val paths = DesktopPaths(
            File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
            File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
        )
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settings,
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = library,
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = RecordingAudioEngine(),
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(paths),
            logger = RecordingDesktopLogger(),
            scope = scope,
            autoplaySession = DesktopAutoplaySessionState(),
            remoteTvTransport = transport,
        )
        try {
            controller.playContext(playlistUri, startTrackUri = null, order = null)
            assertEquals(listOf(t1.uri), player.playCalls)
            assertEquals(listOf(listOf(t1.uri, t2.uri)), player.playOrders)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun autoplayDoesNotMutateHarmonyQueueWhileTrackIsBufferingAtZero() = runTest {
        val player = StallingSpotifyTvPlayer()
        val recCalls = AtomicInteger(0)
        val driver = DesktopSpotifyTvAutoplayDriver(
            scope = this,
            settingsStore = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(DesktopSettings(autoplayEnabled = true)),
            sessionState = DesktopAutoplaySessionState(),
            logger = RecordingDesktopLogger(),
            activeProvider = { true },
            recommendTracks = { _, _, _, _, _ ->
                recCalls.incrementAndGet()
                listOf(sampleTrack("67KKQXSDYDtEPMyIOQocnJ", "reject", "spawncamped"))
            },
        )
        val current = sampleNowPlaying("spotify:track:7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
        val bufferingState = PlayerState(
            item = current,
            contextUri = "spotify:internal:harmony-play-tracks",
            isPaused = false,
            isBuffering = true,
            positionMs = 0L,
            timestampMs = 1_000L,
            speed = 0.0,
            shuffle = false,
            repeat = Repeat.OFF,
            restrictions = PlayerRestrictions(),
        )
        val emptyQueue = Queue(current = current, queued = emptyList(), nextUp = emptyList())
        player.emit(bufferingState, emptyQueue)

        driver.onRemoteState(player, bufferingState, emptyQueue)
        advanceUntilIdle()
        assertEquals(0, recCalls.get())
        assertTrue(player.addedQueues.isEmpty())

        // Once initial MSE buffer completes (isBuffering = false), autoplay appends normally.
        val playingState = bufferingState.copy(isBuffering = false, positionMs = 450L, speed = 1.0)
        player.emit(playingState, emptyQueue)
        driver.onRemoteState(player, playingState, emptyQueue)
        advanceUntilIdle()
        assertEquals(1, recCalls.get())
        assertEquals(listOf(listOf("spotify:track:67KKQXSDYDtEPMyIOQocnJ")), player.addedQueues)
    }

    @Test
    fun stalledTrackPurgesHarmonyCacheAndRetriesThenFallsBackToNativeEngine(@TempDir tmpDir: Path) = runBlocking {
        val player = StallingSpotifyTvPlayer()
        val transport = StallingRemoteTransport(player)
        val settings = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
        )
        val engine = RecordingAudioEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val root = tmpDir.toFile()
        val paths = DesktopPaths(
            File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
            File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
        )
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settings,
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(),
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = engine,
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(paths),
            logger = RecordingDesktopLogger(),
            scope = scope,
            autoplaySession = DesktopAutoplaySessionState(),
            remoteTvTransport = transport,
            adStallRecoveryDelayMs = 40L,
            trackStallRecoveryDelayMs = 50L,
        )
        try {
            val target = sampleTrack("7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
            controller.play(target)

            // Wait for Attempt 1 (cache reset + replay on Spotify TV) and Attempt 2 (native fallback).
            assertTrue(awaitUntil { transport.cacheResetCalls.get() == 1 && engine.playedTracks.isNotEmpty() })
            assertTrue(player.playCalls.size >= 2)
            val fallback = engine.playedTracks.single()
            assertEquals(target.uri, fallback.uri)
            assertNull(fallback.sourceExtensionId)
            assertNull(fallback.codec)
            assertNull(fallback.bitrateKbps)
            assertEquals(target.uri, controller.playback.value.currentTrack?.uri)
            assertTrue(controller.playback.value.currentTrack?.sourceExtensionId != DesktopSlimChromiumAudioHost.PROVIDER_ID)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun endedAdWithNullNextTrackRecoversBackToRequestedMusicTrack(@TempDir tmpDir: Path) = runBlocking {
        val player = StallingSpotifyTvPlayer().apply { emitStallOnPlay = false }
        val transport = StallingRemoteTransport(player)
        val settings = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(autoplayEnabled = false, adBlockEnabled = true, slimChromiumSpotifyAudio = true),
        )
        val engine = RecordingAudioEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val root = tmpDir.toFile()
        val paths = DesktopPaths(
            File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
            File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
        )
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settings,
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(),
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = engine,
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(paths),
            logger = RecordingDesktopLogger(),
            scope = scope,
            autoplaySession = DesktopAutoplaySessionState(),
            remoteTvTransport = transport,
            adStallRecoveryDelayMs = 40L,
            trackStallRecoveryDelayMs = 80L,
        )
        try {
            val target = sampleTrack("7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
            controller.play(target)
            assertEquals(1, player.playCalls.size)

            // Simulate an ad whose 32s silent MP3 hit ended=true at 3769ms with next=null.
            val adItem = sampleNowPlaying("spotify:ad:50c32718e0504c4f8e1dd45c049c7637", "Sponsor", "Spotify", ItemKind.AD)
            val stuckEndedAd = PlayerState(
                item = adItem,
                contextUri = "spotify:internal:harmony-play-tracks",
                next = null,
                isPaused = false,
                isBuffering = false,
                positionMs = 3_769L,
                timestampMs = System.currentTimeMillis(),
                speed = 1.0,
                shuffle = false,
                repeat = Repeat.OFF,
                restrictions = PlayerRestrictions(),
            )
            player.emit(stuckEndedAd, Queue(current = adItem, queued = emptyList(), nextUp = emptyList()))

            assertTrue(awaitUntil { player.playCalls.size >= 2 })
            assertEquals(target.uri, player.playCalls.last())
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun drmRateLimitTriggersImmediateCooldownAndFullQueueFallbackAtPosition(@TempDir tmpDir: Path) = runBlocking {
        val player = StallingSpotifyTvPlayer().apply { emitStallOnPlay = false }
        val transport = StallingRemoteTransport(player, initialStalled = false)
        val settings = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
        )
        val engine = RecordingAudioEngine()
        val fakeNow = AtomicLong(100_000L)
        val t1 = sampleTrack("7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
        val t2 = sampleTrack("6xuU641VsO42KonLF0A4mb", "stalk ur socials", "s0rrow")
        val t3 = sampleTrack("67KKQXSDYDtEPMyIOQocnJ", "reject", "spawncamped")
        val playlistUri = "spotify:playlist:3ooskW1EpPmmdGuxIz4Ih5"
        val library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(
            DesktopContextPage(playlistUri, MediaKind.PLAYLIST, "peaaaak", tracks = listOf(t1, t2, t3)),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val root = tmpDir.toFile()
        val paths = DesktopPaths(
            File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
            File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
        )
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settings,
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = library,
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = engine,
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(paths),
            logger = RecordingDesktopLogger(),
            scope = scope,
            autoplaySession = DesktopAutoplaySessionState(),
            remoteTvTransport = transport,
            widevineCooldownMs = 300_000L,
            clockMs = { fakeNow.get() },
        )
        try {
            controller.playContext(playlistUri, startTrackUri = t1.uri, order = null)
            assertEquals(1, player.playCalls.size)

            val np1 = sampleNowPlaying(t1.uri, t1.title, t1.artist)
            val np2 = sampleNowPlaying(t2.uri, t2.title, t2.artist)
            val np3 = sampleNowPlaying(t3.uri, t3.title, t3.artist)
            player.emit(
                PlayerState(
                    item = np1,
                    contextUri = playlistUri,
                    next = np2,
                    isPaused = false,
                    isBuffering = false,
                    positionMs = 4_250L,
                    timestampMs = fakeNow.get(),
                    speed = 1.0,
                    shuffle = false,
                    repeat = Repeat.OFF,
                    restrictions = PlayerRestrictions(),
                ),
                Queue(current = np1, queued = emptyList(), nextUp = listOf(np2, np3)),
            )
            assertTrue(awaitUntil { controller.playback.value.currentTrack?.uri == t1.uri })

            transport.emitDrmError(
                SpotifyTvDrmError(status = 429, reason = "license_http_429", uri = t1.uri, positionMs = 4_250L),
            )

            assertTrue(awaitUntil { engine.setQueueCalls.isNotEmpty() })
            val fallbackCall = engine.setQueueCalls.last()
            assertEquals(listOf(t1.uri, t2.uri, t3.uri), fallbackCall.tracks.map { it.uri })
            assertEquals(0, fallbackCall.startIndex)
            assertTrue(fallbackCall.play)
            assertEquals(4_250L, fallbackCall.initialPositionMs)
            assertTrue(fallbackCall.tracks.all { it.sourceExtensionId == null && it.codec == null && it.bitrateKbps == null })
            assertTrue(player.pauseCalls.get() >= 1)

            // While Widevine cooldown is active, both play and playContext bypass Spotify TV.
            val tvCallsBefore = player.playCalls.size
            controller.play(t2)
            assertEquals(tvCallsBefore, player.playCalls.size)
            assertEquals(t2.uri, engine.setQueueCalls.last().tracks.first().uri)

            controller.playContext(playlistUri, startTrackUri = t2.uri, order = null)
            assertEquals(tvCallsBefore, player.playCalls.size)

            // Once cooldown expires, Spotify TV routing re-enables automatically.
            fakeNow.addAndGet(300_001L)
            controller.play(t3)
            assertEquals(tvCallsBefore + 1, player.playCalls.size)
            assertEquals(t3.uri, player.playCalls.last())
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun widevineCooldownGatesShouldRouteTrackAndContextUntilExpiry() = runBlocking {
        val player = StallingSpotifyTvPlayer().apply { emitStallOnPlay = false }
        val transport = StallingRemoteTransport(player, initialStalled = false)
        val settings = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
        )
        val fakeNow = AtomicLong(50_000L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val track = sampleTrack("7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
        val playlistUri = "spotify:playlist:3ooskW1EpPmmdGuxIz4Ih5"
        val bridge = DesktopSlimChromiumPlaybackBridge(
            scope = scope,
            settingsStore = settings,
            audioEngine = RecordingAudioEngine(),
            logger = RecordingDesktopLogger(),
            librespotService = null,
            host = null,
            playbackProvider = { DesktopPlaybackState() },
            isWindowVisible = { true },
            onPublishRemoteState = { _, _ -> },
            onApplyRemoteVolumeUi = { _, _ -> },
            remoteTransport = transport,
            widevineCooldownMs = 60_000L,
            clockMs = { fakeNow.get() },
        )
        try {
            bridge.startObserving()
            assertTrue(awaitUntil { transport.hasDrmSubscriber() })
            assertTrue(bridge.shouldRouteTrack(track))
            assertTrue(bridge.shouldRouteContext(playlistUri, track.uri))

            transport.emitDrmError(SpotifyTvDrmError(429, "license_http_429", track.uri, 300L))
            assertTrue(awaitUntil { bridge.isWidevineRateLimited() })
            assertFalse(bridge.shouldRouteTrack(track))
            assertFalse(bridge.shouldRouteContext(playlistUri, track.uri))

            fakeNow.addAndGet(59_999L)
            assertFalse(bridge.shouldRouteTrack(track))
            assertFalse(bridge.shouldRouteContext(playlistUri, track.uri))

            fakeNow.addAndGet(1L)
            assertTrue(bridge.shouldRouteTrack(track))
            assertTrue(bridge.shouldRouteContext(playlistUri, track.uri))
        } finally {
            bridge.close()
            scope.cancel()
        }
    }

    @Test
    fun midTrackFrozenPositionTriggersRecoveryAndNativeFallbackAtFrozenPosition(@TempDir tmpDir: Path) = runBlocking {
        val player = StallingSpotifyTvPlayer().apply { emitStallOnPlay = false }
        val transport = StallingRemoteTransport(player, initialStalled = false)
        val settings = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
        )
        val engine = RecordingAudioEngine()
        val t1 = sampleTrack("7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
        val t2 = sampleTrack("6xuU641VsO42KonLF0A4mb", "stalk ur socials", "s0rrow")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val root = tmpDir.toFile()
        val paths = DesktopPaths(
            File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
            File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
        )
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settings,
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(),
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = engine,
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(paths),
            logger = RecordingDesktopLogger(),
            scope = scope,
            autoplaySession = DesktopAutoplaySessionState(),
            remoteTvTransport = transport,
            adStallRecoveryDelayMs = 40L,
            trackStallRecoveryDelayMs = 50L,
        )
        try {
            controller.play(t1, contextTracks = listOf(t1, t2))
            assertEquals(1, player.playCalls.size)

            val np1 = sampleNowPlaying(t1.uri, t1.title, t1.artist)
            val np2 = sampleNowPlaying(t2.uri, t2.title, t2.artist)
            player.emit(
                PlayerState(
                    item = np1,
                    contextUri = t1.uri,
                    next = np2,
                    isPaused = false,
                    isBuffering = false,
                    positionMs = 10_020L,
                    timestampMs = System.currentTimeMillis(),
                    speed = 1.0,
                    shuffle = false,
                    repeat = Repeat.OFF,
                    restrictions = PlayerRestrictions(),
                ),
                Queue(current = np1, queued = emptyList(), nextUp = listOf(np2)),
            )

            assertTrue(awaitUntil { transport.cacheResetCalls.get() == 1 && engine.setQueueCalls.isNotEmpty() })
            assertTrue(player.playCalls.size >= 2)
            assertEquals(10_020L, player.playPositions.last())
            val fallbackCall = engine.setQueueCalls.last()
            assertEquals(listOf(t1.uri, t2.uri), fallbackCall.tracks.map { it.uri })
            assertEquals(10_020L, fallbackCall.initialPositionMs)
            assertEquals(t1.uri, controller.playback.value.currentTrack?.uri)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun earlyCdpLicense429PausesImmediatelyAndStartsNativeFallbackAtZero(@TempDir tmpDir: Path) = runBlocking {
        val player = StallingSpotifyTvPlayer().apply { emitStallOnPlay = false }
        val transport = StallingRemoteTransport(player, initialStalled = false)
        val settings = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
        )
        val engine = RecordingAudioEngine()
        val fakeNow = AtomicLong(200_000L)
        val t1 = sampleTrack("7BtajZvJRI3xAFNFbRb2HJ", "we were in the bar", "overtonight")
        val t2 = sampleTrack("6xuU641VsO42KonLF0A4mb", "stalk ur socials", "s0rrow")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val root = tmpDir.toFile()
        val paths = DesktopPaths(
            File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
            File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
        )
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settings,
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(),
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = engine,
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(paths),
            logger = RecordingDesktopLogger(),
            scope = scope,
            autoplaySession = DesktopAutoplaySessionState(),
            remoteTvTransport = transport,
            widevineCooldownMs = 60_000L,
            clockMs = { fakeNow.get() },
        )
        try {
            // Do NOT emit a PlayerState yet: simulates t=0.25s CDP Network.responseReceived 429 before
            // Harmony even sends its first playing event, ensuring pause() still runs and native starts at 0ms.
            controller.play(t1, contextTracks = listOf(t1, t2))
            assertEquals(1, player.playCalls.size)

            transport.emitDrmError(
                SpotifyTvDrmError(status = 429, reason = "cdp_license_http_429", uri = t1.uri, positionMs = 320L),
            )
            assertTrue(awaitUntil { engine.setQueueCalls.isNotEmpty() })
            val fallbackCall = engine.setQueueCalls.last()
            assertEquals(listOf(t1.uri, t2.uri), fallbackCall.tracks.map { it.uri })
            assertEquals(0L, fallbackCall.initialPositionMs)
            assertTrue(player.pauseCalls.get() >= 1, "Pause must be sent even when player.state is null at t=0.3s")
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(15L)
        }
        return predicate()
    }

    private fun sampleTrack(id: String, title: String, artist: String) = DesktopAudioTrack(
        id = id,
        uri = "spotify:track:$id",
        title = title,
        artist = artist,
        artists = listOf(artist),
        durationMs = 138_064L,
        source = DesktopTrackSource.SPOTIFY_WEB,
    )

    private fun sampleNowPlaying(uri: String, name: String, artist: String, kind: ItemKind = ItemKind.TRACK) = NowPlaying(
        kind = kind,
        uri = uri,
        uid = null,
        name = name,
        artists = listOf(ArtistRef("spotify:artist:test", artist)),
        album = null,
        imageUrl = null,
        durationMs = 138_064L,
    )

    private class StallingSpotifyTvPlayer : Player {
        private val _state = MutableStateFlow<PlayerState?>(null)
        override val state: StateFlow<PlayerState?> = _state
        private val _queue = MutableStateFlow<Queue?>(null)
        override val queue: StateFlow<Queue?> = _queue
        val playCalls = CopyOnWriteArrayList<Uri>()
        val playOrders = CopyOnWriteArrayList<List<Uri>?>()
        val playPositions = CopyOnWriteArrayList<Long?>()
        val addedQueues = CopyOnWriteArrayList<List<Uri>>()
        val pauseCalls = AtomicInteger(0)
        @Volatile var emitStallOnPlay = true

        fun emit(state: PlayerState?, queue: Queue?) {
            _queue.value = queue
            _state.value = state
        }

        override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) {
            val targetUri = trackUri ?: contextUri
            playCalls += targetUri
            playOrders += order
            playPositions += positionMs
            if (!emitStallOnPlay) return
            val np = NowPlaying(ItemKind.TRACK, targetUri, null, "Stalled", emptyList(), null, null, 138_064L)
            emit(
                PlayerState(
                    item = np,
                    contextUri = contextUri,
                    isPaused = false,
                    isBuffering = true,
                    positionMs = 0L,
                    timestampMs = System.currentTimeMillis(),
                    speed = 0.0,
                    shuffle = false,
                    repeat = Repeat.OFF,
                    restrictions = PlayerRestrictions(),
                ),
                Queue(current = np, queued = emptyList(), nextUp = emptyList()),
            )
        }

        override suspend fun addToQueue(uris: List<Uri>) {
            addedQueues += uris
        }

        override suspend fun pause() { pauseCalls.incrementAndGet() }
        override suspend fun resume() = Unit
        override suspend fun seek(positionMs: Long) = Unit
        override suspend fun next() = Unit
        override suspend fun previous() = Unit
        override suspend fun setShuffle(on: Boolean) = Unit
        override suspend fun setRepeat(mode: Repeat) = Unit
        override suspend fun removeFromQueue(items: List<NowPlaying>) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun skipTo(item: NowPlaying) = Unit
        override suspend fun playNext(uris: List<Uri>) = addToQueue(uris)
        override suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) = addToQueue(uris)
        override suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean) = Unit
        override suspend fun volume(): Double = 0.8
        override suspend fun setVolume(level: Double) = Unit
        override suspend fun setSpeed(speed: Double) = Unit
    }

    private class StallingRemoteTransport(
        player: Player,
        initialStalled: Boolean = true,
    ) : RemoteSpotifyTvTransport {
        override val isReady: Boolean = true
        override val isStartingOrDownloading: Boolean = false
        override val player: StateFlow<Player?> = MutableStateFlow(player)
        private val readyFlow = MutableStateFlow(true)
        private val stalledFlow = MutableStateFlow(initialStalled)
        private val drmErrorFlow = MutableSharedFlow<SpotifyTvDrmError>(extraBufferCapacity = 8)
        val cacheResetCalls = AtomicInteger(0)

        fun hasDrmSubscriber(): Boolean = drmErrorFlow.subscriptionCount.value > 0

        fun emitDrmError(error: SpotifyTvDrmError) {
            drmErrorFlow.tryEmit(error)
        }

        override fun isPlayerReady(player: Player): StateFlow<Boolean> = readyFlow
        override fun isPlayerStalled(player: Player): StateFlow<Boolean> = stalledFlow
        override fun drmErrors(player: Player): SharedFlow<SpotifyTvDrmError> = drmErrorFlow
        override suspend fun awaitReady(timeoutMs: Long): Boolean = true
        override suspend fun refreshState(player: Player) = Unit
        override suspend fun resetContentCache(player: Player): Boolean {
            cacheResetCalls.incrementAndGet()
            return true
        }
        override suspend fun setAdMuted(muted: Boolean) = Unit
        override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) = Unit
    }

    private data class RecordedQueueCall(
        val tracks: List<DesktopAudioTrack>,
        val startIndex: Int,
        val play: Boolean,
        val initialPositionMs: Long,
    )

    private class RecordingAudioEngine : DesktopAudioEngine {
        private val _state = MutableStateFlow(DesktopPlaybackState())
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())
        val playedTracks = CopyOnWriteArrayList<DesktopAudioTrack>()
        val setQueueCalls = CopyOnWriteArrayList<RecordedQueueCall>()

        override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) {
            playedTracks += track
            _state.value = _state.value.copy(
                currentTrack = track,
                isPlaying = true,
                isBuffering = false,
                positionMs = positionMs,
                queue = listOf(track),
                queueIndex = 0,
            )
        }

        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) =
            setQueue(tracks, startIndex, play, initialPositionMs = 0L)

        override suspend fun setQueue(
            tracks: List<DesktopAudioTrack>,
            startIndex: Int,
            play: Boolean,
            initialPositionMs: Long,
        ) {
            setQueueCalls += RecordedQueueCall(tracks, startIndex, play, initialPositionMs)
            val current = tracks.getOrNull(startIndex)
            if (current != null) playedTracks += current
            _state.value = _state.value.copy(
                currentTrack = current,
                isPlaying = play,
                isBuffering = false,
                positionMs = initialPositionMs,
                queue = tracks,
                queueIndex = if (current != null) startIndex else -1,
            )
        }
        override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) = Unit
        override suspend fun removeFromQueue(index: Int) = Unit
        override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun skipToIndex(index: Int) = Unit
        override suspend fun pause() { _state.value = _state.value.copy(isPlaying = false) }
        override suspend fun resume() { _state.value = _state.value.copy(isPlaying = true) }
        override suspend fun togglePlayPause() = Unit
        override suspend fun seekTo(positionMs: Long) = Unit
        override suspend fun next() = Unit
        override suspend fun previous() = Unit
        override suspend fun setVolume(volume: Float) = Unit
        override suspend fun setMuted(muted: Boolean) = Unit
        override suspend fun setShuffle(enabled: Boolean) = Unit
        override suspend fun setRepeat(mode: Repeat) = Unit
        override fun updateDsp(config: DesktopDspConfig) = Unit
        override fun setSyncRateMultiplier(multiplier: Float) = Unit
        override fun close() = Unit
    }
}
