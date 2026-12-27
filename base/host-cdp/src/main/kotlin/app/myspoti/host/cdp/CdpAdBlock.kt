/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import app.myspoti.spotify.bridge.AdBlock
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * uBlock Origin uAssets / EasyList network rules and document-start scriptlets for desktop
 * Chromium CDP hosts (Spotify Web Player + YouTube Music).
 *
 * Layered defence:
 * 1. Native Chromium `Network.setBlockedURLs` + CDP `Fetch.enable` (apex + wildcard subdomains)
 *    blocking third-party ad networks, Spotify audio/display ad hosts, and ad telemetry.
 * 2. Document-start `fetch` / `XMLHttpRequest` interceptor on `open.spotify.com` that rewrites
 *    `/track-playback/` `state_machine` replies in-page to jump straight over ad transitions
 *    (multi-hop safe) and short-circuits `/ads/` + `/sponsorships/` slot fetches cleanly.
 * 3. Emergency local media mute guard (`window.__reveraSetAdMuted`) so even an already-queued
 *    server-side ad break never plays audibly through desktop speakers.
 *
 * Never blocks song audio CDNs, Widevine DRM licenses, `open.spotify.com` scripts, or auth.
 */
object CdpAdBlock {
    /**
     * Ad audio asset URLs fulfilled with a valid 32s silent MP3 via CDP `Fetch.fulfillRequest`
     * instead of `BlockedByClient`. Played silently at 16x (with `playbackRate` spoofed to `1.0`
     * for Harmony's tracker) so Harmony fires `STARTED_PLAYING`, `PLAYED_THRESHOLD_REACHED`, and
     * `PROGRESS` within ~2s and advances natively instead of freezing for 60s.
     */
    val SPOTIFY_SILENT_AUDIO_AD_URLS: List<String> = listOf(
        "*://adstudio-assets.scdn.co/*",
        "*://*.adstudio-assets.scdn.co/*",
        "*://*.scdn.co/mp3-ad/*",
        "*://scdn.co/mp3-ad/*",
        "*://*.spotify.com/audio-ads/*",
    )

    /**
     * Strict Chromium `Network.setBlockedURLs` & `Fetch.enable` rules derived from uBlock Origin
     * uAssets + EasyList/EasyPrivacy.
     *
     * IMPORTANT: Never include bare apex/wildcard patterns for shared Spotify CDN hosts
     * (`spotifycdn.com`, `scdn.co`, `spotify.com`) because `open.spotifycdn.com` serves the Web
     * Player JS/CSS bundle and `encore.scdn.co` / `i.scdn.co` serve fonts & cover art. Path-scoped
     * rules (`/mp3-ad/`, `/cdn/js/retargeting-pixels*`, `/ads/`, `/sponsorships/`) are safe.
     */
    val SPOTIFY_AD_BLOCKED_URLS: List<String> = listOf(
        "*://adstudio-assets.scdn.co/*",
        "*://*.adstudio-assets.scdn.co/*",
        "*://*.scdn.co/mp3-ad/*",
        "*://scdn.co/mp3-ad/*",
        "*://*.doubleclick.net/*",
        "*://doubleclick.net/*",
        "*://*.googlesyndication.com/*",
        "*://googlesyndication.com/*",
        "*://*.googleadservices.com/*",
        "*://googleadservices.com/*",
        "*://*.2mdn.net/*",
        "*://2mdn.net/*",
        "*://*.adxcel.com/*",
        "*://adxcel.com/*",
        "*://*.amillionads.com/*",
        "*://amillionads.com/*",
        "*://imasdk.googleapis.com/*",
        "*://*.moatads.com/*",
        "*://*.adsafeprotected.com/*",
        "*://adeventtracker.spotify.com/*",
        "*://aet.spotify.com/*",
        "*://*.aet.spotify.com/*",
        "*://*.spotify.com/ads/*",
        "*://*.spotify.com/sponsorships/*",
        "*://*.spotify.com/leavebehinds/*",
        "*://*.spotify.com/sponsoredplaylist/*",
        "*://*.spotify.com/ad-logic/flashcards*",
        "*://*.spotify.com/ad-logic/v1/ads*",
        "*://*.spotify.com/ad-logic/v2/ads*",
        "*://*.spotify.com/ad-logic/v1/slots*",
        "*://*.spotify.com/ad-logic/v2/slots*",
        "*://*.spotify.com/audio-ads/*",
        "*://*.googletagmanager.com/*",
        "*://googletagmanager.com/*",
        "*://*.google-analytics.com/*",
        "*://google-analytics.com/*",
        "*://*.scorecardresearch.com/*",
        "*://scorecardresearch.com/*",
        "*://*.fastly-insights.com/*",
        "*://fastly-insights.com/*",
        "*://*.spotifycdn.com/cdn/js/retargeting-pixels*",
        "*://spotifycdn.com/cdn/js/retargeting-pixels*",
    )

    /**
     * Patterns safe for Chromium's `Network.setBlockedURLs`: excludes [SPOTIFY_SILENT_AUDIO_AD_URLS]
     * so `Fetch.requestPaused` can fulfill ad MP3s with silent audio rather than triggering a fatal
     * media element error that locks Spotify TV at 0:00.
     */
    val SPOTIFY_NETWORK_BLOCKED_URLS: List<String> =
        SPOTIFY_AD_BLOCKED_URLS.filterNot { it in SPOTIFY_SILENT_AUDIO_AD_URLS }

