/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassClient
import app.myspoti.pass.PassCookie
import app.myspoti.pass.PassExtension
import app.myspoti.pass.PassPayload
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
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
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
    fun `DesktopSessionCookieVault atomically saves loads merges and clears Spotify cookies`(
        @TempDir tempDir: File,
    ) {
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val vault = DesktopSessionCookieVault(paths, logger)

        assertTrue(vault.loadSpotifyCookies().isEmpty())

        vault.saveSpotifyCookies(
            listOf(
                PassCookie("sp_dc", "token-v1"),
                PassCookie("sp_key", "key-v1"),
                PassCookie("   ", "ignored-blank"),
            ),
        )
        val expectedFile = File(paths.dataDir, DesktopSessionCookieVault.SPOTIFY_SESSION_FILE_NAME)
        assertTrue(expectedFile.isFile)

        val reloaded = DesktopSessionCookieVault(paths, logger).loadSpotifyCookies()
        assertEquals(
            listOf(PassCookie("sp_dc", "token-v1"), PassCookie("sp_key", "key-v1")),
            reloaded,
        )

        val merged = DesktopSessionCookieVault.mergeCookies(
            primary = listOf(PassCookie("sp_dc", "token-v2")),
            fallback = reloaded,
        )
        assertEquals(
            listOf(PassCookie("sp_dc", "token-v2"), PassCookie("sp_key", "key-v1")),
            merged,
        )

        vault.clearSpotifyCookies()
        assertFalse(expectedFile.exists())
        assertTrue(vault.loadSpotifyCookies().isEmpty())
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
            assertEquals(expected, manager.reconnect())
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

        val httpClient = createTestHttpClient()
        val processHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val fakeSpotifySession = FakeSpotifyCdpSession(
            scope = scope,
            onCookiesApplied = { appliedCookies.addAll(it) },
            connectedProfile = DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Ada Lovelace",
                accountHandle = "ada_music",
                avatarUrl = "https://i.scdn.co/image/avatar",
                isPremium = true,
            ),
        )

        ReadyCdpServer().use { cdpServer ->
            val paths = createTestPaths(tempDir)
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { processHandle },
                orphanCleaner = {},
            )
            val manager = createTestSessionManager(
                paths = paths,
                settingsStore = settings,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                browserDiscovery = BrowserDiscovery(toggleEnv),
                browserLauncher = launcher,
                cdpConnector = FakeDesktopCdpConnector(spotifyFactory = { fakeSpotifySession }),
                onPassExtension = { id, bytes -> receivedZip.complete(id to bytes) },
            )
            try {
                val uri = manager.startPassQrReceive("Revera PC")
                assertTrue(uri.startsWith("orpheon://pass?v=1&a=127.0.0.1:"))
                assertTrue(manager.state.value is DesktopAuthState.AwaitingPassQr)

                val invite = requireNotNull(manager.passReceiver.activeInvite())
                PassClient.send(
                    invite,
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

                browserAvailable.set(true)
                val discovered = manager.discoverBrowsers()
                assertEquals(listOf(DesktopBrowserKind.CHROME), discovered.map { it.kind })
                assertEquals(discovered, manager.detectedBrowsers.value)

                val connected = manager.signInSpotify(interactive = false) as DesktopAuthState.Connected
                assertEquals(DesktopAccountMode.SPOTIFY, connected.mode)
                assertEquals("Ada Lovelace", connected.accountName)
                assertEquals("ada_music", connected.accountHandle)
                assertTrue(connected.isPremium)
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
                assertTrue(DesktopSessionCookieVault(paths, logger).loadSpotifyCookies().isEmpty())
            } finally {
                manager.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `cold-start Spotify sign-in restores cookies from vault and retries hydration delays`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore(DesktopSettings(accountMode = DesktopAccountMode.SPOTIFY))
        val cookieVault = DesktopSessionCookieVault(paths, logger)
        cookieVault.saveSpotifyCookies(
            listOf(
                PassCookie("sp_dc", "vault-sp-dc-token"),
                PassCookie("sp_t", "vault-sp-t-token"),
            ),
        )

        val discovery = BrowserDiscovery(FakeBrowserEnvironment("Linux", executablePaths = setOf("/usr/bin/google-chrome")))
        val httpClient = createTestHttpClient()
        val processHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val appliedCookies = CopyOnWriteArrayList<PassCookie>()
        val fakeSession = FakeSpotifyCdpSession(
            scope = scope,
            onCookiesApplied = { appliedCookies.addAll(it) },
            connectedProfile = DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Grace Hopper",
                accountHandle = "ghopper",
                isPremium = true,
            ),
            failSignInChecksCount = 2,
        )

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { processHandle },
                orphanCleaner = {},
            )
            val manager = createTestSessionManager(
                paths = paths,
                settingsStore = settings,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                browserDiscovery = discovery,
                browserLauncher = launcher,
                cdpConnector = FakeDesktopCdpConnector(spotifyFactory = { fakeSession }),
                cookieVault = cookieVault,
            )
            try {
                val state = manager.signInSpotify(interactive = false) as DesktopAuthState.Connected
                assertEquals("Grace Hopper", state.accountName)
                assertEquals(listOf("sp_dc", "sp_t"), appliedCookies.map { it.name })
                assertTrue(fakeSession.signInCheckCount.get() >= 3)
                assertTrue(fakeSession.exportCookiesCount.get() >= 1)
                assertSame(fakeSession.api, manager.spotifyApi.value)

                manager.signOut()
                assertTrue(cookieVault.loadSpotifyCookies().isEmpty())
            } finally {
                manager.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `interactive Spotify login persists cookies and hands off to headless browser`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val cookieVault = DesktopSessionCookieVault(paths, logger)
        val discovery = BrowserDiscovery(FakeBrowserEnvironment("Linux", executablePaths = setOf("/usr/bin/google-chrome")))
        val httpClient = createTestHttpClient()

        val interactiveHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val headlessHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val launchedCommands = CopyOnWriteArrayList<List<String>>()
        val headlessAppliedCookies = CopyOnWriteArrayList<PassCookie>()
        val launchIndex = AtomicInteger(0)
        val connectIndex = AtomicInteger(0)
        val profile = DesktopAuthState.Connected(
            mode = DesktopAccountMode.SPOTIFY,
            accountName = "Alan Turing",
            accountHandle = "aturing",
            isPremium = true,
        )
        val interactiveSession = FakeSpotifyCdpSession(scope = scope, connectedProfile = profile)
        val headlessSession = FakeSpotifyCdpSession(
            scope = scope,
            onCookiesApplied = { headlessAppliedCookies.addAll(it) },
            connectedProfile = profile,
        )

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { cmd ->
                    launchedCommands += cmd
                    if (launchIndex.incrementAndGet() == 1) interactiveHandle else headlessHandle
                },
                orphanCleaner = {},
                nativeWindowHidingSupported = { false },
            )
            val manager = createTestSessionManager(
                paths = paths,
                settingsStore = settings,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                browserDiscovery = discovery,
                browserLauncher = launcher,
                cdpConnector = FakeDesktopCdpConnector(
                    spotifyFactory = { if (connectIndex.incrementAndGet() == 1) interactiveSession else headlessSession },
                ),
                cookieVault = cookieVault,
            )
            try {
                val awaiting = manager.signInSpotify(interactive = true)
                assertTrue(awaiting is DesktopAuthState.AwaitingLogin)
                assertTrue(interactiveHandle.isAlive)

                interactiveSession.completeInteractiveLogin(
                    listOf(PassCookie("sp_dc", "fresh-interactive-sp-dc")),
                )

                val deadline = System.currentTimeMillis() + 5_000L
                while (
                    (interactiveHandle.isAlive || manager.spotifyApi.value !== headlessSession.api) &&
                    System.currentTimeMillis() < deadline
                ) {
                    delay(20L)
                }

                assertFalse(interactiveHandle.isAlive)
                assertTrue(headlessHandle.isAlive)
                assertSame(headlessSession.api, manager.spotifyApi.value)
                assertTrue(manager.state.value is DesktopAuthState.Connected)
                assertEquals(listOf("sp_dc"), headlessAppliedCookies.map { it.name })
                assertEquals(
                    listOf(PassCookie("sp_dc", "fresh-interactive-sp-dc")),
                    cookieVault.loadSpotifyCookies(),
                )
                assertEquals(2, launchedCommands.size)
                assertFalse("--headless=new" in launchedCommands[0])
                assertTrue("--headless=new" in launchedCommands[1])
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
        val httpClient = createTestHttpClient()
        val discovery = BrowserDiscovery(FakeBrowserEnvironment("Linux", executablePaths = setOf("/usr/bin/google-chrome")))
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
                orphanCleaner = {},
            )
            val manager = createTestSessionManager(
                paths = createTestPaths(tempDir),
                settingsStore = settings,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                browserDiscovery = discovery,
                browserLauncher = launcher,
                cdpConnector = FakeDesktopCdpConnector(ytmFactory = { fakeYtmSession }),
            )
            try {
                val awaiting = manager.signInYouTubeMusic(interactive = true)
                assertTrue(awaiting is DesktopAuthState.AwaitingLogin)
                assertEquals(DesktopAccountMode.YTMUSIC, (awaiting as DesktopAuthState.AwaitingLogin).mode)
                assertTrue(Ytm.SIGN_IN_URL in pageHost.navigatedUrls)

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
}
