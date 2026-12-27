/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SharedRadioBrowserTest {

    @Test
    fun urlUuidAndMimeChecksMatchDirectoryRules() {
        val uuid = "cf383460-c764-477e-a17b-33d1bff7a9aa"
        assertEquals(uuid, SharedRadioBrowser.asStationUuid("  $uuid  "))
        assertNull(SharedRadioBrowser.asStationUuid("lofi radio"))

        assertTrue(SharedRadioBrowser.isPlayableUrl("https://radio.example/live.mp3"))
        assertTrue(SharedRadioBrowser.isPlayableUrl("HTTPS://radio.example:8443/stream"))
        assertFalse(SharedRadioBrowser.isPlayableUrl("http://radio.example/live.mp3"))
        assertFalse(SharedRadioBrowser.isPlayableUrl("https:///no-host"))

        assertTrue(SharedRadioBrowser.looksHls("https://cdn.example/live/master.M3U8?token=1"))
        assertFalse(SharedRadioBrowser.looksHls("https://cdn.example/live.mp3?f=.m3u8"))

        assertTrue(SharedRadioBrowser.isAudioContentType("Audio/AAC; charset=utf-8"))
        assertTrue(SharedRadioBrowser.isAudioContentType("application/vnd.apple.mpegurl"))
        assertFalse(SharedRadioBrowser.isAudioContentType("text/html"))
        assertFalse(SharedRadioBrowser.isAudioContentType(null))
    }

    @Test
    fun pathBuildersEncodeQueriesAndRandomOffsets() {
        assertEquals(
            "/json/stations/search?hidebroken=true&limit=20&order=votes&reverse=true&name=synth+wave&tag=lo-fi",
            SharedRadioBrowser.searchPath(query = "synth wave", tag = "lo-fi", limit = 10),
        )
        assertEquals("/json/stations/byuuid?uuids=abc-123", SharedRadioBrowser.byUuidPath("abc-123"))
        assertEquals("/json/tags?order=stationcount&reverse=true&limit=24", SharedRadioBrowser.tagsPath(24))
        assertEquals("/json/url/abc-123", SharedRadioBrowser.clickPath("abc-123"))

        val draw = SharedRadioBrowser.randomDrawPath(30, Random(42))
        assertTrue(draw.startsWith("/json/stations/search?hidebroken=true&is_https=true&order=random&limit=30&offset="))
        assertEquals(3, SharedRadioBrowser.FALLBACK_HOSTS.size)
    }

    @Test
    fun parseStationsAndTagsSupportAndroidAndDesktopModes() {
        val raw = """
            [
              {"stationuuid":"id-1","name":"  Jazz FM ","url":"http://x.example/raw","url_resolved":"https://jazz.example/live.mp3","tags":"jazz, chill, jazz","countrycode":"de","codec":"mp3","bitrate":320,"votes":50,"lastcheckok":1,"hls":0},
              {"stationuuid":"id-1","name":"Dup UUID","url_resolved":"https://jazz.example/other.mp3","lastcheckok":1},
              {"stationuuid":"id-2","name":"Dup URL","url_resolved":"HTTPS://JAZZ.EXAMPLE/LIVE.MP3","lastcheckok":1},
              {"stationuuid":"id-3","name":"Broken","url_resolved":"https://broken.example/live.mp3","lastcheckok":0},
              {"stationuuid":"id-4","name":"Cleartext","url_resolved":"http://plain.example/live.mp3","lastcheckok":1},
              {"stationuuid":"id-5","name":"HLS","url_resolved":"https://hls.example/stream.m3u8","lastcheckok":1}
            ]
        """.trimIndent()

        // Desktop strict mode: filters broken + cleartext, deduplicates UUID/URL, uppercases codes.
        val desktop = SharedRadioBrowser.parseStationsJson(
            raw = raw,
            requireLastCheckOk = true,
            deduplicate = true,
            fallbackName = "Unnamed Station",
            trimFields = true,
            uppercaseCodes = true,
            deduplicateTags = true,
            clampNonNegative = true,
            synthesizeEmptyUuid = true,
        )
        assertEquals(2, desktop.stations.size)
        assertEquals(2, desktop.unplayable)
        assertEquals("Jazz FM", desktop.stations[0].name)
        assertEquals("DE", desktop.stations[0].countryCode)
        assertEquals("MP3", desktop.stations[0].codec)
        assertEquals(listOf("jazz", "chill"), desktop.stations[0].tags)
        assertTrue(desktop.stations[1].hls)

        // Android mode: filters only non-HTTPS, preserves lastCheckOk flag without dedupe.
        val android = SharedRadioBrowser.parseStationsJson(raw = raw, limit = 10)
        assertEquals(5, android.stations.size)
        assertEquals(1, android.unplayable)

        val tagsRaw = """[{"name":" jazz ","stationcount":100},{"name":"Jazz","stationcount":50},{"name":"ambient","stationcount":-3},{"name":"  ","stationcount":1}]"""
        val tags = SharedRadioBrowser.parseTagsJson(tagsRaw, limit = 10, trimNames = true, deduplicate = true, clampNonNegative = true)
        assertEquals(listOf(SharedRadioTag("jazz", 100), SharedRadioTag("ambient", 0)), tags)
    }
}
