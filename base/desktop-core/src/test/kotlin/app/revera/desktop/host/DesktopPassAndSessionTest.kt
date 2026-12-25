/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.host.cdp.CdpHost
import app.myspoti.pass.PassClient
import app.myspoti.pass.PassCookie
import app.myspoti.pass.PassExtension
import app.myspoti.pass.PassPayload
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DesktopPassAndSessionTest {

    @Test
    fun `real loopback PassServer and PassClient roundtrip delivers cookies and extension zip`() = runBlocking {
        val logger = RecordingDesktopLogger()
        val receivedCookies = CopyOnWriteArrayList<PassCookie>()
        val receivedExtensions = CopyOnWriteArrayList<Pair<String, ByteArray>>()
        val zipContent = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x0A, 0x00, 0x11, 0x22)

        val receiver = DesktopPassReceiver(
            logger = logger,
            onCookiesReceived = { cookies, _ -> receivedCookies.addAll(cookies) },
            onExtensionZip = { id, bytes -> receivedExtensions.add(id to bytes) },
            hostAddressProvider = { "127.0.0.1" },
        )
        receiver.use {
            val listening = it.start("Test Desktop")
            assertTrue(listening.inviteUri.startsWith("orpheon://pass?v=1&a=127.0.0.1:"))
            assertEquals("Test Desktop", listening.deviceName)
            assertEquals("127.0.0.1", listening.hostAddress)
            assertTrue(it.status.value is PassReceiveStatus.Listening)

            val payload = PassPayload(
                from = "Pixel 9",
                cookies = listOf(
                    PassCookie("sp_dc", "session-token-value"),
                    PassCookie("sp_key", "key-value"),
                ),
                extensions = listOf(
                    PassExtension(
                        id = "audio.sample.ext",
                        packageZip = Base64.getEncoder().encodeToString(zipContent),
                    ),
                ),
            )

            PassClient.send(listening.invite, payload)

            val deadline = System.currentTimeMillis() + 5_000L
            while (it.status.value !is PassReceiveStatus.Completed && System.currentTimeMillis() < deadline) {
                delay(20L)
            }
            val completed = it.status.value as? PassReceiveStatus.Completed
            assertNotNull(completed)
            assertEquals("Pixel 9", completed?.fromDevice)
            assertEquals(2, completed?.cookieCount)
            assertEquals(1, completed?.extensionCount)

            assertEquals(listOf("sp_dc", "sp_key"), receivedCookies.map { c -> c.name })
            assertEquals(1, receivedExtensions.size)
            assertEquals("audio.sample.ext", receivedExtensions.single().first)
            assertArrayEquals(zipContent, receivedExtensions.single().second)
        }
    }

    @Test
    fun `PassReceiver cancel transitions cleanly from Listening to Cancelled`() {
        val receiver = DesktopPassReceiver(
            logger = RecordingDesktopLogger(),
            hostAddressProvider = { "127.0.0.1" },
        )
        receiver.use {
            it.start("My Workstation")
            assertTrue(it.status.value is PassReceiveStatus.Listening)
            it.cancel()
            assertEquals(PassReceiveStatus.Cancelled, it.status.value)
            assertNull(it.activeInvite())
        }
    }

    @Test
    fun `no-account mode and reconnect persist NONE and report offline connected state`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = InMemorySettingsStore(DesktopSettings(accountMode = DesktopAccountMode.SPOTIFY))
        val discovery = BrowserDiscovery(FakeBrowserEnvironment(osName = "Linux"))
        val manager = DesktopAuthSessionManager(
            paths = createTestPaths(tempDir),
            settingsStore = settings,
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            browserDiscovery = discovery,
        )
        try {
            val state = manager.useNoAccountMode()
            val expected = DesktopAuthState.Connected(
                mode = DesktopAccountMode.NONE,
                accountName = "Local & Extensions",
                accountHandle = "offline",
                isPremium = false,
            )
            assertEquals(expected, state)
            assertEquals(expected, manager.state.value)
            assertEquals(DesktopAccountMode.NONE, manager.accountMode.value)
            assertEquals(DesktopAccountMode.NONE, settings.current().accountMode)
            assertNull(manager.spotifyApi.value)
            assertNull(manager.ytmAccount.value)

            val reconnected = manager.reconnect()
            assertEquals(expected, reconnected)
        } finally {
            manager.close()
            scope.cancel()
        }
    }

    @Test
    fun `returns recoverable Error when no Chromium browser is installed`(@TempDir tempDir: File) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val manager = DesktopAuthSessionManager(
            paths = createTestPaths(tempDir),
            settingsStore = InMemorySettingsStore(),
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            browserDiscovery = BrowserDiscovery(FakeBrowserEnvironment(osName = "Linux")),
        )
        try {
            val spotifyErr = manager.signInSpotify(interactive = true)
            assertTrue(spotifyErr is DesktopAuthState.Error)
            assertEquals(DesktopAccountMode.SPOTIFY, (spotifyErr as DesktopAuthState.Error).mode)
            assertTrue(spotifyErr.recoverable)

            val ytmErr = manager.signInYouTubeMusic(interactive = false)
            assertTrue(ytmErr is DesktopAuthState.Error)
            assertEquals(DesktopAccountMode.YTMUSIC, (ytmErr as DesktopAuthState.Error).mode)
        } finally {
            manager.close()
            scope.cancel()
        }
    }

    @Test
    fun `QR Pass stores Spotify cookies before browser connects and applies them on Spotify sign-in`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = InMemorySettingsStore()
        val logger = RecordingDesktopLogger()
        val receivedZip = CompletableDeferred<Pair<String, ByteArray>>()
        val appliedCookies = CopyOnWriteArrayList<PassCookie>()
        val zipBytes = "PK-test-extension".toByteArray(Charsets.UTF_8)

        val browserAvailable = AtomicBoolean(false)
        val chromePath = "/usr/bin/google-chrome"
        val toggleEnv = object : BrowserEnvironment {
            override val osName: String = "Linux"
            override val pathSeparator: String = ":"
            override fun env(name: String): String? = if (name == "PATH") "/usr/bin" else null
            override fun userHome(): String = "/home/tester"
            override fun isExecutableFile(path: String): Boolean = browserAvailable.get() && path == chromePath
            override fun canonicalPath(path: String): String = path
            override fun probeVersion(executablePath: String): String? = null
        }

        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        val processHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val fakeSpotifySession = FakeSpotifyCdpSession(
            scope = scope,
            onCookiesApplied = { cookies -> appliedCookies.addAll(cookies) },
            connectedProfile = DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Ada Lovelace",
                accountHandle = "ada_music",
                avatarUrl = "https://i.scdn.co/image/avatar",
                isPremium = true,
            ),
        )

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { processHandle },
            )
            val connector = object : DesktopCdpConnector {
                override suspend fun connectSpotify(
                    cdpUrl: String,
                    httpClient: OkHttpClient,
                    parentScope: CoroutineScope,
                ): SpotifyCdpSession = fakeSpotifySession

                override suspend fun connectYouTubeMusic(
                    cdpUrl: String,
                    httpClient: OkHttpClient,
                    parentScope: CoroutineScope,
                ): YtmCdpSession {
                    throw IllegalStateException("YouTube Music connector should not be called in Spotify test")
                }
            }
            val manager = DesktopAuthSessionManager(
                paths = createTestPaths(tempDir),
                settingsStore = settings,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                browserDiscovery = BrowserDiscovery(toggleEnv),
                onPassExtension = { id, bytes -> receivedZip.complete(id to bytes) },
                browserLauncher = launcher,
                cdpConnector = connector,
                passHostAddressProvider = { "127.0.0.1" },
                loginPollIntervalMs = 25L,
                initialReadyTimeoutMs = 500L,
                bridgeReadyTimeoutMs = 500L,
            )
            try {
                // Start Pass QR receive while no browser is available yet.
                val uri = manager.startPassQrReceive("Revera PC")
                assertTrue(uri.startsWith("orpheon://pass?v=1&a=127.0.0.1:"))
                assertTrue(manager.state.value is DesktopAuthState.AwaitingPassQr)

                val invite = manager.passReceiver.activeInvite()
                assertNotNull(invite)
                PassClient.send(
                    requireNotNull(invite),
                    PassPayload(
                        from = "Phone Revera",
                        cookies = listOf(PassCookie("sp_dc", "qr-sp-dc-token")),
                        extensions = listOf(
                            PassExtension("ext.pass.demo", Base64.getEncoder().encodeToString(zipBytes)),
                        ),
                    ),
                )

                val (extId, extPayload) = receivedZip.await()
                assertEquals("ext.pass.demo", extId)
                assertArrayEquals(zipBytes, extPayload)

                val cookieDeadline = System.currentTimeMillis() + 3_000L
                while (
                    (manager.pendingSpotifyCookies().isEmpty() || manager.state.value is DesktopAuthState.AwaitingPassQr) &&
                    System.currentTimeMillis() < cookieDeadline
                ) {
                    delay(20L)
                }
                assertEquals(listOf("sp_dc"), manager.pendingSpotifyCookies().map { it.name })
                assertFalse(manager.state.value is DesktopAuthState.AwaitingPassQr)

                // Make browser available and connect Spotify: pending cookies must apply and clear.
                browserAvailable.set(true)
                val discovered = manager.discoverBrowsers()
                assertEquals(listOf(DesktopBrowserKind.CHROME), discovered.map { it.kind })
                assertEquals(discovered, manager.detectedBrowsers.value)

                val connected = manager.signInSpotify(interactive = false)
                assertTrue(connected is DesktopAuthState.Connected)
                val connectedSpotify = connected as DesktopAuthState.Connected
                assertEquals(DesktopAccountMode.SPOTIFY, connectedSpotify.mode)
                assertEquals("Ada Lovelace", connectedSpotify.accountName)
                assertEquals("ada_music", connectedSpotify.accountHandle)
                assertTrue(connectedSpotify.isPremium)
                assertEquals(DesktopAccountMode.SPOTIFY, settings.current().accountMode)
                assertEquals(listOf("sp_dc"), appliedCookies.map { it.name })
                assertTrue(manager.pendingSpotifyCookies().isEmpty())
                assertTrue(fakeSpotifySession.reloadCount.get() >= 1)
                assertNotNull(manager.spotifyApi.value)

                manager.signOut()
                assertEquals(DesktopAuthState.SignedOut, manager.state.value)
                assertEquals(DesktopAccountMode.NONE, settings.current().accountMode)
                assertNull(manager.spotifyApi.value)
                assertFalse(processHandle.isAlive)
            } finally {
                manager.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `YouTube Music interactive sign-in transitions from AwaitingLogin to Connected and clears on signOut`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = InMemorySettingsStore()
        val logger = RecordingDesktopLogger()
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        val chromePath = "/usr/bin/google-chrome"
        val discovery = BrowserDiscovery(
            FakeBrowserEnvironment(
                osName = "Linux",
                executablePaths = setOf(chromePath),
            ),
        )
        val processHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val pageHost = FakePageHost(initialCookieHeader = null)
        val ytmAccount = YtmAccount(pageHost, pageHost, httpClient, scope)
        val fakeYtmSession = FakeYtmCdpSession(pageHost, ytmAccount)

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { processHandle },
            )
            val connector = object : DesktopCdpConnector {
                override suspend fun connectSpotify(
                    cdpUrl: String,
                    httpClient: OkHttpClient,
                    parentScope: CoroutineScope,
                ): SpotifyCdpSession {
                    throw IllegalStateException("Spotify connector should not be called in YTM test")
                }

                override suspend fun connectYouTubeMusic(
                    cdpUrl: String,
                    httpClient: OkHttpClient,
                    parentScope: CoroutineScope,
                ): YtmCdpSession = fakeYtmSession
            }
            val manager = DesktopAuthSessionManager(
                paths = createTestPaths(tempDir),
                settingsStore = settings,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                browserDiscovery = discovery,
                onPassExtension = { _, _ -> },
                browserLauncher = launcher,
                cdpConnector = connector,
                passHostAddressProvider = { "127.0.0.1" },
                loginPollIntervalMs = 25L,
            )
            try {
                val awaiting = manager.signInYouTubeMusic(interactive = true)
                assertTrue(awaiting is DesktopAuthState.AwaitingLogin)
                assertEquals(DesktopAccountMode.YTMUSIC, (awaiting as DesktopAuthState.AwaitingLogin).mode)
                assertTrue(Ytm.SIGN_IN_URL in pageHost.navigatedUrls)

                // Simulate user finishing Google sign-in and landing back on music.youtube.com.
                pageHost.cookieHeader = "SAPISID=test-sapisid-cookie; SID=12345"
                pageHost.emitLoad(Ytm.HOME_URL)

                val deadline = System.currentTimeMillis() + 3_000L
                while (manager.state.value !is DesktopAuthState.Connected && System.currentTimeMillis() < deadline) {
                    delay(20L)
                }
                val connected = manager.state.value as? DesktopAuthState.Connected
                assertNotNull(connected)
                assertEquals(DesktopAccountMode.YTMUSIC, connected?.mode)
                assertEquals(DesktopAccountMode.YTMUSIC, settings.current().accountMode)
                assertNotNull(manager.ytmAccount.value)

                // Cancel Pass QR restores the Connected state cleanly.
                manager.startPassQrReceive("Desktop YTM")
                assertTrue(manager.state.value is DesktopAuthState.AwaitingPassQr)
                manager.cancelPassQrReceive()
                assertEquals(connected, manager.state.value)

                manager.signOut()
                assertTrue(pageHost.cleared)
                assertEquals(DesktopAuthState.SignedOut, manager.state.value)
                assertNull(manager.ytmAccount.value)
                assertEquals(DesktopAccountMode.NONE, settings.current().accountMode)
            } finally {
                manager.close()
                scope.cancel()
            }
        }
    }

    private class FakeSpotifyCdpSession(
        scope: CoroutineScope,
        private val onCookiesApplied: (List<PassCookie>) -> Unit,
        private val connectedProfile: DesktopAuthState.Connected,
    ) : SpotifyCdpSession {
        private val bridgeHost = FakeBridgeHost()
        private val loads = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        override val api = SpotifyApi(bridgeHost, scope, OkHttpClient())
        override val cdpHost: CdpHost? = null
        val reloadCount = AtomicInteger(0)
        @Volatile
        private var signedIn = false

        override suspend fun applyCookies(cookies: List<PassCookie>) {
            onCookiesApplied(cookies)
            if (cookies.any { it.name == "sp_dc" && it.value.isNotBlank() }) {
                signedIn = true
            }
        }

        override suspend fun reload() {
            reloadCount.incrementAndGet()
            loads.tryEmit(Unit)
        }

        override suspend fun awaitLoad() {
            loads.first()
        }

        override suspend fun isSignedIn(): Boolean = signedIn

        override suspend fun fetchConnectedProfile(): DesktopAuthState.Connected = connectedProfile

        override fun close() = Unit
    }

    private class FakeYtmCdpSession(
        private val pageHost: FakePageHost,
        override val account: YtmAccount,
    ) : YtmCdpSession {
        override val loads: Flow<String>
            get() = pageHost.loads

        override suspend fun navigate(url: String) = pageHost.navigate(url)

        override suspend fun open() = account.open()

        override suspend fun refreshSignIn(): Boolean = account.refreshSignIn()

        override suspend fun signOut() = account.signOut()

        override fun close() = Unit
    }

    private class ReadyCdpServer : Closeable {
        private val running = AtomicBoolean(true)
        private val serverSocket = ServerSocket().apply {
            reuseAddress = true
            soTimeout = 200
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        val port: Int = serverSocket.localPort

        private val thread = Thread({
            while (running.get()) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    continue
                }
                client.use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                    }
                    val body = """{"Browser":"Chrome/132.0","webSocketDebuggerUrl":"ws://127.0.0.1:$port/devtools/browser/test"}"""
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val out = socket.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8),
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }, "ready-cdp-test-server").apply {
            isDaemon = true
            start()
        }

        override fun close() {
            running.set(false)
            try {
                serverSocket.close()
            } catch (_: Exception) {
                // Socket already closed during shutdown.
            }
            thread.join(1_000L)
        }
    }
}
