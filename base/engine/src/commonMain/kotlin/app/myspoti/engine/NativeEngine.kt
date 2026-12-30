// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What the engine tells its caller (UI, media session, logs). */
sealed class EngineEvent {
    data class Registered(val deviceId: String) : EngineEvent()
    data class TrackLoading(val uri: String, val stateId: String) : EngineEvent()
    data class StateReported(val debugSource: String, val position: Long?) : EngineEvent()
    data class Preloaded(val uri: String) : EngineEvent()
    /** A server-inserted ad is current. The engine fetches and reports nothing for it (ADS.md). */
    data class AdBreak(val uri: String, val durationMs: Long) : EngineEvent()

    /**
     * Again, note here:
     * Another Connect device took playback, the server cleared this device's state, so the player
     * stopped and [now] is gone. The song and position are carried so the caller can bring it back.
     */
    data class PlaybackTaken(val uri: String?, val positionMs: Long) : EngineEvent()

    /**
     * The state machine has no song after this one. The uri comes with the event: a dealer frame
     * at the end of a context can clear [now] before the caller handles it, and the song to carry
     * on from must not depend on that race.
     */
    data class ContextEnded(val uri: String, val contextUri: String?) : EngineEvent()
    data class TokenRefreshed(val url: String) : EngineEvent()
    data class Unauthorized(val url: String) : EngineEvent()
    data class RateLimited(val url: String, val retryAfterMs: Long, val attempt: Int) : EngineEvent()
    data class Failure(val message: String) : EngineEvent()
    /** The song to play could not be read over the network: nothing plays, and no player event will follow. */
    data class LoadFailed(val uri: String, val message: String) : EngineEvent()
    /** The dealer WebSocket closed: no command reaches this device until it is started again. */
    object Disconnected : EngineEvent()
}

/**
 * The native playback engine: the Web Player's device and play reporting, without its page.
 *
 * Model (NATIVE-PLAYBACK.md): every user action is a Connect command sent to the server from
 * this device to itself; the server answers over the dealer WebSocket with a track-playback
 * `replace_state` (a state machine and the state to be in); the engine makes the [DrmPlayer] do
 * it, and when the player reports that it did, the engine sends the state PUT and melody messages
 * the Web Player sends at that moment. Natural track ends follow the state machine's `advance`
 * transition locally, as the Web Player does (no command, no replace_state in the capture).
 *
 * All inputs (dealer frames, player events) are handled one at a time under [lock].
 */
