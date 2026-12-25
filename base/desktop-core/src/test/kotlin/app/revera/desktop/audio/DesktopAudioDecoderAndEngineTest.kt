/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.LockSupport
import kotlin.math.abs

class DesktopAudioDecoderAndEngineTest {
    @Test
    fun pureJvmWavDecoderDecodes16Bit24BitFloatAndSeeks() {
        val sampleRate = 44_100
        val totalFrames = sampleRate

        val wav16 = AudioTestFixtures.buildWavBytes(sampleRate, 2, totalFrames, bitsPerSample = 16, amplitude = 0.5)
        WavPcmDecoder.openBytes(wav16).use { dec ->
            assertEquals(44_100, dec.info.sampleRateHz)
            assertEquals(2, dec.info.channels)
            assertEquals(16, dec.info.bitDepth)
            assertEquals(1_000L, dec.info.durationMs)

            val buf = FloatArray(1024 * 2)
            var count = 0
            var peak = 0f
            while (true) {
                val n = dec.readFrames(buf, 1024)
                if (n <= 0) break
                count += n
                for (i in 0 until n * 2) {
                    val a = abs(buf[i])
                    if (a > peak) peak = a
                }
            }
            assertEquals(totalFrames, count)
            assertEquals(0.5f, peak, 0.02f)

            assertTrue(dec.seekMs(500L))
            var afterSeek = 0
            while (true) {
                val n = dec.readFrames(buf, 1024)
                if (n <= 0) break
                afterSeek += n
            }
            assertTrue(abs(afterSeek - totalFrames / 2) <= 64, "afterSeek=$afterSeek")
        }

        val wav24 = AudioTestFixtures.buildWavBytes(48_000, 2, 4_800, bitsPerSample = 24, amplitude = 0.4)
        WavPcmDecoder.openBytes(wav24).use { dec ->
            assertEquals(24, dec.info.bitDepth)
            val buf = FloatArray(1024 * 2)
            val read = dec.readFrames(buf, 1024)
            assertEquals(1024, read)
            assertTrue(buf.maxOf { abs(it) } > 0.35f)
        }

        val wavF32 = AudioTestFixtures.buildWavBytes(
            sampleRateHz = 48_000,
            channels = 2,
            frames = 4_800,
            bitsPerSample = 32,
            ieeeFloat = true,
            amplitude = 0.6,
        )
        WavPcmDecoder.openBytes(wavF32).use { dec ->
            assertEquals(32, dec.info.bitDepth)
            assertEquals("pcm_f32", dec.info.codec)
            val buf = FloatArray(1024 * 2)
            val read = dec.readFrames(buf, 1024)
            assertEquals(1024, read)
            assertEquals(0.6f, buf.maxOf { abs(it) }, 0.02f)
        }
    }

    @Test
    fun nativeSymphoniaDecoderDecodesSyntheticAndRealWavFiles() {
        val cwd = File(System.getProperty("user.dir", "."))
        val dllCandidate = listOf(
            File(cwd, "../desktop/resources/windows-x64/orpheon_audio.dll"),
            File(cwd, "desktop/resources/windows-x64/orpheon_audio.dll"),
        ).firstOrNull { it.isFile }
        if (dllCandidate != null && System.getProperty("orpheon.native.path").isNullOrBlank()) {
            System.setProperty("orpheon.native.path", dllCandidate.absolutePath)
        }
        if (!NativeDesktopDecoder.isAvailable) {
            return
        }

        val wav = AudioTestFixtures.buildWavBytes(44_100, 2, 44_100, bitsPerSample = 16, amplitude = 0.5)
        val memDec = NativeDesktopDecoder.openBytes(wav, hintExt = "wav")
        assertNotNull(memDec)
        memDec?.use { dec ->
            assertEquals("Rust Symphonia", dec.info.decoderBackend)
            assertEquals("pcm", dec.info.codec)
            assertEquals(44_100, dec.info.sampleRateHz)
            assertEquals(2, dec.info.channels)
            assertEquals(1_000L, dec.info.durationMs)

            val buf = FloatArray(1024 * 2)
            var total = 0
            while (true) {
                val n = dec.readFrames(buf, 1024)
                if (n <= 0) break
                total += n
            }
            assertEquals(44_100, total)
            assertTrue(dec.seekMs(500L))
            val resumed = dec.readFrames(buf, 512)
            assertTrue(resumed > 0)
        }

        // Also verify against an optional external WAV fixture directory when configured.
        val externalDirPath = System.getProperty("revera.testMusicDir")?.trim().orEmpty()
        val testMusicDir = externalDirPath.takeIf { it.isNotEmpty() }?.let(::File)
        val realWav = testMusicDir?.listFiles()?.firstOrNull { file ->
            file.isFile && file.extension.equals("wav", ignoreCase = true)
        }
        if (realWav != null) {
            val realDec = NativeDesktopDecoder.openFile(realWav)
            assertNotNull(realDec, "Expected native Symphonia decoder to open real WAV file")
            realDec?.use { dec ->
                assertTrue(dec.info.sampleRateHz >= 8_000)
                assertTrue(dec.info.channels >= 1)
                assertTrue(dec.info.durationMs > 0L)
                val buf = FloatArray(2048 * dec.info.channels)
                val frames = dec.readFrames(buf, 2048)
                assertTrue(frames > 0)
                assertTrue(dec.seekMs(minOf(1_000L, dec.info.durationMs / 2)))
                assertTrue(dec.readFrames(buf, 512) > 0)
            }
        }
    }

