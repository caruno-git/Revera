package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal class DesktopCutyLinkShortener(
    httpClient: OkHttpClient,
    private val logger: DesktopLogger,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<String, String>()
    private val client = httpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    suspend fun shortenOrFallback(
        targetUrl: String,
        config: DesktopAccessKeyConfig,
    ): String {
        val cleanTarget = targetUrl.trim()
        if (cleanTarget.isEmpty()) return cleanTarget

        val token = config.normalizedCutyApiToken
        if (token.isEmpty()) return cleanTarget
        if (isAlreadyCutyUrl(cleanTarget)) return cleanTarget

        val apiBase = config.normalizedCutyQuickLinkBase
        val cacheKey = "$apiBase|$token|$cleanTarget"
        cache[cacheKey]?.let { return it }

        val shortened = requestShortUrl(cleanTarget, token, apiBase)
        if (shortened != null) {
            cache[cacheKey] = shortened
            return shortened
        }
        return cleanTarget
    }

    private suspend fun requestShortUrl(
        targetUrl: String,
        token: String,
        apiBase: String,
    ): String? = withContext(Dispatchers.IO) {
        val requestUrl = buildShortenRequestUrl(apiBase, token, targetUrl) ?: return@withContext null
        val request = Request.Builder()
            .url(requestUrl)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body.string()
                if (response.code !in 200..299) {
                    logger.warn(TAG, "Cuty.io returned HTTP ${response.code}; falling back to direct GetKey URL.")
                    return@use null
                }
                val parsed = parseShortUrlResponse(rawBody)
                if (parsed == null) {
                    logger.warn(TAG, "Cuty.io did not return a valid short URL; falling back to direct GetKey URL.")
                }
                parsed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            logger.warn(TAG, "Cuty.io unreachable (${e.message}); falling back to direct GetKey URL.")
            null
        } catch (e: Exception) {
            logger.warn(TAG, "Cuty.io shorten error (${e.message}); falling back to direct GetKey URL.")
            null
        }
    }

    internal fun buildShortenRequestUrl(apiBase: String, token: String, targetUrl: String): String? {
        val parsed = apiBase.toHttpUrlOrNull() ?: return null
        val tokenParam = if (parsed.encodedPath.endsWith("/api", ignoreCase = true)) "api" else "token"
        return parsed.newBuilder()
            .addQueryParameter(tokenParam, token)
            .addQueryParameter("url", targetUrl)
            .build()
            .toString()
    }

    internal fun parseShortUrlResponse(rawBody: String): String? {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return null
        val successFlag = (root["success"] as? JsonPrimitive)?.booleanOrNull
        val statusStr = (root["status"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
        if (successFlag == false || statusStr == "error" || statusStr == "failed") {
            return null
        }
        val dataObj = root["data"] as? JsonObject
        val candidate = listOf(
            root["short_url"],
            root["shortenedUrl"],
            root["shortUrl"],
            root["url"],
            dataObj?.get("short_url"),
            dataObj?.get("shortenedUrl"),
            dataObj?.get("shortUrl"),
        ).firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?: return null
        val httpUrl = candidate.toHttpUrlOrNull() ?: return null
        if (httpUrl.scheme != "https" && httpUrl.scheme != "http") return null
        return httpUrl.toString()
    }

    private fun isAlreadyCutyUrl(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
        return host == "cuty.io" || host.endsWith(".cuty.io")
    }

    companion object {
        private const val TAG = "DesktopCutyLink"
        private const val USER_AGENT = "ReveraDesktop/1.0"
    }
}
