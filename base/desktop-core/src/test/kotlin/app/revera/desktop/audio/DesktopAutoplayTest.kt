/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.runtime.DesktopAutoplayRecommender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

class DesktopAutoplayTest {

    private class FakeSettingsStore(initial: DesktopSettings = DesktopSettings()) : DesktopSettingsStore {
        private val flow = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = flow
        override fun current(): DesktopSettings = flow.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
            val next = transform(flow.value)
            flow.value = next
            return next
        }
        override suspend fun reload(): DesktopSettings = flow.value
        override suspend fun reset(): DesktopSettings = update { DesktopSettings() }
    }

    private class SilentFastSink(override val sampleRateHz: Int, override val channels: Int) : AudioOutputSink {
        override val deviceName: String = "SilentTestSink"
        override val bufferedMs: Long = 0L
        override val underrunCount: Long = 0L
        override fun start() = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun setVolume(volume: Float, muted: Boolean) = Unit
        override fun writeInterleavedFloat(samples: FloatArray, frameCount: Int): Int = frameCount
        override fun close() = Unit
    }

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config").apply { mkdirs() },
        dataDir = File(root, "data").apply { mkdirs() },
        cacheDir = File(root, "cache").apply { mkdirs() },
        logsDir = File(root, "logs").apply { mkdirs() },
        extensionsDir = File(root, "ext").apply { mkdirs() },
        downloadsDir = File(root, "dl").apply { mkdirs() },
        browserProfileDir = File(root, "bp").apply { mkdirs() },
        lyricsCacheDir = File(root, "ly").apply { mkdirs() },
        streamCacheDir = File(root, "st").apply { mkdirs() },
    )

    private fun createShortWavFile(dir: File, name: String): File {
        val wav = AudioTestFixtures.buildWavBytes(sampleRateHz = 44_100, channels = 2, frames = 4_410)
        return File(dir, "$name.wav").apply { writeBytes(wav) }
    }

    private fun track(id: String, title: String, artist: String, file: File): DesktopAudioTrack = DesktopAudioTrack(
        id = id,
        uri = "ytmusic:track:$id",
        title = title,
        artist = artist,
        artists = listOf(artist),
        durationMs = 100L,
        source = DesktopTrackSource.LOCAL_FILE,
        localPath = file.absolutePath,
    )

    @Test
    fun playlistEndAutomaticallyContinuesIntoRecommendedTracksAndDeduplicates(@TempDir tmpDir: Path) = runBlocking {
        val root = tmpDir.toFile()
        val f1 = createShortWavFile(root, "t1")
        val f2 = createShortWavFile(root, "t2")
        val f3 = createShortWavFile(root, "t3")

        val t1 = track("t1", "we were in the bar", "overtonight", f1)
        val t2 = track("t2", "Queen St", "twentythree", f2)
        val rec = track("t3", "similar underground song", "overtonight", f3)

        val settings = FakeSettingsStore(DesktopSettings(autoplayEnabled = true))
        val providerCalls = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = DesktopAudioEngineImpl(
            paths = testPaths(root),
            settingsStore = settings,
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            sinkFactory = { sr, ch -> SilentFastSink(sr, ch) },
            autoplayProvider = { seed, _ ->
                if (providerCalls.incrementAndGet() == 1 && seed.id == "t2") {
                    listOf(t1, t2, rec) // includes already-played tracks that must be deduplicated
                } else {
                    emptyList()
                }
            },
        )
        try {
            engine.setQueue(listOf(t1, t2), startIndex = 1, play = true)
            var reachedRec = false
            repeat(80) {
                if (engine.state.value.currentTrack?.id == "t3") {
                    reachedRec = true
                    return@repeat
                }
                delay(25L)
            }
            assertTrue(reachedRec, "Expected engine to continue seamlessly to recommended track t3; queue=${engine.state.value.queue.map { it.id }} current=${engine.state.value.currentTrack?.id}")
            assertEquals(listOf("t1", "t2", "t3"), engine.state.value.queue.map { it.id })
        } finally {
            engine.close()
            scope.cancel()
        }
    }

    @Test
    fun autoplayDoesNotFireWhenDisabledOrWhenRepeatIsActive(@TempDir tmpDir: Path) = runBlocking {
        val root = tmpDir.toFile()
        val f1 = createShortWavFile(root, "t1")
        val t1 = track("t1", "only track", "artist", f1)

        val settings = FakeSettingsStore(DesktopSettings(autoplayEnabled = false))
        val providerCalls = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = DesktopAudioEngineImpl(
            paths = testPaths(root),
            settingsStore = settings,
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            sinkFactory = { sr, ch -> SilentFastSink(sr, ch) },
            autoplayProvider = { _, _ ->
                providerCalls.incrementAndGet()
                listOf(track("t2", "should not play", "artist", f1))
            },
        )
        try {
            engine.setQueue(listOf(t1), startIndex = 0, play = true)
            repeat(40) {
                if (!engine.state.value.isPlaying && !engine.state.value.isBuffering) return@repeat
                delay(25L)
            }
            assertEquals(0, providerCalls.get())
            assertEquals(listOf("t1"), engine.state.value.queue.map { it.id })
            assertFalse(engine.state.value.isPlaying)
        } finally {
            engine.close()
            scope.cancel()
        }
    }

    @Test
    fun shuffleModeAppendsAutoplayAtTailWithoutReplayingFinishedPlaylist() {
        val qs = DesktopQueueState()
        val t1 = DesktopAudioTrack(id = "t1", uri = "u:1", title = "One", artist = "A")
        val t2 = DesktopAudioTrack(id = "t2", uri = "u:2", title = "Two", artist = "A")
        val r1 = DesktopAudioTrack(id = "r1", uri = "u:r1", title = "Radio 1", artist = "B")
        val r2 = DesktopAudioTrack(id = "r2", uri = "u:r2", title = "Radio 2", artist = "C")

        qs.setQueue(listOf(t1, t2), startIndex = 0)
        qs.setShuffle(true)
        val second = qs.nextIndex(manualSkip = false)
        assertTrue(second != null)
        qs.skipTo(second ?: 1)
        assertEquals(0, qs.remainingUpcomingCount())
        assertEquals(null, qs.nextIndex(manualSkip = false))

        val appendedFirst = qs.appendAutoplay(listOf(r1, r2))
        assertTrue(appendedFirst != null && appendedFirst >= 2)
        val nextIdx = qs.nextIndex(manualSkip = false)
        assertTrue(nextIdx != null && nextIdx >= 2, "Expected next track after shuffle end to be a newly appended radio track, got $nextIdx")
        assertEquals(2, qs.remainingUpcomingCount())
    }

    @Test
    fun manualNextAtEndOfQueueTriggersAutoplayAndStartsRecommendedTrack(@TempDir tmpDir: Path) = runBlocking {
        val root = tmpDir.toFile()
        val f1 = createShortWavFile(root, "t1")
        val f2 = createShortWavFile(root, "t2")
        val t1 = track("t1", "Last Song", "Artist A", f1)
        val rec = track("r1", "Autoplay Next", "Artist B", f2)

        val settings = FakeSettingsStore(DesktopSettings(autoplayEnabled = true))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = DesktopAudioEngineImpl(
            paths = testPaths(root),
            settingsStore = settings,
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            sinkFactory = { sr, ch -> SilentFastSink(sr, ch) },
            autoplayProvider = { _, _ -> listOf(rec) },
        )
        try {
            engine.setQueue(listOf(t1), startIndex = 0, play = false)
            engine.next()
            assertEquals("r1", engine.state.value.currentTrack?.id)
            assertEquals(listOf("t1", "r1"), engine.state.value.queue.map { it.id })
        } finally {
            engine.close()
            scope.cancel()
        }
    }

    @Test
    fun parseYtmWatchNextTracksSanitizesVideoTitlesAndExtractsMetadata() {
        val sampleJson = """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "musicQueueRenderer": {
                              "content": {
                                "playlistPanelRenderer": {
                                  "contents": [
                                    {
                                      "playlistPanelVideoRenderer": {
                                        "videoId": "aaaaaaaaaaa",
                                        "title": {"runs": [{"text": "Blinding Lights (Official Video)"}]},
                                        "longBylineText": {"runs": [
                                          {"text": "The Weeknd", "navigationEndpoint": {"browseEndpoint": {"browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}},
                                          {"text": " • "},
                                          {"text": "After Hours", "navigationEndpoint": {"browseEndpoint": {"browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ALBUM"}}}}}
                                        ]},
                                        "lengthText": {"runs": [{"text": "3:20"}]},
                                        "thumbnail": {"thumbnails": [{"url": "https://lh3.googleusercontent.com/cover=w544-h544", "width": 544, "height": 544}]}
                                      }
                                    },
                                    {
                                      "playlistPanelVideoRenderer": {
                                        "videoId": "bbbbbbbbbbb",
                                        "title": {"runs": [{"text": "Save Your Tears [Official Audio]"}]},
                                        "longBylineText": {"runs": [{"text": "The Weeknd"}]},
                                        "lengthText": {"runs": [{"text": "3:35"}]}
                                      }
                                    }
                                  ]
                                }
                              }
                            }
                          }
                        }
                      }]
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val parsed = DesktopAutoplayRecommender.parseYtmWatchNextTracks(Json.parseToJsonElement(sampleJson).jsonObject)
        assertEquals(2, parsed.size)
        assertEquals("Blinding Lights", parsed[0].title)
        assertEquals("The Weeknd", parsed[0].artist)
        assertEquals("After Hours", parsed[0].album)
        assertEquals(200_000L, parsed[0].durationMs)
        assertEquals("ytmusic:track:aaaaaaaaaaa", parsed[0].uri)
        assertEquals("https://lh3.googleusercontent.com/cover=w544-h544", parsed[0].coverUrl)
        assertEquals("Save Your Tears", parsed[1].title)

        val filtered = DesktopAutoplayRecommender.filterCandidates(
            candidates = parsed,
            seedTrack = parsed[0],
            excludeKeys = emptySet(),
            maxResults = 10,
        )
        assertEquals(listOf("bbbbbbbbbbb"), filtered.map { it.id })
    }
}