    @Test
    fun audioEngineQueuePlayPauseSeekNextPreviousAndDspWorkEndToEnd() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-engine")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val settingsStore = AudioTestFixtures.FakeSettingsStore()
            val logger = AudioTestFixtures.FakeLogger()
            val sinks = CopyOnWriteArrayList<NullAudioSink>()

            val tracks = (0..2).map { idx ->
                val f = File(workDir, "song_$idx.wav")
                val wav = AudioTestFixtures.buildWavBytes(
                    sampleRateHz = 44_100,
                    channels = 2,
                    frames = 44_100 * 4,
                    freqLeftHz = 330.0 + idx * 110.0,
                    amplitude = 0.45,
                )
                f.writeBytes(wav)
                DesktopAudioTrack(
                    id = "song-$idx",
                    uri = "local:track:song-$idx",
                    title = "Song $idx",
                    artist = "Synth Lab",
                    durationMs = 4_000L,
                    source = DesktopTrackSource.LOCAL_FILE,
                    localPath = f.absolutePath,
                )
            }

            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = settingsStore,
                logger = logger,
                scope = this,
                httpClient = OkHttpClient(),
                sinkFactory = { sr, ch ->
                    NullAudioSink(sr, ch) { _, _ ->
                        LockSupport.parkNanos(4_000_000L)
                    }.also { sinks += it }
                },
            )
            try {
                // Start paused so seek and controls can be asserted deterministically.
                engine.setQueue(tracks, startIndex = 0, play = false)
                waitUntil(timeoutMs = 5_000L) {
                    (!engine.state.value.isBuffering && engine.state.value.stats.outputDevice == "NullAudioSink") ||
                        engine.state.value.error != null
                }
                assertEquals(
                    null,
                    engine.state.value.error,
                    "Unexpected engine error: ${engine.state.value.error}; logs=${logger.entries.value}",
                )
                assertEquals("song-0", engine.state.value.currentTrack?.id)
                assertFalse(engine.state.value.isPlaying)
                assertEquals(3, engine.state.value.queue.size)
                assertEquals(0, engine.state.value.queueIndex)
                assertEquals("NullAudioSink", engine.state.value.stats.outputDevice)

                // Seek while paused flushes sink and updates position cleanly.
                engine.seekTo(1_200L)
                waitUntil { sinks.lastOrNull()?.flushCount?.let { it > 0L } == true }
                assertEquals(1_200L, engine.state.value.positionMs)

                // Update DSP live and verify state flow updates.
                val eqConfig = DesktopDspConfig(
                    eqEnabled = true,
                    bandGainsDb = List(10) { i -> if (i == 0) 4f else 0f },
                )
                engine.updateDsp(eqConfig)
                assertTrue(engine.dspConfig.value.eqEnabled)

                // Volume and mute controls propagate to active sink.
                engine.setVolume(0.5f)
                engine.setMuted(true)
                assertEquals(0.5f, engine.state.value.volume, 0.001f)
                assertTrue(engine.state.value.muted)
                assertTrue(sinks.last().isMuted)
                engine.setMuted(false)

                // Queue edits: move, enqueue, skip, and next/previous navigation.
                engine.moveInQueue(2, 1)
                assertEquals("song-2", engine.state.value.queue[1].id)

                engine.setRepeat(Repeat.CONTEXT)
                assertEquals(Repeat.CONTEXT, engine.state.value.repeat)

                engine.next()
                waitUntil { engine.state.value.currentTrack?.id == "song-2" && sinks.sumOf { it.totalFramesWritten } > 0L }
                assertEquals(1, engine.state.value.queueIndex)
                assertTrue(sinks.sumOf { it.totalFramesWritten } > 0L)

                engine.pause()
                assertFalse(engine.state.value.isPlaying)

                // Seeking past 3s makes previous() restart the current track at 0 ms.
                engine.seekTo(3_500L)
                engine.previous()
                assertEquals(0L, engine.state.value.positionMs)
                assertEquals(1, engine.state.value.queueIndex)

                // At position <= 3s, previous() returns to index 0.
                engine.pause()
                engine.seekTo(500L)
                engine.previous()
                waitUntil { engine.state.value.currentTrack?.id == "song-0" }
                assertEquals(0, engine.state.value.queueIndex)

                engine.pause()
                engine.setShuffle(true)
                assertTrue(engine.state.value.shuffle)
                engine.setShuffle(false)

                engine.removeFromQueue(2)
                assertEquals(2, engine.state.value.queue.size)

                engine.clearQueue()
                assertTrue(engine.state.value.queue.isEmpty())
                assertEquals(-1, engine.state.value.queueIndex)
            } finally {
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15)
        }
    }
}
