/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.extensions.SafeNet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Shared bounded response-body reader for lyric translation HTTP transports.
 */
internal fun readBoundedTranslateBody(
    body: ResponseBody,
    maxBytes: Int,
    overflowMessage: String,
): String {
    if (body.contentLength() > maxBytes) throw IOException(overflowMessage)
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8_192)
    var total = 0
    body.byteStream().use { input ->
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IOException(overflowMessage)
            out.write(buf, 0, read)
        }
    }
    return out.toByteArray().decodeToString()
}

/**
 * HTTP backends and response parsers for Bing, Yandex, and Google lyric translation providers.
 */
internal object DesktopLyricTranslateBackends {
    private const val MAX_RESPONSE_BYTES = 1024 * 1024
    private const val MAX_BING_SESSION_TTL_MS = 45L * 60_000L
    private const val MIN_BING_SESSION_TTL_MS = 60_000L
    private const val OVERFLOW_MSG = "Translate response too large"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val BING_IG_REGEX = Regex("""IG:"([^"]+)"""")
    private val BING_IID_REGEX = Regex("""data-iid="([^"]+)"""")
    private val BING_TOKEN_REGEX = Regex("""params_AbusePreventionHelper\s*=\s*\[(\d+),"([^"]+)",(\d+)]""")
    private val JSON = Json { ignoreUnknownKeys = true }

    val YANDEX_SUPPORTED_TAGS: Set<String> = setOf(
        "ru", "uk", "be", "bg", "sr", "hr", "bs", "sl", "sk", "cs", "pl",
        "az", "tr", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "fi",
        "no", "el", "ro", "hu", "lt", "lv", "et", "ja", "ko", "zh", "ar",
    )

    private val bingLock = Any()

    @Volatile
    private var cachedBingSession: DesktopLyricTranslate.BingSession? = null

    private val http: OkHttpClient by lazy {
        SafeNet.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun translateTextBing(text: String, targetLang: String): DesktopLyricTranslate.Response? {
        val bingTo = DesktopLyricTranslate.bingTargetTag(targetLang)
        for (attempt in 0..1) {
            val session = getOrCreateBingSession(forceRefresh = attempt > 0) ?: return null
            val response = executeBingTranslate(session, text, bingTo)
            if (response != null) return response
            synchronized(bingLock) {
                if (cachedBingSession === session) cachedBingSession = null
            }
        }
        return null
    }

    private fun getOrCreateBingSession(forceRefresh: Boolean): DesktopLyricTranslate.BingSession? {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            cachedBingSession?.takeIf { now < it.expiresAtMs }?.let { return it }
        }
        synchronized(bingLock) {
            if (!forceRefresh) {
                cachedBingSession?.takeIf { now < it.expiresAtMs }?.let { return it }
            }
            val fresh = fetchBingSession(now)
            if (fresh != null) cachedBingSession = fresh
            return fresh
        }
    }

    private fun fetchBingSession(nowMs: Long): DesktopLyricTranslate.BingSession? = runCatching {
        val req = Request.Builder()
            .url("https://www.bing.com/translator")
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val cookies = resp.headers("Set-Cookie")
                .mapNotNull { raw -> raw.substringBefore(';').trim().takeIf { '=' in it } }
                .distinct()
                .joinToString("; ")
            val html = readBoundedTranslateBody(resp.body, MAX_RESPONSE_BYTES, OVERFLOW_MSG)
            parseBingBootstrap(html, cookies, nowMs)
        }
    }.getOrNull()

    fun parseBingBootstrap(
        html: String,
        cookieHeader: String,
        nowMs: Long = System.currentTimeMillis(),
    ): DesktopLyricTranslate.BingSession? {
        val ig = BING_IG_REGEX.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: return null
        val tokenMatch = BING_TOKEN_REGEX.find(html) ?: return null
        val key = tokenMatch.groupValues[1]
        val token = tokenMatch.groupValues[2]
        val rawTtl = tokenMatch.groupValues[3].toLongOrNull() ?: MAX_BING_SESSION_TTL_MS
        val safeTtl = (rawTtl - 30_000L).coerceIn(MIN_BING_SESSION_TTL_MS, MAX_BING_SESSION_TTL_MS)
        val iid = BING_IID_REGEX.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "translator.5024"
        return DesktopLyricTranslate.BingSession(
            ig = ig,
            iid = iid,
            key = key,
            token = token,
            cookieHeader = cookieHeader,
            expiresAtMs = nowMs + safeTtl,
        )
    }

    private fun executeBingTranslate(
        session: DesktopLyricTranslate.BingSession,
        text: String,
        bingTo: String,
    ): DesktopLyricTranslate.Response? = runCatching {
        val seq = session.counter.getAndIncrement()
        val url = "https://www.bing.com/ttranslatev3?isVertical=1&&IG=${URLEncoder.encode(session.ig, Charsets.UTF_8)}" +
            "&IID=${URLEncoder.encode(session.iid, Charsets.UTF_8)}.$seq"
        val form = FormBody.Builder()
            .add("fromLang", "auto-detect")
            .add("text", text)
            .add("to", bingTo)
            .add("token", session.token)
            .add("key", session.key)
            .build()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://www.bing.com/translator")
            .header("Origin", "https://www.bing.com")
            .post(form)
        if (session.cookieHeader.isNotBlank()) {
            reqBuilder.header("Cookie", session.cookieHeader)
        }
        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = readBoundedTranslateBody(resp.body, MAX_RESPONSE_BYTES, OVERFLOW_MSG)
            parseBingTranslateResponse(body)
        }
    }.getOrNull()

