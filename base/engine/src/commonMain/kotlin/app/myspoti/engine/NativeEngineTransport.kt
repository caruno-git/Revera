// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Transport and session orchestration for [NativeEngine]: apresolve, dealer WebSocket lifecycle
 * and heartbeat, device registration/deregistration, serialized Connect commands with ack guards,
 * state PUTs, volume PUTs, and melody batches.
 */
internal class NativeEngineTransport(
    private val sp: SpClient,
    private val tokens: TokenSource,
    private val sockets: WebSockets,
    private val env: Environment,
    private val config: EngineConfig,
    private val scope: CoroutineScope,
    private val lock: Mutex,
    private val emit: (EngineEvent) -> Unit,
) {
    val harmonySdkId: String = "harmony:${config.sdkVersion}"

    private val commandLock = Mutex()
    private val pendingCommands = ArrayDeque<SentCommand>()
    private val jobs = ArrayList<Job>()
    private var socket: WebSocketConnection? = null

    var deviceId: String = ""
        private set
    var spclient: String = ""
        private set
    private var connectionId: String = ""
    var seq: Int = 1
        private set
    var formatFilter: Long = 0L
        private set
    var sessionId: String = ""
        private set
    var volume: Int = config.initialVolume
        private set
    var lastCommandEndpoint: String = ""
        private set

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

    fun clearPendingCommandsLocked() {
        while (pendingCommands.isNotEmpty()) {
            releaseCommandLockLocked(pendingCommands.removeFirst())
        }
    }

    fun trackJob(job: Job) {
        jobs += job
    }

    suspend fun resolveEndpoints(): String {
        val ap = EngineJson.decodeFromString(
            ApResolveResponse.serializer(),
            sp.send("GET", EngineConfig.APRESOLVE, HeaderProfile.NONE).text(),
        )
        val dealer = ap.dealer.firstOrNull()?.substringBefore(':') ?: throw EngineException.Protocol("apresolve: no dealer")
        spclient = "https://" + (ap.spclient.firstOrNull()?.substringBefore(':') ?: throw EngineException.Protocol("apresolve: no spclient"))
        deviceId = env.randomHex(40)
        sessionId = env.nowMs().toString()
        return dealer
    }

    suspend fun connectDealer(dealer: String): WebSocketConnection {
        val ws = sockets.connect("wss://$dealer/?access_token=${tokens.accessToken().value}", dealerHeaders())
        socket = ws
        connectionId = awaitConnectionId(ws)
        return ws
    }

    fun startDealerReader(ws: WebSocketConnection, onFrame: suspend (DealerFrame) -> Unit) {
        jobs += scope.launch { readDealer(ws, onFrame) }
    }

    suspend fun registerDevice(): Cluster? {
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
            accept = "application/json",
            contentType = "application/json",
            extra = mapOf("x-spotify-connection-id" to connectionId),
        )
        // Its answer is the account's cluster as it stands: the devices before any update comes.
        return runCatching { (EngineJson.parseToJsonElement(hobs.text()) as? JsonObject)?.let(Cluster::parse) }.getOrNull()
    }

    suspend fun deregister() {
        runCatching {
            sp.send(
                "DELETE", "$spclient/track-playback/v1/devices/$deviceId", HeaderProfile.PLAYER,
                body = buildJsonObject {
                    put("seq_num", ++seq)
                    put("state_ref", JsonNull)
                    put("sub_state", EmptyJsonObject)
                    put("previous_position", 0)
                    put("debug_source", "deregister")
                }.toString().encodeToByteArray(),
                contentType = "application/json",
            )
            sp.send("DELETE", "$spclient/connect-state/v1/devices/hobs_${deviceId.take(35)}", HeaderProfile.PLAYER)
        }
    }

    fun stopTransport() {
        jobs.forEach { it.cancel() }
        socket?.close()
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

    private suspend fun readDealer(ws: WebSocketConnection, onFrame: suspend (DealerFrame) -> Unit) = coroutineScope {
        val commands = Channel<DealerFrame>(Channel.UNLIMITED)
        val pongs = Channel<Unit>(Channel.CONFLATED)
        // State application can wait for HTTP/licensing under lock. Keep reading pongs while
        // that happens, otherwise a slow report looks like a dead dealer connection.
        val apply = launch {
            for (frame in commands) {
                try {
                    onFrame(frame)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emit(EngineEvent.Failure("dealer: ${e.message}"))
                }
            }
        }
        val heartbeat = launch {
            while (true) {
                delay(30_000)
                // A stale/unsolicited pong must not acknowledge the next ping.
                while (pongs.tryReceive().isSuccess) {}
                try {
                    ws.send("""{"type":"ping"}""")
                    if (withTimeoutOrNull(10_000) { pongs.receive(); true } == true) continue
                    emit(EngineEvent.Failure("dealer: pong timed out"))
                } catch (e: CancellationException) {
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
                } catch (e: CancellationException) {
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

    /** Takes the account's playback onto this device (what a page load with a paused session did). */
    suspend fun transfer(restorePaused: String = "pause") {
        val id = env.randomHex(32)
        val t0 = env.nowMs()
        val r = sp.send(
            "POST", "$spclient/connect-state/v1/connect/transfer/from/$deviceId/to/$deviceId", HeaderProfile.PLAYER,
            body = Bodies.transfer(restorePaused, id).toString().encodeToByteArray(),
            contentType = "application/json",
        )
        lock.withLock { pendingCommands.addLast(SentCommand("transfer", id, t0, env.nowMs() - t0, r.status)) }
    }

    suspend fun sendCommand(
        endpoint: String,
        fields: JsonObject = EmptyJsonObject,
        select: (() -> JsonObject?)? = null,
    ): Boolean {
        commandLock.lock()
        var sent: SentCommand? = null
        var completed = false
        try {
            val id = env.randomHex(32)
            var t0 = 0L
            var payload = fields
            val cmd = lock.withLock {
                if (select != null) payload = select() ?: return@withLock null
                lastCommandEndpoint = if ("track" in payload) "jump" else endpoint
                t0 = env.nowMs()
                SentCommand(endpoint, id, t0, 0, 0).also {
                    sent = it
                    pendingCommands.addLast(it)
                }
            }
            if (cmd == null) return false
            val r = sp.send(
                "POST", "$spclient/connect-state/v1/player/command/from/$deviceId/to/$deviceId", HeaderProfile.PLAYER,
                body = Bodies.command(endpoint, id, payload).toString().encodeToByteArray(),
                contentType = "application/json",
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
            completed = true
            return true
        } finally {
            if (!completed) {
                val failed = sent
                if (failed != null) {
                    // A timed-out HTTP request is already cancelled. If a state report owns lock,
                    // a cancellable cleanup never acquires it and leaves commandLock held forever.
                    // Only local bookkeeping runs here; the original cancellation/exception propagates.
                    withContext(NonCancellable) {
                        lock.withLock {
                            pendingCommands.remove(failed)
                            releaseCommandLockLocked(failed)
                        }
                    }
                } else {
                    commandLock.unlock()
                }
            }
        }
    }

    /**
     * `jssdk_connect_command` once the server's push for our command arrived (ack duration = POST
     * to push). A transfer is sent outside [sendCommand] and never receives such a push: it must not
     * sit at the head of [pendingCommands] and swallow the ack of the next command. Doing that
     * left the command lock held until its 2.5 s guard, so a burst of Next taps (each preceded by
     * a transfer when the engine had no song) took seconds per song and looked like a freeze.
     */
    suspend fun ackCommand(atMs: Long = env.nowMs()) {
        while (pendingCommands.firstOrNull()?.unlocks == false) reportCommand(pendingCommands.removeFirst(), atMs)
        pendingCommands.removeFirstOrNull()?.let { reportCommand(it, atMs) }
    }

    private suspend fun reportCommand(c: SentCommand, atMs: Long) {
        try {
            val msg = Reports.connectCommand(
                c.type, c.id, atMs - c.sentAt, c.latency,
                tokens.accessToken().clientId, deviceId, c.status,
            )
            melody(listOf(Bodies.melodyMessage("jssdk_connect_command", msg)), config.harmonyVersion)
        } finally {
            releaseCommandLockLocked(c)
        }
    }

    suspend fun setVolume(cmd: TrackPlaybackCommand, applyToPlayer: (Int) -> Unit) {
        volume = (cmd.volume ?: return).toInt().coerceIn(0, 65535)
        applyToPlayer(volume)
        sp.send(
            "PUT", "$spclient/track-playback/v1/devices/$deviceId/volume", HeaderProfile.PLAYER,
            body = Bodies.volume(++seq, volume, cmd.commandId ?: "").toString().encodeToByteArray(),
            contentType = "application/json",
        )
    }

    suspend fun putState(
        machineId: String?,
        stateId: String?,
        paused: Boolean,
        sub: Bodies.SubState?,
        previousPosition: Long?,
        debugSource: String,
        stats: JsonObject? = null,
        applyAnswer: Boolean = true,
        onMachineUpdated: (StateMachine, Int) -> Unit = { _, _ -> },
    ) {
        val body = Bodies.state(++seq, machineId, stateId, paused, sub, previousPosition, debugSource, stats)
        val r = try {
            sp.send(
                "PUT", "$spclient/track-playback/v1/devices/$deviceId/state", HeaderProfile.PLAYER,
                body = body.toString().encodeToByteArray(),
                contentType = "application/json",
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
        val nextIndex = next.updatedStateRef?.stateIndex ?: sm.states.indexOfFirst { it.id == stateId }
        onMachineUpdated(sm, nextIndex)
    }

    suspend fun melody(messages: List<JsonObject>, sdkId: String) {
        sp.send(
            "POST", "$spclient/melody/v1/msg/batch", HeaderProfile.AUTH,
            body = Bodies.melodyBatch(messages, sdkId, config).toString().encodeToByteArray(),
            contentType = "text/plain;charset=UTF-8",
        )
    }

    suspend fun flushTimeline(timeline: Timeline) {
        val msg = timeline.drain() ?: return
        melody(listOf(Bodies.melodyMessage("media_playback_event_v2", msg)), config.harmonyVersion)
    }

    private companion object {
        const val COMMAND_ACK_TIMEOUT_MS = 2_500L
    }
}
