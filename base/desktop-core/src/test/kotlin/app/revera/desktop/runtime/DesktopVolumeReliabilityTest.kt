/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.host.cdp.CdpAdBlock
import app.revera.desktop.audio.AudioTestFixtures
import app.revera.desktop.audio.JavaSoundAudioSink
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.host.DesktopSpotifyTvBridgeScript
import app.revera.desktop.host.RecordingDesktopLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class DesktopVolumeReliabilityTest {

    @Test
    fun volumeStateSanitizesNonFiniteRemembersLastAudibleAndStampsStaleSnapshots() {
        val state = DesktopPlaybackVolumeState(initialVolume = 0.85f, initialMuted = false)

        // NaN / Infinity must never corrupt active volume.
        assertEquals(0.85f to false, state.setVolume(Float.NaN))
        assertEquals(0.85f to false, state.setVolume(Float.POSITIVE_INFINITY))

        // Dragging to 0 remembers previous audible level so unmuting restores sound.
        assertEquals(0.42f to false, state.setVolume(0.42f))
        assertEquals(0f to false, state.setVolume(0f))
        assertEquals(0.42f to false, state.setMuted(false))

        // Muting preserves level; dragging > 0 automatically unmutes.
        assertEquals(0.42f to true, state.setMuted(true))
        assertEquals(0.65f to false, state.setVolume(0.65f))

        // Stale snapshot from background tick cannot overwrite authoritative volume/mute.
        val stale = DesktopPlaybackState(volume = 0.85f, muted = true)
        val stamped = state.applyTo(stale)
        assertEquals(0.65f, stamped.volume, 0.0001f)
        assertFalse(stamped.muted)
    }

    @Test
    fun controllerUpdatesPlaybackVolumeImmediatelyAndRestoresAudibleLevelFromZero(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val localEngine = StubAudioEngine()
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(DesktopSettings(autoplayEnabled = false)),
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(),
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = localEngine,
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(AudioTestFixtures.createPaths(tmpDir.toFile())),
            logger = RecordingDesktopLogger(),
            scope = scope,
        )
        try {
            controller.setVolume(0.35f)
            assertEquals(0.35f, controller.playback.value.volume, 0.0001f)
            assertFalse(controller.playback.value.muted)

            // Dragging to 0 and then clicking unmute restores last audible volume (0.35f).
            controller.setVolume(0f)
            assertEquals(0f, controller.playback.value.volume, 0.0001f)
            controller.setMuted(false)
            assertEquals(0.35f, controller.playback.value.volume, 0.0001f)
            assertFalse(controller.playback.value.muted)

            // Muting and then adjusting volume unmutes immediately.
            controller.setMuted(true)
            assertTrue(controller.playback.value.muted)
            controller.setVolume(0.60f)
            assertEquals(0.60f, controller.playback.value.volume, 0.0001f)
            assertFalse(controller.playback.value.muted)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remoteVolumeSyncRetriesLoneFailedWriteAndIgnoresNonFinite() = runTest {
        val attempts = ArrayList<Double>()
        var failCount = 1
        val sync = DesktopRemoteVolumeSync(
            scope = this,
            throttleMs = 50L,
            errorBackoffMs = 200L,
            clockMs = { testScheduler.currentTime },
            sendVolume = { level ->
                attempts += level
                if (failCount > 0) {
                    failCount--
                    throw IllegalStateException("transient CDP glitch")
                }
            },
        )

        sync.enqueueOutbound(Double.NaN)
        sync.enqueueOutbound(Double.POSITIVE_INFINITY)
        runCurrent()
        assertTrue(attempts.isEmpty())

        // Single target fails once, then retries automatically after backoff even with no further drag.
        sync.enqueueOutbound(0.33)
        runCurrent()
        assertEquals(listOf(0.33), attempts)

        advanceTimeBy(250L)
        runCurrent()
        assertEquals(listOf(0.33, 0.33), attempts)
        sync.close()
    }

    @Test
    fun remoteVolumeSyncDoesNotSpuriouslyFlipMuteWhenUserSetZeroVolume() = runTest {
        var nowMs = 5_000L
        val zeroPlayer = StubVolumePlayer(initialVolume = 0.0)
        val sync = DesktopRemoteVolumeSync(
            scope = this,
            pollGraceMs = 1_000L,
            clockMs = { nowMs },
            sendVolume = {},
        )

        // User dragged volume to 0.0 with muted=false -> remote 0.0 must not flip muted to true.
        assertNull(sync.pollInbound(zeroPlayer, currentVolume = 0f, currentMuted = false))
        // Record dispatched suppresses stale poll during grace window.
        sync.recordDispatched(0.55)
        zeroPlayer.currentVolume = 1.0
        nowMs += 400L
        assertNull(sync.pollInbound(zeroPlayer, currentVolume = 0.55f, currentMuted = false))
        sync.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun slimBridgePushesDesktopVolumeOnReadyInsteadOfOverwritingWithRemoteDefault() = runTest {
        val player = StubVolumePlayer(initialVolume = 1.0)
        val readyFlow = MutableStateFlow(false)
        val transport = StubVolumeTransport(player = player, readyFlow = readyFlow)
        var currentUiState = DesktopPlaybackState(volume = 0.35f, muted = false)
        val inboundOverrides = ArrayList<Pair<Float, Boolean>>()
        val settingsStore = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
            DesktopSettings(slimChromiumSpotifyAudio = true),
        )
        val bridge = DesktopSlimChromiumPlaybackBridge(
            scope = this,
            settingsStore = settingsStore,
            audioEngine = StubAudioEngine(),
            logger = RecordingDesktopLogger(),
            librespotService = null,
            host = null,
            playbackProvider = { currentUiState },
            isWindowVisible = { true },
            onPublishRemoteState = { st, _ -> currentUiState = st },
            onApplyRemoteVolumeUi = { v, m ->
                inboundOverrides += v to m
                currentUiState = currentUiState.copy(volume = v, muted = m)
            },
            remoteTransport = transport,
            clockMs = { testScheduler.currentTime },
        )
        bridge.startObserving()
        runCurrent()

        // Enqueue volume while player is NOT ready yet: must fail & not poison dedup cache.
        bridge.onLocalVolumeChanged(0.35f, muted = false)
        runCurrent()
        assertTrue(player.setVolumeCalls.isEmpty())

        // When Spotify TV becomes ready, bridge pushes desktop's 0.35 instead of pulling remote 1.0.
        readyFlow.value = true
        runCurrent()
        assertTrue(inboundOverrides.isEmpty(), "Remote default 1.0 must not overwrite desktop volume")
        assertEquals(0.35, player.currentVolume, 0.001)

        // Subsequent local volume drag reaches Spotify TV cleanly.
        currentUiState = currentUiState.copy(volume = 0.72f, muted = false)
        bridge.onLocalVolumeChanged(0.72f, muted = false)
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(0.72, player.currentVolume, 0.001)

        bridge.close()
    }

    @Test
    fun spotifyTvAndAdBlockScriptsEnforceVolumeGuardAndDesiredVolumeRestore() {
        val tvScript = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT
        assertTrue(tvScript.contains("const guardVolume = el =>"), "Spotify TV bridge must guard media elements against Harmony volume resets")
        assertTrue(tvScript.contains("'volumechange', 'playing', 'loadedmetadata', 'canplay'"))
        assertTrue(tvScript.contains("directEngine.getMediaElement"), "applyElementVolume must target detached MSE _player directly")
        assertTrue(tvScript.contains("window.__reveraDesiredVolume = desiredVolume"))
        assertTrue(tvScript.contains("window.__reveraReapplyVolume = () => applyElementVolume(desiredVolume)"))
        assertTrue(tvScript.contains("mse.setVolume(clamped)"))
        assertTrue(tvScript.contains("const ensurePlayingEl = async (mse, seq) =>"), "Direct engine must kick paused MSE element after load")
        assertTrue(tvScript.contains("pauseMediaElements();\n      ensureMonitorTimer();"), "loadAndPlay must not fire unawaited mse.pause() before mse.load()")

        val adScript = CdpAdBlock.SPOTIFY_DOCUMENT_START_SCRIPT
        assertTrue(adScript.contains("window.__reveraDesiredVolume"), "AdBlock restore must honor latest user volume slider value")
        assertTrue(adScript.contains("window.__reveraReapplyVolume"), "AdBlock unmute must reapply volume across newly created media elements")
    }

    @Test
    fun javaSoundQuantizerStartsSilentWhenInitialGainIsZero() {
        val samples = FloatArray(64) { 0.8f }
        val out = ByteArray(64 * 2)
        JavaSoundAudioSink.quantizeFloatToPcmLe(
            samples = samples,
            validFrames = 32,
            ch = 2,
            bitsPerSample = 16,
            startGain = 0f,
            targetGain = 0f,
            out = out,
        )
        assertTrue(out.all { it == 0.toByte() }, "Muted/zero-volume start must produce zero PCM bytes without pop")
    }

    private class StubVolumePlayer(initialVolume: Double) : Player {
        @Volatile var currentVolume: Double = initialVolume
        val setVolumeCalls = CopyOnWriteArrayList<Double>()

        override val state: StateFlow<PlayerState?> = MutableStateFlow(
            PlayerState(
                item = NowPlaying(
                    kind = ItemKind.TRACK,
                    uri = "spotify:track:vol1",
                    uid = null,
                    name = "Vol Track",
                    artists = emptyList(),
                    album = null,
                    imageUrl = null,
                    durationMs = 180_000L,
                ),
                contextUri = null,
                contextName = null,
                previous = null,
                next = null,
                isPaused = false,
                isBuffering = false,
                positionMs = 1_000L,
                timestampMs = 0L,
                speed = 1.0,
                shuffle = false,
                repeat = Repeat.OFF,
                restrictions = PlayerRestrictions(),
            ),
        )
        override val queue: StateFlow<Queue?> = MutableStateFlow(null)
        override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) = Unit
        override suspend fun pause() = Unit
        override suspend fun resume() = Unit
        override suspend fun seek(positionMs: Long) = Unit
        override suspend fun next() = Unit
        override suspend fun previous() = Unit
        override suspend fun setShuffle(on: Boolean) = Unit
        override suspend fun setRepeat(mode: Repeat) = Unit
        override suspend fun addToQueue(uris: List<Uri>) = Unit
        override suspend fun removeFromQueue(items: List<NowPlaying>) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun skipTo(item: NowPlaying) = Unit
        override suspend fun playNext(uris: List<Uri>) = Unit
        override suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) = Unit
        override suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean) = Unit
        override suspend fun volume(): Double = currentVolume
        override suspend fun setVolume(level: Double) {
            setVolumeCalls += level
            currentVolume = level
        }
        override suspend fun setSpeed(speed: Double) = Unit
    }

    private class StubVolumeTransport(
        player: Player,
        private val readyFlow: MutableStateFlow<Boolean>,
    ) : RemoteSpotifyTvTransport {
        override val isReady: Boolean get() = readyFlow.value
        override val isStartingOrDownloading: Boolean = false
        override val player: StateFlow<Player?> = MutableStateFlow(player)
        private val stalled = MutableStateFlow(false)

        override fun isPlayerReady(player: Player): StateFlow<Boolean> = readyFlow
        override fun isPlayerStalled(player: Player): StateFlow<Boolean> = stalled
        override suspend fun awaitReady(timeoutMs: Long): Boolean = readyFlow.value
        override suspend fun refreshState(player: Player) = Unit
        override suspend fun setAdMuted(muted: Boolean) = Unit
        override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) = Unit
    }

    private class StubAudioEngine : DesktopAudioEngine {
        private val _state = MutableStateFlow(DesktopPlaybackState())
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())
        override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) = Unit
        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) = Unit
        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean, initialPositionMs: Long) = Unit
        override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) = Unit
        override suspend fun skipToIndex(index: Int) = Unit
        override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun removeFromQueue(index: Int) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun pause() = Unit
        override suspend fun resume() = Unit
        override suspend fun togglePlayPause() = Unit
        override suspend fun seekTo(positionMs: Long) = Unit
        override suspend fun next() = Unit
        override suspend fun previous() = Unit
        override suspend fun setVolume(volume: Float) {
            _state.value = _state.value.copy(volume = volume.coerceIn(0f, 1f))
        }
        override suspend fun setMuted(muted: Boolean) {
            _state.value = _state.value.copy(muted = muted)
        }
        override suspend fun setShuffle(enabled: Boolean) = Unit
        override suspend fun setRepeat(mode: Repeat) = Unit
        override fun updateDsp(config: DesktopDspConfig) = Unit
        override fun setSyncRateMultiplier(multiplier: Float) = Unit
        override fun close() = Unit
    }
}
