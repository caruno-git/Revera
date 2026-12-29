/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
        assertTrue(script.contains("__reveraOnKeyTimeout"))
        assertTrue(script.contains("__reveraMirrorMuted"))
        assertTrue(CdpHost.isTrackedLicenseUrl("https://gew4-spclient.spotify.com/widevine-license/v1/audio/license"))
        assertTrue(CdpHost.isTrackedLicenseUrl("https://spclient.wg.spotify.com/v1/audio/license"))
        assertFalse(CdpHost.isTrackedLicenseUrl("https://api-partner.spotify.com/pathfinder/v1/query"))
    }

    @Test
    fun `low-power script and blocked CDN list skip visual assets without blocking audio or auth`() {
        val lowPower = CdpEmeAudioSync.LOW_POWER_SCRIPT
        assertTrue(lowPower.contains("__reveraSetLowPower"))
        assertTrue(lowPower.contains("__reveraTrimMemory"))
        assertTrue(lowPower.contains("clearResourceTimings"))
        assertTrue(lowPower.contains("requestAnimationFrame"))
        assertTrue(lowPower.contains("animation:none!important"))
        assertTrue(lowPower.contains("img,picture,svg,canvas{display:none!important}"))
        assertFalse(lowPower.contains("audio{display:none"))
        assertFalse(lowPower.contains("video{display:none"))

        val shouldBlock = listOf(
            "https://i.scdn.co/image/ab67616d0000b273123456",
            "https://mosaic.scdn.co/640/ab67616d00001e02",
            "https://seed-mix-image.spotifycdn.com/v6/img/artist/123/en/default",
            "https://daily-mix.scdn.co/v2/img/ab6761610000e5eb/1/en/default",
            "https://newjams-images.scdn.co/image/ab676477000033ad/dt/v3/discover-weekly",
            "https://canvaz.scdn.co/upload/artist/123/video/abc.cnvs.mp4",
            "https://gew1-canvaz.canvas.scdn.co/upload/artist/123/video/abc.cnvs.mp4",
            "https://o12345.ingest.sentry.io/api/54321/envelope/",
            "https://sentry.io/api/12345/store/",
            "https://crashdump.spotify.com/api/123/minidump/",
            "https://pixel.spotify.com/v1/track",
            "https://pixel-static.spotify.com/sync.html",
            "https://adeventtracker.spotify.com/tracker/event",
            "https://encore.scdn.co/fonts/CircularSp-Book.woff2",
            "https://open.spotifycdn.com/cdn/fonts/SpotifyMixUI-Regular.ttf?v=2",
            "https://open.spotifycdn.com/cdn/fonts/SpotifyMixUI-Bold.otf",
        )
        for (url in shouldBlock) {
            assertTrue(CdpHost.matchesLowPowerBlockedUrl(url), "Expected low-power URL block for $url")
        }

        val mustNeverBlock = listOf(
            "https://gue1-spclient.spotify.com/widevine-license/v1/audio/license",
            "https://spclient.wg.spotify.com/melody/v1/license_url?keysystem=com.widevine.alpha",
            "https://audio-ak-spotify-com.akamaized.net/audio/0123456789abcdef?__token__=exp=1900000000",
            "https://audio4-fa.scdn.co/audio/abcdef0123456789",
            "https://heads-fa.scdn.co/head/abcdef0123456789",
            "https://episode-fa.scdn.co/audio/podcast_episode_123",
            "https://api-partner.spotify.com/pathfinder/v1/query",
            "https://api.spotify.com/v1/me/player/devices",
            "https://gue1-spclient.spotify.com/connect-state/v1/devices/hobs_device123",
            "https://gue1-spclient.spotify.com/track-playback/v1/devices",
            "https://gue1-spclient.spotify.com/gabo-receiver-service/v3/events",
            "wss://gew1-dealer.spotify.com/?access_token=BQToken123",
            "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F",
            "https://login5.spotify.com/v3/login",
            "https://open.spotifycdn.com/cdn/build/web-player/web-player.abc12345.js",
        )
        for (url in mustNeverBlock) {
            assertFalse(CdpHost.matchesLowPowerBlockedUrl(url), "Critical DRM/audio/API/auth URL must never be blocked: $url")
        }
    }
}