    fun parseBingTranslateResponse(responseBody: String): DesktopLyricTranslate.Response? {
        val root = runCatching { JSON.parseToJsonElement(responseBody) as? JsonArray }.getOrNull() ?: return null
        val first = root.firstOrNull() as? JsonObject ?: return null
        val translations = first["translations"] as? JsonArray ?: return null
        val firstTr = translations.firstOrNull() as? JsonObject ?: return null
        val text = (firstTr["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val detectedObj = first["detectedLanguage"] as? JsonObject
        val sourceLang = (detectedObj?.get("language") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return DesktopLyricTranslate.Response(text, sourceLang)
    }

    fun translateChunkViaYandex(chunk: List<String>, targetLang: String): DesktopLyricTranslate.Result? = runCatching {
        val tl = URLEncoder.encode(targetLang, Charsets.UTF_8)
        val url = "https://translate.yandex.net/api/v1/tr.json/translate?srv=browser_video_translation&lang=$tl"
        // Send joined lines first so Yandex preserves cross-line context; fall back to per-line array if needed.
        val joinedBody = FormBody.Builder().add("text", chunk.joinToString("\n")).build()
        val joinedReq = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .post(joinedBody)
            .build()
        http.newCall(joinedReq).execute().use { resp ->
            if (resp.isSuccessful) {
                val body = readBoundedTranslateBody(resp.body, MAX_RESPONSE_BYTES, OVERFLOW_MSG)
                val single = parseYandexTranslateResponse(body, expectedCount = 1)
                if (single != null) {
                    val parts = single.lines[0].trimEnd('\r', '\n').split("\n").map { it.trim() }
                    if (parts.size == chunk.size && parts.none { it.isBlank() }) {
                        return DesktopLyricTranslate.Result(parts, single.sourceLanguage)
                    }
                }
            }
        }
        val arrForm = FormBody.Builder()
        for (line in chunk) {
            arrForm.add("text", line)
        }
        val arrReq = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .post(arrForm.build())
            .build()
        http.newCall(arrReq).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = readBoundedTranslateBody(resp.body, MAX_RESPONSE_BYTES, OVERFLOW_MSG)
            parseYandexTranslateResponse(body, chunk.size)
        }
    }.getOrNull()

    fun parseYandexTranslateResponse(responseBody: String, expectedCount: Int): DesktopLyricTranslate.Result? {
        val root = runCatching { JSON.parseToJsonElement(responseBody) as? JsonObject }.getOrNull() ?: return null
        val arr = root["text"] as? JsonArray ?: return null
        if (arr.size != expectedCount) return null
        val translated = arr.map { elem -> (elem as? JsonPrimitive)?.contentOrNull?.trim().orEmpty() }
        if (translated.any { it.isBlank() }) return null
        val langPair = (root["lang"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val sourceLang = langPair.substringBefore('-', "").takeIf { it.isNotBlank() }
        return DesktopLyricTranslate.Result(translated, sourceLang)
    }

    fun translateTextGoogle(text: String, targetLang: String): DesktopLyricTranslate.Response? = runCatching {
        val q = URLEncoder.encode(text, Charsets.UTF_8)
        val tl = URLEncoder.encode(DesktopLyricTranslate.translatorTag(targetLang), Charsets.UTF_8)
        val req = Request.Builder()
            .url("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$tl&dt=t&q=$q")
            .header("User-Agent", BROWSER_UA)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = readBoundedTranslateBody(resp.body, MAX_RESPONSE_BYTES, OVERFLOW_MSG)
            parseGoogleTranslateResponse(body)
        }
    }.getOrNull()

    fun parseGoogleTranslateResponse(responseBody: String): DesktopLyricTranslate.Response? {
        val root = runCatching { JSON.parseToJsonElement(responseBody) as? JsonArray }.getOrNull() ?: return null
        val chunks = root.getOrNull(0) as? JsonArray ?: return null
        val translated = buildString {
            for (entry in chunks) {
                val pair = entry as? JsonArray ?: continue
                val piece = (pair.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: continue
                append(piece)
            }
        }.ifBlank { return null }
        val sourceLang = (root.getOrNull(2) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return DesktopLyricTranslate.Response(translated, sourceLang)
    }
}
