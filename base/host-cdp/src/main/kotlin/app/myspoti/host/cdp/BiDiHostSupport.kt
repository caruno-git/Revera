/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Pure W3C WebDriver BiDi helpers for [BiDiHost]: URL pattern translation, `RemoteValue` decoding,
 * RFC 6265 cookie construction, preload-script wrapping, and network interception replies.
 */
internal object BiDiHostSupport {
    private const val COOKIE_NAME_SEPARATORS = "()<>@,;:\\\"/[]?={}"

    fun httpBaseToSessionWsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        val wsBase = when {
            trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.substring(7)
            trimmed.startsWith("ws://", ignoreCase = true) || trimmed.startsWith("wss://", ignoreCase = true) -> trimmed
            else -> "ws://$trimmed"
        }
        return if (wsBase.endsWith("/session")) wsBase else "$wsBase/session"
    }

    /**
     * Wraps a Chromium-style document-start script into a WebDriver BiDi `script.addPreloadScript`
     * function declaration bound to a BiDi channel callback (`window.__mspHostPost`).
     */
    fun buildPreloadFunctionDeclaration(combinedScript: String): String =
        "(hostPost) => {\n" +
            "  try { window.__mspHostPost = payload => { try { hostPost(String(payload)); } catch (e) { void e; } }; } catch (e) { void e; }\n" +
            combinedScript +
            "\n}"

    /**
     * Translates a Chromium wildcard URL rule into a W3C WebDriver BiDi `network.UrlPatternPattern`
     * object, returning `null` for rules that cannot be safely expressed without over-matching.
     */
    fun wildcardToBiDiUrlPattern(pattern: String): JsonObject? {
        val trimmed = pattern.trim()
        val afterScheme = trimmed.substringAfter("://", missingDelimiterValue = "")
        if (afterScheme.isEmpty()) return null
        val slashIdx = afterScheme.indexOf('/')
        val rawHost = if (slashIdx >= 0) afterScheme.substring(0, slashIdx) else afterScheme
        val rawPath = if (slashIdx >= 0) afterScheme.substring(slashIdx) else "/*"
        if (rawHost.isEmpty()) return null
        // Skip bare wildcard-only hosts like `*://*.woff2*` (Firefox already blocks images via user.js
        // and we avoid intercepting every request on the browser).
        val cleanHost = rawHost.removePrefix("*.")
        if (cleanHost.isEmpty() || cleanHost.contains('*')) return null
        val exactHost = !rawHost.startsWith("*.")
        val normalizedPath = rawPath.replace("*", "")
        return buildJsonObject {
            put("type", "pattern")
            if (exactHost) {
                put("hostname", cleanHost.lowercase(Locale.ROOT))
            } else {
                // BiDi hostname pattern does not support leading wildcard; intercept by exact domain
                // or omit hostname only when path is uniquely scoped.
                if (normalizedPath == "/" || normalizedPath.isEmpty()) {
                    put("hostname", cleanHost.lowercase(Locale.ROOT))
                } else {
                    put("pathname", rawPath)
                }
            }
            if (exactHost && rawPath != "/*" && rawPath.isNotEmpty()) {
                put("pathname", rawPath)
            }
        }
    }

    fun buildInterceptUrlPatterns(adBlockEnabled: Boolean, lowPowerEnabled: Boolean): JsonArray {
        val rawPatterns = LinkedHashSet<String>()
        if (adBlockEnabled) {
            rawPatterns.addAll(CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS)
        }
        if (lowPowerEnabled) {
            rawPatterns.addAll(CdpHostSupport.LOW_POWER_BLOCKED_URLS)
        }
        val seen = LinkedHashSet<String>()
        val objects = ArrayList<JsonObject>()
        for (rule in rawPatterns) {
            val pat = wildcardToBiDiUrlPattern(rule) ?: continue
            val key = pat.toString()
            if (seen.add(key)) objects += pat
        }
        return buildJsonArray { objects.forEach { add(it) } }
    }

    fun buildSetCookieParams(
        name: String,
        value: String,
        domain: String,
        expiryEpochSec: Long,
    ): JsonObject? {
        val cleanName = name.trim()
        if (!isValidCookieName(cleanName) || !isValidCookieValue(value)) return null
        val cleanDomain = domain.trim()
        if (cleanDomain.isEmpty()) return null
        val hostOnly = cleanName.startsWith("__Host-", ignoreCase = true)
        val effectiveDomain = if (hostOnly) {
            val bare = cleanDomain.trimStart('.').lowercase(Locale.ROOT)
            if (bare == "spotify.com") "open.spotify.com" else bare
        } else {
            cleanDomain
        }
        return buildJsonObject {
            put(
                "cookie",
                buildJsonObject {
                    put("name", cleanName)
                    put(
                        "value",
                        buildJsonObject {
                            put("type", "string")
                            put("value", value)
                        },
                    )
                    put("domain", effectiveDomain)
                    put("path", "/")
                    put("secure", true)
                    put("expiry", expiryEpochSec)
                },
            )
        }
    }

    fun decodeRemoteValue(remote: JsonObject?): String? {
        if (remote == null) return null
        return when ((remote["type"] as? JsonPrimitive)?.contentOrNull) {
            "null", "undefined" -> null
            "string", "number", "boolean", "bigint" -> {
                val value = remote["value"] ?: return null
                (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
            }
            else -> remote["value"]?.toString()
        }
    }

    fun extractExceptionMessage(evalResult: JsonObject): String {
        val details = evalResult["exceptionDetails"] as? JsonObject
        val text = (details?.get("text") as? JsonPrimitive)?.contentOrNull
        if (!text.isNullOrBlank()) return text
        val ex = details?.get("exception") as? JsonObject
        val desc = (ex?.get("description") as? JsonPrimitive)?.contentOrNull
        return desc?.takeIf { it.isNotBlank() } ?: "WebDriver BiDi script evaluation failed"
    }

    fun buildProvideSilentMp3Params(requestId: String, method: String): JsonObject = buildJsonObject {
        put("request", requestId)
        if (method.equals("OPTIONS", ignoreCase = true)) {
            put("statusCode", 204)
            put("reasonPhrase", "No Content")
            put("headers", bidiHeaders(
                "Access-Control-Allow-Origin" to "*",
                "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                "Access-Control-Allow-Headers" to "*",
            ))
        } else {
            put("statusCode", 200)
            put("reasonPhrase", "OK")
            put("headers", bidiHeaders(
                "Content-Type" to "audio/mpeg",
                "Content-Length" to CdpAdBlock.SILENT_MP3_BYTE_LENGTH.toString(),
                "Access-Control-Allow-Origin" to "*",
                "Accept-Ranges" to "bytes",
                "Cache-Control" to "no-store",
            ))
            if (!method.equals("HEAD", ignoreCase = true)) {
                put(
                    "body",
                    buildJsonObject {
                        put("type", "base64")
                        put("value", CdpAdBlock.SILENT_MP3_BASE64)
                    },
                )
            }
        }
    }

    fun shouldBlockUrl(url: String, adBlockEnabled: Boolean, lowPowerEnabled: Boolean): Boolean {
        if (url.isBlank()) return false
        if (adBlockEnabled && CdpAdBlock.isBlockedSpotifyAdUrl(url, blocking = true)) return true
        if (lowPowerEnabled && CdpHostSupport.matchesLowPowerBlockedUrl(url)) return true
        return false
    }

    fun selectContextId(contexts: List<JsonObject>): String? {
        val preferred = contexts.firstOrNull { ctx ->
            val u = (ctx["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            u.startsWith("https://api-partner.spotify.com/tvapp") ||
                u.startsWith("https://open.spotify.com") ||
                CdpHostSupport.isBlankOrNewTabUrl(u)
        } ?: contexts.firstOrNull()
        return (preferred?.get("context") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun bidiHeaders(vararg pairs: Pair<String, String>): JsonArray = buildJsonArray {
        for ((k, v) in pairs) {
            add(
                buildJsonObject {
                    put("name", k)
                    put(
                        "value",
                        buildJsonObject {
                            put("type", "string")
                            put("value", v)
                        },
                    )
                },
            )
        }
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
