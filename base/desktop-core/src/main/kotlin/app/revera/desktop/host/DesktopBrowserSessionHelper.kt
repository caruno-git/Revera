/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.awt.Desktop
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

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

class DesktopBrowserLoginServer(
    private val logger: DesktopLogger? = null,
    private val onCookiesSubmitted: (DesktopAccountMode, List<PassCookie>) -> Unit,
) : Closeable {
    constructor(
        logger: DesktopLogger? = null,
        onSpotifyCookiesSubmitted: (List<PassCookie>) -> Unit,
    ) : this(
        logger = logger,
        onCookiesSubmitted = { _, cookies -> onSpotifyCookiesSubmitted(cookies) },
    )

    private val lock = Any()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var activePort: Int = 0
    private var activeHost: String = "127.0.0.1"
    @Volatile private var activeMode: DesktopAccountMode = DesktopAccountMode.SPOTIFY

    fun start(mode: DesktopAccountMode = DesktopAccountMode.SPOTIFY): String {
        synchronized(lock) {
            activeMode = mode
            if (running.get() && activePort > 0) {
                return buildUrl(activeHost, activePort, mode)
            }
            stopLocked()
            val loopback = InetAddress.getLoopbackAddress()
            val socket = ServerSocket(0, 8, loopback).apply {
                reuseAddress = true
                soTimeout = 500
            }
            activeHost = loopback.hostAddress
            activePort = socket.localPort
            serverSocket = socket
            running.set(true)
            val thread = Thread({ serveLoop(socket) }, "revera-browser-login-helper").apply {
                isDaemon = true
                start()
            }
            acceptThread = thread
            return buildUrl(activeHost, activePort, mode)
        }
    }

    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    override fun close() {
        stop()
    }

    private fun stopLocked() {
        running.set(false)
        activePort = 0
        try {
            serverSocket?.close()
        } catch (_: IOException) {
            // Socket already closed.
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun serveLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                continue
            }
            try {
                client.soTimeout = 4_000
                handleClient(client)
            } catch (e: IOException) {
                logger?.debug(TAG, "Helper connection closed: ${e.message}")
            } finally {
                try {
                    client.close()
                } catch (_: IOException) {
                    // Best-effort client cleanup.
                }
            }
        }
    }

    private fun handleClient(client: java.net.Socket) {
        val input = client.getInputStream()
        val headerBuf = StringBuilder()
        var b: Int
        while (headerBuf.length < MAX_HEADER_BYTES) {
            b = input.read()
            if (b == -1) break
            headerBuf.append(b.toChar())
            val len = headerBuf.length
            if (len >= 4 &&
                headerBuf[len - 4] == '\r' && headerBuf[len - 3] == '\n' &&
                headerBuf[len - 2] == '\r' && headerBuf[len - 1] == '\n'
            ) {
                break
            }
        }
        val lines = headerBuf.toString().split("\r\n")
        val parts = lines.firstOrNull().orEmpty().split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val fullTarget = parts.getOrNull(1).orEmpty()
        val path = fullTarget.substringBefore('?')
        val query = fullTarget.substringAfter('?', "")
        val pageMode = when {
            query.contains("provider=ytmusic", ignoreCase = true) || path.contains("ytmusic") -> DesktopAccountMode.YTMUSIC
            query.contains("provider=spotify", ignoreCase = true) -> DesktopAccountMode.SPOTIFY
            else -> activeMode
        }

        val contentLength = lines.drop(1)
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.toIntOrNull()
            ?.coerceIn(0, MAX_BODY_BYTES)
            ?: 0

        if (method == "POST" && path == "/submit") {
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBytes, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            val rawBody = String(bodyBytes, 0, read, Charsets.UTF_8)
            val fields = parseFormFields(rawBody)
            val submitMode = when (fields["provider"]?.lowercase(Locale.ROOT)) {
                "ytmusic" -> DesktopAccountMode.YTMUSIC
                "spotify" -> DesktopAccountMode.SPOTIFY
                else -> pageMode
            }
            val cookieText = fields["cookie"] ?: rawBody.trim()
            val cookies = if (submitMode == DesktopAccountMode.YTMUSIC) {
                DesktopBrowserSessionHelper.parseYtmCookieInput(cookieText)
            } else {
                DesktopBrowserSessionHelper.parseSpotifyCookieInput(cookieText)
            }
            if (cookies.isEmpty()) {
                val hint = if (submitMode == DesktopAccountMode.YTMUSIC) {
                    "Could not find SAPISID or __Secure-3PAPISID cookies. Copy your full Cookie header from music.youtube.com and try again."
                } else {
                    "Could not find a valid sp_dc cookie. Please check what you pasted and try again."
                }
                writeHtml(client, "400 Bad Request", buildHelperHtml(submitMode, error = hint))
                return
            }
            writeHtml(client, "200 OK", buildSuccessHtml(submitMode))
            onCookiesSubmitted(submitMode, cookies)
            stop()
            return
        }

        writeHtml(client, "200 OK", buildHelperHtml(pageMode, error = null))
    }

    private fun parseFormFields(rawBody: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (pair in rawBody.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq).trim()
            val v = pair.substring(eq + 1)
            out[k] = runCatching { URLDecoder.decode(v, Charsets.UTF_8.name()) }.getOrDefault(v)
        }
        return out
    }

    private fun writeHtml(client: java.net.Socket, status: String, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val out = client.getOutputStream()
        out.write(
            (
                "HTTP/1.1 $status\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(Charsets.UTF_8),
        )
        out.write(bytes)
        out.flush()
    }

    companion object {
        private const val TAG = "BrowserLoginServer"
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 128 * 1024

        private fun buildUrl(host: String, port: Int, mode: DesktopAccountMode): String {
            val provider = if (mode == DesktopAccountMode.YTMUSIC) "ytmusic" else "spotify"
            return URI("http", null, host, port, "/connect", "provider=$provider", null).toString()
        }

        private fun buildHelperHtml(mode: DesktopAccountMode, error: String?): String {
            val isYtm = mode == DesktopAccountMode.YTMUSIC
            val title = if (isYtm) "Connect YouTube Music to Revera Desktop" else "Connect Spotify to Revera Desktop"
            val providerValue = if (isYtm) "ytmusic" else "spotify"
            val siteUrl = if (isYtm) "https://music.youtube.com/" else "https://open.spotify.com/"
            val siteLabel = if (isYtm) "music.youtube.com" else "open.spotify.com"
            val accent = if (isYtm) "#ff3b5c" else "#1ed760"
            val step2 = if (isYtm) {
                "Press <code>F12</code> &rarr; <b>Network</b> &rarr; reload the page &rarr; click any request to <code>music.youtube.com</code> &rarr; copy the <code>Cookie:</code> request header (must include <code>SAPISID</code> or <code>__Secure-3PAPISID</code>), or export cookies as JSON."
            } else {
                "Press <code>F12</code> &rarr; <b>Application</b> (or <b>Storage</b>) &rarr; <b>Cookies</b> &rarr; <code>https://open.spotify.com</code> &rarr; copy the value of <code>sp_dc</code>."
            }
            val placeholder = if (isYtm) {
                "Paste Cookie header (with SAPISID) or Cookie-Editor JSON export..."
            } else {
                "Paste sp_dc value, Cookie header, or JSON cookie export..."
            }
            val errBanner = if (!error.isNullOrBlank()) """<div class="err">$error</div>""" else ""
            return """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Revera Desktop — $title</title>
<style>
body{margin:0;background:#08080c;color:#f5f5f7;font-family:system-ui,-apple-system,Segoe UI,sans-serif;display:flex;justify-content:center;padding:40px 20px}
.card{max-width:580px;width:100%;background:#13131b;border:1px solid #262634;border-radius:18px;padding:30px;box-sizing:border-box;box-shadow:0 24px 60px rgba(0,0,0,.55)}
h1{margin:0 0 8px;font-size:22px;letter-spacing:-.3px}p,li{color:#b8b8c8;font-size:14px;line-height:1.58}
ol{padding-left:20px}code{background:#1e1e2b;padding:2px 6px;border-radius:6px;color:$accent}
textarea{width:100%;min-height:92px;box-sizing:border-box;background:#0b0b11;color:#fff;border:1px solid #2e2e40;border-radius:10px;padding:12px;font-family:monospace;font-size:13px;resize:vertical}
.row{display:flex;gap:10px;margin-top:14px;flex-wrap:wrap;align-items:center}
.btn{display:inline-block;border:0;border-radius:999px;padding:10px 18px;font-weight:700;font-size:14px;cursor:pointer;text-decoration:none}
.primary{background:$accent;color:#08100a}.secondary{background:#232332;color:#f5f5f7}
.err{background:#3a161b;border:1px solid #8a2c38;color:#ffd0d6;padding:10px 12px;border-radius:10px;margin-bottom:14px;font-size:13px}
</style></head><body><div class="card">
<h1>$title</h1>
<p>Works with any browser (Firefox, Edge, Chrome, Brave, Safari, Zen). Revera runs purely over HTTPS with zero background browser RAM. Session stays strictly on this PC.</p>
$errBanner
<ol>
<li>Open <a class="secondary btn" style="padding:4px 12px;font-size:12px" href="$siteUrl" target="_blank" rel="noopener">$siteLabel</a> and sign in.</li>
<li>$step2</li>
<li>Paste it below and click <b>Send to Revera</b>.</li>
</ol>
<form method="POST" action="/submit">
<input type="hidden" name="provider" value="$providerValue">
<textarea name="cookie" placeholder="$placeholder" required></textarea>
<div class="row"><button type="submit" class="btn primary">Send to Revera</button></div>
</form></div></body></html>"""
        }

        private fun buildSuccessHtml(mode: DesktopAccountMode): String {
            val label = if (mode == DesktopAccountMode.YTMUSIC) "YouTube Music" else "Spotify"
            return """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Revera Desktop — Connected</title>
<style>
body{margin:0;background:#0a0a0f;color:#f5f5f7;font-family:system-ui,-apple-system,Segoe UI,sans-serif;display:flex;justify-content:center;align-items:center;min-height:100vh}
.card{max-width:440px;background:#14141c;border:1px solid #1ed76066;border-radius:16px;padding:28px;text-align:center}
h1{color:#1ed760;margin:0 0 10px;font-size:22px}p{color:#c6c6d4;font-size:14px;line-height:1.5}
</style></head><body><div class="card">
<h1>Session Received</h1>
<p>Revera Desktop is connecting your $label session directly over HTTPS now. You can safely close this browser tab.</p>
</div></body></html>"""
        }
    }
}
