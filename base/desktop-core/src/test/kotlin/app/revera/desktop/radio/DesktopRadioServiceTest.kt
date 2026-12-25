/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.radio

import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopRadioTag
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.createTestPaths
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Path

class DesktopRadioServiceTest {

    @Test
    fun parseStationsJsonFiltersHttpBrokenDeduplicatesAndDetectsHls() {
        val raw = """
            [
              {
                "stationuuid": "11111111-1111-1111-1111-111111111111",
                "name": "  Synthwave FM  ",
                "url": "http://insecure.example/raw.mp3",
                "url_resolved": "https://stream.synthwave.example/live.mp3",
                "homepage": "https://synthwave.example",
                "favicon": "https://synthwave.example/icon.png",
                "tags": "synthwave, retro, synthwave, ",
                "country": "Germany",
                "countrycode": "de",
                "language": "english",
                "codec": "mp3",
                "bitrate": 320,
                "votes": 420,
                "lastcheckok": 1,
                "hls": 0
              },
              {
                "stationuuid": "11111111-1111-1111-1111-111111111111",
                "name": "Duplicate UUID Station",
                "url_resolved": "https://stream.synthwave.example/other.mp3",
                "lastcheckok": 1,
                "hls": 0
              },
              {
                "stationuuid": "22222222-2222-2222-2222-222222222222",
                "name": "Duplicate Stream URL Station",
                "url_resolved": "HTTPS://STREAM.SYNTHWAVE.EXAMPLE/LIVE.MP3",
                "lastcheckok": 1,
                "hls": 0
              },
              {
                "stationuuid": "33333333-3333-3333-3333-333333333333",
                "name": "Cleartext HTTP Station",
                "url": "http://cleartext.example/stream.mp3",
                "url_resolved": "http://cleartext.example/stream.mp3",
                "lastcheckok": 1,
                "hls": 0
              },
              {
                "stationuuid": "44444444-4444-4444-4444-444444444444",
                "name": "Broken HTTPS Station",
                "url_resolved": "https://broken.example/stream.mp3",
                "lastcheckok": 0,
                "hls": 0
              },
              {
                "stationuuid": "55555555-5555-5555-5555-555555555555",
                "name": "HLS By Flag",
                "url_resolved": "https://hls-flag.example/live/audio",
                "codec": "aac",
                "bitrate": 128,
                "votes": 95,
                "lastcheckok": true,
                "hls": 1
              },
              {
                "stationuuid": "66666666-6666-6666-6666-666666666666",
                "name": "HLS By Path",
                "url_resolved": "https://hls-path.example/channels/main.M3U8?token=abc",
                "codec": "aac+",
                "bitrate": 192,
                "votes": 50,
                "lastcheckok": 1,
                "hls": 0
              },
              {
                "stationuuid": "77777777-7777-7777-7777-777777777777",
                "name": "Missing Url",
                "url": "",
                "lastcheckok": 1
              }
            ]
        """.trimIndent()

        val (stations, unplayable) = DesktopRadioBrowserClient.parseStationsJson(raw)
        assertEquals(3, stations.size)
        // Cleartext HTTP + Broken HTTPS + Missing URL = 3 unplayable; duplicates are not counted as unplayable.
        assertEquals(3, unplayable)

        val first = stations[0]
        assertEquals("11111111-1111-1111-1111-111111111111", first.uuid)
        assertEquals("Synthwave FM", first.name)
        assertEquals("https://stream.synthwave.example/live.mp3", first.streamUrl)
        assertEquals(listOf("synthwave", "retro"), first.tags)
        assertEquals("DE", first.countryCode)
        assertEquals("MP3", first.codec)
        assertEquals(320, first.bitrateKbps)
        assertEquals(420, first.votes)
        assertFalse(first.hls)

        val second = stations[1]
        assertEquals("55555555-5555-5555-5555-555555555555", second.uuid)
        assertTrue(second.hls)

        val third = stations[2]
        assertEquals("66666666-6666-6666-6666-666666666666", third.uuid)
        assertTrue(third.hls)

        val (limited, limitedUnplayable) = DesktopRadioBrowserClient.parseStationsJson(raw, limit = 2)
        assertEquals(2, limited.size)
        assertEquals(3, limitedUnplayable)
    }

