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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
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

    @Test
    fun liquidGlassShaderCachesReuseInstancesAndBoundEviction() {
        DesktopLiquidGlassShaders.clearCaches()
        val initialGlass = DesktopLiquidGlassShaders.glassFilterCacheStats()
        val initialHighlight = DesktopLiquidGlassShaders.highlightShaderCacheStats()
        assertEquals(0, initialGlass.size)
        assertEquals(0L, initialGlass.hits)
        assertEquals(0, initialHighlight.size)
        assertEquals(0L, initialHighlight.hits)

        val scratchBitmap = ImageBitmap(width = 16, height = 16)
        val scratchCanvas = ComposeCanvas(scratchBitmap)
        val capsuleShape = RoundedCornerShape(24.dp)

        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = scratchCanvas,
            size = Size(16f, 16f),
        ) {
            val firstFilter = DesktopLiquidGlassShaders.buildGlassImageFilter(
                scope = this,
                shape = capsuleShape,
                scaledSize = Size(320f, 40f),
                blurSigma = 4.2f,
                depth = 0.20f,
                minDp = 80f,
                scaleFactor = DESKTOP_GLASS_SCALE,
                refraction = true,
            )
            val secondFilter = DesktopLiquidGlassShaders.buildGlassImageFilter(
                scope = this,
                shape = capsuleShape,
                scaledSize = Size(320f, 40f),
                blurSigma = 4.2f,
                depth = 0.20f,
                minDp = 80f,
                scaleFactor = DESKTOP_GLASS_SCALE,
                refraction = true,
            )
            assertNotNull(firstFilter)
            assertSame(firstFilter, secondFilter, "Identical glass filter parameters must hit LRU cache")

            val fallbackFirst = DesktopLiquidGlassShaders.buildGlassImageFilter(
                scope = this,
                shape = capsuleShape,
                scaledSize = Size(320f, 40f),
                blurSigma = 4.2f,
                depth = 0.20f,
                minDp = 80f,
                scaleFactor = DESKTOP_GLASS_SCALE,
                refraction = false,
            )
            val fallbackSecond = DesktopLiquidGlassShaders.buildGlassImageFilter(
                scope = this,
                shape = capsuleShape,
                scaledSize = Size(480f, 60f),
                blurSigma = 4.2f,
                depth = 0.20f,
                minDp = 80f,
                scaleFactor = DESKTOP_GLASS_SCALE,
                refraction = false,
            )
            assertNotNull(fallbackFirst)
            assertSame(fallbackFirst, fallbackSecond, "Non-refraction fallback filters sharing blurSigma must reuse cached instance")

            val glassAfterHits = DesktopLiquidGlassShaders.glassFilterCacheStats()
            assertEquals(2, glassAfterHits.size)
            assertEquals(2L, glassAfterHits.hits)
            assertEquals(2L, glassAfterHits.misses)
            assertEquals(0L, glassAfterHits.evictions)

            val firstHighlight = DesktopLiquidGlassShaders.buildHighlightShader(
                scope = this,
                shape = capsuleShape,
                surfaceSize = Size(640f, 80f),
            )
            val secondHighlight = DesktopLiquidGlassShaders.buildHighlightShader(
                scope = this,
                shape = capsuleShape,
                surfaceSize = Size(640f, 80f),
            )
            assertNotNull(firstHighlight)
            assertSame(firstHighlight, secondHighlight, "Identical highlight shader geometry must hit LRU cache")

            val highlightAfterHits = DesktopLiquidGlassShaders.highlightShaderCacheStats()
            assertEquals(1, highlightAfterHits.size)
            assertEquals(1L, highlightAfterHits.hits)
            assertEquals(1L, highlightAfterHits.misses)

            val overflowCount = SHADER_CACHE_MAX_ENTRIES + 16
            var latestFilter = firstFilter
            var latestHighlight = firstHighlight
            for (step in 1..overflowCount) {
                val width = 120f + step * 6f
                latestFilter = DesktopLiquidGlassShaders.buildGlassImageFilter(
                    scope = this,
                    shape = capsuleShape,
                    scaledSize = Size(width, 44f),
                    blurSigma = 4.5f,
                    depth = 0.25f,
                    minDp = 88f,
                    scaleFactor = DESKTOP_GLASS_SCALE,
                    refraction = true,
                )
                latestHighlight = DesktopLiquidGlassShaders.buildHighlightShader(
                    scope = this,
                    shape = capsuleShape,
                    surfaceSize = Size(width * 2f, 88f),
                )
            }

            val evictedGlass = DesktopLiquidGlassShaders.glassFilterCacheStats()
            val evictedHighlight = DesktopLiquidGlassShaders.highlightShaderCacheStats()
            assertEquals(SHADER_CACHE_MAX_ENTRIES, evictedGlass.size, "Glass filter LRU cache must stay bounded")
            assertTrue(evictedGlass.evictions >= 16L, "Expected oldest glass filters to be evicted")
            assertEquals(SHADER_CACHE_MAX_ENTRIES, evictedHighlight.size, "Highlight shader LRU cache must stay bounded")
            assertTrue(evictedHighlight.evictions >= 16L, "Expected oldest highlight shaders to be evicted")

            val lastWidth = 120f + overflowCount * 6f
            val retainedFilter = DesktopLiquidGlassShaders.buildGlassImageFilter(
                scope = this,
                shape = capsuleShape,
                scaledSize = Size(lastWidth, 44f),
                blurSigma = 4.5f,
                depth = 0.25f,
                minDp = 88f,
                scaleFactor = DESKTOP_GLASS_SCALE,
                refraction = true,
            )
            val retainedHighlight = DesktopLiquidGlassShaders.buildHighlightShader(
                scope = this,
                shape = capsuleShape,
                surfaceSize = Size(lastWidth * 2f, 88f),
            )
            assertSame(latestFilter, retainedFilter, "Most recent glass filter must remain resident in LRU cache")
            assertSame(latestHighlight, retainedHighlight, "Most recent highlight shader must remain resident in LRU cache")
        }
    }

    @Test
    fun liquidGlassSkipsBackdropRecordOnForegroundChangesAndReleasesOnDetach() {
        val backdrop = DesktopLayerBackdrop()
        var attached by mutableStateOf(true)
        var backdropColor by mutableStateOf(Color(0xFF06B6D4))
        var foregroundTick by mutableIntStateOf(0)
        var glassHovered by mutableStateOf(false)

        val scene = ImageComposeScene(
            width = 320,
            height = 240,
            density = Density(1f),
        ) {
            if (attached) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .desktopBackdropSource(backdrop = backdrop, clearColor = Color.Black),
                    ) {
                        drawRect(color = backdropColor)
                    }
                    CompositionLocalProvider(LocalDesktopBackdrop provides backdrop) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(width = 220.dp, height = 84.dp)
                                .reveraLiquidGlass(
                                    shape = RoundedCornerShape(24.dp),
                                    hovered = glassHovered,
                                    elevated = false,
                                    refraction = true,
                                    rim = true,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(modifier = Modifier.size(20.dp)) {
                                val alpha = 0.25f + (foregroundTick % 5) * 0.12f
                                drawRect(color = Color.White.copy(alpha = alpha))
                            }
                        }
                    }
                }
            }
        }

        try {
            scene.render(nanoTime = 0L)
            val initialImage = scene.render(nanoTime = 16_000_000L)
            val initialPixel = initialImage.toComposeImageBitmap().toPixelMap()[80, 120]
            assertTrue(
                initialPixel.blue > initialPixel.red + 0.08f,
                "Expected cyan backdrop transmitted through glass (got $initialPixel)",
            )
            assertEquals(1, backdrop.activeSourceLayerCount)
            assertEquals(2, backdrop.activeGlassLayerCount)

            val recordsAfterInit = backdrop.glassBackdropRecordCount
            val sourceRecordsAfterInit = backdrop.sourceRecordCount
            val drawsAfterInit = backdrop.glassDrawCount
            assertTrue(recordsAfterInit >= 1, "Expected initial glass backdrop layer record")

            for (step in 1..5) {
                foregroundTick = step
                glassHovered = (step % 2 == 1)
                scene.render(nanoTime = (step + 1) * 16_000_000L)
            }
            assertTrue(
                backdrop.glassDrawCount > drawsAfterInit,
                "Expected foreground/tint changes to redraw glass surface",
            )
            assertEquals(
                sourceRecordsAfterInit,
                backdrop.sourceRecordCount,
                "Foreground changes inside glass must not re-record backdrop source",
            )
            assertEquals(
                recordsAfterInit,
                backdrop.glassBackdropRecordCount,
                "Foreground changes inside glass must skip redundant backdropLayer.record",
            )

            backdropColor = Color(0xFFFF4F7B)
            scene.render(nanoTime = 200_000_000L)
            val updatedImage = scene.render(nanoTime = 216_000_000L)
            assertTrue(
                backdrop.sourceRecordCount > sourceRecordsAfterInit,
                "Mutating backdrop source must re-record source layer",
            )
            assertTrue(
                backdrop.glassBackdropRecordCount > recordsAfterInit,
                "Mutating backdrop source must refresh glass backdrop layer",
            )
            val updatedPixel = updatedImage.toComposeImageBitmap().toPixelMap()[80, 120]
            assertTrue(
                updatedPixel.red > updatedPixel.green + 0.08f,
                "Expected updated rose backdrop transmitted through glass (got $updatedPixel)",
            )

            attached = false
            scene.render(nanoTime = 300_000_000L)
            assertEquals(0, backdrop.activeSourceLayerCount, "Source layer must be released on detach")
            assertEquals(0, backdrop.activeGlassLayerCount, "Glass layers must be released on detach")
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
