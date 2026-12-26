/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import app.revera.desktop.canvas.DecodedCanvasFrames
import app.revera.desktop.canvas.DesktopCanvasSequenceCodec
import app.revera.desktop.canvas.EncodedCanvasFrame
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackCanvas
import app.revera.desktop.ui.DesktopStringsLoader
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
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
}
