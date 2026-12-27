/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Pure policy, cookie-sanitization, URL-matching, and target-selection helpers for [CdpHost].
 */
internal object CdpHostSupport {
    private const val COOKIE_NAME_SEPARATORS = "()<>@,;:\\\"/[]?={}"

    val LOW_POWER_BLOCKED_URLS: List<String> = listOf(
        "*://i.scdn.co/image/*",
        "*://mosaic.scdn.co/*",
        "*://image-cdn-ak.spotifycdn.com/*",
        "*://image-cdn-fa.spotifycdn.com/*",
        "*://seeded-session-images.scdn.co/*",
        "*://seed-mix-image.spotifycdn.com/*",
        "*://daily-mix.scdn.co/*",
        "*://newjams-images.scdn.co/*",
        "*://lineup-images.scdn.co/*",
        "*://charts-images.scdn.co/*",
        "*://thisis-images.spotifycdn.com/*",
        "*://wrapped-images.spotifycdn.com/*",
        "*://pickasso.spotifycdn.com/*",
        "*://canvas.scdn.co/*",
        "*://*.canvas.scdn.co/*",
        "*://canvaz.scdn.co/*",
        "*://*.canvaz.scdn.co/*",
        "*://*.sentry.io/*",
        "*://sentry.io/*",
        "*://crashdump.spotify.com/*",
        "*://pixel.spotify.com/*",
        "*://pixel-static.spotify.com/*",
        "*://adeventtracker.spotify.com/*",
        "*://*/gabo-receiver-service/*",
        "*://encore.scdn.co/fonts/*",
        "*://*.woff2*",
        "*://*.woff*",
        "*://*.ttf*",
        "*://*.otf*",
    )

    private val lowPowerBlockedRegexes: List<Regex> by lazy {
        LOW_POWER_BLOCKED_URLS.map(::wildcardPatternToRegex)
    }

    fun matchesLowPowerBlockedUrl(url: String): Boolean =
        lowPowerBlockedRegexes.any { regex -> regex.matches(url) }

    fun wildcardPatternToRegex(pattern: String): Regex {
        val sb = StringBuilder(pattern.length + 16)
        sb.append('^')
        for (ch in pattern) {
            when (ch) {
                '*' -> sb.append(".*")
                '\\', '.', '+', '?', '^', '$', '(', ')', '[', ']', '{', '}', '|' -> {
                    sb.append('\\')
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    /**
     * Builds a Chromium CDP `Network.setCookie` payload, or returns `null` when [name]/[value]
     * cannot pass RFC 6265 sanitization.
     */
    fun buildSetCookieParams(
        name: String,
        value: String,
        domain: String,
        expires: Double,
    ): JsonObject? {
        val cleanName = name.trim()
        if (!isValidCookieName(cleanName) || !isValidCookieValue(value)) return null
        val hostOnly = cleanName.startsWith("__Host-", ignoreCase = true)
        val cleanDomain = domain.trim()
        if (cleanDomain.isEmpty()) return null
        return buildJsonObject {
            put("name", cleanName)
            put("value", value)
            if (hostOnly) {
                put("url", hostCookieUrlFor(cleanDomain))
            } else {
                put("domain", cleanDomain)
            }
            put("path", "/")
            put("secure", true)
            put("expires", expires)
        }
    }

    /**
     * Selects the existing Spotify or blank page target to reuse so login and playback stay in
     * one single browser tab instead of spawning duplicate tabs.
     */
    fun selectTargetPage(targets: List<JsonObject>): JsonObject? {
        val pages = targets.filter { it["type"]?.jsonPrimitive?.contentOrNull == "page" }
        return pages.firstOrNull { target ->
            targetUrl(target).startsWith("https://api-partner.spotify.com/tvapp")
        } ?: pages.firstOrNull { target ->
            targetUrl(target).startsWith("https://open.spotify.com")
        } ?: pages.firstOrNull { target ->
            targetUrl(target).startsWith("https://accounts.spotify.com")
        } ?: pages.firstOrNull { target ->
            isBlankOrNewTabUrl(targetUrl(target))
        }
    }

    fun isBlankOrNewTabUrl(url: String): Boolean =
        url.isBlank() || url == "about:blank" ||
            url.startsWith("chrome://newtab") || url.startsWith("edge://newtab")

    fun buildCombinedDocumentScript(additionalDocumentStartScript: String?): String = buildString {
        append(CdpEmeAudioSync.DOCUMENT_START_SCRIPT)
        append('\n')
        append(CdpEmeAudioSync.LOW_POWER_SCRIPT)
        append('\n')
        append(CdpAdBlock.SPOTIFY_DOCUMENT_START_SCRIPT)
        if (!additionalDocumentStartScript.isNullOrBlank()) {
            append('\n')
            append(additionalDocumentStartScript)
        }
    }

    fun buildFetchEnableParams(): JsonObject = buildJsonObject {
        put("patterns", buildJsonArray {
            CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS.forEach { pattern ->
                add(buildJsonObject { put("urlPattern", pattern) })
            }
            add(buildJsonObject { put("urlPattern", "*/track-playback/v1/devices") })
        })
    }

    private fun targetUrl(target: JsonObject): String =
        target["url"]?.jsonPrimitive?.contentOrNull.orEmpty()

    private fun hostCookieUrlFor(domain: String): String {
        val bare = domain.trimStart('.').lowercase()
        val host = if (bare == "spotify.com") "open.spotify.com" else bare
        return "https://$host/"
    }

    private fun isValidCookieName(name: String): Boolean {
        if (name.isEmpty()) return false
        for (ch in name) {
            val code = ch.code
            if (code <= 0x20 || code >= 0x7F || ch in COOKIE_NAME_SEPARATORS) return false
        }
        return true
    }

    private fun isValidCookieValue(value: String): Boolean {
        for (ch in value) {
            if (ch == '\r' || ch == '\n' || ch == '\u0000' || ch == ';') return false
        }
        return true
    }
}
