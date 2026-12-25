/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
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
}
