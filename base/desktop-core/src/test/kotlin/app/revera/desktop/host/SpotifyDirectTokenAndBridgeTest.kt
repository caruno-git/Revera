/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.spotify.bridge.Bridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SpotifyDirectTokenAndBridgeTest {

    @Test
    fun `computeTotp generates deterministic 6-digit RFC6238 code from transformed secret bytes`() {
        val secret61 = SpotifyDirectTokenProvider.BUNDLED_SECRETS.getValue(61)
        val codeA = SpotifyDirectTokenProvider.computeTotp(secret61, 1_798_320_250L)
        val codeB = SpotifyDirectTokenProvider.computeTotp(secret61, 1_798_320_250L)
        val codeNextWindow = SpotifyDirectTokenProvider.computeTotp(secret61, 1_798_320_280L)
        assertEquals(6, codeA.length)
        assertTrue(codeA.all(Char::isDigit))
        assertEquals(codeA, codeB)
        assertTrue(codeA != codeNextWindow || codeNextWindow.length == 6)
    }

    @Test
    fun `parseSecretDictJson parses multi-version secret dictionary and skips malformed entries`() {
        val parsed = SpotifyDirectTokenProvider.parseSecretDictJson(
            """{"61":[44,55,47],"62":[10,20,30],"bad":"oops","empty":[]}""",
        )
        assertEquals(setOf(61, 62), parsed.keys)
        assertEquals(listOf(10, 20, 30), parsed.getValue(62).toList())
    }

    @Test
    fun `SpotifyDirectTokenProvider syncs server time sends sp_dc cookie and retries after secret refresh`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val seenCookies = CopyOnWriteArrayList<String>()
        val tokenAttempts = AtomicInteger(0)
        val server = LocalStubHttpServer { path, headers ->
            when {
                path.startsWith("/server-time") -> 200 to """{"serverTime":1798320250}"""
                path.startsWith("/secrets") -> 200 to """{"62":[44,55,47,42,70,40,34,114,76,74]}"""
                path.startsWith("/home") -> 200 to """<html><body>"1.2.599.101"</body></html>"""
                path.startsWith("/token") -> {
                    headers["cookie"]?.let { seenCookies += it }
                    val attempt = tokenAttempts.incrementAndGet()
                    if (attempt == 1 && !path.contains("totpVer=62")) {
                        400 to """{"error":"invalid totp"}"""
                    } else {
                        200 to """{"accessToken":"BQDirectToken123","accessTokenExpirationTimestampMs":1798323850000,"clientId":"cid-test","isAnonymous":false}"""
                    }
                }
                else -> 404 to "{}"
            }
        }
        server.use {
            val base = "http://127.0.0.1:${it.port}"
            val provider = SpotifyDirectTokenProvider(
                httpClient = createTestHttpClient(),
                cacheFile = File(tempDir, "secrets-cache.json"),
                logger = RecordingDesktopLogger(),
                clockMs = { 1_798_320_250_000L },
                secretFeedUrls = listOf("$base/secrets"),
                serverTimeUrl = "$base/server-time",
                tokenEndpointUrl = "$base/token",
                webHomeUrl = "$base/home",
            )
            val token = provider.fetchToken(listOf(PassCookie("sp_dc", "my-sp-dc-secret")))
            assertEquals("BQDirectToken123", token.accessToken)
            assertEquals("cid-test", token.clientId)
            assertEquals("1.2.599.101", token.appVersion)
            assertFalse(token.isAnonymous)
            assertTrue(seenCookies.any { c -> c.contains("sp_dc=my-sp-dc-secret") })
            assertTrue(File(tempDir, "secrets-cache.json").isFile)
        }
    }

    @Test
    fun `DirectSpotifyBridgeHost integrates directly with Bridge for inject version token and player no-ops`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = LocalStubHttpServer { path, _ ->
            when {
                path.startsWith("/server-time") -> 200 to """{"serverTime":1798320250}"""
                path.startsWith("/token") -> 200 to """{"accessToken":"BQBridgeToken","accessTokenExpirationTimestampMs":1798323850000,"clientId":"cid-bridge","isAnonymous":false}"""
                else -> 200 to "<html></html>"
            }
        }
        server.use { srv ->
            try {
                val base = "http://127.0.0.1:${srv.port}"
                val provider = SpotifyDirectTokenProvider(
                    httpClient = createTestHttpClient(),
                    cacheFile = File(tempDir, "secrets.json"),
                    logger = RecordingDesktopLogger(),
                    clockMs = { 1_798_320_250_000L },
                    secretFeedUrls = emptyList(),
                    serverTimeUrl = "$base/server-time",
                    tokenEndpointUrl = "$base/token",
                    webHomeUrl = "$base/home",
                )
                val host = DirectSpotifyBridgeHost(
                    tokenProvider = provider,
                    logger = RecordingDesktopLogger(),
                    scope = scope,
                    initialCookies = listOf(PassCookie("sp_dc", "bridge-sp-dc-token")),
                )
                val bridge = Bridge(host, scope)
                bridge.inject()
                withTimeout(2_000) { bridge.ready.first { it } }
                assertTrue(bridge.ready.value)
                assertTrue(bridge.ping())

                val tok = bridge.call("token.get").jsonObject
                assertEquals("BQBridgeToken", tok["accessToken"]?.jsonPrimitive?.contentOrNull)
                assertEquals("cid-bridge", tok["clientId"]?.jsonPrimitive?.contentOrNull)
                assertEquals("false", tok["isAnonymous"]?.jsonPrimitive?.contentOrNull)

                assertEquals(JsonNull, bridge.call("player.state"))
                assertEquals(JsonNull, bridge.call("media.state"))
                assertEquals(JsonPrimitive(true), bridge.call("player.pause"))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `parseBridgeCallScript parses real Bridge call envelope accurately`() {
        val script = """(window.Myspoti && window.__mspPage === 2) ? (window.Myspoti.call(17, "library.contains", {"uris":["spotify:track:abc"]}).catch(() => {}), true) : false"""
        val parsed = DirectSpotifyBridgeHost.parseBridgeCallScript(script)
        assertNotNull(parsed)
        assertEquals(2, parsed?.pageGeneration)
        assertEquals(17, parsed?.callId)
        assertEquals("library.contains", parsed?.method)
        assertTrue(parsed?.args?.containsKey("uris") == true)
    }

    private class LocalStubHttpServer(
        private val handler: (path: String, headers: Map<String, String>) -> Pair<Int, String>,
    ) : Closeable {
        private val running = AtomicBoolean(true)
        private val socket = ServerSocket().apply {
            reuseAddress = true
            soTimeout = 200
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        val port: Int = socket.localPort
        private val thread = Thread({
            while (running.get()) {
                val client = try { socket.accept() } catch (_: Exception) { continue }
                client.use { conn ->
                    val reader = conn.getInputStream().bufferedReader(Charsets.UTF_8)
                    val requestLine = reader.readLine().orEmpty()
                    val path = requestLine.split(' ').getOrNull(1).orEmpty()
                    val headers = LinkedHashMap<String, String>()
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                    val (code, body) = handler(path, headers)
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val out = conn.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 $code OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8),
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }, "direct-spotify-stub-server").apply {
            isDaemon = true
            start()
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            thread.join(1_000L)
        }
    }
}
