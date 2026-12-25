/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.Fetch
import app.myspoti.catalog.LrcLib
import app.myspoti.catalog.Response
import app.myspoti.extensions.ExtensionPackage
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

        // Clean title and sameSong matching.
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

        // TTML with word spans, duet voice, backing vocals, and head translation.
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
            DesktopLyricsCodec.call("ttml", JsonObject(mapOf("body" to kotlinx.serialization.json.JsonPrimitive(ttmlXml))).toString()),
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

        // XXE/DOCTYPE must be rejected safely.
        val xxeXml = """<!DOCTYPE foo [<!ENTITY xxe "bad">]><tt><body><p begin="1s">&xxe;</p></body></tt>"""
        assertEquals("null", DesktopLyricsCodec.call("ttml", JsonObject(mapOf("body" to kotlinx.serialization.json.JsonPrimitive(xxeXml))).toString()))

        // Enhanced word-synced LRC parsing + round-trip formatting.
        val enhancedLrc = "[00:05.00] <00:05.00>One <00:05.50>two <00:06.00>\n[00:10.25] Second line"
        val parsedLrc = DesktopLyricsParsers.parseLrc(enhancedLrc)
        assertEquals(2, parsedLrc.size)
        assertEquals("One two", parsedLrc[0].text)
        assertEquals(2, parsedLrc[0].words.size)
        assertEquals(5000L, parsedLrc[0].words[0].startMs)
        assertEquals(5500L, parsedLrc[0].words[0].endMs)
        assertEquals(10250L, parsedLrc[1].startMs)

        // NetEase YRC + translation.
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
                        "body" to kotlinx.serialization.json.JsonPrimitive(neteaseBody),
                        "words" to kotlinx.serialization.json.JsonPrimitive(true),
                    ),
                ).toString(),
            ),
        ).jsonObject
        assertEquals("NetEase Cloud Music", neteaseOut["provider"]?.jsonPrimitive?.content)
        val neLine = neteaseOut["lines"]?.jsonArray?.firstOrNull()?.jsonObject
        assertEquals("Good day", neLine?.get("text")?.jsonPrimitive?.content)
        assertEquals("Buen dia", neLine?.get("translation")?.jsonPrimitive?.content)

        // LRCLIB JSON parsing.
        val lrclibBody = """{"syncedLyrics":"[00:02.50] Line A\n[00:05.00] Line B"}"""
        val lrclibOut = json.parseToJsonElement(
            DesktopLyricsCodec.call("lrclib", JsonObject(mapOf("body" to kotlinx.serialization.json.JsonPrimitive(lrclibBody))).toString()),
        ).jsonObject
        assertEquals("LRCLIB", lrclibOut["provider"]?.jsonPrimitive?.content)
        assertEquals(2, lrclibOut["lines"]?.jsonArray?.size)

        // KuGou encrypted KRC decoding.
        val plainKrc = "[1000,1000]<0,500,0>Hi <500,500,0>there\n[2000,1000]<0,500,0>Line <500,500,0>two\n[3000,1000]<0,500,0>Line <500,500,0>three\n"
        val encodedKrc = encodeKrc(plainKrc)
        val krcOut = json.parseToJsonElement(
            DesktopLyricsCodec.call("krc", JsonObject(mapOf("body" to kotlinx.serialization.json.JsonPrimitive(encodedKrc))).toString()),
        ).jsonObject
        assertEquals("Kugou", krcOut["provider"]?.jsonPrimitive?.content)
        assertEquals(3, krcOut["lines"]?.jsonArray?.size)
    }

    @Test
    fun resolverPrefersLocalLrcSidecarCachesToDiskAndFallsBackToLrcLib(@TempDir tempDir: Path) = runTest {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore(DesktopSettings(showLyricsRomanization = true))
        val host = DesktopExtensionHostImpl(paths = paths, settingsStore = settings, loadBuiltins = false)

        // Install a synthetic romanizer extension to verify romanization hook integration.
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

            // 1. Local .lrc sidecar resolves first without hitting network.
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

            // 2. Remote track falls back to catalog LrcLib, enriches romanization, and caches to disk.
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

            // Second resolver instance reads from disk cache without another LrcLib fetch.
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