    @Test
    fun parseTagsJsonTrimsDeduplicatesAndRespectsLimit() {
        val raw = """
            [
              {"name": " jazz ", "stationcount": 2400},
              {"name": "Jazz", "stationcount": 999},
              {"name": "   ", "stationcount": 500},
              {"name": "ambient", "stationcount": -5},
              {"name": "electronic", "stationcount": 1800}
            ]
        """.trimIndent()

        val all = DesktopRadioBrowserClient.parseTagsJson(raw)
        assertEquals(
            listOf(
                DesktopRadioTag("jazz", 2400),
                DesktopRadioTag("ambient", 0),
                DesktopRadioTag("electronic", 1800),
            ),
            all,
        )

        val limited = DesktopRadioBrowserClient.parseTagsJson(raw, limit = 2)
        assertEquals(2, limited.size)
        assertEquals("ambient", limited[1].name)
    }

    @Test
    fun serviceLoadsSearchesPicksRandomAndPersistsFavoritesRoundtrip(@TempDir tempDir: Path) = runTest {
        val paths = createTestPaths(tempDir.toFile()).also { it.ensureDirectories() }
        val logger = RecordingDesktopLogger()
        val httpClient = OkHttpClient()

        val topStation = sampleStation(uuid = "uuid-top-1", name = "Night Jazz", tags = listOf("jazz"))
        val searchStation = sampleStation(
            uuid = "uuid-search-2",
            name = "Tokyo LoFi",
            streamUrl = "https://lofi.example/stream.m3u8",
            tags = listOf("lofi", "chill"),
        )
        val randomPick = sampleStation(uuid = "uuid-rand-3", name = "Alpine Ambient", tags = listOf("ambient"))
        val stubClient = StubRadioBrowserClient(
            httpClient = httpClient,
            topResult = listOf(topStation) to 4,
            searchResult = listOf(searchStation) to 2,
            tagsResult = listOf(DesktopRadioTag("jazz", 1200), DesktopRadioTag("lofi", 840)),
            randomResult = randomPick,
        )

        val service = DesktopRadioServiceImpl(
            paths = paths,
            httpClient = httpClient,
            logger = logger,
            client = stubClient,
        )

        service.loadInitial()
        val initial = service.snapshot.value
        assertFalse(initial.loading)
        assertNull(initial.error)
        assertEquals(listOf(topStation), initial.stations)
        assertEquals(4, initial.unplayableFilteredCount)
        assertEquals(2, initial.popularTags.size)

        service.search(query = "  Tokyo  ", tag = " lofi ")
        val searched = service.snapshot.value
        assertFalse(searched.loading)
        assertEquals("Tokyo", searched.query)
        assertEquals("lofi", searched.selectedTag)
        assertEquals(listOf(searchStation), searched.stations)
        assertEquals(2, searched.unplayableFilteredCount)
        assertEquals("Tokyo" to "lofi", stubClient.lastSearchArgs)

        val picked = service.randomStation()
        assertEquals(randomPick, picked)

        // Toggle favorite on both stations; verify state + atomic JSON persistence.
        assertTrue(service.toggleFavorite(topStation))
        assertTrue(service.isFavorite(topStation.uuid))
        assertTrue(service.toggleFavorite(searchStation))
        assertTrue(service.isFavorite(searchStation.uuid))
        assertEquals(listOf(searchStation.uuid, topStation.uuid), service.snapshot.value.favorites.map { it.uuid })
        assertTrue(service.snapshot.value.favorites.first().hls)

        val favoritesFile = File(paths.dataDir, DesktopRadioServiceImpl.FAVORITES_FILE_NAME)
        assertTrue(favoritesFile.isFile)

        // Reject non-HTTPS stream from favorites.
        val insecureStation = sampleStation(
            uuid = "uuid-http",
            name = "Insecure Radio",
            streamUrl = "http://insecure.example/live.mp3",
        )
        assertFalse(service.toggleFavorite(insecureStation))
        assertFalse(service.isFavorite(insecureStation.uuid))

        // Reload in a fresh service instance to verify disk roundtrip.
        val reloaded = DesktopRadioServiceImpl(
            paths = paths,
            httpClient = httpClient,
            logger = logger,
            client = stubClient,
        )
        assertTrue(reloaded.isFavorite(topStation.uuid))
        assertTrue(reloaded.isFavorite(searchStation.uuid))
        assertEquals(2, reloaded.snapshot.value.favorites.size)

        // Remove favorite and verify removal persists across reload.
        assertFalse(reloaded.toggleFavorite(topStation))
        assertFalse(reloaded.isFavorite(topStation.uuid))
        assertEquals(listOf(searchStation.uuid), reloaded.snapshot.value.favorites.map { it.uuid })

        val afterRemoval = DesktopRadioServiceImpl(
            paths = paths,
            httpClient = httpClient,
            logger = logger,
            client = stubClient,
        )
        assertFalse(afterRemoval.isFavorite(topStation.uuid))
        assertTrue(afterRemoval.isFavorite(searchStation.uuid))
    }

