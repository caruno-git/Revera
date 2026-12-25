/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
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
}
