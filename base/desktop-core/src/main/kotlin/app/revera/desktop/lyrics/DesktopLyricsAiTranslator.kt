/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DesktopLyricsTranslateConfig(
    val provider: DesktopLyricsTranslateProvider = DesktopLyricsTranslateProvider.AUTO,
    val aiBaseUrl: String = "",
    val aiModel: String = "",
    val aiApiKey: String = "",
    val uncensoredSlang: Boolean = true,
    val trackTitle: String = "",
    val trackArtist: String = "",
) {
    val hasAiConfigured: Boolean
        get() = aiBaseUrl.isNotBlank() && aiModel.isNotBlank()

    fun cacheSignature(): String = buildString {
        append(provider.name)
        if (provider == DesktopLyricsTranslateProvider.AI ||
            (provider == DesktopLyricsTranslateProvider.AUTO && hasAiConfigured)
        ) {
            append('|')
            append(aiBaseUrl.trim().lowercase(Locale.ROOT))
            append('|')
            append(aiModel.trim())
            append('|')
            append(if (uncensoredSlang) "raw" else "clean")
        }
    }
}

data class DesktopLyricsAiPreset(
    val id: String,
    val label: String,
    val baseUrl: String,
    val defaultModel: String,
    val requiresKey: Boolean,
)

data class DesktopLyricsAiTestResult(
    val ok: Boolean,
    val preview: String? = null,
    val error: String? = null,
)

/**
 * OpenAI-compatible Chat Completions lyrics translator for slang-accurate, context-aware,
 * and uncensored profanity translation using local (Ollama / LM Studio) or cloud LLMs.
 */
