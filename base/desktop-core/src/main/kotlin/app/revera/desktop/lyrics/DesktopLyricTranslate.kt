/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.extensions.SafeNet
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Context-aware neural lyric line translator:
 * 1. Primary: Microsoft Bing Neural Translator (`www.bing.com/ttranslatev3`), which natively
 *    understands modern rap/pop/internet slang, idioms, and verse context across languages
 *    without any hardcoded dictionaries or API keys, caching its session token for reuse.
 * 2. Fallback 1: Yandex Neural Translate (`translate.yandex.net`, query-scoped `srv` + `lang`).
 * 3. Fallback 2: Google Translate (`translate.googleapis.com/translate_a/single`) with recursive
 *    line-split recovery.
 * 4. In-memory LRU cache (100 entries) keyed by track + provider + target language.
 */
object DesktopLyricTranslate {
    private const val MAX_RESPONSE_BYTES = 1024 * 1024
    private const val MAX_CHUNK_CHARS = 900
    private const val MAX_CACHE_ENTRIES = 100
    private const val MAX_BING_SESSION_TTL_MS = 45L * 60_000L
    private const val MIN_BING_SESSION_TTL_MS = 60_000L
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val CYRILLIC = Regex("\\p{IsCyrillic}")
    private val NON_CYRILLIC = Regex("[^\\p{IsCyrillic}]+")
    private val BING_IG_REGEX = Regex("""IG:"([^"]+)"""")
    private val BING_IID_REGEX = Regex("""data-iid="([^"]+)"""")
    private val BING_TOKEN_REGEX = Regex("""params_AbusePreventionHelper\s*=\s*\[(\d+),"([^"]+)",(\d+)]""")
    private val JSON = Json { ignoreUnknownKeys = true }

    private val YANDEX_SUPPORTED_TAGS = setOf(
        "ru", "uk", "be", "bg", "sr", "hr", "bs", "sl", "sk", "cs", "pl",
        "az", "tr", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "fi",
        "no", "el", "ro", "hu", "lt", "lv", "et", "ja", "ko", "zh", "ar",
    )

    data class Result(
        val lines: List<String>,
        val sourceLanguage: String?,
    )

    internal data class Response(
        val text: String,
        val sourceLanguage: String?,
    )

    internal data class BingSession(
        val ig: String,
        val iid: String,
        val key: String,
        val token: String,
        val cookieHeader: String,
        val expiresAtMs: Long,
        val counter: AtomicInteger = AtomicInteger(1),
    )

    private val bingLock = Any()
    @Volatile
    private var cachedBingSession: BingSession? = null

    private val cache: MutableMap<String, Result> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Result>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>): Boolean =
                size > MAX_CACHE_ENTRIES
        },
    )

    private val http: OkHttpClient by lazy {
        SafeNet.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val chunkPool by lazy {
        val nextId = AtomicInteger(1)
        Executors.newFixedThreadPool(3) { runnable ->
            Thread(runnable, "revera-translate-${nextId.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    }

    fun resolveTargetLanguage(
        lyricsTranslateLanguage: String?,
        appLanguage: String?,
        systemLocale: Locale = Locale.getDefault(),
    ): String {
        val explicit = lyricsTranslateLanguage?.trim()?.takeIf { it.isNotEmpty() && !it.equals("system", ignoreCase = true) }
        if (explicit != null) return explicit
        val app = appLanguage?.trim()?.takeIf { it.isNotEmpty() && !it.equals("system", ignoreCase = true) }
        if (app != null) return app
        return systemLocale.toLanguageTag().ifBlank { "en" }
    }

    fun translatorTag(tag: String): String {
        val normalized = tag.trim().replace('_', '-')
        if (normalized.isEmpty()) return "en"
        val lang = normalized.substringBefore('-').lowercase(Locale.ROOT)
        val region = normalized.substringAfter('-', "").uppercase(Locale.ROOT)
        return when (lang) {
            "zh" -> if (region == "TW" || region == "HK" || region == "HANT") "zh-TW" else "zh-CN"
            "pt" -> if (region == "PT") "pt-PT" else "pt"
            "in" -> "id"
            "iw" -> "he"
            "nb" -> "no"
            else -> lang
        }
    }

    internal fun bingTargetTag(tag: String): String = when (val canonical = translatorTag(tag)) {
        "zh-CN" -> "zh-Hans"
        "zh-TW" -> "zh-Hant"
        "no" -> "nb"
        "tl" -> "fil"
        "sr" -> "sr-Cyrl"
        "mn" -> "mn-Cyrl"
        else -> canonical
    }

    fun cached(cacheKey: String): Result? = cache[cacheKey]

    fun cacheKey(
        lyrics: DesktopLyrics,
        targetLang: String,
        config: DesktopLyricsTranslateConfig = DesktopLyricsTranslateConfig(),
    ): String = "${lyrics.trackKey}|${lyrics.provider}|${translatorTag(targetLang)}|${config.cacheSignature()}"

    fun putCached(cacheKey: String, result: Result) {
        cache[cacheKey] = result
    }

    fun clearCache() {
        cache.clear()
    }

    fun sourceTranslationsFor(lyrics: DesktopLyrics, targetLang: String): List<String?>? {
        val sourceLang = lyrics.translationLanguage?.takeIf { it.isNotBlank() } ?: return null
        if (!translatorTag(sourceLang).equals(translatorTag(targetLang), ignoreCase = true)) return null
        if (lyrics.lines.none { !it.translation.isNullOrBlank() }) return null
        return lyrics.lines.map { it.translation?.trim()?.takeIf { t -> t.isNotEmpty() } }
    }

    fun translateLines(lines: List<String>, targetLang: String): Result? =
        translateLines(lines, targetLang, DesktopLyricsTranslateConfig())

    fun translateLines(
        lines: List<String>,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): Result? {
        if (lines.isEmpty()) return Result(emptyList(), null)
        val shouldTryAi = config.hasAiConfigured && (
            config.provider == DesktopLyricsTranslateProvider.AI ||
                config.provider == DesktopLyricsTranslateProvider.AUTO
            )
        if (shouldTryAi) {
            translateWithDeduplication(lines) { unique ->
                DesktopLyricsAiTranslator.translateLines(unique, targetLang, config)
            }?.let { return it }
        }
        return translateLinesWithProvider(
            lines = lines,
            targetLang = targetLang,
            batchProvider = { chunk, lang -> translateBatchForProvider(chunk, lang, config.provider) },
        )
    }

    internal fun translateLines(
        lines: List<String>,
        targetLang: String,
        request: (String, String) -> Response?,
    ): Result? = translateLinesWithProvider(
        lines = lines,
        targetLang = targetLang,
        batchProvider = { chunk, lang -> translateChunkWithFallback(chunk, lang, request) },
    )

    private fun translateLinesWithProvider(
        lines: List<String>,
        targetLang: String,
        batchProvider: (List<String>, String) -> Result?,
    ): Result? {
        if (lines.isEmpty()) return Result(emptyList(), null)

        // Preserve Cyrillic spans locally in mixed RU+EN songs and translate non-Cyrillic spans in batches.
        if (translatorTag(targetLang) == "ru" && lines.any { CYRILLIC.containsMatchIn(it) }) {
            val spans = lines.map { line ->
                NON_CYRILLIC.findAll(line).mapNotNull { match ->
                    val start = match.value.indexOfFirst { it.isLetter() }
                    val end = match.value.indexOfLast { it.isLetter() }
                    if (start < 0) null else (match.range.first + start)..(match.range.first + end)
                }.toList()
            }
            val fragments = lines.indices.flatMap { i -> spans[i].map { lines[i].substring(it) } }.distinct()
            if (fragments.isEmpty()) return Result(lines, "ru")
            val batchResult = translateChunked(fragments, targetLang, batchProvider) ?: return null
            val byFragment = fragments.zip(batchResult.lines).toMap()
            return Result(
                lines = lines.mapIndexed { i, line ->
                    val rebuilt = StringBuilder(line)
                    for (span in spans[i].asReversed()) {
                        rebuilt.replace(span.first, span.last + 1, byFragment.getValue(line.substring(span)))
                    }
                    rebuilt.toString()
                },
                sourceLanguage = batchResult.sourceLanguage,
            )
        }

        return translateWithDeduplication(lines) { unique ->
            translateChunked(unique, targetLang, batchProvider)
        }
    }

    private fun translateWithDeduplication(
        lines: List<String>,
        translateUnique: (List<String>) -> Result?,
    ): Result? {
        val indices = lines.indices.filter { isTranslatableLine(lines[it]) }
        if (indices.isEmpty()) return Result(lines.map { "" }, null)
        val uniqueOrdered = LinkedHashSet<String>(indices.size)
        for (idx in indices) {
            uniqueOrdered.add(lines[idx].trim())
        }
        val uniqueList = uniqueOrdered.toList()
        val batchResult = translateUnique(uniqueList) ?: return null
        if (batchResult.lines.size != uniqueList.size) return null
        val translatedByLine = HashMap<String, String>(uniqueList.size)
        for (i in uniqueList.indices) {
            translatedByLine[uniqueList[i]] = batchResult.lines[i]
        }
        val out = MutableList(lines.size) { "" }
        for (idx in indices) {
            out[idx] = translatedByLine[lines[idx].trim()].orEmpty()
        }
        return Result(out, batchResult.sourceLanguage)
    }

    fun hasChanges(original: List<String>, translated: List<String>): Boolean =
        original.size == translated.size && original.indices.any { i ->
            val src = original[i].trim()
            val dst = translated[i].trim()
            src.isNotEmpty() && src != "\u266A" && dst.isNotEmpty() && !src.equals(dst, ignoreCase = true)
        }

    fun isTranslatableLine(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.isNotEmpty() && trimmed != "\u266A"
    }

    private fun translateChunked(
        items: List<String>,
        targetLang: String,
        batchProvider: (List<String>, String) -> Result?,
    ): Result? {
        if (items.isEmpty()) return Result(emptyList(), null)
        val chunks = chunkByCharLimit(items, MAX_CHUNK_CHARS)
        if (chunks.size == 1) {
            val single = batchProvider(chunks[0], targetLang) ?: return null
            return single.takeIf { it.lines.size == chunks[0].size }
        }
        val futures = chunks.map { chunk ->
            CompletableFuture.supplyAsync({ batchProvider(chunk, targetLang) }, chunkPool)
        }
        val combined = ArrayList<String>(items.size)
        var detectedSource: String? = null
        for (idx in chunks.indices) {
            val chunkRes = runCatching { futures[idx].join() }.getOrNull() ?: return null
            if (chunkRes.lines.size != chunks[idx].size) return null
            if (detectedSource == null && !chunkRes.sourceLanguage.isNullOrBlank()) {
                detectedSource = chunkRes.sourceLanguage
            }
            combined.addAll(chunkRes.lines)
        }
        return Result(combined, detectedSource)
    }

    private fun translateBatchForProvider(
        chunk: List<String>,
        targetLang: String,
        provider: DesktopLyricsTranslateProvider,
    ): Result? {
        val yandexTag = translatorTag(targetLang).substringBefore('-').lowercase(Locale.ROOT)
        fun tryBing(): Result? = translateChunkWithFallback(chunk, targetLang, ::translateTextBing)
        fun tryYandex(): Result? = if (yandexTag in YANDEX_SUPPORTED_TAGS) {
            translateChunkViaYandex(chunk, yandexTag)
        } else {
            null
        }
        fun tryGoogle(): Result? = translateChunkWithFallback(chunk, targetLang, ::translateTextGoogle)

        return when (provider) {
            DesktopLyricsTranslateProvider.YANDEX -> tryYandex() ?: tryBing() ?: tryGoogle()
            DesktopLyricsTranslateProvider.GOOGLE -> tryGoogle() ?: tryBing() ?: tryYandex()
            DesktopLyricsTranslateProvider.AUTO,
            DesktopLyricsTranslateProvider.AI,
            DesktopLyricsTranslateProvider.BING,
            -> tryBing() ?: tryYandex() ?: tryGoogle()
        }
    }

    private fun translateTextBing(text: String, targetLang: String): Response? {
        val bingTo = bingTargetTag(targetLang)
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

    private fun getOrCreateBingSession(forceRefresh: Boolean): BingSession? {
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

    private fun fetchBingSession(nowMs: Long): BingSession? = runCatching {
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
            val html = readBoundedBody(resp.body) ?: return null
            parseBingBootstrap(html, cookies, nowMs)
        }
    }.getOrNull()

    internal fun parseBingBootstrap(html: String, cookieHeader: String, nowMs: Long = System.currentTimeMillis()): BingSession? {
        val ig = BING_IG_REGEX.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: return null
        val tokenMatch = BING_TOKEN_REGEX.find(html) ?: return null
        val key = tokenMatch.groupValues[1]
        val token = tokenMatch.groupValues[2]
        val rawTtl = tokenMatch.groupValues[3].toLongOrNull() ?: MAX_BING_SESSION_TTL_MS
        val safeTtl = (rawTtl - 30_000L).coerceIn(MIN_BING_SESSION_TTL_MS, MAX_BING_SESSION_TTL_MS)
        val iid = BING_IID_REGEX.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "translator.5024"
        return BingSession(
            ig = ig,
            iid = iid,
            key = key,
            token = token,
            cookieHeader = cookieHeader,
            expiresAtMs = nowMs + safeTtl,
        )
    }

    private fun executeBingTranslate(session: BingSession, text: String, bingTo: String): Response? = runCatching {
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
            val body = readBoundedBody(resp.body) ?: return null
            parseBingTranslateResponse(body)
        }
    }.getOrNull()

    internal fun parseBingTranslateResponse(responseBody: String): Response? {
        val root = runCatching { JSON.parseToJsonElement(responseBody) as? JsonArray }.getOrNull() ?: return null
        val first = root.firstOrNull() as? JsonObject ?: return null
        val translations = first["translations"] as? JsonArray ?: return null
        val firstTr = translations.firstOrNull() as? JsonObject ?: return null
        val text = (firstTr["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val detectedObj = first["detectedLanguage"] as? JsonObject
        val sourceLang = (detectedObj?.get("language") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return Response(text, sourceLang)
    }

    private fun translateChunkViaYandex(chunk: List<String>, targetLang: String): Result? = runCatching {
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
                val body = readBoundedBody(resp.body)
                if (body != null) {
                    val single = parseYandexTranslateResponse(body, expectedCount = 1)
                    if (single != null) {
                        val parts = single.lines[0].trimEnd('\r', '\n').split("\n").map { it.trim() }
                        if (parts.size == chunk.size && parts.none { it.isBlank() }) {
                            return Result(parts, single.sourceLanguage)
                        }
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
            val body = readBoundedBody(resp.body) ?: return null
            parseYandexTranslateResponse(body, chunk.size)
        }
    }.getOrNull()

    internal fun parseYandexTranslateResponse(responseBody: String, expectedCount: Int): Result? {
        val root = runCatching { JSON.parseToJsonElement(responseBody) as? JsonObject }.getOrNull() ?: return null
        val arr = root["text"] as? JsonArray ?: return null
        if (arr.size != expectedCount) return null
        val translated = arr.map { elem -> (elem as? JsonPrimitive)?.contentOrNull?.trim().orEmpty() }
        if (translated.any { it.isBlank() }) return null
        val langPair = (root["lang"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val sourceLang = langPair.substringBefore('-', "").takeIf { it.isNotBlank() }
        return Result(translated, sourceLang)
    }

    private fun translateChunkWithFallback(
        chunk: List<String>,
        targetLang: String,
        request: (String, String) -> Response?,
    ): Result? {
        val response = request(chunk.joinToString("\n"), targetLang) ?: return null
        val parts = response.text.trimEnd('\r', '\n').split("\n").map { it.trim() }
        if (parts.size == chunk.size && parts.none { it.isBlank() }) {
            return Result(parts, response.sourceLanguage)
        }
        if (chunk.size == 1) {
            val single = response.text.replace('\r', ' ').replace('\n', ' ').trim()
            return if (single.isBlank()) null else Result(listOf(single), response.sourceLanguage)
        }
        val mid = chunk.size / 2
        val left = translateChunkWithFallback(chunk.subList(0, mid), targetLang, request) ?: return null
        val right = translateChunkWithFallback(chunk.subList(mid, chunk.size), targetLang, request) ?: return null
        return Result(left.lines + right.lines, left.sourceLanguage ?: right.sourceLanguage)
    }

    private fun chunkByCharLimit(items: List<String>, maxChars: Int): List<List<String>> {
        val chunks = ArrayList<List<String>>()
        var current = ArrayList<String>()
        var chars = 0
        for (item in items) {
            val nextLen = item.length + 1
            if (current.isNotEmpty() && chars + nextLen > maxChars) {
                chunks.add(current)
                current = ArrayList()
                chars = 0
            }
            current.add(item)
            chars += nextLen
        }
        if (current.isNotEmpty()) chunks.add(current)
        return chunks
    }

    private fun translateTextGoogle(text: String, targetLang: String): Response? = runCatching {
        val q = URLEncoder.encode(text, Charsets.UTF_8)
        val tl = URLEncoder.encode(translatorTag(targetLang), Charsets.UTF_8)
        val req = Request.Builder()
            .url("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$tl&dt=t&q=$q")
            .header("User-Agent", BROWSER_UA)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = readBoundedBody(resp.body) ?: return null
            parseGoogleTranslateResponse(body)
        }
    }.getOrNull()

    private fun readBoundedBody(body: okhttp3.ResponseBody): String? {
        if (body.contentLength() > MAX_RESPONSE_BYTES) throw IOException("Translate response too large")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8_192)
        var total = 0
        body.byteStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > MAX_RESPONSE_BYTES) throw IOException("Translate response too large")
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray().decodeToString()
    }

    internal fun parseGoogleTranslateResponse(responseBody: String): Response? {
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
        return Response(translated, sourceLang)
    }
}
