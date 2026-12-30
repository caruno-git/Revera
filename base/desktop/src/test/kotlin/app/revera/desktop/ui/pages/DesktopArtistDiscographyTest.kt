/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopDiscographyFilter
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.DesktopStringsLoader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopArtistDiscographyTest {

    private val releases = listOf(
        DesktopMediaItem(
            uri = "spotify:album:s1",
            kind = MediaKind.ALBUM,
            title = "Neon Rain",
            subtitle = "Kino Synth",
            releaseDate = "2026-05-12",
            releaseType = "SINGLE",
            trackCount = 1,
            label = "Revera Lab",
        ),
        DesktopMediaItem(
            uri = "spotify:album:a1",
            kind = MediaKind.ALBUM,
            title = "Northern Lights",
            subtitle = "Kino Synth",
            releaseDate = "2024-11-04",
            releaseType = "ALBUM",
            trackCount = 12,
            label = "Revera Records",
        ),
        DesktopMediaItem(
            uri = "spotify:album:ep1",
            kind = MediaKind.ALBUM,
            title = "Signal EP",
            subtitle = "Kino Synth",
            releaseDate = "2023-03",
            releaseType = "EP",
            trackCount = 4,
        ),
        DesktopMediaItem(
            uri = "spotify:album:c1",
            kind = MediaKind.ALBUM,
            title = "Anthology",
            subtitle = "Kino Synth",
            releaseDate = "2020",
            releaseType = "COMPILATION",
            trackCount = 18,
        ),
    )

    private val appearsOn = listOf(
        DesktopMediaItem(
            uri = "spotify:album:f1",
            kind = MediaKind.ALBUM,
            title = "Night Comp",
            subtitle = "Various Artists",
            releaseDate = "2025-01-19",
            releaseType = "COMPILATION",
            trackCount = 10,
        ),
    )

    @Test
    fun filtersAndSortsDiscographyAcrossCategoriesAndDirections() {
        val shelfFilters = availableArtistShelfFilters(releases, releases)
        assertEquals(
            listOf(
                DesktopDiscographyFilter.POPULAR,
                DesktopDiscographyFilter.ALBUMS,
                DesktopDiscographyFilter.SINGLES,
                DesktopDiscographyFilter.COMPILATIONS,
            ),
            shelfFilters,
        )

        val pageFilters = availableDiscographyPageFilters(releases, appearsOn)
        assertEquals(
            listOf(
                DesktopDiscographyFilter.ALL to 4,
                DesktopDiscographyFilter.ALBUMS to 1,
                DesktopDiscographyFilter.SINGLES to 2,
                DesktopDiscographyFilter.COMPILATIONS to 1,
                DesktopDiscographyFilter.APPEARS_ON to 1,
            ),
            pageFilters,
        )

        val singlesNewest = filterAndSortDiscography(releases, appearsOn, DesktopDiscographyFilter.SINGLES, DesktopDiscographySort.NEWEST_FIRST)
        assertEquals(listOf("spotify:album:s1", "spotify:album:ep1"), singlesNewest.map { it.uri })

        val allOldest = filterAndSortDiscography(releases, appearsOn, DesktopDiscographyFilter.ALL, DesktopDiscographySort.OLDEST_FIRST)
        assertEquals(
            listOf("spotify:album:c1", "spotify:album:ep1", "spotify:album:a1", "spotify:album:s1"),
            allOldest.map { it.uri },
        )

        val appears = filterAndSortDiscography(releases, appearsOn, DesktopDiscographyFilter.APPEARS_ON, DesktopDiscographySort.NEWEST_FIRST)
        assertEquals(listOf("spotify:album:f1"), appears.map { it.uri })
    }

    @Test
    fun formatsLocalizedDatesTypesCountsAndPluralsWithoutRawIso() {
        val ru = DesktopStringsLoader.resolve("ru")
        val en = DesktopStringsLoader.resolve("en")

        assertEquals("\u0411\u043E\u043B\u044C\u0448\u0435", discographyMoreLabel(ru))
        assertEquals("Show all", discographyMoreLabel(en))

        assertEquals("1 \u0440\u0435\u043B\u0438\u0437", formatReleaseCount(1, ru))
        assertEquals("2 \u0440\u0435\u043B\u0438\u0437\u0430", formatReleaseCount(2, ru))
        assertEquals("5 \u0440\u0435\u043B\u0438\u0437\u043E\u0432", formatReleaseCount(5, ru))
        assertEquals("11 \u0440\u0435\u043B\u0438\u0437\u043E\u0432", formatReleaseCount(11, ru))
        assertEquals("21 \u0440\u0435\u043B\u0438\u0437", formatReleaseCount(21, ru))
        assertEquals("1 release", formatReleaseCount(1, en))
        assertEquals("4 releases", formatReleaseCount(4, en))

        val latestSub = formatShelfReleaseSubtitle(releases[0], isLatest = true, strings = ru)
        assertTrue(latestSub.contains("\u041F\u043E\u0441\u043B\u0435\u0434\u043D\u0438\u0439 \u0440\u0435\u043B\u0438\u0437"))
        assertTrue(latestSub.contains("\u0421\u0438\u043D\u0433\u043B"))

        val albumMetaRu = formatFullReleaseMeta(releases[1], ru, extraDurationMs = 2_540_000L)
        assertTrue(albumMetaRu.first().contains("2024"), "Expected localized full date with year: $albumMetaRu")
        assertFalse(albumMetaRu.first().contains("T"), "Raw ISO suffix leaked: $albumMetaRu")
        assertTrue(albumMetaRu.any { it == "12 \u0442\u0440\u0435\u043A\u043E\u0432" }, "Expected track count: $albumMetaRu")
        assertTrue(albumMetaRu.any { it == "Revera Records" }, "Expected label: $albumMetaRu")
    }

    @Test
    fun navigatorNavigatesBetweenArtistAndDiscographyRoutes() {
        val nav = DesktopNavigator(DesktopRoute.ContextDetail("spotify:artist:1", MediaKind.ARTIST, "Kino Synth"))
        nav.navigate(DesktopRoute.ArtistDiscography("spotify:artist:1", "Kino Synth", DesktopDiscographyFilter.ALBUMS))
        assertEquals(
            DesktopRoute.ArtistDiscography("spotify:artist:1", "Kino Synth", DesktopDiscographyFilter.ALBUMS),
            nav.currentRoute.value,
        )
        assertTrue(nav.back())
        assertEquals(DesktopRoute.ContextDetail("spotify:artist:1", MediaKind.ARTIST, "Kino Synth"), nav.currentRoute.value)
    }
}
