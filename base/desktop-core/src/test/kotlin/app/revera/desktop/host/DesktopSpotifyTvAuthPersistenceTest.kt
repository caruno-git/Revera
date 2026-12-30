/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class DesktopSpotifyTvAuthPersistenceTest {

    private fun loopbackUrl(port: Int, path: String): String {
        val builder = HttpUrl.Builder()
            .scheme("http")
            .host(InetAddress.getLoopbackAddress().hostAddress)
            .port(port)
        path.trimStart('/').split('/').filter { it.isNotEmpty() }.forEach { builder.addPathSegment(it) }
        return builder.build().toString()
    }

    private fun createTvAuth(
        storage: File,
        port: Int,
        clockMs: () -> Long,
        logger: RecordingDesktopLogger = RecordingDesktopLogger(),
    ): DesktopSpotifyTvAuth = DesktopSpotifyTvAuth(
        httpClient = createTestHttpClient(),
        storageFile = storage,
        logger = logger,
        tokenUrl = loopbackUrl(port, "/api/token"),
        clockMs = clockMs,
    )

    @Test
    fun cachedAccessTokenReusedAcrossRestartsWithoutCallingTokenEndpoint(@TempDir tmpDir: Path) = runBlocking {
        val tokenCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            val call = tokenCalls.incrementAndGet()
            val body = """{"access_token":"at_$call","refresh_token":"rt_$call","expires_in":3600}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val storage = File(tmpDir.toFile(), "spotify-tv-session.json")
            val nowMs = AtomicLong(1_700_000_000_000L)

            val firstRun = createTvAuth(storage, port, { nowMs.get() })
            firstRun.saveTokenSet(
                SpotifyTvTokenSet("cached_access_initial", "rt_initial", 3_600),
            )

            // Simulate process restart/upgrade 10 minutes later: fresh DesktopSpotifyTvAuth instance.
            nowMs.addAndGet(600_000L)
            val afterRestart = createTvAuth(storage, port, { nowMs.get() })
            val reused = afterRestart.getValidTokenSet(forceRefresh = false)
            assertNotNull(reused)
            assertEquals("cached_access_initial", reused?.accessToken)
            assertEquals("rt_initial", reused?.refreshToken)
            assertEquals(3_000, reused?.expiresInSec)
            assertEquals(0, tokenCalls.get(), "Valid cached access token must not hit /api/token on restart")

            // Advance clock into the final 60s (< 120s minValidityMs) -> now refreshes once and persists.
            nowMs.set(1_700_000_000_000L + 3_540_000L)
            val refreshed = afterRestart.getValidTokenSet(forceRefresh = false)
            assertNotNull(refreshed)
            assertEquals("at_1", refreshed?.accessToken)
            assertEquals("rt_1", refreshed?.refreshToken)
            assertEquals(1, tokenCalls.get())
            assertEquals("rt_1", afterRestart.loadRefreshToken())

            // Another restart immediately reuses the newly persisted access token with 0 HTTP calls.
            val thirdRun = createTvAuth(storage, port, { nowMs.get() })
            val reusedAfterRefresh = thirdRun.getValidTokenSet(forceRefresh = false)
            assertEquals("at_1", reusedAfterRefresh?.accessToken)
            assertEquals(1, tokenCalls.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun concurrentForceRefreshesSerializeOnMutexAndShareSingleRotatedRefreshToken(@TempDir tmpDir: Path) = runBlocking {
        val currentServerRefresh = AtomicReference("rt_1")
        val refreshCalls = AtomicInteger(0)
        val staleTokenRejections = AtomicInteger(0)
        val firstCallHold = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            val req = ex.requestBody.readBytes().decodeToString()
            val expected = currentServerRefresh.get()
            if (!req.contains("refresh_token=$expected")) {
                staleTokenRejections.incrementAndGet()
                val err = """{"error":"invalid_grant","error_description":"Refresh token revoked"}"""
                    .toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(400, err.size.toLong())
                ex.responseBody.use { it.write(err) }
                return@createContext
            }
            val seq = refreshCalls.incrementAndGet()
            if (seq == 1) {
                firstCallHold.await(100, TimeUnit.MILLISECONDS)
            }
            val nextRefresh = "rt_${seq + 1}"
            currentServerRefresh.set(nextRefresh)
            val body = """{"access_token":"at_${seq + 1}","refresh_token":"$nextRefresh","expires_in":3600}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val storage = File(tmpDir.toFile(), "spotify-tv-session.json")
            val nowMs = 1_700_000_000_000L
            val authA = createTvAuth(storage, port, { nowMs })
            val authB = createTvAuth(storage, port, { nowMs })
            authA.saveRefreshToken("rt_1")

            val startGate = CompletableDeferred<Unit>()
            val readyCount = AtomicInteger(0)
            val results = (0 until 6).map { idx ->
                async(Dispatchers.IO) {
                    val owner = if (idx % 2 == 0) authA else authB
                    if (readyCount.incrementAndGet() == 6) startGate.complete(Unit)
                    startGate.await()
                    owner.getValidTokenSet(forceRefresh = true)
                }
            }.awaitAll()

            assertEquals(0, staleTokenRejections.get(), "No caller may ever send an already-rotated refresh token")
            assertEquals(1, refreshCalls.get(), "Concurrent forceRefresh calls must coalesce into one rotation")
            results.forEach { tok ->
                assertNotNull(tok)
                assertEquals("at_2", tok?.accessToken)
                assertEquals("rt_2", tok?.refreshToken)
            }
            assertEquals("rt_2", authA.loadRefreshToken())
            assertEquals("rt_2", authB.loadRefreshToken())

            // A stale caller passing old rt_1 receives the already-rotated valid token without hitting server.
            val staleRecovered = authA.refreshAccessToken("rt_1")
            assertEquals("at_2", staleRecovered.accessToken)
            assertEquals("rt_2", staleRecovered.refreshToken)
            assertEquals(1, refreshCalls.get())

            // A subsequent sequential forceRefresh rotates cleanly from rt_2 -> rt_3.
            val next = authB.getValidTokenSet(forceRefresh = true)
            assertEquals("at_3", next?.accessToken)
            assertEquals("rt_3", next?.refreshToken)
            assertEquals("rt_3", authA.loadRefreshToken())
            assertEquals(0, staleTokenRejections.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun transientErrorsPreserveSessionWhileMatchingInvalidGrantClearsIt(@TempDir tmpDir: Path) = runBlocking {
        val nextResponse = AtomicReference(500 to """{"error":"server_error"}""")
        val onServerReceive = AtomicReference<(() -> Unit)?>(null)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            onServerReceive.getAndSet(null)?.invoke()
            val (code, body) = nextResponse.get()
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val storage = File(tmpDir.toFile(), "spotify-tv-session.json")
            val auth = createTvAuth(storage, port, { 1_700_000_000_000L })
            auth.saveRefreshToken("rt_stable")

            // HTTP 500 preserves spotify-tv-session.json.
            nextResponse.set(500 to """{"error":"server_error"}""")
            val err500 = assertThrows(SpotifyTvAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertEquals(500, err500.httpCode)
            assertFalse(err500.isInvalidGrant)
            assertTrue(storage.isFile)
            assertEquals("rt_stable", auth.loadRefreshToken())

            // HTTP 429 preserves spotify-tv-session.json.
            nextResponse.set(429 to """{"error":"rate_limit"}""")
            val err429 = assertThrows(SpotifyTvAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertEquals(429, err429.httpCode)
            assertFalse(err429.isInvalidGrant)
            assertEquals("rt_stable", auth.loadRefreshToken())

            // Generic HTTP 400 without invalid_grant / invalid_token preserves spotify-tv-session.json.
            nextResponse.set(400 to """{"error":"temporarily_unavailable"}""")
            val err400Generic = assertThrows(SpotifyTvAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertEquals(400, err400Generic.httpCode)
            assertFalse(err400Generic.isInvalidGrant)
            assertEquals("rt_stable", auth.loadRefreshToken())

            // Non-JSON HTTP 400 also preserves spotify-tv-session.json.
            nextResponse.set(400 to "<html>Bad Request</html>")
            assertThrows(SpotifyTvAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertEquals("rt_stable", auth.loadRefreshToken())

            // Explicit invalid_grant when disk already moved to a newer token does NOT wipe the newer token.
            nextResponse.set(400 to """{"error":"invalid_grant","error_description":"Stale token"}""")
            onServerReceive.set {
                auth.saveRefreshToken("rt_rotated_concurrently")
            }
            val errMismatched = assertThrows(SpotifyTvAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertTrue(errMismatched.isInvalidGrant)
            assertTrue(storage.isFile)
            assertEquals("rt_rotated_concurrently", auth.loadRefreshToken())

            // Explicit invalid_grant on matching persisted token clears spotify-tv-session.json.
            nextResponse.set(400 to """{"error":"invalid_grant","error_description":"Refresh token revoked"}""")
            val errRevoked = assertThrows(SpotifyTvAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertTrue(errRevoked.isInvalidGrant)
            assertEquals("invalid_grant", errRevoked.oauthError)
            assertFalse(storage.exists())
            assertNull(auth.loadRefreshToken())

            // Explicit HTTP 401 invalid_token clears matching persisted token.
            auth.saveRefreshToken("rt_revoked_401")
            nextResponse.set(401 to """{"error":"invalid_token"}""")
            val err401 = assertThrows(SpotifyTvAuthException::class.java) {
                runBlocking { auth.getValidTokenSet(forceRefresh = true) }
            }
            assertTrue(err401.isInvalidGrant)
            assertNull(auth.loadRefreshToken())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun legacyV1SessionJsonLoadsSeamlesslyAndUpgradesWithCachedAccessToken(@TempDir tmpDir: Path) = runBlocking {
        val tokenCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            tokenCalls.incrementAndGet()
            val body = """{"access_token":"migrated_access","refresh_token":"legacy_rt_2","expires_in":3600}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val storage = File(tmpDir.toFile(), "spotify-tv-session.json")
            storage.writeText("""{"version":1,"refreshToken":"legacy_rt_1","savedAtMs":1700000000000}""")

            val nowMs = 1_700_000_100_000L
            val auth = createTvAuth(storage, port, { nowMs })
            assertEquals("legacy_rt_1", auth.loadRefreshToken())

            val tokens = auth.getValidTokenSet(forceRefresh = false)
            assertNotNull(tokens)
            assertEquals("migrated_access", tokens?.accessToken)
            assertEquals("legacy_rt_2", tokens?.refreshToken)
            assertEquals(1, tokenCalls.get())

            // Verify second instance reuses the persisted accessToken without calling /api/token again.
            val reloaded = createTvAuth(storage, port, { nowMs + 10_000L })
            val cached = reloaded.getValidTokenSet(forceRefresh = false)
            assertEquals("migrated_access", cached?.accessToken)
            assertEquals(1, tokenCalls.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun slimChromiumLauncherPassesNullRefreshTokenAndServesHostTokenRequests(@TempDir tmpDir: Path) = runBlocking {
        val tokenCalls = AtomicInteger(0)
        val nextCode = AtomicInteger(200)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            val call = tokenCalls.incrementAndGet()
            val code = nextCode.get()
            val body = if (code == 200) {
                """{"access_token":"refreshed_at_$call","refresh_token":"rt_$call","expires_in":3600}"""
            } else {
                """{"error":"server_error"}"""
            }.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(code, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val paths = createTestPaths(tmpDir.toFile())
            val logger = RecordingDesktopLogger()
            val nowMs = AtomicLong(1_700_000_000_000L)
            val tvAuth = createTvAuth(
                storage = File(paths.dataDir, DesktopSpotifyTvAuth.TV_SESSION_FILE_NAME),
                port = port,
                clockMs = { nowMs.get() },
                logger = logger,
            )
            tvAuth.saveTokenSet(SpotifyTvTokenSet("cached_at", "rt_owner", 3_600))

            val launcher = DesktopSlimChromiumLauncher(
                paths = paths,
                httpClient = createTestHttpClient(),
                logger = logger,
                debugMonitor = null,
                browserFinder = { null },
                runtimeProvisioner = null,
                childLifecycleBinder = { true },
                tvAuth = tvAuth,
                directTokenProvider = SpotifyDirectTokenProvider(createTestHttpClient(), null, logger),
                clockMs = { nowMs.get() },
            )

            val handoffs = CopyOnWriteArrayList<Triple<String, Int, String?>>()
            val authResult = launcher.tryAuthenticateTvPlayer(
                cookies = emptyList(),
                loginWithTokens = { access, expiresIn, refresh ->
                    handoffs += Triple(access, expiresIn, refresh)
                    "token_provider"
                },
            )
            assertEquals(TvAuthAttemptResult.Authenticated, authResult)
            assertEquals(1, handoffs.size)
            assertEquals("cached_at", handoffs.single().first)
            assertNull(handoffs.single().third, "Slim Chromium must never receive refresh_token directly")
            assertEquals(0, tokenCalls.get())

            val (cachedTok, _) = launcher.provideFreshAccessToken(emptyList(), forceRefresh = false)
            assertEquals("cached_at", cachedTok)
            assertEquals(0, tokenCalls.get())

            val (forcedTok, _) = launcher.provideFreshAccessToken(emptyList(), forceRefresh = true)
            assertEquals("refreshed_at_1", forcedTok)
            assertEquals(1, tokenCalls.get())

            // Transient 503 with expired access token reports TransientFailure, NOT PairingRequired.
            nowMs.addAndGet(4_000_000L)
            nextCode.set(503)
            val transient = launcher.tryAuthenticateTvPlayer(
                cookies = emptyList(),
                loginWithTokens = { _, _, _ -> "token_provider" },
            )
            assertTrue(transient is TvAuthAttemptResult.TransientFailure)
            assertEquals("rt_1", tvAuth.loadRefreshToken())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun providerFlowsPreserveCredentialsOnTransientFailureAndFallbackFromSpDcToTv(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val paths = createTestPaths(tmpDir.toFile())
        val logger = RecordingDesktopLogger()
        val settings = InMemorySettingsStore()
        val cookieVault = DesktopSessionCookieVault(paths, logger)
        val spDcCookies = listOf(PassCookie("sp_dc", "saved-sp-dc-token-123456"))
        cookieVault.saveSpotifyCookies(spDcCookies)

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/token") { ex ->
            val bytes = """{"error":"server_error"}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(503, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val tvAuth = createTvAuth(
                storage = File(paths.dataDir, DesktopSpotifyTvAuth.TV_SESSION_FILE_NAME),
                port = port,
                clockMs = { 1_700_000_000_000L },
                logger = logger,
            )
            val loginServer = DesktopBrowserLoginServer(logger) { _, _ -> }
            val listenSync = DesktopListenSyncBridge(scope, logger)

            // Case 1: sp_dc fails transiently (DNS) while cached TV token is valid -> falls back to TV.
            tvAuth.saveTokenSet(SpotifyTvTokenSet("tv_cached_valid", "tv_rt_keep", 3_600))
            val receivedInitialTvTokens = CopyOnWriteArrayList<SpotifyTvTokenSet?>()
            val fallbackConnector = stubSpotifyConnector(
                scope = scope,
                accountName = "TV Fallback User",
                isPremium = false,
            ) { cookies, initialTvToken ->
                receivedInitialTvTokens += initialTvToken
                if (cookies.any { it.name == "sp_dc" }) throw UnknownHostException("open.spotify.com")
                initialTvToken?.accessToken == "tv_cached_valid"
            }
            val flows = buildProviderFlows(
                settings = settings,
                logger = logger,
                scope = scope,
                connector = fallbackConnector,
                cookieVault = cookieVault,
                tvAuth = tvAuth,
                loginServer = loginServer,
                listenSync = listenSync,
            )

            val fallbackState = flows.connectAndProbeSpotify(
                cookies = spDcCookies,
                interactive = false,
                onSessionCreated = {},
                onCompleteConnected = { it.fetchConnectedProfile() },
                onExpiredTeardown = {},
                onState = {},
            )
            assertTrue(fallbackState is DesktopAuthState.Connected)
            assertEquals("TV Fallback User", (fallbackState as DesktopAuthState.Connected).accountName)
            assertEquals("tv_cached_valid", receivedInitialTvTokens.last()?.accessToken)
            assertEquals(1, cookieVault.loadSpotifyCookies().size, "sp_dc cookies must remain preserved")

            // Case 2: TV-only cold start hits HTTP 503 -> retries once, returns recoverable Error, keeps credentials.
            tvAuth.saveRefreshToken("tv_rt_transient_only")
            val publishedStates = CopyOnWriteArrayList<DesktopAuthState>()
            val transientState = flows.connectAndProbeSpotify(
                cookies = emptyList(),
                interactive = false,
                onSessionCreated = {},
                onCompleteConnected = { it.fetchConnectedProfile() },
                onExpiredTeardown = {},
                onState = { publishedStates += it },
            )
            assertTrue(transientState is DesktopAuthState.Error)
            assertTrue((transientState as DesktopAuthState.Error).recoverable)
            assertEquals("tv_rt_transient_only", tvAuth.loadRefreshToken())
            assertEquals(1, cookieVault.loadSpotifyCookies().size)
            assertTrue(publishedStates.last() is DesktopAuthState.Error)

            // Case 3: sp_dc-only cold start hits DNS failure once, then succeeds on automatic retry.
            tvAuth.clearRefreshToken()
            val probeAttemptCount = AtomicInteger(0)
            val retryConnector = stubSpotifyConnector(
                scope = scope,
                accountName = "Retry Recovered User",
                isPremium = true,
            ) { _, _ ->
                if (probeAttemptCount.incrementAndGet() == 1) throw UnknownHostException("open.spotify.com")
                true
            }
            val retryFlows = buildProviderFlows(
                settings = settings,
                logger = logger,
                scope = scope,
                connector = retryConnector,
                cookieVault = cookieVault,
                tvAuth = tvAuth,
                loginServer = loginServer,
                listenSync = listenSync,
            )
            val retriedState = retryFlows.connectAndProbeSpotify(
                cookies = spDcCookies,
                interactive = false,
                onSessionCreated = {},
                onCompleteConnected = { it.fetchConnectedProfile() },
                onExpiredTeardown = {},
                onState = {},
            )
            assertTrue(retriedState is DesktopAuthState.Connected)
            assertEquals("Retry Recovered User", (retriedState as DesktopAuthState.Connected).accountName)
            assertEquals(2, probeAttemptCount.get())

            loginServer.close()
            listenSync.close()
        } finally {
            server.stop(0)
            scope.cancel()
        }
    }

    private fun stubSpotifyConnector(
        scope: CoroutineScope,
        accountName: String,
        isPremium: Boolean,
        probeSignedIn: (List<PassCookie>, SpotifyTvTokenSet?) -> Boolean,
    ): DesktopDirectSessionConnector = object : DesktopDirectSessionConnector {
        override suspend fun connectSpotify(
            cookies: List<PassCookie>,
            httpClient: OkHttpClient,
            parentScope: CoroutineScope,
            tvAuth: DesktopSpotifyTvAuth?,
            initialTvToken: SpotifyTvTokenSet?,
            desktopAuth: DesktopSpotifyDesktopAuth?,
            initialDesktopToken: SpotifyDesktopTokenSet?,
        ): DesktopSpotifySession {
            val delegate = FakeDirectSpotifySession(
                scope = scope,
                initialCookies = cookies,
                connectedProfile = DesktopAuthState.Connected(
                    mode = DesktopAccountMode.SPOTIFY,
                    accountName = accountName,
                    accountHandle = "test_user",
                    isPremium = isPremium,
                ),
            )
            return object : DesktopSpotifySession by delegate {
                override suspend fun isSignedIn(): Boolean = probeSignedIn(cookies, initialTvToken)
            }
        }

        override suspend fun connectYouTubeMusic(
            cookies: List<PassCookie>,
            httpClient: OkHttpClient,
            parentScope: CoroutineScope,
            onClearPersisted: () -> Unit,
        ): DesktopYtmSession = throw IllegalStateException("Unexpected YTM call")
    }

    private fun buildProviderFlows(
        settings: InMemorySettingsStore,
        logger: RecordingDesktopLogger,
        scope: CoroutineScope,
        connector: DesktopDirectSessionConnector,
        cookieVault: DesktopSessionCookieVault,
        tvAuth: DesktopSpotifyTvAuth,
        loginServer: DesktopBrowserLoginServer,
        listenSync: DesktopListenSyncBridge,
    ): DesktopAuthProviderFlows = DesktopAuthProviderFlows(
        settingsStore = settings,
        logger = logger,
        sessionScope = scope,
        httpClient = createTestHttpClient(),
        sessionConnector = connector,
        openBrowserUrl = { true },
        cookieVault = cookieVault,
        spotifyTvAuth = tvAuth,
        browserLoginServer = loginServer,
        listenSyncBridge = listenSync,
        librespotService = null,
        slimChromiumHost = null,
        transientRetryDelayMs = 0L,
    )
}