    @Test
    fun serviceCapturesClientErrorsIntoSnapshot(@TempDir tempDir: Path) = runTest {
        val paths = createTestPaths(tempDir.toFile()).also { it.ensureDirectories() }
        val logger = RecordingDesktopLogger()
        val httpClient = OkHttpClient()
        val failingClient = StubRadioBrowserClient(
            httpClient = httpClient,
            failure = IOException("Directory unreachable"),
        )
        val service = DesktopRadioServiceImpl(paths, httpClient, logger, failingClient)

        service.search("ambient", null)
        assertFalse(service.snapshot.value.loading)
        assertNotNull(service.snapshot.value.error)
        assertTrue(service.snapshot.value.error.orEmpty().contains("Directory unreachable"))

        assertNull(service.randomStation())
    }

    private fun sampleStation(
        uuid: String,
        name: String,
        streamUrl: String = "https://radio.example/$uuid.mp3",
        tags: List<String> = emptyList(),
    ): DesktopRadioStation = DesktopRadioStation(
        uuid = uuid,
        name = name,
        streamUrl = streamUrl,
        country = "Japan",
        countryCode = "JP",
        codec = "MP3",
        bitrateKbps = 192,
        votes = 120,
        tags = tags,
    )

    private class StubRadioBrowserClient(
        httpClient: OkHttpClient,
        private val topResult: Pair<List<DesktopRadioStation>, Int> = emptyList<DesktopRadioStation>() to 0,
        private val searchResult: Pair<List<DesktopRadioStation>, Int> = emptyList<DesktopRadioStation>() to 0,
        private val tagsResult: List<DesktopRadioTag> = emptyList(),
        private val randomResult: DesktopRadioStation? = null,
        private val failure: IOException? = null,
    ) : DesktopRadioBrowserClient(httpClient) {

        var lastSearchArgs: Pair<String, String?>? = null
            private set

        override suspend fun topStations(limit: Int): Pair<List<DesktopRadioStation>, Int> {
            failure?.let { throw it }
            return topResult
        }

        override suspend fun searchStations(
            query: String,
            tag: String?,
            limit: Int,
        ): Pair<List<DesktopRadioStation>, Int> {
            failure?.let { throw it }
            lastSearchArgs = query to tag
            return searchResult
        }

        override suspend fun popularTags(limit: Int): List<DesktopRadioTag> {
            failure?.let { throw it }
            return tagsResult
        }

        override suspend fun randomStation(): DesktopRadioStation? {
            failure?.let { throw it }
            return randomResult
        }
    }
}
