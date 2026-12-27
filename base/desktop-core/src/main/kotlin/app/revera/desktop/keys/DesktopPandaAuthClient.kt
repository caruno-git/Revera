package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopKeyLockReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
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
                val serverTimeMs = parseHttpDateHeader(response.header("Date")) ?: 0L
                val nowMs = clock()
                if (response.code == 429) {
                    val note = extractErrorMessage(rawBody).ifBlank { "Too many attempts. Try again shortly." }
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
    ): PandaValidationResult {
        val keyInfo = root["Key_Information"] as? JsonObject
        val dataObj = root["data"] as? JsonObject
        val note = firstString(
            root["Note"],
            root["note"],
            keyInfo?.get("Notes"),
            keyInfo?.get("Note"),
            dataObj?.get("note"),
            root["message"],
            root["error"],
            root["code"],
        ).orEmpty()

        val authStatusRaw = firstString(root["Authenticated_Status"], dataObj?.get("Authenticated_Status"))
        val v2AuthElem = root["V2_Authentication"]
        val successBool = firstBoolean(root["success"], root["authenticated"], root["valid"])
        val statusElem = root["status"]
        val noKeyRequirement = firstBoolean(
            keyInfo?.get("NoKey_Requirement"),
            root["NoKey_Requirement"],
            root["noKeyRequirement"],
            root["Keyless"],
            root["keyless"],
            dataObj?.get("keyless"),
        ) ?: false

        val explicitFailure = authStatusRaw?.equals("failed", ignoreCase = true) == true ||
            authStatusRaw?.equals("invalid", ignoreCase = true) == true ||
            v2AuthElem.isExplicitFalse() ||
            successBool == false ||
            statusElem.isExplicitFalse()

        val authenticated = when {
            explicitFailure -> false
            authStatusRaw?.equals("success", ignoreCase = true) == true -> true
            authStatusRaw?.equals("keyless", ignoreCase = true) == true -> true
            v2AuthElem.isExplicitSuccess() -> true
            successBool == true -> true
            statusElem.isExplicitSuccess() -> true
            noKeyRequirement && httpCode in 200..299 -> true
            else -> false
        }

        if (!authenticated || httpCode !in 200..299) {
            val reason = classifyFailure(httpCode, note)
            return PandaValidationResult.Rejected(reason, note.ifBlank { defaultMessageFor(reason) })
        }

        val echoedHwid = firstString(
            keyInfo?.get("Hardware_ID"),
            root["hwid"],
            root["HWID"],
            dataObj?.get("hwid"),
        )
        if (!echoedHwid.isNullOrBlank() && echoedHwid != expectedHwid) {
            return PandaValidationResult.Rejected(
                DesktopKeyLockReason.BOUND_OTHER_DEVICE,
                "Key is bound to a different hardware ID.",
            )
        }

        val isPremium = firstBoolean(
            root["Key_Premium"],
            root["isPremium"],
            root["premium"],
            keyInfo?.get("Premium_Mode"),
            root["Premium_Mode"],
            dataObj?.get("isPremium"),
        ) ?: false

        val effectiveNow = maxOf(nowMs, serverTimeMs)
        val parsedExpiry = parseExpiryMillis(root, keyInfo, dataObj, effectiveNow)
        if (parsedExpiry != null && parsedExpiry <= effectiveNow) {
            return PandaValidationResult.Rejected(
                DesktopKeyLockReason.EXPIRED,
                note.ifBlank { "Access key has expired." },
            )
        }

        val resolvedKeyId = if (noKeyRequirement && requestedKey.isBlank()) {
            DesktopKeyLeaseVerifier.KEYLESS_KEY_ID
        } else {
            requestedKey.ifBlank { DesktopKeyLeaseVerifier.KEYLESS_KEY_ID }
        }

        return PandaValidationResult.Valid(
            keyId = resolvedKeyId,
            isPremium = isPremium,
            isKeyless = noKeyRequirement,
            isLifetime = parsedExpiry == null,
            expiresAtMs = parsedExpiry ?: 0L,
            serverTimeMs = serverTimeMs,
            note = note,
        )
    }

    private fun parseExpiryMillis(
        root: JsonObject,
        keyInfo: JsonObject?,
        dataObj: JsonObject?,
        nowMs: Long,
    ): Long? {
        val candidates = listOf(
            root["Expire_Date"],
            root["expire_date"],
            root["expiresAt"],
            root["Expires_At"],
            root["expires_at"],
            keyInfo?.get("expiresAt"),
            keyInfo?.get("Expire_Date"),
            keyInfo?.get("Expires_At"),
            dataObj?.get("expiresAt"),
            dataObj?.get("Expire_Date"),
        )
        for (elem in candidates) {
            val parsed = parseTimestampElement(elem)
            if (parsed != null) return parsed
        }
        val unixCandidates = listOf(
            root["expiresAtUnix"],
            root["expires_unix"],
            dataObj?.get("expiresAtUnix"),
        )
        for (elem in unixCandidates) {
            val raw = (elem as? JsonPrimitive)?.longOrNull ?: continue
            if (raw > 0L) return normalizeEpochToMillis(raw)
        }
        val timeLeftSec = listOf(root["timeLeft"], root["time_left"], dataObj?.get("timeLeft"))
            .firstNotNullOfOrNull { (it as? JsonPrimitive)?.longOrNull }
        if (timeLeftSec != null) {
            return nowMs + timeLeftSec * 1000L
        }
        return null
    }

    internal fun parseTimestampString(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in LIFETIME_TOKENS) return null
        trimmed.toLongOrNull()?.let { numeric ->
            return if (numeric > 0L) normalizeEpochToMillis(numeric) else null
        }
        runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { ZonedDateTime.parse(trimmed).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        runCatching {
            ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()?.let { return it }
        for (formatter in LOCAL_DATE_TIME_FORMATTERS) {
            runCatching {
                LocalDateTime.parse(trimmed, formatter).toInstant(ZoneOffset.UTC).toEpochMilli()
            }.getOrNull()?.let { return it }
        }
        runCatching {
            LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE)
                .atTime(23, 59, 59)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        }.getOrNull()?.let { return it }
        // JS Date.toString() fallback, e.g. "Sat Oct 04 2026 12:00:00 GMT+0000 (Coordinated Universal Time)"
        val jsDateCore = trimmed.substringBefore(" (").trim()
        runCatching {
            ZonedDateTime.parse(jsDateCore, JS_DATE_FORMATTER).toInstant().toEpochMilli()
        }.getOrNull()?.let { return it }
        return null
    }

    private fun parseTimestampElement(elem: JsonElement?): Long? {
        val primitive = elem as? JsonPrimitive ?: return null
        if (!primitive.isString) {
            val numeric = primitive.longOrNull ?: return null
            return if (numeric > 0L) normalizeEpochToMillis(numeric) else null
        }
        return parseTimestampString(primitive.content)
    }

    private fun normalizeEpochToMillis(value: Long): Long =
        if (value < 10_000_000_000L) value * 1000L else value

    private fun parseHttpDateHeader(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        return runCatching {
            ZonedDateTime.parse(header.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()
    }

    private fun extractErrorMessage(rawBody: String): String {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return ""
        return firstString(root["Note"], root["note"], root["message"], root["error"]).orEmpty()
    }

    internal fun classifyFailure(httpCode: Int, note: String): DesktopKeyLockReason {
        val lower = note.lowercase(Locale.ROOT)
        return when {
            httpCode == 429 || lower.contains("rate") || lower.contains("too many") || lower.contains("slow down") ->
                DesktopKeyLockReason.RATE_LIMITED
            lower.contains("blacklist") || lower.contains("banned") || lower.contains("revoked") ||
                lower.contains("suspended") || lower.contains("disabled") ->
                DesktopKeyLockReason.REVOKED
            lower.contains("expired") || lower.contains("expiry") ->
                DesktopKeyLockReason.EXPIRED
            lower.contains("hwid") || lower.contains("hardware") || lower.contains("another device") ||
                lower.contains("other device") || lower.contains("device limit") ||
                lower.contains("already bound") || lower.contains("mismatch") ->
                DesktopKeyLockReason.BOUND_OTHER_DEVICE
            lower.contains("service not found") || lower.contains("invalid service") ||
                lower.contains("serviceid") ->
                DesktopKeyLockReason.SERVER_UNCONFIGURED
            httpCode == 403 -> DesktopKeyLockReason.REVOKED
            httpCode == 409 -> DesktopKeyLockReason.BOUND_OTHER_DEVICE
            httpCode == 410 -> DesktopKeyLockReason.EXPIRED
            else -> DesktopKeyLockReason.INVALID_KEY
        }
    }

    private fun defaultMessageFor(reason: DesktopKeyLockReason): String = when (reason) {
        DesktopKeyLockReason.EXPIRED -> "Access key has expired."
        DesktopKeyLockReason.REVOKED -> "Access key or device has been revoked."
        DesktopKeyLockReason.BOUND_OTHER_DEVICE -> "Access key is bound to another device."
        DesktopKeyLockReason.RATE_LIMITED -> "Too many attempts. Try again shortly."
        DesktopKeyLockReason.SERVER_UNCONFIGURED -> "Panda Auth service is not configured."
        else -> "Invalid access key."
    }

    private fun firstString(vararg elements: JsonElement?): String? =
        elements.firstNotNullOfOrNull { elem ->
            (elem as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
        }

    private fun firstBoolean(vararg elements: JsonElement?): Boolean? =
        elements.firstNotNullOfOrNull { elem ->
            val prim = elem as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            prim.booleanOrNull ?: when (prim.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
        }

    private fun JsonElement?.isExplicitSuccess(): Boolean {
        val prim = this as? JsonPrimitive ?: return false
        if (prim.booleanOrNull == true) return true
        val text = prim.contentOrNull?.trim()?.lowercase(Locale.ROOT) ?: return false
        return text == "success" || text == "true" || text == "valid" || text == "authenticated"
    }

    private fun JsonElement?.isExplicitFalse(): Boolean {
        val prim = this as? JsonPrimitive ?: return false
        if (prim.booleanOrNull == false) return true
        val text = prim.contentOrNull?.trim()?.lowercase(Locale.ROOT) ?: return false
        return text == "false" || text == "failed" || text == "fail" || text == "error" || text == "invalid"
    }

    companion object {
        private const val USER_AGENT = "ReveraDesktop/1.0"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val LIFETIME_TOKENS = setOf("null", "none", "never", "lifetime", "permanent", "unlimited")
        private val LOCAL_DATE_TIME_FORMATTERS = listOf(
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT),
            DateTimeFormatter.ofPattern("MM/dd/yy_HH:mm", Locale.ROOT),
            DateTimeFormatter.ofPattern("MM/dd/yy_HH:mm:ss", Locale.ROOT),
            DateTimeFormatter.ofPattern("MM/dd/yyyy_HH:mm", Locale.ROOT),
            DateTimeFormatter.ofPattern("MM/dd/yyyy_HH:mm:ss", Locale.ROOT),
            DateTimeFormatter.ofPattern("MM/dd/yy HH:mm", Locale.ROOT),
            DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm", Locale.ROOT),
        )
        private val JS_DATE_FORMATTER = DateTimeFormatter.ofPattern(
            "EEE MMM dd yyyy HH:mm:ss 'GMT'Z",
            Locale.ENGLISH,
        )
    }
}
