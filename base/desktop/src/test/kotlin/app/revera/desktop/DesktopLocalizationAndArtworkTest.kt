/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopStringsLoader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class DesktopLocalizationAndArtworkTest {

    @Test
    fun englishAndRussianBundlesLoadWithFullKeyParity() {
        val enKeys = DesktopStringsLoader.englishKeys()
        val ruKeys = DesktopStringsLoader.russianKeys()
        assertTrue(enKeys.isNotEmpty(), "Expected English i18n keys to be loaded")
        assertTrue(ruKeys.isNotEmpty(), "Expected Russian i18n keys to be loaded")
        assertEquals(enKeys, ruKeys, "English and Russian i18n property bundles must contain identical keys")

        val en = DesktopStringsLoader.resolve("en")
        val ru = DesktopStringsLoader.resolve("ru")
        assertFalse(en.isRussian)
        assertTrue(ru.isRussian)
        assertEquals("Settings", en.t("settings.title"))
        assertFalse(ru.t("settings.title").equals("Settings", ignoreCase = true))

        val autoRu = DesktopStringsLoader.resolve("system", Locale.forLanguageTag("ru-RU"))
        val autoEn = DesktopStringsLoader.resolve("system", Locale.US)
        assertTrue(autoRu.isRussian)
        assertFalse(autoEn.isRussian)
    }

    @Test
    fun formatReleaseDateStripsIsoTimestampCleanly() {
        val en = DesktopStringsLoader.resolve("en")
        val ru = DesktopStringsLoader.resolve("ru")

        val enFormatted = en.formatReleaseDate("2026-12-05T00:00:00Z").orEmpty()
        val ruFormatted = ru.formatReleaseDate("2026-12-05T00:00:00Z").orEmpty()

        assertTrue(enFormatted.contains("2026"), "Expected year in formatted EN date: $enFormatted")
        assertFalse(enFormatted.contains("T00:00:00Z"), "Raw ISO suffix leaked in EN date: $enFormatted")
        assertTrue(ruFormatted.contains("2026"), "Expected year in formatted RU date: $ruFormatted")
        assertFalse(ruFormatted.contains("T00:00:00Z"), "Raw ISO suffix leaked in RU date: $ruFormatted")
        assertEquals("2024", en.formatReleaseDate("2024"))
    }

    @Test
    fun artworkUrlCandidatesResolveSpotifyUrisAndUpgradeLowResCdnSizes() {
        val spotifyImage = DesktopArtworkLoader.resolveArtworkUrlCandidates("spotify:image:ab67706c0000da84deadbeef")
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab67706c0000da84deadbeef",
                "https://image-cdn-ak.spotifycdn.com/image/ab67706c0000da84deadbeef",
            ),
            spotifyImage,
        )

        val upgradedAlbum = DesktopArtworkLoader.resolveArtworkUrlCandidates(
            "https://i.scdn.co/image/ab67616d00001e021234567890abcdef",
        )
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab67616d0000b2731234567890abcdef",
                "https://i.scdn.co/image/ab67616d00001e021234567890abcdef",
            ),
            upgradedAlbum,
        )

        val upgradedArtist = DesktopArtworkLoader.resolveArtworkUrlCandidates(
            "https://i.scdn.co/image/ab6761610000f1781234567890abcdef",
        )
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab6761610000e5eb1234567890abcdef",
                "https://i.scdn.co/image/ab6761610000f1781234567890abcdef",
            ),
            upgradedArtist,
        )
    }
}
