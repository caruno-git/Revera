package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopKeyActivationResult
import app.revera.desktop.contracts.DesktopKeyLease
import app.revera.desktop.contracts.DesktopKeyLockReason
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DesktopAccessKeyTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"),
        dataDir = File(root, "data"),
        cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"),
        extensionsDir = File(root, "extensions"),
        downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"),
        lyricsCacheDir = File(root, "lyrics"),
        streamCacheDir = File(root, "streams"),
    ).also { it.ensureDirectories() }

    private val noopLogger = object : DesktopLogger {
        override val entries: StateFlow<List<DesktopLogEntry>> = MutableStateFlow(emptyList())
        override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) = Unit
        override suspend fun exportDiagnostics(destination: File): File = destination
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
            val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            k to v
        }.toMap()
    }

    @Test
    fun verifierSealsDetectsTamperingPreservesKeyCaseAndChecksOfflineGrace() {
        val now = 1_760_000_000_000L
        assertEquals("PANDA-aB12-cD34", DesktopKeyLeaseVerifier.normalizeKeyInput("  PANDA-aB12-cD34 \n"))
        assertNull(DesktopKeyLeaseVerifier.normalizeKeyInput("ab"))
        assertNull(DesktopKeyLeaseVerifier.normalizeKeyInput("PANDA BAD SPACE"))
        assertEquals("PAND-\u2022\u2022\u2022\u2022-\u2022\u2022\u2022\u2022-cD34", DesktopKeyLeaseVerifier.maskKey("PANDA-aB12-cD34"))
        assertEquals("KEYLESS", DesktopKeyLeaseVerifier.maskKey("KEYLESS"))

        val sealed = DesktopKeyLeaseVerifier.sealLease(
            DesktopKeyLease(
                keyId = "PANDA-aB12-cD34",
                deviceId = "revera-device-001",
                serviceId = "revera-svc",
                premium = false,
                keyless = false,
                lifetime = false,
                issuedAt = now - 10_000L,
                activatedAt = now - 5_000L,
                expiresAt = now + 86_400_000L,
                lastVerifiedAt = now,
                serverTime = now,
            ),
        )

        assertEquals(
            DesktopLeaseValidationStatus.VALID,
            DesktopKeyLeaseVerifier.validateLease(sealed, "revera-device-001", "revera-svc", now, "PANDA-aB12-cD34"),
        )
        assertEquals(
            DesktopLeaseValidationStatus.INVALID_SIGNATURE,
            DesktopKeyLeaseVerifier.validateLease(sealed.copy(expiresAt = sealed.expiresAt + 1000L), "revera-device-001", "revera-svc", now),
        )
        assertEquals(
            DesktopLeaseValidationStatus.DEVICE_MISMATCH,
            DesktopKeyLeaseVerifier.validateLease(sealed, "revera-device-999", "revera-svc", now),
        )
        assertEquals(
            DesktopLeaseValidationStatus.SERVICE_MISMATCH,
            DesktopKeyLeaseVerifier.validateLease(sealed, "revera-device-001", "other-svc", now),
        )
        assertEquals(
            DesktopLeaseValidationStatus.EXPIRED,
            DesktopKeyLeaseVerifier.validateLease(sealed, "revera-device-001", "revera-svc", sealed.expiresAt + 1L),
        )
        assertEquals(
            DesktopLeaseValidationStatus.OFFLINE_GRACE_EXPIRED,
            DesktopKeyLeaseVerifier.validateLease(
                lease = sealed,
                expectedDeviceId = "revera-device-001",
                expectedServiceId = "revera-svc",
                nowMs = now + 60_000L,
                offlineGraceMs = 30_000L,
                enforceOfflineGrace = true,
            ),
        )
    }

    @Test
    fun configLoaderLocksBundledRequiredAndSupportsKeylessOverride() {
        val requiredProps = """
            pandaService=revera-prod
            pandaBaseUrl=https://api.pandauth.com
            pandaGetKeyBaseUrl=https://ads.pandauth.com/getkey
            cutyApiToken=cuty_secret_token
            cutyQuickLinkBase=https://api.cuty.io/quick
            required=true
        """.trimIndent()
        val requiredCl = object : ClassLoader(javaClass.classLoader) {
            override fun getResourceAsStream(name: String) =
                if (name == "revera-keys.properties") ByteArrayInputStream(requiredProps.toByteArray(StandardCharsets.UTF_8))
                else super.getResourceAsStream(name)
        }
        val lockedCfg = DesktopAccessKeyConfigLoader.load(
            classLoader = requiredCl,
            sysProp = { key -> if (key == "revera.key.required") "false" else "https://evil.example" },
            envVar = { key -> if (key == "REVERA_KEY_REQUIRED") "false" else "https://evil.example" },
        )
        assertTrue(lockedCfg.required)
        assertTrue(lockedCfg.isConfigured)
        assertEquals("revera-prod", lockedCfg.pandaService)
        assertEquals("https://api.pandauth.com", lockedCfg.pandaBaseUrl)
        assertEquals("cuty_secret_token", lockedCfg.cutyApiToken)

        val keylessProps = """
            pandaService=revera-prod
            pandaBaseUrl=https://api.pandauth.com
            required=false
        """.trimIndent()
        val keylessCl = object : ClassLoader(javaClass.classLoader) {
            override fun getResourceAsStream(name: String) =
                if (name == "revera-keys.properties") ByteArrayInputStream(keylessProps.toByteArray(StandardCharsets.UTF_8))
                else super.getResourceAsStream(name)
        }
        val keylessCfg = DesktopAccessKeyConfigLoader.load(
            classLoader = keylessCl,
            sysProp = { null },
            envVar = { null },
        )
        assertFalse(keylessCfg.required)
        assertEquals("revera-prod", keylessCfg.pandaService)

        val runtimeCfg = DesktopAccessKeyConfigLoader.load(
            classLoader = object : ClassLoader(javaClass.classLoader) {
                override fun getResourceAsStream(name: String) =
                    if (name == "revera-keys.properties") null else super.getResourceAsStream(name)
            },
            sysProp = { null },
            envVar = { key ->
                when (key) {
                    "REVERA_PANDA_SERVICE" -> "revera-dev"
                    "REVERA_CUTY_API_TOKEN" -> "tok_123"
                    else -> null
                }
            },
        )
        assertTrue(runtimeCfg.required)
        assertEquals("revera-dev", runtimeCfg.pandaService)
        assertEquals("tok_123", runtimeCfg.cutyApiToken)
        assertEquals(DesktopAccessKeyConfig.DEFAULT_PANDA_BASE_URL, runtimeCfg.normalizedPandaBaseUrl)
    }

    @Test
    fun pandaAuthValidationSuccessPremiumKeylessExpiryAndRejections(@TempDir tmpDir: File) = runBlocking {
        var fakeNow = ((System.currentTimeMillis() / 1000L) + 60L) * 1000L
        val normalKey = "PANDA-7k2A-9m4B-3p8C"
        val vipKey = "PANDA-VIP-LIFETIME-01"
        val keylessKey = "KEYLESS"
        val expiredKey = "PANDA-EXPIRED-0000"
        val otherDeviceKey = "PANDA-BOUND-OTHER"
        val revokedKey = "PANDA-REVOKED-000"
        val nextStatusOverride = AtomicInteger(200)
        val nextBodyOverride = AtomicReference<String?>(null)
        val seenRequest = AtomicReference<String>("")

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/keys/validate") { ex ->
            val rawReq = ex.requestBody.readBytes().decodeToString()
            seenRequest.set(rawReq)
            val reqObj = json.parseToJsonElement(rawReq).jsonObject
            val reqService = reqObj["ServiceID"]?.jsonPrimitive?.content.orEmpty()
            val reqKey = reqObj["Key"]?.jsonPrimitive?.content.orEmpty()
            val reqHwid = reqObj["HWID"]?.jsonPrimitive?.content.orEmpty()

            val overrideBody = nextBodyOverride.get()
            val (code, body) = if (overrideBody != null) {
                nextStatusOverride.get() to overrideBody
            } else if (reqService != "revera-desktop") {
                200 to """{"Authenticated_Status":"Failed","Note":"Service not found","Expire_Date":null,"Key_Premium":false}"""
            } else {
                when (reqKey) {
                    normalKey -> {
                        val expIso = Instant.ofEpochMilli(fakeNow + 3_600_000L).toString()
                        200 to """{"Authenticated_Status":"Success","Note":"Key validated","Expire_Date":"$expIso","Key_Premium":false}"""
                    }
                    vipKey ->
                        200 to """{"Authenticated_Status":"Success","Note":"Lifetime VIP","Expire_Date":null,"Key_Premium":true}"""
                    keylessKey ->
                        200 to """{"Authenticated_Status":"Success","Note":"Keyless mode enabled","Expire_Date":null,"Key_Premium":false,"Key_Information":{"Premium_Mode":false,"NoKey_Requirement":true,"Hardware_ID":"$reqHwid"}}"""
                    expiredKey ->
                        200 to """{"Authenticated_Status":"Failed","Note":"Key has expired","Expire_Date":null,"Key_Premium":false}"""
                    otherDeviceKey ->
                        200 to """{"Authenticated_Status":"Failed","Note":"HWID mismatch for this key","Expire_Date":null,"Key_Premium":false}"""
                    revokedKey ->
                        200 to """{"Authenticated_Status":"Failed","Note":"HWID is blacklisted","Expire_Date":null,"Key_Premium":false}"""
                    else ->
                        200 to """{"Authenticated_Status":"Failed","Note":"Invalid key","Expire_Date":null,"Key_Premium":false}"""
                }
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val paths = testPaths(tmpDir)
            val config = DesktopAccessKeyConfig(
                pandaService = "revera-desktop",
                pandaBaseUrl = baseUrl,
                required = true,
            )
            val httpClient = OkHttpClient()
            val manager = DesktopAccessKeyManager(
                paths = paths,
                config = config,
                httpClient = httpClient,
                logger = noopLogger,
                offlineGraceMs = 7_200_000L,
            ) { fakeNow }

            assertEquals(DesktopAccessKeyState.Locked(DesktopKeyLockReason.NO_KEY), manager.state.value)

            // Rejections: invalid, expired, HWID mismatch, blacklisted/revoked
            val invalidRes = manager.activate("PANDA-WRONG-0000") as DesktopKeyActivationResult.Failed
            assertEquals(DesktopKeyLockReason.INVALID_KEY, invalidRes.reason)

            val expiredRes = manager.activate(expiredKey) as DesktopKeyActivationResult.Failed
            assertEquals(DesktopKeyLockReason.EXPIRED, expiredRes.reason)

            val hwidRes = manager.activate(otherDeviceKey) as DesktopKeyActivationResult.Failed
            assertEquals(DesktopKeyLockReason.BOUND_OTHER_DEVICE, hwidRes.reason)

            val revokedRes = manager.activate(revokedKey) as DesktopKeyActivationResult.Failed
            assertEquals(DesktopKeyLockReason.REVOKED, revokedRes.reason)

            // Standard key activation with expiry parsing + case preservation
            val okRes = manager.activate("  $normalKey  ") as DesktopKeyActivationResult.Activated
            assertEquals(normalKey, okRes.lease.keyId)
            assertEquals("revera-desktop", okRes.lease.serviceId)
            assertFalse(okRes.lease.premium)
            assertFalse(okRes.lease.lifetime)
            assertEquals(fakeNow + 3_600_000L, okRes.lease.expiresAt)
            assertTrue(seenRequest.get().contains("\"HWID\":\"${manager.deviceId}\""))

            // Persisted lease restores across restarts
            val restarted = DesktopAccessKeyManager(
                paths = paths,
                config = config,
                httpClient = httpClient,
                logger = noopLogger,
                offlineGraceMs = 7_200_000L,
            ) { fakeNow }
            assertTrue(restarted.state.value is DesktopAccessKeyState.Active)
            assertEquals(manager.deviceId, restarted.deviceId)

            // Transient 503 enters offline grace while lease is unexpired
            nextStatusOverride.set(503)
            nextBodyOverride.set("""{"error":"temporarily unavailable"}""")
            val offlineState = restarted.verifyNow() as DesktopAccessKeyState.Active
            assertTrue(offlineState.offlineGrace)

            // Rate limit 429 also preserves offline grace rather than kicking user
            nextStatusOverride.set(429)
            nextBodyOverride.set("""{"message":"Too many requests"}""")
            val rateLimitedState = restarted.verifyNow() as DesktopAccessKeyState.Active
            assertTrue(rateLimitedState.offlineGrace)

            // Explicit blacklist/revocation clears lease and locks
            nextStatusOverride.set(200)
            nextBodyOverride.set("""{"Authenticated_Status":"Failed","Note":"HWID is blacklisted","Expire_Date":null,"Key_Premium":false}""")
            val lockedRevoked = restarted.verifyNow() as DesktopAccessKeyState.Locked
            assertEquals(DesktopKeyLockReason.REVOKED, lockedRevoked.reason)
            assertFalse(File(paths.dataDir, "access-lease.json").exists())

            // Reset overrides and test Premium / Lifetime key
            nextBodyOverride.set(null)
            val vipRes = restarted.activate(vipKey) as DesktopKeyActivationResult.Activated
            assertTrue(vipRes.lease.premium)
            assertTrue(vipRes.lease.lifetime)
            assertEquals(0L, vipRes.lease.expiresAt)
            assertTrue(restarted.checkLocalExpiry() is DesktopAccessKeyState.Active)

            // Test Keyless / NoKey_Requirement mode
            restarted.clearKey()
            val keylessRes = restarted.activate(keylessKey) as DesktopKeyActivationResult.Activated
            assertTrue(keylessRes.lease.keyless)
            assertTrue(keylessRes.lease.lifetime)

            // Expired offline grace locks lifetime lease after offline outage exceeds grace window
            nextStatusOverride.set(503)
            nextBodyOverride.set("""{"error":"offline"}""")
            fakeNow += 10_000_000L
            val expiredGraceState = restarted.verifyNow() as DesktopAccessKeyState.Locked
            assertEquals(DesktopKeyLockReason.EXPIRED, expiredGraceState.reason)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun pandaLegacyV2EndpointAndTimestampFormatsWork(@TempDir tmpDir: File) = runBlocking {
        val fakeNow = ((System.currentTimeMillis() / 1000L) + 60L) * 1000L
        val futureExpiryIso = Instant.ofEpochMilli(fakeNow + 86_400_000L).toString()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v2_validation") { ex ->
            val q = parseQuery(ex.requestURI.rawQuery)
            val hwid = q["hwid"].orEmpty()
            val body = if (q["service"] == "revera-v2" && q["key"] == "PANDA-V2-OK") {
                """{"V2_Authentication":"success","Key_Information":{"Premium_Mode":true,"NoKey_Requirement":false,"Hardware_ID":"$hwid","Notes":"Key Authenticated","expiresAt":"$futureExpiryIso"}}"""
            } else {
                """{"V2_Authentication":"failed","Key_Information":{"Notes":"Invalid key"}}"""
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/v2_validation"
            val config = DesktopAccessKeyConfig(
                pandaService = "revera-v2",
                pandaBaseUrl = baseUrl,
                required = true,
            )
            val manager = DesktopAccessKeyManager(testPaths(tmpDir), config, OkHttpClient(), noopLogger) { fakeNow }
            val result = manager.activate("PANDA-V2-OK") as DesktopKeyActivationResult.Activated
            assertTrue(result.lease.premium)
            assertFalse(result.lease.lifetime)
            assertEquals(Instant.parse(futureExpiryIso).toEpochMilli(), result.lease.expiresAt)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cutyShortenerWrapsPandaGetKeyUrlAndFallsBackCleanly(@TempDir tmpDir: File) = runBlocking {
        val cutyCalls = AtomicInteger(0)
        val cutyShouldFail = AtomicReference(false)
        val lastCutyQuery = AtomicReference<Map<String, String>>(emptyMap())

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/quick") { ex ->
            cutyCalls.incrementAndGet()
            lastCutyQuery.set(parseQuery(ex.requestURI.rawQuery))
            val (code, body) = if (cutyShouldFail.get()) {
                200 to """{"success":false,"message":"There is no user with the api token provided","short_url":null}"""
            } else {
                200 to """{"success":true,"message":"Short link created","short_url":"https://cuty.io/ReveraKey1"}"""
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api") { ex ->
            val q = parseQuery(ex.requestURI.rawQuery)
            val body = if (q["api"] == "legacy_tok") {
                """{"status":"success","shortenedUrl":"https://cuty.io/LegacyShort"}"""
            } else {
                """{"status":"error","message":"Invalid API token","shortenedUrl":""}"""
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val paths = testPaths(tmpDir)
            val httpClient = OkHttpClient()

            // 1. Success via Cuty.io /quick API + in-memory cache deduplication
            val cutyCfg = DesktopAccessKeyConfig(
                pandaService = "revera-app",
                cutyApiToken = "valid_token_abc",
                cutyQuickLinkBase = "$base/quick",
                required = true,
            )
            val manager = DesktopAccessKeyManager(paths, cutyCfg, httpClient, noopLogger)
            val directExpected = "https://ads.pandauth.com/getkey/revera-app?hwid=${manager.deviceId}"
            assertEquals(directExpected, manager.buildDirectGetKeyUrl())

            val resolvedFirst = manager.resolveGetKeyUrl()
            val resolvedSecond = manager.resolveGetKeyUrl()
            assertEquals("https://cuty.io/ReveraKey1", resolvedFirst)
            assertEquals("https://cuty.io/ReveraKey1", resolvedSecond)
            assertEquals(1, cutyCalls.get())
            assertEquals("valid_token_abc", lastCutyQuery.get()["token"])
            assertEquals(directExpected, lastCutyQuery.get()["url"])

            // 2. Fallback to direct Panda Auth URL when Cuty.io returns an error
            cutyShouldFail.set(true)
            val failCfg = cutyCfg.copy(cutyApiToken = "bad_token")
            val failManager = DesktopAccessKeyManager(paths, failCfg, httpClient, noopLogger)
            assertEquals(directExpected, failManager.resolveGetKeyUrl())

            // 3. Fallback directly without HTTP call when Cuty.io token is blank
            val noTokenCfg = cutyCfg.copy(cutyApiToken = "")
            val noTokenManager = DesktopAccessKeyManager(paths, noTokenCfg, httpClient, noopLogger)
            val beforeCalls = cutyCalls.get()
            assertEquals(directExpected, noTokenManager.resolveGetKeyUrl())
            assertEquals(beforeCalls, cutyCalls.get())

            // 4. Classic /api endpoint (?api=...&url=...) support
            val classicCfg = DesktopAccessKeyConfig(
                pandaService = "revera-app",
                cutyApiToken = "legacy_tok",
                cutyQuickLinkBase = "$base/api",
                required = true,
            )
            val classicManager = DesktopAccessKeyManager(paths, classicCfg, httpClient, noopLogger)
            assertEquals("https://cuty.io/LegacyShort", classicManager.resolveGetKeyUrl())

            // 5. Pre-configured Cuty.io URL is not double-wrapped
            val preWrappedCfg = DesktopAccessKeyConfig(
                pandaService = "revera-app",
                getKeyUrl = "https://cuty.io/already-wrapped",
                cutyApiToken = "valid_token_abc",
                cutyQuickLinkBase = "$base/quick",
                required = true,
            )
            val preWrappedManager = DesktopAccessKeyManager(paths, preWrappedCfg, httpClient, noopLogger)
            val callsBeforePreWrapped = cutyCalls.get()
            assertEquals("https://cuty.io/already-wrapped", preWrappedManager.resolveGetKeyUrl())
            assertEquals(callsBeforePreWrapped, cutyCalls.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun parsesLivePandaAuthUnderscoreExpiryAndHwidMismatchPayloads() {
        val nowMs = Instant.parse("2026-12-27T14:27:00Z").toEpochMilli()
        val client = DesktopPandaAuthClient(OkHttpClient(), clock = { nowMs })

        val successJson = json.parseToJsonElement(
            """{"Authenticated_Status":"Success","Note":"Key validated successfully","Expire_Date":"12/28/26_14:27","Key_Premium":false}""",
        ).jsonObject
        val valid = client.parseValidationJson(
            root = successJson,
            httpCode = 200,
            requestedKey = "REVERA-L1MY-H9QG-C3E7-R91O",
            expectedHwid = "revera-smoke-hwid-1",
            nowMs = nowMs,
            serverTimeMs = nowMs,
        )
        assertTrue(valid is PandaValidationResult.Valid)
        val ok = valid as PandaValidationResult.Valid
        assertFalse(ok.isLifetime, "Panda MM/dd/yy_HH:mm expiry must not be treated as lifetime")
        assertEquals(Instant.parse("2026-12-28T14:27:00Z").toEpochMilli(), ok.expiresAtMs)

        val mismatchJson = json.parseToJsonElement(
            """{"Authenticated_Status":"Failed","Note":"HWID mismatch","Expire_Date":"12/28/26_14:27","Key_Premium":false}""",
        ).jsonObject
        val mismatch = client.parseValidationJson(
            root = mismatchJson,
            httpCode = 200,
            requestedKey = "REVERA-L1MY-H9QG-C3E7-R91O",
            expectedHwid = "revera-smoke-hwid-2",
            nowMs = nowMs,
            serverTimeMs = nowMs,
        )
        assertTrue(mismatch is PandaValidationResult.Rejected)
        assertEquals(DesktopKeyLockReason.BOUND_OTHER_DEVICE, (mismatch as PandaValidationResult.Rejected).reason)
    }
}
