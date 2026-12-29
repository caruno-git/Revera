/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopFontChoice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.shell.DesktopThemeFonts
import app.revera.desktop.ui.shell.ReveraDesktopTheme
import app.revera.desktop.ui.shell.resolveDesktopFontFamily
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopIconsAndFontsTest {

    @Test
    fun allCustomSvgIconsParseWithValidGeometryAndReuseCache() {
        val allIcons: List<Pair<String, ImageVector>> = listOf(
            "ReveraLogo" to DesktopReveraIcons.ReveraLogo,
            "Home" to DesktopReveraIcons.Home,
            "HomeFilled" to DesktopReveraIcons.HomeFilled,
            "Search" to DesktopReveraIcons.Search,
            "SearchFilled" to DesktopReveraIcons.SearchFilled,
            "Library" to DesktopReveraIcons.Library,
            "LibraryFilled" to DesktopReveraIcons.LibraryFilled,
            "Recents" to DesktopReveraIcons.Recents,
            "Downloads" to DesktopReveraIcons.Downloads,
            "LocalFiles" to DesktopReveraIcons.LocalFiles,
            "Radio" to DesktopReveraIcons.Radio,
            "WhatsNew" to DesktopReveraIcons.WhatsNew,
            "Recap" to DesktopReveraIcons.Recap,
            "Friends" to DesktopReveraIcons.Friends,
            "Playlists" to DesktopReveraIcons.Playlists,
            "Albums" to DesktopReveraIcons.Albums,
            "Artists" to DesktopReveraIcons.Artists,
            "Podcasts" to DesktopReveraIcons.Podcasts,
            "Play" to DesktopReveraIcons.Play,
            "Pause" to DesktopReveraIcons.Pause,
            "Next" to DesktopReveraIcons.Next,
            "Previous" to DesktopReveraIcons.Previous,
            "Shuffle" to DesktopReveraIcons.Shuffle,
            "Repeat" to DesktopReveraIcons.Repeat,
            "RepeatOne" to DesktopReveraIcons.RepeatOne,
            "Favorite" to DesktopReveraIcons.Favorite,
            "FavoriteFilled" to DesktopReveraIcons.FavoriteFilled,
            "VolumeMute" to DesktopReveraIcons.VolumeMute,
            "VolumeLow" to DesktopReveraIcons.VolumeLow,
            "VolumeHigh" to DesktopReveraIcons.VolumeHigh,
            "Lyrics" to DesktopReveraIcons.Lyrics,
            "Queue" to DesktopReveraIcons.Queue,
            "Dsp" to DesktopReveraIcons.Dsp,
            "Devices" to DesktopReveraIcons.Devices,
            "NowPlaying" to DesktopReveraIcons.NowPlaying,
            "FullscreenEnter" to DesktopReveraIcons.FullscreenEnter,
            "FullscreenExit" to DesktopReveraIcons.FullscreenExit,
            "Lossless" to DesktopReveraIcons.Lossless,
            "TranslateLyrics" to DesktopReveraIcons.TranslateLyrics,
            "SleepTimer" to DesktopReveraIcons.SleepTimer,
            "AbLoop" to DesktopReveraIcons.AbLoop,
            "Info" to DesktopReveraIcons.Info,
            "SidebarExpand" to DesktopReveraIcons.SidebarExpand,
            "SidebarCollapse" to DesktopReveraIcons.SidebarCollapse,
            "Settings" to DesktopReveraIcons.Settings,
            "Add" to DesktopReveraIcons.Add,
            "AddToPlaylist" to DesktopReveraIcons.AddToPlaylist,
            "Back" to DesktopReveraIcons.Back,
            "Forward" to DesktopReveraIcons.Forward,
            "More" to DesktopReveraIcons.More,
            "External" to DesktopReveraIcons.External,
            "Close" to DesktopReveraIcons.Close,
            "Refresh" to DesktopReveraIcons.Refresh,
            "Pin" to DesktopReveraIcons.Pin,
            "Share" to DesktopReveraIcons.Share,
            "QrCode" to DesktopReveraIcons.QrCode,
            "Browser" to DesktopReveraIcons.Browser,
            "Update" to DesktopReveraIcons.Update,
        )

        assertEquals(58, allIcons.size)
        for ((name, icon) in allIcons) {
            assertTrue(icon.viewportWidth > 0f, "$name viewportWidth must be positive")
            assertTrue(icon.viewportHeight > 0f, "$name viewportHeight must be positive")
            assertTrue(icon.root.size > 0, "$name must contain parsed vector nodes")
        }
        assertEquals(56f, DesktopReveraIcons.ReveraLogo.viewportWidth)
        assertEquals(56f, DesktopReveraIcons.ReveraLogo.viewportHeight)
        assertEquals(100f, DesktopReveraIcons.Lossless.viewportWidth)
        assertEquals(53.36f, DesktopReveraIcons.Lossless.viewportHeight)

        val cachedHome = DesktopSvgIconLoader.load("icons/home.svg", "Home")
        assertSame(DesktopReveraIcons.Home, cachedHome, "SVG loader must reuse cached ImageVector instance")
        assertTrue(DesktopSvgIconLoader.cachedCount() >= allIcons.size)
    }

    @Test
    fun allFontChoicesBundleStaticWeightsAndRenderDistinctBitmaps() {
        val bundledFonts = listOf(
            "fonts/Manrope-Regular.ttf",
            "fonts/Manrope-Medium.ttf",
            "fonts/Manrope-SemiBold.ttf",
            "fonts/Manrope-Bold.ttf",
            "fonts/Inter-Regular.ttf",
            "fonts/Inter-Medium.ttf",
            "fonts/Inter-SemiBold.ttf",
            "fonts/Inter-Bold.ttf",
        )
        bundledFonts.forEach { path ->
            assertTrue(DesktopThemeFonts.hasResource(path), "Missing bundled font resource: $path")
        }

        val manrope = resolveDesktopFontFamily(DesktopFontChoice.MANROPE)
        val inter = resolveDesktopFontFamily(DesktopFontChoice.INTER)
        val system = resolveDesktopFontFamily(DesktopFontChoice.SYSTEM)

        assertNotEquals(manrope, inter, "MANROPE and INTER must resolve to distinct FontFamily instances")
        assertNotEquals(manrope, system, "MANROPE and SYSTEM must resolve to distinct FontFamily instances")
        assertNotEquals(inter, system, "INTER and SYSTEM must resolve to distinct FontFamily instances")

        val renderedPngs = DesktopFontChoice.entries.associateWith { choice -> renderFontSamplePng(choice) }
        renderedPngs.forEach { (choice, bytes) ->
            assertTrue(bytes.size > 1_024, "Expected rendered PNG for $choice")
        }
        assertFalse(
            renderedPngs.getValue(DesktopFontChoice.MANROPE).contentEquals(renderedPngs.getValue(DesktopFontChoice.INTER)),
            "MANROPE and INTER renders must produce visually distinct glyphs",
        )
    }

    @Test
    fun normalizeMeshPalettePreventsAcidicSolidRedAndPureWhiteFloods() {
        val solidRed = List(4) { Color(0xFFE50000) }
        val normalizedRed = normalizeMeshPalette(solidRed)
        assertEquals(4, normalizedRed.size)
        assertTrue(normalizedRed.distinct().size >= 3, "Solid red cover must synthesize multi-stop depth")
        normalizedRed.forEach { stop ->
            assertTrue(stop.luminance() < 0.16f, "Normalized red stop must guarantee WCAG AA contrast for white text, got ${stop.luminance()}")
            val maxC = maxOf(stop.red, stop.green, stop.blue)
            val minC = minOf(stop.red, stop.green, stop.blue)
            val l = (maxC + minC) * 0.5f
            val sat = if (maxC == minC) 0f else (maxC - minC) / (1f - kotlin.math.abs(2f * l - 1f))
            assertTrue(sat <= 0.65f, "Normalized saturation must be clamped, got $sat")
        }

        val pureWhite = List(4) { Color.White }
        val normalizedWhite = normalizeMeshPalette(pureWhite)
        assertEquals(4, normalizedWhite.size)
        assertTrue(normalizedWhite.distinct().size >= 3, "Pure white cover must map to deep atmospheric stops")
        normalizedWhite.forEach { stop ->
            assertTrue(stop.luminance() < 0.10f, "White cover mesh stop must stay dark for white foreground text, got ${stop.luminance()}")
        }
    }

    private fun renderFontSamplePng(choice: DesktopFontChoice): ByteArray {
        val cyrillicSample = "\u041C\u043E\u044F \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0430 \u2022 \u041B\u044E\u0431\u0438\u043C\u044B\u0435 \u0442\u0440\u0435\u043A\u0438"
        val scene = ImageComposeScene(
            width = 560,
            height = 180,
            density = Density(1f),
        ) {
            ReveraDesktopTheme(settings = DesktopSettings(fontChoice = choice)) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF121212))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Revera Desktop Typography 0123456789",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = cyrillicSample,
                        color = Color(0xFFD4D4DC),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        return try {
            scene.render(nanoTime = 0L)
            val image = scene.render(nanoTime = 16_000_000L)
            val encoded = image.encodeToData(EncodedImageFormat.PNG)
            encoded?.bytes ?: ByteArray(0)
        } finally {
            scene.close()
        }
    }
}
