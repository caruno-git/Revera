package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopKeyLockReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
private data class PandaValidateRequest(
    val ServiceID: String,
    val Key: String,
    val HWID: String,
)

internal sealed interface PandaValidationResult {
    data class Valid(
        val keyId: String,
        val isPremium: Boolean,
        val isKeyless: Boolean,
        val isLifetime: Boolean,
        val expiresAtMs: Long,
        val serverTimeMs: Long,
        val note: String,
    ) : PandaValidationResult

    data class Rejected(
        val reason: DesktopKeyLockReason,
        val message: String,
    ) : PandaValidationResult

    data class TransientError(
        val message: String,
    ) : PandaValidationResult
}

internal class DesktopPandaAuthClient(
    httpClient: OkHttpClient,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = httpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    suspend fun validateKey(
        config: DesktopAccessKeyConfig,
        key: String,
        hwid: String,
    ): PandaValidationResult = withContext(Dispatchers.IO) {
        val serviceId = config.normalizedPandaService
        if (serviceId.isBlank()) {
            return@withContext PandaValidationResult.Rejected(
                DesktopKeyLockReason.SERVER_UNCONFIGURED,
                "Panda Auth service ID is not configured.",
            )
        }
        val request = buildValidationRequest(config.normalizedPandaBaseUrl, serviceId, key, hwid)
            ?: return@withContext PandaValidationResult.Rejected(
                DesktopKeyLockReason.SERVER_UNCONFIGURED,
                "Invalid Panda Auth server URL.",
            )

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body.string()
                val serverTimeMs = DesktopPandaAuthParser.parseHttpDateHeader(response.header("Date")) ?: 0L
                val nowMs = clock()
                if (response.code == 429) {
                    val note = DesktopPandaAuthParser.extractErrorMessage(json, rawBody)
                        .ifBlank { "Too many attempts. Try again shortly." }
                    return@use PandaValidationResult.Rejected(DesktopKeyLockReason.RATE_LIMITED, note)
                }
                if (response.code >= 500 || response.code == 408) {
                    return@use PandaValidationResult.TransientError("Panda Auth returned HTTP ${response.code}.")
                }

                val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                if (root == null) {
                    return@use if (response.code in 200..299) {
                        PandaValidationResult.TransientError("Unexpected non-JSON response from Panda Auth.")
                    } else {
                        PandaValidationResult.Rejected(
                            classifyFailure(response.code, rawBody),
                            "Panda Auth rejected key (HTTP ${response.code}).",
                        )
                    }
                }
                parseValidationJson(
                    root = root,
                    httpCode = response.code,
                    requestedKey = key,
                    expectedHwid = hwid,
                    nowMs = nowMs,
                    serverTimeMs = serverTimeMs,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            PandaValidationResult.TransientError(e.message ?: "Network error contacting Panda Auth.")
        } catch (e: Exception) {
            PandaValidationResult.TransientError(e.message ?: "Unexpected Panda Auth client error.")
        }
    }

    private fun buildValidationRequest(
        baseUrl: String,
        serviceId: String,
        key: String,
        hwid: String,
    ): Request? {
        return if (baseUrl.contains("/v2_validation", ignoreCase = true)) {
            val httpUrl = baseUrl.toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("service", serviceId)
                ?.addQueryParameter("hwid", hwid)
                ?.addQueryParameter("key", key)
                ?.build() ?: return null
            Request.Builder()
                .url(httpUrl)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
        } else {
            val targetUrl = when {
                baseUrl.endsWith("/keys/validate", ignoreCase = true) -> baseUrl
                baseUrl.endsWith("/api/v1", ignoreCase = true) -> "$baseUrl/keys/validate"
                else -> "$baseUrl/api/v1/keys/validate"
            }
            val parsedUrl = targetUrl.toHttpUrlOrNull() ?: return null
            val payload = json.encodeToString(
                PandaValidateRequest(ServiceID = serviceId, Key = key, HWID = hwid),
            )
            Request.Builder()
                .url(parsedUrl)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
        }
    }

    internal fun parseValidationJson(
        root: JsonObject,
        httpCode: Int,
        requestedKey: String,
        expectedHwid: String,
        nowMs: Long,
        serverTimeMs: Long,
    ): PandaValidationResult = DesktopPandaAuthParser.parseValidationJson(
        root = root,
        httpCode = httpCode,
        requestedKey = requestedKey,
        expectedHwid = expectedHwid,
        nowMs = nowMs,
        serverTimeMs = serverTimeMs,
    )

    internal fun parseTimestampString(raw: String): Long? =
        DesktopPandaAuthParser.parseTimestampString(raw)

    internal fun classifyFailure(httpCode: Int, note: String): DesktopKeyLockReason =
        DesktopPandaAuthParser.classifyFailure(httpCode, note)

    companion object {
        private const val USER_AGENT = "ReveraDesktop/1.0"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
