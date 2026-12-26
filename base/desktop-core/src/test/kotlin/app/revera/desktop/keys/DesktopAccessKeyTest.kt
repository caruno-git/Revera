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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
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

    private fun generateEcKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        return gen.generateKeyPair()
    }

    private fun signLease(
        keyPair: KeyPair,
        keyId: String,
        deviceId: String,
        telegramUserId: String,
        issuedAt: Long,
        activatedAt: Long,
        expiresAt: Long,
        serverTime: Long,
    ): DesktopKeyLease {
        val publicKeyB64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        val unsigned = DesktopKeyLease(
            version = 1,
            keyId = keyId,
            deviceId = deviceId,
            telegramUserId = telegramUserId,
            issuedAt = issuedAt,
            activatedAt = activatedAt,
            expiresAt = expiresAt,
            serverTime = serverTime,
            publicKey = publicKeyB64,
            signature = "",
        )
        val payload = DesktopKeyLeaseVerifier.canonicalPayload(unsigned)
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(keyPair.private)
        sig.update(payload.toByteArray(Charsets.UTF_8))
        val sigB64 = Base64.getEncoder().encodeToString(sig.sign())
        return unsigned.copy(signature = sigB64)
    }

    @Test
    fun verifierAcceptsValidLeaseAndRejectsTamperingAndExpiry() {
        val keyPair = generateEcKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        val now = 1_760_000_000_000L
        val lease = signLease(
            keyPair = keyPair,
            keyId = "RVRA-AB12-CD34-EF56",
            deviceId = "revera-device-001",
            telegramUserId = "1234567890",
            issuedAt = now - 10_000L,
            activatedAt = now - 5_000L,
            expiresAt = now + 86_400_000L,
            serverTime = now,
        )

        assertEquals(
            DesktopLeaseValidationStatus.VALID,
            DesktopKeyLeaseVerifier.validateLease(lease, "revera-device-001", pubB64, now, "RVRA-AB12-CD34-EF56"),
        )
        assertEquals(
            DesktopLeaseValidationStatus.INVALID_SIGNATURE,
            DesktopKeyLeaseVerifier.validateLease(lease.copy(expiresAt = lease.expiresAt + 1000L), "revera-device-001", pubB64, now),
        )
        assertEquals(
            DesktopLeaseValidationStatus.DEVICE_MISMATCH,
            DesktopKeyLeaseVerifier.validateLease(lease, "revera-device-999", pubB64, now),
        )
        assertEquals(
            DesktopLeaseValidationStatus.EXPIRED,
            DesktopKeyLeaseVerifier.validateLease(lease, "revera-device-001", pubB64, lease.expiresAt + 1L),
        )
        assertEquals("RVRA-\u2022\u2022\u2022\u2022-\u2022\u2022\u2022\u2022-EF56", DesktopKeyLeaseVerifier.maskKey("RVRA-AB12-CD34-EF56"))
    }

    @Test
    fun bundledRequiredConfigCannotBeWeakenedByEnvironment() {
        val propsText = """
            serverUrl=https://keys.example.org
            publicKey=PINNED_PUB_KEY
            yotoLinkUrl=https://t.me/YotoFilesBot?start=revera
            required=true
        """.trimIndent()
        val cl = object : ClassLoader(javaClass.classLoader) {
            override fun getResourceAsStream(name: String) =
                if (name == "revera-keys.properties") ByteArrayInputStream(propsText.toByteArray(Charsets.UTF_8))
                else super.getResourceAsStream(name)
        }
        val cfg = DesktopAccessKeyConfigLoader.load(
            classLoader = cl,
            sysProp = { key -> if (key == "revera.key.required") "false" else "https://evil.example" },
            envVar = { key -> if (key == "REVERA_KEY_REQUIRED") "false" else "https://evil.example" },
        )
        assertTrue(cfg.required)
        assertEquals("https://keys.example.org", cfg.serverUrl)
        assertEquals("PINNED_PUB_KEY", cfg.publicKeyB64)
        assertEquals("https://t.me/YotoFilesBot?start=revera", cfg.yotoLinkUrl)
    }

    @Test
    fun managerActivatesPersistsVerifiesHandlesOfflineGraceAndRevocation(@TempDir tmpDir: File) = runBlocking {
        val keyPair = generateEcKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        var fakeNow = 1_760_000_000_000L
        val verifyStatusCode = AtomicInteger(200)
        val boundDevice = AtomicReference<String?>(null)
        val validKey = "RVRA-7K2A-9M4B-3P8C"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/keys/activate") { ex ->
            val reqJson = json.parseToJsonElement(ex.requestBody.readBytes().decodeToString()).jsonObject
            val reqKey = reqJson["key"]?.jsonPrimitive?.content.orEmpty()
            val reqDev = reqJson["deviceId"]?.jsonPrimitive?.content.orEmpty()
            val (code, body) = when {
                reqKey != validKey -> 404 to """{"error":"invalid_key"}"""
                boundDevice.get() != null && boundDevice.get() != reqDev -> 409 to """{"error":"key_bound_other_device"}"""
                else -> {
                    boundDevice.set(reqDev)
                    val lease = signLease(
                        keyPair = keyPair,
                        keyId = validKey,
                        deviceId = reqDev,
                        telegramUserId = "424242",
                        issuedAt = fakeNow,
                        activatedAt = fakeNow,
                        expiresAt = fakeNow + 3_600_000L,
                        serverTime = fakeNow,
                    )
                    200 to json.encodeToString(lease)
                }
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/v1/keys/verify") { ex ->
            val reqJson = json.parseToJsonElement(ex.requestBody.readBytes().decodeToString()).jsonObject
            val reqDev = reqJson["deviceId"]?.jsonPrimitive?.content.orEmpty()
            val code = verifyStatusCode.get()
            val body = if (code == 200) {
                val lease = signLease(
                    keyPair = keyPair,
                    keyId = validKey,
                    deviceId = reqDev,
                    telegramUserId = "424242",
                    issuedAt = 1_760_000_000_000L,
                    activatedAt = 1_760_000_000_000L,
                    expiresAt = 1_760_003_600_000L,
                    serverTime = fakeNow,
                )
                json.encodeToString(lease)
            } else {
                """{"error":"key_revoked"}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val paths = testPaths(tmpDir)
            val config = DesktopAccessKeyConfig(
                serverUrl = baseUrl,
                publicKeyB64 = pubB64,
                yotoLinkUrl = "https://t.me/YotoFilesBot?start=test",
                required = true,
            )
            val httpClient = OkHttpClient()

            val manager = DesktopAccessKeyManager(paths, config, httpClient, noopLogger) { fakeNow }
            assertEquals(DesktopAccessKeyState.Locked(DesktopKeyLockReason.NO_KEY), manager.state.value)

            val badResult = manager.activate("RVRA-0000-0000-0000")
            assertTrue(badResult is DesktopKeyActivationResult.Failed)
            assertEquals(DesktopKeyLockReason.INVALID_KEY, (badResult as DesktopKeyActivationResult.Failed).reason)

            val okResult = manager.activate(validKey.lowercase())
            assertTrue(okResult is DesktopKeyActivationResult.Activated)
            val activeState = manager.state.value as DesktopAccessKeyState.Active
            assertEquals(validKey, activeState.lease.keyId)
            assertFalse(activeState.offlineGrace)

            val restarted = DesktopAccessKeyManager(paths, config, httpClient, noopLogger) { fakeNow }
            assertTrue(restarted.state.value is DesktopAccessKeyState.Active)
            assertEquals(manager.deviceId, restarted.deviceId)

            verifyStatusCode.set(503)
            val offlineState = restarted.verifyNow()
            assertTrue(offlineState is DesktopAccessKeyState.Active)
            assertTrue((offlineState as DesktopAccessKeyState.Active).offlineGrace)

            verifyStatusCode.set(403)
            val revokedState = restarted.verifyNow()
            assertTrue(revokedState is DesktopAccessKeyState.Locked)
            assertEquals(DesktopKeyLockReason.REVOKED, (revokedState as DesktopAccessKeyState.Locked).reason)
            assertFalse(File(paths.dataDir, "access-lease.json").exists())
        } finally {
            server.stop(0)
        }
    }
}
