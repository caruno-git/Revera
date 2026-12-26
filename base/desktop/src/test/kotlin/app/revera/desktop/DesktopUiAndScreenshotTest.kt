/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.myspoti.api.PlaylistAccess
import app.myspoti.api.Uri
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopFontChoice
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.shell.CuratedWelcomeCoverUrls
import app.revera.desktop.ui.shell.ReveraDesktopTheme
import app.revera.desktop.ui.shell.buildDesktopPalette
import kotlinx.coroutines.flow.MutableStateFlow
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

        // 11. Classic Spotify mode with collapsed sidebar rail.
        val classicCollapsedServices = createFakeDesktopServices(File(outDir, "sandbox-classic-collapsed"), DesktopThemeMode.DARK)
        kotlinx.coroutines.runBlocking {
            classicCollapsedServices.settings.update { it.copy(sidebarCollapsed = true) }
        }
        renderScreenPng(File(outDir, "11_home_classic_collapsed.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            ReveraDesktopRoot(
                services = classicCollapsedServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        // 12. Fullscreen player on solid bright-red (#E50000) cover with B&W center photo.
        val basePlayback = immersiveServices.playback
        val redTrack = basePlayback.playback.value.currentTrack?.copy(
            id = "red-1",
            title = "Crimson Static",
            artist = "Monochrome Signal",
            album = "Acidic Cover Stress Test",
            coverUrl = DesktopUiTestArtwork.COVER_SOLID_RED,
        )
        val redPlaybackFlow = MutableStateFlow(basePlayback.playback.value.copy(currentTrack = redTrack))
        val redCoverServices = immersiveServices.copy(
            playback = object : DesktopPlaybackController by basePlayback {
                override val playback = redPlaybackFlow
            },
        )
        renderScreenPng(File(outDir, "12_fullscreen_solid_red_cover.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            nav.setImmersiveFullscreen(true)
            ReveraDesktopRoot(
                services = redCoverServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        // 13. Welcome screen with real cover wall tiles and default-browser sign-in (signed-out first run).
        val baseWelcomeServices = createFakeDesktopServices(File(outDir, "sandbox-welcome"), DesktopThemeMode.DARK)
        val seededCovers = listOf(
            DesktopUiTestArtwork.COVER_NORTHERN,
            DesktopUiTestArtwork.COVER_ANALOG,
            DesktopUiTestArtwork.COVER_NIGHT_BUS,
            DesktopUiTestArtwork.COVER_NIGHT_CODING,
            DesktopUiTestArtwork.COVER_DAILY_1,
            DesktopUiTestArtwork.COVER_RELEASE,
            DesktopUiTestArtwork.COVER_DISCOVER,
            DesktopUiTestArtwork.COVER_ON_REPEAT,
            DesktopUiTestArtwork.COVER_HUSKY,
        )
        CuratedWelcomeCoverUrls.forEachIndexed { idx, url ->
            val fallbackArt = DesktopArtworkLoader.peekCached(seededCovers[idx % seededCovers.size], null)
            if (fallbackArt != null) DesktopArtworkLoader.seedArtworkCache(url, fallbackArt)
        }
        val signedOutAuth = object : DesktopAuthSession by baseWelcomeServices.auth {
            override val state = MutableStateFlow<DesktopAuthState>(DesktopAuthState.SignedOut)
        }
        val welcomeServices = baseWelcomeServices.copy(auth = signedOutAuth)
        kotlinx.coroutines.runBlocking {
            welcomeServices.settings.update { it.copy(language = "ru", onboardingCompleted = false) }
        }
        renderScreenPng(File(outDir, "13_welcome_artwork_mosaic.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            ReveraDesktopRoot(
                services = welcomeServices,
                navigator = nav,
                showWelcome = true,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        // 15. Cold-start animated loading / connecting screen (eliminates empty Home + "Signing in...").
        val baseStartupServices = createFakeDesktopServices(File(outDir, "sandbox-startup"), DesktopThemeMode.IMMERSIVE)
        val launchingAuth = object : DesktopAuthSession by baseStartupServices.auth {
            override val state = MutableStateFlow<DesktopAuthState>(
                DesktopAuthState.LaunchingBrowser(
                    mode = app.revera.desktop.contracts.DesktopAccountMode.SPOTIFY,
                    browserName = "Google Chrome",
                    message = "Connecting to Spotify",
                ),
            )
        }
        val emptyLibrary = object : DesktopLibraryStore by baseStartupServices.library {
            override val homeFeed = MutableStateFlow(app.revera.desktop.contracts.DesktopHomeFeedSnapshot(loading = true))
        }
        val startupServices = baseStartupServices.copy(auth = launchingAuth, library = emptyLibrary)
        kotlinx.coroutines.runBlocking {
            startupServices.settings.update { it.copy(language = "ru", onboardingCompleted = true) }
        }
        renderScreenPng(File(outDir, "15_startup_loading_screen.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            ReveraDesktopRoot(
                services = startupServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        // 16. Editable Spotify playlist detail (RU) with Date Added column, Public badge, Share, and Lock controls.
        val playlistBase = createFakeDesktopServices(File(outDir, "sandbox-playlist-ru"), DesktopThemeMode.DARK)
        kotlinx.coroutines.runBlocking {
            playlistBase.settings.update { it.copy(language = "ru") }
        }
        val sampleDates = listOf("2026-12-26T10:00:00Z", "2026-12-25T15:30:00Z", "2026-12-22T09:00:00Z", "2026-11-12T18:00:00Z")
        val datedTracks = playlistBase.library.likedTracks.value.mapIndexed { idx, track ->
            track.copy(addedAt = sampleDates[idx % sampleDates.size])
        }
        val playlistDetailServices = playlistBase.copy(
            library = object : DesktopLibraryStore by playlistBase.library {
                override suspend fun loadContext(uri: Uri): DesktopContextPage =
                    if (uri == "spotify:playlist:pl-night") {
                        DesktopContextPage(
                            uri = uri,
                            kind = MediaKind.PLAYLIST,
                            title = "Night Coding",
                            subtitle = "Kino Synth",
                            description = "Late-night synthwave and ambient focus mix.",
                            imageUrl = DesktopUiTestArtwork.COVER_NIGHT_CODING,
                            tracks = datedTracks,
                            trackUids = datedTracks.mapIndexed { idx, _ -> "uid-$idx" },
                            editable = true,
                            saved = true,
                            playlistAccess = PlaylistAccess.PUBLIC,
                            playlistPublished = true,
                        )
                    } else {
                        playlistBase.library.loadContext(uri)
                    }
            },
        )
        renderScreenPng(File(outDir, "16_playlist_detail_ru.png")) {
            val nav = DesktopNavigator(DesktopRoute.ContextDetail("spotify:playlist:pl-night", MediaKind.PLAYLIST, "Night Coding"))
            ReveraDesktopRoot(
                services = playlistDetailServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        // 18. Immersive playlist detail with short title and Now Playing side panel open.
        val immersivePlaylistServices = immersiveServices.copy(
            library = object : DesktopLibraryStore by immersiveServices.library {
                override suspend fun loadContext(uri: Uri): DesktopContextPage =
                    if (uri == "spotify:playlist:pl-peak") {
                        DesktopContextPage(
                            uri = uri,
                            kind = MediaKind.PLAYLIST,
                            title = "peak",
                            subtitle = "Komarov",
                            imageUrl = DesktopUiTestArtwork.COVER_NIGHT_CODING,
                            tracks = datedTracks,
                            trackUids = datedTracks.mapIndexed { idx, _ -> "uid-$idx" },
                            editable = true,
                            saved = true,
                            playlistAccess = PlaylistAccess.PUBLIC,
                            playlistPublished = true,
                        )
                    } else {
                        immersiveServices.library.loadContext(uri)
                    }
            },
        )
        renderScreenPng(File(outDir, "18_playlist_detail_immersive.png")) {
            val nav = DesktopNavigator(DesktopRoute.ContextDetail("spotify:playlist:pl-peak", MediaKind.PLAYLIST, "peak"))
            nav.openRightPanel(DesktopRightPanel.NOW_PLAYING)
            ReveraDesktopRoot(
                services = immersivePlaylistServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        // 17. Own Spotify user profile page (RU) with circular avatar, Top Tracks, Top Artists, Public Playlists, Share.
        val profileServices = playlistBase.copy(
            library = object : DesktopLibraryStore by playlistBase.library {
                override suspend fun loadContext(uri: Uri): DesktopContextPage =
                    if (uri == "spotify:user:komarov") {
                        DesktopContextPage(
                            uri = uri,
                            kind = MediaKind.USER,
                            title = "Komarov",
                            subtitle = "@komarov \u00B7 14 following",
                            imageUrl = DesktopUiTestArtwork.COVER_HUSKY,
                            tracks = playlistBase.library.likedTracks.value,
                            relatedArtists = playlistBase.library.savedArtists.value,
                            relatedItems = playlistBase.library.savedAlbums.value,
                            followersCount = 28L,
                            editable = true,
                        )
                    } else {
                        playlistBase.library.loadContext(uri)
                    }
            },
        )
        renderScreenPng(File(outDir, "17_user_profile_ru.png")) {
            val nav = DesktopNavigator(DesktopRoute.ContextDetail("spotify:user:komarov", MediaKind.USER, "Komarov"))
            ReveraDesktopRoot(
                services = profileServices,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        // 14. Typography comparison across MANROPE, INTER, and SYSTEM (English + Cyrillic).
        val cyrillicHeading = "\u041C\u043E\u044F \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0430 \u2022 \u041B\u044E\u0431\u0438\u043C\u044B\u0435 \u0442\u0440\u0435\u043A\u0438"
        renderScreenPng(File(outDir, "14_fonts_comparison.png")) {
            Column(
                modifier = Modifier.fillMaxSize().background(Color(0xFF0A0A0D)).padding(40.dp),
                verticalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                for (choice in DesktopFontChoice.entries) {
                    ReveraDesktopTheme(settings = DesktopSettings(fontChoice = choice)) {
                        Column(
                            modifier = Modifier.background(Color(0xFF14141B)).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(choice.name, color = Color(0xFF1ED760), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text("Revera Desktop Typography 0123456789", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                            Text(cyrillicHeading, color = Color(0xFFD6D6E0), fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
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
