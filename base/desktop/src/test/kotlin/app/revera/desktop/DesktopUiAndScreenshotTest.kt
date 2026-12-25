/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import app.myspoti.api.MediaKind
import app.myspoti.api.Uri
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.shell.buildDesktopPalette
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.max
import kotlin.math.min

class DesktopUiAndScreenshotTest {

    @Test
    fun navigatorManagesHistoryPanelsDialogsAndSearchFocus() {
        val nav = DesktopNavigator(DesktopRoute.Home)
        assertEquals(DesktopRoute.Home, nav.currentRoute.value)
        assertFalse(nav.canGoBack.value)
        assertFalse(nav.canGoForward.value)

        nav.navigate(DesktopRoute.LiveRadio)
        nav.navigate(DesktopRoute.WhatsNew)
        assertEquals(DesktopRoute.WhatsNew, nav.currentRoute.value)
        assertTrue(nav.canGoBack.value)
        assertTrue(nav.back())
        assertEquals(DesktopRoute.LiveRadio, nav.currentRoute.value)
        assertTrue(nav.canGoForward.value)
        assertTrue(nav.forward())
        assertEquals(DesktopRoute.WhatsNew, nav.currentRoute.value)

        nav.toggleRightPanel(DesktopRightPanel.FRIENDS)
        assertEquals(DesktopRightPanel.FRIENDS, nav.rightPanel.value)
        nav.toggleRightPanel(DesktopRightPanel.FRIENDS)
        assertEquals(DesktopRightPanel.NONE, nav.rightPanel.value)

        nav.openCreatePlaylistDialog()
        assertTrue(nav.createPlaylistDialogOpen.value)
        nav.closeCreatePlaylistDialog()
        assertFalse(nav.createPlaylistDialogOpen.value)

        val beforeFocus = nav.searchFocusSignal.value
        nav.requestSearchFocus()
        assertTrue(nav.currentRoute.value is DesktopRoute.Search)
        assertEquals(beforeFocus + 1, nav.searchFocusSignal.value)
    }

    @Test
    fun palettesMeetWcagAaContrastAcrossAllThemeModes() {
        for (mode in DesktopThemeMode.entries) {
            val palette = buildDesktopPalette(
                settings = DesktopSettings(themeMode = mode, accentArgb = 0xFF1DB954L),
                adaptiveAccent = if (mode == DesktopThemeMode.IMMERSIVE) Color(0xFFFF4F7B) else null,
            )
            val surfaces = listOf(
                "page" to palette.page,
                "sidebar" to palette.sidebar,
                "surface" to palette.surface,
                "surfaceRaised" to palette.surfaceRaised,
                "surfaceHover" to palette.surfaceHover,
            )
            for ((surfaceName, surfaceColor) in surfaces) {
                val primaryMin = if (surfaceName == "page") 7.0 else 4.5
                assertTrue(
                    contrastRatio(palette.textPrimary, surfaceColor) >= primaryMin,
                    "$mode primary text contrast too low on $surfaceName",
                )
                assertTrue(
                    contrastRatio(palette.textSecondary, surfaceColor) >= 4.5,
                    "$mode secondary text contrast too low on $surfaceName",
                )
                assertTrue(
                    contrastRatio(palette.textMuted, surfaceColor) >= 4.5,
                    "$mode muted text contrast too low on $surfaceName",
                )
            }
            assertTrue(
                contrastRatio(palette.onAccent, palette.accent) >= 4.5,
                "$mode onAccent contrast too low on accent",
            )
            if (mode == DesktopThemeMode.IMMERSIVE) {
                val worstCaseGlassBg = palette.glassFill.compositeOver(Color.White)
                assertTrue(
                    contrastRatio(palette.textPrimary, worstCaseGlassBg) >= 4.5,
                    "Immersive white text contrast too low on glass over white cover art",
                )
            }
        }
    }

