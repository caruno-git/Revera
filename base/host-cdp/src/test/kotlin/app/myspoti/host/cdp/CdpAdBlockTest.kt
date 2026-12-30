/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CdpAdBlockTest {

    @Test
    fun blocksSpotifyAdHostsSubdomainsAndAdApiPaths() {
        val blockedSamples = listOf(
            "https://pubads.g.doubleclick.net/gampad/ads?sz=640x480",
            "https://s0.2mdn.net/ads/richmedia/studio/creative.js",
            "https://adstudio-assets.scdn.co/audio/promo-spot.mp3",
            "https://audio-fa.scdn.co/mp3-ad/1234567890abcdef.mp3",
            "https://adeventtracker.spotify.com/v1/event",
            "https://aet.spotify.com/v2/t?p=AABZq89tdJMeqCGq",
            "https://spclient.wg.spotify.com/leavebehinds/v1/eligible",
            "https://spclient.wg.spotify.com/sponsoredplaylist/v1/list",
            "https://gae2-spclient.spotify.com/ads/v1/slots/audio",
            "https://spclient.wg.spotify.com/sponsorships/v1/active",
            "https://spclient.wg.spotify.com/ad-logic/v2/ads?market=US",
            "https://spclient.wg.spotify.com/ad-logic/flashcards?limit=1",
            "https://spclient.wg.spotify.com/audio-ads/v1/next",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://open.spotifycdn.com/cdn/js/retargeting-pixels.abc.js",
        )
        for (url in blockedSamples) {
            assertTrue(
                CdpAdBlock.isBlockedSpotifyAdUrl(url, blocking = true),
                "Expected Spotify ad URL to be blocked: $url",
            )
            assertFalse(
                CdpAdBlock.isBlockedSpotifyAdUrl(url, blocking = false),
                "Expected URL NOT to be blocked when ad-block is disabled: $url",
            )
        }
    }

    @Test
    fun neverBlocksEssentialSpotifyWebPlayerCdnDrmOrAuthUrlsInNetworkPatterns() {
        val allowedSamples = listOf(
            "https://open.spotify.com/",
            "https://open.spotify.com/?flow_ctx=f5778ff4-4e2b-418c-ae92-5327fc4a3dae",
            "https://open.spotifycdn.com/cdn/build/web-player/web-player.12345.js",
            "https://open.spotifycdn.com/cdn/build/web-player/vendor~web-player.css",
            "https://encore.scdn.co/fonts/SpotifyMix-Regular.woff2",
            "https://gae2-spclient.spotify.com/widevine-license/v1/audio/license",
            "https://gae2-spclient.spotify.com/track-playback/v1/devices",
            "https://gae2-spclient.spotify.com/connect-state/v1/devices/hobs_123",
            "https://gae2-spclient.spotify.com/ad-logic/state/",
            "https://audio-akp-quic-spotify-com.akamaized.net/audio/abcdef0123456789",
            "https://i.scdn.co/image/ab67616d0000b2731234567890abcdef",
            "https://accounts.spotify.com/authorize?client_id=test",
            "https://accounts.google.com/o/oauth2/v2/auth",
        )
        val rawNetworkRegexes = CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS.map { it to CdpHost.wildcardPatternToRegex(it) }
        for (url in allowedSamples) {
            assertFalse(
                CdpAdBlock.isBlockedSpotifyAdUrl(url, blocking = true),
                "Expected essential Spotify URL to remain allowed by isBlockedSpotifyAdUrl: $url",
            )
            for ((pattern, regex) in rawNetworkRegexes) {
                assertFalse(
                    regex.matches(url),
                    "Network.setBlockedURLs pattern '$pattern' MUST NOT block essential URL: $url",
                )
            }
        }
    }

    @Test
    fun ruleListsAndDocumentStartScriptContainExpectedGuards() {
        assertTrue(CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS.contains("*://*.doubleclick.net/*"))
        assertTrue(CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS.contains("*://*.spotify.com/ads/*"))
        assertFalse(CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS.contains("*://*.spotifycdn.com/*"))
        assertFalse(CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS.contains("*://*.scdn.co/*"))
        assertTrue(CdpAdBlock.YTM_AD_BLOCKED_URLS.any { it.contains("youtube.com/pagead") })
        assertTrue(CdpAdBlock.YTM_AD_BLOCKED_URLS.any { it.contains("doubleclick.net") })

        val script = CdpAdBlock.SPOTIFY_DOCUMENT_START_SCRIPT
        assertTrue(script.contains("state_machine"))
        assertTrue(script.contains("this.responseType === 'json'"))
        assertTrue(script.contains("WebSocket.prototype.addEventListener"))
        assertTrue(script.contains("st.transitions.skip_next"))
        assertTrue(script.contains("ms_played_until_update = 250"))
        assertTrue(script.contains("ms_playing_update_interval = 250"))
        assertTrue(script.contains("const refObj = (root.state_ref && typeof root.state_ref === 'object') ? root.state_ref : null;"))
        assertTrue(script.contains("p.includes('/leavebehinds/')"))
        assertTrue(script.contains("p.includes('/sponsoredplaylist/')"))
        assertTrue(script.contains("__reveraAdFastForward"))
        assertTrue(script.contains("window.__reveraOnTvAdState"))
        assertTrue(script.contains("window.__reveraSetAdBlockEnabled"))
        assertTrue(script.contains("window.__reveraSetAdMuted"))
        assertTrue(script.contains("window.__reveraDesiredVolume"))

        val emeScript = CdpEmeAudioSync.DOCUMENT_START_SCRIPT
        assertTrue(emeScript.contains("el.playbackRate > 0 && Math.abs(el.playbackRate - rate) > 0.001"))
        assertTrue(emeScript.contains("pendingKeys.size > 0 && !this.__mspUserPaused"))
        assertTrue(emeScript.contains("window.__mspClearKeyHold"))
    }

    @Test
    fun audioAdUrlsFulfillWithValidSilentMp3AndStayOutOfNetworkBlockedList() {
        val adAudioUrl = "https://adstudio-assets.scdn.co/mp3/d4b6969e106a48795adddd22c59af4c928c43f52.mp3"
        assertTrue(CdpAdBlock.isSilentAudioAdUrl(adAudioUrl, blocking = true))
        assertFalse(CdpAdBlock.isSilentAudioAdUrl(adAudioUrl, blocking = false))
        assertFalse(CdpAdBlock.SPOTIFY_NETWORK_BLOCKED_URLS.contains("*://adstudio-assets.scdn.co/*"))
        assertFalse(CdpAdBlock.SPOTIFY_NETWORK_BLOCKED_URLS.contains("*://*.scdn.co/mp3-ad/*"))

        val getReply = CdpAdBlock.buildFetchReply(
            cmdId = 7,
            requestId = "req-1",
            url = adAudioUrl,
            method = "GET",
            blocking = true,
        )
        assertTrue(getReply.contains("\"method\":\"Fetch.fulfillRequest\""))
        assertTrue(getReply.contains("\"responseCode\":200"))
        assertTrue(getReply.contains("audio/mpeg"))
        assertTrue(getReply.contains("\"value\":\"${CdpAdBlock.SILENT_MP3_BYTE_LENGTH}\""))
        assertTrue(CdpAdBlock.SILENT_MP3_BYTE_LENGTH >= 30_000)
        assertTrue(getReply.contains(CdpAdBlock.SILENT_MP3_BASE64))

        val optReply = CdpAdBlock.buildFetchReply(
            cmdId = 8,
            requestId = "req-2",
            url = adAudioUrl,
            method = "OPTIONS",
            blocking = true,
        )
        assertTrue(optReply.contains("\"method\":\"Fetch.fulfillRequest\""))
        assertTrue(optReply.contains("\"responseCode\":204"))

        val trackerReply = CdpAdBlock.buildFetchReply(
            cmdId = 9,
            requestId = "req-3",
            url = "https://adeventtracker.spotify.com/v1/event",
            method = "POST",
            blocking = true,
        )
        assertTrue(trackerReply.contains("\"method\":\"Fetch.failRequest\""))
        assertTrue(trackerReply.contains("BlockedByClient"))
    }
}