object DesktopLyricsAiTranslator {
    private const val MAX_RESPONSE_BYTES = 1024 * 1024
    private const val MAX_BATCH_LINES = 50
    private const val DEFAULT_OLLAMA_PORT = 11434
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val JSON = Json { ignoreUnknownKeys = true }
    private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?</think>")
    private val CODE_FENCE_START = Regex("^```[a-zA-Z0-9_-]*\\s*")
    private val CODE_FENCE_END = Regex("\\s*```$")
    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "[::1]")

    fun defaultLocalOllamaBaseUrl(): String =
        HttpUrl.Builder()
            .scheme("http")
            .host(InetAddress.getLoopbackAddress().hostAddress)
            .port(DEFAULT_OLLAMA_PORT)
            .addPathSegment("v1")
            .build()
            .toString()

    val PRESETS: List<DesktopLyricsAiPreset> = listOf(
        DesktopLyricsAiPreset(
            id = "ollama",
            label = "Ollama (Local)",
            baseUrl = defaultLocalOllamaBaseUrl(),
            defaultModel = "qwen2.5:7b",
            requiresKey = false,
        ),
        DesktopLyricsAiPreset(
            id = "groq",
            label = "Groq (Free)",
            baseUrl = "https://api.groq.com/openai/v1",
            defaultModel = "llama-3.3-70b-versatile",
            requiresKey = true,
        ),
        DesktopLyricsAiPreset(
            id = "openrouter",
            label = "OpenRouter (Free)",
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "meta-llama/llama-3.3-70b-instruct:free",
            requiresKey = true,
        ),
        DesktopLyricsAiPreset(
            id = "deepseek",
            label = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-chat",
            requiresKey = true,
        ),
        DesktopLyricsAiPreset(
            id = "gemini",
            label = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            defaultModel = "gemini-helium",
            requiresKey = true,
        ),
    )

    private val aiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(105, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun isLoopbackUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        return parsed.host.lowercase(Locale.ROOT) in LOOPBACK_HOSTS
    }

    fun resolveChatCompletionsUrl(rawBaseUrl: String): String? {
        val trimmed = rawBaseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        val isHttps = parsed.scheme.equals("https", ignoreCase = true)
        val isLocalHttp = parsed.scheme.equals("http", ignoreCase = true) &&
            parsed.host.lowercase(Locale.ROOT) in LOOPBACK_HOSTS
        if (!isHttps && !isLocalHttp) return null
        return if (trimmed.endsWith("/chat/completions", ignoreCase = true)) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    fun resolveOllamaTagsUrl(rawBaseUrl: String = defaultLocalOllamaBaseUrl()): String? {
        val parsed = rawBaseUrl.trim().toHttpUrlOrNull() ?: return null
        val isLocal = parsed.host.lowercase(Locale.ROOT) in LOOPBACK_HOSTS
        if (!isLocal) return null
        val portSuffix = if (parsed.port != 80 && parsed.port != 443) ":${parsed.port}" else ""
        return "${parsed.scheme}://${parsed.host}$portSuffix/api/tags"
    }

    fun probeLocalOllamaModels(rawBaseUrl: String = defaultLocalOllamaBaseUrl()): List<String> =
        runCatching {
            val url = resolveOllamaTagsUrl(rawBaseUrl) ?: return emptyList()
            val req = Request.Builder().url(url).get().build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = readBoundedBody(resp.body) ?: return emptyList()
                parseOllamaTagsResponse(body)
            }
        }.getOrDefault(emptyList())

    internal fun parseOllamaTagsResponse(responseBody: String): List<String> {
        val root = runCatching { JSON.parseToJsonElement(responseBody) as? JsonObject }.getOrNull() ?: return emptyList()
        val models = root["models"] as? JsonArray ?: return emptyList()
        return models.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct()
    }

    fun buildSystemPrompt(
        targetLang: String,
        uncensoredSlang: Boolean,
        trackTitle: String = "",
        trackArtist: String = "",
    ): String {
        val langLabel = displayLanguageName(targetLang)
        val contextLine = buildList {
            if (trackTitle.isNotBlank()) add("Track: $trackTitle")
            if (trackArtist.isNotBlank()) add("Artist: $trackArtist")
        }.joinToString(" | ")
        val toneRule = if (uncensoredSlang) {
            "Preserve raw street tone, aggressive energy, drug/street references, and explicit profanity/swearing naturally in $langLabel. " +
                "Use authentic, uncensored native swear words and street slang matching the intensity of the original - " +
                "never censor, soften, asterisk out, or sanitize profanity into polite phrasing."
        } else {
            "Translate slang, idioms, and metaphors into natural conversational $langLabel while preserving meaning and rhythm."
        }
        return buildString {
            append("You are an expert music and hip-hop lyrics translator translating into $langLabel (BCP-47: $targetLang). ")
            if (contextLine.isNotBlank()) {
                append("Song context: $contextLine. ")
            }
            append("Interpret AAVE, underground rap, trap, drill, plugg, internet slang, metaphors, and double entendres from full-song context rather than translating idioms literally. ")
            append(toneRule)
            append(" Keep artist names, brand names, ad-libs, and proper nouns recognizable. ")
            append("If a line is already mostly in $langLabel, translate only foreign parts and keep native parts intact. ")
            append("Return ONLY a valid JSON array of strings with the EXACT same length and 1-to-1 order as the input JSON array. ")
            append("No markdown fences, no commentary, no explanations.")
        }
    }

    fun translateLines(
        uniqueLines: List<String>,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): DesktopLyricTranslate.Result? {
        if (uniqueLines.isEmpty()) return DesktopLyricTranslate.Result(emptyList(), null)
        val endpoint = resolveChatCompletionsUrl(config.aiBaseUrl) ?: return null
        val model = config.aiModel.trim().ifEmpty { return null }
        val apiKey = config.aiApiKey.trim()
        if (!isLoopbackUrl(endpoint) && apiKey.isEmpty()) return null

        val batches = uniqueLines.chunked(MAX_BATCH_LINES)
        val combined = ArrayList<String>(uniqueLines.size)
        for (batch in batches) {
            val translated = requestBatch(
                endpoint = endpoint,
                model = model,
                apiKey = apiKey,
                lines = batch,
                targetLang = targetLang,
                config = config,
            ) ?: return null
            if (translated.size != batch.size) return null
            combined.addAll(translated)
        }
        return DesktopLyricTranslate.Result(lines = combined, sourceLanguage = null)
    }

    fun testConnection(
        config: DesktopLyricsTranslateConfig,
        targetLang: String,
    ): DesktopLyricsAiTestResult {
        val endpoint = resolveChatCompletionsUrl(config.aiBaseUrl)
            ?: return DesktopLyricsAiTestResult(
                ok = false,
                error = "Invalid URL. Use https://... or a local loopback endpoint.",
            )
        val model = config.aiModel.trim()
        if (model.isEmpty()) {
            return DesktopLyricsAiTestResult(ok = false, error = "Enter a model name first.")
        }
        val apiKey = config.aiApiKey.trim()
        if (!isLoopbackUrl(endpoint) && apiKey.isEmpty()) {
            return DesktopLyricsAiTestResult(ok = false, error = "API key is required for cloud providers.")
        }
        val sample = listOf("No cap I'm finna pull up, don't kill my drip, fuck that shit")
        return try {
            val raw = executeChatRequest(
                endpoint = endpoint,
                model = model,
                apiKey = apiKey,
                lines = sample,
                targetLang = targetLang,
                config = config,
            )
            val parsed = parseAiJsonArrayResponse(raw, expectedCount = 1)
                ?: return DesktopLyricsAiTestResult(ok = false, error = "Model replied in unexpected format.")
            DesktopLyricsAiTestResult(ok = true, preview = parsed[0])
        } catch (e: IOException) {
            DesktopLyricsAiTestResult(ok = false, error = e.message ?: "Connection failed")
        }
    }

    private fun requestBatch(
        endpoint: String,
        model: String,
        apiKey: String,
        lines: List<String>,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): List<String>? = runCatching {
        val raw = executeChatRequest(endpoint, model, apiKey, lines, targetLang, config)
        parseAiJsonArrayResponse(raw, expectedCount = lines.size)
    }.getOrNull()

    private fun executeChatRequest(
        endpoint: String,
        model: String,
        apiKey: String,
        lines: List<String>,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): String {
        val systemPrompt = buildSystemPrompt(
            targetLang = targetLang,
            uncensoredSlang = config.uncensoredSlang,
            trackTitle = config.trackTitle,
            trackArtist = config.trackArtist,
        )
        val userPayload = buildJsonArray {
            for (line in lines) add(JsonPrimitive(line))
        }.toString()
        val bodyJson = buildJsonObject {
            put("model", model)
            put("temperature", 0.25)
            put(
                "messages",
                buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", userPayload)
                    })
                },
            )
        }.toString()

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("HTTP-Referer", "https://revera.caruno.wtf")
            .header("X-Title", "Revera Desktop")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
        if (apiKey.isNotEmpty()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }

        aiClient.newCall(reqBuilder.build()).execute().use { resp ->
            val responseText = readBoundedBody(resp.body).orEmpty()
            if (!resp.isSuccessful) {
                val detail = extractApiError(responseText)
                throw IOException("HTTP ${resp.code}${if (detail != null) ": $detail" else ""}")
            }
            return extractAssistantContent(responseText)
                ?: throw IOException("Empty assistant response")
        }
    }

    internal fun extractAssistantContent(responseBody: String): String? {
        val root = runCatching { JSON.parseToJsonElement(responseBody) as? JsonObject }.getOrNull() ?: return null
        val choices = root["choices"] as? JsonArray ?: return null
        val first = choices.firstOrNull() as? JsonObject ?: return null
        val message = first["message"] as? JsonObject ?: return null
        return (message["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    internal fun parseAiJsonArrayResponse(rawContent: String, expectedCount: Int): List<String>? {
        if (expectedCount <= 0) return emptyList()
        var cleaned = THINK_BLOCK_REGEX.replace(rawContent, "").trim()
        cleaned = CODE_FENCE_START.replace(cleaned, "")
        cleaned = CODE_FENCE_END.replace(cleaned, "").trim()

        val direct = parseJsonStringArray(cleaned, expectedCount)
        if (direct != null) return direct

        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start >= 0 && end > start) {
            return parseJsonStringArray(cleaned.substring(start, end + 1), expectedCount)
        }
        return null
    }

    private fun parseJsonStringArray(candidate: String, expectedCount: Int): List<String>? {
        val elem = runCatching { JSON.parseToJsonElement(candidate) }.getOrNull() ?: return null
        val array = when (elem) {
            is JsonArray -> elem
            is JsonObject -> elem.values.firstOrNull { it is JsonArray } as? JsonArray
            else -> null
        } ?: return null
        if (array.size != expectedCount) return null
        val out = array.map { item ->
            (item as? JsonPrimitive)?.contentOrNull
                ?.replace('\r', ' ')
                ?.replace('\n', ' ')
                ?.trim()
                .orEmpty()
        }
        return out.takeIf { list -> list.none { it.isBlank() } }
    }

    internal fun extractApiError(body: String): String? {
        val parsed = runCatching { JSON.parseToJsonElement(body) }.getOrNull() ?: return null
        val root = when (parsed) {
            is JsonObject -> parsed
            is JsonArray -> parsed.firstOrNull() as? JsonObject
            else -> null
        } ?: return null
        val err = root["error"]
        return when (err) {
            is JsonObject -> (err["message"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(200)
            is JsonPrimitive -> err.contentOrNull?.trim()?.take(200)
            else -> null
        }
    }

    private fun displayLanguageName(tag: String): String {
        val locale = Locale.forLanguageTag(tag.replace('_', '-'))
        val name = locale.getDisplayLanguage(Locale.ENGLISH).trim()
        return name.ifEmpty { tag }
    }

    private fun readBoundedBody(body: okhttp3.ResponseBody): String? {
        if (body.contentLength() > MAX_RESPONSE_BYTES) throw IOException("AI translate response too large")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8_192)
        var total = 0
        body.byteStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > MAX_RESPONSE_BYTES) throw IOException("AI translate response too large")
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray().decodeToString()
    }
}
