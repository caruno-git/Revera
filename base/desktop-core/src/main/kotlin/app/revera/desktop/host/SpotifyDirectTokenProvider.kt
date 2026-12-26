/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.spotify.bridge.BridgeException
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal data class DirectSpotifyWebToken(
    val accessToken: String,
    val expiresAtMs: Long,
    val clientId: String,
    val appVersion: String,
    val isAnonymous: Boolean,
)

/**
 * Mints Spotify Web Player access tokens directly over HTTPS using `open.spotify.com/api/server-time`
 * and TOTP secrets — zero Chromium/WebView runtime required.
 */
internal class SpotifyDirectTokenProvider(
    private val httpClient: OkHttpClient,
    private val cacheFile: File?,
    private val logger: DesktopLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val secretFeedUrls: List<String> = DEFAULT_SECRET_FEED_URLS,
    private val serverTimeUrl: String = SERVER_TIME_URL,
    private val tokenEndpointUrl: String = TOKEN_ENDPOINT_URL,
    private val webHomeUrl: String = WEB_HOME_URL,
) {
    private val lock = Mutex()
    @Volatile private var cachedSecrets: Map<Int, IntArray> = loadDiskCachedSecrets() ?: BUNDLED_SECRETS
    @Volatile private var secretsFetchedAtMs: Long = 0L
    @Volatile private var serverOffsetSec: Long = 0L
    @Volatile private var serverTimeSyncedAtMs: Long = 0L
    @Volatile private var cachedAppVersion: String = DEFAULT_APP_VERSION
    @Volatile private var appVersionChecked: Boolean = false

    suspend fun fetchToken(cookies: List<PassCookie>): DirectSpotifyWebToken = lock.withLock {
        val nowMs = clockMs()
        if (nowMs - serverTimeSyncedAtMs > SERVER_TIME_TTL_MS || serverTimeSyncedAtMs == 0L) {
            syncServerTimeBestEffort()
        }
        if (nowMs - secretsFetchedAtMs > SECRETS_TTL_MS && secretsFetchedAtMs == 0L) {
            refreshRemoteSecretsBestEffort()
        }
        val appVersion = resolveAppVersionBestEffort()
        val cookieHeader = buildCookieHeader(cookies)

        val firstAttempt = tryFetchWithSecrets(cachedSecrets, cookieHeader, appVersion)
        if (firstAttempt.isSuccess) return@withLock firstAttempt.getOrThrow()

        val firstError = firstAttempt.exceptionOrNull()
        logger.debug(TAG, "Spotify token request failed (${firstError?.message}); refreshing TOTP secrets & clock")
        syncServerTimeBestEffort()
        refreshRemoteSecretsBestEffort()

        val retryAttempt = tryFetchWithSecrets(cachedSecrets, cookieHeader, appVersion)
        retryAttempt.getOrElse { err ->
            throw BridgeException("Spotify direct token failed: ${err.message ?: firstError?.message ?: "unknown error"}")
        }
    }

    private suspend fun tryFetchWithSecrets(
        secrets: Map<Int, IntArray>,
        cookieHeader: String,
        appVersion: String,
    ): Result<DirectSpotifyWebToken> {
        val orderedVersions = secrets.keys.sortedDescending().take(MAX_VERSIONS_TO_TRY)
        if (orderedVersions.isEmpty()) {
            return Result.failure(IllegalStateException("No TOTP secrets available"))
        }
        var lastErr: Throwable? = null
        for (version in orderedVersions) {
            val secretBytes = secrets[version] ?: continue
            val localSec = clockMs() / 1000L
            val serverSec = localSec + serverOffsetSec
            val totpLocal = computeTotp(secretBytes, localSec)
            val totpServer = computeTotp(secretBytes, serverSec)
            val url = tokenEndpointUrl.toHttpUrl().newBuilder()
                .addQueryParameter("reason", "init")
                .addQueryParameter("productType", "web-player")
                .addQueryParameter("totp", totpLocal)
                .addQueryParameter("totpServer", totpServer)
                .addQueryParameter("totpVer", version.toString())
                .build()
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", USER_AGENT)
            if (cookieHeader.isNotEmpty()) {
                reqBuilder.header("Cookie", cookieHeader)
            }
            val result = executeText(reqBuilder.build())
            if (result.isFailure) {
                lastErr = result.exceptionOrNull()
                continue
            }
            val (code, body) = result.getOrThrow()
            if (code == 200) {
                val parsed = parseTokenResponse(body, appVersion)
                if (parsed != null) return Result.success(parsed)
                lastErr = IllegalStateException("Malformed token JSON from Spotify")
                continue
            }
            lastErr = IllegalStateException("HTTP $code: ${body.take(180)}")
            // 401/403 indicates bad/expired cookies, no need to keep rotating TOTP versions.
            if (code == 401 || code == 403) break
        }
        return Result.failure(lastErr ?: IllegalStateException("Token request failed"))
    }

    private suspend fun syncServerTimeBestEffort() {
        val req = Request.Builder()
            .url(serverTimeUrl)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()
        val res = executeText(req).getOrNull() ?: return
        if (res.first != 200) return
        val serverSec = runCatching {
            val obj = json.parseToJsonElement(res.second) as? JsonObject
            (obj?.get("serverTime") as? JsonPrimitive)?.longOrNull
        }.getOrNull() ?: return
        val localSec = clockMs() / 1000L
        serverOffsetSec = serverSec - localSec
        serverTimeSyncedAtMs = clockMs()
    }

    private suspend fun refreshRemoteSecretsBestEffort() {
        secretsFetchedAtMs = clockMs()
        for (feedUrl in secretFeedUrls) {
            val req = Request.Builder()
                .url(feedUrl)
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
            val res = executeText(req).getOrNull() ?: continue
            if (res.first != 200) continue
            val parsed = parseSecretDictJson(res.second)
            if (parsed.isNotEmpty()) {
                cachedSecrets = BUNDLED_SECRETS + parsed
                persistSecretsToDisk(res.second)
                logger.debug(TAG, "Loaded ${parsed.size} Spotify TOTP secret version(s); latest=${parsed.keys.maxOrNull()}")
                return
            }
        }
    }

    private suspend fun resolveAppVersionBestEffort(): String {
        if (appVersionChecked) return cachedAppVersion
        appVersionChecked = true
        val req = Request.Builder()
            .url(webHomeUrl)
            .get()
            .header("Accept", "text/html")
            .header("User-Agent", USER_AGENT)
            .build()
        val res = executeText(req).getOrNull() ?: return cachedAppVersion
        if (res.first == 200) {
            val match = APP_VERSION_REGEX.find(res.second)?.value
            if (!match.isNullOrBlank()) {
                cachedAppVersion = match
            }
        }
        return cachedAppVersion
    }

    private suspend fun executeText(request: Request): Result<Pair<Int, String>> =
        withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(request).execute().use { resp ->
                    Result.success(resp.code to resp.body.string())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun loadDiskCachedSecrets(): Map<Int, IntArray>? {
        val file = cacheFile ?: return null
        val text = runCatching { AtomicFileStore.readTextOrNull(file) }.getOrNull() ?: return null
        val parsed = parseSecretDictJson(text)
        return if (parsed.isEmpty()) null else BUNDLED_SECRETS + parsed
    }

    private fun persistSecretsToDisk(rawJson: String) {
        val file = cacheFile ?: return
        runCatching { AtomicFileStore.writeTextAtomically(file, rawJson) }
    }

    companion object {
        private const val TAG = "SpotifyDirectToken"
        private const val SERVER_TIME_URL = "https://open.spotify.com/api/server-time"
        private const val TOKEN_ENDPOINT_URL = "https://open.spotify.com/api/token"
        private const val WEB_HOME_URL = "https://open.spotify.com/"
        private const val SERVER_TIME_TTL_MS = 30 * 60_000L
        private const val SECRETS_TTL_MS = 12 * 60 * 60_000L
        private const val MAX_VERSIONS_TO_TRY = 3
        internal const val DEFAULT_APP_VERSION = "1.2.534.516"
        internal const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

        private val APP_VERSION_REGEX = Regex("""1\.2\.\d+\.\d+(?:\.[0-9a-f]+)?""")
        private val json = Json { ignoreUnknownKeys = true }

        private val DEFAULT_SECRET_FEED_URLS = listOf(
            "https://raw.githubusercontent.com/xyloflake/spot-secrets-go/main/secrets/secretDict.json",
            "https://raw.githubusercontent.com/Thereallo1026/spotify-secrets/main/secrets/secretDict.json",
        )

        /** Verified fallback secrets so token minting works even if remote GitHub feeds are unreachable. */
        internal val BUNDLED_SECRETS: Map<Int, IntArray> = mapOf(
            59 to intArrayOf(123, 105, 79, 70, 110, 59, 52, 125, 60, 49, 80, 70, 89, 75, 80, 86, 63, 53, 123, 37, 117, 49, 52, 93, 77, 62, 47, 86, 48, 104, 68, 72),
            60 to intArrayOf(79, 109, 69, 123, 90, 65, 46, 74, 94, 34, 58, 48, 70, 71, 92, 85, 122, 63, 91, 64, 87, 87),
            61 to intArrayOf(44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120, 97, 75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78),
        )

        internal fun computeTotp(secretBytes: IntArray, epochSeconds: Long): String {
            val transformed = StringBuilder(secretBytes.size * 3)
            for (i in secretBytes.indices) {
                val ciphered = secretBytes[i] xor ((i % 33) + 9)
                transformed.append(ciphered)
            }
            val keyBytes = transformed.toString().toByteArray(Charsets.UTF_8)
            val counter = epochSeconds / 30L
            val msg = ByteBuffer.allocate(8).putLong(counter).array()
            val mac = Mac.getInstance("HmacSHA1")
            mac.init(SecretKeySpec(keyBytes, "HmacSHA1"))
            val digest = mac.doFinal(msg)
            val offset = digest[digest.size - 1].toInt() and 0x0F
            val binary = ((digest[offset].toInt() and 0x7F) shl 24) or
                ((digest[offset + 1].toInt() and 0xFF) shl 16) or
                ((digest[offset + 2].toInt() and 0xFF) shl 8) or
                (digest[offset + 3].toInt() and 0xFF)
            val code = binary % 1_000_000
            return String.format(Locale.ROOT, "%06d", code)
        }

        internal fun parseSecretDictJson(raw: String): Map<Int, IntArray> {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
            val out = LinkedHashMap<Int, IntArray>()
            for ((key, value) in root) {
                val version = key.trim().toIntOrNull() ?: continue
                val arr = value as? JsonArray ?: continue
                val ints = arr.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                if (ints.size == arr.size && ints.isNotEmpty()) {
                    out[version] = ints.toIntArray()
                }
            }
            return out
        }

        internal fun parseTokenResponse(raw: String, appVersion: String): DirectSpotifyWebToken? {
            val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            val accessToken = (obj["accessToken"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val expiresAtMs = (obj["accessTokenExpirationTimestampMs"] as? JsonPrimitive)?.longOrNull
                ?: (System.currentTimeMillis() + 3_600_000L)
            val clientId = (obj["clientId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val isAnonymous = (obj["isAnonymous"] as? JsonPrimitive)?.booleanOrNull ?: true
            return DirectSpotifyWebToken(
                accessToken = accessToken,
                expiresAtMs = expiresAtMs,
                clientId = clientId,
                appVersion = appVersion,
                isAnonymous = isAnonymous,
            )
        }

        internal fun buildCookieHeader(cookies: List<PassCookie>): String =
            cookies.asSequence()
                .filter { it.name.isNotBlank() && it.value.isNotBlank() }
                .joinToString("; ") { "${it.name.trim()}=${it.value.trim()}" }
    }
}
