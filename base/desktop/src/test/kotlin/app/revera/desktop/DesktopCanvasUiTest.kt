/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import app.myspoti.api.Uri
import app.revera.desktop.canvas.DecodedCanvasFrames
import app.revera.desktop.canvas.DesktopCanvasSequenceCodec
import app.revera.desktop.canvas.EncodedCanvasFrame
import app.revera.desktop.contracts.DesktopCanvasService
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.contracts.DesktopTrackCanvas
import app.revera.desktop.createFakeDesktopServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopStringsLoader
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.shell.ReveraDesktopTheme
import app.revera.desktop.ui.shell.buildDesktopPalette
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DesktopCanvasUiTest {

    private fun encodeSolidJpeg(width: Int, height: Int, argb: Int): ByteArray {
        val surface = Surface.makeRasterN32Premul(width, height)
        try {
            val paint = Paint().apply { color = argb }
            try {
                surface.canvas.drawRect(Rect.makeWH(width.toFloat(), height.toFloat()), paint)
            } finally {
                paint.close()
            }
            val img = surface.makeImageSnapshot()
            try {
                val data = img.encodeToData(EncodedImageFormat.JPEG, 80)
                return data?.bytes ?: ByteArray(0)
            } finally {
                img.close()
            }
        } finally {
            surface.close()
        }
    }

    @Test
    fun decodeCanvasFrameAndHeroCardRenderInSkiko(@TempDir tempDir: File) {
        val frame0 = encodeSolidJpeg(72, 128, 0xFF3366CC.toInt())
        val frame1 = encodeSolidJpeg(72, 128, 0xFFCC3366.toInt())
        assertTrue(frame0.isNotEmpty())
        val decodedBmp = decodeCanvasFrame(frame0)
        assertNotNull(decodedBmp)
        assertEquals(72, decodedBmp?.width)
        assertEquals(128, decodedBmp?.height)

        val seqFile = File(tempDir, "ui_sample.rcvs")
        val index = DesktopCanvasSequenceCodec.writeAtomically(
            seqFile,
            DecodedCanvasFrames(
                width = 72,
                height = 128,
                durationMs = 100L,
                frames = listOf(
                    EncodedCanvasFrame(frame0, 50),
                    EncodedCanvasFrame(frame1, 50),
                ),
            ),
        )
        assertNotNull(index)
        val trackCanvas = DesktopTrackCanvas(
            trackUri = "spotify:track:uitest",
            videoUrl = "https://canvaz.scdn.co/test/ui.mp4",
            sequenceFile = seqFile,
            width = 72,
            height = 128,
            frameCount = 2,
            durationMs = 100L,
        )

        val palette = buildDesktopPalette(DesktopSettings())
        val strings = DesktopStringsLoader.resolve("en")
        val scene = ImageComposeScene(width = 360, height = 560, density = Density(1f)) {
            CompositionLocalProvider(
                LocalReveraPalette provides palette,
                LocalReveraStrings provides strings,
                LocalDesktopWindowVisible provides true,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    NowPlayingCanvasHeroCard(
                        canvas = trackCanvas,
                        coverBitmap = decodedBmp,
                        title = "Canvas Track",
                        isPlaying = true,
                        onOpenFullscreen = {},
                        onSwitchToCover = {},
                        fullBleed = true,
                    ) {
                        Text("Canvas Track", color = Color.White)
                    }
                }
            }
        }
        try {
            val rendered = scene.render(nanoTime = 1_000_000L)
            assertEquals(360, rendered.width)
            assertEquals(560, rendered.height)
            rendered.close()
        } finally {
            scene.close()
        }
    }

    @Test
    fun redesignedNowPlayingPanelRendersCoverAndCanvasAcrossThemes(@TempDir tempDir: File) {
        val sampleLines = listOf(
            DesktopLyricLine(startMs = 0L, text = "First line"),
            DesktopLyricLine(startMs = 4_000L, text = "Second line"),
            DesktopLyricLine(startMs = 8_000L, text = "Third line"),
        )
        assertEquals(0, resolveActivePreviewLineIndex(sampleLines, 1_500L))
        assertEquals(1, resolveActivePreviewLineIndex(sampleLines, 5_000L))
        assertEquals(2, resolveActivePreviewLineIndex(sampleLines, 10_000L))

        val screenshotDir = System.getProperty("revera.screenshot.dir")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it).apply { mkdirs() } }

        val frame0 = encodeSolidJpeg(180, 320, 0xFF422854.toInt())
        val seqFile = File(tempDir, "panel_canvas.rcvs")
        DesktopCanvasSequenceCodec.writeAtomically(
            seqFile,
            DecodedCanvasFrames(
                width = 180,
                height = 320,
                durationMs = 100L,
                frames = listOf(EncodedCanvasFrame(frame0, 50), EncodedCanvasFrame(frame0, 50)),
            ),
        )

        for (mode in listOf(DesktopThemeMode.DARK, DesktopThemeMode.IMMERSIVE)) {
            val baseServices = createFakeDesktopServices(File(tempDir, mode.name.lowercase()), themeMode = mode)
            val currentUri = baseServices.playback.playback.value.currentTrack?.uri.orEmpty()
            val canvasTrack = DesktopTrackCanvas(
                trackUri = currentUri,
                videoUrl = "https://canvaz.scdn.co/test/panel.mp4",
                sequenceFile = seqFile,
                width = 180,
                height = 320,
                frameCount = 2,
                durationMs = 100L,
            )
            val canvasServices = baseServices.copy(
                canvas = object : DesktopCanvasService {
                    override fun peekReady(trackUri: Uri): DesktopTrackCanvas? =
                        if (trackUri == currentUri) canvasTrack else null

                    override suspend fun resolveCanvas(trackUri: Uri): DesktopTrackCanvas? =
                        peekReady(trackUri)
                },
            )
            val variants = listOf("cover" to baseServices, "canvas" to canvasServices)
            for ((variant, svc) in variants) {
                val nav = DesktopNavigator()
                val settings = svc.settings.current()
                val panelBgModifier = if (mode == DesktopThemeMode.IMMERSIVE) {
                    Modifier.background(
                        Brush.verticalGradient(
                            0.0f to Color(0xFF1F1629),
                            0.45f to Color(0xFF131926),
                            1.0f to Color(0xFF0E1016),
                        ),
                    )
                } else {
                    Modifier.background(Color(0xFF121212))
                }
                val scene = ImageComposeScene(width = 360, height = 1380, density = Density(1f)) {
                    ReveraDesktopTheme(settings = settings) {
                        CompositionLocalProvider(LocalDesktopWindowVisible provides true) {
                            Box(modifier = Modifier.fillMaxSize().then(panelBgModifier)) {
                                DesktopNowPlayingPanel(services = svc, navigator = nav, modifier = Modifier.fillMaxSize())
                            }
                        }
                    }
                }
                try {
                    val img = scene.render(nanoTime = 50_000_000L)
                    assertEquals(360, img.width)
                    assertEquals(1380, img.height)
                    if (screenshotDir != null) {
                        val png = img.encodeToData(EncodedImageFormat.PNG)?.bytes
                        if (png != null) {
                            File(screenshotDir, "now_playing_${mode.name.lowercase()}_$variant.png").writeBytes(png)
                        }
                    }
                    img.close()
                } finally {
                    scene.close()
                }
            }
        }
    }
}
