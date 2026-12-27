/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.Closeable
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class RoomClientRole {
    GUEST,
    HOST,
}

/**
 * NTP-style clock offset estimator using the median of the lowest-RTT samples.
 * Output offset satisfies: `localClockMs + estimatedOffsetMs ~= serverClockMs`.
 */
internal class JamClockOffsetEstimator(
    private val maxWindowSize: Int = 12,
    private val bestSampleCount: Int = 5,
) {
    private data class Sample(val rttMs: Long, val offsetMs: Long)

    private val samples = ArrayDeque<Sample>(maxWindowSize)

    @Volatile
    var estimatedOffsetMs: Long = 0L
        private set

    @Volatile
    var medianRttMs: Long = 0L
        private set

    fun recordSample(sentAtMs: Long, receivedAtMs: Long, serverTimeMs: Long): Pair<Long, Long> = synchronized(this) {
        val rtt = (receivedAtMs - sentAtMs).coerceAtLeast(0L)
        val midpoint = sentAtMs + (rtt / 2L)
        val offset = serverTimeMs - midpoint
        if (samples.size >= maxWindowSize) {
            samples.removeFirst()
        }
        samples.addLast(Sample(rttMs = rtt, offsetMs = offset))
        val best = samples.sortedBy { it.rttMs }.take(bestSampleCount)
        val sortedOffsets = best.map { it.offsetMs }.sorted()
        val sortedRtts = best.map { it.rttMs }.sorted()
        estimatedOffsetMs = medianOfSorted(sortedOffsets)
        medianRttMs = medianOfSorted(sortedRtts)
        medianRttMs to estimatedOffsetMs
    }

    fun reset() = synchronized(this) {
        samples.clear()
        estimatedOffsetMs = 0L
        medianRttMs = 0L
    }

    private fun medianOfSorted(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val mid = values.size / 2
        return if (values.size % 2 == 1) {
            values[mid]
        } else {
            (values[mid - 1] + values[mid]) / 2L
        }
    }
}

/**
 * OkHttp WebSocket client for Revera Room Jam sessions. Speaks the identical JSON protocol
 * against both embedded LAN [ReveraJamWsServer] instances (`ws://`) and external relays (`wss://`).
 */
