/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import app.revera.desktop.contracts.DesktopLyricsTranslationNotice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLyricsStateController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class DesktopLyricsTranslationAndProviderTest {

    private class FakeSettingsStore(initial: DesktopSettings) : DesktopSettingsStore {
        private val state = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = state.asStateFlow()
        override fun current(): DesktopSettings = state.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
            val next = transform(state.value)
            state.value = next
            return next
        }
        override suspend fun reload(): DesktopSettings = state.value
        override suspend fun reset(): DesktopSettings {
            state.value = DesktopSettings()
            return state.value
        }
    }

    private class NoopLogger : DesktopLogger {
        override val entries: StateFlow<List<DesktopLogEntry>> = MutableStateFlow(emptyList())
        override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) = Unit
        override suspend fun exportDiagnostics(destination: File): File = destination
    }

    private class StubResolver(
        private val providers: List<String>,
        private val handler: suspend (DesktopAudioTrack, String?, Boolean) -> DesktopLyrics?,
    ) : DesktopLyricsResolver {
        override suspend fun resolve(
            track: DesktopAudioTrack,
            preferredProvider: String?,
            forceRefresh: Boolean,
        ): DesktopLyrics? = handler(track, preferredProvider, forceRefresh)

        override fun cached(trackKey: String): DesktopLyrics? = null
        override fun availableProviders(): List<String> = providers
        override suspend fun clearCache() = Unit
    }

    @Test
    fun translatorTagAndTargetLanguageResolutionMatchMobileRules() {
        assertEquals("zh-CN", DesktopLyricTranslate.translatorTag("zh"))
        assertEquals("zh-CN", DesktopLyricTranslate.translatorTag("zh-CN"))
        assertEquals("zh-TW", DesktopLyricTranslate.translatorTag("zh-TW"))
        assertEquals("zh-TW", DesktopLyricTranslate.translatorTag("zh-HK"))
        assertEquals("pt-PT", DesktopLyricTranslate.translatorTag("pt-PT"))
        assertEquals("pt", DesktopLyricTranslate.translatorTag("pt-BR"))
        assertEquals("pt", DesktopLyricTranslate.translatorTag("pt"))
        assertEquals("id", DesktopLyricTranslate.translatorTag("in"))
        assertEquals("he", DesktopLyricTranslate.translatorTag("iw"))
        assertEquals("no", DesktopLyricTranslate.translatorTag("nb"))
        assertEquals("ru", DesktopLyricTranslate.translatorTag("ru-RU"))

        assertEquals(
            "ja",
            DesktopLyricTranslate.resolveTargetLanguage("ja", "ru", Locale.US),
        )
        assertEquals(
            "ru",
            DesktopLyricTranslate.resolveTargetLanguage("system", "ru", Locale.US),
        )
        assertEquals(
            "de-DE",
            DesktopLyricTranslate.resolveTargetLanguage("system", "system", Locale.GERMANY),
        )
    }

    @Test
    fun googleTranslateParserChunkingMixedCyrillicAndSplitFallbackWork() {
        val rawJson = """[[["Hola mundo\n","Hello world\n",null,null,10],["Adios","Goodbye",null,null,10]],null,"en"]"""
        val parsed = DesktopLyricTranslate.parseGoogleTranslateResponse(rawJson)
        assertNotNull(parsed)
        assertEquals("Hola mundo\nAdios", parsed?.text)
        assertEquals("en", parsed?.sourceLanguage)

        // Mixed Cyrillic + English lines targeting Russian translate only English spans.
        val cyrillicHello = "\u041F\u0440\u0438\u0432\u0435\u0442"
        val cyrillicWorld = "\u043C\u0438\u0440"
        val mixedLines = listOf("$cyrillicHello world", "Only English")
        val seenQueries = ArrayList<String>()
        val mixedResult = DesktopLyricTranslate.translateLines(mixedLines, "ru") { query, _ ->
            seenQueries.add(query)
            DesktopLyricTranslate.Response(
                text = query.split("\n").joinToString("\n") { fragment ->
                    when (fragment) {
                        "world" -> cyrillicWorld
                        "Only English" -> "\u0422\u043E\u043B\u044C\u043A\u043E \u0430\u043D\u0433\u043B\u0438\u0439\u0441\u043A\u0438\u0439"
                        else -> fragment
                    }
                },
                sourceLanguage = "en",
            )
        }
        assertNotNull(mixedResult)
        assertEquals(listOf("$cyrillicHello $cyrillicWorld", "\u0422\u043E\u043B\u044C\u043A\u043E \u0430\u043D\u0433\u043B\u0438\u0439\u0441\u043A\u0438\u0439"), mixedResult?.lines)
        assertEquals(1, seenQueries.size)
        assertFalse(seenQueries[0].contains(cyrillicHello))

        // Chunking + split fallback when a multi-line batch drops a newline boundary.
        val calls = AtomicInteger(0)
        val splitResult = DesktopLyricTranslate.translateLines(listOf("Line one", "Line two"), "es") { query, _ ->
            calls.incrementAndGet()
            val lines = query.split("\n")
            if (lines.size > 1) {
                // Simulate collapsed newline forcing recursive split fallback.
                DesktopLyricTranslate.Response("collapsed single line", "en")
            } else {
                DesktopLyricTranslate.Response("ES:${lines[0]}", "en")
            }
        }
        assertNotNull(splitResult)
        assertEquals(listOf("ES:Line one", "ES:Line two"), splitResult?.lines)
        assertEquals(3, calls.get())
    }

    @Test
    fun lyricsStateControllerPreservesSelectedProviderAndTranslatesOnDemand() = runBlocking {
        DesktopLyricTranslate.clearCache()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settingsStore = FakeSettingsStore(
                DesktopSettings(
                    language = "de",
                    showLyricsTranslation = false,
                    lyricsTranslateLanguage = "system",
                ),
            )
            val track = DesktopAudioTrack(
                id = "tr-1",
                uri = "spotify:track:tr-1",
                title = "FTW",
                artist = "Artist",
                durationMs = 180_000L,
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            val geniusLyrics = DesktopLyrics(
                trackKey = "tr-1",
                provider = "Genius",
                synced = false,
                wordSynced = false,
                lines = listOf(
                    DesktopLyricLine(0L, null, "Hello night"),
                    DesktopLyricLine(0L, null, "See the stars"),
                ),
            )
            val resolver = StubResolver(listOf("spotify", "lrclib", "genius")) { _, preferred, _ ->
                when (preferred) {
                    null -> null
                    "lrclib" -> null
                    "genius" -> geniusLyrics
                    else -> null
                }
            }
            val translateCalls = AtomicInteger(0)
            val controller = DesktopLyricsStateController(
                settingsStore = settingsStore,
                lyricsResolver = resolver,
                logger = NoopLogger(),
                scope = scope,
                translationDispatcher = Dispatchers.Default,
                translateLines = { lines, targetLang ->
                    translateCalls.incrementAndGet()
                    DesktopLyricTranslate.Result(
                        lines = lines.map { "$targetLang:$it" },
                        sourceLanguage = "en",
                    )
                },
            )

            // 1. Initial auto lookup finds nothing -> selectedProvider is null.
            controller.onTrackChanged(track)
            waitUntil { controller.lyrics.value is DesktopLyricsState.Unavailable }
            val initialUnavailable = controller.lyrics.value as DesktopLyricsState.Unavailable
            assertNull(initialUnavailable.selectedProvider)

            // 2. Picking a provider that has no lyrics MUST preserve selectedProvider ("lrclib"), never snap back to Auto.
            controller.refresh(track, preferredProvider = "lrclib", force = true)
            waitUntil {
                val st = controller.lyrics.value
                st is DesktopLyricsState.Unavailable && st.selectedProvider == "lrclib"
            }
            assertEquals("lrclib", (controller.lyrics.value as DesktopLyricsState.Unavailable).selectedProvider)

            // 3. Picking "genius" loads lyrics and keeps selectedProvider = "genius".
            controller.refresh(track, preferredProvider = "genius", force = true)
            waitUntil { controller.lyrics.value is DesktopLyricsState.Loaded }
            val loaded = controller.lyrics.value as DesktopLyricsState.Loaded
            assertEquals("genius", loaded.selectedProvider)
            assertNull(loaded.translatedLines)
            assertEquals(0, translateCalls.get())

            // 4. Toggling translation ON translates immediately into app language ("de").
            settingsStore.update { it.copy(showLyricsTranslation = true) }
            waitUntil {
                val st = controller.lyrics.value as? DesktopLyricsState.Loaded
                st?.translatedLines != null && !st.translating
            }
            val translated = controller.lyrics.value as DesktopLyricsState.Loaded
            assertEquals(listOf("de:Hello night", "de:See the stars"), translated.translatedLines)
            assertEquals("de", translated.translationLanguage)
            assertNull(translated.translationNotice)
            assertEquals(1, translateCalls.get())

            // 5. Toggling translation OFF and back ON uses cache (0 extra translate calls).
            settingsStore.update { it.copy(showLyricsTranslation = false) }
            delay(40L)
            settingsStore.update { it.copy(showLyricsTranslation = true) }
            delay(60L)
            assertEquals(1, translateCalls.get())

            // 6. Changing lyricsTranslateLanguage to "fr" re-translates to French.
            settingsStore.update { it.copy(lyricsTranslateLanguage = "fr") }
            waitUntil {
                val st = controller.lyrics.value as? DesktopLyricsState.Loaded
                st?.translationLanguage == "fr" && !st.translating
            }
            assertEquals(
                listOf("fr:Hello night", "fr:See the stars"),
                (controller.lyrics.value as DesktopLyricsState.Loaded).translatedLines,
            )
            assertEquals(2, translateCalls.get())

            // 7. Switching back to Auto (null) clears selectedProvider.
            controller.refresh(track, preferredProvider = null, force = true)
            waitUntil { controller.lyrics.value is DesktopLyricsState.Unavailable }
            assertNull((controller.lyrics.value as DesktopLyricsState.Unavailable).selectedProvider)

            controller.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun lyricsStateControllerReportsUnchangedNoticeWhenLyricsAlreadyInTargetLanguage() = runBlocking {
        DesktopLyricTranslate.clearCache()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settingsStore = FakeSettingsStore(
                DesktopSettings(language = "en", showLyricsTranslation = true),
            )
            val track = DesktopAudioTrack(
                id = "tr-same",
                uri = "spotify:track:tr-same",
                title = "Same",
                artist = "Band",
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            val resolver = StubResolver(listOf("spotify")) { _, _, _ ->
                DesktopLyrics(
                    trackKey = "tr-same",
                    provider = "Spotify",
                    synced = true,
                    wordSynced = false,
                    lines = listOf(DesktopLyricLine(0L, null, "Already English")),
                )
            }
            val controller = DesktopLyricsStateController(
                settingsStore = settingsStore,
                lyricsResolver = resolver,
                logger = NoopLogger(),
                scope = scope,
                translationDispatcher = Dispatchers.Default,
                translateLines = { lines, _ -> DesktopLyricTranslate.Result(lines, "en") },
            )
            controller.onTrackChanged(track)
            waitUntil {
                val st = controller.lyrics.value as? DesktopLyricsState.Loaded
                st != null && !st.translating && st.translationNotice != null
            }
            val loaded = controller.lyrics.value as DesktopLyricsState.Loaded
            assertNull(loaded.translatedLines)
            assertEquals(DesktopLyricsTranslationNotice.UNCHANGED, loaded.translationNotice)
            controller.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bingTranslatorBootstrapTagMappingAndResponseParserWork() {
        assertEquals("zh-Hans", DesktopLyricTranslate.bingTargetTag("zh-CN"))
        assertEquals("zh-Hant", DesktopLyricTranslate.bingTargetTag("zh-TW"))
        assertEquals("nb", DesktopLyricTranslate.bingTargetTag("no"))
        assertEquals("fil", DesktopLyricTranslate.bingTargetTag("tl"))
        assertEquals("sr-Cyrl", DesktopLyricTranslate.bingTargetTag("sr"))
        assertEquals("ru", DesktopLyricTranslate.bingTargetTag("ru-RU"))

        val fakeHtml = """
            <html><script>
            var _G={IG:"ABC123DEF456"};
            var params_AbusePreventionHelper = [1798290000000,"tok_secret_value",3600000];
            </script><div data-iid="translator.5024"></div></html>
        """.trimIndent()
        val session = DesktopLyricTranslate.parseBingBootstrap(fakeHtml, "MUID=test", nowMs = 1_000L)
        assertNotNull(session)
        val parsedSession = requireNotNull(session)
        assertEquals("ABC123DEF456", parsedSession.ig)
        assertEquals("translator.5024", parsedSession.iid)
        assertEquals("1798290000000", parsedSession.key)
        assertEquals("tok_secret_value", parsedSession.token)
        assertEquals("MUID=test", parsedSession.cookieHeader)
        assertTrue(parsedSession.expiresAtMs > 1_000L)
        assertNull(DesktopLyricTranslate.parseBingBootstrap("<html>no tokens</html>", ""))

        val bingJson = """[{"detectedLanguage":{"language":"en","score":1.0},"translations":[{"text":"\u0411\u0435\u0437 \u0448\u0443\u0442\u043E\u043A\n\u041D\u0435 \u0443\u0431\u0438\u0432\u0430\u0439 \u043C\u043E\u0439 \u0441\u0442\u0438\u043B\u044C","to":"ru"}]}]"""
        val parsedBing = DesktopLyricTranslate.parseBingTranslateResponse(bingJson)
        assertNotNull(parsedBing)
        assertEquals("en", parsedBing?.sourceLanguage)
        assertEquals(
            "\u0411\u0435\u0437 \u0448\u0443\u0442\u043E\u043A\n\u041D\u0435 \u0443\u0431\u0438\u0432\u0430\u0439 \u043C\u043E\u0439 \u0441\u0442\u0438\u043B\u044C",
            parsedBing?.text,
        )
        assertNull(DesktopLyricTranslate.parseBingTranslateResponse("""{"statusCode":429}"""))
    }

    @Test
    fun yandexTranslateParserHandlesValidAndMalformedResponses() {
        val validJson = """{"code":200,"lang":"en-ru","text":["\u041F\u0440\u0438\u0432\u0435\u0442","\u041F\u043E\u043A\u0430"]}"""
        val parsed = DesktopLyricTranslate.parseYandexTranslateResponse(validJson, expectedCount = 2)
        assertNotNull(parsed)
        assertEquals("en", parsed?.sourceLanguage)
        assertEquals(listOf("\u041F\u0440\u0438\u0432\u0435\u0442", "\u041F\u043E\u043A\u0430"), parsed?.lines)

        assertNull(DesktopLyricTranslate.parseYandexTranslateResponse(validJson, expectedCount = 3))
        assertNull(DesktopLyricTranslate.parseYandexTranslateResponse("""{"code":200,"text":[""]}""", expectedCount = 1))
        assertNull(DesktopLyricTranslate.parseYandexTranslateResponse("not json", expectedCount = 1))
    }

    @Test
    fun lyricsPlusParserDemotesUnsyncedZeroTimestampAppleLyricsToPlain() {
        val raw = """
            {
              "type": "None",
              "metadata": { "source": "Apple", "language": "en" },
              "lyrics": [
                { "time": 0, "duration": 0, "text": "First unsynced line", "syllabus": [] },
                { "time": 0, "duration": 0, "text": "Second unsynced line", "syllabus": [] },
                { "time": 0, "duration": 0, "text": "Last unsynced line", "syllabus": [] }
              ]
            }
        """.trimIndent()
        val obj = Json.parseToJsonElement(raw) as JsonObject
        val parsed = DesktopLyricsParsers.parseLyricsPlus(obj, trackKey = "tr-unsynced")
        assertNotNull(parsed)
        val lyrics = requireNotNull(parsed)
        assertFalse(lyrics.synced, "All-zero timestamp Apple Music LyricsPlus payload must not be marked synced")
        assertFalse(lyrics.wordSynced)
        assertEquals(3, lyrics.lines.size)
        assertEquals("Apple Music · LyricsPlus", lyrics.provider)
    }

    @Test
    fun aiTranslatorUrlResolutionPromptAndParsersWork() {
        assertEquals(
            "https://api.groq.com/openai/v1/chat/completions",
            DesktopLyricsAiTranslator.resolveChatCompletionsUrl("https://api.groq.com/openai/v1"),
        )
        assertEquals(
            "https://api.groq.com/openai/v1/chat/completions",
            DesktopLyricsAiTranslator.resolveChatCompletionsUrl("https://api.groq.com/openai/v1/"),
        )
        assertEquals(
            "https://api.groq.com/openai/v1/chat/completions",
            DesktopLyricsAiTranslator.resolveChatCompletionsUrl("https://api.groq.com/openai/v1/chat/completions"),
        )
        assertEquals(
            "http://127.0.0.1:11434/v1/chat/completions",
            DesktopLyricsAiTranslator.resolveChatCompletionsUrl("http://127.0.0.1:11434/v1"),
        )
        assertNull(DesktopLyricsAiTranslator.resolveChatCompletionsUrl("http://example.com/v1"))
        assertNull(DesktopLyricsAiTranslator.resolveChatCompletionsUrl("   "))

        assertEquals(
            "http://127.0.0.1:11434/api/tags",
            DesktopLyricsAiTranslator.resolveOllamaTagsUrl("http://127.0.0.1:11434/v1"),
        )
        assertNull(DesktopLyricsAiTranslator.resolveOllamaTagsUrl("https://api.groq.com/openai/v1"))
        assertEquals(
            listOf("qwen2.5:7b", "llama3.1:8b"),
            DesktopLyricsAiTranslator.parseOllamaTagsResponse(
                """{"models":[{"name":"qwen2.5:7b"},{"name":"llama3.1:8b"}]}""",
            ),
        )

        val rawPrompt = DesktopLyricsAiTranslator.buildSystemPrompt(
            targetLang = "ru",
            uncensoredSlang = true,
            trackTitle = "Lethal Swag",
            trackArtist = "krollo",
        )
        assertTrue(rawPrompt.contains("uncensored", ignoreCase = true))
        assertTrue(rawPrompt.contains("Lethal Swag"))
        assertTrue(rawPrompt.contains("Russian"))

        val cleanPrompt = DesktopLyricsAiTranslator.buildSystemPrompt("ru", uncensoredSlang = false)
        assertFalse(cleanPrompt.contains("never censor", ignoreCase = true))

        val fenced = "<think>reasoning</think>\n```json\n[\"Line A\",\"Line B\"]\n```"
        assertEquals(
            listOf("Line A", "Line B"),
            DesktopLyricsAiTranslator.parseAiJsonArrayResponse(fenced, expectedCount = 2),
        )
        assertEquals(
            listOf("One", "Two"),
            DesktopLyricsAiTranslator.parseAiJsonArrayResponse("""{"translations":["One","Two"]}""", expectedCount = 2),
        )
        assertNull(DesktopLyricsAiTranslator.parseAiJsonArrayResponse("""["Only one"]""", expectedCount = 2))
        assertNull(DesktopLyricsAiTranslator.parseAiJsonArrayResponse("""["Ok","  "]""", expectedCount = 2))

        val completionJson = """{"choices":[{"message":{"role":"assistant","content":"[\"A\"]"}}]}"""
        assertEquals("""["A"]""", DesktopLyricsAiTranslator.extractAssistantContent(completionJson))

        val geminiPreset = DesktopLyricsAiTranslator.PRESETS.first { it.id == "gemini" }
        assertEquals("gemini-helium", geminiPreset.defaultModel)
        assertEquals(
            "Model retired",
            DesktopLyricsAiTranslator.extractApiError("""[{"error":{"code":404,"message":"Model retired"}}]"""),
        )
        assertEquals(
            "Invalid key",
            DesktopLyricsAiTranslator.extractApiError("""{"error":{"message":"Invalid key"}}"""),
        )
    }

    @Test
    fun translateLinesDeduplicatesRepeatedChorusAndPreservesParallelChunkOrder() {
        val seenLines = ArrayList<String>()
        val repeated = listOf("Chorus hook", "Verse line", "Chorus hook", "", "Chorus hook")
        val dedupResult = DesktopLyricTranslate.translateLines(repeated, "es") { query, _ ->
            val parts = query.split("\n")
            synchronized(seenLines) { seenLines.addAll(parts) }
            DesktopLyricTranslate.Response(parts.joinToString("\n") { "ES:$it" }, "en")
        }
        assertNotNull(dedupResult)
        assertEquals(listOf("Chorus hook", "Verse line"), seenLines)
        assertEquals(
            listOf("ES:Chorus hook", "ES:Verse line", "ES:Chorus hook", "", "ES:Chorus hook"),
            dedupResult?.lines,
        )

        val longLines = (1..36).map { idx ->
            "Line $idx with enough lyric padding to force multiple concurrent translation chunks cleanly"
        }
        val parallelResult = DesktopLyricTranslate.translateLines(longLines, "fr") { query, _ ->
            val parts = query.split("\n")
            DesktopLyricTranslate.Response(parts.joinToString("\n") { "FR:$it" }, "en")
        }
        assertNotNull(parallelResult)
        assertEquals(longLines.map { "FR:$it" }, parallelResult?.lines)

        val sampleLyrics = DesktopLyrics("tr-k", "Genius", false, false, emptyList())
        val keyBing = DesktopLyricTranslate.cacheKey(
            sampleLyrics,
            "ru",
            DesktopLyricsTranslateConfig(provider = DesktopLyricsTranslateProvider.BING),
        )
        val keyAiRaw = DesktopLyricTranslate.cacheKey(
            sampleLyrics,
            "ru",
            DesktopLyricsTranslateConfig(
                provider = DesktopLyricsTranslateProvider.AI,
                aiBaseUrl = "https://api.groq.com/openai/v1",
                aiModel = "llama-3.3-70b-versatile",
                uncensoredSlang = true,
            ),
        )
        val keyAiClean = DesktopLyricTranslate.cacheKey(
            sampleLyrics,
            "ru",
            DesktopLyricsTranslateConfig(
                provider = DesktopLyricsTranslateProvider.AI,
                aiBaseUrl = "https://api.groq.com/openai/v1",
                aiModel = "llama-3.3-70b-versatile",
                uncensoredSlang = false,
            ),
        )
        assertNotEquals(keyBing, keyAiRaw)
        assertNotEquals(keyAiRaw, keyAiClean)
    }

    @Test
    fun lyricsStateControllerRetranslatesWhenEngineOrUncensoredSettingChanges() = runBlocking {
        DesktopLyricTranslate.clearCache()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settingsStore = FakeSettingsStore(
                DesktopSettings(
                    language = "ru",
                    showLyricsTranslation = true,
                    lyricsTranslateProvider = DesktopLyricsTranslateProvider.BING,
                    lyricsAllowUncensoredSlang = true,
                ),
            )
            val track = DesktopAudioTrack(
                id = "tr-eng",
                uri = "spotify:track:tr-eng",
                title = "Lethal Swag",
                artist = "krollo",
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            val resolver = StubResolver(listOf("genius")) { _, _, _ ->
                DesktopLyrics(
                    trackKey = "tr-eng",
                    provider = "Genius",
                    synced = false,
                    wordSynced = false,
                    lines = listOf(DesktopLyricLine(0L, null, "No cap we out here")),
                )
            }
            val seenConfigs = ArrayList<DesktopLyricsTranslateConfig>()
            val controller = DesktopLyricsStateController(
                settingsStore = settingsStore,
                lyricsResolver = resolver,
                logger = NoopLogger(),
                scope = scope,
                translationDispatcher = Dispatchers.Default,
                translateLinesWithConfig = { lines, _, config ->
                    synchronized(seenConfigs) { seenConfigs.add(config) }
                    val tag = "${config.provider.name}:${if (config.uncensoredSlang) "raw" else "clean"}"
                    DesktopLyricTranslate.Result(lines.map { "$tag:$it" }, "en")
                },
            )
            controller.onTrackChanged(track)
            waitUntil {
                val st = controller.lyrics.value as? DesktopLyricsState.Loaded
                st?.translatedLines == listOf("BING:raw:No cap we out here")
            }
            assertEquals("Lethal Swag", seenConfigs.last().trackTitle)
            assertEquals("krollo", seenConfigs.last().trackArtist)

            settingsStore.update {
                it.copy(
                    lyricsTranslateProvider = DesktopLyricsTranslateProvider.AI,
                    lyricsAiBaseUrl = "http://127.0.0.1:11434/v1",
                    lyricsAiModel = "qwen2.5:7b",
                )
            }
            waitUntil {
                val st = controller.lyrics.value as? DesktopLyricsState.Loaded
                st?.translatedLines == listOf("AI:raw:No cap we out here")
            }

            settingsStore.update { it.copy(lyricsAllowUncensoredSlang = false) }
            waitUntil {
                val st = controller.lyrics.value as? DesktopLyricsState.Loaded
                st?.translatedLines == listOf("AI:clean:No cap we out here")
            }
            controller.close()
        } finally {
            scope.cancel()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15L)
        }
        assertTrue(predicate(), "Timed out waiting for expected lyrics state")
    }
}
