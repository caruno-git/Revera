package app.myspoti.spotify

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class AlbumReleaseDateParserTest {

    @Test
    fun `parses structured year month day date from Spotify discography nodes`() {
        val node = Json.parseToJsonElement(
            """
            {
              "releases": {
                "items": [
                  {
                    "uri": "spotify:album:abc123",
                    "name": "Velvet Signals",
                    "type": "SINGLE",
                    "date": { "year": 2025, "month": 4, "day": 9, "precision": "DAY" },
                    "tracks": { "totalCount": 3 },
                    "label": "Revera Sound",
                    "coverArt": { "sources": [{ "url": "https://i.scdn.co/image/1", "width": 640, "height": 640 }] }
                  }
                ]
              }
            }
            """.trimIndent(),
        )
        val parsed = release(node)
        assertNotNull(parsed)
        assertEquals("2025-04-09", parsed?.releaseDate)
        assertEquals("SINGLE", parsed?.type)
        assertEquals(3, parsed?.trackCount)
        assertEquals("Revera Sound", parsed?.label)
    }

    @Test
    fun `respects MONTH and YEAR date precision and falls back to albumType`() {
        val monthNode = Json.parseToJsonElement(
            """
            {
              "uri": "spotify:album:m1",
              "name": "Spring Tape",
              "albumType": "EP",
              "date": { "year": 2024, "month": 3, "day": 1, "precision": "MONTH" }
            }
            """.trimIndent(),
        )
        val yearNode = Json.parseToJsonElement(
            """
            {
              "uri": "spotify:album:y1",
              "name": "Archive",
              "type": "COMPILATION",
              "date": { "year": 2019, "month": 1, "day": 1, "precision": "YEAR" }
            }
            """.trimIndent(),
        )
        val isoNode = Json.parseToJsonElement(
            """
            {
              "uri": "spotify:album:i1",
              "name": "Iso Album",
              "type": "ALBUM",
              "date": { "isoString": "2026-11-20T00:00:00Z", "year": 2026 }
            }
            """.trimIndent(),
        )

        val monthAlbum = album(monthNode)
        val yearAlbum = album(yearNode)
        val isoAlbum = album(isoNode)

        assertEquals("2024-03", monthAlbum?.releaseDate)
        assertEquals("EP", monthAlbum?.type)
        assertEquals("2019", yearAlbum?.releaseDate)
        assertEquals("COMPILATION", yearAlbum?.type)
        assertEquals("2026-11-20T00:00:00Z", isoAlbum?.releaseDate)
    }
}