class NativeEngine(
    http: Http,
    private val tokens: TokenSource,
    private val sockets: WebSockets,
    private val player: DrmPlayer,
    private val env: Environment,
    private val config: EngineConfig = EngineConfig(),
    private val scope: CoroutineScope,
) {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<EngineEvent> = _events

    /**
     * The song the engine plays, as the account's state machine names it, and where it is: for a
     * screen with no Web Player page to read the state from (a watch). Null with nothing loaded.
     */
    data class Now(
        val uri: String, val name: String, val artists: String, val album: String, val imageUrl: String?,
        val durationMs: Long, val playing: Boolean,
        val positionMs: Long, val atMs: Long,
        val contextUri: String? = null,
        val buffering: Boolean = false,
        val authors: List<Pair<String, String>> = emptyList(),
        val albumUri: String? = null,
        val speed: Double = 1.0,
        val bitrate: Int = 0,
        val codec: String = "",
    )

    private val _now = kotlinx.coroutines.flow.MutableStateFlow<Now?>(null)
    val now: kotlinx.coroutines.flow.StateFlow<Now?> = _now
    @Volatile private var episodeSpeed: Double = 1.0
    private var appliedPlayerSpeed: Double = 1.0

    private fun effectiveSpeed(uri: String?, contentType: String? = null): Double =
        if (contentType == "EPISODE" || uri?.startsWith("spotify:episode:") == true) episodeSpeed else 1.0

    private fun applySpeedFor(uri: String?, contentType: String? = null): Double {
        val target = effectiveSpeed(uri, contentType)
        if (target != appliedPlayerSpeed) {
            appliedPlayerSpeed = target
            player.setSpeed(target)
        }
        return target
    }

    private fun publishNow(p: Playback?, positionMs: Long, playing: Boolean, buffering: Boolean = false) {
        if (p == null) {
            _now.value = null
            return
        }
        val m = p.track.metadata
        _now.value = Now(
            m.uri, m.name.orEmpty(), p.artists, m.groupName.orEmpty(),
            p.imageUrl, m.duration, playing, positionMs, env.nowMs(), m.contextUri, buffering,
            p.authors, m.groupUri, effectiveSpeed(m.uri, p.track.contentType),
            p.media.bitrate, p.media.codec,
        )
    }

    private fun publishNowTrack(track: SmTrack?, positionMs: Long, playing: Boolean, buffering: Boolean = false, bitrate: Int = 0, codec: String = "") {
        val m = track?.metadata
        _now.value = if (m == null) null else Now(
            m.uri, m.name.orEmpty(), m.authors.mapNotNull { it.name }.joinToString(", "), m.groupName.orEmpty(),
            bestImageUrl(m.images),
            m.duration, playing, positionMs, env.nowMs(), m.contextUri, buffering,
            m.authors.mapNotNull { a -> a.name?.let { (a.uri ?: "") to it } }, m.groupUri,
            effectiveSpeed(m.uri, track.contentType), bitrate, codec,
        )
    }

    private val _playsElsewhere = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Another device took the account's playback (an empty `replace_state`), until a state comes here again. */
    val playsElsewhere: kotlinx.coroutines.flow.StateFlow<Boolean> = _playsElsewhere

    private val _cluster = kotlinx.coroutines.flow.MutableStateFlow<Cluster?>(null)
    /** The account's devices and the active one's playback, as connect-state last told this device; null before. */
    val cluster: kotlinx.coroutines.flow.StateFlow<Cluster?> = _cluster

    /**
     * The smallest file the account may play instead of the best one (a listen mirror, never heard).
     * Read at each load; the state reports name the file actually played.
     */
    var lowestQuality = false

    /** Silences the player without changing the volume the account sees (and, on Android, without the audio focus). */
    fun setMuted(muted: Boolean) { this.muted = muted; player.setMuted(muted) }

    fun setSpeed(speed: Double) {
        episodeSpeed = speed.coerceIn(0.5, 3.5)
        val curTrack = current?.track
        val uri = curTrack?.metadata?.uri ?: _now.value?.uri
        val applied = applySpeedFor(uri, curTrack?.contentType)
        _now.value?.let { n ->
            val nowMs = env.nowMs()
            val curPos = if (n.playing && !n.buffering) n.positionMs + ((nowMs - n.atMs) * n.speed).toLong() else n.positionMs
            val clampedPos = if (n.durationMs > 0) curPos.coerceAtMost(n.durationMs) else curPos
            _now.value = n.copy(positionMs = clampedPos, atMs = nowMs, speed = applied)
        }
    }

    /** The player is silenced ([setMuted]): what it plays is a listen mirror, never heard here. */
    @Volatile var muted = false
        private set

    private val sp = SpClient(http, tokens, config) { emit(it) }
    private val resolver = Resolver(sp, config, env)
    private val licences = Licences(sp, env, config.sdkVersion)
    private val timeline = Timeline(env)
    private val harmonySdkId = "harmony:${config.sdkVersion}"
    private val lock = Mutex()
    private val commandLock = Mutex()
    private val playerInputs = Channel<Pair<Playback?, PlayerEvent>>(Channel.UNLIMITED)

    var deviceId: String = ""
        private set
    var spclient: String = ""
        private set
    private var connectionId = ""
    private var seq = 1
    private var formatFilter = 0L
    private var sessionId = ""
    private var volume = config.initialVolume
    private var socket: WebSocketConnection? = null
    private val jobs = ArrayList<Job>()

    private var machine: StateMachine? = null
    private var stateIndex = -1
    @Volatile private var current: Playback? = null
    private var flushOnFirstPlay = false
    private var lookahead: Lookahead? = null
    private val pendingCommands = ArrayDeque<SentCommand>()
    private var lastCommandEndpoint: String = ""
    private var lastSkippedFromTrack: SmTrack? = null
    private var duplicateSkipsInRow = 0
    private var lastRestartAtMs = 0L

    private class SentCommand(
        val type: String,
        val id: String,
        val sentAt: Long,
        var latency: Long,
        var status: Int,
        val unlocks: Boolean = type != "transfer",
        var unlocked: Boolean = false,
        var guard: Job? = null,
    )

    private fun releaseCommandLockLocked(c: SentCommand) {
        c.guard?.cancel()
        c.guard = null
        if (c.unlocks && !c.unlocked) {
            c.unlocked = true
            commandLock.unlock()
        }
    }
    private class Lookahead(val fileId: String, val media: Deferred<PlayableMedia?>) {
        var prepare: Job? = null
    }

    // The media job never takes the state lock. Its optional player preparation does, and must
    // not be awaited by a confirmed load; cancel that part when the server picks a track.
    private fun takeLookahead(fileId: String? = null): Deferred<PlayableMedia?>? {
        val pending = lookahead ?: return null
        lookahead = null
        pending.prepare?.cancel()
        if (pending.fileId == fileId) return pending.media
        pending.media.cancel()
        return null
    }

    private fun emit(e: EngineEvent) { _events.tryEmit(e) }

    // ---------------------------------------------------------------- start / stop

    /**
     * apresolve -> dealer (connection id) -> `POST track-playback/v1/devices` ->
     * `PUT connect-state/v1/devices/hobs_*`: the order measured on every page load.
     */
    suspend fun start() {
        val ap = EngineJson.decodeFromString(ApResolveResponse.serializer(), sp.send("GET", EngineConfig.APRESOLVE, HeaderProfile.NONE).text())
        val dealer = ap.dealer.firstOrNull()?.substringBefore(':') ?: throw EngineException.Protocol("apresolve: no dealer")
        spclient = "https://" + (ap.spclient.firstOrNull()?.substringBefore(':') ?: throw EngineException.Protocol("apresolve: no spclient"))
        resolver.spclient = spclient
        licences.spclient = spclient
        deviceId = env.randomHex(40)
        sessionId = env.nowMs().toString()

        val ws = sockets.connect("wss://$dealer/?access_token=${tokens.accessToken().value}", dealerHeaders())
        socket = ws
        connectionId = awaitConnectionId(ws)
        player.setListener { e ->
            val playback = current
            publishPlayerEvent(playback, e)
            playerInputs.trySend(playback to e)
        }
        jobs += scope.launch {
            for ((playback, e) in playerInputs) {
                runCatching { processPlayerEvent(playback, e) }
                    .onFailure { emit(EngineEvent.Failure("player event: ${it.message}")) }
            }
        }
        jobs += scope.launch { readDealer(ws) }

        val correlation = tokens.clientToken().deviceId
        val reg = sp.send(
            "POST", "$spclient/track-playback/v1/devices", HeaderProfile.PLAYER,
            body = Bodies.register(config, deviceId, connectionId, correlation).toString().encodeToByteArray(),
            contentType = "application/json",
        )
        val r = EngineJson.decodeFromString(RegisterResponse.serializer(), reg.text())
        seq = r.initialSeqNum
        formatFilter = r.fileFormatFilter
        val hobs = sp.send(
            "PUT", "$spclient/connect-state/v1/devices/hobs_${deviceId.take(35)}", HeaderProfile.PLAYER,
            body = Bodies.hobs().toString().encodeToByteArray(),
            accept = "application/json", contentType = "application/json",
            extra = mapOf("x-spotify-connection-id" to connectionId),
        )
        // Its answer is the account's cluster as it stands: the devices before any update comes.
        runCatching { (EngineJson.parseToJsonElement(hobs.text()) as? JsonObject)?.let(Cluster::parse) }.getOrNull()?.let { _cluster.value = it }
        emit(EngineEvent.Registered(deviceId))
    }

    /** Leaves like a closing tab: finalizes the current track, then the two DELETEs of SESSION.md. */
    suspend fun close() {
        try {
            closeSession()
        } finally {
            // Closing may be cancelled while a state report or deregistration waits on the network.
            // The abandoned session must still stop its dealer reader and keep-alive jobs.
            jobs.forEach { it.cancel() }
            socket?.close()
        }
    }

    private suspend fun closeSession() = lock.withLock {
        takeLookahead()
        // A report the server refuses must not keep the device registered and the socket open.
        current?.let { runCatching { finalize(it, "endplay", null) }; player.stop() }
        current = null
        while (pendingCommands.isNotEmpty()) {
            releaseCommandLockLocked(pendingCommands.removeFirst())
        }
        runCatching { flushTimeline() }
        runCatching {
            sp.send(
                "DELETE", "$spclient/track-playback/v1/devices/$deviceId", HeaderProfile.PLAYER,
                body = buildJsonObject {
                    put("seq_num", ++seq); put("state_ref", kotlinx.serialization.json.JsonNull)
                    put("sub_state", EmptyJsonObject); put("previous_position", 0); put("debug_source", "deregister")
                }.toString().encodeToByteArray(),
                contentType = "application/json",
            )
            sp.send("DELETE", "$spclient/connect-state/v1/devices/hobs_${deviceId.take(35)}", HeaderProfile.PLAYER)
        }
    }

    private fun dealerHeaders() = mapOf(
        "user-agent" to config.userAgent,
        "origin" to EngineConfig.ORIGIN,
        "accept-language" to config.acceptLanguage,
    ) + config.clientHints

    /** The first dealer frame names the connection: `hm://pusher/v1/connections/...` with `Spotify-Connection-Id`. */
    private suspend fun awaitConnectionId(ws: WebSocketConnection): String {
        while (true) {
            val text = ws.receive() ?: throw EngineException.Protocol("dealer closed before its connection id")
            val f = runCatching { EngineJson.decodeFromString(DealerFrame.serializer(), text) }.getOrNull() ?: continue
            val id = f.headers?.entries?.firstOrNull { it.key.equals("spotify-connection-id", true) }?.value
            if (id != null) return id
        }
    }

    private suspend fun readDealer(ws: WebSocketConnection) = coroutineScope {
        val commands = Channel<DealerFrame>(Channel.UNLIMITED)
        val pongs = Channel<Unit>(Channel.CONFLATED)
        // State application can wait for HTTP/licensing under lock. Keep reading pongs while
        // that happens, otherwise a slow report looks like a dead dealer connection.
        val apply = launch {
            for (frame in commands) {
                try {
                    handleDealerFrame(frame)
                } catch (e: Exception) {
                    // A request that timed out is a CancellationException too: taken for the end of
                    // this loop, no command was ever handled again on a connection that looked fine.
                    currentCoroutineContext().ensureActive()
                    emit(EngineEvent.Failure("dealer: ${e.message}"))
                }
            }
        }
        val heartbeat = launch {
            while (true) {
                delay(30_000)
                // A stale/unsolicited pong must not acknowledge the next ping.
                while (pongs.tryReceive().isSuccess) { }
                try {
                    ws.send("""{"type":"ping"}""")
                    if (withTimeoutOrNull(10_000) { pongs.receive(); true } == true) continue
                    emit(EngineEvent.Failure("dealer: pong timed out"))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emit(EngineEvent.Failure("dealer: ping failed: ${e.message}"))
                }
                ws.close()
                break
            }
        }
        try {
            while (true) {
                val text = ws.receive() ?: break
                val frame = try {
                    EngineJson.decodeFromString(DealerFrame.serializer(), text)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emit(EngineEvent.Failure("dealer: ${e.message}"))
                    continue
                }
                if (frame.type == "pong") pongs.trySend(Unit) else commands.send(frame)
            }
        } finally {
            heartbeat.cancel()
            apply.cancel()
            commands.close()
            pongs.close()
            ws.close()
            if (currentCoroutineContext().isActive) emit(EngineEvent.Disconnected)
        }
    }

    // ---------------------------------------------------------------- user commands

    /** Plays [contextUri] (album, playlist, `spotify:track:...`), optionally from a track of it. */
    suspend fun play(contextUri: String, trackUri: String? = null, trackIndex: Int? = null, feature: String = "harmony", order: List<String>? = null, shuffle: Boolean? = null) {
        command("play", Bodies.playFields(config, contextUri, trackUri, trackIndex, feature, order, env.nowMs(), shuffle))
    }

    suspend fun pause() {
        player.pause()
        command("pause")
    }
    suspend fun resume() { command("resume") }
    suspend fun skipNext() { command("skip_next") }

    /** True when the state machine has no playing track after the current one (end of context). */
    suspend fun hasNoPlayingNext(): Boolean = lock.withLock {
        val p = current ?: return@withLock false
        val sm = machine ?: return@withLock false
        val state = stateFor(sm, p.stateId) ?: return@withLock false
        if (state.options?.repeatingTrack == true) return@withLock false
        val resolved = nextAfter(sm, state, p.track)
        resolved == null || resolved.first.paused
    }
    suspend fun skipTo(uri: String, uid: String? = null) { command("skip_next", targetFields(uri, uid)) }

    data class QueueEntry(val uri: String, val uid: String?)
    data class ForwardQueue(val current: QueueEntry, val upcoming: List<QueueEntry>)

    /** Reads the queue only after the previous command and its state report have settled. */
    suspend fun jumpForward(steps: Int, queue: () -> ForwardQueue?): Boolean =
        command("skip_next", select = select@{
            val snapshot = queue() ?: return@select null
            val playback = current ?: return@select null
            val state = machine?.states?.getOrNull(stateIndex)?.takeIf { it.id == playback.stateId }
                ?: return@select null
            val uri = playback.track.metadata.uri
            val anchor = snapshot.anchorOf(uri, state.trackUid) ?: return@select null
            if (anchor != 0 || !state.trackUid.isNullOrBlank() && snapshot.current.uid != state.trackUid) {
                // The page may still be showing a previous track. Anchor to the native state,
                // and do not use its remaining order unless the next transition agrees as well.
                val nativeNext = resolveTransition(machine, state.transitions.skipNext)?.third ?: return@select null
                if (snapshot.entryAt(anchor + 1)?.uri != nativeNext.metadata.uri) return@select null
            }
            val target = snapshot.entryAt(anchor + steps) ?: return@select null
            if (!target.uri.startsWith("spotify:track:") && !target.uri.startsWith("spotify:episode:") &&
                !target.uri.startsWith("spotify:chapter:")) return@select null
            if (target.uid.isNullOrBlank() && !snapshot.isUniqueUpcoming(target.uri)) return@select null
            targetFields(target.uri, target.uid)
        })

    private fun targetFields(uri: String, uid: String?) = buildJsonObject {
            putJsonObject("track") {
                put("uri", uri)
                if (!uid.isNullOrBlank()) put("uid", uid)
            }
        }
    /**
     * A seek of the song loaded here. Sent once a load under way is reported (its
     * `before_track_load` answered): the server applies a seek to the state the device last
     * reported, and one sent right after a play, before that report, put the song played before it
     * back (log seen: a mirror's play, its seek 100 ms later, and the account's previous song
     * loaded again at the seek's position, a loop of "the page moved on by itself").
     */
    suspend fun seekTo(positionMs: Long) {
        val duration = lock.withLock { current?.durationMs }
        if (positionMs < 0L || (duration != null && duration > 0L && positionMs > duration)) {
            emit(EngineEvent.Failure("invalid seek position $positionMs ms; ignored"))
            return
        }
        command("seek_to", buildJsonObject { put("value", positionMs.toDouble()) })
    }

    /** The engine's clock (the one [Now.atMs] is on). */
    fun clockMs(): Long = env.nowMs()

    /**
     * Waits (at most [timeoutMs]) for a play sent at [sinceMs] ([clockMs]) to be loaded here and
     * reported to the server: [uri] (any song with null) in [now] since then, its load's report
     * answered. True when it was; a seek after it then lands on that song.
     */
    suspend fun awaitLoaded(uri: String?, sinceMs: Long, timeoutMs: Long): Boolean {
        withTimeoutOrNull(timeoutMs) { now.first { it != null && (uri == null || it.uri == uri) && it.atMs >= sinceMs } } ?: return false
        // The load publishes [now] before its report, under the lock: the report is over once the lock is free.
        lock.withLock {}
        return true
    }

    /** The Web Player's previous button: back to 0 past ~3 s, else the previous track (connect capture 2026-10-26). */
    suspend fun previous() {
        val now = env.nowMs()
        val pos = current?.lastPosition ?: 0
        if (pos > 3_000 && now - lastRestartAtMs > 3_000) {
            lastRestartAtMs = now
            seekTo(0)
        } else {
            lastRestartAtMs = 0L
            command("skip_prev")
        }
    }

    /** Takes the account's playback onto this device (what a page load with a paused session did). */
    suspend fun transfer(restorePaused: String = "pause") {
        val id = env.randomHex(32)
        val t0 = env.nowMs()
        val r = sp.send(
            "POST", "$spclient/connect-state/v1/connect/transfer/from/$deviceId/to/$deviceId", HeaderProfile.PLAYER,
            body = Bodies.transfer(restorePaused, id).toString().encodeToByteArray(), contentType = "application/json",
        )
        lock.withLock { pendingCommands.addLast(SentCommand("transfer", id, t0, env.nowMs() - t0, r.status)) }
    }

    private suspend fun command(
        endpoint: String,
        fields: JsonObject = EmptyJsonObject,
        select: (() -> JsonObject?)? = null,
    ): Boolean {
        commandLock.lock()
        var sent: SentCommand? = null
        try {
            val id = env.randomHex(32)
            var t0 = 0L
            var payload = fields
            val cmd = lock.withLock {
                if (select != null) payload = select() ?: return@withLock null
                lastCommandEndpoint = if ("track" in payload) "jump" else endpoint
                t0 = env.nowMs()
                SentCommand(endpoint, id, t0, 0, 0).also { pendingCommands.addLast(it) }
            }
            if (cmd == null) {
                commandLock.unlock()
                return false
            }
            sent = cmd
            val r = sp.send(
                "POST", "$spclient/connect-state/v1/player/command/from/$deviceId/to/$deviceId", HeaderProfile.PLAYER,
                body = Bodies.command(endpoint, id, payload).toString().encodeToByteArray(), contentType = "application/json",
            )
            cmd.latency = env.nowMs() - t0
            cmd.status = r.status
            lock.withLock {
                if (!cmd.unlocked && cmd in pendingCommands) {
                    val guardJob = scope.launch {
                        delay(COMMAND_ACK_TIMEOUT_MS)
                        lock.withLock {
                            pendingCommands.remove(cmd)
                            releaseCommandLockLocked(cmd)
                        }
                    }
                    cmd.guard = guardJob
                }
            }
            return true
        } catch (t: Throwable) {
            val failed = sent
            if (failed != null) {
                // A timed-out HTTP request is already cancelled. If a state report owns lock,
                // a cancellable cleanup never acquires it and leaves commandLock held forever.
                // Only local bookkeeping runs here; the original cancellation is rethrown below.
                withContext(NonCancellable) {
                    lock.withLock {
                        pendingCommands.remove(failed)
                        releaseCommandLockLocked(failed)
                    }
                }
            } else {
                commandLock.unlock()
            }
            throw t
        }
    }

    // ---------------------------------------------------------------- dealer input

    internal suspend fun handleDealerFrame(text: String) {
        handleDealerFrame(EngineJson.decodeFromString(DealerFrame.serializer(), text))
    }

    private suspend fun handleDealerFrame(f: DealerFrame) {
        // The account's cluster changed (a device came, went, took playback, paused): kept as it is now.
        // A payload sent compressed (a string, not an object) is skipped: the next update brings it.
        if (f.type == "message" && f.uri?.startsWith("hm://connect-state/v1/cluster") == true) {
            (f.payloads?.firstOrNull() as? JsonObject)?.let(Cluster::parse)?.let { _cluster.value = it }
            return
        }
        if (f.type != "message" || f.uri != "hm://track-playback/v1/command") return
        for (p in f.payloads.orEmpty()) {
            val cmd = EngineJson.decodeFromJsonElement(TrackPlaybackCommand.serializer(), p.jsonObject)
            lock.withLock {
                when (cmd.type) {
                    "replace_state" -> replaceState(cmd)
                    "set_volume" -> setVolume(cmd)
                }
            }
        }
    }

    private suspend fun replaceState(cmd: TrackPlaybackCommand) {
        val sm = cmd.stateMachine
        val index = cmd.stateRef?.stateIndex
        if (sm == null || sm.states.isEmpty() || index == null || index !in sm.states.indices) {
            // Playback moved to another device: `state_clear` with no state_ref (connect capture).
            // Remember the song before the state is cleared: the caller needs it to pull playback back.
            val takenUri = current?.track?.metadata?.uri
            val takenPosition = current?.lastPosition ?: 0L
            takeLookahead()
            ackCommand()
            current?.let { finalize(it, "remote", null); player.stop() }
            current = null
            machine = null
            _playsElsewhere.value = true
            publishNow(null, 0, false)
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
            val track = sm.tracks.getOrNull(state.track) ?: run {
                ackCommand()
                throw EngineException.Protocol("state ${state.id}: no track ${state.track}")
            }
            val outgoing = cur?.let { OutgoingPlayback(it, machine?.id, player.metrics(), env.nowMs(), licences.lastLicenceLatencyMs) }
            val prevTrack = cur?.track ?: lastSkippedFromTrack
            val stepCmd = lastCommandEndpoint.takeIf { it == "skip_next" || it == "skip_prev" }
            if (stepCmd != null &&
                duplicateSkipsInRow < 3 &&
                state.trackProvider != "queue" &&
                state.options?.repeatingTrack != true &&
                isDuplicateRelease(prevTrack, track)
            ) {
                duplicateSkipsInRow++
                lastSkippedFromTrack = prevTrack
                takeLookahead()
                current = null
                machine = sm
                stateIndex = index
                try {
                    if (cur != null) player.stop()
                } finally {
                    ackCommand(env.nowMs())
                    finalizeOutgoing(outgoing, state.id)
                }
                val file = Resolver.chooseFile(track, formatFilter, lowestQuality)
                if (file != null) {
                    val sub = Bodies.SubState(0, 0, track.metadata.duration, file.bitrate, file.format, file.audioQuality)
                    putState(machine?.id, state.id, paused, sub, cur?.lastPosition, "before_track_load")
                }
                scope.launch {
                    runCatching { command(stepCmd) }
                        .onFailure { emit(EngineEvent.Failure("duplicate skip failed: ${it.message}")) }
                }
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
            return
        }
        ackCommand()
        machine = sm
        stateIndex = index
        var acted = false
        if (seekTo != null) {
            if (seekTo >= 0L && (cur.durationMs <= 0L || seekTo <= cur.durationMs)) {
                cur.pending = Playback.Pending.Seek(cur.lastPosition)
                player.seekTo(seekTo)
                acted = true
            } else emit(EngineEvent.Failure("invalid seek position $seekTo ms for ${cur.durationMs} ms; ignored"))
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

    private suspend fun setVolume(cmd: TrackPlaybackCommand) {
        volume = (cmd.volume ?: return).toInt().coerceIn(0, 65535)
        player.setVolume(volume)
        sp.send(
            "PUT", "$spclient/track-playback/v1/devices/$deviceId/volume", HeaderProfile.PLAYER,
            body = Bodies.volume(++seq, volume, cmd.commandId ?: "").toString().encodeToByteArray(), contentType = "application/json",
        )
    }

    /**
     * `jssdk_connect_command` once the server's push for our command arrived (ack duration = POST
     * to push). A transfer is sent outside [command] and never receives such a push: it must not
     * sit at the head of [pendingCommands] and swallow the ack of the next command. Doing that
     * left the command lock held until its 2.5 s guard, so a burst of Next taps (each preceded by
     * a transfer when the engine had no song) took seconds per song and looked like a freeze.
     */
    private suspend fun ackCommand(atMs: Long = env.nowMs()) {
        while (pendingCommands.firstOrNull()?.unlocks == false) reportCommand(pendingCommands.removeFirst(), atMs)
        pendingCommands.removeFirstOrNull()?.let { reportCommand(it, atMs) }
    }

    private suspend fun reportCommand(c: SentCommand, atMs: Long) {
        try {
            val msg = Reports.connectCommand(c.type, c.id, atMs - c.sentAt, c.latency, tokens.accessToken().clientId, deviceId, c.status)
            melody(listOf(Bodies.melodyMessage("jssdk_connect_command", msg)), config.harmonyVersion)
        } finally {
            releaseCommandLockLocked(c)
        }
    }

    // ---------------------------------------------------------------- loading and finalizing

    /** [track] comes from the same state machine as [state]: a PUT answer in between may renumber tracks. */
    private var blockedAdUri: String? = null
    private var adStallReported = false
    
    // waits before the post-ad search is retried on the next machines, then the engine stalls
    private val AD_RETRY_WAITS = longArrayOf(2_000L, 4_000L)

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
            if (blockedAdUri != null && current != null) {
                if (acknowledgeAtMs != null) ackCommand(acknowledgeAtMs)
                return
            }
            // No ad request is made and nothing is reported as played (decision of 2026-10-16).
            takeLookahead()
            current = null
            try {
                player.stop()
            } finally {
                if (acknowledgeAtMs != null) ackCommand(acknowledgeAtMs)
                finalizeOutgoing(outgoing, state.id)
            }
            if (blockedAdUri != null) {
                if (loadMusicAfterAd(state, track.metadata.uri, paused, previousPosition))
                    return
                if (!adStallReported) {
                    adStallReported = true
                    val adUri = blockedAdUri ?: track.metadata.uri
                    scope.launch {
                        var recovered = false
                        for (wait in AD_RETRY_WAITS) {
                            delay(wait)
                            recovered = lock.withLock {
                                if (blockedAdUri == null || current != null) true
                                else try { loadMusicAfterAd(state, adUri, paused, previousPosition) }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (e: Exception) { false }
                            }
                            if (recovered)
                                break
                        }
                        if (!recovered) lock.withLock {
                            if (blockedAdUri != null && current == null) {
                                emit(EngineEvent.Failure("ad stalled: no music transition in server queue"))
                            }
                        }
                    }
                }
                return
            }
            blockedAdUri = track.metadata.uri
            adStallReported = false
            emit(EngineEvent.AdBreak(track.metadata.uri, track.metadata.duration))
            scope.launch {
                runCatching { command("skip_next") }.onFailure { err ->
                    val sm = machine
                    val nextPair = sm?.states?.firstNotNullOfOrNull { st ->
                        val tr = sm.tracks.getOrNull(st.track)
                        if (tr != null && tr.contentType != "AD" && (tr.metadata.uri.startsWith("spotify:track:") || tr.metadata.uri.startsWith("spotify:episode:"))) st to tr else null
                    }
                    if (nextPair != null) {
                        lock.withLock {
                            stateIndex = sm.states.indexOfFirst { it.id == nextPair.first.id }
                            load(nextPair.first, nextPair.second, 0, paused, "remote", previousPosition)
                        }
                    } else {
                        emit(EngineEvent.Failure("ad not passed: ${err.message}"))
                    }
                }
            }
            return
        }
        blockedAdUri = null
        emit(EngineEvent.TrackLoading(track.metadata.uri, state.id))
        val file = Resolver.chooseFile(track, formatFilter, lowestQuality) ?: throw EngineException.Protocol("no playable file for ${track.metadata.uri}")
        publishNowTrack(track, position, false, buffering = !paused)
        val t0 = env.nowMs()
        val pending = takeLookahead(file.fileId)
        val p = try {
            val media = resolver.cached(file.fileId)
                ?: pending?.await()?.takeIf(resolver::isFresh)?.also(resolver::remember)
                ?: resolver.resolveAgain(track, file)
            val playback = Playback(state.id, track, file, media, position, paused, reasonStart, t0, env.nowMs() - t0)
            current = playback
            publishNow(playback, position, false, buffering = !paused)
            applySpeedFor(track.metadata.uri, track.contentType)
            player.load(media, position, !paused, licences.channel())
            playback
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (!paused && e.isConnectionLoss()) emit(EngineEvent.LoadFailed(track.metadata.uri, e.message.orEmpty()))
            throw e
        } finally {
            pending?.cancel()
            if (acknowledgeAtMs != null) ackCommand(acknowledgeAtMs)
            finalizeOutgoing(outgoing, state.id)
        }
        putState(p, "before_track_load", position, previousPosition, speed = 0)
        melody(listOf(Bodies.melodyMessage("jssdk_playback_start", Reports.playbackStart(p, sessionId))), harmonySdkId)
        timeline.opened(p, volume)
    }

    /**
     * Loads the first music after the ad at [state] in the current machine: through its
     * transitions, else the first music state the machine lists. [adUri] finds the ad's state
     * again when [machine] was replaced since ([state] is another machine's then). True when
     * a song loaded (the ad stays blocked until a song plays, as before).
     */
    private suspend fun loadMusicAfterAd(state: SmState, adUri: String, paused: Boolean, previousPosition: Long?): Boolean {
        val sm = machine ?: return false
        fun music(t: SmTrack?): Boolean = t != null && t.contentType != "AD" && (t.metadata.uri.startsWith("spotify:track:") || t.metadata.uri.startsWith("spotify:episode:"))
        fun isAd(st: SmState, uri: String?): Boolean = sm.tracks.getOrNull(st.track)?.let { it.contentType == "AD" && (uri == null || it.metadata.uri == uri) } == true

        val start = sm.states.firstOrNull { it.id == state.id } ?: sm.states.firstOrNull { isAd(it, adUri) } ?: sm.states.firstOrNull { isAd(it, null) }
        var next: SmState? = start
        var target: SmTrack? = null
        var foundIndex = -1
        if (start != null) {
            val visited = HashSet<String>()
            while (visited.add(next!!.id)) {
                val ref = next!!.transitions.skipNext ?: next!!.transitions.advance ?: break
                val idx = ref.stateIndex ?: break
                next = sm.states.getOrNull(idx) ?: break
                val candidate = sm.tracks.getOrNull(next!!.track) ?: break
                if (music(candidate)) {
                    target = candidate
                    foundIndex = idx
                    break
                }
            }
        }
        if (target == null) {
            val states = sm.states
            val count = states.size
            val startIdx = if (start != null) (states.indexOfFirst { it.id == start.id }.coerceAtLeast(0) + 1) else 0
            val limit = if (start != null && count > 0) count - 1 else count
            for (offset in 0 until limit) {
                val idx = (startIdx + offset) % count
                val st = states[idx]
                val candidate = sm.tracks.getOrNull(st.track) ?: continue
                if (music(candidate)) {
                    next = st
                    target = candidate
                    foundIndex = idx
                    break
                }
            }
        }
        val found = target ?: return false
        val foundState = next ?: return false
        stateIndex = if (foundIndex >= 0) foundIndex else sm.states.indexOfFirst { it.id == foundState.id }
        load(foundState, found, 0, paused, "remote", previousPosition)
        blockedAdUri = adUri
        return true
    }

    private suspend fun finalizeOutgoing(outgoing: OutgoingPlayback?, nextStateId: String?) {
        if (outgoing == null) return
        val p = outgoing.playback
        runCatching {
            finalize(
                p, outgoing.reasonEnd, nextStateId, outgoing.putPosition, keepMachine = true, machineId = outgoing.machineId,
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
        melody(
            listOf(
                Bodies.melodyMessage("track_stream_verification", Reports.streamVerification(p, sessionId, nextPlaybackId)),
                Bodies.melodyMessage("jssdk_playback_stats", Reports.playbackStats(p, metrics, sessionId, reasonEnd, licenceLatencyMs, now, config.playbackStrategy)),
            ),
            harmonySdkId,
        )
        putState(
            p, "track_data_finalized", putPosition, putPosition,
            stats = Reports.finalizedStats(p, metrics, licenceLatencyMs, now, config.playbackStrategy),
            duration = p.fileDurationMs, applyAnswer = !keepMachine, machineId = machineId,
        )
    }

    // ---------------------------------------------------------------- player input

    private fun publishPlayerEvent(p: Playback?, e: PlayerEvent) {
        if (p == null || current !== p || p.decoderFailed) return
        when (e) {
            is PlayerEvent.Error -> {
                p.decoderFailed = true
                publishNow(null, 0, false)
            }
            is PlayerEvent.Playing -> publishNow(p, e.positionMs, true)
            is PlayerEvent.Paused -> publishNow(p, e.positionMs, false)
            is PlayerEvent.Seeked -> publishNow(p, e.positionMs, _now.value?.playing == true)
            is PlayerEvent.Buffering -> publishNow(p, e.positionMs, false, buffering = true)
            is PlayerEvent.Ended -> publishNow(p, e.positionMs, false)
            else -> {}
        }
    }

    internal suspend fun handlePlayerEvent(e: PlayerEvent) {
        val playback = current
        publishPlayerEvent(playback, e)
        processPlayerEvent(playback, e)
    }

    private suspend fun processPlayerEvent(playback: Playback?, e: PlayerEvent) = lock.withLock {
        val p = current?.takeIf { it === playback } ?: return@withLock
        when (e) {
            is PlayerEvent.Loaded -> p.durationMs = e.durationMs
            is PlayerEvent.Playing -> {
                p.advanceTo(e.positionMs)
                p.playing = true
                p.countedFrom = e.positionMs
                if (p.pending is Playback.Pending.Paused) p.pending = null
                if (p.firstPlayWallMs == 0L) {
                    p.firstPlayWallMs = env.nowMs()
                    timeline.firstPlay(p, e.positionMs)
                    // The timeline went out right after the next track's first audio following a
                    // natural end, and 120 s after that (end-of-track: +0.45 s, then +120 s).
                    if (flushOnFirstPlay) { flushOnFirstPlay = false; flushTimeline() }
                    if (config.preloadBeforeEndMs == null) preloadNext(p)
                }
                if (p.pending == Playback.Pending.Resume) {
                    p.pending = null
                    // Before `started_playing` the first audio is reported by that one instead.
                    if (p.started) {
                        timeline.pausedChanged(p, false, e.positionMs)
                        putState(p, "resume", e.positionMs, e.positionMs)
                    }
                }
                progress(p, e.positionMs)
            }
            is PlayerEvent.Position -> {
                p.advanceTo(e.positionMs)
                progress(p, e.positionMs)
            }
            is PlayerEvent.Buffering -> p.advanceTo(e.positionMs)
            is PlayerEvent.Paused -> {
                p.advanceTo(e.positionMs)
                p.playing = false
                p.countedFrom = null
                when (p.pending) {
                    Playback.Pending.Pause -> {
                        p.pending = null
                        timeline.pausedChanged(p, true, e.positionMs)
                        putState(p, "pause", e.positionMs, e.positionMs, speed = 0)
                    }
                    null, is Playback.Pending.Paused -> p.pending = Playback.Pending.Paused(e.positionMs)
                    else -> {}
                }
            }
            is PlayerEvent.Seeked -> {
                val from = (p.pending as? Playback.Pending.Seek)?.from ?: p.lastPosition
                p.pending = null
                if (e.positionMs < from) p.seekBack++ else p.seekForward++
                p.lastPosition = e.positionMs
                p.countedFrom = if (p.playing) e.positionMs else null
                timeline.seek(p, from, e.positionMs)
                putState(p, "seek", e.positionMs, from, speed = if (p.playing) 1 else 0)
            }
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
        else if (nowMs - timeline.lastFlushMs >= 120_000) flushTimeline()
    }

    /** `started_playing` after ~1 s of real audio, `played_threshold_reached` at `ms_played_until_update`. */
    private suspend fun progress(p: Playback, position: Long) {
        if (p.playing) timeline.tick(p, position)
        if (!p.started && p.msPlayed >= STARTED_AFTER_MS) {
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

    private fun stateFor(sm: StateMachine, stateId: String): SmState? =
        sm.states.getOrNull(stateIndex)?.takeIf { it.id == stateId }
            ?: sm.states.firstOrNull { it.id == stateId }

    private fun resolveTransition(sm: StateMachine?, ref: StateIndexRef?): Triple<StateIndexRef, SmState, SmTrack>? {
        if (sm == null || ref == null) return null
        val st = ref.stateIndex?.let { sm.states.getOrNull(it) } ?: return null
        val tr = sm.tracks.getOrNull(st.track) ?: return null
        return Triple(ref, st, tr)
    }

    private fun nextAfter(sm: StateMachine?, state: SmState?, currentTrack: SmTrack? = null): Triple<StateIndexRef, SmState, SmTrack>? {
        val repeatOne = state?.options?.repeatingTrack == true
        val adv = resolveTransition(sm, state?.transitions?.advance)
        if (adv != null && adv.third.contentType != "AD" && (repeatOne || adv.second.trackProvider == "queue" || !isDuplicateRelease(currentTrack, adv.third))) return adv
        val skip = resolveTransition(sm, state?.transitions?.skipNext)
        if (skip != null && skip.third.contentType != "AD" && (repeatOne || skip.second.trackProvider == "queue" || !isDuplicateRelease(currentTrack, skip.third))) return skip
        if (adv != null && adv.third.contentType != "AD") return adv
        if (skip != null && skip.third.contentType != "AD") return skip
        return adv ?: skip
    }

    /**
     * The natural end: follow `advance` of the current state like the Web Player. The next song
     * starts first and the ended one is reported behind it, as for a skip: a report that failed or
     * hung in a moment without signal stopped the music, even with the next song ready to play.
     */
    private suspend fun trackEnded(p: Playback, shownPosition: Long) {
        val sm = machine
        val state = sm?.let { stateFor(it, p.stateId) }
        val resolved = nextAfter(sm, state, p.track)
        val next = resolved?.first
        val nextState = resolved?.second
        val nextTrack = resolved?.third
        val ended = OutgoingPlayback(p, sm?.id, player.metrics(), env.nowMs(), licences.lastLicenceLatencyMs, "trackdone", shownPosition)
        current = null
        if (next == null || nextState == null || nextTrack == null) {
            takeLookahead()
            player.stop()
            finalizeOutgoing(ended, nextState?.id)
            emit(EngineEvent.ContextEnded(p.track.metadata.uri, p.track.metadata.contextUri))
            return
        }
        val curSm = machine
        stateIndex = next.stateIndex?.takeIf { curSm?.states?.getOrNull(it)?.id == nextState.id }
            ?: curSm?.states?.indexOfFirst { it.id == nextState.id } ?: -1
        if (state?.options?.repeatingTrack != true && nextState.trackProvider != "queue" && isDuplicateRelease(p.track, nextTrack)) {
            takeLookahead()
            player.stop()
            finalizeOutgoing(ended, nextState.id)
            duplicateSkipsInRow = 1
            lastSkippedFromTrack = p.track
            val file = Resolver.chooseFile(nextTrack, formatFilter, lowestQuality)
            if (file != null) {
                val sub = Bodies.SubState(0, 0, nextTrack.metadata.duration, file.bitrate, file.format, file.audioQuality)
                putState(machine?.id, nextState.id, next.paused, sub, shownPosition, "before_track_load")
            }
            scope.launch {
                runCatching { command("skip_next") }
                    .onFailure { emit(EngineEvent.Failure("duplicate advance skip failed: ${it.message}")) }
            }
            return
        }
        flushOnFirstPlay = true
        load(nextState, nextTrack, nextState.initialPlaybackPosition ?: 0, next.paused, "trackdone", shownPosition, ended)
        if (next.paused && !p.wantPaused) {
            emit(EngineEvent.ContextEnded(p.track.metadata.uri, p.track.metadata.contextUri))
        }
    }

    /** Resolves and licenses the track `advance` (else `skip_next`) leads to, so a skip starts at once. */
    private fun preloadNext(p: Playback) {
        if (p.preloaded) return
        p.preloaded = true
        val sm = machine ?: return
        val state = stateFor(sm, p.stateId) ?: return
        val resolved = nextAfter(sm, state, p.track) ?: return
        val track = resolved.third.takeIf {
            it.contentType != "AD" && (state.options?.repeatingTrack == true || resolved.second.trackProvider == "queue" || !isDuplicateRelease(p.track, it))
        } ?: return
        val file = Resolver.chooseFile(track, formatFilter, lowestQuality) ?: return
        val cached = resolver.cached(file.fileId)
        val pending = Lookahead(file.fileId, scope.async {
            try {
                cached ?: resolver.fetch(track, file)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                emit(EngineEvent.Failure("preload: ${e.message}"))
                null
            }
        })
        lookahead = pending
        pending.prepare = scope.launch {
            val media = pending.media.await() ?: return@launch
            lock.withLock {
                if (lookahead !== pending || current !== p) return@withLock
                resolver.remember(media)
                try {
                    player.preload(media, licences.channel())
                    emit(EngineEvent.Preloaded(track.metadata.uri))
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    emit(EngineEvent.Failure("preload: ${e.message}"))
                }
            }
        }
    }

    // ---------------------------------------------------------------- sending

    private suspend fun putState(
        p: Playback, debugSource: String, position: Long, previousPosition: Long?, speed: Int? = null,
        stats: JsonObject? = null, duration: Long = p.durationMs, applyAnswer: Boolean = true,
        machineId: String? = machine?.id,
    ) {
        val s = speed ?: if (p.wantPaused) 0 else 1
        val sub = Bodies.SubState(s, position, duration, p.file.bitrate, p.file.format, p.file.audioQuality)
        putState(machineId, p.stateId, p.wantPaused, sub, previousPosition, debugSource, stats, applyAnswer)
    }

    private suspend fun putState(
        machineId: String?, stateId: String?, paused: Boolean, sub: Bodies.SubState?, previousPosition: Long?,
        debugSource: String, stats: JsonObject? = null, applyAnswer: Boolean = true,
    ) {
        val body = Bodies.state(++seq, machineId, stateId, paused, sub, previousPosition, debugSource, stats)
        val r = try {
            sp.send(
                "PUT", "$spclient/track-playback/v1/devices/$deviceId/state", HeaderProfile.PLAYER,
                body = body.toString().encodeToByteArray(), contentType = "application/json",
            )
        } catch (e: EngineException.HttpStatus) {
            if (e.status in 400..499 && e.status != 401 && e.status != 429) {
                emit(EngineEvent.Failure("state $debugSource refused (${e.status}): ${e.body.take(160)}"))
                return
            }
            throw e
        }
        emit(EngineEvent.StateReported(debugSource, sub?.position))
        if (!applyAnswer) return
        val next = runCatching { EngineJson.decodeFromString(PutStateResponse.serializer(), r.text()) }.getOrNull() ?: return
        val sm = next.stateMachine ?: return
        machine = sm
        stateIndex = next.updatedStateRef?.stateIndex ?: sm.states.indexOfFirst { it.id == stateId }
    }

    private suspend fun melody(messages: List<JsonObject>, sdkId: String) {
        sp.send(
            "POST", "$spclient/melody/v1/msg/batch", HeaderProfile.AUTH,
            body = Bodies.melodyBatch(messages, sdkId, config).toString().encodeToByteArray(),
            contentType = "text/plain;charset=UTF-8",
        )
    }

    private suspend fun flushTimeline() {
        val msg = timeline.drain() ?: return
        melody(listOf(Bodies.melodyMessage("media_playback_event_v2", msg)), config.harmonyVersion)
    }

    internal val currentMachineId get() = machine?.id
    internal val seqNum get() = seq

    companion object {
        const val STARTED_AFTER_MS = 1_000L
        private const val COMMAND_ACK_TIMEOUT_MS = 2_500L
    }
}
