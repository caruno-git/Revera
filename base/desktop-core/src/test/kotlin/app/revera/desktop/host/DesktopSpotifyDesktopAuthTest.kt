/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.audio.DesktopLibrespotBackend
import app.revera.desktop.audio.DesktopLibrespotOAuthFlow
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.PcmAudioDecoder
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopPlatform
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class DesktopSpotifyDesktopAuthTest {

    private fun loopbackUrl(port: Int, path: String): String {
        val builder = HttpUrl.Builder()
            .scheme("http")
            .host(InetAddress.getLoopbackAddress().hostAddress)
            .port(port)
        path.trimStart('/').split('/').filter { it.isNotEmpty() }.forEach { builder.addPathSegment(it) }
        return builder.build().toString()
    }

    @Test
    fun interactivePkceFlowValidatesChallengePersistsTokensAndRejectsStateMismatch(@TempDir tmpDir: Path) = runBlocking {
        val tokenBodyCaptured = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            tokenBodyCaptured.set(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val body = """{"access_token":"desktop_at_1","refresh_token":"desktop_rt_1","expires_in":3600}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        val http = OkHttpClient()
        try {
            val port = server.address.port
            val storage = File(tmpDir.toFile(), "spotify-desktop-session.json")
            val nowMs = AtomicLong(1_700_000_000_000L)
            val auth = DesktopSpotifyDesktopAuth(
                httpClient = http,
                storageFile = storage,
                logger = RecordingDesktopLogger(),
                tokenUrl = loopbackUrl(port, "/api/token"),
                callbackPort = 0,
                clockMs = { nowMs.get() },
            )

            val capturedUrl = CompletableDeferred<String>()
            val flowJob = async(Dispatchers.IO) {
                auth.authorizeInteractive { url -> capturedUrl.complete(url) }
            }

            val authUrl = capturedUrl.await()
            assertTrue(authUrl.contains("client_id=${DesktopSpotifyDesktopAuth.SPOTIFY_DESKTOP_CLIENT_ID}"))
            assertTrue(authUrl.contains("code_challenge_method=S256"))
            val redirectUri = DesktopLibrespotOAuthFlow.extractQueryParam(authUrl, "redirect_uri").orEmpty()
            val state = DesktopLibrespotOAuthFlow.extractQueryParam(authUrl, "state").orEmpty()
            val challenge = DesktopLibrespotOAuthFlow.extractQueryParam(authUrl, "code_challenge").orEmpty()
            assertTrue(redirectUri.startsWith("http://127.0.0.1:"))
            assertTrue(redirectUri.endsWith("/login"))
            assertTrue(state.isNotBlank())
            assertTrue(challenge.isNotBlank())

            // Wrong state must be ignored, keeping the callback listener alive for the real callback.
            http.newCall(Request.Builder().url("$redirectUri?code=bad&state=wrong-state").get().build())
                .execute().use { assertEquals(200, it.code) }

            // Real callback with matching state completes PKCE exchange.
            http.newCall(Request.Builder().url("$redirectUri?code=auth_code_ok&state=$state").get().build())
                .execute().use { resp ->
                    assertEquals(200, resp.code)
                    assertTrue(resp.body.string().contains("Revera Connected"))
                }

            val tokens = flowJob.await()
            assertEquals("desktop_at_1", tokens.accessToken)
            assertEquals("desktop_rt_1", tokens.refreshToken)
            assertEquals(3600, tokens.expiresInSec)

            val formMap = tokenBodyCaptured.get().split('&').associate { pair ->
                val k = URLDecoder.decode(pair.substringBefore('='), StandardCharsets.UTF_8)
                val v = URLDecoder.decode(pair.substringAfter('=', ""), StandardCharsets.UTF_8)
                k to v
            }
            assertEquals(DesktopSpotifyDesktopAuth.SPOTIFY_DESKTOP_CLIENT_ID, formMap["client_id"])
            assertEquals("auth_code_ok", formMap["code"])
            val verifier = formMap["code_verifier"].orEmpty()
            val computedChallenge = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII)))
            assertEquals(challenge, computedChallenge)

            // Fresh instance after restart reuses cached access token without hitting /api/token.
            assertTrue(storage.isFile)
            assertTrue(File(tmpDir.toFile(), "spotify-desktop-session.json.bak").isFile)
            val afterRestart = DesktopSpotifyDesktopAuth(
                httpClient = http,
                storageFile = storage,
                logger = RecordingDesktopLogger(),
                tokenUrl = loopbackUrl(port, "/api/token"),
                callbackPort = 0,
                clockMs = { nowMs.get() + 300_000L },
            )
            val cached = afterRestart.getValidTokenSet()
            assertEquals("desktop_at_1", cached?.accessToken)
            assertEquals("desktop_rt_1", afterRestart.loadRefreshToken())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun transientErrorsPreserveRefreshTokenWhileInvalidGrantClearsAndConcurrentRefreshSerializes(@TempDir tmpDir: Path) = runBlocking {
        val mode = AtomicReference("503")
        val calls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            val n = calls.incrementAndGet()
            when (mode.get()) {
                "503" -> {
                    val b = """{"error":"temporarily_unavailable"}""".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(503, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                "ok" -> {
                    Thread.sleep(60)
                    val b = """{"access_token":"at_$n","refresh_token":"rt_rotated_$n","expires_in":3600}"""
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                else -> {
                    val b = """{"error":"invalid_grant"}""".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(400, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
            }
        }
        server.start()
        try {
            val port = server.address.port
            val storage = File(tmpDir.toFile(), "spotify-desktop-session.json")
            val auth = DesktopSpotifyDesktopAuth(
                httpClient = OkHttpClient(),
                storageFile = storage,
                logger = RecordingDesktopLogger(),
                tokenUrl = loopbackUrl(port, "/api/token"),
                callbackPort = 0,
            )
            auth.saveTokenSet(SpotifyDesktopTokenSet("", "rt_initial", 0))

            // Transient 503 preserves saved refresh token.
            assertThrows(SpotifyDesktopAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertEquals("rt_initial", auth.loadRefreshToken())

            // Concurrent force refreshes coalesce into a single rotated token request.
            mode.set("ok")
            calls.set(0)
            val results = (1..3).map {
                async(Dispatchers.IO) { auth.getValidTokenSet(forceRefresh = true) }
            }.awaitAll()
            assertEquals(1, calls.get())
            assertTrue(results.all { it?.accessToken == "at_1" && it.refreshToken == "rt_rotated_1" })

            // Explicit invalid_grant clears persisted session.
            mode.set("invalid_grant")
            assertThrows(SpotifyDesktopAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertNull(auth.loadRefreshToken())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun authSessionManagerSignInSpotifyDesktopConnectsHandsOffLibrespotAndReconnectsOnRestart(@TempDir tmpDir: Path) = runBlocking {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            val body = """{"access_token":"desk_access_99","refresh_token":"desk_refresh_99","expires_in":3600}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        val http = OkHttpClient()
        val paths = createTestPaths(tmpDir.toFile())
        val logger = RecordingDesktopLogger()
        val settingsStore = InMemorySettingsStore()
        val librespotTokens = CopyOnWriteArrayList<String>()
        val fakeBackend = object : DesktopLibrespotBackend {
            override val isAvailable = true
            override fun connectCached(cacheDir: String): String = """{"connected":false,"premium":false}"""
            override fun connectAccessToken(cacheDir: String, accessToken: String): String {
                librespotTokens += accessToken
                return """{"connected":true,"premium":true,"username":"komarov","hasSavedCredentials":true}"""
            }
            override fun status(cacheDir: String): String = """{"connected":false,"premium":false}"""
            override fun disconnect(cacheDir: String, clearSaved: Boolean) = Unit
            override fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder? = null
            override fun lastError(): String = ""
        }
        val librespotService = DesktopLibrespotService(
            paths = paths,
            httpClient = http,
            logger = logger,
            backend = fakeBackend,
        )
        val desktopTokensSeen = CopyOnWriteArrayList<String>()
        val connector = object : DesktopDirectSessionConnector {
            override suspend fun connectSpotify(
                cookies: List<PassCookie>,
                httpClient: OkHttpClient,
                parentScope: CoroutineScope,
                tvAuth: DesktopSpotifyTvAuth?,
                initialTvToken: SpotifyTvTokenSet?,
                desktopAuth: DesktopSpotifyDesktopAuth?,
                initialDesktopToken: SpotifyDesktopTokenSet?,
            ): DesktopSpotifySession {
                initialDesktopToken?.accessToken?.let { desktopTokensSeen += it }
                val delegate = FakeDirectSpotifySession(
                    scope = parentScope,
                    initialCookies = cookies,
                    connectedProfile = DesktopAuthState.Connected(
                        mode = DesktopAccountMode.SPOTIFY,
                        accountName = "Komarov",
                        accountHandle = "komarov",
                        isPremium = true,
                    ),
                )
                return object : DesktopSpotifySession by delegate {
                    override suspend fun isSignedIn(): Boolean = initialDesktopToken != null
                }
            }

            override suspend fun connectYouTubeMusic(
                cookies: List<PassCookie>,
                httpClient: OkHttpClient,
                parentScope: CoroutineScope,
                onClearPersisted: () -> Unit,
            ): DesktopYtmSession = error("unused")
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val desktopAuth = DesktopSpotifyDesktopAuth(
            httpClient = http,
            storageFile = File(paths.dataDir, "spotify-desktop-session.json"),
            logger = logger,
            tokenUrl = loopbackUrl(server.address.port, "/api/token"),
            callbackPort = 0,
        )
        val openedUrl = CompletableDeferred<String>()
        val manager = DesktopAuthSessionManager(
            paths = paths,
            settingsStore = settingsStore,
            logger = logger,
            scope = scope,
            httpClient = http,
            onPassExtension = { _, _ -> },
            sessionConnector = connector,
            passHostAddressProvider = { "127.0.0.1" },
            openBrowserUrl = { url -> openedUrl.complete(url); true },
            librespotService = librespotService,
            spotifyDesktopAuth = desktopAuth,
        )

        try {
            val signInJob = async { manager.signInSpotifyDesktop(freshLogin = true) }
            val url = openedUrl.await()
            val redirectUri = DesktopLibrespotOAuthFlow.extractQueryParam(url, "redirect_uri").orEmpty()
            val state = DesktopLibrespotOAuthFlow.extractQueryParam(url, "state").orEmpty()
            http.newCall(Request.Builder().url("$redirectUri?code=ok_code&state=$state").get().build())
                .execute().use { assertEquals(200, it.code) }

            val connected = signInJob.await() as? DesktopAuthState.Connected
            assertNotNull(connected)
            assertEquals("Komarov", connected?.accountName)
            assertEquals(listOf("desk_access_99"), desktopTokensSeen)
            delay(150)
            assertTrue(librespotTokens.contains("desk_access_99"))

            // Cold-start reconnect restores saved Spotify Desktop session without prompting browser again.
            val reconnected = manager.reconnect() as? DesktopAuthState.Connected
            assertNotNull(reconnected)
            assertEquals(DesktopAccountMode.SPOTIFY, reconnected?.mode)
            assertEquals(2, desktopTokensSeen.size)
        } finally {
            manager.close()
            librespotService.close()
            scope.cancel()
            server.stop(0)
        }
    }

    @Test
    fun widevineDiscoveryFindsOfficialSpotifyDesktopCdmDirectory(@TempDir tmpDir: Path) {
        val localAppData = tmpDir.resolve("LocalAppData").toFile()
        val cdmDir = File(localAppData, """Spotify\WidevineCdm\4.10.2891.0""")
        val binFile = File(cdmDir, "_platform_specific/win_x64/widevinecdm.dll")
        binFile.parentFile?.mkdirs()
        binFile.writeBytes(ByteArray(32) { 1 })
        File(cdmDir, "manifest.json").writeText("""{"version":"4.10.2891.0"}""", Charsets.UTF_8)

        val found = DesktopSlimWidevineArchive.findBestSystemWidevine(
            platform = DesktopPlatform.WINDOWS,
            arch = "amd64",
            env = { key -> if (key == "LOCALAPPDATA") localAppData.absolutePath else null },
            userHome = tmpDir.toFile().absolutePath,
        )
        assertNotNull(found)
        assertEquals("4.10.2891.0", found?.version)
    }
}
