/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassClient
import app.myspoti.pass.PassCookie
import app.myspoti.pass.PassExtension
import app.myspoti.pass.PassPayload
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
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

class DesktopPassAndSessionTest {

    @Test
    fun `real loopback PassServer and PassClient roundtrip delivers cookies and extension zip`() = runBlocking {
        val logger = RecordingDesktopLogger()
        val receivedCookies = CopyOnWriteArrayList<PassCookie>()
        val receivedExtensions = CopyOnWriteArrayList<Pair<String, ByteArray>>()
        val zipContent = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x0A, 0x00, 0x11, 0x22)

        val receiver = DesktopPassReceiver(
            logger = logger,
            onCookiesReceived = { cookies -> receivedCookies.addAll(cookies) },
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
    fun `DesktopSessionCookieVault atomically saves loads merges and clears Spotify and YTM cookies`(
        @TempDir tempDir: File,
    ) {
        val paths = createTestPaths(tempDir)
        val logger = RecordingDesktopLogger()
        val vault = DesktopSessionCookieVault(paths, logger)

        assertTrue(vault.loadSpotifyCookies().isEmpty())
        assertTrue(vault.loadYtmCookies().isEmpty())

        vault.saveSpotifyCookies(
            listOf(
                PassCookie("sp_dc", "token-v1"),
                PassCookie("sp_key", "key-v1"),
                PassCookie("   ", "ignored-blank"),
            ),
        )
        vault.saveYtmCookies(listOf(PassCookie("SAPISID", "ytm-sapisid-12345"), PassCookie("SID", "ytm-sid")))

        val reloadedSpotify = DesktopSessionCookieVault(paths, logger).loadSpotifyCookies()
        assertEquals(listOf(PassCookie("sp_dc", "token-v1"), PassCookie("sp_key", "key-v1")), reloadedSpotify)
        assertEquals(listOf("SAPISID", "SID"), DesktopSessionCookieVault(paths, logger).loadYtmCookies().map { it.name })

        vault.clearSpotifyCookies()
        vault.clearYtmCookies()
        assertTrue(vault.loadSpotifyCookies().isEmpty())
        assertTrue(vault.loadYtmCookies().isEmpty())
    }

    @Test
    fun `no-account mode and reconnect persist NONE without requiring any browser`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = InMemorySettingsStore(DesktopSettings(accountMode = DesktopAccountMode.SPOTIFY))
        val manager = DesktopAuthSessionManager(
            paths = createTestPaths(tempDir),
            settingsStore = settings,
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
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
            assertEquals(DesktopAccountMode.NONE, manager.accountMode.value)
            assertEquals(DesktopAccountMode.NONE, settings.current().accountMode)
            assertFalse(manager.slimChromiumStatus.value.running)
            assertEquals(expected, manager.reconnect())
        } finally {
            manager.close()
            scope.cancel()
        }
    }

    @Test
    fun `QR Pass connects Spotify directly over HTTP with zero Chromium processes`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = InMemorySettingsStore()
        val logger = RecordingDesktopLogger()
        val receivedZip = CompletableDeferred<Pair<String, ByteArray>>()
        val zipBytes = "PK-test-extension".toByteArray(Charsets.UTF_8)
        val paths = createTestPaths(tempDir)
        val httpClient = createTestHttpClient()

        lateinit var lastSession: FakeDirectSpotifySession
        val connector = FakeDirectSessionConnector(
            spotifyFactory = { cookies ->
                FakeDirectSpotifySession(
                    scope = scope,
                    initialCookies = cookies,
                    connectedProfile = DesktopAuthState.Connected(
                        mode = DesktopAccountMode.SPOTIFY,
                        accountName = "Ada Lovelace",
                        accountHandle = "ada_music",
                        avatarUrl = "https://i.scdn.co/image/avatar",
                        isPremium = true,
                    ),
                ).also { lastSession = it }
            },
        )
        val manager = createTestSessionManager(
            paths = paths,
            settingsStore = settings,
            logger = logger,
            scope = scope,
            httpClient = httpClient,
            sessionConnector = connector,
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
                    cookies = listOf(PassCookie("sp_dc", "qr-sp-dc-token-123456")),
                    extensions = listOf(
                        PassExtension("ext.pass.demo", Base64.getEncoder().encodeToString(zipBytes)),
                    ),
                ),
            )

            val (extId, extPayload) = receivedZip.await()
            assertEquals("ext.pass.demo", extId)
            assertArrayEquals(zipBytes, extPayload)

            val deadline = System.currentTimeMillis() + 5_000L
            while (manager.state.value !is DesktopAuthState.Connected && System.currentTimeMillis() < deadline) {
                delay(20L)
            }
            val connected = manager.state.value as? DesktopAuthState.Connected
            assertNotNull(connected)
            assertEquals(DesktopAccountMode.SPOTIFY, connected?.mode)
            assertEquals("Ada Lovelace", connected?.accountName)
            assertTrue(connected?.isPremium == true)
            assertSame(lastSession.api, manager.spotifyApi.value)

            manager.signOut()
            assertEquals(DesktopAuthState.SignedOut, manager.state.value)
            assertNull(manager.spotifyApi.value)
            assertTrue(DesktopSessionCookieVault(paths, logger).loadSpotifyCookies().isEmpty())
        } finally {
            manager.close()
            scope.cancel()
        }
    }

    @Test
    fun `YouTube Music direct HTTP cookie import connects immediately and clears on signOut`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = InMemorySettingsStore()
        val logger = RecordingDesktopLogger()
        val paths = createTestPaths(tempDir)
        val httpClient = createTestHttpClient()
        val openedUrls = CopyOnWriteArrayList<String>()

        lateinit var lastYtm: FakeDirectYtmSession
        val connector = FakeDirectSessionConnector(
            ytmFactory = { cookies, onClear ->
                FakeDirectYtmSession(cookies, httpClient, scope, onClear).also { lastYtm = it }
            },
        )
        val manager = createTestSessionManager(
            paths = paths,
            settingsStore = settings,
            logger = logger,
            scope = scope,
            httpClient = httpClient,
            sessionConnector = connector,
            openedUrls = openedUrls,
        )
        try {
            val awaiting = manager.signInYouTubeMusic(interactive = true)
            assertTrue(awaiting is DesktopAuthState.AwaitingLogin)
            assertEquals(DesktopAccountMode.YTMUSIC, (awaiting as DesktopAuthState.AwaitingLogin).mode)
            assertEquals(1, openedUrls.size)
            assertTrue(openedUrls.first().contains("provider=ytmusic"))

            val connected = manager.importYouTubeMusicSessionCookies("SAPISID=ytm-sapisid-token-999; SID=abc")
            assertTrue(connected is DesktopAuthState.Connected)
            assertEquals(DesktopAccountMode.YTMUSIC, (connected as DesktopAuthState.Connected).mode)
            assertSame(lastYtm.account, manager.ytmAccount.value)
            assertEquals(DesktopAccountMode.YTMUSIC, settings.current().accountMode)

            manager.signOut()
            assertEquals(DesktopAuthState.SignedOut, manager.state.value)
            assertNull(manager.ytmAccount.value)
            assertTrue(DesktopSessionCookieVault(paths, logger).loadYtmCookies().isEmpty())
            assertTrue(lastYtm.clearedCount.get() >= 1)
        } finally {
            manager.close()
            scope.cancel()
        }
    }
}
