/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BiDiHostSupportTest {

    @Test
    fun convertsHttpBaseUrlToBiDiSessionWebSocket() {
        assertEquals("ws://127.0.0.1:9222/session", BiDiHostSupport.httpBaseToSessionWsUrl("http://127.0.0.1:9222"))
        assertEquals("ws://127.0.0.1:9222/session", BiDiHostSupport.httpBaseToSessionWsUrl("http://127.0.0.1:9222/"))
        assertEquals("ws://127.0.0.1:9222/session", BiDiHostSupport.httpBaseToSessionWsUrl("ws://127.0.0.1:9222/session"))
        assertEquals("wss://localhost:9222/session", BiDiHostSupport.httpBaseToSessionWsUrl("https://localhost:9222"))
    }

    @Test
    fun decodesRemoteValuesAndExceptions() {
        assertEquals("ok", BiDiHostSupport.decodeRemoteValue(buildJsonObject { put("type", "string"); put("value", "ok") }))
        assertEquals("true", BiDiHostSupport.decodeRemoteValue(buildJsonObject { put("type", "boolean"); put("value", true) }))
        assertEquals("42", BiDiHostSupport.decodeRemoteValue(buildJsonObject { put("type", "number"); put("value", 42) }))
        assertNull(BiDiHostSupport.decodeRemoteValue(buildJsonObject { put("type", "null") }))
        assertNull(BiDiHostSupport.decodeRemoteValue(buildJsonObject { put("type", "undefined") }))

        val exObj = buildJsonObject {
            put("type", "exception")
            put("exceptionDetails", buildJsonObject { put("text", "ReferenceError: boom") })
        }
        assertEquals("ReferenceError: boom", BiDiHostSupport.extractExceptionMessage(exObj))
    }

    @Test
    fun buildsSanitizedBiDiCookiesIncludingHostPrefix() {
        val spDc = requireNotNull(BiDiHostSupport.buildSetCookieParams("sp_dc", "token123", ".spotify.com", 1_900_000_000L))
        val cookie = requireNotNull(spDc["cookie"]).jsonObject
        assertEquals("sp_dc", cookie["name"]?.jsonPrimitive?.contentOrNull)
        assertEquals(".spotify.com", cookie["domain"]?.jsonPrimitive?.contentOrNull)
        assertEquals("token123", cookie["value"]?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull)

        val hostOnly = requireNotNull(BiDiHostSupport.buildSetCookieParams("__Host-sp_csrf", "abc", ".spotify.com", 1_900_000_000L))
        assertEquals("open.spotify.com", hostOnly["cookie"]?.jsonObject?.get("domain")?.jsonPrimitive?.contentOrNull)

        assertNull(BiDiHostSupport.buildSetCookieParams("bad;name", "v", ".spotify.com", 1_900_000_000L))
        assertNull(BiDiHostSupport.buildSetCookieParams("sp_dc", "bad\nval", ".spotify.com", 1_900_000_000L))
    }

    @Test
    fun listenerRoutesScriptMessagesLicenseResponsesAndAdInterceptions() {
        val blocked = ArrayList<String>()
        val licenseEvents = ArrayList<Pair<String, Int>>()
        val sentFrames = ArrayList<String>()
        val fakeSocket = object : WebSocket {
            override fun request(): Request = Request.Builder().url("http://127.0.0.1/").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean { sentFrames += text; return true }
            override fun send(bytes: ByteString): Boolean = true
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() = Unit
        }
        val listener = BiDiHost.Listener(
            onAdBlocked = { blocked += it },
            onNetworkResponse = { url, status -> licenseEvents += url to status },
        )
        listener.adBlockEnabled = true
        listener.lowPowerEnabled = true

        // 1. Preload script channel event
        listener.onMessage(
            fakeSocket,
            """{"type":"event","method":"script.message","params":{"channel":"__mspHostPost","data":{"type":"string","value":"{\"type\":\"tv_booted\"}"}}}""",
        )
        assertTrue(listener.messages.replayCache.isEmpty()) // replay=0, emitted cleanly without exception

        // 2. Silent MP3 ad interception -> network.provideResponse with base64 audio/mpeg
        listener.onMessage(
            fakeSocket,
            """{"type":"event","method":"network.beforeRequestSent","params":{"isBlocked":true,"request":{"request":"req-ad","url":"https://adstudio-assets.scdn.co/spot.mp3","method":"GET"}}}""",
        )
        assertEquals(1, sentFrames.size)
        val silentReply = cdpJson.parseToJsonElement(sentFrames[0]).jsonObject
        assertEquals("network.provideResponse", silentReply["method"]?.jsonPrimitive?.contentOrNull)
        assertEquals(200, silentReply["params"]?.jsonObject?.get("statusCode")?.jsonPrimitive?.intOrNull)
        assertEquals(1, blocked.size)

        // 3. Tracker / ad telemetry interception -> network.failRequest
        listener.onMessage(
            fakeSocket,
            """{"type":"event","method":"network.beforeRequestSent","params":{"isBlocked":true,"request":{"request":"req-track","url":"https://adeventtracker.spotify.com/ping","method":"POST"}}}""",
        )
        assertEquals(2, sentFrames.size)
        val failReply = cdpJson.parseToJsonElement(sentFrames[1]).jsonObject
        assertEquals("network.failRequest", failReply["method"]?.jsonPrimitive?.contentOrNull)

        // 4. Normal Spotify media request -> network.continueRequest
        listener.onMessage(
            fakeSocket,
            """{"type":"event","method":"network.beforeRequestSent","params":{"isBlocked":true,"request":{"request":"req-ok","url":"https://api-partner.spotify.com/tvapp?platform=vidaa","method":"GET"}}}""",
        )
        assertEquals(3, sentFrames.size)
        val contReply = cdpJson.parseToJsonElement(sentFrames[2]).jsonObject
        assertEquals("network.continueRequest", contReply["method"]?.jsonPrimitive?.contentOrNull)

        // 5. Widevine license 429 & fetchError callbacks
        listener.onMessage(
            fakeSocket,
            """{"type":"event","method":"network.responseStarted","params":{"response":{"url":"https://gew4-spclient.spotify.com/widevine-license/v1/audio/license","status":429}}}""",
        )
        listener.onMessage(
            fakeSocket,
            """{"type":"event","method":"network.fetchError","params":{"request":{"url":"https://gew4-spclient.spotify.com/widevine-license/v1/audio/license"}}}""",
        )
        assertEquals(2, licenseEvents.size)
        assertEquals(429, licenseEvents[0].second)
        assertEquals(0, licenseEvents[1].second)

        // 6. Intercept pattern builder includes rules cleanly
        val patterns = BiDiHostSupport.buildInterceptUrlPatterns(adBlockEnabled = true, lowPowerEnabled = true)
        assertTrue(patterns.isNotEmpty())
        assertFalse(BiDiHostSupport.shouldBlockUrl("https://api-partner.spotify.com/tvapp?platform=vidaa", adBlockEnabled = true, lowPowerEnabled = true))
    }

    @Test
    fun selectsSpotifyOrBlankBrowsingContext() {
        val contexts: List<JsonObject> = listOf(
            buildJsonObject { put("context", "ctx-1"); put("url", "https://example.com") },
            buildJsonObject { put("context", "ctx-2"); put("url", "about:blank") },
        )
        assertEquals("ctx-2", BiDiHostSupport.selectContextId(contexts))
    }
}
