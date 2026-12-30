/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.lyrics.DesktopLyricTranslate
import app.revera.desktop.lyrics.DesktopLyricsTranslateConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DesktopLyricsQueuePretranslateTest {

    private class FakeSettingsStore(initial: DesktopSettings) : DesktopSettingsStore {
        private val state = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = state.asStateFlow()
        override fun current(): DesktopSettings = state.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings =
            transform(state.value).also { state.value = it }
        override suspend fun reload(): DesktopSettings = state.value
        override suspend fun reset(): DesktopSettings = DesktopSettings().also { state.value = it }
    }

    private class NoopLogger : DesktopLogger {
        override val entries: StateFlow<List<DesktopLogEntry>> = MutableStateFlow(emptyList())
        override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) = Unit
        override suspend fun exportDiagnostics(destination: File): File = destination
    }

    private class CountingResolver(
        private val lyricsById: Map<String, DesktopLyrics>,
        private val failingIds: Set<String> = emptySet(),
    ) : DesktopLyricsResolver {
        private val resolveCounts = ConcurrentHashMap<String, AtomicInteger>()
        private val cache = ConcurrentHashMap<String, DesktopLyrics>()

        override suspend fun resolve(
            track: DesktopAudioTrack,
            preferredProvider: String?,
            forceRefresh: Boolean,
        ): DesktopLyrics? {
            resolveCounts.computeIfAbsent(track.id) { AtomicInteger(0) }.incrementAndGet()
            if (track.id in failingIds) throw IllegalStateException("Resolver error for ${track.id}")
            if (!forceRefresh) cache[track.id]?.let { return it }
            val found = lyricsById[track.id] ?: return null
            cache[track.id] = found
            return found
        }

        override fun cached(trackKey: String): DesktopLyrics? = cache[trackKey]
        override fun availableProviders(): List<String> = listOf("spotify", "lrclib")
        override suspend fun clearCache() { cache.clear() }
        fun countOf(trackId: String): Int = resolveCounts[trackId]?.get() ?: 0
    }

    private fun track(
        id: String,
        title: String = "Title $id",
        artist: String = "Artist $id",
        source: DesktopTrackSource = DesktopTrackSource.SPOTIFY_WEB,
        isLive: Boolean = false,
    ): DesktopAudioTrack = DesktopAudioTrack(
        id = id,
        uri = "spotify:track:$id",
        title = title,
        artist = artist,
        durationMs = 180_000L,
        source = source,
        isLive = isLive,
    )

    private fun lyricsFor(id: String, vararg lines: String): DesktopLyrics = DesktopLyrics(
        trackKey = id,
        provider = "Spotify",
        synced = true,
        wordSynced = false,
        lines = lines.mapIndexed { idx, text -> DesktopLyricLine(idx * 1_000L, null, text) },
    )

    private fun withTestScope(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        DesktopLyricTranslate.clearCache()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15L)
        }
        assertTrue(predicate(), "Timed out waiting for expected condition")
    }

    @Test
    fun prefetchesAndPretranslatesNextTwoTracksAndRendersNextInstantlyFromCache() = withTestScope { scope ->
        val current = track("t0", title = "Zero", artist = "Band Zero")
        val next1 = track("t1", title = "One", artist = "Band One")
        val next2 = track("t2", title = "Two", artist = "Band Two")
        val next3 = track("t3", title = "Three", artist = "Band Three")
        val queue = listOf(current, next1, next2, next3)
        val lyricsMap = mapOf(
            "t0" to lyricsFor("t0", "Hello zero"),
            "t1" to lyricsFor("t1", "Hello one", "Second line one"),
            "t2" to lyricsFor("t2", "Hello two"),
            "t3" to lyricsFor("t3", "Hello three"),
        )
        val resolver = CountingResolver(lyricsMap)
        val settingsStore = FakeSettingsStore(
            DesktopSettings(
                language = "ru",
                showLyricsTranslation = true,
                lyricsTranslateProvider = DesktopLyricsTranslateProvider.BING,
            ),
        )
        val translateCountsByTitle = ConcurrentHashMap<String, AtomicInteger>()
        val seenConfigs = CopyOnWriteArrayList<DesktopLyricsTranslateConfig>()
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLinesWithConfig = { lines, targetLang, config ->
                seenConfigs.add(config)
                translateCountsByTitle.computeIfAbsent(config.trackTitle) { AtomicInteger(0) }.incrementAndGet()
                DesktopLyricTranslate.Result(lines.map { "$targetLang:$it" }, "en")
            },
            queuePrefetchDebounceMs = 0L,
        )

        controller.onPlaybackStateChanged(DesktopPlaybackState(currentTrack = current, queue = queue, queueIndex = 0))

        val bingCfg = DesktopLyricsTranslateConfig(provider = DesktopLyricsTranslateProvider.BING)
        val key1 = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t1"), "ru", bingCfg)
        val key2 = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t2"), "ru", bingCfg)
        val key3 = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t3"), "ru", bingCfg)

        waitUntil { DesktopLyricTranslate.cached(key1) != null && DesktopLyricTranslate.cached(key2) != null }
        delay(80L)

        assertEquals(listOf("ru:Hello one", "ru:Second line one"), DesktopLyricTranslate.cached(key1)?.lines)
        assertEquals(listOf("ru:Hello two"), DesktopLyricTranslate.cached(key2)?.lines)
        assertNull(DesktopLyricTranslate.cached(key3))
        assertEquals(0, resolver.countOf("t3"))
        assertEquals(0, translateCountsByTitle[next3.title]?.get() ?: 0)
        assertTrue(seenConfigs.any { it.trackTitle == "One" && it.trackArtist == "Band One" })
        assertTrue(seenConfigs.any { it.trackTitle == "Two" && it.trackArtist == "Band Two" })

        controller.onPlaybackStateChanged(DesktopPlaybackState(currentTrack = next1, queue = queue, queueIndex = 1))
        waitUntil {
            val st = controller.lyrics.value as? DesktopLyricsState.Loaded
            st?.lyrics?.trackKey == "t1" && st.translatedLines != null && !st.translating
        }
        val loadedNext1 = controller.lyrics.value as DesktopLyricsState.Loaded
        assertEquals(listOf("ru:Hello one", "ru:Second line one"), loadedNext1.translatedLines)
        assertEquals("ru", loadedNext1.translationLanguage)
        assertFalse(loadedNext1.translating)
        assertEquals(1, translateCountsByTitle[next1.title]?.get())

        waitUntil { DesktopLyricTranslate.cached(key3) != null }
        assertEquals(listOf("ru:Hello three"), DesktopLyricTranslate.cached(key3)?.lines)
        controller.close()
    }

    @Test
    fun changingLanguageProviderOrEnablingTranslationRetranslatesUpcomingTracks() = withTestScope { scope ->
        val currentNoLyrics = track("t0", title = "Instrumental", artist = "Band")
        val next1 = track("t1", title = "Next One", artist = "Artist One")
        val next2 = track("t2", title = "Next Two", artist = "Artist Two")
        val queue = listOf(currentNoLyrics, next1, next2)
        val lyricsMap = mapOf("t1" to lyricsFor("t1", "Line A"), "t2" to lyricsFor("t2", "Line B"))
        val resolver = CountingResolver(lyricsMap)
        val settingsStore = FakeSettingsStore(
            DesktopSettings(
                language = "ru",
                showLyricsTranslation = false,
                lyricsTranslateProvider = DesktopLyricsTranslateProvider.BING,
            ),
        )
        val translateCalls = AtomicInteger(0)
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLinesWithConfig = { lines, targetLang, config ->
                translateCalls.incrementAndGet()
                val tone = if (config.uncensoredSlang) "raw" else "clean"
                DesktopLyricTranslate.Result(lines.map { "${config.provider.name}:$tone:$targetLang:$it" }, "en")
            },
            queuePrefetchDebounceMs = 0L,
        )

        controller.onPlaybackStateChanged(DesktopPlaybackState(currentTrack = currentNoLyrics, queue = queue, queueIndex = 0))
        waitUntil { resolver.countOf("t1") >= 1 && resolver.countOf("t2") >= 1 }
        delay(60L)
        assertEquals(0, translateCalls.get())

        settingsStore.update { it.copy(showLyricsTranslation = true) }
        val ruBingCfg = DesktopLyricsTranslateConfig(provider = DesktopLyricsTranslateProvider.BING)
        val key1RuBing = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t1"), "ru", ruBingCfg)
        val key2RuBing = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t2"), "ru", ruBingCfg)
        waitUntil { DesktopLyricTranslate.cached(key1RuBing) != null && DesktopLyricTranslate.cached(key2RuBing) != null }

        settingsStore.update { it.copy(lyricsTranslateLanguage = "fr") }
        val key1FrBing = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t1"), "fr", ruBingCfg)
        val key2FrBing = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t2"), "fr", ruBingCfg)
        waitUntil { DesktopLyricTranslate.cached(key1FrBing) != null && DesktopLyricTranslate.cached(key2FrBing) != null }
        assertEquals(listOf("BING:raw:fr:Line A"), DesktopLyricTranslate.cached(key1FrBing)?.lines)

        settingsStore.update {
            it.copy(
                lyricsTranslateProvider = DesktopLyricsTranslateProvider.AI,
                lyricsAiBaseUrl = "https://api.groq.com/openai/v1",
                lyricsAiModel = "llama-3.3-70b-versatile",
                lyricsAiApiKey = "test-key",
                lyricsAllowUncensoredSlang = false,
            )
        }
        val frAiCleanCfg = DesktopLyricsTranslateConfig(
            provider = DesktopLyricsTranslateProvider.AI,
            aiBaseUrl = "https://api.groq.com/openai/v1",
            aiModel = "llama-3.3-70b-versatile",
            aiApiKey = "test-key",
            uncensoredSlang = false,
        )
        val key1FrAiClean = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("t1"), "fr", frAiCleanCfg)
        waitUntil { DesktopLyricTranslate.cached(key1FrAiClean) != null }
        assertEquals(listOf("AI:clean:fr:Line A"), DesktopLyricTranslate.cached(key1FrAiClean)?.lines)
        controller.close()
    }

    @Test
    fun skipsLiveRadioBlankDuplicatesAndSupportsNegativeQueueIndex() = withTestScope { scope ->
        val current = track("t0")
        val liveFlag = track("live1", isLive = true)
        val liveSource = track("live2", source = DesktopTrackSource.LIVE_RADIO)
        val blankTitle = track("blank", title = "   ")
        val next1 = track("t1")
        val next2 = track("t2")
        val next3 = track("t3")
        val lyricsMap = mapOf(
            "t0" to lyricsFor("t0", "Current line"),
            "live1" to lyricsFor("live1", "Live line"),
            "live2" to lyricsFor("live2", "Radio line"),
            "blank" to lyricsFor("blank", "Blank line"),
            "t1" to lyricsFor("t1", "Next 1 line"),
            "t2" to lyricsFor("t2", "Next 2 line"),
            "t3" to lyricsFor("t3", "Next 3 line"),
        )
        val resolver = CountingResolver(lyricsMap)
        val settingsStore = FakeSettingsStore(DesktopSettings(language = "de", showLyricsTranslation = false))
        val translateCalls = AtomicInteger(0)
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLines = { lines, lang ->
                translateCalls.incrementAndGet()
                DesktopLyricTranslate.Result(lines.map { "$lang:$it" }, "en")
            },
            queuePrefetchDebounceMs = 0L,
        )

        val noisyQueue = listOf(current, liveFlag, liveSource, blankTitle, current, next1, next1, next2, next3)
        controller.onPlaybackStateChanged(DesktopPlaybackState(currentTrack = current, queue = noisyQueue, queueIndex = 0))
        waitUntil { resolver.countOf("t1") == 1 && resolver.countOf("t2") == 1 }
        delay(80L)

        assertEquals(0, resolver.countOf("live1"))
        assertEquals(0, resolver.countOf("live2"))
        assertEquals(0, resolver.countOf("blank"))
        assertEquals(0, resolver.countOf("t3"))
        assertEquals(0, translateCalls.get())

        settingsStore.update { it.copy(showLyricsTranslation = true) }
        val remoteCurrent = track("r0")
        val remoteNext1 = track("r1")
        val remoteNext2 = track("r2")
        val remoteLyrics = mapOf(
            "r0" to lyricsFor("r0", "Remote current"),
            "r1" to lyricsFor("r1", "Remote next 1"),
            "r2" to lyricsFor("r2", "Remote next 2"),
        )
        val remoteController = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = CountingResolver(remoteLyrics),
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLines = { lines, lang -> DesktopLyricTranslate.Result(lines.map { "$lang:$it" }, "en") },
            queuePrefetchDebounceMs = 0L,
        )
        remoteController.onPlaybackStateChanged(
            DesktopPlaybackState(
                currentTrack = remoteCurrent,
                queue = listOf(remoteCurrent, remoteNext1, remoteNext2),
                queueIndex = -1,
            ),
        )
        val cfg = DesktopLyricsTranslateConfig()
        val r1Key = DesktopLyricTranslate.cacheKey(remoteLyrics.getValue("r1"), "de", cfg)
        val r2Key = DesktopLyricTranslate.cacheKey(remoteLyrics.getValue("r2"), "de", cfg)
        waitUntil { DesktopLyricTranslate.cached(r1Key) != null && DesktopLyricTranslate.cached(r2Key) != null }
        assertEquals(listOf("de:Remote next 1"), DesktopLyricTranslate.cached(r1Key)?.lines)
        assertEquals(listOf("de:Remote next 2"), DesktopLyricTranslate.cached(r2Key)?.lines)

        remoteController.close()
        controller.close()
    }

    @Test
    fun repeatedPositionTicksDoZeroRedundantWorkAndDoNotResetDebounce() = withTestScope { scope ->
        val current = track("p0")
        val next1 = track("p1")
        val next2 = track("p2")
        val queue = listOf(current, next1, next2)
        val lyricsMap = mapOf(
            "p0" to lyricsFor("p0", "Pos current"),
            "p1" to lyricsFor("p1", "Pos next 1"),
            "p2" to lyricsFor("p2", "Pos next 2"),
        )
        val resolver = CountingResolver(lyricsMap)
        val settingsStore = FakeSettingsStore(DesktopSettings(language = "es", showLyricsTranslation = true))
        val translateCount = AtomicInteger(0)
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLines = { lines, lang ->
                translateCount.incrementAndGet()
                DesktopLyricTranslate.Result(lines.map { "$lang:$it" }, "en")
            },
            queuePrefetchDebounceMs = 60L,
        )

        val base = DesktopPlaybackState(currentTrack = current, queue = queue, queueIndex = 0)
        controller.onPlaybackStateChanged(base.copy(positionMs = 0L))
        for (tick in 1..10) {
            delay(20L)
            controller.onPlaybackStateChanged(base.copy(positionMs = tick * 250L))
        }

        val cfg = DesktopLyricsTranslateConfig()
        val key1 = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("p1"), "es", cfg)
        val key2 = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("p2"), "es", cfg)
        waitUntil { DesktopLyricTranslate.cached(key1) != null && DesktopLyricTranslate.cached(key2) != null }

        for (tick in 11..20) {
            controller.onPlaybackStateChanged(base.copy(positionMs = tick * 250L))
        }
        delay(80L)

        assertEquals(1, resolver.countOf("p0"))
        assertEquals(1, resolver.countOf("p1"))
        assertEquals(1, resolver.countOf("p2"))
        assertEquals(3, translateCount.get())
        controller.close()
    }

    @Test
    fun skippingToTrackMidPretranslationJoinsExistingInFlightTranslation() = withTestScope { scope ->
        val current = track("m0", title = "Current")
        val next1 = track("m1", title = "InFlightTrack")
        val queue = listOf(current, next1)
        val lyricsMap = mapOf(
            "m0" to lyricsFor("m0", "Current line"),
            "m1" to lyricsFor("m1", "Slow upcoming line"),
        )
        val resolver = CountingResolver(lyricsMap)
        val settingsStore = FakeSettingsStore(DesktopSettings(language = "ru", showLyricsTranslation = true))
        val next1Started = CountDownLatch(1)
        val releaseNext1 = CountDownLatch(1)
        val next1TranslateCalls = AtomicInteger(0)
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLinesWithConfig = { lines, lang, config ->
                if (config.trackTitle == "InFlightTrack") {
                    next1TranslateCalls.incrementAndGet()
                    next1Started.countDown()
                    releaseNext1.await(3, TimeUnit.SECONDS)
                }
                DesktopLyricTranslate.Result(lines.map { "$lang:$it" }, "en")
            },
            queuePrefetchDebounceMs = 0L,
        )

        controller.onPlaybackStateChanged(DesktopPlaybackState(currentTrack = current, queue = queue, queueIndex = 0))
        assertTrue(next1Started.await(3, TimeUnit.SECONDS), "Background pre-translation for next1 never started")
        assertEquals(1, next1TranslateCalls.get())

        controller.onPlaybackStateChanged(DesktopPlaybackState(currentTrack = next1, queue = queue, queueIndex = 1))
        waitUntil {
            val st = controller.lyrics.value as? DesktopLyricsState.Loaded
            st?.lyrics?.trackKey == "m1" && st.translating
        }
        delay(40L)
        assertEquals(1, next1TranslateCalls.get())

        releaseNext1.countDown()
        waitUntil {
            val st = controller.lyrics.value as? DesktopLyricsState.Loaded
            st?.lyrics?.trackKey == "m1" && !st.translating && st.translatedLines != null
        }
        val loaded = controller.lyrics.value as DesktopLyricsState.Loaded
        assertEquals(listOf("ru:Slow upcoming line"), loaded.translatedLines)
        assertEquals(1, next1TranslateCalls.get())
        controller.close()
    }

    @Test
    fun failingUpcomingTrackDoesNotDisturbCurrentLyricsOrSubsequentPrefetch() = withTestScope { scope ->
        val current = track("f0", title = "Stable")
        val brokenLyrics = track("f1", title = "BrokenLyrics")
        val goodNext = track("f2", title = "GoodNext")
        val queue = listOf(current, brokenLyrics, goodNext)
        val lyricsMap = mapOf(
            "f0" to lyricsFor("f0", "Stable line"),
            "f2" to lyricsFor("f2", "Good next line"),
        )
        val resolver = CountingResolver(lyricsMap, failingIds = setOf("f1"))
        val settingsStore = FakeSettingsStore(DesktopSettings(language = "ja", showLyricsTranslation = true))
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLines = { lines, lang -> DesktopLyricTranslate.Result(lines.map { "$lang:$it" }, "en") },
            queuePrefetchDebounceMs = 0L,
        )

        controller.onPlaybackStateChanged(DesktopPlaybackState(currentTrack = current, queue = queue, queueIndex = 0))
        val keyGood = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("f2"), "ja", DesktopLyricsTranslateConfig())
        waitUntil { DesktopLyricTranslate.cached(keyGood) != null }

        val state = controller.lyrics.value as DesktopLyricsState.Loaded
        assertEquals("f0", state.lyrics.trackKey)
        assertEquals(listOf("ja:Stable line"), state.translatedLines)
        assertNull(state.translationNotice)
        assertEquals(listOf("ja:Good next line"), DesktopLyricTranslate.cached(keyGood)?.lines)
        controller.close()
    }

    @Test
    fun debounceCancelsSupersededUpcomingQueueAndEmptyQueueCancelsPrefetch() = withTestScope { scope ->
        val current = track("d0")
        val transientNext = track("d_skip")
        val finalNext = track("d_final")
        val lyricsMap = mapOf(
            "d0" to lyricsFor("d0", "Current"),
            "d_skip" to lyricsFor("d_skip", "Skipped"),
            "d_final" to lyricsFor("d_final", "Final"),
        )
        val resolver = CountingResolver(lyricsMap)
        val settingsStore = FakeSettingsStore(DesktopSettings(language = "ru", showLyricsTranslation = true))
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            translateLines = { lines, lang -> DesktopLyricTranslate.Result(lines.map { "$lang:$it" }, "en") },
            queuePrefetchDebounceMs = 150L,
        )

        controller.onPlaybackStateChanged(
            DesktopPlaybackState(currentTrack = current, queue = listOf(current, transientNext), queueIndex = 0),
        )
        delay(20L)
        controller.onPlaybackStateChanged(
            DesktopPlaybackState(currentTrack = current, queue = listOf(current, finalNext), queueIndex = 0),
        )

        val keyFinal = DesktopLyricTranslate.cacheKey(lyricsMap.getValue("d_final"), "ru", DesktopLyricsTranslateConfig())
        waitUntil { DesktopLyricTranslate.cached(keyFinal) != null }
        assertEquals(0, resolver.countOf("d_skip"))
        assertNotNull(DesktopLyricTranslate.cached(keyFinal))

        val cancelledNext = track("d_cancel")
        controller.onPlaybackStateChanged(
            DesktopPlaybackState(currentTrack = current, queue = listOf(current, cancelledNext), queueIndex = 0),
        )
        delay(20L)
        controller.onPlaybackStateChanged(
            DesktopPlaybackState(currentTrack = current, queue = emptyList(), queueIndex = -1),
        )
        delay(220L)
        assertEquals(0, resolver.countOf("d_cancel"))
        controller.close()
    }

    @Test
    fun bufferingStateDefersUpcomingLyricsPrefetchUntilPlaybackIsReady() = withTestScope { scope ->
        val current = track("b0")
        val next1 = track("b1")
        val lyricsMap = mapOf("b0" to lyricsFor("b0", "Current"), "b1" to lyricsFor("b1", "Next"))
        val resolver = CountingResolver(lyricsMap)
        val settingsStore = FakeSettingsStore(DesktopSettings(language = "ru", showLyricsTranslation = false))
        val controller = DesktopLyricsStateController(
            settingsStore = settingsStore,
            lyricsResolver = resolver,
            logger = NoopLogger(),
            scope = scope,
            translationDispatcher = Dispatchers.IO,
            queuePrefetchDebounceMs = 0L,
        )

        controller.onPlaybackStateChanged(
            DesktopPlaybackState(currentTrack = current, queue = listOf(current, next1), queueIndex = 0, isBuffering = true),
        )
        delay(100L)
        assertEquals(0, resolver.countOf("b1"), "Upcoming lyrics must not prefetch while current track is buffering")

        controller.onPlaybackStateChanged(
            DesktopPlaybackState(currentTrack = current, queue = listOf(current, next1), queueIndex = 0, isPlaying = true, isBuffering = false),
        )
        waitUntil { resolver.countOf("b1") == 1 }
        controller.close()
    }
}
