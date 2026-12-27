/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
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
    private const val MAX_CHUNK_CHARS = 900
    private const val MAX_CACHE_ENTRIES = 100

    private val CYRILLIC = Regex("\\p{IsCyrillic}")
    private val NON_CYRILLIC = Regex("[^\\p{IsCyrillic}]+")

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

    private val cache: MutableMap<String, Result> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Result>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>): Boolean =
                size > MAX_CACHE_ENTRIES
        },
    )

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

    internal fun parseBingBootstrap(html: String, cookieHeader: String, nowMs: Long = System.currentTimeMillis()): BingSession? =
        DesktopLyricTranslateBackends.parseBingBootstrap(html, cookieHeader, nowMs)

    internal fun parseBingTranslateResponse(responseBody: String): Response? =
        DesktopLyricTranslateBackends.parseBingTranslateResponse(responseBody)

    internal fun parseYandexTranslateResponse(responseBody: String, expectedCount: Int): Result? =
        DesktopLyricTranslateBackends.parseYandexTranslateResponse(responseBody, expectedCount)

    internal fun parseGoogleTranslateResponse(responseBody: String): Response? =
        DesktopLyricTranslateBackends.parseGoogleTranslateResponse(responseBody)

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
        fun tryBing(): Result? = translateChunkWithFallback(chunk, targetLang, DesktopLyricTranslateBackends::translateTextBing)
        fun tryYandex(): Result? = if (yandexTag in DesktopLyricTranslateBackends.YANDEX_SUPPORTED_TAGS) {
            DesktopLyricTranslateBackends.translateChunkViaYandex(chunk, yandexTag)
        } else {
            null
        }
        fun tryGoogle(): Result? = translateChunkWithFallback(chunk, targetLang, DesktopLyricTranslateBackends::translateTextGoogle)

        return when (provider) {
            DesktopLyricsTranslateProvider.YANDEX -> tryYandex() ?: tryBing() ?: tryGoogle()
            DesktopLyricsTranslateProvider.GOOGLE -> tryGoogle() ?: tryBing() ?: tryYandex()
            DesktopLyricsTranslateProvider.AUTO,
            DesktopLyricsTranslateProvider.AI,
            DesktopLyricsTranslateProvider.BING,
            -> tryBing() ?: tryYandex() ?: tryGoogle()
        }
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
}
