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
import java.util.concurrent.atomic.AtomicReference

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
    fun playlistEndSeedsFromWholePlaylistAndDeduplicates(@TempDir tmpDir: Path) = runBlocking {
        val root = tmpDir.toFile()
        val f1 = createShortWavFile(root, "t1")
        val f2 = createShortWavFile(root, "t2")
        val f3 = createShortWavFile(root, "t3")

        val t1 = track("t1", "we were in the bar", "overtonight", f1)
        val t2 = track("t2", "メズマライザー", "32ki, Hatsune Miku", f2)
        val rec = track("t3", "similar underground song", "twentythree", f3)

        val settings = FakeSettingsStore(DesktopSettings(autoplayEnabled = true))
        val providerCalls = AtomicInteger(0)
        val capturedSeeds = AtomicReference<List<DesktopAudioTrack>>(emptyList())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = DesktopAudioEngineImpl(
            paths = testPaths(root),
            settingsStore = settings,
            logger = RecordingDesktopLogger(),
            scope = scope,
            httpClient = OkHttpClient(),
            sinkFactory = { sr, ch -> SilentFastSink(sr, ch) },
            autoplayProvider = { seeds, _ ->
                if (providerCalls.incrementAndGet() == 1) {
                    capturedSeeds.set(seeds)
                    listOf(t1, t2, rec)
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
            assertTrue(reachedRec)
            assertEquals(setOf("t1", "t2"), capturedSeeds.get().map { it.id }.toSet())
            assertEquals(listOf("t1", "t2", "t3"), engine.state.value.queue.map { it.id })
        } finally {
            engine.close()
            scope.cancel()
        }
    }

    @Test
    fun selectPlaylistSeedsSamplesDistinctArtistsAcrossWholePlaylistNotJustLastTrack() {
        val playlist = listOf(
            DesktopAudioTrack(id = "1", uri = "u:1", title = "they'll post it online", artist = "overtonight"),
            DesktopAudioTrack(id = "2", uri = "u:2", title = "we were in the bar", artist = "overtonight"),
            DesktopAudioTrack(id = "3", uri = "u:3", title = "Queen St", artist = "twentythree"),
            DesktopAudioTrack(id = "4", uri = "u:4", title = "Lethal Swag", artist = "16:9 krollo"),
            DesktopAudioTrack(id = "5", uri = "u:5", title = "メズマライザー", artist = "32ki, Hatsune Miku"),
        )
        val seeds = DesktopEngineAutoplayCoordinator.selectPlaylistSeeds(
            queue = playlist,
            currentIndex = 4,
            originalQueueCount = playlist.size,
            maxSeeds = 4,
        )
        assertEquals(4, seeds.size)
        val seedArtists = seeds.map { it.artist }.toSet()
        assertTrue(seedArtists.contains("overtonight"), "Must include playlist start artist")
        assertTrue(seedArtists.contains("twentythree"), "Must include middle artist")
        assertTrue(seedArtists.contains("32ki, Hatsune Miku"), "Must include last artist")
    }

    @Test
    fun junkFilterRejectsYtpmvMemesAndShortClipsWhileKeepingRealSongs() {
        val ytpmv = DesktopAudioTrack(id = "j1", uri = "u:j1", title = "Kwik Flip | YTPMV", artist = "90's or 20's cartoons", durationMs = 120_000L)
        val nightcore = DesktopAudioTrack(id = "j2", uri = "u:j2", title = "Queen St (Nightcore)", artist = "Remix", durationMs = 110_000L)
        val shortClip = DesktopAudioTrack(id = "j3", uri = "u:j3", title = "Intro skit", artist = "Artist", durationMs = 25_000L)
        val realJp = DesktopAudioTrack(id = "ok1", uri = "u:ok1", title = "モニタリング", artist = "DECO*27, Hatsune Miku", durationMs = 185_000L)
        val realEn = DesktopAudioTrack(id = "ok2", uri = "u:ok2", title = "Machine Love", artist = "Jamie Paige", durationMs = 210_000L)

        assertTrue(DesktopAutoplayRecommender.isAutoplayJunk(ytpmv))
        assertTrue(DesktopAutoplayRecommender.isAutoplayJunk(nightcore))
        assertTrue(DesktopAutoplayRecommender.isAutoplayJunk(shortClip))
        assertFalse(DesktopAutoplayRecommender.isAutoplayJunk(realJp))
        assertFalse(DesktopAutoplayRecommender.isAutoplayJunk(realEn))

        val interleaved = DesktopAutoplayRecommender.interleaveRoundRobin(
            listOf(listOf(realJp), listOf(realEn)),
        )
        assertEquals(listOf("ok1", "ok2"), interleaved.map { it.id })
    }

    @Test
    fun autoplayDoesNotFireWhenDisabled(@TempDir tmpDir: Path) = runBlocking {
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
        assertTrue(nextIdx != null && nextIdx >= 2)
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
    fun parseYtmWatchNextTracksSanitizesVideoTitlesAndFiltersJunk() {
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
                                        "videoId": "ccccccccccc",
                                        "title": {"runs": [{"text": "Kwik Flip | YTPMV"}]},
                                        "longBylineText": {"runs": [{"text": "90's cartoons"}]},
                                        "lengthText": {"runs": [{"text": "1:45"}]}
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
        assertEquals(3, parsed.size)
        assertEquals("Blinding Lights", parsed[0].title)
        assertEquals("The Weeknd", parsed[0].artist)
        assertEquals("After Hours", parsed[0].album)
        assertEquals(200_000L, parsed[0].durationMs)

        val filtered = DesktopAutoplayRecommender.filterCandidates(
            candidates = parsed,
            seedTracks = listOf(parsed[0]),
            excludeKeys = emptySet(),
            maxResults = 10,
        )
        assertEquals(listOf("bbbbbbbbbbb"), filtered.map { it.id })
    }

    @Test
    fun unboundedHistoryRetainsOver150TracksAndDeduplicatesByIsrc() {
        val longQueue = (1..180).map { idx ->
            DesktopAudioTrack(
                id = "q$idx",
                uri = "spotify:track:q%021d".format(idx),
                title = "Queue Song $idx",
                artist = "Queue Artist $idx",
                durationMs = 180_000L,
                isrc = "USQ%09d".format(idx),
            )
        }
        val keys = DesktopEngineAutoplayCoordinator.buildExcludeKeys(longQueue)
        assertTrue("u:spotify:track:q%021d".format(1) in keys, "Track #1 must still be excluded past 150 tracks")
        assertTrue("isrc:USQ000000001" in keys, "Track #1 ISRC must be indexed")

        val isrcDuplicate = DesktopAudioTrack(
            id = "sc_9999",
            uri = "soundcloud:track:9999",
            title = "Completely Different Remaster Label",
            artist = "Uploader Alias",
            durationMs = 180_000L,
            isrc = "USQ-000-000-001",
        )
        val freshTrack = DesktopAudioTrack(
            id = "fresh1",
            uri = "spotify:track:fresh11111111111111111",
            title = "Brand New Song",
            artist = "New Artist",
            durationMs = 190_000L,
            isrc = "USNEW9999999",
        )
        val fresh = DesktopEngineAutoplayCoordinator.filterFresh(listOf(isrcDuplicate, freshTrack), longQueue)
        assertEquals(listOf("fresh1"), fresh.map { it.id })
    }

    @Test
    fun coordinatorPrefillsAtThresholdThreeAndRetriesAfterEmptyBatchOnNextTrack() = runBlocking {
        assertEquals(3, DesktopEngineAutoplayCoordinator.DEFAULT_PREFILL_THRESHOLD)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val calls = AtomicInteger(0)
        val readyTracks = AtomicReference<List<DesktopAudioTrack>>(emptyList())
        val queue = (1..5).map { idx ->
            DesktopAudioTrack(id = "t$idx", uri = "spotify:track:t%021d".format(idx), title = "Song $idx", artist = "Artist $idx")
        }
        val rec = DesktopAudioTrack(id = "r1", uri = "spotify:track:r000000000000000000001", title = "Rec 1", artist = "Rec Artist")
        val coord = DesktopEngineAutoplayCoordinator(
            scope = scope,
            logger = RecordingDesktopLogger(),
            provider = { _, _ ->
                if (calls.incrementAndGet() == 1) emptyList() else listOf(rec)
            },
        )
        try {
            coord.onQueueChanged(queue.size)
            // remainingUpcoming = 4 (> threshold 3) must NOT prefill yet.
            coord.maybePrefill(queue[0], 0, remainingUpcoming = 4, Repeat.OFF, true, queue) { _, _ -> }
            delay(50L)
            assertEquals(0, calls.get())

            // remainingUpcoming = 3 triggers prefill (first call returns empty).
            coord.maybePrefill(queue[1], 1, remainingUpcoming = 3, Repeat.OFF, true, queue) { _, tracks ->
                readyTracks.set(tracks)
            }
            repeat(40) { if (calls.get() >= 1) return@repeat; delay(15L) }
            assertEquals(1, calls.get())
            assertTrue(readyTracks.get().isEmpty())

            // Advancing to next track (queue[2], remainingUpcoming = 2) retries cleanly instead of staying stuck.
            coord.maybePrefill(queue[2], 2, remainingUpcoming = 2, Repeat.OFF, true, queue) { _, tracks ->
                readyTracks.set(tracks)
            }
            repeat(40) { if (readyTracks.get().isNotEmpty()) return@repeat; delay(15L) }
            assertEquals(2, calls.get())
            assertEquals(listOf("r1"), readyTracks.get().map { it.id })
        } finally {
            coord.close()
            scope.cancel()
        }
    }
}
