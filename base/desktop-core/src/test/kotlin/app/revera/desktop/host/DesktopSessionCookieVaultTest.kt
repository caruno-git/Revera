/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class DesktopSessionCookieVaultTest {

    @Test
    fun `vault strips consent bloat and invalid cookie characters while preserving auth cookies`(
        @TempDir tempDir: File,
    ) {
        val logger = RecordingDesktopLogger()
        val vault = DesktopSessionCookieVault(createTestPaths(tempDir), logger)
        vault.saveSpotifyCookies(
            listOf(
                PassCookie("sp_dc", "session-token-211"),
                PassCookie("sp_key", "key-token-36"),
                PassCookie("__Host-device_id", "AQDevice"),
                PassCookie("OptanonConsent", "isGpcEnabled=0&datestamp=foo"),
                PassCookie("OptanonAlertBoxClosed", "2026-12-25"),
                PassCookie("eupubconsent-v2", "CP12345"),
                PassCookie("bad name", "ignored"),
                PassCookie("sp_bad", "line1\r\nline2"),
            ),
        )

        val loaded = vault.loadSpotifyCookies()
        assertEquals(listOf("sp_dc", "sp_key", "__Host-device_id"), loaded.map { it.name })
    }

    @Test
    fun `prepareSpotifySessionBridge survives cookie restore error and still lets interactive sign-in proceed`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val cookieVault = DesktopSessionCookieVault(paths, logger)
        cookieVault.saveSpotifyCookies(listOf(PassCookie("sp_dc", "stale-token")))

        val discovery = BrowserDiscovery(FakeBrowserEnvironment("Linux", executablePaths = setOf("/usr/bin/google-chrome")))
        val httpClient = createTestHttpClient()
        val handle = FakeBrowserProcessHandle(aliveInitially = true)
        val applyAttempted = AtomicBoolean(false)
        val session = FakeSpotifyCdpSession(
            scope = scope,
            connectedProfile = DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Test Listener",
                accountHandle = "listener",
                isPremium = false,
            ),
            onCookiesApplied = {
                applyAttempted.set(true)
                throw IllegalStateException("""{"code":-32602,"message":"Sanitizing cookie failed"}""")
            },
        )

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { handle },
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
                cdpConnector = FakeDesktopCdpConnector(spotifyFactory = { session }),
                cookieVault = cookieVault,
            )
            try {
                val result = manager.signInSpotify(interactive = true)
                assertTrue(applyAttempted.get())
                assertTrue(result is DesktopAuthState.AwaitingLogin)
                assertTrue(handle.isAlive)
            } finally {
                manager.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `native window hiding keeps single browser for interactive login without launching a second Chrome`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val cookieVault = DesktopSessionCookieVault(paths, logger)
        val discovery = BrowserDiscovery(
            FakeBrowserEnvironment(
                osName = "Windows 11",
                envVars = mapOf("PROGRAMFILES" to "C:\\Program Files"),
                executablePaths = setOf("C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe"),
            ),
        )
        val httpClient = createTestHttpClient()
        val singleHandle = FakeBrowserProcessHandle(aliveInitially = true, pid = 4242L)
        val launchedCommands = CopyOnWriteArrayList<List<String>>()
        val visibilityCalls = CopyOnWriteArrayList<Pair<Long, Boolean>>()
        val profile = DesktopAuthState.Connected(
            mode = DesktopAccountMode.SPOTIFY,
            accountName = "Komarov",
            accountHandle = "komarov",
            isPremium = true,
        )
        val session = FakeSpotifyCdpSession(scope = scope, connectedProfile = profile)

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { cmd ->
                    launchedCommands += cmd
                    singleHandle
                },
                orphanCleaner = {},
                nativeWindowHidingSupported = { true },
                windowVisibilityController = { pid, visible ->
                    visibilityCalls += pid to visible
                    true
                },
            )
            val manager = createTestSessionManager(
                paths = paths,
                settingsStore = settings,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                browserDiscovery = discovery,
                browserLauncher = launcher,
                cdpConnector = FakeDesktopCdpConnector(spotifyFactory = { session }),
                cookieVault = cookieVault,
            )
            try {
                val awaiting = manager.signInSpotify(interactive = true)
                assertTrue(awaiting is DesktopAuthState.AwaitingLogin)
                assertEquals(1, launchedCommands.size)
                assertTrue(SPOTIFY_LOGIN_URL in launchedCommands[0])
                assertFalse(launchedCommands[0].any { it.startsWith("--app=") })
                assertEquals(0, session.reloadCount.get())

                session.completeInteractiveLogin(listOf(PassCookie("sp_dc", "single-browser-sp-dc")))

                val deadline = System.currentTimeMillis() + 5_000L
                while (
                    (manager.state.value !is DesktopAuthState.Connected || visibilityCalls.isEmpty()) &&
                    System.currentTimeMillis() < deadline
                ) {
                    delay(20L)
                }

                assertEquals(1, launchedCommands.size)
                assertTrue(singleHandle.isAlive)
                assertSame(session.api, manager.spotifyApi.value)
                assertEquals(listOf(4242L to false), visibilityCalls)
                assertEquals(listOf("sp_dc"), cookieVault.loadSpotifyCookies().map { it.name })
            } finally {
                manager.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `cancelling caller UI scope upon Connected does not tear down active Spotify browser`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val welcomeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val cookieVault = DesktopSessionCookieVault(paths, logger)
        cookieVault.saveSpotifyCookies(listOf(PassCookie("sp_dc", "saved-sp-dc")))
        val discovery = BrowserDiscovery(
            FakeBrowserEnvironment(
                osName = "Windows 11",
                envVars = mapOf("PROGRAMFILES" to "C:\\Program Files"),
                executablePaths = setOf("C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe"),
            ),
        )
        val httpClient = createTestHttpClient()
        val browserHandle = FakeBrowserProcessHandle(aliveInitially = true, pid = 5151L)
        val lowPowerApplied = AtomicBoolean(false)
        val baseSession = FakeSpotifyCdpSession(
            scope = appScope,
            connectedProfile = DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Komarov",
                accountHandle = "komarov",
                isPremium = true,
            ),
        )
        baseSession.completeInteractiveLogin(listOf(PassCookie("sp_dc", "saved-sp-dc")))
        val slowLowPowerSession = object : SpotifyCdpSession by baseSession {
            override suspend fun setLowPowerMode(enabled: Boolean) {
                delay(150L)
                lowPowerApplied.set(enabled)
            }
        }

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { browserHandle },
                orphanCleaner = {},
                nativeWindowHidingSupported = { true },
                windowVisibilityController = { _, _ -> true },
            )
            val manager = createTestSessionManager(
                paths = paths,
                settingsStore = settings,
                logger = logger,
                scope = appScope,
                httpClient = httpClient,
                browserDiscovery = discovery,
                browserLauncher = launcher,
                cdpConnector = FakeDesktopCdpConnector(spotifyFactory = { slowLowPowerSession }),
                cookieVault = cookieVault,
            )
            try {
                // Simulate DesktopWelcomeScreen cancelling its coroutine scope the moment Connected emits.
                val signInJob = welcomeScope.launch { manager.signInSpotify(interactive = true) }
                manager.state.first { it is DesktopAuthState.Connected }
                welcomeScope.cancel()
                signInJob.join()

                val deadline = System.currentTimeMillis() + 3_000L
                while (!lowPowerApplied.get() && System.currentTimeMillis() < deadline) {
                    delay(20L)
                }

                assertTrue(lowPowerApplied.get(), "Expected low-power transition to finish on sessionScope")
                assertTrue(browserHandle.isAlive, "Browser must stay alive after caller UI scope unmounts")
                assertSame(baseSession.api, manager.spotifyApi.value)
                assertTrue(manager.state.value is DesktopAuthState.Connected)
            } finally {
                welcomeScope.cancel()
                manager.close()
                appScope.cancel()
            }
        }
    }

    @Test
    fun `freshLogin clears saved vault cookies and profile session so account switching never reuses old account`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val cookieVault = DesktopSessionCookieVault(paths, logger)
        cookieVault.saveSpotifyCookies(listOf(PassCookie("sp_dc", "old-account-cookie")))

        // Seed stale Chromium profile cookie file to verify profile wipe before launching new login window.
        val staleCookiesFile = File(paths.browserProfileDir, "$SPOTIFY_PROFILE_DIR/Default/Network/Cookies")
        staleCookiesFile.parentFile.mkdirs()
        staleCookiesFile.writeText("stale-sqlite-cookies")

        val discovery = BrowserDiscovery(FakeBrowserEnvironment("Linux", executablePaths = setOf("/usr/bin/google-chrome")))
        val httpClient = createTestHttpClient()
        val handle = FakeBrowserProcessHandle(aliveInitially = true)
        val launchedCommands = CopyOnWriteArrayList<List<String>>()
        val applyCalled = AtomicBoolean(false)
        val freshSession = FakeSpotifyCdpSession(
            scope = scope,
            connectedProfile = DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Second Account",
                accountHandle = "second",
                isPremium = false,
            ),
            initialSignedIn = true,
            initialExportedCookies = listOf(PassCookie("sp_dc", "old-account-cookie")),
            onCookiesApplied = { applyCalled.set(true) },
        )

        ReadyCdpServer().use { cdpServer ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = { cdpServer.port },
                processStarter = { cmd ->
                    launchedCommands += cmd
                    handle
                },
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
                cdpConnector = FakeDesktopCdpConnector(spotifyFactory = { freshSession }),
                cookieVault = cookieVault,
            )
            try {
                val result = manager.signInSpotify(interactive = true, freshLogin = true)
                assertTrue(result is DesktopAuthState.AwaitingLogin, "Expected fresh login prompt, got $result")
                assertFalse(applyCalled.get(), "Old vault cookies must not be applied during fresh login")
                assertTrue(cookieVault.loadSpotifyCookies().isEmpty(), "Vault cookies must be cleared on fresh login")
                assertFalse(staleCookiesFile.exists(), "Stale Chromium profile cookies must be wiped before launch")
                assertTrue(freshSession.clearCookiesCount.get() >= 1, "CDP clearCookies must run on fresh login")
                assertTrue(SPOTIFY_LOGIN_URL in launchedCommands.last())

                // Completing login with a new account saves the new account's cookie and connects it.
                freshSession.completeInteractiveLogin(listOf(PassCookie("sp_dc", "second-account-cookie")))
                val connected = manager.state.first { it is DesktopAuthState.Connected } as DesktopAuthState.Connected
                assertEquals("Second Account", connected.accountName)
                assertEquals(listOf("second-account-cookie"), cookieVault.loadSpotifyCookies().map { it.value })
            } finally {
                manager.close()
                scope.cancel()
            }
        }
    }
}
