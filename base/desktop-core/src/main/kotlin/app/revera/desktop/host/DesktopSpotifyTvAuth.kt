/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal data class SpotifyTvDeviceAuthPrompt(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val verificationUrlComplete: String,
    val expiresInSec: Int,
    val pollIntervalSec: Int,
)

internal data class SpotifyTvTokenSet(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSec: Int,
)

internal class SpotifyTvAuthException(
    message: String,
    val httpCode: Int? = null,
    val oauthError: String? = null,
    val isInvalidGrant: Boolean = false,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Handles Spotify TV (`vidaa`) OAuth 2.0 Device Code pairing (`spotify.com/pair`) and single-owner
 * token persistence so Spotify TV audio stays signed in across restarts without re-pairing.
 */
internal class DesktopSpotifyTvAuth(
    private val httpClient: OkHttpClient,
    private val storageFile: File,
    private val logger: DesktopLogger,
    private val clientId: String = DesktopSpotifyTvBridgeScript.SPOTIFY_TV_CLIENT_ID,
    private val scope: String = DesktopSpotifyTvBridgeScript.SPOTIFY_TV_SCOPE,
    private val deviceAuthorizeUrl: String = DEVICE_AUTHORIZE_URL,
    private val tokenUrl: String = TOKEN_URL,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        httpClient: OkHttpClient,
        paths: DesktopPaths,
        logger: DesktopLogger,
    ) : this(
        httpClient = httpClient,
        storageFile = File(paths.dataDir, TV_SESSION_FILE_NAME),
        logger = logger,
    )

    private val backupFile: File = File(
        storageFile.absoluteFile.parentFile ?: File("."),
        "${storageFile.name}.bak",
    )
    private val syncState: FileSyncState = syncStateForFile(storageFile)
    private val refreshMutex: Mutex = syncState.mutex
    private val lock: Any = syncState.fileLock

    fun loadRefreshToken(): String? = loadStoredSession()?.refreshToken?.trim()?.takeIf { it.isNotEmpty() }

    fun saveRefreshToken(refreshToken: String) {
        val trimmed = refreshToken.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            val existing = loadStoredSessionLocked()
            val preserveAccess = existing != null && existing.refreshToken.trim() == trimmed
            val session = StoredTvSession(
                version = SCHEMA_VERSION,
                refreshToken = trimmed,
                savedAtMs = clockMs(),
                accessToken = if (preserveAccess) existing.accessToken else "",
                accessTokenExpiresAtMs = if (preserveAccess) existing.accessTokenExpiresAtMs else 0L,
            )
            writeStoredSessionLocked(session)
        }
    }

    fun saveTokenSet(tokens: SpotifyTvTokenSet) {
        saveTokenSetLocked(tokens)
    }

    fun clearRefreshToken() {
        synchronized(lock) {
            runCatching { Files.deleteIfExists(storageFile.toPath()) }
            runCatching { Files.deleteIfExists(backupFile.toPath()) }
        }
    }

    suspend fun getValidTokenSet(
        forceRefresh: Boolean = false,
        minValidityMs: Long = DEFAULT_MIN_VALIDITY_MS,
    ): SpotifyTvTokenSet? {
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

    suspend fun getValidAccessToken(
        forceRefresh: Boolean = false,
        minValidityMs: Long = DEFAULT_MIN_VALIDITY_MS,
    ): Pair<String, Long>? {
        val tokens = getValidTokenSet(forceRefresh = forceRefresh, minValidityMs = minValidityMs) ?: return null
        val storedExpiry = loadStoredSession()
            ?.takeIf { it.accessToken.trim() == tokens.accessToken && it.accessTokenExpiresAtMs > 0L }
            ?.accessTokenExpiresAtMs
        val expiresAtMs = storedExpiry ?: (clockMs() + tokens.expiresInSec.coerceAtLeast(1) * 1_000L)
        return tokens.accessToken to expiresAtMs
    }

    suspend fun requestDeviceAuthorization(): SpotifyTvDeviceAuthPrompt = withContext(Dispatchers.IO) {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", scope)
            .build()
        val req = Request.Builder()
            .url(deviceAuthorizeUrl)
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("Spotify TV pairing init failed (HTTP ${resp.code})")
            }
            val obj = json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("Malformed Spotify TV pairing response")
            val deviceCode = obj.str("device_code").orEmpty()
            val userCode = obj.str("user_code").orEmpty()
            val verificationUrl = obj.str("verification_uri").orEmpty().ifBlank { DEFAULT_PAIR_URL }
            val verificationComplete = obj.str("verification_uri_complete").orEmpty()
                .ifBlank { "$verificationUrl?code=$userCode" }
            if (deviceCode.isBlank() || userCode.isBlank()) {
                throw IOException("Spotify TV pairing response missing code")
            }
            SpotifyTvDeviceAuthPrompt(
                deviceCode = deviceCode,
                userCode = userCode,
                verificationUrl = verificationUrl,
                verificationUrlComplete = verificationComplete,
                expiresInSec = obj.int("expires_in") ?: 1_800,
                pollIntervalSec = (obj.int("interval") ?: 5).coerceIn(2, 15),
            )
        }
    }

    suspend fun pollDeviceAuthorization(prompt: SpotifyTvDeviceAuthPrompt): SpotifyTvTokenSet {
        val deadlineMs = clockMs() + prompt.expiresInSec.coerceAtLeast(30) * 1_000L
        var intervalMs = prompt.pollIntervalSec * 1_000L
        while (clockMs() < deadlineMs) {
            delay(intervalMs)
            val outcome = pollOnce(prompt.deviceCode)
            when (outcome) {
                is PollOutcome.Approved -> {
                    refreshMutex.withLock {
                        saveTokenSetLocked(outcome.tokens)
                        syncState.refreshEpoch.incrementAndGet()
                    }
                    return outcome.tokens
                }
                PollOutcome.Pending -> Unit
                PollOutcome.SlowDown -> intervalMs = (intervalMs + 2_000L).coerceAtMost(15_000L)
                is PollOutcome.Failed -> throw IOException(outcome.message)
            }
        }
        throw IOException("Spotify TV pairing code expired before approval")
    }

    suspend fun refreshAccessToken(refreshToken: String): SpotifyTvTokenSet {
        val requested = refreshToken.trim()
        if (requested.isEmpty()) {
            throw SpotifyTvAuthException("Spotify TV refresh token is empty")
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

    private suspend fun executeRefreshLocked(refreshToken: String): SpotifyTvTokenSet = withContext(Dispatchers.IO) {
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
                throw SpotifyTvAuthException(
                    message = "Spotify TV token refresh failed ($detail)",
                    httpCode = resp.code,
                    oauthError = oauthError.ifEmpty { null },
                    isInvalidGrant = isRevokedGrant,
                )
            }
            val obj = json.parseToJsonElement(text) as? JsonObject
                ?: throw SpotifyTvAuthException("Malformed Spotify TV refresh response", httpCode = resp.code)
            val accessToken = obj.str("access_token")?.trim().orEmpty()
            if (accessToken.isBlank()) {
                throw SpotifyTvAuthException("Spotify TV refresh returned no access_token", httpCode = resp.code)
            }
            val nextRefresh = obj.str("refresh_token")?.trim()?.takeIf { it.isNotBlank() } ?: refreshToken
            val expiresInSec = (obj.int("expires_in") ?: 3_600).coerceAtLeast(1)
            val tokenSet = SpotifyTvTokenSet(
                accessToken = accessToken,
                refreshToken = nextRefresh,
                expiresInSec = expiresInSec,
            )
            saveTokenSetLocked(tokenSet)
            syncState.refreshEpoch.incrementAndGet()
            tokenSet
        }
    }

    private fun loadStoredSession(): StoredTvSession? = synchronized(lock) {
        loadStoredSessionLocked()
    }

    private fun loadStoredSessionLocked(): StoredTvSession? {
        decodeSessionFile(storageFile)?.let { return it }
        return decodeSessionFile(backupFile)
    }

    private fun decodeSessionFile(file: File): StoredTvSession? {
        val raw = runCatching { AtomicFileStore.readTextOrNull(file) }.getOrNull() ?: return null
        if (raw.isBlank()) return null
        return runCatching {
            json.decodeFromString(StoredTvSession.serializer(), raw)
        }.getOrNull()?.takeIf { it.refreshToken.isNotBlank() }
    }

    private fun saveTokenSetLocked(tokens: SpotifyTvTokenSet) {
        val trimmedRefresh = tokens.refreshToken.trim()
        if (trimmedRefresh.isEmpty()) return
        val now = clockMs()
        val trimmedAccess = tokens.accessToken.trim()
        val expiresAtMs = if (trimmedAccess.isNotEmpty()) {
            now + tokens.expiresInSec.coerceAtLeast(1) * 1_000L
        } else {
            0L
        }
        val session = StoredTvSession(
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

    private fun writeStoredSessionLocked(session: StoredTvSession) {
        val encoded = json.encodeToString(StoredTvSession.serializer(), session)
        try {
            AtomicFileStore.writeTextAtomically(storageFile, encoded)
            restrictPosixPermissionsIfSupported(storageFile)
        } catch (e: IOException) {
            logger.warn(TAG, "Failed to save Spotify TV refresh token: ${e.message}", e)
            return
        }
        try {
            AtomicFileStore.writeTextAtomically(backupFile, encoded)
            restrictPosixPermissionsIfSupported(backupFile)
        } catch (e: IOException) {
            logger.debug(TAG, "Failed to update Spotify TV session backup: ${e.message}")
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
                logger.warn(TAG, "Cleared revoked Spotify TV refresh token after explicit OAuth rejection")
            }
        }
    }

    private fun StoredTvSession.toValidTokenSetOrNull(nowMs: Long, minValidityMs: Long): SpotifyTvTokenSet? {
        val refresh = refreshToken.trim()
        val access = accessToken.trim()
        if (refresh.isEmpty() || access.isEmpty()) return null
        val remainingMs = accessTokenExpiresAtMs - nowMs
        if (remainingMs < minValidityMs) return null
        val remainingSec = (remainingMs / 1_000L).toInt().coerceAtLeast(1)
        return SpotifyTvTokenSet(
            accessToken = access,
            refreshToken = refresh,
            expiresInSec = remainingSec,
        )
    }

    private suspend fun pollOnce(deviceCode: String): PollOutcome = withContext(Dispatchers.IO) {
        val body = FormBody.Builder()
            .add("grant_type", DEVICE_CODE_GRANT_TYPE)
            .add("device_code", deviceCode)
            .add("client_id", clientId)
            .build()
        val req = Request.Builder()
            .url(tokenUrl)
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                if (resp.isSuccessful && obj != null) {
                    val access = obj.str("access_token").orEmpty()
                    val refresh = obj.str("refresh_token").orEmpty()
                    if (access.isNotBlank() && refresh.isNotBlank()) {
                        return@withContext PollOutcome.Approved(
                            SpotifyTvTokenSet(
                                accessToken = access,
                                refreshToken = refresh,
                                expiresInSec = (obj.int("expires_in") ?: 3_600).coerceAtLeast(1),
                            ),
                        )
                    }
                    return@withContext PollOutcome.Failed("Spotify TV pairing response missing tokens")
                }
                val err = obj?.str("error").orEmpty()
                when (err) {
                    "authorization_pending" -> PollOutcome.Pending
                    "slow_down" -> PollOutcome.SlowDown
                    "expired_token" -> PollOutcome.Failed("Spotify TV pairing code expired")
                    "access_denied" -> PollOutcome.Failed("Spotify TV pairing was declined")
                    else -> PollOutcome.Failed(
                        obj?.str("error_description") ?: err.ifBlank { "Spotify TV pairing failed (HTTP ${resp.code})" },
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PollOutcome.Failed(e.message ?: "Network error while polling Spotify TV pairing")
        }
    }

    private fun restrictPosixPermissionsIfSupported(target: File) {
        val path = target.toPath()
        if (!path.fileSystem.supportedFileAttributeViews().contains("posix")) return
        runCatching {
            Files.setPosixFilePermissions(
                path,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    private class FileSyncState {
        val mutex = Mutex()
        val fileLock = Any()
        val refreshEpoch = AtomicLong(0L)
    }

    private sealed interface PollOutcome {
        data class Approved(val tokens: SpotifyTvTokenSet) : PollOutcome
        data object Pending : PollOutcome
        data object SlowDown : PollOutcome
        data class Failed(val message: String) : PollOutcome
    }

    @Serializable
    private data class StoredTvSession(
        val version: Int = SCHEMA_VERSION,
        val refreshToken: String = "",
        val savedAtMs: Long = 0L,
        val accessToken: String = "",
        val accessTokenExpiresAtMs: Long = 0L,
    )

    companion object {
        const val TV_SESSION_FILE_NAME = "spotify-tv-session.json"
        internal const val DEFAULT_MIN_VALIDITY_MS = 120_000L
        private const val SCHEMA_VERSION = 1
        private const val TAG = "SpotifyTvAuth"
        private const val DEVICE_AUTHORIZE_URL = "https://accounts.spotify.com/oauth2/device/authorize"
        private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
        private const val DEFAULT_PAIR_URL = "https://spotify.com/pair"
        private const val DEVICE_CODE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

        private val syncByPath = ConcurrentHashMap<String, FileSyncState>()

        private fun syncStateForFile(file: File): FileSyncState {
            val key = runCatching { file.canonicalFile.path }.getOrElse { file.absoluteFile.normalize().path }
            return syncByPath.computeIfAbsent(key) { FileSyncState() }
        }

        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
            encodeDefaults = true
        }

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    }
}
