/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.awt.Desktop
import java.io.IOException
import java.net.URI
import java.util.Locale

object DesktopBrowserSessionHelper {
    private const val TAG = "BrowserSessionHelper"
    const val SPOTIFY_WEB_URL = "https://open.spotify.com/"
    const val YTM_WEB_URL = "https://music.youtube.com/"
    private const val MIN_SP_DC_LENGTH = 10

    private val json = Json { ignoreUnknownKeys = true }
    private val ALLOWED_SPOTIFY_COOKIES = setOf(
        "sp_dc",
        "sp_key",
        "sp_t",
        "sp_landing",
        "__Host-device_id",
        "sp_m",
    )
    private val REQUIRED_YTM_AUTH_COOKIES = setOf("SAPISID", "__Secure-3PAPISID")

    fun openSystemBrowser(url: String, logger: DesktopLogger? = null): Boolean {
        val trimmed = url.trim()
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            logger?.warn(TAG, "Invalid browser URL: ${e.message}")
            return false
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return false

        if (tryDesktopBrowse(uri)) return true
        return tryOsBrowserFallback(trimmed, logger)
    }

    /**
     * Parses Spotify session cookies from raw `sp_dc` token, `Cookie:` header, DevTools tab rows,
     * or Cookie-Editor JSON array/object.
     */
    fun parseSpotifyCookieInput(rawInput: String): List<PassCookie> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()

        val parsed = when {
            trimmed.startsWith("[") || trimmed.startsWith("{") -> parseJsonCookies(trimmed)
            else -> parseHeaderOrRawCookies(trimmed, ALLOWED_SPOTIFY_COOKIES, allowBareSpDc = true)
        }
        val sanitized = DesktopSessionCookieVault.sanitizeCookies(parsed)
        val filtered = sanitized.filter { it.name in ALLOWED_SPOTIFY_COOKIES && it.value.isNotBlank() }
        val spDc = filtered.firstOrNull { it.name == "sp_dc" } ?: return emptyList()
        if (spDc.value.length < MIN_SP_DC_LENGTH) return emptyList()
        return filtered
    }

    /**
     * Parses YouTube Music session cookies (`Cookie:` header, DevTools rows, or Cookie-Editor JSON).
     * Requires `SAPISID` or `__Secure-3PAPISID` so InnerTube SAPISIDHASH signing can succeed.
     */
    fun parseYtmCookieInput(rawInput: String): List<PassCookie> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()

        val parsed = when {
            trimmed.startsWith("[") || trimmed.startsWith("{") -> parseJsonCookies(trimmed)
            else -> parseHeaderOrRawCookies(trimmed, allowedNames = null, allowBareSpDc = false)
        }
        val sanitized = DesktopSessionCookieVault.sanitizeCookies(parsed)
            .filter { it.name.isNotBlank() && it.value.isNotBlank() }
        val hasAuth = sanitized.any { it.name in REQUIRED_YTM_AUTH_COOKIES && it.value.length >= 8 }
        return if (hasAuth) sanitized else emptyList()
    }

    private fun parseJsonCookies(trimmed: String): List<PassCookie> {
        val element = try {
            json.parseToJsonElement(trimmed)
        } catch (_: Exception) {
            return emptyList()
        }
        val objects: List<JsonObject> = when (element) {
            is JsonArray -> element.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(element)
            else -> emptyList()
        }
        return objects.mapNotNull { obj ->
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val value = (obj["value"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isNotEmpty() && value.isNotEmpty()) PassCookie(name, value) else null
        }
    }

    private fun parseHeaderOrRawCookies(
        trimmed: String,
        allowedNames: Set<String>?,
        allowBareSpDc: Boolean,
    ): List<PassCookie> {
        val withoutHeader = if (trimmed.startsWith("cookie:", ignoreCase = true)) {
            trimmed.substringAfter(':').trim()
        } else {
            trimmed
        }
        if (withoutHeader.isEmpty()) return emptyList()

        val extracted = ArrayList<PassCookie>()
        if (withoutHeader.contains('\t')) {
            for (line in withoutHeader.lines()) {
                val cols = line.split('\t').map { it.trim() }.filter { it.isNotEmpty() }
                if (cols.size >= 2 && (allowedNames == null || cols[0] in allowedNames)) {
                    extracted += PassCookie(cols[0], cols[1])
                }
            }
        }
        if (extracted.isEmpty() && withoutHeader.contains('=')) {
            for (segment in withoutHeader.split(';', '\n', '\r')) {
                val part = segment.trim()
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim().trim('"', '\'')
                if (name.isNotEmpty() && value.isNotEmpty() && (allowedNames == null || name in allowedNames)) {
                    extracted += PassCookie(name, value)
                }
            }
        }

        if (extracted.isNotEmpty()) return extracted
        if (!allowBareSpDc) return emptyList()

        val singleToken = withoutHeader.trim('"', '\'')
        val isTokenSafe = singleToken.length >= MIN_SP_DC_LENGTH &&
            singleToken.trimEnd('=').none { it.isWhitespace() || it == ';' || it == '=' }
        return if (isTokenSafe) listOf(PassCookie("sp_dc", singleToken)) else emptyList()
    }

    private fun tryDesktopBrowse(uri: URI): Boolean {
        if (!Desktop.isDesktopSupported()) return false
        val desktop = Desktop.getDesktop()
        if (!desktop.isSupported(Desktop.Action.BROWSE)) return false
        return try {
            desktop.browse(uri)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun tryOsBrowserFallback(url: String, logger: DesktopLogger?): Boolean {
        val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
        val cmd = when {
            os.contains("win") -> listOf("cmd.exe", "/c", "start", "", url)
            os.contains("mac") -> listOf("open", url)
            else -> listOf("xdg-open", url)
        }
        return try {
            ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
            true
        } catch (e: IOException) {
            logger?.warn(TAG, "Failed to launch OS browser via fallback: ${e.message}")
            false
        } catch (e: SecurityException) {
            logger?.warn(TAG, "Security policy blocked OS browser launch: ${e.message}")
            false
        }
    }
}
