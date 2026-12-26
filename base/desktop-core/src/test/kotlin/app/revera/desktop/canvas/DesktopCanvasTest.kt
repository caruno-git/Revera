/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.canvas

import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DesktopCanvasTest {

    private class FakeSettingsStore(
        initial: DesktopSettings = DesktopSettings(),
    ) : DesktopSettingsStore {
        private val flow = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = flow
        override fun current(): DesktopSettings = flow.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
            val next = transform(flow.value)
            flow.value = next
            return next
        }
        override suspend fun reload(): DesktopSettings = flow.value
        override suspend fun reset(): DesktopSettings = DesktopSettings().also { flow.value = it }
    }

    private object SilentLogger : DesktopLogger {
        override val entries: StateFlow<List<DesktopLogEntry>> = MutableStateFlow(emptyList())
        override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) = Unit
        override suspend fun exportDiagnostics(destination: File): File = destination
    }

    @Test
    fun sequenceCodecRoundTripsAndReadsFrames(@TempDir tempDir: File) {
        val target = File(tempDir, "sample.rcvs")
        val f0 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        val f1 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 8, 7, 6, 0xFF.toByte(), 0xD9.toByte())
        val decoded = DecodedCanvasFrames(
            width = 270,
            height = 480,
            durationMs = 120L,
            frames = listOf(
                EncodedCanvasFrame(f0, delayMs = 45),
                EncodedCanvasFrame(f1, delayMs = 75),
            ),
        )

        val written = DesktopCanvasSequenceCodec.writeAtomically(target, decoded)
        assertNotNull(written)
        val parsed = DesktopCanvasSequenceCodec.readIndex(target)
        assertNotNull(parsed)
        val idx = parsed ?: return
        assertEquals(270, idx.width)
        assertEquals(480, idx.height)
        assertEquals(2, idx.frameCount)
        assertEquals(120L, idx.durationMs)
        assertEquals(45, idx.frameDelayMs(0))
        assertEquals(75, idx.frameDelayMs(1))
        assertEquals(45, idx.frameDelayMs(2))

        DesktopCanvasSequenceReader(idx).use { reader ->
            assertArrayEquals(f0, reader.readFrameBytes(0))
            assertArrayEquals(f1, reader.readFrameBytes(1))
            assertArrayEquals(f0, reader.readFrameBytes(2))
        }
    }

    @Test
    fun sequenceCodecRejectsCorruptFilesAndPrunesOldest(@TempDir tempDir: File) {
        val bad = File(tempDir, "bad.rcvs").apply { writeText("not-an-rcvs-file") }
        assertNull(DesktopCanvasSequenceCodec.readIndex(bad))
        bad.delete()

        val f1 = File(tempDir, "a.rcvs").apply { writeBytes(ByteArray(100)); setLastModified(1_000L) }
        val f2 = File(tempDir, "b.rcvs").apply { writeBytes(ByteArray(100)); setLastModified(2_000L) }
        val f3 = File(tempDir, "c.rcvs").apply { writeBytes(ByteArray(100)); setLastModified(3_000L) }
        DesktopCanvasSequenceCodec.pruneCacheDir(tempDir, maxBytes = 200L)

        assertFalse(f1.exists())
        assertTrue(f2.exists())
        assertTrue(f3.exists())
    }

    @Test
    fun mjpegSplitterAndDimensionParserHandleSyntheticStream() {
        val sof0 = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08,
            0x01, 0xE0.toByte(), // height = 480
            0x01, 0x0E,          // width = 270
            0x01, 0x01, 0x11, 0x00,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val combined = sof0 + byteArrayOf(0x00, 0x00) + sof0
        val frames = FfmpegCanvasDecoder.splitMjpegFrames(combined, maxFrames = 10)
        assertEquals(2, frames.size)
        assertEquals(270 to 480, FfmpegCanvasDecoder.parseJpegDimensions(frames.first()))
    }

    @Test
    fun canvasServiceCachesHitsMissesDiskReuseAndRespectsSettings(@TempDir tempDir: File) = runTest {
        val settings = FakeSettingsStore(DesktopSettings(showCanvasVideos = true, dataSaverEnabled = false))
        val urlCalls = AtomicInteger(0)
        val downloadCalls = AtomicInteger(0)
        val decodeCalls = AtomicInteger(0)
        var nowMs = 10_000L

        val fakeDecoder = object : CanvasMp4Decoder {
            override suspend fun decodeToFrames(
                mp4Bytes: ByteArray,
                maxDimensionPx: Int,
                targetFps: Int,
            ): DecodedCanvasFrames {
                decodeCalls.incrementAndGet()
                return DecodedCanvasFrames(
                    width = 270,
                    height = 480,
                    durationMs = 100L,
                    frames = listOf(
                        EncodedCanvasFrame(byteArrayOf(1, 2, 3, 4), 50),
                        EncodedCanvasFrame(byteArrayOf(5, 6, 7, 8), 50),
                    ),
                )
            }
        }

        val service = DesktopCanvasServiceImpl(
            cacheDir = tempDir,
            settingsStore = settings,
            canvasUrlFetcher = { uri ->
                urlCalls.incrementAndGet()
                if (uri == "spotify:track:hascanvas") {
                    DesktopCanvasServiceImpl.CanvasUrlLookup.Found("https://canvaz.scdn.co/test/clip.mp4")
                } else {
                    DesktopCanvasServiceImpl.CanvasUrlLookup.None
                }
            },
            mp4Downloader = {
                downloadCalls.incrementAndGet()
                byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
            },
            mp4Decoder = fakeDecoder,
            logger = SilentLogger,
            clockMs = { nowMs },
        )

        // Non-Spotify URI short-circuits.
        assertNull(service.resolveCanvas("local:track:abc"))
        assertEquals(0, urlCalls.get())

        // Positive hit downloads & decodes once, then serves from memory cache.
        val first = service.resolveCanvas("spotify:track:hascanvas")
        assertNotNull(first)
        assertEquals(2, first?.frameCount)
        assertEquals(1, urlCalls.get())
        assertEquals(1, downloadCalls.get())
        assertEquals(1, decodeCalls.get())
        assertNotNull(service.peekReady("spotify:track:hascanvas"))

        val second = service.resolveCanvas("spotify:track:hascanvas")
        assertEquals(first?.sequenceFile, second?.sequenceFile)
        assertEquals(1, urlCalls.get())
        assertEquals(1, downloadCalls.get())

        // Negative miss caches so repeat lookup skips Spotify GraphQL.
        assertNull(service.resolveCanvas("spotify:track:nocanvas"))
        assertNull(service.resolveCanvas("spotify:track:nocanvas"))
        assertEquals(2, urlCalls.get())

        // Fresh service reuses on-disk `.rcvs` without downloading or decoding again.
        val coldService = DesktopCanvasServiceImpl(
            cacheDir = tempDir,
            settingsStore = settings,
            canvasUrlFetcher = {
                DesktopCanvasServiceImpl.CanvasUrlLookup.Found("https://canvaz.scdn.co/test/clip.mp4")
            },
            mp4Downloader = {
                downloadCalls.incrementAndGet()
                byteArrayOf(1)
            },
            mp4Decoder = fakeDecoder,
            logger = SilentLogger,
            clockMs = { nowMs },
        )
        val fromDisk = coldService.resolveCanvas("spotify:track:hascanvas")
        assertNotNull(fromDisk)
        assertEquals(1, downloadCalls.get())
        assertEquals(1, decodeCalls.get())

        // Disabling setting or enabling Data Saver suppresses Canvas immediately.
        settings.update { it.copy(showCanvasVideos = false) }
        assertNull(coldService.peekReady("spotify:track:hascanvas"))
        assertNull(coldService.resolveCanvas("spotify:track:hascanvas"))

        settings.update { it.copy(showCanvasVideos = true, dataSaverEnabled = true) }
        assertNull(coldService.resolveCanvas("spotify:track:hascanvas"))

        // Clear cache deletes on-disk files.
        settings.update { it.copy(dataSaverEnabled = false) }
        coldService.clearCache()
        assertNull(coldService.peekReady("spotify:track:hascanvas"))
        assertTrue(tempDir.listFiles { f -> f.name.endsWith(".rcvs") }.orEmpty().isEmpty())
    }
}
