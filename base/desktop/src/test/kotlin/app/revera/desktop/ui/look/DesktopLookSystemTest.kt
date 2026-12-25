/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopLookSystemTest {

    @Test
    fun allReveraIconsParseWithValidGeometry() {
        val allIcons: List<Pair<String, ImageVector>> = listOf(
            "ReveraLogo" to DesktopReveraIcons.ReveraLogo,
            "Home" to DesktopReveraIcons.Home,
            "Search" to DesktopReveraIcons.Search,
            "Library" to DesktopReveraIcons.Library,
            "Friends" to DesktopReveraIcons.Friends,
            "Play" to DesktopReveraIcons.Play,
            "Pause" to DesktopReveraIcons.Pause,
            "Next" to DesktopReveraIcons.Next,
            "Previous" to DesktopReveraIcons.Previous,
            "Shuffle" to DesktopReveraIcons.Shuffle,
            "Repeat" to DesktopReveraIcons.Repeat,
            "Favorite" to DesktopReveraIcons.Favorite,
            "FavoriteFilled" to DesktopReveraIcons.FavoriteFilled,
            "Devices" to DesktopReveraIcons.Devices,
            "Lossless" to DesktopReveraIcons.Lossless,
            "Share" to DesktopReveraIcons.Share,
            "TranslateLyrics" to DesktopReveraIcons.TranslateLyrics,
            "Radio" to DesktopReveraIcons.Radio,
            "Downloads" to DesktopReveraIcons.Downloads,
            "Albums" to DesktopReveraIcons.Albums,
            "Artists" to DesktopReveraIcons.Artists,
            "Playlists" to DesktopReveraIcons.Playlists,
            "Podcasts" to DesktopReveraIcons.Podcasts,
            "LocalFiles" to DesktopReveraIcons.LocalFiles,
        )

        assertEquals(24, allIcons.size)
        for ((name, icon) in allIcons) {
            assertTrue(icon.viewportWidth > 0f, "$name viewportWidth must be positive")
            assertTrue(icon.viewportHeight > 0f, "$name viewportHeight must be positive")
            assertTrue(icon.root.size > 0, "$name must contain parsed vector nodes")
        }
        assertEquals(56f, DesktopReveraIcons.ReveraLogo.viewportWidth)
        assertEquals(56f, DesktopReveraIcons.ReveraLogo.viewportHeight)
        assertEquals(100f, DesktopReveraIcons.Lossless.viewportWidth)
        assertEquals(53.36f, DesktopReveraIcons.Lossless.viewportHeight)
    }

    @Test
    fun brandCoversLiquidGlassAndMotionRenderViaSkiko() {
        val sampleBitmap = ImageBitmap(width = 32, height = 32)
        val tabs = listOf("Lyrics", "Queue", "DSP", "Credits")

        renderAndVerifyPng {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopReveraBrandLogo(
                        accent = Color(0xFF1DB954),
                        modifier = Modifier.size(36.dp),
                    )
                    DesktopDownloadsCover(size = 44.dp)
                    DesktopLocalFilesCover(size = 44.dp)
                    DesktopLiveRadioCover(size = 44.dp)
                }

                Box(
                    modifier = Modifier
                        .reveraLiquidGlass(
                            shape = RoundedCornerShape(16.dp),
                            elevated = true,
                            hovered = true,
                        )
                        .padding(12.dp),
                ) {
                    Text("Liquid Glass Panel", color = Color.White)
                }

                Box(
                    modifier = Modifier
                        .reveraLiquidGlass(
                            shape = RoundedCornerShape(12.dp),
                            liteGpuMode = true,
                        )
                        .padding(10.dp),
                ) {
                    Text("Lite Glass Panel", color = Color.White)
                }

                DesktopGlassTabRow(
                    items = tabs,
                    selected = "Queue",
                    labelOf = { it },
                    onSelect = {},
                )

                DesktopGlassTabRow(
                    items = emptyList(),
                    selected = "",
                    labelOf = { it },
                    onSelect = {},
                )

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier
                            .reveraPressable(onClick = {})
                            .reveraHoverLift(hovered = true),
                    ) {
                        ReveraGlyphSwap(targetState = true) { playing ->
                            Icon(
                                imageVector = if (playing) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }

                    ReveraNowPlayingBars(
                        playing = true,
                        color = Color(0xFF1DB954),
                        modifier = Modifier.size(18.dp),
                    )

                    ReveraNowPlayingBars(
                        playing = false,
                        color = Color(0xFF1DB954),
                        modifier = Modifier.size(18.dp),
                    )

                    ReveraAnimatedArtwork(
                        bitmap = sampleBitmap,
                        artworkKey = "track-1",
                        isPlaying = false,
                        contentDescription = "Sample artwork",
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.size(48.dp),
                        pauseShrink = true,
                    ) {
                        DesktopLocalFilesCover(size = 48.dp)
                    }

                    ReveraAnimatedArtwork(
                        bitmap = null,
                        artworkKey = "track-2",
                        isPlaying = true,
                        contentDescription = "Fallback artwork",
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.size(48.dp),
                        liteGpuMode = true,
                    ) {
                        DesktopDownloadsCover(size = 48.dp)
                    }
                }

                ReveraPageTransition(targetState = "Home") { page ->
                    Text(page, color = Color.White)
                }
            }
        }
    }

    @Test
    fun skslLiquidGlassShadersCompileAndRefractBackdrop() {
        assertTrue(
            DesktopLiquidGlassShaders.isRefractionShaderAvailable(),
            "RefractionWithDispersion SkSL shader must compile on Skiko",
        )
        assertTrue(
            DesktopLiquidGlassShaders.isHighlightShaderAvailable(),
            "DefaultHighlight SkSL shader must compile on Skiko",
        )

        val scene = ImageComposeScene(
            width = 640,
            height = 480,
            density = Density(1f),
        ) {
            val backdrop = rememberDesktopLayerBackdrop()
            val stripes = listOf(
                Color(0xFF06B6D4),
                Color(0xFFFF4F7B),
                Color(0xFFF59E0B),
                Color(0xFF10B981),
            )
            Box(modifier = Modifier.fillMaxSize()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .desktopBackdropSource(backdrop = backdrop, clearColor = Color.Black),
                ) {
                    val stripeW = size.width / stripes.size
                    stripes.forEachIndexed { index, color ->
                        drawRect(
                            color = color,
                            topLeft = Offset(index * stripeW, 0f),
                            size = Size(stripeW, size.height),
                        )
                    }
                }
                CompositionLocalProvider(LocalDesktopBackdrop provides backdrop) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 24.dp, vertical = 18.dp)
                            .fillMaxWidth()
                            .height(48.dp)
                            .reveraLiquidGlass(
                                shape = RoundedCornerShape(999.dp),
                                elevated = true,
                                refraction = true,
                                rim = true,
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 24.dp, vertical = 22.dp)
                            .fillMaxWidth()
                            .height(82.dp)
                            .reveraLiquidGlass(
                                shape = RoundedCornerShape(26.dp),
                                elevated = true,
                                refraction = true,
                                rim = true,
                            ),
                    )
                }
            }
        }
        try {
            scene.render(nanoTime = 0L)
            val image = scene.render(nanoTime = 500_000_000L)
            val data = image.encodeToData(EncodedImageFormat.PNG)
            assertTrue(data != null && data.bytes.size > 1_024, "Expected non-empty glass PNG")

            val pixels = image.toComposeImageBitmap().toPixelMap()
            val cyanSample = pixels[90, 418]
            val roseSample = pixels[240, 418]
            val amberSample = pixels[400, 418]
            // Samples across the bottom capsule must retain distinct hue energy from the underlying stripes.
            assertTrue(
                cyanSample.blue > cyanSample.red + 0.08f,
                "Expected cyan stripe chroma transmitted through left glass edge (got $cyanSample)",
            )
            assertTrue(
                roseSample.red > roseSample.green + 0.08f,
                "Expected rose stripe chroma transmitted through center-left glass (got $roseSample)",
            )
            assertTrue(
                amberSample.red > amberSample.blue + 0.08f,
                "Expected amber stripe chroma transmitted through center-right glass (got $amberSample)",
            )
        } finally {
            scene.close()
        }
    }

    private fun renderAndVerifyPng(content: @Composable () -> Unit) {
        val scene = ImageComposeScene(
            width = 640,
            height = 480,
            density = Density(1f),
            content = content,
        )
        try {
            scene.render(nanoTime = 0L)
            val image = scene.render(nanoTime = 500_000_000L)
            val data = image.encodeToData(EncodedImageFormat.PNG)
            assertTrue(data != null, "Expected Skiko PNG output")
            val size = data?.bytes?.size ?: 0
            assertTrue(size > 512, "Expected non-empty PNG output (got $size bytes)")
        } finally {
            scene.close()
        }
    }
}
