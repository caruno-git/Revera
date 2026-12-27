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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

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
        val addedQueues = CopyOnWriteArrayList<List<Uri>>()
        @Volatile var emitStallOnPlay = true

        fun emit(state: PlayerState?, queue: Queue?) {
            _queue.value = queue
            _state.value = state
        }

        override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) {
            val targetUri = trackUri ?: contextUri
            playCalls += targetUri
            playOrders += order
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

        override suspend fun pause() = Unit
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

    private class StallingRemoteTransport(player: Player) : RemoteSpotifyTvTransport {
        override val isReady: Boolean = true
        override val isStartingOrDownloading: Boolean = false
        override val player: StateFlow<Player?> = MutableStateFlow(player)
        private val readyFlow = MutableStateFlow(true)
        private val stalledFlow = MutableStateFlow(true)
        val cacheResetCalls = AtomicInteger(0)

        override fun isPlayerReady(player: Player): StateFlow<Boolean> = readyFlow
        override fun isPlayerStalled(player: Player): StateFlow<Boolean> = stalledFlow
        override suspend fun awaitReady(timeoutMs: Long): Boolean = true
        override suspend fun refreshState(player: Player) = Unit
        override suspend fun resetContentCache(player: Player): Boolean {
            cacheResetCalls.incrementAndGet()
            return true
        }
        override suspend fun setAdMuted(muted: Boolean) = Unit
        override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) = Unit
    }

    private class RecordingAudioEngine : DesktopAudioEngine {
        private val _state = MutableStateFlow(DesktopPlaybackState())
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())
        val playedTracks = CopyOnWriteArrayList<DesktopAudioTrack>()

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

        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) = Unit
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
