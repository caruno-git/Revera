/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.spotify.gql

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

class SpotifyDesktopClientTokenTest {

    @Test
    fun recognizesDesktopClientIdAndPlatformHeaders() {
        assertTrue(SpotifyDesktopClientToken.isDesktopClientId("65b708073fc0480ea92a077233ca87bd"))
        assertTrue(SpotifyDesktopClientToken.isDesktopClientId("65B708073FC0480EA92A077233CA87BD"))
        assertFalse(SpotifyDesktopClientToken.isDesktopClientId("9482191078c54913873b2fffb3a44ed5"))
        assertFalse(SpotifyDesktopClientToken.isDesktopClientId(null))

        assertEquals("Win32_x86_64", SpotifyDesktopClientToken.desktopAppPlatform("Windows 11", "amd64"))
        assertEquals("Win32_ARM64", SpotifyDesktopClientToken.desktopAppPlatform("Windows 11", "aarch64"))
        assertEquals("OSX_ARM64", SpotifyDesktopClientToken.desktopAppPlatform("Mac OS X", "aarch64"))
        assertEquals("Linux_x86_64", SpotifyDesktopClientToken.desktopAppPlatform("Linux", "amd64"))
    }

    @Test
    fun encodesDesktopClientTokenRequestsForAllPlatforms() {
        for ((osName, osArch) in listOf("Windows 11" to "amd64", "Mac OS X" to "aarch64", "Linux" to "amd64")) {
            val encoded = SpotifyDesktopClientToken.encodeClientTokenRequest(
                clientId = SpotifyDesktopClientToken.DESKTOP_CLIENT_ID,
                clientVersion = "1.3.14.3042",
                deviceId = "dev-1234",
                osName = osName,
                osVersion = "10.0",
                osArch = osArch,
            )
            val ascii = String(encoded, StandardCharsets.ISO_8859_1)
            assertEquals(0x08.toByte(), encoded[0])
            assertEquals(0x01.toByte(), encoded[1])
            assertTrue(ascii.contains(SpotifyDesktopClientToken.DESKTOP_CLIENT_ID))
            assertTrue(ascii.contains("1.3.14.3042"))
            assertTrue(ascii.contains("dev-1234"))
        }
    }

    @Test
    fun parsesGrantedTokenProtobufAndRejectsChallengesOrMalformedBytes() {
        val granted = buildGrantedTokenResponse("AAHY_test_desktop_token", 1_216_800L)
        val parsed = SpotifyDesktopClientToken.parseGrantedTokenResponse(granted)
        assertNotNull(parsed)
        assertEquals("AAHY_test_desktop_token", parsed?.first)
        assertEquals(1_216_800L, parsed?.second)

        // response_type = 2 (RESPONSE_CHALLENGES_RESPONSE) must not parse as granted token.
        val challenge = byteArrayOf(0x08, 0x02, 0x12, 0x02, 0x0a, 0x00)
        assertNull(SpotifyDesktopClientToken.parseGrantedTokenResponse(challenge))
        assertNull(SpotifyDesktopClientToken.parseGrantedTokenResponse(byteArrayOf()))
    }

    @Test
    fun mintSendsProtobufRequestAndParsesGrantedDesktopToken() = runBlocking {
        val capturedContentType = AtomicReference("")
        val capturedAccept = AtomicReference("")
        val capturedBody = AtomicReference(ByteArray(0))
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/v1/clienttoken") { ex ->
            capturedContentType.set(ex.requestHeaders.getFirst("Content-Type").orEmpty())
            capturedAccept.set(ex.requestHeaders.getFirst("Accept").orEmpty())
            capturedBody.set(ex.requestBody.readBytes())
            val resp = buildGrantedTokenResponse("desktop_ct_live_123", 1_209_600L)
            ex.responseHeaders.add("Content-Type", "application/x-protobuf")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val port = server.address.port
            val minted = SpotifyDesktopClientToken.mint(
                http = OkHttpClient(),
                clientId = SpotifyDesktopClientToken.DESKTOP_CLIENT_ID,
                appVersion = "1.3.14.3042",
                deviceId = "device-abc",
                endpointUrl = "http://127.0.0.1:$port/v1/clienttoken",
            )
            assertEquals("desktop_ct_live_123", minted.value)
            assertEquals(SpotifyDesktopClientToken.DESKTOP_CLIENT_ID, minted.clientId)
            assertTrue(capturedContentType.get().startsWith("application/x-protobuf"))
            assertEquals("application/x-protobuf", capturedAccept.get())
            val bodyAscii = String(capturedBody.get(), StandardCharsets.ISO_8859_1)
            assertTrue(bodyAscii.contains(SpotifyDesktopClientToken.DESKTOP_CLIENT_ID))
            assertTrue(bodyAscii.contains("device-abc"))
        } finally {
            server.stop(0)
        }
    }

    private fun buildGrantedTokenResponse(token: String, expiresSec: Long): ByteArray {
        fun ByteArrayOutputStream.varint(v: Long) {
            var x = v
            while (true) {
                if ((x and 0x7FL.inv()) == 0L) {
                    write(x.toInt())
                    return
                }
                write((x.toInt() and 0x7F) or 0x80)
                x = x ushr 7
            }
        }
        val inner = ByteArrayOutputStream().apply {
            val tb = token.toByteArray(StandardCharsets.UTF_8)
            varint((1L shl 3) or 2L)
            varint(tb.size.toLong())
            write(tb)
            varint((2L shl 3) or 0L)
            varint(expiresSec)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            varint((1L shl 3) or 0L)
            varint(1L)
            varint((2L shl 3) or 2L)
            varint(inner.size.toLong())
            write(inner)
        }.toByteArray()
    }
}
