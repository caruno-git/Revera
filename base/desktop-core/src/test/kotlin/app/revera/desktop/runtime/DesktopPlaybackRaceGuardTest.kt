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
import app.myspoti.host.cdp.CdpEmeAudioSync
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopSpotifyTvBridgeScript
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.SpotifyTvDrmError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DesktopPlaybackRaceGuardTest {

    @Test
    fun failedSpotifyTvPlaySilencesRemotePlayerBeforeNativeFallback(@TempDir tmpDir: Path) = runBlocking {
        val player = ControlledRemotePlayer().apply { failPlayWith = IOException("CDP timeout") }
        val transport = ControlledRemoteTransport(player)
        val engine = SimpleRecordingEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = createController(tmpDir.toFile(), scope, engine, transport)
        try {
            val t1 = track("t1", "Slow Net Track")
            controller.play(t1)

            assertTrue(player.pauseCalls.get() >= 1, "Remote player must be paused when tryPlay fails on timeout")
            assertEquals(listOf(t1.uri), engine.startedTrackUris)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun rapidPlaySupersedesSlowPlayContextAndNeverPlaysStaleContext(@TempDir tmpDir: Path) = runBlocking {
        val player = ControlledRemotePlayer()
        val transport = ControlledRemoteTransport(player)
        val engine = SimpleRecordingEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val loadStarted = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val staleTrack = track("stale1", "Old Playlist Track")
        val freshTrack = track("fresh2", "New Clicked Track")
        val slowLibrary = object : DesktopLibraryStore by DesktopSpotifyTvAutoplayTest.StubLibraryStore() {
            override suspend fun loadContext(uri: Uri): DesktopContextPage {
                loadStarted.complete(Unit)
                loadGate.await()
                return DesktopContextPage(uri, MediaKind.PLAYLIST, "Slow Playlist", tracks = listOf(staleTrack))
            }
        }
        val controller = createController(tmpDir.toFile(), scope, engine, transport, library = slowLibrary)
        try {
            val staleJob = scope.launch { controller.playContext("spotify:playlist:slow1", null, null) }
            loadStarted.await()

            controller.play(freshTrack)
            loadGate.complete(Unit)
            staleJob.join()
            delay(50L)

            assertEquals(listOf(freshTrack.uri), player.playCalls)
            assertTrue(engine.startedTrackUris.isEmpty(), "Stale context must never spill over to native engine")
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun pauseStillSendsPauseToRemotePlayerEvenWhenStateItemIsStillNull(@TempDir tmpDir: Path) = runBlocking {
        val player = ControlledRemotePlayer()
        val transport = ControlledRemoteTransport(player)
        val engine = SimpleRecordingEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = createController(tmpDir.toFile(), scope, engine, transport)
        try {
            val t1 = track("t1", "Buffering Track")
            controller.play(t1)
            assertEquals(null, player.state.value)

            controller.pause()
            assertTrue(player.pauseCalls.get() >= 1, "Pause must still reach remote player while item metadata is null")
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun staleDrmFallbackDoesNotHijackNewerUserPlay(@TempDir tmpDir: Path) = runBlocking {
        val player = ControlledRemotePlayer()
        val transport = ControlledRemoteTransport(player)
        val engine = SimpleRecordingEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pauseEntered = CompletableDeferred<Unit>()
        val pauseRelease = CompletableDeferred<Unit>()
        val t1 = track("t1", "Track One")
        val t2 = track("t2", "Track Two")
        val controller = createController(tmpDir.toFile(), scope, engine, transport)
        try {
            controller.play(t1)
            val np1 = NowPlaying(
                ItemKind.TRACK, t1.uri, null, t1.title,
                listOf(ArtistRef("spotify:artist:a", t1.artist)), null, null, t1.durationMs,
            )
            player.emitState(
                PlayerState(
                    item = np1, contextUri = t1.uri, isPaused = false, isBuffering = false,
                    positionMs = 5_000L, timestampMs = System.currentTimeMillis(), speed = 1.0,
                    shuffle = false, repeat = Repeat.OFF, restrictions = PlayerRestrictions(),
                ),
            )
            assertTrue(awaitUntil { controller.playback.value.currentTrack?.uri == t1.uri })

            // Hold deactivateAndPause inside DRM fallback while user explicitly skips to Track 2.
            player.onNextPause = {
                pauseEntered.complete(Unit)
                pauseRelease.await()
            }
            transport.emitDrmError(SpotifyTvDrmError(429, "cdp_license_http_429", t1.uri, 5_000L))
            pauseEntered.await()

            controller.play(t2)
            pauseRelease.complete(Unit)
            delay(80L)

            assertEquals(listOf(t2.uri), engine.startedTrackUris, "Stale DRM fallback for t1 must not overwrite newer t2")
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun spotifyTvAndEmeScriptsEnforceImmediatePauseAndStaleLoadGuards() {
        val tvScript = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT
        assertTrue(tvScript.contains("__reveraHostPaused"))
        assertTrue(tvScript.contains("pauseMseNow(boundMse)"))
        assertTrue(tvScript.contains("mseLoadSeq"))
        assertTrue(tvScript.contains("bridgePlaySeq"))
        assertTrue(tvScript.contains("stopMonitorTimer"))
        assertTrue(tvScript.contains("pauseAllMedia"))
        assertTrue(tvScript.contains("userPaused"))
        assertTrue(tvScript.contains("switchingTrack"))
        assertTrue(tvScript.contains("withTimeout("))
        val loadAndPlayBody = tvScript.substringAfter("const loadAndPlay =").substringBefore("const advanceTrack =")
        assertTrue(loadAndPlayBody.contains("userPaused"), "loadAndPlay must gate on explicit userPaused")
        assertTrue(!loadAndPlayBody.contains("|| pausedState ||"), "Async mse 'paused' event from previous track must never abort loadAndPlay")
        assertTrue(CdpEmeAudioSync.DOCUMENT_START_SCRIPT.contains("__reveraHostPaused"))
    }

    @Test
    fun playContextWithPreloadedTracksPublishesBufferingImmediatelyAndSkipsNetworkReload(@TempDir tmpDir: Path) = runBlocking {
        val playEntered = CompletableDeferred<Unit>()
        val playRelease = CompletableDeferred<Unit>()
        val player = ControlledRemotePlayer().apply {
            onNextPlay = {
                playEntered.complete(Unit)
                playRelease.await()
            }
        }
        val transport = ControlledRemoteTransport(player)
        val engine = SimpleRecordingEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val loadCalls = AtomicInteger(0)
        val countingLibrary = object : DesktopLibraryStore by DesktopSpotifyTvAutoplayTest.StubLibraryStore() {
            override suspend fun loadContext(uri: Uri): DesktopContextPage {
                loadCalls.incrementAndGet()
                error("loadContext must not be called when preloadedTracks are already provided")
            }
        }
        val controller = createController(tmpDir.toFile(), scope, engine, transport, library = countingLibrary)
        try {
            val t1 = track("p1", "Playlist Song 1")
            val t2 = track("p2", "Playlist Song 2")
            val job = scope.launch {
                controller.playContext(
                    uri = "spotify:playlist:instant",
                    startTrackUri = t1.uri,
                    preloadedTracks = listOf(t1, t2),
                )
            }
            playEntered.await()
            val snap = controller.playback.value
            assertTrue(snap.isBuffering, "Clicking Play must immediately publish buffering state while loading")
            assertEquals(t1.uri, snap.currentTrack?.uri)
            assertEquals(null, snap.error)
            assertEquals(0, loadCalls.get(), "Preloaded playlist tracks must avoid redundant network loadContext()")
            playRelease.complete(Unit)
            job.join()
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun failedUncachedPlayContextClearsBufferingAndPublishesError(@TempDir tmpDir: Path) = runBlocking {
        val player = ControlledRemotePlayer().apply { failPlayWith = IOException("Spotify media request timed out (network)") }
        val transport = ControlledRemoteTransport(player)
        val engine = SimpleRecordingEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val failingLibrary = object : DesktopLibraryStore by DesktopSpotifyTvAutoplayTest.StubLibraryStore() {
            override suspend fun loadContext(uri: Uri): DesktopContextPage {
                throw IOException("Unable to resolve host api-partner.spotify.com")
            }
        }
        val controller = createController(tmpDir.toFile(), scope, engine, transport, library = failingLibrary)
        try {
            controller.playContext("spotify:playlist:offline")
            val snap = controller.playback.value
            assertTrue(!snap.isBuffering, "Failed playContext must stop buffering spinner")
            assertTrue(snap.error?.contains("Unable to resolve host") == true, "Failed playContext must expose error to UI")
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    private fun createController(
        root: File,
        scope: CoroutineScope,
        engine: DesktopAudioEngine,
        transport: RemoteSpotifyTvTransport,
        library: DesktopLibraryStore = DesktopSpotifyTvAutoplayTest.StubLibraryStore(),
    ): DesktopPlaybackControllerImpl {
        val paths = DesktopPaths(
            File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
            File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
        )
        return DesktopPlaybackControllerImpl(
            settingsStore = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
                DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
            ),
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
        )
    }

    private fun track(id: String, title: String) = DesktopAudioTrack(
        id = id,
        uri = "spotify:track:$id",
        title = title,
        artist = "Artist",
        artists = listOf("Artist"),
        durationMs = 180_000L,
        source = DesktopTrackSource.SPOTIFY_WEB,
    )

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(15L)
        }
        return predicate()
    }

    private class ControlledRemotePlayer : Player {
        private val _state = MutableStateFlow<PlayerState?>(null)
        override val state: StateFlow<PlayerState?> = _state
        private val _queue = MutableStateFlow<Queue?>(null)
        override val queue: StateFlow<Queue?> = _queue
        val playCalls = CopyOnWriteArrayList<Uri>()
        val pauseCalls = AtomicInteger(0)
        @Volatile var failPlayWith: Exception? = null
        @Volatile var onNextPlay: (suspend () -> Unit)? = null
        @Volatile var onNextPause: (suspend () -> Unit)? = null

        fun emitState(st: PlayerState?) { _state.value = st }

        override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) {
            val hook = onNextPlay
            onNextPlay = null
            hook?.invoke()
            failPlayWith?.let { throw it }
            playCalls += (trackUri ?: contextUri)
        }

        override suspend fun pause() {
            pauseCalls.incrementAndGet()
            val hook = onNextPause
            onNextPause = null
            hook?.invoke()
        }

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
        override suspend fun volume(): Double = 0.8
        override suspend fun setVolume(level: Double) = Unit
        override suspend fun setSpeed(speed: Double) = Unit
    }

    private class ControlledRemoteTransport(player: Player) : RemoteSpotifyTvTransport {
        override val isReady: Boolean = true
        override val isStartingOrDownloading: Boolean = false
        override val player: StateFlow<Player?> = MutableStateFlow(player)
        private val readyFlow = MutableStateFlow(true)
        private val stalledFlow = MutableStateFlow(false)
        private val drmFlow = MutableSharedFlow<SpotifyTvDrmError>(extraBufferCapacity = 8)

        fun emitDrmError(err: SpotifyTvDrmError) { drmFlow.tryEmit(err) }

        override fun isPlayerReady(player: Player): StateFlow<Boolean> = readyFlow
        override fun isPlayerStalled(player: Player): StateFlow<Boolean> = stalledFlow
        override fun drmErrors(player: Player): SharedFlow<SpotifyTvDrmError> = drmFlow
        override suspend fun awaitReady(timeoutMs: Long): Boolean = true
        override suspend fun refreshState(player: Player) = Unit
        override suspend fun setAdMuted(muted: Boolean) = Unit
        override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) = Unit
    }

    private class SimpleRecordingEngine : DesktopAudioEngine {
        private val _state = MutableStateFlow(DesktopPlaybackState())
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())
        val startedTrackUris = CopyOnWriteArrayList<Uri>()

        override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) {
            startedTrackUris += track.uri
            _state.value = _state.value.copy(currentTrack = track, isPlaying = true, positionMs = positionMs)
        }

        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) =
            setQueue(tracks, startIndex, play, 0L)

        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean, initialPositionMs: Long) {
            val cur = tracks.getOrNull(startIndex)
            if (play && cur != null) startedTrackUris += cur.uri
            _state.value = _state.value.copy(currentTrack = cur, isPlaying = play, positionMs = initialPositionMs)
        }

        override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) = Unit
        override suspend fun removeFromQueue(index: Int) = Unit
        override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun skipToIndex(index: Int) = Unit
        override suspend fun pause() { _state.value = _state.value.copy(isPlaying = false, isBuffering = false) }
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
