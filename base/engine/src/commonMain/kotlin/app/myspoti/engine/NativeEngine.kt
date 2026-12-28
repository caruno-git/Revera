// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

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
    tokens: TokenSource,
    sockets: WebSockets,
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
        val uri: String,
        val name: String,
        val artists: String,
        val album: String,
        val imageUrl: String?,
        val durationMs: Long,
        val playing: Boolean,
        val positionMs: Long,
        val atMs: Long,
        val contextUri: String? = null,
        val buffering: Boolean = false,
        val authors: List<Pair<String, String>> = emptyList(),
        val albumUri: String? = null,
        val speed: Double = 1.0,
        val bitrate: Int = 0,
        val codec: String = "",
        val provider: String? = null,
    )

    data class QueueEntry(val uri: String, val uid: String?)
    data class ForwardQueue(val current: QueueEntry, val upcoming: List<QueueEntry>)

    private val lock = Mutex()
    private val playerInputs = Channel<Pair<Playback?, PlayerEvent>>(Channel.UNLIMITED)
    private val sp = SpClient(http, tokens, config) { emit(it) }
    private val resolver = Resolver(sp, config, env)
    private val licences = Licences(sp, env, config.sdkVersion)
    private val timeline = Timeline(env)
    private val transport = NativeEngineTransport(sp, tokens, sockets, env, config, scope, lock) { emit(it) }
    private val stateMachine = NativeEngineStateMachine(
        player = player,
        env = env,
        config = config,
        scope = scope,
        lock = lock,
        resolver = resolver,
        licences = licences,
        timeline = timeline,
        transport = transport,
        emit = { emit(it) },
    )

    val now: StateFlow<Now?> get() = stateMachine.now

    /** Another device took the account's playback (an empty `replace_state`), until a state comes here again. */
    val playsElsewhere: StateFlow<Boolean> get() = stateMachine.playsElsewhere

    private val _cluster = MutableStateFlow<Cluster?>(null)
    /** The account's devices and the active one's playback, as connect-state last told this device; null before. */
    val cluster: StateFlow<Cluster?> = _cluster

    /**
     * The smallest file the account may play instead of the best one (a listen mirror, never heard).
     * Read at each load; the state reports name the file actually played.
     */
    var lowestQuality: Boolean
        get() = stateMachine.lowestQuality
        set(value) { stateMachine.lowestQuality = value }

    /** The player is silenced ([setMuted]): what it plays is a listen mirror, never heard here. */
    @Volatile var muted = false
        private set

    val deviceId: String get() = transport.deviceId
    val spclient: String get() = transport.spclient

    private var lastRestartAtMs = 0L

    private fun emit(e: EngineEvent) {
        _events.tryEmit(e)
    }

    /** Silences the player without changing the volume the account sees (and, on Android, without the audio focus). */
    fun setMuted(muted: Boolean) {
        this.muted = muted
        player.setMuted(muted)
    }

    fun setSpeed(speed: Double) = stateMachine.setSpeed(speed)

    // ---------------------------------------------------------------- start / stop

    /**
     * apresolve -> dealer (connection id) -> `POST track-playback/v1/devices` ->
     * `PUT connect-state/v1/devices/hobs_*`: the order measured on every page load.
     */
    suspend fun start() {
        val dealer = transport.resolveEndpoints()
        resolver.spclient = transport.spclient
        licences.spclient = transport.spclient

        val ws = transport.connectDealer(dealer)
        player.setListener { e ->
            val playback = stateMachine.current
            stateMachine.publishPlayerEvent(playback, e)
            playerInputs.trySend(playback to e)
        }
        transport.trackJob(scope.launch {
            for ((playback, e) in playerInputs) {
                try {
                    stateMachine.processPlayerEvent(playback, e)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ex: Exception) {
                    emit(EngineEvent.Failure("player event: ${ex.message}"))
                }
            }
        })
        transport.startDealerReader(ws, ::handleDealerFrame)

        transport.registerDevice()?.let { _cluster.value = it }
        emit(EngineEvent.Registered(transport.deviceId))
    }

    /** Leaves like a closing tab: finalizes the current track, then the two DELETEs of SESSION.md. */
    suspend fun close() {
        try {
            closeSession()
        } finally {
            // Closing may be cancelled while a state report or deregistration waits on the network.
            // The abandoned session must still stop its dealer reader and keep-alive jobs.
            transport.stopTransport()
        }
    }

    private suspend fun closeSession() = lock.withLock {
        stateMachine.closeCurrentPlayback()
        transport.clearPendingCommandsLocked()
        runCatching { transport.flushTimeline(timeline) }
        transport.deregister()
    }

    // ---------------------------------------------------------------- user commands

    /** Plays [contextUri] (album, playlist, `spotify:track:...`), optionally from a track of it. */
    suspend fun play(
        contextUri: String,
        trackUri: String? = null,
        trackIndex: Int? = null,
        feature: String = "harmony",
        order: List<String>? = null,
        shuffle: Boolean? = null,
    ) {
        transport.sendCommand("play", Bodies.playFields(config, contextUri, trackUri, trackIndex, feature, order, env.nowMs(), shuffle))
    }

    suspend fun pause() {
        player.pause()
        transport.sendCommand("pause")
    }

    suspend fun resume() {
        transport.sendCommand("resume")
    }

    suspend fun skipNext() {
        transport.sendCommand("skip_next")
    }

    /** True when the state machine has no playing track after the current one (end of context). */
    suspend fun hasNoPlayingNext(): Boolean = lock.withLock { stateMachine.hasNoPlayingNextLocked() }

    /** True when the state machine has no real (non-autoplay) playing track after the current one. */
    suspend fun hasNoNonAutoplayNext(): Boolean = lock.withLock { stateMachine.hasNoNonAutoplayNextLocked() }

    suspend fun skipTo(uri: String, uid: String? = null) {
        transport.sendCommand("skip_next", targetTrackFields(uri, uid))
    }

    /** Reads the queue only after the previous command and its state report have settled. */
    suspend fun jumpForward(steps: Int, queue: () -> ForwardQueue?): Boolean =
        transport.sendCommand("skip_next", select = { stateMachine.selectJumpTargetLocked(steps, queue) })

    /**
     * A seek of the song loaded here. Sent once a load under way is reported (its
     * `before_track_load` answered): the server applies a seek to the state the device last
     * reported, and one sent right after a play, before that report, put the song played before it
     * back (log seen: a mirror's play, its seek 100 ms later, and the account's previous song
     * loaded again at the seek's position, a loop of "the page moved on by itself").
     */
    suspend fun seekTo(positionMs: Long) {
        val duration = lock.withLock { stateMachine.current?.durationMs }
        if (positionMs < 0L || (duration != null && duration > 0L && positionMs > duration)) {
            emit(EngineEvent.Failure("invalid seek position $positionMs ms; ignored"))
            return
        }
        transport.sendCommand("seek_to", buildJsonObject { put("value", positionMs.toDouble()) })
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
        val pos = stateMachine.current?.lastPosition ?: 0
        if (pos > 3_000 && now - lastRestartAtMs > 3_000) {
            lastRestartAtMs = now
            seekTo(0)
        } else {
            lastRestartAtMs = 0L
            transport.sendCommand("skip_prev")
        }
    }

    /** Takes the account's playback onto this device (what a page load with a paused session did). */
    suspend fun transfer(restorePaused: String = "pause") = transport.transfer(restorePaused)

    // ---------------------------------------------------------------- dealer & player hooks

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
                    "replace_state" -> stateMachine.replaceState(cmd)
                    "set_volume" -> transport.setVolume(cmd, player::setVolume)
                }
            }
        }
    }

    internal suspend fun handlePlayerEvent(e: PlayerEvent) {
        val playback = stateMachine.current
        stateMachine.publishPlayerEvent(playback, e)
        stateMachine.processPlayerEvent(playback, e)
    }

    internal val currentMachineId get() = stateMachine.currentMachineId
    internal val seqNum get() = transport.seq

    companion object {
        const val STARTED_AFTER_MS = 1_000L
    }
}
