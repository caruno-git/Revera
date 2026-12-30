/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Album
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopLocalArtist
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalTrack
import app.revera.desktop.contracts.DesktopTrackSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class DesktopArtistDiscographyLoaderTest {

    @Test
    fun mergeArtistReleasesPreservesChronologicalAndEnrichedPopularOrders() {
        val popular = listOf(
            Album(
                uri = "spotify:album:hit",
                name = "Classic Hit",
                artists = listOf(ArtistRef("spotify:artist:1", "Kino Synth")),
                images = listOf(Image("https://cdn.example/hit.jpg", 640, 640)),
                type = "ALBUM",
                releaseDate = "2022",
                trackCount = 0,
            ),
            Album(
                uri = "spotify:album:new",
                name = "Fresh Single",
                artists = listOf(ArtistRef("spotify:artist:1", "Kino Synth")),
                images = emptyList(),
                type = "SINGLE",
                releaseDate = "2026",
                trackCount = 1,
            ),
        )
        val discography = listOf(
            Album(
                uri = "spotify:album:new",
                name = "Fresh Single",
                artists = emptyList(),
                images = listOf(Image("https://cdn.example/new.jpg", 640, 640)),
                type = "SINGLE",
                releaseDate = "2026-08-14T00:00:00Z",
                trackCount = 2,
                label = "Revera Lab",
            ),
            Album(
                uri = "spotify:album:ep",
                name = "Midterm EP",
                artists = listOf(ArtistRef("spotify:artist:1", "Kino Synth")),
                images = emptyList(),
                type = "EP",
                releaseDate = "2024-05-03",
                trackCount = 5,
            ),
            Album(
                uri = "spotify:album:hit",
                name = "Classic Hit",
                artists = emptyList(),
                images = emptyList(),
                type = "ALBUM",
                releaseDate = "2022-11-19",
                trackCount = 11,
                label = "Analog Tape",
            ),
        )

        val merged = DesktopArtistDiscographyLoader.mergeArtistReleases(
            popular = popular,
            discography = discography,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )

        assertEquals(listOf("spotify:album:new", "spotify:album:ep", "spotify:album:hit"), merged.newestFirst.map { it.uri })
        assertEquals(listOf("spotify:album:hit", "spotify:album:new", "spotify:album:ep"), merged.popularOrder.map { it.uri })

        val enrichedHit = merged.popularOrder.first()
        assertEquals("2022-11-19", enrichedHit.releaseDate)
        assertEquals("ALBUM", enrichedHit.releaseType)
        assertEquals(11, enrichedHit.trackCount)
        assertEquals("Analog Tape", enrichedHit.label)
        assertEquals("Kino Synth", enrichedHit.subtitle)

        val sanitizedNewest = merged.newestFirst.first()
        assertEquals("2026-08-14", sanitizedNewest.releaseDate)
        assertEquals("SINGLE", sanitizedNewest.releaseType)
        assertEquals(2, sanitizedNewest.trackCount)
    }

    @Test
    fun loadLocalDiscographySortsNewestFirstAndPopulatesTrackCount() {
        val t1 = DesktopLocalTrack("1", "Z:\\a.flac", "A", "Kino", "Old", year = 2019)
        val t2 = DesktopLocalTrack("2", "Z:\\b.flac", "B", "Kino", "New", year = 2025)
        val t3 = DesktopLocalTrack("3", "Z:\\c.flac", "C", "Kino", "New", year = 2025)
        val oldAlbum = DesktopLocalAlbum("al-old", "Old", "Kino", 2019, listOf(t1), null)
        val newAlbum = DesktopLocalAlbum("al-new", "New", "Kino", 2025, listOf(t2, t3), null)
        val snapshot = DesktopLocalLibrarySnapshot(
            tracks = listOf(t1, t2, t3),
            albums = listOf(oldAlbum, newAlbum),
            artists = listOf(DesktopLocalArtist("Kino", listOf(oldAlbum, newAlbum), 3)),
        )

        val discography = DesktopArtistDiscographyLoader.loadLocalDiscography(snapshot, "local:artist:Kino")
        assertNotNull(discography)
        assertEquals("Kino", discography?.artistName)
        assertEquals(listOf("local:album:al-new", "local:album:al-old"), discography?.releases?.map { it.uri })
        assertEquals("2025", discography?.releases?.first()?.releaseDate)
        assertEquals(2, discography?.releases?.first()?.trackCount)
        assertEquals("ALBUM", discography?.releases?.first()?.releaseType)
    }
}
