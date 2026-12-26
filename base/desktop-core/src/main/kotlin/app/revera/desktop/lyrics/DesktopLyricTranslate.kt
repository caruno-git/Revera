/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.extensions.SafeNet
import app.revera.desktop.contracts.DesktopLyrics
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
import java.util.concurrent.TimeUnit

/**
 * Neural lyric line translator combining:
 * 1. Slang & music idiom normalization ([DesktopLyricsSlangNormalizer]) for English rap/pop lyrics
 * 2. Yandex Neural Translate API (array-preserving batch POST, preferred for Russian/Slavic/CIS/European)
 * 3. Google Translate fallback with bounded chunking & recursive split recovery
 * 4. In-memory LRU cache (100 entries) keyed by track + provider + target language.
 */
object DesktopLyricTranslate {
    private const val MAX_RESPONSE_BYTES = 1024 * 1024
    private const val MAX_CHUNK_CHARS = 1_400
    private const val MAX_CACHE_ENTRIES = 100
    private val CYRILLIC = Regex("\\p{IsCyrillic}")
    private val NON_CYRILLIC = Regex("[^\\p{IsCyrillic}]+")
    private val JSON = Json { ignoreUnknownKeys = true }

    // Languages where Yandex Neural MT gives notably stronger idiomatic/slang results and supports exact tags.
    private val YANDEX_PREFERRED_TAGS = setOf(
        "ru", "uk", "be", "bg", "sr", "hr", "bs", "sl", "sk", "cs", "pl",
        "az", "tr", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "fi", "no", "el", "ro", "hu", "lt", "lv", "et",
    )

    data class Result(
        val lines: List<String>,
        val sourceLanguage: String?,
    )

    internal data class Response(
        val text: String,
        val sourceLanguage: String?,
    )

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

    fun cached(cacheKey: String): Result? = cache[cacheKey]

    fun cacheKey(lyrics: DesktopLyrics, targetLang: String): String =
        "${lyrics.trackKey}|${lyrics.provider}|${translatorTag(targetLang)}"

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
        translateLinesWithProvider(
            lines = lines,
            targetLang = targetLang,
            batchProvider = ::translateBatchViaNetwork,
        )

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
            val prepared = DesktopLyricsSlangNormalizer.normalizeBatch(fragments, targetLang)
            val batchResult = translateChunked(prepared, targetLang, batchProvider) ?: return null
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

        val indices = lines.indices.filter { isTranslatableLine(lines[it]) }
        if (indices.isEmpty()) return Result(lines.map { "" }, null)
        val rawNonBlank = indices.map { lines[it].trim() }
        val prepared = DesktopLyricsSlangNormalizer.normalizeBatch(rawNonBlank, targetLang)
        val batchResult = translateChunked(prepared, targetLang, batchProvider) ?: return null
        val out = MutableList(lines.size) { "" }
        indices.forEachIndexed { j, lineIdx ->
            out[lineIdx] = batchResult.lines[j]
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
        val combined = ArrayList<String>(items.size)
        var detectedSource: String? = null
        for (chunk in chunks) {
            val chunkRes = batchProvider(chunk, targetLang) ?: return null
            if (chunkRes.lines.size != chunk.size) return null
            if (detectedSource == null && !chunkRes.sourceLanguage.isNullOrBlank()) {
                detectedSource = chunkRes.sourceLanguage
            }
            combined.addAll(chunkRes.lines)
        }
        return Result(combined, detectedSource)
    }

    private fun translateBatchViaNetwork(chunk: List<String>, targetLang: String): Result? {
        val tag = translatorTag(targetLang)
        val yandexTag = tag.substringBefore('-').lowercase(Locale.ROOT)
        if (yandexTag in YANDEX_PREFERRED_TAGS) {
            translateChunkViaYandex(chunk, yandexTag)?.let { return it }
        }
        return translateChunkWithFallback(chunk, targetLang, ::translateTextGoogle)
    }

    private fun translateChunkViaYandex(chunk: List<String>, targetLang: String): Result? = runCatching {
        val form = FormBody.Builder()
            .add("srv", "browser_video_translation")
            .add("lang", targetLang)
        for (line in chunk) {
            form.add("text", line)
        }
        val req = Request.Builder()
            .url("https://translate.yandex.net/api/v1/tr.json/translate")
            .header("User-Agent", "Mozilla/5.0")
            .post(form.build())
            .build()
        http.newCall(req).execute().use { resp ->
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
            .header("User-Agent", "Mozilla/5.0")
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
