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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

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
    fun `cold-start Spotify reconnect restores vaulted sp_dc directly over HTTP without opening browser`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val vault = DesktopSessionCookieVault(paths, logger)
        vault.saveSpotifyCookies(listOf(PassCookie("sp_dc", "vault-sp-dc-token-123456")))

        val openedUrls = CopyOnWriteArrayList<String>()
        lateinit var createdSession: FakeDirectSpotifySession
        val connector = FakeDirectSessionConnector(
            spotifyFactory = { cookies ->
                FakeDirectSpotifySession(
                    scope = scope,
                    initialCookies = cookies,
                    connectedProfile = DesktopAuthState.Connected(
                        mode = DesktopAccountMode.SPOTIFY,
                        accountName = "Grace Hopper",
                        accountHandle = "ghopper",
                        isPremium = true,
                    ),
                ).also { createdSession = it }
            },
        )
        val manager = createTestSessionManager(
            paths = paths,
            settingsStore = settings,
            logger = logger,
            scope = scope,
            httpClient = createTestHttpClient(),
            sessionConnector = connector,
            openedUrls = openedUrls,
            cookieVault = vault,
        )
        try {
            val state = manager.signInSpotify(interactive = false) as DesktopAuthState.Connected
            assertEquals("Grace Hopper", state.accountName)
            assertSame(createdSession.api, manager.spotifyApi.value)
            assertTrue(openedUrls.isEmpty(), "Cold-start reconnect must not open a browser window")
            assertEquals(listOf("sp_dc"), connector.spotifyConnectCalls.single().map { it.name })
        } finally {
            manager.close()
            scope.cancel()
        }
    }

    @Test
    fun `freshLogin clears saved vault cookies and prompts for new session without reusing old account`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val vault = DesktopSessionCookieVault(paths, logger)
        vault.saveSpotifyCookies(listOf(PassCookie("sp_dc", "old-account-cookie-123456")))

        val openedUrls = CopyOnWriteArrayList<String>()
        val connector = FakeDirectSessionConnector(
            spotifyFactory = { cookies ->
                FakeDirectSpotifySession(
                    scope = scope,
                    initialCookies = cookies,
                    connectedProfile = DesktopAuthState.Connected(
                        mode = DesktopAccountMode.SPOTIFY,
                        accountName = "Second Account",
                        accountHandle = "second",
                        isPremium = false,
                    ),
                )
            },
        )
        val manager = createTestSessionManager(
            paths = paths,
            settingsStore = settings,
            logger = logger,
            scope = scope,
            httpClient = createTestHttpClient(),
            sessionConnector = connector,
            openedUrls = openedUrls,
            cookieVault = vault,
        )
        try {
            val result = manager.signInSpotify(interactive = true, freshLogin = true)
            assertTrue(result is DesktopAuthState.AwaitingLogin)
            assertTrue(vault.loadSpotifyCookies().isEmpty(), "Vault cookies must be wiped on freshLogin")
            assertTrue(connector.spotifyConnectCalls.isEmpty(), "Old cookies must not be connected on freshLogin")
            assertEquals(1, openedUrls.size)

            val connected = manager.importSpotifySessionCookies("second-account-cookie-789012")
            assertTrue(connected is DesktopAuthState.Connected)
            assertEquals("Second Account", (connected as DesktopAuthState.Connected).accountName)
            assertEquals(listOf("second-account-cookie-789012"), vault.loadSpotifyCookies().map { it.value })
        } finally {
            manager.close()
            scope.cancel()
        }
    }

    @Test
    fun `parseYtmCookieInput handles Cookie headers and JSON exports while rejecting incomplete input`() {
        val fromHeader = DesktopBrowserSessionHelper.parseYtmCookieInput(
            "Cookie: SID=abc123; SAPISID=1234567890/AbCdEfGh; HSID=xyz",
        )
        assertEquals(listOf("SID", "SAPISID", "HSID"), fromHeader.map { it.name })

        val fromJson = DesktopBrowserSessionHelper.parseYtmCookieInput(
            """[{"name":"__Secure-3PAPISID","value":"9876543210/ZxCvBnMl"},{"name":"SID","value":"s1"}]""",
        )
        assertEquals(listOf("__Secure-3PAPISID", "SID"), fromJson.map { it.name })

        val missingAuth = DesktopBrowserSessionHelper.parseYtmCookieInput("SID=abc123; PREF=tz=UTC")
        assertTrue(missingAuth.isEmpty())
        assertFalse(DesktopBrowserSessionHelper.parseSpotifyCookieInput("short").isNotEmpty())
    }
}
