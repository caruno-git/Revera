/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal object DesktopLibrespotNative {
    private val jniReady: Boolean = probeJniAvailability()

    val isAvailable: Boolean
        get() = jniReady

    private external fun connectCachedNative(cacheDir: String): String?

    private external fun connectAccessTokenNative(cacheDir: String, accessToken: String): String?

    private external fun statusNative(cacheDir: String): String?

    private external fun disconnectNative(cacheDir: String, clearSaved: Boolean)

    private external fun openTrackNative(trackUri: String, preferredBitrateKbps: Int): Long

    private external fun lastErrorNative(): String?

    private fun probeJniAvailability(): Boolean {
        if (!NativeDesktopDecoder.isAvailable) return false
        return try {
            lastErrorNative()
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun connectCached(cacheDir: String): String? =
        if (jniReady) runCatching { connectCachedNative(cacheDir) }.getOrNull() else null

    fun connectAccessToken(cacheDir: String, accessToken: String): String? =
        if (jniReady) runCatching { connectAccessTokenNative(cacheDir, accessToken) }.getOrNull() else null

    fun status(cacheDir: String): String? =
        if (jniReady) runCatching { statusNative(cacheDir) }.getOrNull() else null

    fun disconnect(cacheDir: String, clearSaved: Boolean) {
        if (!jniReady) return
        runCatching { disconnectNative(cacheDir, clearSaved) }
    }

    fun openTrack(trackUri: String, preferredBitrateKbps: Int): Long =
        if (jniReady) runCatching { openTrackNative(trackUri, preferredBitrateKbps) }.getOrDefault(-1L) else -1L

    fun lastError(): String =
        if (jniReady) runCatching { lastErrorNative().orEmpty() }.getOrDefault("") else "Native librespot library unavailable"
}

internal interface DesktopLibrespotBackend {
    val isAvailable: Boolean

    fun connectCached(cacheDir: String): String?

    fun connectAccessToken(cacheDir: String, accessToken: String): String?

    fun status(cacheDir: String): String?

    fun disconnect(cacheDir: String, clearSaved: Boolean)

    fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder?

    fun lastError(): String
}

private object NativeLibrespotBackend : DesktopLibrespotBackend {
    override val isAvailable: Boolean
        get() = DesktopLibrespotNative.isAvailable

    override fun connectCached(cacheDir: String): String? = DesktopLibrespotNative.connectCached(cacheDir)

    override fun connectAccessToken(cacheDir: String, accessToken: String): String? =
        DesktopLibrespotNative.connectAccessToken(cacheDir, accessToken)

    override fun status(cacheDir: String): String? = DesktopLibrespotNative.status(cacheDir)

    override fun disconnect(cacheDir: String, clearSaved: Boolean) =
        DesktopLibrespotNative.disconnect(cacheDir, clearSaved)

    override fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder? {
        val handle = DesktopLibrespotNative.openTrack(trackUri, preferredBitrateKbps)
        if (handle <= 0L) return null
        return NativeDesktopDecoder.wrapHandle(
            handle = handle,
            container = "ogg",
            backendLabel = "Spotify Native (librespot)",
        )
    }

    override fun lastError(): String = DesktopLibrespotNative.lastError()
}

/**
 * Manages Revera Desktop's built-in Rust `librespot` Spotify Premium audio engine.
 *
 * Uses OAuth PKCE once (persisting reusable credentials in `dataDir/librespot`) and streams
 * 320/160/96 kbps Ogg Vorbis directly from Spotify's CDN into the native Symphonia + 32-bit DSP
 * pipeline with ~15 MB RAM and zero browser/WebView dependencies. Free accounts automatically
 * bypass `librespot` and play via extensions or the built-in YouTube/HLS/SoundCloud engine.
 */
class DesktopLibrespotService internal constructor(
    paths: DesktopPaths,
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val backend: DesktopLibrespotBackend = NativeLibrespotBackend,
    private val tokenUrl: String = SPOTIFY_TOKEN_URL,
    private val callbackPort: Int = OAUTH_CALLBACK_PORT,
) : Closeable {
    constructor(
        paths: DesktopPaths,
        httpClient: OkHttpClient,
        logger: DesktopLogger,
    ) : this(paths = paths, httpClient = httpClient, logger = logger, backend = NativeLibrespotBackend)

    private val cacheDir: File = File(paths.dataDir, "librespot")
    private val lock = Mutex()
    private val closed = AtomicBoolean(false)
    private val activeServer = AtomicReference<ServerSocket?>(null)
    private val authCancelled = AtomicBoolean(false)

    private val _status = MutableStateFlow(initialStatus())
    val status: StateFlow<DesktopLibrespotStatus> = _status.asStateFlow()

    val isPremiumReady: Boolean
        get() = _status.value.isPremiumReady

    private fun initialStatus(): DesktopLibrespotStatus {
        if (!backend.isAvailable) {
            return DesktopLibrespotStatus(nativeAvailable = false)
        }
        val raw = backend.status(cacheDir.absolutePath)
        return parseStatus(raw, nativeAvailable = true)
    }

    suspend fun tryConnectCached(): DesktopLibrespotStatus = lock.withLock {
        if (closed.get() || !backend.isAvailable) return@withLock _status.value
        val current = _status.value
        if (current.connected) return@withLock current
        val result = withContext(Dispatchers.IO) {
            cacheDir.mkdirs()
            val raw = backend.connectCached(cacheDir.absolutePath)
            parseStatus(raw, nativeAvailable = true)
        }
        _status.value = result
        if (result.connected) {
            logger.info(TAG, "librespot auto-connected (premium=${result.premium}, user=${result.username})")
        }
        result
    }

    suspend fun authorizeInteractive(openUrl: (String) -> Boolean): DesktopLibrespotStatus = lock.withLock {
        if (closed.get()) return@withLock _status.value
        if (!backend.isAvailable) {
            val unavailable = DesktopLibrespotStatus(
                nativeAvailable = false,
                lastError = "Native orpheon_audio library does not include librespot on this platform.",
            )
            _status.value = unavailable
            return@withLock unavailable
        }
        authCancelled.set(false)
        _status.value = _status.value.copy(authorizing = true, lastError = null)
        try {
            val pkce = generatePkcePair()
            val redirectUri = HttpUrl.Builder()
                .scheme("http")
                .host(InetAddress.getLoopbackAddress().hostAddress)
                .port(callbackPort)
                .encodedPath(OAUTH_CALLBACK_PATH)
                .build()
                .toString()
            val authUrl = buildAuthorizeUrl(redirectUri, pkce.challenge)
            val connected = withContext(Dispatchers.IO) {
                awaitAndCompleteOAuth(callbackPort, pkce.verifier, redirectUri) {
                    if (!openUrl(authUrl)) {
                        logger.warn(TAG, "Could not auto-open browser for Spotify 320 kbps login: $authUrl")
                    }
                }
            }
            if (connected == null) {
                val cancelled = _status.value.copy(
                    authorizing = false,
                    lastError = if (authCancelled.get()) null else "Spotify 320 kbps authorization timed out.",
                )
                _status.value = cancelled
                return@withLock cancelled
            }
            _status.value = connected
            if (connected.connected) {
                logger.info(TAG, "librespot authorized (premium=${connected.premium}, user=${connected.username})")
            } else {
                logger.warn(TAG, "librespot connect failed: ${connected.lastError ?: "unknown error"}")
            }
            connected
        } catch (e: CancellationException) {
            cancelAuth()
            _status.value = _status.value.copy(authorizing = false)
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "librespot authorization failed: ${e.message}", e)
            val err = _status.value.copy(
                authorizing = false,
                lastError = e.message?.takeIf { it.isNotBlank() } ?: "Spotify 320 kbps authorization failed.",
            )
            _status.value = err
            err
        }
    }

    fun cancelAuth() {
        authCancelled.set(true)
        activeServer.getAndSet(null)?.let { runCatching { it.close() } }
        if (_status.value.authorizing) {
            _status.value = _status.value.copy(authorizing = false)
        }
    }

    suspend fun connectWithAccessToken(accessToken: String): DesktopLibrespotStatus = lock.withLock {
        if (closed.get() || !backend.isAvailable || accessToken.isBlank()) return@withLock _status.value
        val raw = withContext(Dispatchers.IO) {
            cacheDir.mkdirs()
            backend.connectAccessToken(cacheDir.absolutePath, accessToken)
        }
        val parsed = parseStatus(raw, nativeAvailable = true)
        _status.value = parsed
        parsed
    }

    suspend fun disconnect(clearSaved: Boolean) = lock.withLock {
        cancelAuth()
        if (backend.isAvailable) {
            withContext(Dispatchers.IO) { backend.disconnect(cacheDir.absolutePath, clearSaved) }
        }
        _status.value = DesktopLibrespotStatus(
            nativeAvailable = backend.isAvailable,
            hasSavedCredentials = !clearSaved && hasSavedCredentialsFile(),
        )
    }

    fun openTrackDecoder(
        trackUri: String,
        quality: DesktopAudioQuality,
        dataSaver: Boolean,
    ): PcmAudioDecoder {
        if (!isPremiumReady) {
            throw IOException("librespot session is not ready for Premium playback")
        }
        val targetBitrate = resolveTargetBitrateKbps(quality, dataSaver)
        val decoder = backend.openTrackDecoder(trackUri, targetBitrate)
        if (decoder != null) return decoder
        val err = backend.lastError().ifBlank { "librespot open track failed" }
        if (err.contains("PREMIUM_REQUIRED", ignoreCase = true)) {
            _status.value = _status.value.copy(premium = false, lastError = err)
        } else if (err.contains("NOT_CONNECTED", ignoreCase = true) || err.contains("SESSION_CLOSED", ignoreCase = true)) {
            _status.value = _status.value.copy(connected = false, lastError = err)
        }
        throw IOException("librespot failed for $trackUri: $err")
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelAuth()
        if (backend.isAvailable) {
            runCatching { backend.disconnect(cacheDir.absolutePath, clearSaved = false) }
        }
    }

    private fun hasSavedCredentialsFile(): Boolean =
        File(File(cacheDir, "creds"), "credentials.json").isFile

    private fun awaitAndCompleteOAuth(
        port: Int,
        verifier: String,
        redirectUri: String,
        onListening: () -> Unit,
    ): DesktopLibrespotStatus? {
        val server = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1")).apply {
            reuseAddress = true
            soTimeout = 500
        }
        activeServer.getAndSet(server)?.let { runCatching { it.close() } }
        val deadlineMs = System.currentTimeMillis() + OAUTH_TIMEOUT_MS
        try {
            onListening()
            while (!authCancelled.get() && !closed.get() && System.currentTimeMillis() < deadlineMs) {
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
                        cacheDir.mkdirs()
                        val raw = backend.connectAccessToken(cacheDir.absolutePath, accessToken)
                        parseStatus(raw, nativeAvailable = true)
                    } catch (e: Exception) {
                        val msg = e.message?.takeIf { it.isNotBlank() } ?: "Spotify connection failed."
                        writeCallbackResponse(client, ok = false, detail = msg)
                        throw e
                    }
                    val detail = when {
                        result.isPremiumReady -> "Direct Spotify 320 kbps audio is linked (${result.username}). You can close this tab and return to Revera."
                        result.connected && !result.premium -> "Spotify Free account linked (${result.username}). Revera will play via Lossless / SoundCloud / YouTube Music."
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

    private fun writeEmptyNotFound(client: java.net.Socket) {
        runCatching {
            val out = client.getOutputStream()
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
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

    private fun parseStatus(raw: String?, nativeAvailable: Boolean): DesktopLibrespotStatus {
        if (raw.isNullOrBlank()) {
            val fallbackError = backend.lastError().takeIf { it.isNotBlank() }
                ?: if (nativeAvailable) "Native librespot returned an empty response." else null
            return DesktopLibrespotStatus(
                nativeAvailable = nativeAvailable,
                hasSavedCredentials = hasSavedCredentialsFile(),
                lastError = fallbackError,
            )
        }
        return runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject
            DesktopLibrespotStatus(
                nativeAvailable = nativeAvailable,
                connected = (obj?.get("connected") as? JsonPrimitive)?.booleanOrNull == true,
                premium = (obj?.get("premium") as? JsonPrimitive)?.booleanOrNull == true,
                username = (obj?.get("username") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                hasSavedCredentials = (obj?.get("hasSavedCredentials") as? JsonPrimitive)?.booleanOrNull
                    ?: hasSavedCredentialsFile(),
                authorizing = false,
                lastError = (obj?.get("error") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
            )
        }.getOrElse {
            DesktopLibrespotStatus(
                nativeAvailable = nativeAvailable,
                hasSavedCredentials = hasSavedCredentialsFile(),
                lastError = it.message,
            )
        }
    }

    private data class PkcePair(val verifier: String, val challenge: String)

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

    private fun writeCallbackResponse(client: java.net.Socket, ok: Boolean, detail: String) {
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
        const val PROVIDER_ID = "revera.builtin.spotify.librespot"
        const val URI_SCHEME = "librespot://"
        private const val SPOTIFY_CLIENT_ID = "65b708073fc0480ea92a077233ca87bd"
        private const val SPOTIFY_AUTHORIZE_URL = "https://accounts.spotify.com/authorize"
        private const val SPOTIFY_TOKEN_URL = "https://accounts.spotify.com/api/token"
        private const val OAUTH_CALLBACK_PORT = 8898
        private const val OAUTH_CALLBACK_PATH = "/login"
        private const val OAUTH_TIMEOUT_MS = 180_000L
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun resolveTargetBitrateKbps(quality: DesktopAudioQuality, dataSaver: Boolean): Int = when {
            dataSaver || quality == DesktopAudioQuality.LOW -> 96
            quality == DesktopAudioQuality.NORMAL -> 160
            else -> 320
        }

        internal fun extractQueryParam(rawPath: String, name: String): String? {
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
