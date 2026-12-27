/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

/**
 * Handles Spotify TV (`vidaa`) OAuth 2.0 Device Code pairing (`spotify.com/pair`) and refresh-token
 * persistence so Spotify TV audio stays signed in across restarts without re-pairing.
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

    private val lock = Any()

    fun loadRefreshToken(): String? = synchronized(lock) {
        val raw = runCatching { AtomicFileStore.readTextOrNull(storageFile) }.getOrNull() ?: return null
        if (raw.isBlank()) return null
        runCatching {
            json.decodeFromString(StoredTvSession.serializer(), raw).refreshToken.trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun saveRefreshToken(refreshToken: String) {
        val trimmed = refreshToken.trim()
        if (trimmed.isEmpty()) return
        val encoded = json.encodeToString(
            StoredTvSession.serializer(),
            StoredTvSession(refreshToken = trimmed, savedAtMs = clockMs()),
        )
        synchronized(lock) {
            try {
                AtomicFileStore.writeTextAtomically(storageFile, encoded)
                restrictPosixPermissionsIfSupported(storageFile)
            } catch (e: IOException) {
                logger.warn(TAG, "Failed to save Spotify TV refresh token: ${e.message}", e)
            }
        }
    }

    fun clearRefreshToken() {
        synchronized(lock) {
            runCatching { Files.deleteIfExists(storageFile.toPath()) }
        }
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
                    saveRefreshToken(outcome.tokens.refreshToken)
                    return outcome.tokens
                }
                PollOutcome.Pending -> Unit
                PollOutcome.SlowDown -> intervalMs = (intervalMs + 2_000L).coerceAtMost(15_000L)
                is PollOutcome.Failed -> throw IOException(outcome.message)
            }
        }
        throw IOException("Spotify TV pairing code expired before approval")
    }

    suspend fun refreshAccessToken(refreshToken: String): SpotifyTvTokenSet = withContext(Dispatchers.IO) {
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
                if (resp.code == 400 || resp.code == 401) clearRefreshToken()
                throw IOException("Spotify TV token refresh failed (HTTP ${resp.code})")
            }
            val obj = json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("Malformed Spotify TV refresh response")
            val accessToken = obj.str("access_token").orEmpty()
            if (accessToken.isBlank()) throw IOException("Spotify TV refresh returned no access_token")
            val nextRefresh = obj.str("refresh_token")?.takeIf { it.isNotBlank() } ?: refreshToken
            if (nextRefresh != refreshToken) saveRefreshToken(nextRefresh)
            SpotifyTvTokenSet(
                accessToken = accessToken,
                refreshToken = nextRefresh,
                expiresInSec = obj.int("expires_in") ?: 3_600,
            )
        }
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
                                expiresInSec = obj.int("expires_in") ?: 3_600,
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

    private sealed interface PollOutcome {
        data class Approved(val tokens: SpotifyTvTokenSet) : PollOutcome
        data object Pending : PollOutcome
        data object SlowDown : PollOutcome
        data class Failed(val message: String) : PollOutcome
    }

    @Serializable
    private data class StoredTvSession(
        val version: Int = 1,
        val refreshToken: String = "",
        val savedAtMs: Long = 0L,
    )

    companion object {
        const val TV_SESSION_FILE_NAME = "spotify-tv-session.json"
        private const val TAG = "SpotifyTvAuth"
        private const val DEVICE_AUTHORIZE_URL = "https://accounts.spotify.com/oauth2/device/authorize"
        private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
        private const val DEFAULT_PAIR_URL = "https://spotify.com/pair"
        private const val DEVICE_CODE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
            encodeDefaults = true
        }

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    }
}
