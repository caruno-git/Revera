/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ItemKind
import app.myspoti.api.MediaKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.revera.desktop.audio.AudioOutputSink
import app.revera.desktop.audio.AudioStreamInfo
import app.revera.desktop.audio.DesktopAudioEngineImpl
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.PcmAudioDecoder
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopJamMode
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.jam.DesktopJamStateMapper
import app.revera.desktop.jam.ReveraJamWsServer
import app.revera.desktop.runtime.DesktopSpotifyTvAutoplayTest.FakeSettingsStore
import app.revera.desktop.runtime.DesktopSpotifyTvAutoplayTest.StubAuthSession
import app.revera.desktop.runtime.DesktopSpotifyTvAutoplayTest.StubDownloadManager
import app.revera.desktop.runtime.DesktopSpotifyTvAutoplayTest.StubExtensionHost
import app.revera.desktop.runtime.DesktopSpotifyTvAutoplayTest.StubLibraryStore
import app.revera.desktop.runtime.DesktopSpotifyTvAutoplayTest.StubLyricsResolver
import app.revera.desktop.runtime.DesktopSpotifyTvAutoplayTest.StubOsIntegration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DesktopJamAndAutoplayWiringTest {

    @Test
    fun reveraRoomGuestControlsRouteToHostWithoutSynchronizerLoopback(@TempDir tmpDir: Path) = runBlocking {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logger = RecordingDesktopLogger()
        val hostEngine = RecordingAudioEngine()
        val guestEngine = RecordingAudioEngine()
        val hostCtrl = buildController(File(tmpDir.toFile(), "host"), scope, hostEngine)
        val guestCtrl = buildController(File(tmpDir.toFile(), "guest"), scope, guestEngine)
        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            roomId = "room-wiring",
            token = "wiring-token",
            hostName = "HostPC",
            initialAllowGuestControl = true,
            bindHost = loopback,
            bindPort = 0,
            advertiseHostProvider = { loopback },
            onGuestCommand = { msg -> DesktopJamStateMapper.executeGuestCommand(msg, hostCtrl.jamPlaybackBridge, logger, "Test") },
        )
        try {
            val invite = server.start().inviteUrl
            guestCtrl.joinJam(invite)
            assertTrue(awaitCondition {
                guestCtrl.jam.value.active &&
                    guestCtrl.jam.value.mode == DesktopJamMode.REVERA_ROOM &&
                    !guestCtrl.jam.value.isHost &&
                    guestCtrl.jam.value.members.size >= 2
            })
            assertTrue(guestEngine.autoplaySuppressedFlag.get(), "Guest sync must suppress native autoplay")

            val playTrack = sampleTrack("guestplay01", "Guest Pick", "Guest Artist")
            guestCtrl.play(playTrack)
            assertTrue(awaitCondition { hostEngine.lastPlayedUri == playTrack.uri })

            val pauseBefore = hostEngine.pauseCalls.get()
            guestCtrl.pause()
            assertTrue(awaitCondition { hostEngine.pauseCalls.get() > pauseBefore })

            val resumeBefore = hostEngine.resumeCalls.get()
            guestCtrl.resume()
            assertTrue(awaitCondition { hostEngine.resumeCalls.get() > resumeBefore })

            guestEngine.emitState(DesktopPlaybackState(currentTrack = playTrack, isPlaying = true, durationMs = 180_000L))
            assertTrue(awaitCondition { guestCtrl.playback.value.isPlaying })
            val togglePauseBefore = hostEngine.pauseCalls.get()
            guestCtrl.togglePlayPause()
            assertTrue(awaitCondition { hostEngine.pauseCalls.get() > togglePauseBefore })

            guestEngine.emitState(DesktopPlaybackState(currentTrack = playTrack, isPlaying = false, durationMs = 180_000L))
            assertTrue(awaitCondition { !guestCtrl.playback.value.isPlaying })
            val toggleResumeBefore = hostEngine.resumeCalls.get()
            guestCtrl.togglePlayPause()
            assertTrue(awaitCondition { hostEngine.resumeCalls.get() > toggleResumeBefore })

            guestCtrl.seekTo(33_000L)
            assertTrue(awaitCondition { hostEngine.lastSeekMs.get() == 33_000L })

            val nextBefore = hostEngine.nextCalls.get()
            guestCtrl.next()
            assertTrue(awaitCondition { hostEngine.nextCalls.get() > nextBefore })

            val prevBefore = hostEngine.previousCalls.get()
            guestCtrl.previous()
            assertTrue(awaitCondition { hostEngine.previousCalls.get() > prevBefore })

            val queued = sampleTrack("guestqueue01", "Queued Song", "Queue Artist")
            guestCtrl.enqueue(queued)
            assertTrue(awaitCondition { hostEngine.enqueuedUris.contains(queued.uri) })

            // Anti-loopback: synchronizer calling guest jamPlaybackBridge mutates guest locally without looping back to host.
            val hostPausesStable = hostEngine.pauseCalls.get()
            val hostSeeksStable = hostEngine.seekCalls.get()
            val guestPausesBefore = guestEngine.pauseCalls.get()
            guestCtrl.jamPlaybackBridge.pause()
            guestCtrl.jamPlaybackBridge.seekTo(12_345L)
            assertTrue(awaitCondition { guestEngine.pauseCalls.get() > guestPausesBefore && guestEngine.lastSeekMs.get() == 12_345L })
            delay(150L)
            assertEquals(hostPausesStable, hostEngine.pauseCalls.get(), "Guest bridge pause must never loop back to host")
            assertEquals(hostSeeksStable, hostEngine.seekCalls.get(), "Guest bridge seek must never loop back to host")

            guestCtrl.leaveJam()
            assertTrue(awaitCondition { !guestCtrl.jam.value.active && !guestEngine.autoplaySuppressedFlag.get() })
        } finally {
            guestCtrl.close()
            hostCtrl.close()
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun setQueueWithInitialPositionStartsAtTargetWithoutZeroFlashAndJamBridgeUsesFourArgOverload(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val observedPositions = CopyOnWriteArrayList<Long>()
        val lastDecoderSeek = AtomicLong(-1L)
        val engine = DesktopAudioEngineImpl(
            paths = testPaths(tmpDir.toFile()),
            settingsStore = FakeSettingsStore(DesktopSettings(autoplayEnabled = false)),
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            sinkFactory = { sr, ch -> SilentSink(sr, ch) },
            librespotOpener = { FakePcmDecoder(durationMs = 120_000L, totalFrames = 44_100 * 120, onSeek = lastDecoderSeek::set) },
        )
        val t1 = librespotTrack("pos0001", "Track One")
        val t2 = librespotTrack("pos0002", "Track Two")
        val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            engine.state.collect { st ->
                if (st.currentTrack?.id == t1.id) observedPositions += st.positionMs
            }
        }
        try {
            engine.setQueue(listOf(t1, t2), startIndex = 0, play = true, initialPositionMs = 45_000L)
            assertTrue(awaitCondition { lastDecoderSeek.get() == 45_000L && observedPositions.isNotEmpty() && !engine.state.value.isBuffering })
            assertTrue(observedPositions.all { it >= 45_000L }, "Must never flash 0ms; saw $observedPositions")

            val recEngine = RecordingAudioEngine()
            val ctrl = buildController(File(tmpDir.toFile(), "bridge"), scope, recEngine)
            try {
                ctrl.jamPlaybackBridge.playTrack(t1, listOf(t1, t2), 45_000L)
                assertTrue(awaitCondition { recEngine.lastSetQueueInitialPosMs.get() == 45_000L })
                assertEquals(0, recEngine.seekCalls.get())
            } finally {
                ctrl.close()
            }
        } finally {
            collector.cancel()
            engine.close()
            scope.cancel()
        }
    }

    @Test
    fun nativeEngineSuppressesAutoplayWhenGuestSyncSuppressed(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val nativeProviderCalls = AtomicInteger(0)
        val recTrack = librespotTrack("auto001", "Recommended")
        val engine = DesktopAudioEngineImpl(
            paths = testPaths(tmpDir.toFile()),
            settingsStore = FakeSettingsStore(DesktopSettings(autoplayEnabled = true)),
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            sinkFactory = { sr, ch -> SilentSink(sr, ch) },
            librespotOpener = { FakePcmDecoder(durationMs = 200L, totalFrames = 2_048) },
            autoplayProvider = { _, _ ->
                nativeProviderCalls.incrementAndGet()
                listOf(recTrack)
            },
        )
        try {
            val t1 = librespotTrack("seed001", "Seed Track")
            engine.setAutoplaySuppressed(true)
            engine.setQueue(listOf(t1), startIndex = 0, play = true)
            assertTrue(awaitCondition { !engine.state.value.isPlaying && !engine.state.value.isBuffering })
            delay(80L)
            assertEquals(0, nativeProviderCalls.get(), "Native autoplay must not fire while suppressed")
            assertEquals(1, engine.state.value.queue.size)

            engine.setAutoplaySuppressed(false)
            engine.setQueue(listOf(t1), startIndex = 0, play = true)
            assertTrue(awaitCondition { nativeProviderCalls.get() >= 1 && engine.state.value.queue.size >= 2 })
        } finally {
            engine.close()
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun spotifyTvDriverSuppressesAutoplayWhenSuppressedAndRetriesAfterAddToQueueFailure() = runTest {
        var suppressed = true
        var nowMs = 1_000L
        val recCalls = AtomicInteger(0)
        val player = FlakySpotifyTvPlayer()
        val session = DesktopAutoplaySessionState()
        val rec1 = sampleTrack("4uLU6hMCjMI75M1A2tKUQC", "Retry Track 1", "Artist R1")
        val rec2 = sampleTrack("7ouMYWpwJ422jRcDASZB7P", "Retry Track 2", "Artist R2")
        val driver = DesktopSpotifyTvAutoplayDriver(
            scope = this,
            settingsStore = FakeSettingsStore(DesktopSettings(autoplayEnabled = true)),
            sessionState = session,
            logger = RecordingDesktopLogger(),
            activeProvider = { true },
            recommendTracks = { _, _, _, _, _ ->
                recCalls.incrementAndGet()
                listOf(rec1, rec2)
            },
            autoplaySuppressedProvider = { suppressed },
            clockMs = { nowMs },
        )
        val current = NowPlaying(ItemKind.TRACK, "spotify:track:1111111111111111111111", null, "Current", emptyList(), null, null, 180_000L)
        val upcoming = NowPlaying(ItemKind.TRACK, "spotify:track:2222222222222222222222", null, "Next", emptyList(), null, null, 180_000L, provider = "context")
        val emptyState = PlayerState(current, null, next = null, isPaused = false, isBuffering = false, positionMs = 1_000L, timestampMs = nowMs, speed = 1.0, shuffle = false, repeat = Repeat.OFF, restrictions = PlayerRestrictions())
        val emptyQueue = Queue(current, emptyList(), emptyList())

        player.emit(emptyState, Queue(current, emptyList(), listOf(upcoming)))
        driver.onRemoteState(player, emptyState, Queue(current, emptyList(), listOf(upcoming)))
        player.emit(emptyState, emptyQueue)
        driver.onRemoteState(player, emptyState, emptyQueue)
        advanceUntilIdle()
        assertFalse(driver.tryManualNextOrAutoplay(player))
        assertEquals(0, recCalls.get())
        assertTrue(player.addedQueues.isEmpty())

        suppressed = false
        player.failNextAddToQueue.set(true)
        driver.onRemoteState(player, emptyState, emptyQueue)
        advanceUntilIdle()
        assertEquals(1, recCalls.get())
        assertTrue(player.addedQueues.isEmpty())
        val excludedAfterFailure = session.excludeKeysSnapshot()
        assertFalse(excludedAfterFailure.contains("u:${rec1.uri.lowercase()}"))
        assertFalse(excludedAfterFailure.contains("u:${rec2.uri.lowercase()}"))

        nowMs += 11_000L
        driver.onRemoteState(player, emptyState, emptyQueue)
        advanceUntilIdle()
        assertEquals(listOf(listOf(rec1.uri, rec2.uri)), player.addedQueues)
        val excludedAfterSuccess = session.excludeKeysSnapshot()
        assertTrue(excludedAfterSuccess.contains("u:${rec1.uri.lowercase()}"))
        assertTrue(excludedAfterSuccess.contains("u:${rec2.uri.lowercase()}"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun seedSpotifyTvContextAsyncMergesAnchorsWithoutWipingFastSkipPenalties() = runTest {
        val playlistUri = "spotify:playlist:asyncpl01"
        val session = DesktopAutoplaySessionState()
        session.resetForContext(playlistUri, emptyList(), 0)

        val skipped = sampleTrack("skip111111111111111111", "Fast Skipped", "Penalized Artist")
        session.recordFastSkip(skipped, activeListenMs = 4_000L)
        val penaltyBefore = session.artistSkipPenalty("Penalized Artist")
        assertTrue(penaltyBefore > 0.0)

        val anchors = listOf(
            sampleTrack("anc1111111111111111111", "Anchor One", "Artist Alpha"),
            sampleTrack("anc2222222222222222222", "Anchor Two", "Artist Beta"),
            sampleTrack("anc3333333333333333333", "Anchor Three", "Artist Gamma"),
        )
        val library = StubLibraryStore(DesktopContextPage(playlistUri, MediaKind.PLAYLIST, "Playlist", tracks = anchors))
        seedSpotifyTvContextAsync(this, library, session, RecordingDesktopLogger(), playlistUri, anchors.first().uri) { playlistUri }
        advanceUntilIdle()

        assertEquals(penaltyBefore, session.artistSkipPenalty("Penalized Artist"), 0.0001)
        val seeds = session.selectSlidingSeeds(null, emptyList(), maxSeeds = 3).map { it.uri }.toSet()
        assertEquals(anchors.map { it.uri }.toSet(), seeds)
    }

    private suspend fun awaitCondition(timeoutMs: Long = 4_000L, check: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return true
            delay(20L)
        }
        return check()
    }

    private fun buildController(root: File, scope: CoroutineScope, engine: DesktopAudioEngine) = DesktopPlaybackControllerImpl(
        settingsStore = FakeSettingsStore(), auth = StubAuthSession(), library = StubLibraryStore(),
        extensions = StubExtensionHost(), downloads = StubDownloadManager(), lyricsResolver = StubLyricsResolver(),
        audioEngine = engine, os = StubOsIntegration(testPaths(root)), logger = RecordingDesktopLogger(), scope = scope,
        autoplaySession = DesktopAutoplaySessionState(),
    )

    private fun testPaths(root: File) = DesktopPaths(
        File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"),
        File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"),
    )

    private fun sampleTrack(id: String, title: String, artist: String) = DesktopAudioTrack(
        id = id, uri = "spotify:track:$id", title = title, artist = artist, artists = listOf(artist),
        durationMs = 180_000L, source = DesktopTrackSource.SPOTIFY_WEB,
    )

    private fun librespotTrack(id: String, title: String) = DesktopAudioTrack(
        id = id, uri = "spotify:track:$id", title = title, artist = "Artist $id", artists = listOf("Artist $id"),
        durationMs = 120_000L, source = DesktopTrackSource.SPOTIFY_WEB,
        sourceExtensionId = DesktopLibrespotService.PROVIDER_ID,
        streamUrl = "${DesktopLibrespotService.URI_SCHEME}spotify:track:$id",
    )

    private class SilentSink(override val sampleRateHz: Int, override val channels: Int) : AudioOutputSink {
        override val deviceName = "SilentTestSink"; override val bufferedMs = 0L; override val underrunCount = 0L
        override fun start() = Unit; override fun pause() = Unit; override fun flush() = Unit
        override fun setVolume(volume: Float, muted: Boolean) = Unit
        override fun writeInterleavedFloat(samples: FloatArray, frameCount: Int) = frameCount; override fun close() = Unit
    }

    private class FakePcmDecoder(durationMs: Long, private val totalFrames: Int, private val onSeek: (Long) -> Unit = {}) : PcmAudioDecoder {
        override val info = AudioStreamInfo(44_100, 2, 16, durationMs, 320, "vorbis", "ogg", "Fake")
        private var posFrames = 0
        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
            val rem = (totalFrames - posFrames).coerceAtLeast(0)
            if (rem == 0) return 0
            val count = minOf(maxFrames, rem)
            posFrames += count
            return count
        }
        override fun seekMs(positionMs: Long): Boolean {
            onSeek(positionMs)
            posFrames = ((positionMs * 44_100L) / 1000L).toInt().coerceIn(0, totalFrames)
            return true
        }
        override fun close() = Unit
    }

    private class FlakySpotifyTvPlayer : Player {
        private val _state = MutableStateFlow<PlayerState?>(null)
        override val state: StateFlow<PlayerState?> = _state
        private val _queue = MutableStateFlow<Queue?>(null)
        override val queue: StateFlow<Queue?> = _queue
        val failNextAddToQueue = AtomicBoolean(false)
        val addedQueues = CopyOnWriteArrayList<List<Uri>>()
        fun emit(state: PlayerState?, queue: Queue?) { _queue.value = queue; _state.value = state }
        override suspend fun addToQueue(uris: List<Uri>) {
            if (failNextAddToQueue.compareAndSet(true, false)) throw IOException("QUEUE_OPERATION_FORBIDDEN")
            addedQueues += uris
        }
        override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) = Unit
        override suspend fun pause() = Unit; override suspend fun resume() = Unit; override suspend fun seek(positionMs: Long) = Unit
        override suspend fun next() = Unit; override suspend fun previous() = Unit; override suspend fun setShuffle(on: Boolean) = Unit
        override suspend fun setRepeat(mode: Repeat) = Unit; override suspend fun removeFromQueue(items: List<NowPlaying>) = Unit
        override suspend fun clearQueue() = Unit; override suspend fun skipTo(item: NowPlaying) = Unit
        override suspend fun playNext(uris: List<Uri>) = addToQueue(uris); override suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) = addToQueue(uris)
        override suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean) = Unit; override suspend fun volume() = 0.85
        override suspend fun setVolume(level: Double) = Unit; override suspend fun setSpeed(speed: Double) = Unit
    }

    private class RecordingAudioEngine : DesktopAudioEngine {
        private val _state = MutableStateFlow(DesktopPlaybackState())
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())
        val pauseCalls = AtomicInteger(0); val resumeCalls = AtomicInteger(0); val seekCalls = AtomicInteger(0)
        val nextCalls = AtomicInteger(0); val previousCalls = AtomicInteger(0)
        val lastSeekMs = AtomicLong(-1L); val lastSetQueueInitialPosMs = AtomicLong(-1L)
        val enqueuedUris = CopyOnWriteArrayList<Uri>()
        val autoplaySuppressedFlag = AtomicBoolean(false)
        @Volatile var lastPlayedUri: String? = null
        fun emitState(next: DesktopPlaybackState) { _state.value = next }
        override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) {
            lastPlayedUri = track.uri
            _state.value = _state.value.copy(currentTrack = track, isPlaying = true, positionMs = positionMs, queue = listOf(track), queueIndex = 0)
        }
        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) = setQueue(tracks, startIndex, play, 0L)
        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean, initialPositionMs: Long) {
            lastSetQueueInitialPosMs.set(initialPositionMs)
            lastPlayedUri = tracks.getOrNull(startIndex)?.uri
            _state.value = _state.value.copy(currentTrack = tracks.getOrNull(startIndex), isPlaying = play, positionMs = initialPositionMs, queue = tracks, queueIndex = startIndex)
        }
        override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) { tracks.forEach { enqueuedUris += it.uri } }
        override suspend fun removeFromQueue(index: Int) = Unit; override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun clearQueue() = Unit; override suspend fun skipToIndex(index: Int) = Unit
        override suspend fun pause() { pauseCalls.incrementAndGet(); _state.value = _state.value.copy(isPlaying = false) }
        override suspend fun resume() { resumeCalls.incrementAndGet(); _state.value = _state.value.copy(isPlaying = true) }
        override suspend fun togglePlayPause() { if (_state.value.isPlaying) pause() else resume() }
        override suspend fun seekTo(positionMs: Long) { seekCalls.incrementAndGet(); lastSeekMs.set(positionMs); _state.value = _state.value.copy(positionMs = positionMs) }
        override suspend fun next() { nextCalls.incrementAndGet() }
        override suspend fun previous() { previousCalls.incrementAndGet() }
        override suspend fun setVolume(volume: Float) = Unit; override suspend fun setMuted(muted: Boolean) = Unit
        override suspend fun setShuffle(enabled: Boolean) = Unit; override suspend fun setRepeat(mode: Repeat) = Unit
        override fun updateDsp(config: DesktopDspConfig) = Unit
        override fun setAutoplaySuppressed(suppressed: Boolean) { autoplaySuppressedFlag.set(suppressed) }
        override fun close() = Unit
    }
}