class ReveraJamRoomClient(
    private val wsUrl: String,
    private val token: String,
    private val memberName: String,
    private val avatarUrl: String? = null,
    private val role: RoomClientRole = RoomClientRole.GUEST,
    private val initialAllowGuestControl: Boolean = true,
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val pingIntervalMs: Long = DEFAULT_PING_INTERVAL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onStateReceived: (JamRoomState) -> Unit = {},
    private val onCommandReceived: (JamWireMessage) -> Unit = {},
    private val onRoomClosed: (String) -> Unit = {},
) : Closeable {

    private val memberId = "${role.name.lowercase(Locale.ROOT)}-${UUID.randomUUID().toString().take(8)}"
    private val roomId = ReveraJamInviteParser.extractRoomIdFromWsUrl(wsUrl)
    private val closed = AtomicBoolean(false)
    private val permanentlyStopped = AtomicBoolean(false)
    private val pingSeq = AtomicLong(0L)
    private val lastRevision = AtomicLong(-1L)
    private val clockEstimator = JamClockOffsetEstimator()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _members = MutableStateFlow<List<JamRoomMemberInfo>>(emptyList())
    val members: StateFlow<List<JamRoomMemberInfo>> = _members.asStateFlow()

    private val _allowGuestControl = MutableStateFlow(initialAllowGuestControl)
    val allowGuestControl: StateFlow<Boolean> = _allowGuestControl.asStateFlow()

    private val _rttMs = MutableStateFlow(0L)
    val rttMs: StateFlow<Long> = _rttMs.asStateFlow()

    private val _clockOffsetMs = MutableStateFlow(0L)
    val clockOffsetMs: StateFlow<Long> = _clockOffsetMs.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val socketLock = Any()
    private val connectionGeneration = AtomicLong(0L)

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var reconnectAttempt: Int = 0

    @Volatile
    private var pingJob: Job? = null

    @Volatile
    private var reconnectJob: Job? = null

    fun connect() {
        if (closed.get() || permanentlyStopped.get()) return
        openSocket()
    }

    fun sendState(state: JamRoomState): Boolean =
        sendMessage(JamWireMessage(type = ReveraJamMessageTypes.STATE, roomId = roomId, state = state))

    fun sendCommand(action: String, positionMs: Long? = null, track: JamQueueItem? = null): Boolean =
        sendMessage(
            JamWireMessage(
                type = ReveraJamMessageTypes.COMMAND,
                roomId = roomId,
                memberId = memberId,
                action = action,
                positionMs = positionMs,
                track = track,
            ),
        )

    fun setGuestControl(allow: Boolean): Boolean {
        _allowGuestControl.value = allow
        return sendMessage(JamWireMessage(type = ReveraJamMessageTypes.MEMBERS, roomId = roomId, allowGuestControl = allow))
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        permanentlyStopped.set(true)
        connectionGeneration.incrementAndGet()
        _connected.value = false
        val sock: WebSocket?
        val pingToCancel: Job?
        val reconnectToCancel: Job?
        synchronized(socketLock) {
            sock = activeSocket
            activeSocket = null
            pingToCancel = pingJob
            pingJob = null
            reconnectToCancel = reconnectJob
            reconnectJob = null
        }
        pingToCancel?.cancel()
        reconnectToCancel?.cancel()
        runCatching { sock?.close(1000, "client_left") }
    }

    private fun openSocket() {
        if (closed.get() || permanentlyStopped.get()) return
        val connectUrl = ReveraJamInviteParser.appendTokenQuery(wsUrl, token)
        val request = Request.Builder().url(connectUrl).build()
        val myGeneration = connectionGeneration.incrementAndGet()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val keep = synchronized(socketLock) {
                    if (closed.get() || permanentlyStopped.get() || connectionGeneration.get() != myGeneration) {
                        false
                    } else {
                        activeSocket = webSocket
                        true
                    }
                }
                if (!keep) {
                    webSocket.close(1000, "closed")
                    return
                }
                reconnectAttempt = 0
                _lastError.value = null
                sendHello(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (connectionGeneration.get() != myGeneration || activeSocket !== webSocket) return
                val msg = runCatching {
                    ReveraJamJson.decodeFromString(JamWireMessage.serializer(), text)
                }.getOrNull() ?: return
                handleIncomingMessage(msg)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleDisconnect(webSocket, myGeneration, permanent = code == 1000 || code == 4003, reason = reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (connectionGeneration.get() != myGeneration) return
                val statusCode = response?.code
                val authRejected = statusCode == 403 || statusCode == 404
                if (authRejected) {
                    _lastError.value = if (statusCode == 403) "Invalid room token" else "Revera Room not found"
                } else if (!closed.get()) {
                    _lastError.value = t.message ?: "Room connection lost"
                }
                handleDisconnect(webSocket, myGeneration, permanent = authRejected, reason = t.message.orEmpty())
            }
        }
        var created: WebSocket? = null
        val previous = synchronized(socketLock) {
            if (closed.get() || permanentlyStopped.get() || connectionGeneration.get() != myGeneration) return
            val old = activeSocket
            created = httpClient.newWebSocket(request, listener)
            activeSocket = created
            old
        }
        if (previous != null && previous !== created) {
            runCatching { previous.close(1000, "reconnecting") }
        }
    }

    private fun sendHello(webSocket: WebSocket) {
        val hello = JamWireMessage(
            type = ReveraJamMessageTypes.HELLO,
            roomId = roomId,
            token = token,
            memberId = memberId,
            name = memberName,
            avatarUrl = avatarUrl,
            role = if (role == RoomClientRole.HOST) ReveraJamMessageTypes.ROLE_HOST else ReveraJamMessageTypes.ROLE_GUEST,
            allowGuestControl = if (role == RoomClientRole.HOST) _allowGuestControl.value else null,
        )
        webSocket.send(ReveraJamJson.encodeToString(JamWireMessage.serializer(), hello))
    }

    private fun handleIncomingMessage(msg: JamWireMessage) {
        when (msg.type) {
            ReveraJamMessageTypes.WELCOME -> {
                _connected.value = true
                _lastError.value = null
                msg.allowGuestControl?.let { _allowGuestControl.value = it }
                msg.members?.let { _members.value = it }
                msg.state?.let(::dispatchStateIfNewer)
                startPingLoop()
            }
            ReveraJamMessageTypes.PONG -> {
                val t0 = msg.t0 ?: return
                val serverTime = msg.serverTimeMs ?: return
                val (rtt, offset) = clockEstimator.recordSample(t0, clockMs(), serverTime)
                _rttMs.value = rtt
                _clockOffsetMs.value = offset
            }
            ReveraJamMessageTypes.STATE -> {
                msg.state?.let(::dispatchStateIfNewer)
            }
            ReveraJamMessageTypes.MEMBERS -> {
                msg.allowGuestControl?.let { _allowGuestControl.value = it }
                msg.members?.let { _members.value = it }
            }
            ReveraJamMessageTypes.COMMAND -> {
                if (role == RoomClientRole.HOST) {
                    onCommandReceived(msg)
                }
            }
            ReveraJamMessageTypes.ROOM_CLOSED -> {
                permanentlyStopped.set(true)
                pingJob?.cancel()
                _connected.value = false
                val reason = msg.reason?.takeIf { it.isNotBlank() } ?: "Room closed by host"
                onRoomClosed(reason)
                close()
            }
            ReveraJamMessageTypes.ERROR -> {
                val errText = msg.message?.takeIf { it.isNotBlank() } ?: "Room error"
                _lastError.value = errText
                if (msg.code == ReveraJamMessageTypes.ERR_UNAUTHORIZED) {
                    permanentlyStopped.set(true)
                    _connected.value = false
                    activeSocket?.close(4003, "unauthorized")
                }
            }
        }
    }

    private fun dispatchStateIfNewer(state: JamRoomState) {
        if (state.revision > 0L) {
            while (true) {
                val prev = lastRevision.get()
                if (state.revision < prev) return
                if (lastRevision.compareAndSet(prev, state.revision)) break
            }
        }
        onStateReceived(state)
    }

    private fun startPingLoop() {
        val oldPing: Job?
        synchronized(socketLock) {
            oldPing = pingJob
            if (closed.get() || permanentlyStopped.get()) {
                pingJob = null
                oldPing?.cancel()
                return
            }
            pingJob = scope.launch {
                while (!closed.get() && !permanentlyStopped.get() && _connected.value) {
                    sendPing()
                    delay(pingIntervalMs)
                }
            }
        }
        oldPing?.cancel()
    }

    private fun sendPing() {
        val seq = pingSeq.incrementAndGet()
        sendMessage(
            JamWireMessage(
                type = ReveraJamMessageTypes.PING,
                roomId = roomId,
                seq = seq,
                t0 = clockMs(),
                rttMs = _rttMs.value,
            ),
        )
    }

    private fun handleDisconnect(socket: WebSocket, socketGeneration: Long, permanent: Boolean, reason: String) {
        val isCurrent = synchronized(socketLock) {
            if (connectionGeneration.get() != socketGeneration) return
            val matches = activeSocket === socket || activeSocket == null
            if (activeSocket === socket) activeSocket = null
            matches
        }
        if (!isCurrent) return
        pingJob?.cancel()
        _connected.value = false
        if (permanent) {
            permanentlyStopped.set(true)
            return
        }
        if (closed.get() || permanentlyStopped.get()) return
        logger.debug(TAG, "Revera Room disconnected ($reason); scheduling reconnect")
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        synchronized(socketLock) {
            if (closed.get() || permanentlyStopped.get() || reconnectJob?.isActive == true) return
            reconnectJob = scope.launch {
                val shift = reconnectAttempt.coerceAtMost(4)
                val backoffMs = (BASE_RECONNECT_MS shl shift).coerceAtMost(MAX_RECONNECT_MS)
                reconnectAttempt++
                delay(backoffMs)
                if (!closed.get() && !permanentlyStopped.get()) {
                    openSocket()
                }
            }
        }
    }

    private fun sendMessage(msg: JamWireMessage): Boolean {
        val socket = activeSocket ?: return false
        val payload = ReveraJamJson.encodeToString(JamWireMessage.serializer(), msg)
        return socket.send(payload)
    }

    companion object {
        private const val TAG = "ReveraJamClient"
        const val DEFAULT_PING_INTERVAL_MS: Long = 5_000L
        private const val BASE_RECONNECT_MS: Long = 1_000L
        private const val MAX_RECONNECT_MS: Long = 15_000L
    }
}
