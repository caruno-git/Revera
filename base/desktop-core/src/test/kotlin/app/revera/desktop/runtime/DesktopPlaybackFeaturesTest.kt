/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ItemKind
import app.myspoti.api.JamMember
import app.myspoti.api.JamSession
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.revera.desktop.contracts.DesktopAbLoopState
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopPlaybackFeaturesTest {

    @Test
    fun abLoopStateActiveFlagRequiresOrderedPoints() {
        assertFalse(DesktopAbLoopState().active)
        assertFalse(DesktopAbLoopState(pointAMs = 1_000L, pointBMs = null).active)
        assertFalse(DesktopAbLoopState(pointAMs = null, pointBMs = 5_000L).active)
        assertFalse(DesktopAbLoopState(pointAMs = 5_000L, pointBMs = 5_000L).active)
        assertFalse(DesktopAbLoopState(pointAMs = 6_000L, pointBMs = 5_000L).active)
        assertTrue(DesktopAbLoopState(pointAMs = 1_000L, pointBMs = 5_000L).active)
    }

    @Test
    fun abLoopControllerCapturesBoundsEnforcesMinSpanDebouncesAndClearsOnTrackChange() {
        var nowMs = 1_000L
        val controller = DesktopAbLoopController(clockMs = { nowMs })
        val trackA = "spotify:track:alpha"
        val trackB = "spotify:track:beta"

        // Setting B with no A and position <= 500ms is rejected.
        controller.setPointB(trackA, 500L)
        assertFalse(controller.state.value.active)
        assertNull(controller.state.value.pointBMs)

        // Setting B with no A and position > 500ms defaults A to 0ms.
        controller.setPointB(trackA, 4_000L)
        assertEquals(DesktopAbLoopState(pointAMs = 0L, pointBMs = 4_000L), controller.state.value)
        assertTrue(controller.state.value.active)

        // Moving A closer than 500ms to B drops B; setting valid B re-activates.
        controller.setPointA(trackA, 3_800L)
        assertEquals(DesktopAbLoopState(pointAMs = 3_800L, pointBMs = null), controller.state.value)
        controller.setPointB(trackA, 4_300L) // exactly +500ms -> rejected
        assertFalse(controller.state.value.active)
        controller.setPointB(trackA, 8_000L)
        assertEquals(DesktopAbLoopState(pointAMs = 3_800L, pointBMs = 8_000L), controller.state.value)

        // Does not seek before B or while paused.
        assertNull(controller.onPlaybackObserved(trackA, positionMs = 7_999L, isPlaying = true))
        assertNull(controller.onPlaybackObserved(trackA, positionMs = 8_100L, isPlaying = false))

        // Reaching B while playing returns A, then debounces for 400ms.
        assertEquals(3_800L, controller.onPlaybackObserved(trackA, positionMs = 8_000L, isPlaying = true))
        nowMs += 200L
        assertNull(controller.onPlaybackObserved(trackA, positionMs = 8_050L, isPlaying = true))
        nowMs += 200L
        assertEquals(3_800L, controller.onPlaybackObserved(trackA, positionMs = 8_050L, isPlaying = true))

        // Changing track URI clears A-B loop automatically.
        assertNull(controller.onPlaybackObserved(trackB, positionMs = 9_000L, isPlaying = true))
        assertEquals(DesktopAbLoopState(), controller.state.value)

        // Explicit clear resets bounds.
        controller.setPointA(trackB, 2_000L)
        controller.setPointB(trackB, 6_000L)
        assertTrue(controller.state.value.active)
        controller.clear()
        assertEquals(DesktopAbLoopState(), controller.state.value)
    }

    @Test
    fun sleepTimerCountsDownFadesVolumePausesAndRestoresOriginalVolume() = runTest {
        var volume = 0.8f
        var playing = true
        var pauseCount = 0
        val observedVolumes = ArrayList<Float>()

        val timer = DesktopSleepTimerController(
            scope = this,
            fadeSecondsProvider = { 4 },
            currentVolumeProvider = { volume },
            isPlayingProvider = { playing },
            setVolumeAction = { level ->
                observedVolumes += level
                volume = level
            },
            pauseAction = {
                pauseCount++
                playing = false
            },
        )

        timer.setDurationMs(6_000L)
        assertEquals(6_000L, timer.remainingMs.value)

        // After 2.1s virtual time, 2 full 1s ticks elapsed (remaining = 4s) and fade just started.
        delay(2_100L)
        assertEquals(4_000L, timer.remainingMs.value)
        assertEquals(0, pauseCount)

        // Mid-fade volume is visibly attenuated below initial 0.8f.
        delay(1_000L)
        assertEquals(3_000L, timer.remainingMs.value)
        assertTrue(volume < 0.7f, "Expected faded volume below 0.7f, got $volume")

        // Let the countdown finish completely.
        delay(3_500L)
        assertNull(timer.remainingMs.value)
        assertEquals(1, pauseCount)
        assertFalse(playing)
        assertEquals(0.8f, volume, 0.001f)
        assertTrue(observedVolumes.any { it < 0.1f }, "Expected smooth fade close to 0 before pause")
        timer.close()
    }

    @Test
    fun sleepTimerCancelMidFadeRestoresVolumeWithoutPausing() = runTest {
        var volume = 0.85f
        var pauseCount = 0

        val timer = DesktopSleepTimerController(
            scope = this,
            fadeSecondsProvider = { 4 },
            currentVolumeProvider = { volume },
            isPlayingProvider = { true },
            setVolumeAction = { level -> volume = level },
            pauseAction = { pauseCount++ },
        )

        timer.setDurationMs(5_000L)
        delay(2_600L)
        assertTrue(volume < 0.75f, "Expected volume fade in progress before cancellation, got $volume")

        // Cancelling mid-fade clears remaining time, restores original volume, and does not pause.
        timer.setMinutes(null)
        assertNull(timer.remainingMs.value)
        assertEquals(0.85f, volume, 0.001f)
        assertEquals(0, pauseCount)

        // Ensure no delayed pause fires later.
        delay(5_000L)
        assertEquals(0, pauseCount)
        timer.close()
    }

    @Test
    fun sleepTimerEndOfTrackPausesOnTrackChangeAndResetsFlag() = runTest {
        val timer = DesktopSleepTimerController(
            scope = this,
            fadeSecondsProvider = { 0 },
            currentVolumeProvider = { 0.8f },
            isPlayingProvider = { true },
            setVolumeAction = {},
            pauseAction = {},
        )
        val firstTrack = sampleTrack("1", "spotify:track:first")
        val secondTrack = sampleTrack("2", "spotify:track:second")
        val thirdTrack = sampleTrack("3", "spotify:track:third")

        timer.setMinutes(10)
        assertEquals(600_000L, timer.remainingMs.value)

        // Arming end-of-track clears any active minute countdown.
        timer.setEndOfTrack(enabled = true, currentTrackUri = firstTrack.uri)
        assertNull(timer.remainingMs.value)
        assertTrue(timer.endOfTrack.value)

        // Staying on the same track does not trigger pause.
        assertFalse(timer.onPlaybackObserved(DesktopPlaybackState(currentTrack = firstTrack, isPlaying = true)))
        assertTrue(timer.endOfTrack.value)

        // Advancing to the next track triggers pause and resets end-of-track to false.
        assertTrue(timer.onPlaybackObserved(DesktopPlaybackState(currentTrack = secondTrack, isPlaying = true)))
        assertFalse(timer.endOfTrack.value)

        // Subsequent track changes do not trigger again.
        assertFalse(timer.onPlaybackObserved(DesktopPlaybackState(currentTrack = thirdTrack, isPlaying = true)))
        timer.close()
    }

    @Test
    fun localPlayTrackerRecordsOnceAtTenSecondsSkipsPausedTimeAndLiveRadio() {
        var nowMs = 0L
        val tracker = DesktopLocalPlayTracker(clockMs = { nowMs })
        val trackA = sampleTrack("a", "spotify:track:a")
        val trackB = sampleTrack("b", "spotify:track:b")

        assertNull(tracker.onExplicitPlayStarting(trackA))
        assertNull(tracker.onPlaybackObserved(DesktopPlaybackState(currentTrack = trackA, isPlaying = true, positionMs = 0L)))

        // Play 6s, then pause for 60s (paused time must not count).
        nowMs += 6_000L
        assertNull(tracker.onPlaybackObserved(DesktopPlaybackState(currentTrack = trackA, isPlaying = false, positionMs = 6_000L)))
        nowMs += 60_000L
        assertNull(tracker.onPlaybackObserved(DesktopPlaybackState(currentTrack = trackA, isPlaying = true, positionMs = 6_000L)))

        // Play 3s more (total 9s < 10s) -> still not recorded.
        nowMs += 3_000L
        assertNull(tracker.onPlaybackObserved(DesktopPlaybackState(currentTrack = trackA, isPlaying = true, positionMs = 9_000L)))

        // Play +1s (total 10s) -> recorded once.
        nowMs += 1_000L
        assertEquals(trackA, tracker.onPlaybackObserved(DesktopPlaybackState(currentTrack = trackA, isPlaying = true, positionMs = 10_000L)))

        // Additional playback on same instance does not double-record.
        nowMs += 15_000L
        assertNull(tracker.onPlaybackObserved(DesktopPlaybackState(currentTrack = trackA, isPlaying = true, positionMs = 25_000L)))

        // Explicit start of trackB without intermediate ticks still flushes on next track start after >= 10s.
        assertNull(tracker.onExplicitPlayStarting(trackB))
        nowMs += 12_000L
        val liveTrack = DesktopRadioStation(
            uuid = "radio-1",
            name = "Live Jazz",
            streamUrl = "https://radio.example/jazz.mp3",
        ).toAudioTrack()
        assertEquals(trackB, tracker.onExplicitPlayStarting(liveTrack))

        // Live radio track is never recorded even after 30s.
        nowMs += 30_000L
        assertNull(tracker.onPlaybackObserved(DesktopPlaybackState(currentTrack = liveTrack, isPlaying = true)))
        assertNull(tracker.onExplicitPlayStarting(trackA))
    }

    @Test
    fun jamMappersMapSessionMembersAndExtractInviteTokens() {
        val session = JamSession(
            id = "jam-42",
            joinToken = "tok-xyz",
            inviteLink = null,
            members = listOf(
                JamMember("spotify:user:host", "Alice", "https://img/alice.jpg", host = true),
                JamMember("spotify:user:guest", "Bob", null, host = false),
            ),
            isHost = true,
            queueOnly = false,
        )
        val snapshot = mapJamSession(
            session = session,
            available = true,
            inviteUrl = "https://open.spotify.com/socialsession/tok-xyz",
        )
        assertTrue(snapshot.available)
        assertTrue(snapshot.active)
        assertEquals("jam-42", snapshot.sessionId)
        assertEquals("https://open.spotify.com/socialsession/tok-xyz", snapshot.inviteUrl)
        assertTrue(snapshot.isHost)
        assertEquals(2, snapshot.members.size)
        assertTrue(snapshot.members[0].isHost)
        assertFalse(snapshot.members[1].isHost)

        assertEquals("tok-xyz", extractJamJoinToken("tok-xyz"))
        assertEquals("tok-xyz", extractJamJoinToken("spotify:socialsession:tok-xyz"))
        assertEquals("tok-xyz", extractJamJoinToken("https://open.spotify.com/socialsession/tok-xyz?si=999"))
        assertEquals("", extractJamJoinToken("   "))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remoteVolumeSyncThrottlesLiveDragAndDeliversFinalTarget() = runTest {
        val sent = ArrayList<Double>()
        val sync = DesktopRemoteVolumeSync(
            scope = this,
            throttleMs = 60L,
            clockMs = { testScheduler.currentTime },
            sendVolume = { level -> sent += level },
        )

        // Rapid drag events: first dispatches immediately, intermediates coalesce, last is guaranteed.
        sync.enqueueOutbound(0.20)
        runCurrent()
        assertEquals(listOf(0.20), sent)

        advanceTimeBy(15L)
        sync.enqueueOutbound(0.35)
        advanceTimeBy(15L)
        sync.enqueueOutbound(0.50)
        advanceTimeBy(15L)
        sync.enqueueOutbound(0.72)
        runCurrent()
        assertEquals(listOf(0.20), sent)

        advanceTimeBy(20L)
        runCurrent()
        assertEquals(listOf(0.20, 0.72), sent)

        // Wait until the drain coroutine exits, then confirm a subsequent write starts fresh.
        advanceTimeBy(100L)
        runCurrent()
        sync.enqueueOutbound(0.40)
        runCurrent()
        assertEquals(listOf(0.20, 0.72, 0.40), sent)
        sync.close()
    }

    @Test
    fun remoteVolumeSyncPollsInboundRespectsGraceAndHandlesMuteStates() = runTest {
        var nowMs = 5_000L
        var remoteVol = 0.42
        val fakePlayer = FakeVolumePlayer { remoteVol }
        val sync = DesktopRemoteVolumeSync(
            scope = this,
            pollGraceMs = 1_000L,
            clockMs = { nowMs },
            sendVolume = {},
        )

        // Initial inbound sync before any local write picks up Spotify's saved volume.
        assertEquals(0.42f to false, sync.pollInbound(fakePlayer, currentVolume = 0.85f, currentMuted = false))

        // Within epsilon produces no change.
        remoteVol = 0.43
        assertNull(sync.pollInbound(fakePlayer, currentVolume = 0.42f, currentMuted = false))

        // Local write activates grace window so stale polls are ignored.
        sync.markLocalWrite()
        remoteVol = 0.15
        nowMs += 500L
        assertNull(sync.pollInbound(fakePlayer, currentVolume = 0.75f, currentMuted = false))

        // Once grace expires, external volume update is applied.
        nowMs += 600L
        assertEquals(0.15f to false, sync.pollInbound(fakePlayer, currentVolume = 0.75f, currentMuted = false))

        // External mute (0.0) remembers non-zero volume and marks muted; repeated poll returns null.
        remoteVol = 0.0
        assertEquals(0.60f to true, sync.pollInbound(fakePlayer, currentVolume = 0.60f, currentMuted = false))
        assertNull(sync.pollInbound(fakePlayer, currentVolume = 0.60f, currentMuted = true))

        // External unmute restores volume and clears muted flag.
        remoteVol = 0.65
        assertEquals(0.65f to false, sync.pollInbound(fakePlayer, currentVolume = 0.60f, currentMuted = true))
        sync.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remoteVolumeSyncAdaptsPollIntervalsSkipsIdleAfterInitialSyncAndBacksOffOnErrors() = runTest {
        val attempts = ArrayList<Double>()
        var failNext = true
        val sync = DesktopRemoteVolumeSync(
            scope = this,
            throttleMs = 50L,
            errorBackoffMs = 300L,
            clockMs = { testScheduler.currentTime },
            sendVolume = { level ->
                attempts += level
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("volume.set timed out")
                }
            },
        )
        val activeState = sampleRemotePlayerState(positionMs = 2_000L, timestampMs = 0L, isPaused = false)
        val pausedState = sampleRemotePlayerState(positionMs = 2_000L, timestampMs = 0L, isPaused = true)
        val emptyState = activeState.copy(item = null)
        assertEquals(DesktopRemoteVolumeSync.ACTIVE_POLL_INTERVAL_MS, sync.nextPollIntervalMs(activeState))
        assertEquals(DesktopRemoteVolumeSync.PAUSED_POLL_INTERVAL_MS, sync.nextPollIntervalMs(pausedState))
        assertEquals(DesktopRemoteVolumeSync.IDLE_POLL_INTERVAL_MS, sync.nextPollIntervalMs(null))
        assertEquals(DesktopRemoteVolumeSync.IDLE_POLL_INTERVAL_MS, sync.nextPollIntervalMs(emptyState))
        assertTrue(sync.shouldPollInbound(null))
        assertEquals(0.50f to false, sync.pollInbound(FakeVolumePlayer { 0.50 }, currentVolume = 0.80f, currentMuted = false))
        assertFalse(sync.shouldPollInbound(null))
        assertFalse(sync.shouldPollInbound(emptyState))
        assertTrue(sync.shouldPollInbound(activeState))
        assertTrue(sync.shouldPollInbound(pausedState))

        sync.enqueueOutbound(0.25)
        runCurrent()
        advanceTimeBy(40L)
        sync.enqueueOutbound(0.40)
        advanceTimeBy(40L)
        sync.enqueueOutbound(0.65)
        runCurrent()
        assertEquals(listOf(0.25), attempts)
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(listOf(0.25, 0.65), attempts)
        sync.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remotePlaybackClockTicksLivePositionUpdatesOsPeriodicallyAndResyncs() = runTest {
        val startMs = testScheduler.currentTime
        val remoteState = sampleRemotePlayerState(
            positionMs = 3_598L,
            timestampMs = startMs,
            durationMs = 83_000L,
            isPaused = false,
            isBuffering = false,
        )
        val ticks = ArrayList<Pair<Long, Boolean>>()
        var refreshes = 0
        val clock = DesktopRemotePlaybackClock(
            tickIntervalMs = 200L,
            osSyncIntervalMs = 1_000L,
            resyncIntervalMs = 2_000L,
            clockMs = { testScheduler.currentTime },
        )

        var stillRemote = true
        val job = launch {
            clock.runForState(
                remote = remoteState,
                stalled = false,
                isStillRemote = { stillRemote },
                onTick = { pos, syncOs -> ticks += pos to syncOs },
                onRefreshState = { refreshes++ },
            )
        }

        // Advance 2.1s with ZERO additional remote state emissions: position must tick continuously.
        advanceTimeBy(2_100L)
        runCurrent()
        stillRemote = false
        job.cancel()

        assertTrue(ticks.size >= 10, "Expected at least 10 live position ticks in 2.1s, got ${ticks.size}")
        assertEquals(3_798L, ticks.first().first)
        assertTrue(ticks.last().first >= 5_598L, "Expected position to advance >= 2s, got ${ticks.last().first}")
        assertTrue(ticks.count { it.second } in 1..3, "Expected throttled OS sync ticks, got ${ticks.count { it.second }}")
        assertTrue(refreshes >= 1, "Expected periodic refreshState resync, got $refreshes")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remotePlaybackClockRespectsSeekHoldSkipsPausedAndRefreshesBuffering() = runTest {
        val clock = DesktopRemotePlaybackClock(
            tickIntervalMs = 200L,
            bufferingInitialDelayMs = 300L,
            bufferingRetryIntervalMs = 500L,
            seekHoldMs = 1_000L,
            clockMs = { testScheduler.currentTime },
        )

        // Paused and stalled states must not emit any ticks.
        val pausedTicks = ArrayList<Long>()
        clock.runForState(
            remote = sampleRemotePlayerState(positionMs = 10_000L, timestampMs = testScheduler.currentTime, isPaused = true),
            stalled = false,
            isStillRemote = { true },
            onTick = { pos, _ -> pausedTicks += pos },
            onRefreshState = {},
        )
        clock.runForState(
            remote = sampleRemotePlayerState(positionMs = 10_000L, timestampMs = testScheduler.currentTime, isPaused = false),
            stalled = true,
            isStillRemote = { true },
            onTick = { pos, _ -> pausedTicks += pos },
            onRefreshState = {},
        )
        assertTrue(pausedTicks.isEmpty())

        // Buffering triggers quick refreshState polling so stuck buffering clears fast.
        var bufferingRefreshes = 0
        val bufJob = launch {
            clock.runForState(
                remote = sampleRemotePlayerState(positionMs = 0L, timestampMs = testScheduler.currentTime, isBuffering = true),
                stalled = false,
                isStillRemote = { true },
                onTick = { _, _ -> },
                onRefreshState = { bufferingRefreshes++ },
            )
        }
        advanceTimeBy(900L)
        runCurrent()
        bufJob.cancel()
        assertTrue(bufferingRefreshes >= 2, "Expected quick buffering refresh calls, got $bufferingRefreshes")

        // Local seek holds position until the matching remote state lands.
        clock.onLocalSeek(45_000L)
        assertTrue(clock.isHoldingSeek())
        clock.onRemoteState(sampleRemotePlayerState(positionMs = 12_000L, timestampMs = testScheduler.currentTime))
        assertTrue(clock.isHoldingSeek())
        clock.onRemoteState(sampleRemotePlayerState(positionMs = 45_200L, timestampMs = testScheduler.currentTime))
        assertFalse(clock.isHoldingSeek())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remotePlaybackClockThrottlesToOneSecondInTrayAndWidensOsSync() = runTest {
        var visible = false
        val ticks = ArrayList<Pair<Long, Boolean>>()
        val clock = DesktopRemotePlaybackClock(
            tickIntervalMs = 200L,
            osSyncIntervalMs = 5_000L,
            resyncIntervalMs = 60_000L,
            clockMs = { testScheduler.currentTime },
        )
        var stillRemote = true
        val job = launch {
            clock.runForState(
                remote = sampleRemotePlayerState(positionMs = 1_000L, timestampMs = testScheduler.currentTime),
                stalled = false,
                isStillRemote = { stillRemote },
                onTick = { pos, syncOs -> ticks += pos to syncOs },
                onRefreshState = {},
                isWindowVisible = { visible },
            )
        }

        advanceTimeBy(15_100L)
        runCurrent()
        assertEquals(15, ticks.size)
        assertEquals(1, ticks.count { it.second })

        visible = true
        advanceTimeBy(1_800L)
        runCurrent()
        stillRemote = false
        job.cancel()
        assertTrue(ticks.size >= 19, "Expected 200ms ticks to resume when window becomes visible, got ${ticks.size}")
    }

    private fun sampleRemotePlayerState(
        positionMs: Long,
        timestampMs: Long,
        durationMs: Long = 120_000L,
        isPaused: Boolean = false,
        isBuffering: Boolean = false,
    ): PlayerState = PlayerState(
        item = NowPlaying(ItemKind.TRACK, "spotify:track:coffinrock", null, "coffin rock", emptyList(), null, null, durationMs),
        contextUri = null,
        isPaused = isPaused,
        isBuffering = isBuffering,
        positionMs = positionMs,
        timestampMs = timestampMs,
        speed = 1.0,
        shuffle = false,
        repeat = Repeat.OFF,
        restrictions = PlayerRestrictions(),
    )

    private fun sampleTrack(id: String, uri: String): DesktopAudioTrack =
        DesktopAudioTrack(id = id, uri = uri, title = "Track $id", artist = "Artist $id", durationMs = 180_000L, source = DesktopTrackSource.LOCAL_FILE)

    private class FakeVolumePlayer(
        private val readVolume: () -> Double,
    ) : Player {
        override val state: StateFlow<PlayerState?> = MutableStateFlow(null)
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
        override suspend fun volume(): Double = readVolume()
        override suspend fun setVolume(level: Double) = Unit
        override suspend fun setSpeed(speed: Double) = Unit
    }
}
