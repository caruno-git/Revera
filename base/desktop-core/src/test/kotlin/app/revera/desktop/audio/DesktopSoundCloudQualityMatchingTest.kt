/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.TrackInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopSoundCloudQualityMatchingTest {

    private val mp3Tc = listOf(
        DesktopSoundCloudAudioFallback.Transcoding(
            url = "https://api-v2.soundcloud.com/media/1/stream/progressive",
            protocol = "progressive",
            mimeType = "audio/mpeg",
            snipped = false,
            preset = "mp3_0_0",
        ),
    )

    private val hlsAacTc = listOf(
        DesktopSoundCloudAudioFallback.Transcoding(
            url = "https://api-v2.soundcloud.com/media/2/stream/hls",
            protocol = "hls",
            mimeType = """audio/mp4; codecs="mp4a.40.2"""",
            snipped = false,
            preset = "aac_160k",
        ),
    )

    @Test
    fun `hard rejects unrequested remix slowed cover live nightcore and Russian edits even with matching duration`() {
        val track = TrackInfo(
            id = "t1",
            uri = "spotify:track:t1",
            title = "Give Me Hints",
            artist = "s0rrow",
            artists = listOf("s0rrow"),
            album = "very sorrow days",
            durationMs = 95_000L,
        )
        val junk = listOf(
            candidate(1, "Give Me Hints (Slowed + Reverb)", "s0rrow", 96_000L),
            candidate(2, "Give Me Hints (Remix)", "s0rrow", 95_000L),
            candidate(3, "Give Me Hints [Sped Up]", "s0rrow", 94_000L),
            candidate(4, "Give Me Hints (Acoustic Cover)", "s0rrow", 95_000L),
            candidate(5, "Give Me Hints (Live Session)", "s0rrow", 95_000L),
            candidate(6, "Give Me Hints (Bass Boosted)", "s0rrow", 95_000L),
            candidate(7, "Give Me Hints", "Slowed & Reverb Hub", 95_000L, rawTitle = "s0rrow - Give Me Hints"),
            candidate(8, "Give Me Hints", "s0rrow", 95_000L, tagList = "nightcore remix"),
            candidate(9, "Give Me Hints (ремикс)", "s0rrow", 95_000L),
            candidate(10, "Give Me Hints (замедленная)", "s0rrow", 95_000L),
            candidate(11, "Give Me Hints (кавер)", "s0rrow", 95_000L),
            candidate(12, "Give Me Hints", "CompletelyDifferentArtist", 95_000L),
        )

        val ranked = DesktopSoundCloudParser.filterAndRankTracks(track, junk)
        assertTrue(ranked.isEmpty(), "Expected all junk variants and wrong-artist uploads to be rejected, got: $ranked")
    }

    @Test
    fun `allows requested variants and avoids word-boundary false positives on normal song titles`() {
        val slowedRequest = TrackInfo(
            id = "t2",
            uri = "spotify:track:t2",
            title = "Give Me Hints (Slowed)",
            artist = "s0rrow",
            artists = listOf("s0rrow"),
            album = "",
            durationMs = 115_000L,
        )
        val slowedMatch = candidate(20, "Give Me Hints (Slowed)", "s0rrow", 115_500L)
        assertEquals(listOf(20L), DesktopSoundCloudParser.filterAndRankTracks(slowedRequest, listOf(slowedMatch)).map { it.id })

        val normalTitleTrack = TrackInfo(
            id = "t3",
            uri = "spotify:track:t3",
            title = "Stay Alive in the Rain",
            artist = "Main Credit",
            artists = listOf("Main Credit"),
            album = "Mixtape 1",
            durationMs = 180_000L,
        )
        val cleanOriginal = candidate(
            id = 21,
            title = "Stay Alive in the Rain (prod. Studio)",
            artist = "Main Credit",
            durationMs = 180_200L,
            uploader = "Main Credit",
            verified = true,
        )
        assertEquals(listOf(21L), DesktopSoundCloudParser.filterAndRankTracks(normalTitleTrack, listOf(cleanOriginal)).map { it.id })
    }

    @Test
    fun `ranks official verified or ISRC HLS AAC upload above low-play progressive MP3 reupload`() {
        val track = TrackInfo(
            id = "t4",
            uri = "spotify:track:t4",
            title = "Midnight Telemetry",
            artist = "Kino Synth",
            artists = listOf("Kino Synth"),
            album = "Northern Lights",
            durationMs = 210_000L,
            isrc = "USREV2600001",
        )
        val fanReupload = candidate(
            id = 101,
            title = "Midnight Telemetry (reupload)",
            artist = "Kino Synth",
            durationMs = 210_500L,
            rawTitle = "Kino Synth - Midnight Telemetry (reupload)",
            uploader = "random_archive_99",
            verified = false,
            hasPubMeta = false,
            plays = 120L,
            transcodings = mp3Tc,
        )
        val officialHls = candidate(
            id = 202,
            title = "Midnight Telemetry",
            artist = "Kino Synth",
            durationMs = 210_000L,
            uploader = "Kino Synth",
            verified = true,
            hasPubMeta = true,
            plays = 450_000L,
            likes = 18_000L,
            isrc = "USREV2600001",
            transcodings = hlsAacTc,
        )

        val ranked = DesktopSoundCloudParser.filterAndRankTracks(track, listOf(fanReupload, officialHls))
        assertEquals(listOf(202L, 101L), ranked.map { it.id })
    }

    @Test
    fun `parseTrackObject extracts verified publisher metadata playback count and tag list`() {
        val json = Json.parseToJsonElement(
            """
            {
              "id": 555,
              "title": "Midnight Telemetry",
              "duration": 210000,
              "full_duration": 210000,
              "policy": "ALLOW",
              "playback_count": 125000,
              "likes_count": 4200,
              "tag_list": "synthwave electronic",
              "genre": "Electronic",
              "user": { "username": "Kino Synth", "verified": true },
              "publisher_metadata": { "artist": "Kino Synth", "isrc": "US-REV-26-00001" },
              "media": {
                "transcodings": [
                  {
                    "url": "https://api-v2.soundcloud.com/media/555/stream/hls",
                    "snipped": false,
                    "preset": "aac_160k",
                    "format": { "protocol": "hls", "mime_type": "audio/mp4; codecs=\"mp4a.40.2\"" }
                  }
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject

        val parsed = DesktopSoundCloudParser.parseTrackObject(json)
        assertEquals(555L, parsed?.id)
        assertEquals("USREV2600001", parsed?.isrc)
        assertEquals(true, parsed?.verifiedUploader)
        assertEquals(true, parsed?.hasPublisherMetadata)
        assertEquals(125_000L, parsed?.playbackCount)
        assertEquals(4_200L, parsed?.likesCount)
        assertEquals("synthwave electronic", parsed?.tagList)
    }

    private fun candidate(
        id: Long,
        title: String,
        artist: String,
        durationMs: Long,
        rawTitle: String = title,
        uploader: String = artist,
        verified: Boolean = false,
        hasPubMeta: Boolean = false,
        plays: Long = 5_000L,
        likes: Long = 100L,
        tagList: String = "",
        isrc: String? = null,
        transcodings: List<DesktopSoundCloudAudioFallback.Transcoding> = mp3Tc,
    ) = DesktopSoundCloudAudioFallback.SearchTrack(
        id = id,
        title = title,
        artist = artist,
        durationMs = durationMs,
        fullDurationMs = durationMs,
        policy = "ALLOW",
        trackAuthorization = null,
        transcodings = transcodings,
        isrc = isrc,
        rawTitle = rawTitle,
        uploader = uploader,
        verifiedUploader = verified,
        hasPublisherMetadata = hasPubMeta,
        playbackCount = plays,
        likesCount = likes,
        tagList = tagList,
    )
}
