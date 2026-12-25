/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.Fetch
import app.myspoti.catalog.LrcLib
import app.myspoti.catalog.Response
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.extensions.DesktopBuiltinExtensions
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.DeflaterOutputStream

class DesktopLyricsTest {

    private class FakeSettingsStore(initial: DesktopSettings = DesktopSettings()) : DesktopSettingsStore {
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

    private class StubLyricsHost(
        private val sourceIds: List<String>,
        private val handler: suspend (String) -> LyricsResult?,
    ) : DesktopExtensionHost {
        override val extensions: StateFlow<List<DesktopExtensionRecord>> = MutableStateFlow(emptyList())
        override val logs: StateFlow<List<DesktopExtensionLogEntry>> = MutableStateFlow(emptyList())
        override val ready: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun initialize() = Unit
        override suspend fun installZip(zipFile: File, grantAll: Boolean): DesktopExtensionRecord =
            throw UnsupportedOperationException()
        override suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean): DesktopExtensionRecord =
            throw UnsupportedOperationException()
        override suspend fun uninstall(extensionId: String) = Unit
        override suspend fun setEnabled(extensionId: String, enabled: Boolean) = Unit
        override fun getSetting(extensionId: String, key: String): String? = null
        override fun setSetting(extensionId: String, key: String, jsonValue: String) = Unit
        override suspend fun resolveAudio(track: TrackInfo, ahead: Boolean, preferredExtensionId: String?): AudioStream? = null
        override suspend fun resolveDownload(track: TrackInfo, preferredExtensionId: String?): List<Pair<String, AudioStream>> =
            emptyList()
        override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? = handler(extensionId)
        override fun audioSourceIds(): List<String> = emptyList()
        override fun downloadSourceIds(): List<String> = emptyList()
        override fun lyricsSourceIds(): List<String> = sourceIds
        override fun logsFor(extensionId: String): List<DesktopExtensionLogEntry> = emptyList()
        override fun clearLogs(extensionId: String?) = Unit
        override fun close() = Unit
    }

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"),
        dataDir = File(root, "data"),
        cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"),
        extensionsDir = File(root, "extensions"),
        downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"),
        lyricsCacheDir = File(root, "lyrics-cache"),
        streamCacheDir = File(root, "stream-cache"),
    ).also { it.ensureDirectories() }

    @Test
    fun lyricsOrderRankingRulesMatchSpecification() {
        val defaultOrder = listOf("spotify", "amll", "betterlyrics", "lrclib")
        assertEquals(0, DesktopLyricsOrder.rank("spotify", defaultOrder))
        assertEquals(Int.MAX_VALUE, DesktopLyricsOrder.rank("unknown", defaultOrder))

        assertTrue(DesktopLyricsOrder.spotifyWinsWordEarly(defaultOrder))
        assertFalse(DesktopLyricsOrder.amllWinsWordEarly(defaultOrder, spotifyHasUncappedWords = true))
        assertTrue(DesktopLyricsOrder.amllWinsWordEarly(defaultOrder, spotifyHasUncappedWords = false))

        val amllFirst = listOf("amll", "spotify", "lrclib")
        assertFalse(DesktopLyricsOrder.spotifyWinsWordEarly(amllFirst))
        assertTrue(DesktopLyricsOrder.amllWinsWordEarly(amllFirst, spotifyHasUncappedWords = true))

        val lrclibFirst = listOf("lrclib", "spotify")
        assertFalse(DesktopLyricsOrder.preferSpotifyOverLrclib(lrclibFirst))
        assertTrue(DesktopLyricsOrder.preferSpotifyOverLrclib(defaultOrder))

        assertFalse(DesktopLyricsOrder.shouldQueryOptIn("netease", extraSources = false, order = defaultOrder))
        assertFalse(DesktopLyricsOrder.shouldQueryOptIn("netease", extraSources = false, order = DesktopLyricsOrder.DEFAULT_ORDER))
        assertFalse(DesktopLyricsOrder.shouldQueryOptIn("genius", extraSources = false, order = DesktopLyricsOrder.DEFAULT_ORDER))
        assertTrue(DesktopLyricsOrder.shouldQueryOptIn("netease", extraSources = true, order = DesktopLyricsOrder.DEFAULT_ORDER))
        assertTrue(DesktopLyricsOrder.shouldQueryOptIn("netease", extraSources = true, order = defaultOrder))
        assertTrue(DesktopLyricsOrder.shouldQueryOptIn("netease", extraSources = false, order = listOf("netease")))

        val picked = DesktopLyricsOrder.pickPreferred(
            listOf("lrclib" to "L", "amll" to "A", "spotify" to null),
            defaultOrder,
        )
        assertEquals("amll" to "A", picked)
    }

    @Test
    fun lyricsCodecParsesTtmlLrcYrcKrcLrclibAndMatchingHelpers() {
        val json = Json { ignoreUnknownKeys = true }

        assertEquals("\"Starlight\"", DesktopLyricsCodec.call("clean", """{"body":"Starlight (feat. Guest) - 2020 Remaster"}"""))
        assertEquals(
            "true",
            DesktopLyricsCodec.call(
                "sameSong",
                """{"track":{"title":"Starlight","artist":"Muse","durationMs":240000},"title":"Starlight (Remastered)","artist":"Muse","durationMs":241000}""",
            ),
        )
        assertEquals(
            "false",
            DesktopLyricsCodec.call(
                "sameSong",
                """{"track":{"title":"Starlight","artist":"Muse","durationMs":240000},"title":"Different","artist":"Muse","durationMs":240000}""",
            ),
        )
        assertEquals("62345", DesktopLyricsCodec.call("clock", """{"body":"1:02.345"}"""))
        assertEquals(
            "\"https://example.com/a/b.ttml\"",
            DesktopLyricsCodec.call("resolveUrl", """{"base":"https://example.com/a/index","body":"b.ttml"}"""),
        )

        val ttmlXml = """
            <tt xmlns:ttm="http://www.w3.org/ns/ttml#metadata" xmlns:itunes="http://music.apple.com/lyric-ttml-internal">
              <head>
                <metadata>
                  <translations>
                    <translation xml:lang="es">
                      <text for="L1">Hola mundo</text>
                    </translation>
                  </translations>
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="00:01.000" end="00:03.500" ttm:agent="v1" itunes:key="L1">
                    <span begin="00:01.000" end="00:01.800">Hello</span> <span begin="00:02.000" end="00:03.000">world</span>
                    <span ttm:role="x-bg" begin="00:03.000" end="00:03.500">(echo)</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val ttmlOut = json.parseToJsonElement(
            DesktopLyricsCodec.call("ttml", JsonObject(mapOf("body" to JsonPrimitive(ttmlXml))).toString()),
        ).jsonObject
        assertTrue(ttmlOut["synced"]?.jsonPrimitive?.boolean == true)
        assertEquals("es", ttmlOut["translationLanguage"]?.jsonPrimitive?.content)
        val firstLine = ttmlOut["lines"]?.jsonArray?.firstOrNull()?.jsonObject
        assertNotNull(firstLine)
        assertEquals(1000L, firstLine?.get("time")?.jsonPrimitive?.long)
        assertEquals("Hello world", firstLine?.get("text")?.jsonPrimitive?.content)
        assertEquals("Hola mundo", firstLine?.get("translation")?.jsonPrimitive?.content)
        assertEquals("echo", firstLine?.get("background")?.jsonPrimitive?.content)
        assertEquals(2, firstLine?.get("words")?.jsonArray?.size)

        val xxeXml = """<!DOCTYPE foo [<!ENTITY xxe "bad">]><tt><body><p begin="1s">&xxe;</p></body></tt>"""
        assertEquals("null", DesktopLyricsCodec.call("ttml", JsonObject(mapOf("body" to JsonPrimitive(xxeXml))).toString()))

        val enhancedLrc = "[00:05.00] <00:05.00>One <00:05.50>two <00:06.00>\n[00:10.25] Second line"
        val parsedLrc = DesktopLyricsParsers.parseLrc(enhancedLrc)
        assertEquals(2, parsedLrc.size)
        assertEquals("One two", parsedLrc[0].text)
        assertEquals(2, parsedLrc[0].words.size)
        assertEquals(5000L, parsedLrc[0].words[0].startMs)
        assertEquals(5500L, parsedLrc[0].words[0].endMs)
        assertEquals(10250L, parsedLrc[1].startMs)

        val neteaseBody = """
            {
              "yrc": { "lyric": "[1000,2000](1000,500,0)Good (1500,500,0)day" },
              "tlyric": { "lyric": "[00:01.00]Buen dia" }
            }
        """.trimIndent()
        val neteaseOut = json.parseToJsonElement(
            DesktopLyricsCodec.call(
                "netease",
                JsonObject(
                    mapOf(
                        "body" to JsonPrimitive(neteaseBody),
                        "words" to JsonPrimitive(true),
                    ),
                ).toString(),
            ),
        ).jsonObject
        assertEquals("NetEase Cloud Music", neteaseOut["provider"]?.jsonPrimitive?.content)
        val neLine = neteaseOut["lines"]?.jsonArray?.firstOrNull()?.jsonObject
        assertEquals("Good day", neLine?.get("text")?.jsonPrimitive?.content)
        assertEquals("Buen dia", neLine?.get("translation")?.jsonPrimitive?.content)

        val lrclibBody = """{"syncedLyrics":"[00:02.50] Line A\n[00:05.00] Line B"}"""
        val lrclibOut = json.parseToJsonElement(
            DesktopLyricsCodec.call("lrclib", JsonObject(mapOf("body" to JsonPrimitive(lrclibBody))).toString()),
        ).jsonObject
        assertEquals("LRCLIB", lrclibOut["provider"]?.jsonPrimitive?.content)
        assertEquals(2, lrclibOut["lines"]?.jsonArray?.size)

        val plainKrc = "[1000,1000]<0,500,0>Hi <500,500,0>there\n[2000,1000]<0,500,0>Line <500,500,0>two\n[3000,1000]<0,500,0>Line <500,500,0>three\n"
        val encodedKrc = encodeKrc(plainKrc)
        val krcOut = json.parseToJsonElement(
            DesktopLyricsCodec.call("krc", JsonObject(mapOf("body" to JsonPrimitive(encodedKrc))).toString()),
        ).jsonObject
        assertEquals("Kugou", krcOut["provider"]?.jsonPrimitive?.content)
        assertEquals(3, krcOut["lines"]?.jsonArray?.size)
    }

    @Test
    fun resolverPrefersLocalLrcSidecarCachesToDiskAndFallsBackToLrcLib(@TempDir tempDir: Path) = runTest {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore(DesktopSettings(showLyricsRomanization = true))
        val host = DesktopExtensionHostImpl(paths = paths, settingsStore = settings, loadBuiltins = false)

        val romanizerZip = ExtensionPackage.packFiles(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "com.test.romanizer",
                      "name": "Test Romanizer",
                      "version": "1.0.0",
                      "versionCode": 1,
                      "apiVersion": 1,
                      "author": "Tests",
                      "main": "main.js",
                      "actions": [
                        {"name": "lyrics.romanize", "why": "Romanize non-Latin test lyrics"}
                      ]
                    }
                """.trimIndent().toByteArray(Charsets.UTF_8),
                "main.js" to """
                    myspoti.provide('lyrics-romanize', function(req) {
                        return {
                            lines: req.lines.map(function(l) {
                                return { index: l.index, romanization: 'konnichiwa' };
                            })
                        };
                    });
                """.trimIndent().toByteArray(Charsets.UTF_8),
            ),
        )

        var fetchCount = 0
        val fakeFetch = Fetch { _ ->
            fetchCount++
            Response(
                status = 200,
                body = """{"syncedLyrics":"[00:01.00] こんにちは\n[00:03.00] Hello"}""",
            )
        }

        try {
            host.initialize()
            host.installBytes(romanizerZip, "test")

            val resolver = DesktopLyricsResolverImpl(
                paths = paths,
                settingsStore = settings,
                extensions = host,
                lrcLib = LrcLib(fakeFetch),
            )

            val musicDir = File(tempDir.toFile(), "music").apply { mkdirs() }
            val audioFile = File(musicDir, "Artist - Local Song.wav").apply { writeBytes(ByteArray(16)) }
            File(musicDir, "Artist - Local Song.lrc").writeText("[00:01.50] Sidecar line\n", Charsets.UTF_8)
            val localTrack = DesktopAudioTrack(
                id = "local-1",
                uri = "local:track:local-1",
                title = "Local Song",
                artist = "Artist",
                source = DesktopTrackSource.LOCAL_FILE,
                localPath = audioFile.absolutePath,
            )
            val localResult = resolver.resolve(localTrack)
            assertNotNull(localResult)
            assertEquals("Local LRC", localResult?.provider)
            assertEquals("Sidecar line", localResult?.lines?.firstOrNull()?.text)
            assertEquals(0, fetchCount)

            val remoteTrack = DesktopAudioTrack(
                id = "remote-1",
                uri = "spotify:track:remote-1",
                title = "Greeting",
                artist = "Singer",
                durationMs = 120_000L,
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            val remoteResult = resolver.resolve(remoteTrack)
            assertNotNull(remoteResult)
            assertEquals("LRCLIB", remoteResult?.provider)
            assertEquals("konnichiwa", remoteResult?.lines?.get(0)?.romanization)
            assertNull(remoteResult?.lines?.get(1)?.romanization)
            assertEquals(1, fetchCount)

            val freshResolver = DesktopLyricsResolverImpl(
                paths = paths,
                settingsStore = settings,
                extensions = host,
                lrcLib = LrcLib(fakeFetch),
            )
            val fromDisk = freshResolver.cached("remote-1")
            assertNotNull(fromDisk)
            assertEquals("konnichiwa", fromDisk?.lines?.get(0)?.romanization)

            freshResolver.clearCache()
            assertNull(freshResolver.cached("remote-1"))
        } finally {
            host.close()
        }
    }

    @Test
    fun resolverEarlyExitsOnWaveWordMatchWithoutPollingSlowTailOrOptInSources(@TempDir tempDir: Path) = runBlocking {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore(DesktopSettings(wordSyncedLyrics = true, lyricsExtraSources = false))
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val lyricsPlusCancelled = AtomicBoolean(false)
        var catalogCalls = 0

        val allBuiltins = DesktopBuiltinExtensions.SOURCES.map(DesktopBuiltinExtensions::id)
        val host = StubLyricsHost(allBuiltins) { extId ->
            val short = DesktopBuiltinExtensions.shortName(extId) ?: extId
            calls.computeIfAbsent(short) { AtomicInteger(0) }.incrementAndGet()
            when (short) {
                "spotify" -> LyricsResult(
                    provider = "Spotify",
                    synced = true,
                    lines = listOf(LyricsResult.Line(1_000L, 3_000L, "Hello world", null)),
                    colors = listOf(0x112233, 0x445566, 0x778899),
                )
                "amll" -> null
                "betterlyrics" -> LyricsResult(
                    provider = "BetterLyrics",
                    synced = true,
                    lines = listOf(
                        LyricsResult.Line(
                            startMs = 1_000L,
                            endMs = 3_000L,
                            text = "Hello world",
                            words = listOf(
                                LyricsResult.Word(1_000L, 1_800L, "Hello "),
                                LyricsResult.Word(1_800L, 3_000L, "world"),
                            ),
                        ),
                    ),
                )
                "lyricsplus" -> {
                    try {
                        delay(3_000L)
                        null
                    } catch (e: CancellationException) {
                        lyricsPlusCancelled.set(true)
                        throw e
                    }
                }
                else -> LyricsResult(
                    provider = short,
                    synced = true,
                    lines = listOf(LyricsResult.Line(1_000L, 2_000L, "Should not be queried", null)),
                )
            }
        }

        val resolver = DesktopLyricsResolverImpl(
            paths = paths,
            settingsStore = settings,
            extensions = host,
            lrcLib = LrcLib(Fetch { catalogCalls++; Response(404, "") }),
            providerTimeoutMs = 2_500L,
        )

        val track = DesktopAudioTrack(
            id = "sp-track-1",
            uri = "spotify:track:sp-track-1",
            title = "Hello World",
            artist = "Nova",
            durationMs = 180_000L,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )

        val startedMs = System.currentTimeMillis()
        val result = resolver.resolve(track)
        val elapsedMs = System.currentTimeMillis() - startedMs

        assertNotNull(result)
        assertEquals("BetterLyrics", result?.provider)
        assertTrue(result?.wordSynced == true)
        assertEquals(listOf(0x112233, 0x445566, 0x778899), result?.colors)
        assertTrue(lyricsPlusCancelled.get(), "Expected slow wave peer lyricsplus to be cancelled immediately")
        assertTrue(elapsedMs < 2_000L, "Expected immediate cancellation before 2.5s timeout, took ${elapsedMs}ms")

        assertEquals(0, calls["lrcred"]?.get() ?: 0)
        assertEquals(0, calls["kugou"]?.get() ?: 0)
        assertEquals(0, calls["lrclib"]?.get() ?: 0)
        assertEquals(0, calls["netease"]?.get() ?: 0)
        assertEquals(0, calls["genius"]?.get() ?: 0)
        assertEquals(0, catalogCalls)
    }

    @Test
    fun resolverEnforcesProviderTimeoutDeduplicatesInFlightAndCachesNegativeMisses(@TempDir tempDir: Path) = runBlocking {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore(DesktopSettings(wordSyncedLyrics = true, lyricsExtraSources = false))
        val nowMs = AtomicLong(1_000_000L)
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val catalogCalls = AtomicInteger(0)

        val allBuiltins = DesktopBuiltinExtensions.SOURCES.map(DesktopBuiltinExtensions::id)
        val host = StubLyricsHost(allBuiltins) { extId ->
            val short = DesktopBuiltinExtensions.shortName(extId) ?: extId
            calls.computeIfAbsent(short) { AtomicInteger(0) }.incrementAndGet()
            when {
                short == "betterlyrics" -> {
                    delay(2_000L)
                    null
                }
                else -> {
                    delay(25L)
                    null
                }
            }
        }

        val resolver = DesktopLyricsResolverImpl(
            paths = paths,
            settingsStore = settings,
            extensions = host,
            lrcLib = LrcLib(Fetch { catalogCalls.incrementAndGet(); Response(404, "") }),
            clock = nowMs::get,
            providerTimeoutMs = 70L,
        )

        // Track 1: betterlyrics times out at 70ms (transient failure -> NOT negative cached).
        val timedOutTrack = DesktopAudioTrack(
            id = "timeout-track",
            uri = "spotify:track:timeout-track",
            title = "Hung Upstream",
            artist = "Tester",
            durationMs = 200_000L,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )
        val startedMs = System.currentTimeMillis()
        assertNull(resolver.resolve(timedOutTrack))
        val elapsedMs = System.currentTimeMillis() - startedMs
        assertTrue(elapsedMs < 800L, "Expected per-provider timeout to cap hung provider, took ${elapsedMs}ms")
        assertEquals(0, calls["netease"]?.get() ?: 0)
        assertEquals(0, calls["genius"]?.get() ?: 0)

        // Track 2: clean not-found across enabled providers deduplicates in-flight and negative-caches for 10m.
        calls.clear()
        catalogCalls.set(0)
        val cleanHost = StubLyricsHost(listOf(DesktopBuiltinExtensions.id("spotify"), DesktopBuiltinExtensions.id("lrclib"))) { extId ->
            val short = DesktopBuiltinExtensions.shortName(extId) ?: extId
            calls.computeIfAbsent(short) { AtomicInteger(0) }.incrementAndGet()
            delay(40L)
            null
        }
        val cleanResolver = DesktopLyricsResolverImpl(
            paths = paths,
            settingsStore = settings,
            extensions = cleanHost,
            lrcLib = LrcLib(Fetch { catalogCalls.incrementAndGet(); Response(404, "") }),
            clock = nowMs::get,
            providerTimeoutMs = 500L,
        )
        val missingTrack = DesktopAudioTrack(
            id = "missing-track",
            uri = "spotify:track:missing-track",
            title = "Instrumental Piece",
            artist = "Composer",
            durationMs = 150_000L,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )

        val first = async { cleanResolver.resolve(missingTrack) }
        val second = async { cleanResolver.resolve(missingTrack) }
        assertNull(first.await())
        assertNull(second.await())
        assertEquals(1, calls["spotify"]?.get() ?: 0)
        assertEquals(1, calls["lrclib"]?.get() ?: 0)
        assertEquals(0, catalogCalls.get())

        // Within 10-minute negative cache TTL: 0 provider calls.
        nowMs.addAndGet(5 * 60_000L)
        assertNull(cleanResolver.resolve(missingTrack))
        assertEquals(1, calls["spotify"]?.get() ?: 0)
        assertEquals(1, calls["lrclib"]?.get() ?: 0)

        // forceRefresh bypasses negative cache immediately.
        assertNull(cleanResolver.resolve(missingTrack, forceRefresh = true))
        assertEquals(2, calls["spotify"]?.get() ?: 0)

        // Advancing past 10-minute TTL expires negative cache naturally.
        nowMs.addAndGet(DesktopLyricsCache.NEGATIVE_TTL_MS + 1_000L)
        assertNull(cleanResolver.resolve(missingTrack))
        assertEquals(3, calls["spotify"]?.get() ?: 0)
    }

    private fun encodeKrc(text: String): String {
        val key = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        val deflated = ByteArrayOutputStream().use { out ->
            DeflaterOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            out.toByteArray()
        }
        val full = ByteArray(4 + deflated.size)
        full[0] = 'k'.code.toByte()
        full[1] = 'r'.code.toByte()
        full[2] = 'c'.code.toByte()
        full[3] = '1'.code.toByte()
        for (i in deflated.indices) {
            full[i + 4] = (deflated[i].toInt() xor key[i % key.size]).toByte()
        }
        return Base64.getEncoder().encodeToString(full)
    }
}
