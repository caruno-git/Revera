/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.myspoti.pass.PassInvite
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Embedded pure-JVM RFC 6455 WebSocket room server for Revera Room Jam sessions.
 * Handles room token auth, authoritative monotonic playback state broadcasts, NTP-style ping/pong
 * clock sync, member presence, and optional guest control command forwarding.
 */
class ReveraJamWsServer(
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    val roomId: String = generateRoomId(),
    val token: String = generateRoomToken(),
    private val hostName: String = "Revera Host",
    private val hostAvatarUrl: String? = null,
    initialAllowGuestControl: Boolean = true,
    private val bindHost: String = "0.0.0.0",
    private val bindPort: Int = 0,
    private val advertiseHostProvider: () -> String? = { PassInvite.localAddress() },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onGuestCommand: (JamWireMessage) -> Unit = {},
    private val onMembersChanged: (List<JamRoomMemberInfo>) -> Unit = {},
) : Closeable {

    data class StartInfo(
        val roomId: String,
        val token: String,
        val port: Int,
        val wsUrl: String,
        val inviteUrl: String,
    )

    private class ClientSession(
        val id: String,
        val socket: Socket,
        val output: OutputStream,
        val writeLock: Any = Any(),
        @Volatile var name: String = "Guest",
        @Volatile var avatarUrl: String? = null,
        @Volatile var rttMs: Long = 0L,
    ) {
        fun send(message: JamWireMessage): Boolean {
            val encoded = ReveraJamJson.encodeToString(JamWireMessage.serializer(), message)
            return synchronized(writeLock) {
                try {
                    ReveraWsFrameCodec.writeTextFrame(output, encoded)
                    true
                } catch (_: IOException) {
                    false
                }
            }
        }

        fun closeWithCode(code: Int, reason: String) {
            synchronized(writeLock) {
                runCatching { ReveraWsFrameCodec.writeCloseFrame(output, code, reason) }
            }
            runCatching { socket.close() }
        }
    }

    private val closed = AtomicBoolean(false)
    private val allowGuestControlFlag = AtomicBoolean(initialAllowGuestControl)
    private val revisionCounter = AtomicLong(0L)
    private val clients = ConcurrentHashMap<String, ClientSession>()
    private val pendingSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val hostMemberId = "host-${UUID.randomUUID().toString().take(8)}"

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var latestState: JamRoomState? = null

    private var acceptJob: Job? = null

    val allowGuestControl: Boolean
        get() = allowGuestControlFlag.get()

    val listeningPort: Int
        get() = serverSocket?.localPort ?: 0

    fun start(): StartInfo {
        check(!closed.get()) { "ReveraJamWsServer is already closed" }
        check(serverSocket == null) { "ReveraJamWsServer is already started" }
        val sock = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindHost, bindPort))
        }
        serverSocket = sock
        val port = sock.localPort
        val advertiseHost = advertiseHostProvider()?.takeIf { it.isNotBlank() }
            ?: InetAddress.getLoopbackAddress().hostAddress
        val wsUrl = "ws://$advertiseHost:$port/jam/$roomId"
        val inviteUrl = ReveraJamInviteParser.buildInviteUrl(wsUrl = wsUrl, token = token, hostName = hostName)

        acceptJob = scope.launch(Dispatchers.IO) {
            acceptLoop(sock)
        }
        onMembersChanged(currentMembers())
        logger.info(TAG, "Revera Room started on port $port (room=$roomId)")
        return StartInfo(
            roomId = roomId,
            token = token,
            port = port,
            wsUrl = wsUrl,
            inviteUrl = inviteUrl,
        )
    }

    fun currentMembers(): List<JamRoomMemberInfo> {
        val list = ArrayList<JamRoomMemberInfo>(clients.size + 1)
        list += JamRoomMemberInfo(
            id = hostMemberId,
            name = hostName,
            avatarUrl = hostAvatarUrl,
            isHost = true,
            rttMs = 0L,
        )
        clients.values.sortedBy { it.id }.forEach { client ->
            list += JamRoomMemberInfo(
                id = client.id,
                name = client.name,
                avatarUrl = client.avatarUrl,
                isHost = false,
                rttMs = client.rttMs,
            )
        }
        return list
    }

    fun publishState(state: JamRoomState): JamRoomState {
        val rev = revisionCounter.incrementAndGet()
        val stamped = state.copy(
            serverTimestampMs = if (state.serverTimestampMs > 0L) state.serverTimestampMs else clockMs(),
            revision = rev,
        )
        latestState = stamped
        broadcast(JamWireMessage(type = ReveraJamMessageTypes.STATE, roomId = roomId, state = stamped))
        return stamped
    }

    fun setAllowGuestControl(allow: Boolean) {
        if (allowGuestControlFlag.getAndSet(allow) == allow) return
        broadcast(
            JamWireMessage(
                type = ReveraJamMessageTypes.MEMBERS,
                roomId = roomId,
                allowGuestControl = allow,
                members = currentMembers(),
            ),
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val closeMsg = JamWireMessage(
            type = ReveraJamMessageTypes.ROOM_CLOSED,
            roomId = roomId,
            reason = "Host ended the Revera Room",
        )
        val snapshot = clients.values.toList()
        clients.clear()
        for (client in snapshot) {
            client.send(closeMsg)
            client.closeWithCode(1000, "room_closed")
        }
        val pending = pendingSockets.toList()
        pendingSockets.clear()
        for (sock in pending) {
            runCatching { sock.close() }
        }
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
    }

    private fun acceptLoop(sock: ServerSocket) {
        while (!closed.get() && !sock.isClosed) {
            val socket = try {
                sock.accept()
            } catch (_: IOException) {
                if (closed.get() || sock.isClosed) break else continue
            }
            if (closed.get()) {
                runCatching { socket.close() }
                break
            }
            socket.tcpNoDelay = true
            pendingSockets.add(socket)
            if (closed.get()) {
                pendingSockets.remove(socket)
                runCatching { socket.close() }
                break
            }
            scope.launch(Dispatchers.IO) {
                handleClientSocket(socket)
            }
        }
    }

    private fun handleClientSocket(socket: Socket) {
        var registered: ClientSession? = null
        try {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val req = ReveraWsFrameCodec.readHandshakeRequest(input)
            if (req == null) {
                runCatching { ReveraWsFrameCodec.writeHttpError(output, 400, "Bad Request", "Malformed upgrade request") }
                return
            }
            if (req.path != "/jam/$roomId") {
                ReveraWsFrameCodec.writeHttpError(output, 404, "Not Found", "Unknown room")
                return
            }
            val wsKey = req.headers["sec-websocket-key"]?.takeIf { it.isNotBlank() }
            if (wsKey == null || !req.headers["upgrade"].equals("websocket", ignoreCase = true)) {
                ReveraWsFrameCodec.writeHttpError(output, 400, "Bad Request", "WebSocket upgrade required")
                return
            }
            val queryToken = req.query["token"]
            if (queryToken != null && queryToken != token) {
                ReveraWsFrameCodec.writeHttpError(output, 403, "Forbidden", "Invalid room token")
                return
            }

            ReveraWsFrameCodec.writeHandshakeResponse(output, wsKey)

            val writeLock = Any()
            val firstFrame = ReveraWsFrameCodec.readMessage(input, output, writeLock) ?: return
            if (firstFrame.opcode != ReveraWsFrameCodec.OP_TEXT) return
            val hello = decodeMessage(firstFrame.payload)
            val providedToken = hello?.token ?: queryToken
            if (hello == null || hello.type != ReveraJamMessageTypes.HELLO || providedToken != token) {
                val err = ReveraJamJson.encodeToString(
                    JamWireMessage.serializer(),
                    JamWireMessage(
                        type = ReveraJamMessageTypes.ERROR,
                        roomId = roomId,
                        code = ReveraJamMessageTypes.ERR_UNAUTHORIZED,
                        message = "Invalid room token",
                    ),
                )
                synchronized(writeLock) {
                    runCatching { ReveraWsFrameCodec.writeTextFrame(output, err) }
                    runCatching { ReveraWsFrameCodec.writeCloseFrame(output, 4003, "unauthorized") }
                }
                return
            }
            if (closed.get()) return

            val displayName = hello.name?.trim()?.take(40)?.ifBlank { "Guest" } ?: "Guest"
            val avatar = hello.avatarUrl?.takeIf { it.isNotBlank() }
            var assignedId = hello.memberId?.trim()?.takeIf { it.isNotEmpty() }
                ?: "guest-${UUID.randomUUID().toString().take(8)}"
            var session = ClientSession(assignedId, socket, output, writeLock, displayName, avatar)
            while (clients.putIfAbsent(assignedId, session) != null) {
                assignedId = "guest-${UUID.randomUUID().toString().take(8)}"
                session = ClientSession(assignedId, socket, output, writeLock, displayName, avatar)
            }
            registered = session
            if (closed.get()) {
                clients.remove(assignedId, session)
                return
            }
            pendingSockets.remove(socket)

            val memberSnapshot = currentMembers()
            session.send(
                JamWireMessage(
                    type = ReveraJamMessageTypes.WELCOME,
                    roomId = roomId,
                    memberId = assignedId,
                    allowGuestControl = allowGuestControlFlag.get(),
                    serverTimeMs = clockMs(),
                    state = latestState,
                    members = memberSnapshot,
                ),
            )
            socket.soTimeout = 0
            broadcastMembers(memberSnapshot)

            while (!closed.get() && !socket.isClosed) {
                val frame = ReveraWsFrameCodec.readMessage(input, output, writeLock) ?: break
                if (frame.opcode != ReveraWsFrameCodec.OP_TEXT) continue
                val msg = decodeMessage(frame.payload) ?: continue
                handleAuthenticatedMessage(session, msg)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (!closed.get()) {
                logger.debug(TAG, "Revera Room client disconnected: ${e.message}")
            }
        } catch (e: Exception) {
            logger.warn(TAG, "Revera Room client error: ${e.message}", e)
        } finally {
            pendingSockets.remove(socket)
            val removed = registered?.let { clients.remove(it.id, it) } == true
            runCatching { socket.close() }
            if (removed && !closed.get()) {
                broadcastMembers(currentMembers())
            }
        }
    }

    private fun handleAuthenticatedMessage(session: ClientSession, msg: JamWireMessage) {
        when (msg.type) {
            ReveraJamMessageTypes.PING -> {
                msg.rttMs?.takeIf { it >= 0L }?.let { session.rttMs = it }
                session.send(
                    JamWireMessage(
                        type = ReveraJamMessageTypes.PONG,
                        roomId = roomId,
                        seq = msg.seq,
                        t0 = msg.t0,
                        serverTimeMs = clockMs(),
                    ),
                )
            }
            ReveraJamMessageTypes.COMMAND -> {
                if (!allowGuestControlFlag.get()) {
                    session.send(
                        JamWireMessage(
                            type = ReveraJamMessageTypes.ERROR,
                            roomId = roomId,
                            code = ReveraJamMessageTypes.ERR_GUEST_CONTROL_DISABLED,
                            message = "Host has disabled guest playback controls",
                        ),
                    )
                    return
                }
                val action = msg.action?.lowercase(Locale.ROOT).orEmpty()
                if (action !in ReveraJamMessageTypes.ALLOWED_COMMANDS) {
                    session.send(
                        JamWireMessage(
                            type = ReveraJamMessageTypes.ERROR,
                            roomId = roomId,
                            code = ReveraJamMessageTypes.ERR_INVALID_COMMAND,
                            message = "Unsupported room command: $action",
                        ),
                    )
                    return
                }
                onGuestCommand(msg.copy(memberId = session.id, action = action))
            }
        }
    }

    private fun broadcastMembers(members: List<JamRoomMemberInfo>) {
        onMembersChanged(members)
        broadcast(
            JamWireMessage(
                type = ReveraJamMessageTypes.MEMBERS,
                roomId = roomId,
                allowGuestControl = allowGuestControlFlag.get(),
                members = members,
            ),
        )
    }

    private fun broadcast(message: JamWireMessage) {
        val deadIds = ArrayList<String>()
        for ((id, client) in clients) {
            if (!client.send(message)) {
                deadIds += id
            }
        }
        if (deadIds.isNotEmpty()) {
            deadIds.forEach { id -> clients.remove(id)?.let { runCatching { it.socket.close() } } }
            if (!closed.get()) {
                onMembersChanged(currentMembers())
            }
        }
    }

    private fun decodeMessage(payload: ByteArray): JamWireMessage? = runCatching {
        val text = String(payload, StandardCharsets.UTF_8)
        ReveraJamJson.decodeFromString(JamWireMessage.serializer(), text)
    }.getOrNull()

    companion object {
        private const val TAG = "ReveraJamServer"
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private val random = SecureRandom()

        fun generateRoomId(): String = randomTokenBytes(6)

        fun generateRoomToken(): String = randomTokenBytes(16)

        private fun randomTokenBytes(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            random.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