    @Test
    fun rendersRedesignedReveraDesktopScreensViaSkiko() {
        val configuredDir = System.getProperty("revera.screenshot.dir")?.trim().orEmpty()
        val outDir = if (configuredDir.isNotEmpty()) {
            File(configuredDir)
        } else {
            File(System.getProperty("java.io.tmpdir"), "revera-screenshots")
        }.apply { mkdirs() }

        val classicServices = createFakeDesktopServices(File(outDir, "sandbox-classic"), DesktopThemeMode.DARK)
        val immersiveServices = createFakeDesktopServices(File(outDir, "sandbox-immersive"), DesktopThemeMode.IMMERSIVE)

        renderScreenPng(File(outDir, "01_home_classic.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            ReveraDesktopRoot(
                services = classicServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "02_home_immersive_lyrics.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            nav.openRightPanel(DesktopRightPanel.LYRICS)
            ReveraDesktopRoot(
                services = immersiveServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "03_immersive_fullscreen.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            nav.setImmersiveFullscreen(true)
            ReveraDesktopRoot(
                services = immersiveServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "04_live_radio_friends.png")) {
            val nav = DesktopNavigator(DesktopRoute.LiveRadio)
            nav.openRightPanel(DesktopRightPanel.FRIENDS)
            ReveraDesktopRoot(
                services = classicServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "05_search_categories.png")) {
            val nav = DesktopNavigator(DesktopRoute.Search())
            ReveraDesktopRoot(
                services = classicServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "06_settings_dsp.png")) {
            val nav = DesktopNavigator(DesktopRoute.Settings)
            nav.openRightPanel(DesktopRightPanel.DSP)
            ReveraDesktopRoot(
                services = classicServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "07_home_immersive_wide.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            ReveraDesktopRoot(
                services = immersiveServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        val baseLibrary = immersiveServices.library
        val artistImmersiveServices = immersiveServices.copy(
            library = object : DesktopLibraryStore by baseLibrary {
                override suspend fun loadContext(uri: Uri): DesktopContextPage =
                    if (uri == "spotify:artist:1") {
                        DesktopContextPage(
                            uri = uri,
                            kind = MediaKind.ARTIST,
                            title = "Kino Synth",
                            subtitle = "Artist",
                            description = "Synthwave and ambient studio recordings.",
                            imageUrl = DesktopUiTestArtwork.COVER_HUSKY,
                            headerImageUrl = DesktopUiTestArtwork.COVER_NORTHERN,
                            tracks = baseLibrary.likedTracks.value,
                            releases = baseLibrary.savedAlbums.value,
                            relatedArtists = baseLibrary.savedArtists.value,
                        )
                    } else {
                        baseLibrary.loadContext(uri)
                    }
            },
        )
        renderScreenPng(File(outDir, "08_artist_detail.png")) {
            val nav = DesktopNavigator(DesktopRoute.ContextDetail("spotify:artist:1", MediaKind.ARTIST, "Kino Synth"))
            ReveraDesktopRoot(
                services = artistImmersiveServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        val albumWithNowPlayingServices = classicServices.copy(
            library = object : DesktopLibraryStore by classicServices.library {
                override suspend fun loadContext(uri: Uri): DesktopContextPage =
                    when (uri) {
                        "spotify:album:al1" -> DesktopContextPage(
                            uri = uri,
                            kind = MediaKind.ALBUM,
                            title = "Northern Lights",
                            subtitle = "Kino Synth",
                            description = "2026-12-05T00:00:00Z · Revera Records",
                            imageUrl = DesktopUiTestArtwork.COVER_NORTHERN,
                            primaryArtistUri = "spotify:artist:1",
                            primaryArtistName = "Kino Synth",
                            primaryArtistAvatarUrl = DesktopUiTestArtwork.COVER_HUSKY,
                            releaseDate = "2026-12-05T00:00:00Z",
                            label = "Revera Records",
                            tracks = classicServices.library.likedTracks.value.map {
                                it.copy(primaryArtistUri = "spotify:artist:1", albumUri = "spotify:album:al1")
                            },
                        )
                        "spotify:artist:1" -> DesktopContextPage(
                            uri = uri,
                            kind = MediaKind.ARTIST,
                            title = "Kino Synth",
                            subtitle = "225.5K monthly listeners",
                            description = "Synthwave and ambient studio recordings crafted for late-night coding.",
                            imageUrl = DesktopUiTestArtwork.COVER_HUSKY,
                            headerImageUrl = DesktopUiTestArtwork.COVER_NORTHERN,
                            monthlyListeners = 225_551L,
                            followersCount = 48_200L,
                            tracks = classicServices.library.likedTracks.value,
                        )
                        else -> classicServices.library.loadContext(uri)
                    }
            },
        )
        renderScreenPng(File(outDir, "09_album_detail_now_playing.png")) {
            val nav = DesktopNavigator(DesktopRoute.ContextDetail("spotify:album:al1", MediaKind.ALBUM, "Northern Lights"))
            nav.openRightPanel(DesktopRightPanel.NOW_PLAYING)
            ReveraDesktopRoot(
                services = albumWithNowPlayingServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        val ruSettingsServices = createFakeDesktopServices(File(outDir, "sandbox-ru"), DesktopThemeMode.DARK)
        kotlinx.coroutines.runBlocking {
            ruSettingsServices.settings.update { it.copy(language = "ru") }
        }
        renderScreenPng(File(outDir, "10_settings_appearance_ru.png")) {
            val nav = DesktopNavigator(DesktopRoute.Settings)
            ReveraDesktopRoot(
                services = ruSettingsServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }
    }

    private fun renderScreenPng(target: File, content: @androidx.compose.runtime.Composable () -> Unit) {
        val scene = ImageComposeScene(
            width = 1280,
            height = 820,
            density = Density(1f),
            content = content,
        )
        try {
            // Render two frames so layout coordinates and recorded DesktopLayerBackdrop layers settle.
            scene.render(nanoTime = 0L)
            val image = scene.render(nanoTime = 1_000_000_000L)
            val data = image.encodeToData(EncodedImageFormat.PNG)
            assertTrue(data != null, "PNG encoding failed for ${target.name}")
            val bytes = data?.bytes ?: ByteArray(0)
            assertTrue(bytes.size > 4_096, "Rendered PNG looks unexpectedly tiny (${bytes.size} bytes) for ${target.name}")
            target.writeBytes(bytes)
        } finally {
            scene.close()
        }
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        val light = max(l1, l2)
        val dark = min(l1, l2)
        return (light + 0.05) / (dark + 0.05)
    }
}
