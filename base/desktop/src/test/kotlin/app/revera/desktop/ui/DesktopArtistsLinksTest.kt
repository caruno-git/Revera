/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopArtistsLinksTest {

    private fun sampleTrack(
        artist: String = "",
        artists: List<String> = emptyList(),
        primaryArtistUri: String? = null,
    ): DesktopAudioTrack = DesktopAudioTrack(
        id = "track-1",
        uri = "spotify:track:track-1",
        title = "Lethal Swag",
        artist = artist,
        artists = artists,
        primaryArtistUri = primaryArtistUri,
        source = DesktopTrackSource.SPOTIFY_WEB,
    )

    @Test
    fun splitsStructuredMultiArtistListAndAttachesPrimaryUriOnlyToFirst() {
        val entries = parseDesktopTrackArtists(
            sampleTrack(
                artist = "16:9 krollo, 2gloktayoh",
                artists = listOf("16:9 krollo", "2gloktayoh"),
                primaryArtistUri = "spotify:artist:primary",
            ),
        )
        assertEquals(2, entries.size)
        assertEquals("16:9 krollo", entries[0].name)
        assertEquals("spotify:artist:primary", entries[0].uri)
        assertEquals("2gloktayoh", entries[1].name)
        assertNull(entries[1].uri)
    }

    @Test
    fun preservesCommasInsideArtistNamesWhenStructuredListHasMultipleEntries() {
        val entries = parseDesktopTrackArtists(
            sampleTrack(
                artist = "Tyler, The Creator, Kali Uchis",
                artists = listOf("Tyler, The Creator", "Kali Uchis"),
                primaryArtistUri = "spotify:artist:tyler",
            ),
        )
        assertEquals(listOf("Tyler, The Creator", "Kali Uchis"), entries.map { it.name })
        assertEquals("spotify:artist:tyler", entries[0].uri)
        assertNull(entries[1].uri)
    }

    @Test
    fun fallsBackToCommaSplittingWhenStructuredArtistsListIsEmpty() {
        val entries = parseDesktopTrackArtists(
            sampleTrack(
                artist = "Alpha, Beta, Gamma",
                artists = emptyList(),
                primaryArtistUri = "spotify:artist:alpha",
            ),
        )
        assertEquals(listOf("Alpha", "Beta", "Gamma"), entries.map { it.name })
        assertEquals("spotify:artist:alpha", entries[0].uri)
        assertNull(entries[1].uri)
        assertNull(entries[2].uri)
    }

    @Test
    fun trimsDuplicatesAndBlankArtistEntries() {
        val entries = parseDesktopTrackArtists(
            sampleTrack(
                artist = "  Alpha , Beta , Alpha ,  ",
                artists = listOf("  Alpha ", "Beta", "Alpha", "   "),
                primaryArtistUri = "   ",
            ),
        )
        assertEquals(listOf("Alpha", "Beta"), entries.map { it.name })
        assertNull(entries[0].uri)
        assertNull(entries[1].uri)
    }

    @Test
    fun returnsEmptyListWhenNoArtistTextExists() {
        assertTrue(parseDesktopTrackArtists(sampleTrack(artist = "   ", artists = emptyList())).isEmpty())
    }
}
