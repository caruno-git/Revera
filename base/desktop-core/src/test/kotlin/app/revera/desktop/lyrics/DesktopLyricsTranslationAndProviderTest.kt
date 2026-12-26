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
    fun slangNormalizerRewritesEnglishSlangAndLeavesNonEnglishUntouched() {
        val englishSlang = listOf(
            "No cap I'm finna pull up on shawty rn",
            "Deadass bro don't kill my drip",
            "She ghosted me, now I'm in my feelings rent free",
        )
        val normalized = DesktopLyricsSlangNormalizer.normalizeBatch(englishSlang, "ru")
        assertEquals(3, normalized.size)
        assertTrue(normalized[0].contains("honestly", ignoreCase = true))
        assertTrue(normalized[0].contains("about to", ignoreCase = true))
        assertTrue(normalized[0].contains("come see", ignoreCase = true))
        assertTrue(normalized[0].contains("girl", ignoreCase = true))
        assertTrue(normalized[0].contains("right now", ignoreCase = true))
        assertTrue(normalized[1].contains("seriously", ignoreCase = true))
        assertTrue(normalized[1].contains("ruin my style", ignoreCase = true))
        assertTrue(normalized[2].contains("completely ignored", ignoreCase = true))
        assertTrue(normalized[2].contains("feeling emotional", ignoreCase = true))
        assertTrue(normalized[2].contains("constantly", ignoreCase = true))

        // Target language English skips normalization.
        assertEquals(englishSlang, DesktopLyricsSlangNormalizer.normalizeBatch(englishSlang, "en-US"))

        // Non-English lyrics must stay completely untouched.
        val frenchLines = listOf("Je ne veux pas partir ce soir", "Sous les lumi\u00E8res de Paris")
        assertEquals(frenchLines, DesktopLyricsSlangNormalizer.normalizeBatch(frenchLines, "ru"))

        val russianLines = listOf(
            "\u041D\u043E\u0447\u044C \u0443\u043B\u0438\u0446\u0430 \u0444\u043E\u043D\u0430\u0440\u044C \u0430\u043F\u0442\u0435\u043A\u0430",
            "\u0411\u0435\u0441\u0441\u043C\u044B\u0441\u043B\u0435\u043D\u043D\u044B\u0439 \u0438 \u0442\u0443\u0441\u043A\u043B\u044B\u0439 \u0441\u0432\u0435\u0442",
        )
        assertEquals(russianLines, DesktopLyricsSlangNormalizer.normalizeBatch(russianLines, "es"))
    }

    @Test
    fun yandexTranslateParserHandlesValidAndMalformedResponsesAndAppliesSlangNormalization() {
        val validJson = """{"code":200,"lang":"en-ru","text":["\u041F\u0440\u0438\u0432\u0435\u0442","\u041F\u043E\u043A\u0430"]}"""
        val parsed = DesktopLyricTranslate.parseYandexTranslateResponse(validJson, expectedCount = 2)
        assertNotNull(parsed)
        assertEquals("en", parsed?.sourceLanguage)
        assertEquals(listOf("\u041F\u0440\u0438\u0432\u0435\u0442", "\u041F\u043E\u043A\u0430"), parsed?.lines)

        assertNull(DesktopLyricTranslate.parseYandexTranslateResponse(validJson, expectedCount = 3))
        assertNull(DesktopLyricTranslate.parseYandexTranslateResponse("""{"code":200,"text":[""]}""", expectedCount = 1))
        assertNull(DesktopLyricTranslate.parseYandexTranslateResponse("not json", expectedCount = 1))

        val seenInput = ArrayList<String>()
        val result = DesktopLyricTranslate.translateLines(
            lines = listOf("No cap I'm tryna keep it 100", "You know I'm locked in rn"),
            targetLang = "ru",
        ) { query, _ ->
            seenInput.add(query)
            DesktopLyricTranslate.Response(
                text = query.split("\n").joinToString("\n") { "RU:$it" },
                sourceLanguage = "en",
            )
        }
        assertNotNull(result)
        assertEquals(1, seenInput.size)
        assertTrue(seenInput[0].contains("honestly", ignoreCase = true))
        assertTrue(seenInput[0].contains("trying to", ignoreCase = true))
        assertTrue(seenInput[0].contains("fully focused", ignoreCase = true))
        assertTrue(seenInput[0].contains("right now", ignoreCase = true))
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

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15L)
        }
        assertTrue(predicate(), "Timed out waiting for expected lyrics state")
    }
}
