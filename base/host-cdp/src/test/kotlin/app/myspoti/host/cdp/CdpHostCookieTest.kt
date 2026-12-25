/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CdpHostCookieTest {

    @Test
    fun `standard Spotify cookie uses domain scope and secure flag`() {
        val params = CdpHost.buildSetCookieParams(
            name = "sp_dc",
            value = "token-value-123",
            domain = ".spotify.com",
            expires = 1_900_000_000.0,
        )
        assertNotNull(params)
        val obj = params ?: return
        assertEquals("sp_dc", obj["name"]?.jsonPrimitive?.contentOrNull)
        assertEquals("token-value-123", obj["value"]?.jsonPrimitive?.contentOrNull)
        assertEquals(".spotify.com", obj["domain"]?.jsonPrimitive?.contentOrNull)
        assertNull(obj["url"])
        assertEquals("/", obj["path"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, obj["secure"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun `host-prefixed cookie omits domain and uses open spotify url to satisfy Chromium sanitization`() {
        val params = CdpHost.buildSetCookieParams(
            name = "__Host-device_id",
            value = "AQDevice123",
            domain = ".spotify.com",
            expires = 1_900_000_000.0,
        )
        assertNotNull(params)
        val obj = params ?: return
        assertEquals("__Host-device_id", obj["name"]?.jsonPrimitive?.contentOrNull)
        assertEquals("AQDevice123", obj["value"]?.jsonPrimitive?.contentOrNull)
        assertNull(obj["domain"])
        assertEquals("https://open.spotify.com/", obj["url"]?.jsonPrimitive?.contentOrNull)
        assertEquals("/", obj["path"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, obj["secure"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun `invalid cookie names and control-character values are rejected before CDP send`() {
        assertNull(CdpHost.buildSetCookieParams("", "abc", ".spotify.com", 1_900_000_000.0))
        assertNull(CdpHost.buildSetCookieParams("bad name", "abc", ".spotify.com", 1_900_000_000.0))
        assertNull(CdpHost.buildSetCookieParams("bad;name", "abc", ".spotify.com", 1_900_000_000.0))
        assertNull(CdpHost.buildSetCookieParams("sp_dc", "val\r\ninject", ".spotify.com", 1_900_000_000.0))
        assertNull(CdpHost.buildSetCookieParams("sp_dc", "a;b", ".spotify.com", 1_900_000_000.0))
        assertNull(CdpHost.buildSetCookieParams("sp_dc", "valid", "   ", 1_900_000_000.0))
        assertTrue(
            CdpHost.buildSetCookieParams("__Host-sid", "ok", "music.youtube.com", 1_900_000_000.0)
                ?.get("url")?.jsonPrimitive?.contentOrNull == "https://music.youtube.com/",
        )
    }

    @Test
    fun `selectTargetPage reuses Spotify login or blank page tab instead of opening duplicate tabs`() {
        val loginPage = buildJsonObject {
            put("type", "page")
            put("url", "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F")
            put("webSocketDebuggerUrl", "ws://127.0.0.1:9222/devtools/page/login")
        }
        val worker = buildJsonObject {
            put("type", "service_worker")
            put("url", "https://open.spotify.com/service-worker.js")
        }
        val playerPage = buildJsonObject {
            put("type", "page")
            put("url", "https://open.spotify.com/preferences")
            put("webSocketDebuggerUrl", "ws://127.0.0.1:9222/devtools/page/player")
        }
        val blankPage = buildJsonObject {
            put("type", "page")
            put("url", "about:blank")
            put("webSocketDebuggerUrl", "ws://127.0.0.1:9222/devtools/page/blank")
        }

        assertEquals(playerPage, CdpHost.selectTargetPage(listOf(worker, loginPage, playerPage)))
        assertEquals(loginPage, CdpHost.selectTargetPage(listOf(worker, blankPage, loginPage)))
        assertEquals(blankPage, CdpHost.selectTargetPage(listOf(worker, blankPage)))
        assertNull(CdpHost.selectTargetPage(listOf(worker)))
    }

    @Test
    fun `EME document-start audio sync script hooks MediaKeySession and resets startup drift`() {
        val script = CdpEmeAudioSync.DOCUMENT_START_SCRIPT
        assertTrue(script.contains("MediaKeySession.prototype.generateRequest"))
        assertTrue(script.contains("MediaKeySession.prototype.update"))
        assertTrue(script.contains("HTMLMediaElement.prototype.play"))
        assertTrue(script.contains("waitingforkey"))
        assertTrue(script.contains("el.currentTime = 0"))
    }

    @Test
    fun `low-power script and blocked CDN list skip visual assets without blocking audio or auth`() {
        val lowPower = CdpEmeAudioSync.LOW_POWER_SCRIPT
        assertTrue(lowPower.contains("__reveraSetLowPower"))
        assertTrue(lowPower.contains("requestAnimationFrame"))
        assertTrue(lowPower.contains("animation:none!important"))

        val blocked = CdpHost.LOW_POWER_BLOCKED_URLS
        assertTrue(blocked.any { it.contains("i.scdn.co/image/") })
        assertTrue(blocked.any { it.contains("canvas.scdn.co") })
        assertTrue(blocked.none { it.contains("audio") || it.contains("license") || it.contains("accounts.spotify") })
    }
}