    val YTM_AD_BLOCKED_URLS: List<String> = listOf(
        "*://*.doubleclick.net/*",
        "*://doubleclick.net/*",
        "*://*.googlesyndication.com/*",
        "*://googlesyndication.com/*",
        "*://*.googleadservices.com/*",
        "*://googleadservices.com/*",
        "*://*.2mdn.net/*",
        "*://2mdn.net/*",
        "*://*.youtube.com/api/stats/ads*",
        "*://*.youtube.com/pagead/*",
        "*://*.youtube.com/ptracking*",
        "*://*.youtube.com/get_midroll_*",
        "*://*.youtube.com/youtubei/v1/log_event*",
    )

    private val spotifyBlockedRegexes: List<Regex> by lazy {
        SPOTIFY_AD_BLOCKED_URLS.map(CdpHostSupport::wildcardPatternToRegex)
    }

    private val silentAudioAdRegexes: List<Regex> by lazy {
        SPOTIFY_SILENT_AUDIO_AD_URLS.map(CdpHostSupport::wildcardPatternToRegex)
    }

    /**
     * 445 valid silent MPEG-2.5 Layer III frames (8 kHz, 8 kbps, mono, 72 bytes / 72 ms each =
     * 32.04s of digital silence in 32,040 bytes). Covers 15s-30s Spotify ads and completes in ~2s
     * at Chromium's 16x playbackRate so Harmony reports full `msPlayed` to Spotify's backend.
     */
    private const val SILENT_MP3_FRAME_BYTES: Int = 72
    private const val SILENT_MP3_FRAME_COUNT: Int = 900
    internal const val SILENT_MP3_BYTE_LENGTH: Int = SILENT_MP3_FRAME_BYTES * SILENT_MP3_FRAME_COUNT
    internal val SILENT_MP3_BASE64: String by lazy {
        val frame = ByteArray(SILENT_MP3_FRAME_BYTES)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xE3.toByte()
        frame[2] = 0x18.toByte()
        frame[3] = 0xC4.toByte()
        val combined = ByteArray(SILENT_MP3_BYTE_LENGTH)
        for (i in 0 until SILENT_MP3_FRAME_COUNT) {
            System.arraycopy(frame, 0, combined, i * SILENT_MP3_FRAME_BYTES, SILENT_MP3_FRAME_BYTES)
        }
        Base64.getEncoder().encodeToString(combined)
    }

    val SPOTIFY_DOCUMENT_START_SCRIPT: String
        get() = CdpAdBlockScript.SPOTIFY_DOCUMENT_START_SCRIPT

    fun isSilentAudioAdUrl(url: String, blocking: Boolean = AdBlock.active.value): Boolean {
        if (!blocking || url.isBlank()) return false
        return silentAudioAdRegexes.any { it.matches(url) }
    }

    fun isBlockedSpotifyAdUrl(url: String, blocking: Boolean = AdBlock.active.value): Boolean {
        if (!blocking || url.isBlank()) return false
        if (AdBlock.isBlocked(url)) return true
        return spotifyBlockedRegexes.any { it.matches(url) }
    }

    internal fun buildFetchReply(
        cmdId: Int,
        requestId: String,
        url: String,
        method: String,
        blocking: Boolean = AdBlock.active.value,
        onAdBlocked: ((String) -> Unit)? = null,
    ): String {
        val quotedId = Json.encodeToString(String.serializer(), requestId)
        if (isSilentAudioAdUrl(url, blocking)) {
            onAdBlocked?.invoke(url)
            if (method.equals("OPTIONS", ignoreCase = true)) {
                return """{"id":$cmdId,"method":"Fetch.fulfillRequest","params":{"requestId":$quotedId,"responseCode":204,"responseHeaders":[{"name":"Access-Control-Allow-Origin","value":"*"},{"name":"Access-Control-Allow-Methods","value":"GET, HEAD, OPTIONS"},{"name":"Access-Control-Allow-Headers","value":"*"}]}}"""
            }
            val bodyJson = if (method.equals("HEAD", ignoreCase = true)) "" else ""","body":"$SILENT_MP3_BASE64""""
            return """{"id":$cmdId,"method":"Fetch.fulfillRequest","params":{"requestId":$quotedId,"responseCode":200,"responseHeaders":[{"name":"Content-Type","value":"audio/mpeg"},{"name":"Content-Length","value":"$SILENT_MP3_BYTE_LENGTH"},{"name":"Access-Control-Allow-Origin","value":"*"},{"name":"Accept-Ranges","value":"bytes"},{"name":"Cache-Control","value":"no-store"}]$bodyJson}}"""
        }
        if (isBlockedSpotifyAdUrl(url, blocking)) {
            onAdBlocked?.invoke(url)
            return """{"id":$cmdId,"method":"Fetch.failRequest","params":{"requestId":$quotedId,"errorReason":"BlockedByClient"}}"""
        }
        return """{"id":$cmdId,"method":"Fetch.continueRequest","params":{"requestId":$quotedId}}"""
    }
}
