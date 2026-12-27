/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Handles Spotify OAuth PKCE authorization and the temporary loopback HTTP callback server
 * for [DesktopLibrespotService].
 */
internal class DesktopLibrespotOAuthFlow(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val tokenUrl: String = SPOTIFY_TOKEN_URL,
    private val callbackPort: Int = OAUTH_CALLBACK_PORT,
) {
    private data class PkcePair(val verifier: String, val challenge: String)

    private val activeServer = AtomicReference<ServerSocket?>(null)
    private val authCancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = authCancelled.get()

    fun resetCancellation() {
        authCancelled.set(false)
    }

    fun cancel() {
        authCancelled.set(true)
        activeServer.getAndSet(null)?.let { runCatching { it.close() } }
    }

    fun executeBlocking(
        isClosed: () -> Boolean,
        openUrl: (String) -> Boolean,
        connectWithToken: (String) -> DesktopLibrespotStatus,
    ): DesktopLibrespotStatus? {
        val pkce = generatePkcePair()
        val redirectUri = HttpUrl.Builder()
            .scheme("http")
            .host(InetAddress.getLoopbackAddress().hostAddress)
            .port(callbackPort)
            .encodedPath(OAUTH_CALLBACK_PATH)
            .build()
            .toString()
        val authUrl = buildAuthorizeUrl(redirectUri, pkce.challenge)
        return awaitAndCompleteOAuth(
            verifier = pkce.verifier,
            redirectUri = redirectUri,
            isClosed = isClosed,
            onListening = {
                if (!openUrl(authUrl)) {
                    logger.warn(TAG, "Could not auto-open browser for Spotify 320 kbps login: $authUrl")
                }
            },
            connectWithToken = connectWithToken,
        )
    }

    private fun awaitAndCompleteOAuth(
        verifier: String,
        redirectUri: String,
        isClosed: () -> Boolean,
        onListening: () -> Unit,
        connectWithToken: (String) -> DesktopLibrespotStatus,
    ): DesktopLibrespotStatus? {
        val server = ServerSocket(callbackPort, 8, InetAddress.getByName("127.0.0.1")).apply {
            reuseAddress = true
            soTimeout = 500
        }
        activeServer.getAndSet(server)?.let { runCatching { it.close() } }
        val deadlineMs = System.currentTimeMillis() + OAUTH_TIMEOUT_MS
        try {
            onListening()
            while (!authCancelled.get() && !isClosed() && System.currentTimeMillis() < deadlineMs) {
                val socket = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    return null
                }
                socket.use { client ->
                    client.soTimeout = 3_000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                    val requestLine = reader.readLine().orEmpty()
                    val path = requestLine.split(' ').getOrNull(1).orEmpty()
                    if (path.startsWith("/favicon")) {
                        writeEmptyNotFound(client)
                        return@use
                    }
                    val code = extractQueryParam(path, "code")
                    val error = extractQueryParam(path, "error")
                    if (code.isNullOrBlank()) {
                        writeCallbackResponse(client, ok = false, detail = error ?: "cancelled")
                        if (!error.isNullOrBlank()) throw IOException("Spotify authorization rejected: $error")
                        return@use
                    }
                    val result = try {
                        val accessToken = exchangeCodeForToken(code, verifier, redirectUri)
                        connectWithToken(accessToken)
                    } catch (e: Exception) {
                        val msg = e.message?.takeIf { it.isNotBlank() } ?: "Spotify connection failed."
                        writeCallbackResponse(client, ok = false, detail = msg)
                        throw e
                    }
                    val detail = when {
                        result.isPremiumReady ->
                            "Direct Spotify 320 kbps audio is linked (${result.username}). You can close this tab and return to Revera."
                        result.connected && !result.premium ->
                            "Spotify Free account linked (${result.username}). Revera will play via Lossless / SoundCloud / YouTube Music."
                        else -> result.lastError ?: "Spotify Access Point connection failed."
                    }
                    writeCallbackResponse(client, ok = result.connected, detail = detail)
                    return result
                }
            }
            return null
        } finally {
            activeServer.compareAndSet(server, null)
            runCatching { server.close() }
        }
    }

    private fun exchangeCodeForToken(code: String, verifier: String, redirectUri: String): String {
        val body = FormBody.Builder()
            .add("client_id", SPOTIFY_CLIENT_ID)
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", verifier)
            .build()
        val req = Request.Builder()
            .url(tokenUrl)
            .post(body)
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("Spotify OAuth token exchange HTTP ${resp.code}: ${raw.take(180)}")
            }
            val obj = json.parseToJsonElement(raw) as? JsonObject
            val token = (obj?.get("access_token") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (token.isEmpty()) throw IOException("Spotify OAuth response did not include access_token")
            return token
        }
    }

    private fun generatePkcePair(): PkcePair {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return PkcePair(verifier = verifier, challenge = challenge)
    }

    private fun buildAuthorizeUrl(redirectUri: String, challenge: String): String =
        SPOTIFY_AUTHORIZE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", SPOTIFY_CLIENT_ID)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("scope", "streaming")
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", challenge)
            .build()
            .toString()

    private fun writeEmptyNotFound(client: Socket) {
        runCatching {
            val out = client.getOutputStream()
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
        }
    }

    private fun writeCallbackResponse(client: Socket, ok: Boolean, detail: String) {
        val title = if (ok) "Revera Connected" else "Authorization Failed"
        val escaped = detail.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val html = "<!doctype html><html><head><meta charset='utf-8'><title>$title</title></head>" +
            "<body style='background:#0f0f13;color:#f3f3f7;font-family:system-ui,sans-serif;display:flex;" +
            "align-items:center;justify-content:center;min-height:100vh;margin:0'>" +
            "<div style='max-width:420px;padding:28px;border-radius:16px;background:#191922;border:1px solid #2b2b38'>" +
            "<h2 style='margin:0 0 10px'>$title</h2><p style='margin:0;color:#b8b8c8;line-height:1.5'>$escaped</p>" +
            "</div></body></html>"
        val htmlBytes = html.toByteArray(StandardCharsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${htmlBytes.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            val out = client.getOutputStream()
            out.write(headers.toByteArray(StandardCharsets.US_ASCII))
            out.write(htmlBytes)
            out.flush()
        }
    }

    companion object {
        private const val TAG = "DesktopLibrespot"
        private const val SPOTIFY_CLIENT_ID = "65b708073fc0480ea92a077233ca87bd"
        private const val SPOTIFY_AUTHORIZE_URL = "https://accounts.spotify.com/authorize"
        const val SPOTIFY_TOKEN_URL = "https://accounts.spotify.com/api/token"
        const val OAUTH_CALLBACK_PORT = 8898
        private const val OAUTH_CALLBACK_PATH = "/login"
        private const val OAUTH_TIMEOUT_MS = 180_000L
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun extractQueryParam(rawPath: String, name: String): String? {
            val query = rawPath.substringAfter('?', "").substringBefore('#')
            if (query.isEmpty()) return null
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8)
                if (key == name) {
                    return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8)
                }
            }
            return null
        }
    }
}
