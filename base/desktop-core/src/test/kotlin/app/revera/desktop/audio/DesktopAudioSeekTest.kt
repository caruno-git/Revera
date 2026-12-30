/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

class DesktopAudioSeekTest {

    @Test
    fun audioEngineSeekDuringPlaybackFlushesSinkImmediatelyAndNeverPublishesStalePosition() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-seek-flush")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val wavFile = File(workDir, "long.wav").apply {
                writeBytes(AudioTestFixtures.buildWavBytes(44_100, 2, 44_100 * 6, bitsPerSample = 16))
            }
            val track = DesktopAudioTrack(
                id = "t-flush",
                uri = "local:t-flush",
                title = "Flush Track",
                artist = "Tester",
                durationMs = 6_000L,
                localPath = wavFile.absolutePath,
                source = DesktopTrackSource.LOCAL_FILE,
            )
            val writeBlocked = CountDownLatch(1)
            val sinkFlushCount = AtomicInteger(0)
            val sink = BlockingTestSink(
                sampleRateHz = 44_100,
                channels = 2,
                blockFirstWrite = true,
                onWriteBlocked = { writeBlocked.countDown() },
                onFlush = { sinkFlushCount.incrementAndGet() },
            )
            val observedPositions = CopyOnWriteArrayList<Long>()
            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = AudioTestFixtures.FakeSettingsStore(),
                logger = AudioTestFixtures.FakeLogger(),
                scope = this,
                httpClient = OkHttpClient(),
                sinkFactory = { _, _ -> sink },
            )
            val collector = launch(Dispatchers.Default) {
                engine.state.collect { observedPositions += it.positionMs }
            }
            try {
                engine.playTrack(track)
                assertTrue(writeBlocked.await(3, TimeUnit.SECONDS), "Expected playback loop to enter sink write")

                // Seek while sink.write() is blocked: flush() must unblock immediately and position must not snap back.
                observedPositions.clear()
                engine.seekTo(3_500L)
                assertTrue(sinkFlushCount.get() >= 1, "seekTo() during playback must flush active sink immediately")
                delay(120L)

                assertTrue(engine.state.value.positionMs >= 3_500L, "Expected position >= 3500ms, got ${engine.state.value.positionMs}")
                assertTrue(
                    observedPositions.none { it in 1L until 3_400L },
                    "Stale pre-seek positions must not be published after seekTo(): $observedPositions",
                )
            } finally {
                collector.cancel()
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun audioEngineSeekDuringSlowOpenDeckStartsAtRequestedPositionWithoutFlashingZero() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-seek-buffering")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val wavFile = File(workDir, "buffered.wav").apply {
                writeBytes(AudioTestFixtures.buildWavBytes(44_100, 2, 44_100 * 4, bitsPerSample = 16))
            }
            val track = DesktopAudioTrack(
                id = "t-buf",
                uri = "local:t-buf",
                title = "Buffering Seek",
                artist = "Tester",
                durationMs = 4_000L,
                localPath = wavFile.absolutePath,
                source = DesktopTrackSource.LOCAL_FILE,
            )
            val resolveStarted = CompletableDeferred<Unit>()
            val resolveGate = CompletableDeferred<Unit>()
            val observedAfterSeek = CopyOnWriteArrayList<Long>()
            val recordingPositions = AtomicBoolean(false)

            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = AudioTestFixtures.FakeSettingsStore(),
                logger = AudioTestFixtures.FakeLogger(),
                scope = this,
                httpClient = OkHttpClient(),
                streamResolver = { item, ahead ->
                    if (!ahead) {
                        resolveStarted.complete(Unit)
                        resolveGate.await()
                    }
                    item
                },
                sinkFactory = { sr, ch -> BlockingTestSink(sr, ch, blockFirstWrite = false) },
            )
            val collector = launch(Dispatchers.Default) {
                engine.state.collect { st ->
                    if (recordingPositions.get()) observedAfterSeek += st.positionMs
                }
            }
            try {
                engine.setQueue(listOf(track), startIndex = 0, play = false)
                resolveStarted.await()

                engine.seekTo(2_200L)
                recordingPositions.set(true)
                resolveGate.complete(Unit)

                assertTrue(awaitUntil { !engine.state.value.isBuffering })
                assertEquals(2_200L, engine.state.value.positionMs)
                assertTrue(
                    observedAfterSeek.none { it == 0L },
                    "Initial openDeck completion must not overwrite queued seek with 0ms: $observedAfterSeek",
                )
            } finally {
                collector.cancel()
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun audioEngineRapidSeeksDuringSlowDecoderCoalesceToLatestPosition() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-seek-coalesce")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val firstSeekEntered = CountDownLatch(1)
            val releaseFirstSeek = CountDownLatch(1)
            val recordedTargets = CopyOnWriteArrayList<Long>()
            val fakeDecoder = SlowSeekTestDecoder(
                durationMs = 120_000L,
                onSeek = { target ->
                    recordedTargets += target
                    if (recordedTargets.size == 1) {
                        firstSeekEntered.countDown()
                        releaseFirstSeek.await(3, TimeUnit.SECONDS)
                    }
                    true
                },
            )
            val track = DesktopAudioTrack(
                id = "t-librespot",
                uri = "spotify:track:slowseek",
                title = "Slow Seek",
                artist = "Tester",
                durationMs = 120_000L,
                streamUrl = "${DesktopLibrespotService.URI_SCHEME}spotify:track:slowseek",
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = AudioTestFixtures.FakeSettingsStore(),
                logger = AudioTestFixtures.FakeLogger(),
                scope = this,
                httpClient = OkHttpClient(),
                sinkFactory = { sr, ch -> BlockingTestSink(sr, ch, blockFirstWrite = false) },
                librespotOpener = { fakeDecoder },
            )
            try {
                engine.setQueue(listOf(track), startIndex = 0, play = false)
                assertTrue(awaitUntil { !engine.state.value.isBuffering })

                engine.seekTo(20_000L)
                assertTrue(firstSeekEntered.await(3, TimeUnit.SECONDS))

                // Queue rapid overlapping seeks while decoder is busy on the first one.
                engine.seekTo(50_000L)
                engine.seekTo(70_000L)
                engine.seekTo(95_000L)
                releaseFirstSeek.countDown()

                assertTrue(awaitUntil { recordedTargets.contains(95_000L) && engine.state.value.positionMs == 95_000L })
                assertEquals(listOf(20_000L, 95_000L), recordedTargets.toList())
            } finally {
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun audioEngineSeekToEndOfTrackEndsCleanlyAndLiveTrackIgnoresSeek() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-seek-eof-live")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val eofRefusingDecoder = SlowSeekTestDecoder(
                durationMs = 10_000L,
                onSeek = { target -> target < 9_500L },
            )
            val track = DesktopAudioTrack(
                id = "t-eof",
                uri = "spotify:track:eof",
                title = "EOF Track",
                artist = "Tester",
                durationMs = 10_000L,
                streamUrl = "${DesktopLibrespotService.URI_SCHEME}spotify:track:eof",
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = AudioTestFixtures.FakeSettingsStore(),
                logger = AudioTestFixtures.FakeLogger(),
                scope = this,
                httpClient = OkHttpClient(),
                sinkFactory = { sr, ch -> BlockingTestSink(sr, ch, blockFirstWrite = false) },
                librespotOpener = { eofRefusingDecoder },
            )
            try {
                engine.playTrack(track)
                assertTrue(awaitUntil { !engine.state.value.isBuffering })

                engine.seekTo(10_000L)
                assertTrue(
                    awaitUntil { !engine.state.value.isPlaying && engine.state.value.positionMs == 10_000L },
                    "Seeking to end of track must end playback cleanly at durationMs (state=${engine.state.value})",
                )

                val liveDecoder = SlowSeekTestDecoder(durationMs = 0L, onSeek = { true })
                val liveTrack = DesktopAudioTrack(
                    id = "t-live",
                    uri = "radio:live",
                    title = "Live Radio",
                    artist = "FM",
                    durationMs = 0L,
                    isLive = true,
                    streamUrl = "${DesktopLibrespotService.URI_SCHEME}radio:live",
                    source = DesktopTrackSource.LIVE_RADIO,
                )
                val engineLive = DesktopAudioEngineImpl(
                    paths = paths,
                    settingsStore = AudioTestFixtures.FakeSettingsStore(),
                    logger = AudioTestFixtures.FakeLogger(),
                    scope = this,
                    httpClient = OkHttpClient(),
                    sinkFactory = { sr, ch -> BlockingTestSink(sr, ch, blockFirstWrite = false) },
                    librespotOpener = { liveDecoder },
                )
                try {
                    engineLive.setQueue(listOf(liveTrack), startIndex = 0, play = false)
                    assertTrue(awaitUntil { !engineLive.state.value.isBuffering })
                    engineLive.seekTo(30_000L)
                    delay(80L)
                    assertEquals(0L, engineLive.state.value.positionMs, "Live tracks must ignore seekTo()")
                } finally {
                    engineLive.close()
                }
            } finally {
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun hlsVodDecoderComputesTotalDurationAndSeeksAcrossSegmentsIncludingAfterEof() {
        val seg1 = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410, freqLeftHz = 330.0)
        val seg2 = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410, freqLeftHz = 660.0)
        val seg3 = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410, freqLeftHz = 990.0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/vod.m3u8") { ex ->
            val m3u = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:0.100,\nseg1.wav\n#EXTINF:0.100,\nseg2.wav\n#EXTINF:0.100,\nseg3.wav\n#EXT-X-ENDLIST\n"
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, m3u.size.toLong())
            ex.responseBody.use { it.write(m3u) }
        }
        server.createContext("/seg1.wav") { ex -> ex.sendResponseHeaders(200, seg1.size.toLong()); ex.responseBody.use { it.write(seg1) } }
        server.createContext("/seg2.wav") { ex -> ex.sendResponseHeaders(200, seg2.size.toLong()); ex.responseBody.use { it.write(seg2) } }
        server.createContext("/seg3.wav") { ex -> ex.sendResponseHeaders(200, seg3.size.toLong()); ex.responseBody.use { it.write(seg3) } }
        server.start()
        try {
            val baseUrl = "http://${InetAddress.getLoopbackAddress().hostAddress}:${server.address.port}"
            val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
            HlsLiveDecoder("$baseUrl/vod.m3u8", emptyMap(), client).use { decoder ->
                assertEquals(300L, decoder.info.durationMs, "VOD HLS duration must sum all #EXTINF segments")

                // Seek straight into segment 3 (250ms = halfway through 200..300ms).
                assertTrue(decoder.seekMs(250L))
                val buf = FloatArray(2048 * 2)
                var remainingFrames = 0
                while (true) {
                    val n = decoder.readFrames(buf, 2048)
                    if (n <= 0) break
                    remainingFrames += n
                }
                assertTrue(remainingFrames in 1_800..2_600, "Expected ~2205 frames after seeking to 250ms of 300ms, got $remainingFrames")

                // After reaching EOF, seeking backward to segment 2 (100ms) must wake prefetch and read seg2 + seg3.
                assertTrue(decoder.seekMs(100L))
                var rewoundFrames = 0
                while (true) {
                    val n = decoder.readFrames(buf, 2048)
                    if (n <= 0) break
                    rewoundFrames += n
                }
                assertEquals(8_820, rewoundFrames, "Expected full seg2 + seg3 frames after post-EOF seek to 100ms")
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun streamMediaHttpTransportAssemblesMultiChunk206AndRejectsTruncatedStream() {
        val fullPayload = ByteArray(12_000) { idx -> (idx % 251).toByte() }
        val chunkRequests = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/chunked.bin") { ex ->
            chunkRequests.incrementAndGet()
            val rangeHdr = ex.requestHeaders.getFirst("Range").orEmpty()
            val start = Regex("""bytes=(\d+)-""").find(rangeHdr)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val endExclusive = minOf(fullPayload.size, start + 4_096)
            val slice = fullPayload.copyOfRange(start, endExclusive)
            ex.responseHeaders.set("Content-Range", "bytes $start-${endExclusive - 1}/${fullPayload.size}")
            ex.sendResponseHeaders(206, slice.size.toLong())
            ex.responseBody.use { it.write(slice) }
        }
        server.createContext("/truncated.bin") { ex ->
            ex.responseHeaders.set("Content-Range", "bytes 0-9999/10000")
            ex.sendResponseHeaders(206, 10_000L)
            ex.responseBody.use { out ->
                out.write(ByteArray(2_048) { 7 })
            }
        }
        server.start()
        try {
            val baseUrl = "http://${InetAddress.getLoopbackAddress().hostAddress}:${server.address.port}"
            val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()

            val assembled = StreamMediaHttpTransport.downloadStreamToBytes(
                httpClient = client,
                url = "$baseUrl/chunked.bin",
                headers = emptyMap(),
                addRange = true,
                transform = null,
                canceller = null,
                executeCall = { it.execute() },
            )
            assertArrayEquals(fullPayload, assembled)
            assertEquals(3, chunkRequests.get(), "Expected 3 sequential 206 range requests for 12000 bytes in 4096B chunks")

            assertThrows(IOException::class.java) {
                StreamMediaHttpTransport.downloadStreamToBytes(
                    httpClient = client,
                    url = "$baseUrl/truncated.bin",
                    headers = emptyMap(),
                    addRange = true,
                    transform = null,
                    canceller = null,
                    executeCall = { it.execute() },
                )
            }
            assertFalse(StreamMediaHttpTransport.parseContentRange("bytes 0-100/*") != null)
        } finally {
            server.stop(0)
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(15L)
        }
        return predicate()
    }

    private class BlockingTestSink(
        override val sampleRateHz: Int,
        override val channels: Int,
        private val blockFirstWrite: Boolean,
        private val onWriteBlocked: () -> Unit = {},
        private val onFlush: () -> Unit = {},
    ) : AudioOutputSink {
        override val deviceName: String = "Seek Test Sink"
        override val underrunCount: Long = 0L
        override val bufferedMs: Long = 0L

        private val blockedOnce = AtomicBoolean(false)
        private val releaseBlock = CountDownLatch(1)

        override fun start() = Unit
        override fun pause() { releaseBlock.countDown() }

        override fun flush() {
            onFlush()
            releaseBlock.countDown()
        }

        override fun setVolume(volume: Float, muted: Boolean) = Unit

        override fun writeInterleavedFloat(samples: FloatArray, frameCount: Int): Int {
            if (blockFirstWrite && blockedOnce.compareAndSet(false, true)) {
                onWriteBlocked()
                releaseBlock.await(3, TimeUnit.SECONDS)
            } else {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5L))
            }
            return frameCount
        }

        override fun close() {
            releaseBlock.countDown()
        }
    }

    private class SlowSeekTestDecoder(
        durationMs: Long,
        private val onSeek: (Long) -> Boolean,
    ) : PcmAudioDecoder {
        override val info: AudioStreamInfo = AudioStreamInfo(
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = 16,
            durationMs = durationMs,
            bitrateKbps = 320,
            codec = "pcm",
            container = "test",
            decoderBackend = "Test",
        )
        private val closed = AtomicBoolean(false)

        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
            if (closed.get()) return 0
            val count = minOf(maxFrames, outInterleavedFloat.size / 2)
            for (i in 0 until count * 2) outInterleavedFloat[i] = 0.05f
            return count
        }

        override fun seekMs(positionMs: Long): Boolean = if (closed.get()) false else onSeek(positionMs)

        override fun close() {
            closed.set(true)
        }
    }
}
