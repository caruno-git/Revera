/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.audio.DesktopLibrespotOAuthFlow
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class SpotifyDesktopTokenSet(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSec: Int,
)

internal class SpotifyDesktopAuthException(
    message: String,
    val httpCode: Int? = null,
    val oauthError: String? = null,
    val isInvalidGrant: Boolean = false,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Official Spotify Desktop OAuth 2.0 PKCE authentication (`client_id = 65b708073fc0480ea92a077233ca87bd`,
 * loopback `http://127.0.0.1:8898/login`) with persistent single-owner refresh token storage.
 */
internal class DesktopSpotifyDesktopAuth(
    private val httpClient: OkHttpClient,
    private val storageFile: File,
    private val logger: DesktopLogger,
    private val clientId: String = SPOTIFY_DESKTOP_CLIENT_ID,
    private val scope: String = SPOTIFY_DESKTOP_SCOPE,
    private val authorizeUrl: String = AUTHORIZE_URL,
    private val tokenUrl: String = TOKEN_URL,
    private val callbackPort: Int = OAUTH_CALLBACK_PORT,
    private val authTimeoutMs: Long = OAUTH_TIMEOUT_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        httpClient: OkHttpClient,
        paths: DesktopPaths,
        logger: DesktopLogger,
    ) : this(
        httpClient = httpClient,
        storageFile = File(paths.dataDir, SESSION_FILE_NAME),
        logger = logger,
    )

    private val backupFile: File = File(
        storageFile.absoluteFile.parentFile ?: File("."),
        "${storageFile.name}.bak",
    )
    private val syncState: FileSyncState = syncStateForFile(storageFile)
    private val refreshMutex: Mutex = syncState.mutex
    private val lock: Any = syncState.fileLock
    private val activeServer = AtomicReference<ServerSocket?>(null)
    private val cancelled = AtomicBoolean(false)

    fun loadRefreshToken(): String? = loadStoredSession()?.refreshToken?.trim()?.takeIf { it.isNotEmpty() }

    fun saveTokenSet(tokens: SpotifyDesktopTokenSet) {
        saveTokenSetLocked(tokens)
    }

    fun clearRefreshToken() {
        synchronized(lock) {
            runCatching { Files.deleteIfExists(storageFile.toPath()) }
            runCatching { Files.deleteIfExists(backupFile.toPath()) }
        }
    }

    fun cancel() {
        cancelled.set(true)
        activeServer.getAndSet(null)?.let { runCatching { it.close() } }
    }

    suspend fun getValidTokenSet(
        forceRefresh: Boolean = false,
        minValidityMs: Long = DEFAULT_MIN_VALIDITY_MS,
    ): SpotifyDesktopTokenSet? {
        val epochBeforeLock = syncState.refreshEpoch.get()
        return refreshMutex.withLock {
            val stored = loadStoredSession() ?: return@withLock null
            val currentRefresh = stored.refreshToken.trim()
            if (currentRefresh.isEmpty()) return@withLock null

            val refreshedWhileWaiting = syncState.refreshEpoch.get() != epochBeforeLock
            val cached = stored.toValidTokenSetOrNull(clockMs(), minValidityMs)
            if (cached != null && (!forceRefresh || refreshedWhileWaiting)) {
                return@withLock cached
            }
            executeRefreshLocked(currentRefresh)
        }
    }

    suspend fun authorizeInteractive(
        onAuthUrlReady: (String) -> Unit,
    ): SpotifyDesktopTokenSet = withContext(Dispatchers.IO) {
        cancelled.set(false)
        val pkce = generatePkcePair()
        val csrfState = randomUrlToken(16)
        val server = ServerSocket(callbackPort, 8, InetAddress.getByName("127.0.0.1")).apply {
            reuseAddress = true
            soTimeout = 500
        }
        val actualPort = server.localPort
        val redirectUri = HttpUrl.Builder()
            .scheme("http")
            .host("127.0.0.1")
            .port(actualPort)
            .encodedPath(OAUTH_CALLBACK_PATH)
            .build()
            .toString()
        val fullAuthUrl = buildAuthorizeUrl(redirectUri, pkce.challenge, csrfState)

        activeServer.getAndSet(server)?.let { runCatching { it.close() } }
        val deadlineMs = clockMs() + authTimeoutMs
        try {
            onAuthUrlReady(fullAuthUrl)
            while (!cancelled.get() && clockMs() < deadlineMs) {
                val client = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (e: IOException) {
                    if (cancelled.get()) throw SpotifyDesktopAuthException("Spotify Desktop sign-in cancelled", cause = e)
                    throw SpotifyDesktopAuthException("Spotify Desktop sign-in callback listener failed: ${e.message}", cause = e)
                }
                val handled = handleCallbackSocket(client, pkce.verifier, redirectUri, csrfState)
                if (handled != null) {
                    refreshMutex.withLock {
                        saveTokenSetLocked(handled)
                        syncState.refreshEpoch.incrementAndGet()
                    }
                    return@withContext handled
                }
            }
            if (cancelled.get()) {
                throw SpotifyDesktopAuthException("Spotify Desktop sign-in cancelled")
            }
            throw SpotifyDesktopAuthException("Spotify Desktop sign-in timed out before approval")
        } finally {
            activeServer.compareAndSet(server, null)
            runCatching { server.close() }
        }
    }

    suspend fun refreshAccessToken(refreshToken: String): SpotifyDesktopTokenSet {
        val requested = refreshToken.trim()
        if (requested.isEmpty()) {
            throw SpotifyDesktopAuthException("Spotify Desktop refresh token is empty")
        }
        val epochBeforeLock = syncState.refreshEpoch.get()
        return refreshMutex.withLock {
            val stored = loadStoredSession()
            val persistedRefresh = stored?.refreshToken?.trim().orEmpty()
            val refreshedWhileWaiting = syncState.refreshEpoch.get() != epochBeforeLock
            val alreadyRotated = persistedRefresh.isNotEmpty() && persistedRefresh != requested
            if (stored != null && (refreshedWhileWaiting || alreadyRotated)) {
                stored.toValidTokenSetOrNull(clockMs(), DEFAULT_MIN_VALIDITY_MS)?.let { return@withLock it }
            }
            val effectiveRefresh = if (alreadyRotated) persistedRefresh else requested
            executeRefreshLocked(effectiveRefresh)
        }
    }

    private fun handleCallbackSocket(
        client: Socket,
        verifier: String,
        redirectUri: String,
        expectedState: String,
    ): SpotifyDesktopTokenSet? = client.use { socket ->
        socket.soTimeout = 3_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
        val requestLine = reader.readLine().orEmpty()
        val path = requestLine.split(' ').getOrNull(1).orEmpty()
        if (path.startsWith("/favicon")) {
            writeEmptyNotFound(socket)
            return null
        }
        val error = DesktopLibrespotOAuthFlow.extractQueryParam(path, "error")
        if (!error.isNullOrBlank()) {
            writeCallbackPage(socket, ok = false, detail = "Spotify authorization rejected: $error")
            throw SpotifyDesktopAuthException("Spotify authorization rejected: $error", oauthError = error)
        }
        val returnedState = DesktopLibrespotOAuthFlow.extractQueryParam(path, "state").orEmpty()
        if (returnedState != expectedState) {
            writeCallbackPage(socket, ok = false, detail = "Security state mismatch. Please retry sign-in from Revera.")
            return null
        }
        val code = DesktopLibrespotOAuthFlow.extractQueryParam(path, "code")
        if (code.isNullOrBlank()) {
            writeCallbackPage(socket, ok = false, detail = "Missing authorization code from Spotify.")
            return null
        }
        return try {
            val tokens = exchangeCodeForTokens(code, verifier, redirectUri)
            writeCallbackPage(
                socket,
                ok = true,
                detail = "Signed in to Revera via Spotify Desktop. You can close this tab and return to Revera.",
            )
            tokens
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "Spotify Desktop token exchange failed."
            writeCallbackPage(socket, ok = false, detail = msg)
            throw e
        }
    }

    private fun exchangeCodeForTokens(
        code: String,
        verifier: String,
        redirectUri: String,
    ): SpotifyDesktopTokenSet {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", verifier)
            .build()
        val req = Request.Builder()
            .url(tokenUrl)
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                val errObj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                val oauthError = errObj?.str("error")?.trim()?.lowercase(Locale.ROOT)
                throw SpotifyDesktopAuthException(
                    message = "Spotify Desktop OAuth HTTP ${resp.code}: ${raw.take(180)}",
                    httpCode = resp.code,
                    oauthError = oauthError,
                )
            }
            val obj = json.parseToJsonElement(raw) as? JsonObject
                ?: throw SpotifyDesktopAuthException("Malformed Spotify Desktop token response", httpCode = resp.code)
            val accessToken = obj.str("access_token")?.trim().orEmpty()
            val refreshToken = obj.str("refresh_token")?.trim().orEmpty()
            if (accessToken.isBlank()) {
                throw SpotifyDesktopAuthException("Spotify Desktop token response missing access_token", httpCode = resp.code)
            }
            return SpotifyDesktopTokenSet(
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresInSec = (obj.int("expires_in") ?: 3_600).coerceAtLeast(1),
            )
        }
    }

    private suspend fun executeRefreshLocked(refreshToken: String): SpotifyDesktopTokenSet = withContext(Dispatchers.IO) {
        val body = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", clientId)
            .build()
        val req = Request.Builder()
            .url(tokenUrl)
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                val errObj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                val oauthError = errObj?.str("error")?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val isRevokedGrant = (resp.code == 400 || resp.code == 401) &&
                    (oauthError == "invalid_grant" || oauthError == "invalid_token")
                if (isRevokedGrant) {
                    clearRefreshTokenIfMatches(refreshToken)
                }
                val detail = if (oauthError.isNotEmpty()) "HTTP ${resp.code}, $oauthError" else "HTTP ${resp.code}"
                throw SpotifyDesktopAuthException(
                    message = "Spotify Desktop token refresh failed ($detail)",
                    httpCode = resp.code,
                    oauthError = oauthError.ifEmpty { null },
                    isInvalidGrant = isRevokedGrant,
                )
            }
            val obj = json.parseToJsonElement(text) as? JsonObject
                ?: throw SpotifyDesktopAuthException("Malformed Spotify Desktop refresh response", httpCode = resp.code)
            val accessToken = obj.str("access_token")?.trim().orEmpty()
            if (accessToken.isBlank()) {
                throw SpotifyDesktopAuthException("Spotify Desktop refresh returned no access_token", httpCode = resp.code)
            }
            val nextRefresh = obj.str("refresh_token")?.trim()?.takeIf { it.isNotBlank() } ?: refreshToken
            val tokenSet = SpotifyDesktopTokenSet(
                accessToken = accessToken,
                refreshToken = nextRefresh,
                expiresInSec = (obj.int("expires_in") ?: 3_600).coerceAtLeast(1),
            )
            saveTokenSetLocked(tokenSet)
            syncState.refreshEpoch.incrementAndGet()
            tokenSet
        }
    }

    private fun buildAuthorizeUrl(redirectUri: String, challenge: String, state: String): String =
        authorizeUrl.toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("scope", scope)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", challenge)
            .build()
            .toString()

    private fun loadStoredSession(): StoredDesktopSession? = synchronized(lock) {
        loadStoredSessionLocked()
    }

    private fun loadStoredSessionLocked(): StoredDesktopSession? {
        decodeSessionFile(storageFile)?.let { return it }
        return decodeSessionFile(backupFile)
    }

    private fun decodeSessionFile(file: File): StoredDesktopSession? {
        val raw = runCatching { AtomicFileStore.readTextOrNull(file) }.getOrNull() ?: return null
        if (raw.isBlank()) return null
        return runCatching {
            json.decodeFromString(StoredDesktopSession.serializer(), raw)
        }.getOrNull()?.takeIf { it.refreshToken.isNotBlank() }
    }

    private fun saveTokenSetLocked(tokens: SpotifyDesktopTokenSet) {
        val trimmedRefresh = tokens.refreshToken.trim()
        if (trimmedRefresh.isEmpty()) return
        val now = clockMs()
        val trimmedAccess = tokens.accessToken.trim()
        val expiresAtMs = if (trimmedAccess.isNotEmpty()) {
            now + tokens.expiresInSec.coerceAtLeast(1) * 1_000L
        } else {
            0L
        }
        val session = StoredDesktopSession(
            version = SCHEMA_VERSION,
            refreshToken = trimmedRefresh,
            savedAtMs = now,
            accessToken = trimmedAccess,
            accessTokenExpiresAtMs = expiresAtMs,
        )
        synchronized(lock) {
            writeStoredSessionLocked(session)
        }
    }

    private fun writeStoredSessionLocked(session: StoredDesktopSession) {
        val encoded = json.encodeToString(StoredDesktopSession.serializer(), session)
        try {
            AtomicFileStore.writeTextAtomically(storageFile, encoded)
            restrictPosixPermissionsIfSupported(storageFile)
        } catch (e: IOException) {
            logger.warn(TAG, "Failed to save Spotify Desktop session: ${e.message}", e)
            return
        }
        try {
            AtomicFileStore.writeTextAtomically(backupFile, encoded)
            restrictPosixPermissionsIfSupported(backupFile)
        } catch (e: IOException) {
            logger.debug(TAG, "Failed to update Spotify Desktop session backup: ${e.message}")
        }
    }

    private fun clearRefreshTokenIfMatches(expectedRefreshToken: String) {
        val expected = expectedRefreshToken.trim()
        if (expected.isEmpty()) return
        synchronized(lock) {
            val current = loadStoredSessionLocked()?.refreshToken?.trim().orEmpty()
            if (current.isNotEmpty() && current == expected) {
                runCatching { Files.deleteIfExists(storageFile.toPath()) }
                runCatching { Files.deleteIfExists(backupFile.toPath()) }
                logger.warn(TAG, "Cleared revoked Spotify Desktop refresh token after explicit OAuth rejection")
            }
        }
    }

    private fun StoredDesktopSession.toValidTokenSetOrNull(
        nowMs: Long,
        minValidityMs: Long,
    ): SpotifyDesktopTokenSet? {
        val refresh = refreshToken.trim()
        val access = accessToken.trim()
        if (refresh.isEmpty() || access.isEmpty()) return null
        val remainingMs = accessTokenExpiresAtMs - nowMs
        if (remainingMs < minValidityMs) return null
        return SpotifyDesktopTokenSet(
            accessToken = access,
            refreshToken = refresh,
            expiresInSec = (remainingMs / 1_000L).toInt().coerceAtLeast(1),
        )
    }

    private fun writeEmptyNotFound(client: Socket) {
        runCatching {
            val out = client.getOutputStream()
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
        }
    }

    private fun writeCallbackPage(client: Socket, ok: Boolean, detail: String) {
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

    private data class PkcePair(val verifier: String, val challenge: String)

    private fun generatePkcePair(): PkcePair {
        val verifier = randomUrlToken(32)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return PkcePair(verifier = verifier, challenge = challenge)
    }

    private fun randomUrlToken(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun restrictPosixPermissionsIfSupported(file: File) {
        runCatching {
            Files.setPosixFilePermissions(
                file.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    @Serializable
    private data class StoredDesktopSession(
        val version: Int = SCHEMA_VERSION,
        val refreshToken: String = "",
        val savedAtMs: Long = 0L,
        val accessToken: String = "",
        val accessTokenExpiresAtMs: Long = 0L,
    )

    private class FileSyncState {
        val mutex = Mutex()
        val fileLock = Any()
        val refreshEpoch = AtomicLong(0L)
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    companion object {
        private const val TAG = "SpotifyDesktopAuth"
        private const val SCHEMA_VERSION = 1
        private const val SESSION_FILE_NAME = "spotify-desktop-session.json"
        private const val DEFAULT_MIN_VALIDITY_MS = 120_000L
        private const val OAUTH_TIMEOUT_MS = 180_000L
        const val SPOTIFY_DESKTOP_CLIENT_ID = "65b708073fc0480ea92a077233ca87bd"
        const val SPOTIFY_DESKTOP_APP_VERSION = "1.3.14.3042"
        const val SPOTIFY_DESKTOP_SCOPE =
            "streaming user-read-private user-read-email playlist-read-private playlist-read-collaborative " +
                "playlist-modify-public playlist-modify-private user-library-read user-library-modify " +
                "user-follow-read user-follow-modify user-top-read user-read-recently-played " +
                "user-read-playback-state user-modify-playback-state user-read-currently-playing " +
                "user-read-playback-position ugc-image-upload app-remote-control"
        const val AUTHORIZE_URL = "https://accounts.spotify.com/authorize"
        const val TOKEN_URL = "https://accounts.spotify.com/api/token"
        const val OAUTH_CALLBACK_PORT = 8898
        private const val OAUTH_CALLBACK_PATH = "/login"
        private const val USER_AGENT = "Spotify/1.3.14.3042 Win32_x86_64/0 (PC desktop)"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
        private val syncStates = ConcurrentHashMap<String, FileSyncState>()

        private fun syncStateForFile(file: File): FileSyncState {
            val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            return syncStates.computeIfAbsent(key) { FileSyncState() }
        }
    }
}
