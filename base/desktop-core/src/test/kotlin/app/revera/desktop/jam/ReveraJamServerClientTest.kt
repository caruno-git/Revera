/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopJamMode
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.createTestHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class ReveraJamServerClientTest {

    @Test
    fun `invite parser round-trips revera room invites ws urls spotify links and tokens`() {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val wsUrl = "ws://$loopback:41234/jam/room-abc"
        val invite = ReveraJamInviteParser.buildInviteUrl(wsUrl, "tok-secret-99", "Alice's PC")

        val parsedRoom = ReveraJamInviteParser.parseSync(invite) as? ParsedJamInvite.ReveraRoom
        assertNotNull(parsedRoom)
        assertEquals(wsUrl, parsedRoom?.wsUrl)
        assertEquals("tok-secret-99", parsedRoom?.token)
        assertEquals("Alice's PC", parsedRoom?.hostName)
        assertEquals("room-abc", parsedRoom?.roomId)

        val directWs = ReveraJamInviteParser.parseSync("wss://relay.example.com/jam/rm42?token=abc&host=Bob")
            as? ParsedJamInvite.ReveraRoom
        assertNotNull(directWs)
        assertEquals("wss://relay.example.com/jam/rm42", directWs?.wsUrl)
        assertEquals("abc", directWs?.token)
        assertEquals("Bob", directWs?.hostName)
        assertEquals("rm42", directWs?.roomId)

        val spotifyUri = ReveraJamInviteParser.parseSync("spotify:socialsession:joinTok123")
            as? ParsedJamInvite.SpotifyJam
        assertEquals("joinTok123", spotifyUri?.joinToken)

        val spotifyUrl = ReveraJamInviteParser.parseSync("https://open.spotify.com/socialsession/joinTok456?si=abcd")
            as? ParsedJamInvite.SpotifyJam
        assertEquals("joinTok456", spotifyUrl?.joinToken)

        val bareToken = ReveraJamInviteParser.parseSync("bareToken_789") as? ParsedJamInvite.SpotifyJam
        assertEquals("bareToken_789", bareToken?.joinToken)

        assertNull(ReveraJamInviteParser.parseSync("   "))
    }

    @Test
    fun `loopback server and client sync monotonic state revisions and estimate clock offset via pong`() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logger = RecordingDesktopLogger()
        val simulatedSkewMs = 4_500L
        val receivedStates = CopyOnWriteArrayList<JamRoomState>()

        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            roomId = "room-sync",
            token = "secret-sync-token",
            hostName = "HostDesk",
            bindHost = loopback,
            bindPort = 0,
            advertiseHostProvider = { loopback },
            clockMs = { System.currentTimeMillis() + simulatedSkewMs },
        )
        val client = ReveraJamRoomClient(
            wsUrl = "ws://$loopback:${server.start().port}/jam/room-sync",
            token = "secret-sync-token",
            memberName = "GuestLaptop",
            scope = scope,
            logger = logger,
            httpClient = createTestHttpClient(),
            pingIntervalMs = 120L,
            onStateReceived = { receivedStates += it },
        )

        try {
            client.connect()
            withTimeout(5_000L) { client.connected.first { it } }
            withTimeout(3_000L) { client.members.first { it.size == 2 } }
            assertEquals(listOf("HostDesk", "GuestLaptop"), client.members.value.map { it.name })
            assertTrue(client.members.value.first().isHost)
            assertFalse(client.members.value.last().isHost)

            val rev1 = server.publishState(
                JamRoomState(
                    trackUri = "spotify:track:first",
                    isrc = "USRC10000001",
                    title = "Track One",
                    artist = "Artist One",
                    durationMs = 200_000L,
                    positionMs = 15_000L,
                    isPlaying = true,
                    queue = listOf(JamQueueItem(trackUri = "spotify:track:next", title = "Next", artist = "NextArtist")),
                ),
            )
            val rev2 = server.publishState(
                JamRoomState(
                    trackUri = "spotify:track:second",
                    isrc = "USRC10000002",
                    title = "Track Two",
                    artist = "Artist Two",
                    durationMs = 180_000L,
                    positionMs = 3_000L,
                    isPlaying = false,
                ),
            )
            assertEquals(1L, rev1.revision)
            assertEquals(2L, rev2.revision)

            withTimeout(3_000L) {
                while (receivedStates.size < 2) delay(25L)
            }
            assertEquals(1L, receivedStates[0].revision)
            assertEquals("USRC10000001", receivedStates[0].isrc)
            assertEquals(1, receivedStates[0].queue.size)
            assertEquals(2L, receivedStates[1].revision)
            assertEquals("spotify:track:second", receivedStates[1].trackUri)
            assertFalse(receivedStates[1].isPlaying)

            withTimeout(3_000L) {
                client.clockOffsetMs.first { abs(it - simulatedSkewMs) < 500L }
            }
            assertTrue(abs(client.clockOffsetMs.value - simulatedSkewMs) < 500L)
        } finally {
            client.close()
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun `server rejects wrong auth token without registering guest`() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logger = RecordingDesktopLogger()
        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            roomId = "room-auth",
            token = "valid-token",
            hostName = "HostDesk",
            bindHost = loopback,
            bindPort = 0,
            advertiseHostProvider = { loopback },
        )
        val startInfo = server.start()
        val badClient = ReveraJamRoomClient(
            wsUrl = startInfo.wsUrl,
            token = "wrong-token",
            memberName = "Intruder",
            scope = scope,
            logger = logger,
            httpClient = createTestHttpClient(),
        )

        try {
            badClient.connect()
            val error = withTimeout(3_000L) { badClient.lastError.first { !it.isNullOrBlank() } }
            assertNotNull(error)
            assertFalse(badClient.connected.value)
            assertEquals(1, server.currentMembers().size)
        } finally {
            badClient.close()
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun `guest commands forward when allowed and reject when host disables guest control`() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logger = RecordingDesktopLogger()
        val capturedCommands = CopyOnWriteArrayList<JamWireMessage>()

        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            roomId = "room-cmd",
            token = "cmd-token",
            hostName = "HostDesk",
            initialAllowGuestControl = true,
            bindHost = loopback,
            bindPort = 0,
            advertiseHostProvider = { loopback },
            onGuestCommand = { capturedCommands += it },
        )
        val startInfo = server.start()
        val client = ReveraJamRoomClient(
            wsUrl = startInfo.wsUrl,
            token = "cmd-token",
            memberName = "GuestOne",
            scope = scope,
            logger = logger,
            httpClient = createTestHttpClient(),
        )

        try {
            client.connect()
            withTimeout(5_000L) { client.connected.first { it } }
            assertTrue(client.allowGuestControl.value)

            assertTrue(client.sendCommand(ReveraJamMessageTypes.CMD_PAUSE))
            assertTrue(client.sendCommand(ReveraJamMessageTypes.CMD_SEEK, positionMs = 42_500L))
            withTimeout(3_000L) {
                while (capturedCommands.size < 2) delay(25L)
            }
            assertEquals(ReveraJamMessageTypes.CMD_PAUSE, capturedCommands[0].action)
            assertEquals(ReveraJamMessageTypes.CMD_SEEK, capturedCommands[1].action)
            assertEquals(42_500L, capturedCommands[1].positionMs)

            server.setAllowGuestControl(false)
            withTimeout(3_000L) { client.allowGuestControl.first { !it } }

            assertTrue(client.sendCommand(ReveraJamMessageTypes.CMD_NEXT))
            val rejection = withTimeout(3_000L) { client.lastError.first { !it.isNullOrBlank() } }
            assertTrue(rejection?.contains("disabled", ignoreCase = true) == true)
            assertEquals(2, capturedCommands.size)
        } finally {
            client.close()
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun `closing server notifies connected guests with room closed event`() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logger = RecordingDesktopLogger()
        val closedReason = AtomicReference<String?>(null)

        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            roomId = "room-close",
            token = "close-token",
            hostName = "HostDesk",
            bindHost = loopback,
            bindPort = 0,
            advertiseHostProvider = { loopback },
        )
        val startInfo = server.start()
        val client = ReveraJamRoomClient(
            wsUrl = startInfo.wsUrl,
            token = "close-token",
            memberName = "GuestTwo",
            scope = scope,
            logger = logger,
            httpClient = createTestHttpClient(),
            onRoomClosed = { closedReason.set(it) },
        )

        try {
            client.connect()
            withTimeout(5_000L) { client.connected.first { it } }

            server.close()
            withTimeout(3_000L) {
                while (closedReason.get() == null) delay(25L)
            }
            assertTrue(closedReason.get()?.contains("ended", ignoreCase = true) == true)
            assertFalse(client.connected.value)
        } finally {
            client.close()
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun `clock offset estimator picks median of lowest rtt samples and ignores high rtt spikes`() {
        val estimator = JamClockOffsetEstimator(maxWindowSize = 12, bestSampleCount = 5)
        // 5 clean low-RTT samples around +1000ms offset:
        estimator.recordSample(sentAtMs = 1_000L, receivedAtMs = 1_020L, serverTimeMs = 2_010L) // rtt 20, offset 1000
        estimator.recordSample(sentAtMs = 2_000L, receivedAtMs = 2_018L, serverTimeMs = 3_019L) // rtt 18, offset 1010
        estimator.recordSample(sentAtMs = 3_000L, receivedAtMs = 3_022L, serverTimeMs = 4_006L) // rtt 22, offset 995
        estimator.recordSample(sentAtMs = 4_000L, receivedAtMs = 4_016L, serverTimeMs = 5_013L) // rtt 16, offset 1005
        estimator.recordSample(sentAtMs = 5_000L, receivedAtMs = 5_024L, serverTimeMs = 6_012L) // rtt 24, offset 1000
        // 1 huge network spike with bad asymmetric offset (+5000ms):
        val (medianRtt, offset) = estimator.recordSample(
            sentAtMs = 6_000L,
            receivedAtMs = 6_800L,
            serverTimeMs = 11_400L,
        )
        assertEquals(20L, medianRtt)
        assertEquals(1_000L, offset)
    }

    @Test
    fun `server closes unauthenticated pending sockets on shutdown`() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logger = RecordingDesktopLogger()
        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            roomId = "room-pending",
            token = "pending-token",
            bindHost = loopback,
            bindPort = 0,
            advertiseHostProvider = { loopback },
        )
        val info = server.start()
        val rawSocket = Socket()
        try {
            rawSocket.connect(InetSocketAddress(loopback, info.port), 2_000)
            rawSocket.soTimeout = 2_000
            // Give acceptLoop a moment to track the pre-handshake socket, then shut down server.
            delay(100L)
            server.close()

            val closedByServer = try {
                rawSocket.getInputStream().read() == -1
            } catch (_: IOException) {
                true
            }
            assertTrue(closedByServer, "Expected unauthenticated socket to be closed when server closes")
        } finally {
            runCatching { rawSocket.close() }
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun `controller trySendGuestCommand and isGuestSyncActive respect host guest and control flag`() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress().hostAddress
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logger = RecordingDesktopLogger()
        val hostPauseCount = AtomicInteger(0)

        val hostBridge = RecordingJamBridge(onPause = { hostPauseCount.incrementAndGet() })
        val guestBridge = RecordingJamBridge()
        val hostAuth = NoAccountAuthSession()
        val guestAuth = NoAccountAuthSession()

        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            roomId = "room-ctrl",
            token = "ctrl-token",
            hostName = "HostPC",
            initialAllowGuestControl = true,
            bindHost = loopback,
            bindPort = 0,
            advertiseHostProvider = { loopback },
            onGuestCommand = { msg -> DesktopJamStateMapper.executeGuestCommand(msg, hostBridge, logger, "Test") },
        )
        val startInfo = server.start()

        val hostController = DesktopJamController(hostAuth, scope, logger, hostBridge, createTestHttpClient())
        val guestController = DesktopJamController(guestAuth, scope, logger, guestBridge, createTestHttpClient())
        try {
            // Idle controller is neither guest-syncing nor allowed to send guest commands.
            assertFalse(hostController.isGuestSyncActive())
            assertFalse(hostController.trySendGuestCommand(ReveraJamMessageTypes.CMD_PAUSE))

            // Hosting a Revera Room -> not guest sync, trySendGuestCommand returns false.
            hostController.startReveraRoom(allowGuestControl = true)
            withTimeout(3_000L) { hostController.state.first { it.active && it.mode == DesktopJamMode.REVERA_ROOM } }
            assertFalse(hostController.isGuestSyncActive())
            assertFalse(hostController.trySendGuestCommand(ReveraJamMessageTypes.CMD_PAUSE))

            // Guest joins loopback room -> isGuestSyncActive true, trySendGuestCommand succeeds and reaches host.
            guestController.join(startInfo.inviteUrl)
            withTimeout(5_000L) { guestController.state.first { it.active && it.members.size == 2 } }
            assertTrue(guestController.isGuestSyncActive())
            assertTrue(guestController.trySendGuestCommand(ReveraJamMessageTypes.CMD_PAUSE))
            withTimeout(3_000L) {
                while (hostPauseCount.get() < 1) delay(25L)
            }
            assertEquals(1, hostPauseCount.get())

            // Host disables guest controls -> guest sees allowGuestControl=false and trySendGuestCommand returns false.
            server.setAllowGuestControl(false)
            withTimeout(3_000L) { guestController.state.first { !it.allowGuestControl } }
            assertFalse(guestController.trySendGuestCommand(ReveraJamMessageTypes.CMD_NEXT))
            assertTrue(guestController.isGuestSyncActive())
        } finally {
            guestController.close()
            hostController.close()
            server.close()
            scope.cancel()
        }
    }

    private class RecordingJamBridge(
        private val onPause: () -> Unit = {},
    ) : DesktopJamPlaybackBridge {
        override fun currentState(): DesktopPlaybackState = DesktopPlaybackState()
        override fun playTrack(track: DesktopAudioTrack, queue: List<DesktopAudioTrack>, positionMs: Long) = Unit
        override fun pause() = onPause()
        override fun resume() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun next() = Unit
        override fun previous() = Unit
        override fun enqueue(track: DesktopAudioTrack) = Unit
        override fun setSyncRateMultiplier(multiplier: Float) = Unit
        override fun setListenSyncSuppressed(suppressed: Boolean) = Unit
        override fun isRemoteSpotifyTvActive(): Boolean = false
    }

    private class NoAccountAuthSession : DesktopAuthSession {
        override val state: StateFlow<DesktopAuthState> = MutableStateFlow(DesktopAuthState.SignedOut)
        override val accountMode: StateFlow<DesktopAccountMode> = MutableStateFlow(DesktopAccountMode.NONE)
        override val spotifyApi: StateFlow<SpotifyApi?> = MutableStateFlow(null)
        override val ytmAccount: StateFlow<YtmAccount?> = MutableStateFlow(null)
        override val listenSyncStatus: StateFlow<DesktopListenSyncSnapshot> = MutableStateFlow(DesktopListenSyncSnapshot())
        override val detectedBrowsers: StateFlow<List<DesktopBrowserInfo>> = MutableStateFlow(emptyList())
        override suspend fun discoverBrowsers(): List<DesktopBrowserInfo> = emptyList()
        override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean): DesktopAuthState = state.value
        override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean): DesktopAuthState = state.value
        override suspend fun useNoAccountMode(): DesktopAuthState = state.value
        override suspend fun startPassQrReceive(deviceName: String): String = ""
        override suspend fun cancelPassQrReceive() = Unit
        override suspend fun reconnect(): DesktopAuthState = state.value
        override suspend fun signOut() = Unit
        override fun close() = Unit
    }
}
