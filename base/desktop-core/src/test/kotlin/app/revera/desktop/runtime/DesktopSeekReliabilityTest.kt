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
import app.revera.desktop.audio.AudioTestFixtures
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopSpotifyTvBridgeScript
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.SpotifyTvDrmError
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.launch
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
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DesktopSeekReliabilityTest {

    @Test
    fun remoteSeekCoalescerDropsIntermediateTargetsAndAppliesLatest() = runBlocking {
        val coalescer = DesktopRemoteSeekCoalescer()
        val firstEntered = CompletableDeferred<Unit>()
        val firstRelease = CompletableDeferred<Unit>()
        val executed = CopyOnWriteArrayList<Long>()

        val job1 = launch(Dispatchers.Default) {
            coalescer.submit(10_000L) { pos ->
                executed += pos
                firstEntered.complete(Unit)
                firstRelease.await()
            }
        }
        firstEntered.await()

        val job2 = launch(Dispatchers.Default) { coalescer.submit(20_000L) { executed += it } }
        val job3 = launch(Dispatchers.Default) { coalescer.submit(30_000L) { executed += it } }
        val job4 = launch(Dispatchers.Default) { coalescer.submit(45_000L) { executed += it } }
        delay(40L)

        firstRelease.complete(Unit)
        job1.join()
        job2.join()
        job3.join()
        job4.join()

        assertEquals(listOf(10_000L, 45_000L), executed.toList())
    }

    @Test
    fun remoteSeekCoalescerCancelsPendingTargetsOnTrackChange() = runBlocking {
        val coalescer = DesktopRemoteSeekCoalescer()
        val firstEntered = CompletableDeferred<Unit>()
        val firstRelease = CompletableDeferred<Unit>()
        val executed = CopyOnWriteArrayList<Long>()

        val job1 = launch(Dispatchers.Default) {
            coalescer.submit(15_000L) { pos ->
                executed += pos
                firstEntered.complete(Unit)
                firstRelease.await()
            }
        }
        firstEntered.await()

        val staleQueued = launch(Dispatchers.Default) { coalescer.submit(90_000L) { executed += it } }
        delay(30L)
        coalescer.cancelPending()
        firstRelease.complete(Unit)
        job1.join()
        staleQueued.join()

        assertEquals(listOf(15_000L), executed.toList())
    }

    @Test
    fun remoteClockHoldsShortSeekAndIgnoresPreSeekSnapshots() {
        var nowMs = 10_000L
        val clock = DesktopRemotePlaybackClock(seekHoldMs = 2_500L, clockMs = { nowMs })

        clock.onLocalSeek(targetMs = 10_800L, fromMs = 10_000L)
        assertTrue(clock.isHoldingSeek())
        assertEquals(10_800L, clock.heldTargetMs())

        // Pre-seek snapshot (timestamp earlier than seekIssuedAtMs) must never clear hold.
        clock.onRemoteState(samplePlayerState(positionMs = 10_750L, timestampMs = 9_900L))
        assertTrue(clock.isHoldingSeek())

        // Fresh timestamp still reporting pre-seek position must not clear short seek hold.
        nowMs = 10_100L
        clock.onRemoteState(samplePlayerState(positionMs = 10_100L, timestampMs = 10_100L))
        assertTrue(clock.isHoldingSeek())

        // Snapshot matching projected target clears the hold cleanly.
        nowMs = 10_200L
        clock.onRemoteState(samplePlayerState(positionMs = 10_950L, timestampMs = 10_200L))
        assertFalse(clock.isHoldingSeek())
        assertNull(clock.heldTargetMs())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remoteClockRefreshesDuringHoldAndDoesNotSnapBackToPreSeekRemote() = runTest {
        val ticks = ArrayList<Long>()
        var refreshes = 0
        val clock = DesktopRemotePlaybackClock(
            tickIntervalMs = 200L,
            resyncIntervalMs = 15_000L,
            seekHoldMs = 1_000L,
            clockMs = { testScheduler.currentTime },
        )
        val preSeekState = samplePlayerState(positionMs = 10_000L, timestampMs = 0L, durationMs = 180_000L)
        var stillRemote = true
        val job = launch {
            clock.runForState(
                remote = preSeekState,
                stalled = false,
                isStillRemote = { stillRemote },
                onTick = { pos, _ -> ticks += pos },
                onRefreshState = { refreshes++ },
            )
        }

        advanceTimeBy(300L)
        runCurrent()
        val ticksBeforeSeek = ticks.size
        assertTrue(ticksBeforeSeek >= 1)

        clock.onLocalSeek(targetMs = 90_000L, fromMs = 10_200L)
        // Advance past seekHoldMs (1000ms) while remote state still has pre-seek timestamp (0ms).
        advanceTimeBy(1_500L)
        runCurrent()
        stillRemote = false
        job.cancel()

        assertTrue(refreshes >= 2, "Expected proactive seek refresh and expired-hold refresh, got $refreshes")
        assertEquals(ticksBeforeSeek, ticks.size, "Clock must never emit stale pre-seek ticks while awaiting fresh post-seek snapshot")
    }

    @Test
    fun spotifyTvSeekCoalescesRapidRequestsAndNeverFallsBackToLocalEngineOnError(@TempDir tmpDir: Path) = runBlocking {
        val firstSeekEntered = CompletableDeferred<Unit>()
        val firstSeekRelease = CompletableDeferred<Unit>()
        val player = RecordingSeekRemotePlayer(
            onFirstSeek = {
                firstSeekEntered.complete(Unit)
                firstSeekRelease.await()
            },
        )
        val transport = StubRemoteTransport(player)
        val localEngine = RecordingLocalAudioEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = DesktopSpotifyTvAutoplayTest.FakeSettingsStore(
                DesktopSettings(autoplayEnabled = false, slimChromiumSpotifyAudio = true),
            ),
            auth = DesktopSpotifyTvAutoplayTest.StubAuthSession(),
            library = DesktopSpotifyTvAutoplayTest.StubLibraryStore(),
            extensions = DesktopSpotifyTvAutoplayTest.StubExtensionHost(),
            downloads = DesktopSpotifyTvAutoplayTest.StubDownloadManager(),
            lyricsResolver = DesktopSpotifyTvAutoplayTest.StubLyricsResolver(),
            audioEngine = localEngine,
            os = DesktopSpotifyTvAutoplayTest.StubOsIntegration(AudioTestFixtures.createPaths(tmpDir.toFile())),
            logger = RecordingDesktopLogger(),
            scope = scope,
            remoteTvTransport = transport,
        )
        try {
            val track = DesktopAudioTrack(
                id = "t1",
                uri = "spotify:track:1111111111111111111111",
                title = "Seek Track",
                artist = "Artist",
                durationMs = 200_000L,
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            controller.play(track)
            player.emitState(
                samplePlayerState(
                    uri = track.uri,
                    positionMs = 5_000L,
                    timestampMs = System.currentTimeMillis(),
                    durationMs = 200_000L,
                ),
            )
            assertTrue(awaitUntil { controller.playback.value.currentTrack?.uri == track.uri })

            val seek1 = launch(Dispatchers.Default) { controller.seekTo(40_000L) }
            firstSeekEntered.await()
            val seek2 = launch(Dispatchers.Default) { controller.seekTo(75_000L) }
            val seek3 = launch(Dispatchers.Default) { controller.seekTo(120_000L) }
            delay(40L)

            // Optimistic UI position tracks the latest seek immediately.
            assertEquals(120_000L, controller.playback.value.positionMs)

            firstSeekRelease.complete(Unit)
            seek1.join()
            seek2.join()
            seek3.join()

            assertEquals(listOf(40_000L, 120_000L), player.seekCalls.toList())
            assertEquals(0, localEngine.seekCalls.size)

            // A failing remote seek must refresh remote state and NEVER route to native audioEngine.
            player.failSeekWith = IOException("CDP seek timeout")
            controller.seekTo(150_000L)
            assertEquals(0, localEngine.seekCalls.size, "Remote seek error must never fall through to native engine")
            assertTrue(transport.refreshCalls.get() >= 1, "Failed remote seek should refresh remote state")
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun abLoopManualSeekPastPointBClearsLoopWhileInsideRangePreservesLoop() {
        val nowMs = 5_000L
        val ab = DesktopAbLoopController(clockMs = { nowMs })
        val uri = "spotify:track:looptest"
        ab.setPointA(uri, 10_000L)
        ab.setPointB(uri, 20_000L)
        assertTrue(ab.state.value.active)

        // Manual seek inside [0, B) keeps loop active and clears debounce.
        ab.onManualSeek(15_000L)
        assertTrue(ab.state.value.active)
        assertEquals(10_000L, ab.onPlaybackObserved(uri, positionMs = 20_100L, isPlaying = true))

        // Manual seek at/past B cancels the loop so playback does not snap back to A.
        ab.onManualSeek(25_000L)
        assertFalse(ab.state.value.active)
        assertNull(ab.onPlaybackObserved(uri, positionMs = 25_000L, isPlaying = true))
    }

    @Test
    fun spotifyTvScriptsAwaitMseSeekBindSeekedEventAndRefreshHarmonyState() {
        val script = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT
        assertTrue(script.contains("el.addEventListener('seeked'"))
        assertTrue(script.contains("pendingSeekMs"))
        assertTrue(script.contains("seekSeq"))
        assertTrue(script.contains("Promise.resolve(mse.seek(target))"))
        assertTrue(script.contains("await h.getCurrentState()"))
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(15L)
        }
        return predicate()
    }

    private fun samplePlayerState(
        uri: Uri = "spotify:track:1111111111111111111111",
        positionMs: Long,
        timestampMs: Long,
        durationMs: Long = 180_000L,
    ): PlayerState = PlayerState(
        item = NowPlaying(ItemKind.TRACK, uri, null, "Seek Track", emptyList(), null, null, durationMs),
        contextUri = uri,
        isPaused = false,
        isBuffering = false,
        positionMs = positionMs,
        timestampMs = timestampMs,
        speed = 1.0,
        shuffle = false,
        repeat = Repeat.OFF,
        restrictions = PlayerRestrictions(),
    )

    private class RecordingSeekRemotePlayer(
        private val onFirstSeek: suspend () -> Unit,
    ) : Player {
        private val _state = MutableStateFlow<PlayerState?>(null)
        override val state: StateFlow<PlayerState?> = _state
        private val _queue = MutableStateFlow<Queue?>(null)
        override val queue: StateFlow<Queue?> = _queue
        val seekCalls = CopyOnWriteArrayList<Long>()
        private val firstUsed = AtomicInteger(0)
        @Volatile var failSeekWith: Exception? = null

        fun emitState(st: PlayerState?) {
            _state.value = st
        }

        override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) = Unit
        override suspend fun pause() = Unit
        override suspend fun resume() = Unit

        override suspend fun seek(positionMs: Long) {
            failSeekWith?.let { throw it }
            seekCalls += positionMs
            if (firstUsed.compareAndSet(0, 1)) {
                onFirstSeek()
            }
        }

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

    private class StubRemoteTransport(player: Player) : RemoteSpotifyTvTransport {
        override val isReady: Boolean = true
        override val isStartingOrDownloading: Boolean = false
        override val player: StateFlow<Player?> = MutableStateFlow(player)
        private val readyFlow = MutableStateFlow(true)
        private val stalledFlow = MutableStateFlow(false)
        private val drmFlow = MutableSharedFlow<SpotifyTvDrmError>(extraBufferCapacity = 8)
        val refreshCalls = AtomicInteger(0)

        override fun isPlayerReady(player: Player): StateFlow<Boolean> = readyFlow
        override fun isPlayerStalled(player: Player): StateFlow<Boolean> = stalledFlow
        override fun drmErrors(player: Player): SharedFlow<SpotifyTvDrmError> = drmFlow
        override suspend fun awaitReady(timeoutMs: Long): Boolean = true
        override suspend fun refreshState(player: Player) { refreshCalls.incrementAndGet() }
        override suspend fun setAdMuted(muted: Boolean) = Unit
        override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) = Unit
    }

    private class RecordingLocalAudioEngine : DesktopAudioEngine {
        private val _state = MutableStateFlow(DesktopPlaybackState())
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())
        val seekCalls = CopyOnWriteArrayList<Long>()

        override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) = Unit
        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) = Unit
        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean, initialPositionMs: Long) = Unit
        override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) = Unit
        override suspend fun removeFromQueue(index: Int) = Unit
        override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun skipToIndex(index: Int) = Unit
        override suspend fun pause() = Unit
        override suspend fun resume() = Unit
        override suspend fun togglePlayPause() = Unit
        override suspend fun seekTo(positionMs: Long) { seekCalls += positionMs }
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
