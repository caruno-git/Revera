// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/**
 * Playback state machine and telemetry driver for [NativeEngine]: applies server `replace_state`
 * pushes, drives [DrmPlayer] loads and transitions, tracks real played time from player events,
 * and emits state/melody reports at the exact milestones expected by Spotify's Web Player protocol.
 */
internal class NativeEngineStateMachine(
    private val player: DrmPlayer,
    private val env: Environment,
    private val config: EngineConfig,
    private val scope: CoroutineScope,
    private val lock: Mutex,
    private val resolver: Resolver,
    private val licences: Licences,
    private val timeline: Timeline,
    private val transport: NativeEngineTransport,
    private val emit: (EngineEvent) -> Unit,
) {
    private val nowState = NativeEngineNowState(player, env)
    val now: StateFlow<NativeEngine.Now?> get() = nowState.now

    private val _playsElsewhere = MutableStateFlow(false)
    val playsElsewhere: StateFlow<Boolean> = _playsElsewhere

    var lowestQuality = false

    private var machine: StateMachine? = null
    private var stateIndex = -1
    @Volatile var current: Playback? = null
        private set
    private var flushOnFirstPlay = false
    private var lastSkippedFromTrack: SmTrack? = null
    private var duplicateSkipsInRow = 0

    private val lookahead = NativeEngineLookahead(scope, lock, resolver, licences, player, emit)
    private val adRecovery = NativeEngineAdRecovery(
        scope = scope,
        lock = lock,
        emit = emit,
        sendSkipNext = { transport.sendCommand("skip_next") },
    )

    val currentMachineId: String? get() = machine?.id

    private class OutgoingPlayback(
        val playback: Playback,
        val machineId: String?,
        val metrics: PlaybackMetrics,
        val nowMs: Long,
        val licenceLatencyMs: Long,
    )

    fun setSpeed(speed: Double) = nowState.setSpeed(speed, current?.track)

    suspend fun closeCurrentPlayback() {
        lookahead.take()
        // A report the server refuses must not keep the device registered and the socket open.
        current?.let {
            runCatching { finalize(it, "endplay", null) }
            player.stop()
        }
        current = null
    }

    fun hasNoPlayingNextLocked(): Boolean {
        val p = current ?: return false
        val sm = machine ?: return false
        val state = sm.stateFor(stateIndex, p.stateId) ?: return false
        if (state.options?.repeatingTrack == true) return false
        val resolved = sm.nextAfter(state, p.track)
        return resolved == null || resolved.first.paused
    }

    fun hasNoNonAutoplayNextLocked(): Boolean {
        val p = current ?: return false
        val sm = machine ?: return false
        val state = sm.stateFor(stateIndex, p.stateId) ?: return false
        if (state.options?.repeatingTrack == true) return false
        val resolved = sm.nextAfter(state, p.track)
        return resolved == null || resolved.first.paused || resolved.second.trackProvider == "autoplay"
    }

    fun selectJumpTargetLocked(steps: Int, queue: () -> NativeEngine.ForwardQueue?): JsonObject? {
        val snapshot = queue() ?: return null
        val playback = current ?: return null
        val state = machine?.states?.getOrNull(stateIndex)?.takeIf { it.id == playback.stateId } ?: return null
        val uri = playback.track.metadata.uri
        val anchor = snapshot.anchorOf(uri, state.trackUid) ?: return null
        if (anchor != 0 || (!state.trackUid.isNullOrBlank() && snapshot.current.uid != state.trackUid)) {
            // The page may still be showing a previous track. Anchor to the native state,
            // and do not use its remaining order unless the next transition agrees as well.
            val nativeNext = machine.resolveTransition(state.transitions.skipNext)?.third ?: return null
            if (snapshot.entryAt(anchor + 1)?.uri != nativeNext.metadata.uri) return null
        }
        val target = snapshot.entryAt(anchor + steps) ?: return null
        if (!target.uri.startsWith("spotify:track:") &&
            !target.uri.startsWith("spotify:episode:") &&
            !target.uri.startsWith("spotify:chapter:")
        ) return null
        if (target.uid.isNullOrBlank() && !snapshot.isUniqueUpcoming(target.uri)) return null
        return targetTrackFields(target.uri, target.uid)
    }

    // ---------------------------------------------------------------- dealer state application

    suspend fun replaceState(cmd: TrackPlaybackCommand) {
        val sm = cmd.stateMachine
        val index = cmd.stateRef?.stateIndex
        if (sm == null || sm.states.isEmpty() || index == null || index !in sm.states.indices) {
            // Playback moved to another device: `state_clear` with no state_ref (connect capture).
            // Remember the song before the state is cleared: the caller needs it to pull playback back.
            val takenUri = current?.track?.metadata?.uri
            val takenPosition = current?.lastPosition ?: 0L
            lookahead.take()
            transport.ackCommand()
            current?.let { finalize(it, "remote", null); player.stop() }
            current = null
            machine = null
            _playsElsewhere.value = true
            nowState.publishPlayback(null, 0, false)
            emit(EngineEvent.PlaybackTaken(takenUri, takenPosition))
            putState(null, null, false, null, null, "state_clear")
            return
        }
        _playsElsewhere.value = false
        val state = sm.states[index]
        val paused = cmd.stateRef.paused
        val seekTo = cmd.seekTo?.toLong()
        val cur = current
        if (cur == null || cur.stateId != state.id) {
            replaceWithNewTrack(sm, index, state, paused, seekTo, cur)
            return
        }
        transport.ackCommand()
        machine = sm
        stateIndex = index
        applySameStateUpdate(cur, paused, seekTo)
    }

    private suspend fun replaceWithNewTrack(
        sm: StateMachine,
        index: Int,
        state: SmState,
        paused: Boolean,
        seekTo: Long?,
        cur: Playback?,
    ) {
        val track = sm.tracks.getOrNull(state.track) ?: run {
            transport.ackCommand()
            throw EngineException.Protocol("state ${state.id}: no track ${state.track}")
        }
        val outgoing = cur?.let { OutgoingPlayback(it, machine?.id, player.metrics(), env.nowMs(), licences.lastLicenceLatencyMs) }
        val prevTrack = cur?.track ?: lastSkippedFromTrack
        val stepCmd = transport.lastCommandEndpoint.takeIf { it == "skip_next" || it == "skip_prev" }
        if (stepCmd != null &&
            duplicateSkipsInRow < 3 &&
            state.trackProvider != "queue" &&
            state.options?.repeatingTrack != true &&
            isDuplicateRelease(prevTrack, track)
        ) {
            duplicateSkipsInRow++
            lastSkippedFromTrack = prevTrack
            lookahead.take()
            current = null
            machine = sm
            stateIndex = index
            try {
                if (cur != null) player.stop()
            } finally {
                transport.ackCommand(env.nowMs())
                finalizeOutgoing(outgoing, state.id)
            }
            reportDuplicateAndSkip(track, state.id, paused, cur?.lastPosition, stepCmd, "duplicate skip failed")
            return
        }
        duplicateSkipsInRow = 0
        lastSkippedFromTrack = null
        machine = sm
        stateIndex = index
        val duration = track.metadata.duration
        val previous = cur?.takeIf { it.track.metadata.uri == track.metadata.uri }?.lastPosition
        val initial = state.initialPlaybackPosition ?: 0L
        val requested = seekTo ?: initial
        // A corrupt server resume offset must not seek to EOF and skip the song.
        val start = safeLoadPosition(requested, duration, previous)
        if (start != requested) emit(EngineEvent.Failure("invalid load position $requested ms for $duration ms; using $start ms"))
        load(state, track, start, paused, "remote", cur?.lastPosition, outgoing, acknowledgeAtMs = env.nowMs())
    }

    private suspend fun applySameStateUpdate(cur: Playback, paused: Boolean, seekTo: Long?) {
        var acted = false
        if (seekTo != null) {
            if (seekTo >= 0L && (cur.durationMs <= 0L || seekTo <= cur.durationMs)) {
                cur.pending = Playback.Pending.Seek(cur.lastPosition)
                player.seekTo(seekTo)
                acted = true
            } else {
                emit(EngineEvent.Failure("invalid seek position $seekTo ms for ${cur.durationMs} ms; ignored"))
            }
        }
        if (paused != cur.wantPaused) {
            cur.wantPaused = paused
            val confirmed = (cur.pending as? Playback.Pending.Paused)?.position
            if (paused && confirmed != null) {
                cur.pending = null
                timeline.pausedChanged(cur, true, confirmed)
                putState(cur, "pause", confirmed, confirmed, speed = 0)
            } else {
                if (cur.pending !is Playback.Pending.Seek) cur.pending = if (paused) Playback.Pending.Pause else Playback.Pending.Resume
                if (paused) player.pause() else player.resume()
            }
            acted = true
        }
        // Options or queue changed around the same track (shuffle, repeat, add to queue).
        if (!acted) putState(cur, "modify_current_state", cur.lastPosition, cur.lastPosition)
    }

    private suspend fun reportDuplicateAndSkip(
        track: SmTrack,
        stateId: String,
        paused: Boolean,
        previousPosition: Long?,
        stepCmd: String,
        failurePrefix: String,
    ) {
        val file = Resolver.chooseFile(track, transport.formatFilter, lowestQuality)
        if (file != null) {
            val sub = Bodies.SubState(0, 0, track.metadata.duration, file.bitrate, file.format, file.audioQuality)
            putState(machine?.id, stateId, paused, sub, previousPosition, "before_track_load")
        }
        scope.launch {
            runCatching { transport.sendCommand(stepCmd) }
                .onFailure { emit(EngineEvent.Failure("$failurePrefix: ${it.message}")) }
        }
    }

    // ---------------------------------------------------------------- loading and finalizing

    /** [track] comes from the same state machine as [state]: a PUT answer in between may renumber tracks. */
    private suspend fun load(
        state: SmState,
        track: SmTrack,
        position: Long,
        paused: Boolean,
        reasonStart: String,
        previousPosition: Long?,
        outgoing: OutgoingPlayback? = null,
        acknowledgeAtMs: Long? = null,
    ) {
        if (track.contentType == "AD") {
            adRecovery.handleAdTrack(
                state = state,
                track = track,
                paused = paused,
                previousPosition = previousPosition,
                acknowledgeAtMs = acknowledgeAtMs,
                hasCurrentPlayback = { current != null },
                currentMachine = { machine },
                onStopForAd = {
                    lookahead.take()
                    current = null
                    try {
                        player.stop()
                    } finally {
                        if (acknowledgeAtMs != null) transport.ackCommand(acknowledgeAtMs)
                        finalizeOutgoing(outgoing, state.id)
                    }
                },
                onAckOnly = { transport.ackCommand(it) },
                loadMusic = { idx, foundState, foundTrack, isPaused, prevPos ->
                    stateIndex = idx
                    load(foundState, foundTrack, 0, isPaused, "remote", prevPos)
                },
            )
            return
        }
        adRecovery.clearBlock()
        emit(EngineEvent.TrackLoading(track.metadata.uri, state.id))
        val file = Resolver.chooseFile(track, transport.formatFilter, lowestQuality)
            ?: throw EngineException.Protocol("no playable file for ${track.metadata.uri}")
        nowState.publishTrack(track, position, false, buffering = !paused, provider = state.trackProvider)
        val t0 = env.nowMs()
        val pending = lookahead.take(file.fileId)
        val p = try {
            val media = resolver.cached(file.fileId)
                ?: pending?.await()?.takeIf(resolver::isFresh)?.also(resolver::remember)
                ?: resolver.resolve(track, file)
            val playback = Playback(
                state.id, track, file, media, position, paused, reasonStart, t0, env.nowMs() - t0,
                trackProvider = state.trackProvider,
            )
            current = playback
            nowState.publishPlayback(playback, position, false, buffering = !paused)
            nowState.applySpeedFor(track.metadata.uri, track.contentType)
            player.load(media, position, !paused, licences.channel())
            playback
        } finally {
            pending?.cancel()
            if (acknowledgeAtMs != null) transport.ackCommand(acknowledgeAtMs)
            finalizeOutgoing(outgoing, state.id)
        }
        putState(p, "before_track_load", position, previousPosition, speed = 0)
        transport.melody(
            listOf(Bodies.melodyMessage("jssdk_playback_start", Reports.playbackStart(p, transport.sessionId))),
            transport.harmonySdkId,
        )
        timeline.opened(p, transport.volume)
    }

    private suspend fun finalizeOutgoing(outgoing: OutgoingPlayback?, nextStateId: String) {
        if (outgoing == null) return
        val p = outgoing.playback
        runCatching {
            finalize(
                p, "remote", nextStateId, keepMachine = true, machineId = outgoing.machineId,
                metrics = outgoing.metrics, now = outgoing.nowMs, licenceLatencyMs = outgoing.licenceLatencyMs,
            )
        }.onFailure { emit(EngineEvent.Failure("finalize of ${p.track.metadata.uri}: ${it.message}")) }
    }

    /**
     * End of one track: melody verification + stats, then the `track_data_finalized` PUT (real1 and
     * end-of-track order). [putPosition] is the last position the player reported, 150062 in the
     * PUT while melody said `ms_end_position` 150227 for the same natural end.
     *
     * At a natural end the Web Player sent the next `before_track_load` 10 ms after this PUT with
     * the same `state_machine_id`, i.e. without waiting for its answer, and later reports used the
     * answer to `before_track_load` (end-of-track, 2026-11-10). [keepMachine] does the same.
     */
    private suspend fun finalize(
        p: Playback,
        reasonEnd: String,
        nextPlaybackId: String?,
        putPosition: Long = p.lastPosition,
        keepMachine: Boolean = false,
        machineId: String? = machine?.id,
        metrics: PlaybackMetrics = player.metrics(),
        now: Long = env.nowMs(),
        licenceLatencyMs: Long = licences.lastLicenceLatencyMs,
    ) {
        timeline.position(p, p.lastPosition, if (reasonEnd == "trackdone") 5 else 6)
        transport.melody(
            listOf(
                Bodies.melodyMessage("track_stream_verification", Reports.streamVerification(p, transport.sessionId, nextPlaybackId)),
                Bodies.melodyMessage("jssdk_playback_stats", Reports.playbackStats(p, metrics, transport.sessionId, reasonEnd, licenceLatencyMs, now, config.playbackStrategy)),
            ),
            transport.harmonySdkId,
        )
        putState(
            p, "track_data_finalized", putPosition, putPosition,
            stats = Reports.finalizedStats(p, metrics, licenceLatencyMs, now, config.playbackStrategy),
            duration = p.fileDurationMs, applyAnswer = !keepMachine, machineId = machineId,
        )
    }

    // ---------------------------------------------------------------- player input

    fun publishPlayerEvent(p: Playback?, e: PlayerEvent) = nowState.publishPlayerEvent(p, current, e)

    suspend fun processPlayerEvent(playback: Playback?, e: PlayerEvent) = lock.withLock {
        val p = current?.takeIf { it === playback } ?: return@withLock
        when (e) {
            is PlayerEvent.Loaded -> p.durationMs = e.durationMs
            is PlayerEvent.Playing -> onPlaying(p, e.positionMs)
            is PlayerEvent.Position -> { p.advanceTo(e.positionMs); progress(p, e.positionMs) }
            is PlayerEvent.Buffering -> p.advanceTo(e.positionMs)
            is PlayerEvent.Paused -> onPaused(p, e.positionMs)
            is PlayerEvent.Seeked -> onSeeked(p, e.positionMs)
            is PlayerEvent.Ended -> {
                val shown = p.lastPosition
                // Played time runs to the file's end: ms_played 29475 = 150227 - 120752 (end-of-track)
                // and 151238 = 153889 - 2651 (real1), although the last position report was earlier.
                // A player whose measured duration overshoots the file's (150274) is clamped to it.
                val end = if (p.fileDurationMs in shown..e.positionMs) p.fileDurationMs else e.positionMs
                p.advanceTo(end)
                p.playing = false
                trackEnded(p, shown)
            }
            is PlayerEvent.Error -> emit(EngineEvent.Failure("player: ${e.message} at ${e.positionMs} ms"))
        }
        val nowMs = env.nowMs()
        if (timeline.lastFlushMs == 0L) timeline.lastFlushMs = nowMs
        else if (nowMs - timeline.lastFlushMs >= 120_000) transport.flushTimeline(timeline)
    }

    private suspend fun onPlaying(p: Playback, positionMs: Long) {
        p.advanceTo(positionMs)
        p.playing = true
        p.countedFrom = positionMs
        if (p.pending is Playback.Pending.Paused) p.pending = null
        if (p.firstPlayWallMs == 0L) {
            p.firstPlayWallMs = env.nowMs()
            timeline.firstPlay(p, positionMs)
            // The timeline went out right after the next track's first audio following a
            // natural end, and 120 s after that (end-of-track: +0.45 s, then +120 s).
            if (flushOnFirstPlay) {
                flushOnFirstPlay = false
                transport.flushTimeline(timeline)
            }
            if (config.preloadBeforeEndMs == null) preloadNext(p)
        }
        if (p.pending == Playback.Pending.Resume) {
            p.pending = null
            // Before `started_playing` the first audio is reported by that one instead.
            if (p.started) {
                timeline.pausedChanged(p, false, positionMs)
                putState(p, "resume", positionMs, positionMs)
            }
        }
        progress(p, positionMs)
    }

    private suspend fun onPaused(p: Playback, positionMs: Long) {
        p.advanceTo(positionMs)
        p.playing = false
        p.countedFrom = null
        when (p.pending) {
            Playback.Pending.Pause -> {
                p.pending = null
                timeline.pausedChanged(p, true, positionMs)
                putState(p, "pause", positionMs, positionMs, speed = 0)
            }
            null, is Playback.Pending.Paused -> p.pending = Playback.Pending.Paused(positionMs)
            Playback.Pending.Resume, is Playback.Pending.Seek -> {}
        }
    }

    private suspend fun onSeeked(p: Playback, positionMs: Long) {
        val from = (p.pending as? Playback.Pending.Seek)?.from ?: p.lastPosition
        p.pending = null
        if (positionMs < from) p.seekBack++ else p.seekForward++
        p.lastPosition = positionMs
        p.countedFrom = if (p.playing) positionMs else null
        timeline.seek(p, from, positionMs)
        putState(p, "seek", positionMs, from, speed = if (p.playing) 1 else 0)
    }

    /** `started_playing` after ~1 s of real audio, `played_threshold_reached` at `ms_played_until_update`. */
    private suspend fun progress(p: Playback, position: Long) {
        if (p.playing) timeline.tick(p, position)
        if (!p.started && p.msPlayed >= NativeEngine.STARTED_AFTER_MS) {
            p.started = true
            putState(p, "started_playing", position, position)
            if (config.preloadBeforeEndMs == null) preloadNext(p)
        }
        if (p.started && !p.thresholdSent && p.msPlayed >= p.track.msPlayedUntilUpdate) {
            p.thresholdSent = true
            putState(p, "played_threshold_reached", position, position)
        }
        val lead = config.preloadBeforeEndMs
        if (lead != null && p.started && p.durationMs - position <= lead) preloadNext(p)
    }

    /** The natural end: finalize, then follow `advance` of the current state like the Web Player. */
    private suspend fun trackEnded(p: Playback, shownPosition: Long) {
        val sm = machine
        val state = sm?.stateFor(stateIndex, p.stateId)
        val resolved = sm.nextAfter(state, p.track)
        finalize(p, "trackdone", resolved?.second?.id, shownPosition, keepMachine = true)
        current = null
        if (resolved == null) {
            lookahead.take()
            player.stop()
            emit(EngineEvent.ContextEnded(p.track.metadata.uri, p.track.metadata.contextUri))
            return
        }
        val (next, nextState, nextTrack) = resolved
        val curSm = machine
        stateIndex = next.stateIndex?.takeIf { curSm?.states?.getOrNull(it)?.id == nextState.id }
            ?: curSm?.states?.indexOfFirst { it.id == nextState.id } ?: -1
        if (state?.options?.repeatingTrack != true && nextState.trackProvider != "queue" && isDuplicateRelease(p.track, nextTrack)) {
            lookahead.take()
            player.stop()
            duplicateSkipsInRow = 1
            lastSkippedFromTrack = p.track
            reportDuplicateAndSkip(nextTrack, nextState.id, next.paused, shownPosition, "skip_next", "duplicate advance skip failed")
            return
        }
        flushOnFirstPlay = true
        load(nextState, nextTrack, nextState.initialPlaybackPosition ?: 0, next.paused, "trackdone", shownPosition)
        if (next.paused && !p.wantPaused) {
            emit(EngineEvent.ContextEnded(p.track.metadata.uri, p.track.metadata.contextUri))
        }
    }

    /** Resolves and licenses the track `advance` (else `skip_next`) leads to, so a skip starts at once. */
    private fun preloadNext(p: Playback) {
        if (p.preloaded) return
        p.preloaded = true
        val sm = machine ?: return
        val state = sm.stateFor(stateIndex, p.stateId) ?: return
        val resolved = sm.nextAfter(state, p.track) ?: return
        val track = resolved.third.takeIf {
            it.contentType != "AD" && (state.options?.repeatingTrack == true || resolved.second.trackProvider == "queue" || !isDuplicateRelease(p.track, it))
        } ?: return
        lookahead.schedule(track, transport.formatFilter, lowestQuality) { current === p }
    }

    private fun applyMachineUpdate(sm: StateMachine, nextIndex: Int) {
        machine = sm
        stateIndex = nextIndex
    }

    private suspend fun putState(
        p: Playback,
        debugSource: String,
        position: Long,
        previousPosition: Long?,
        speed: Int? = null,
        stats: JsonObject? = null,
        duration: Long = p.durationMs,
        applyAnswer: Boolean = true,
        machineId: String? = machine?.id,
    ) {
        val s = speed ?: if (p.wantPaused) 0 else 1
        val sub = Bodies.SubState(s, position, duration, p.file.bitrate, p.file.format, p.file.audioQuality)
        putState(machineId, p.stateId, p.wantPaused, sub, previousPosition, debugSource, stats, applyAnswer)
    }

    private suspend fun putState(
        machineId: String?,
        stateId: String?,
        paused: Boolean,
        sub: Bodies.SubState?,
        previousPosition: Long?,
        debugSource: String,
        stats: JsonObject? = null,
        applyAnswer: Boolean = true,
    ) {
        transport.putState(
            machineId, stateId, paused, sub, previousPosition, debugSource, stats, applyAnswer,
            onMachineUpdated = ::applyMachineUpdate,
        )
    }
}
