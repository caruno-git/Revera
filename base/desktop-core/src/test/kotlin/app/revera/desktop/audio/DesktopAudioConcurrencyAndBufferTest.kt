/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

class DesktopAudioConcurrencyAndBufferTest {

    @Test
    fun rapidDoubleSkipWithSlowOpenDeckNeverOpensTwoSinksConcurrently() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-race")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val tracks = (0..2).map { idx ->
                val wavFile = File(workDir, "t$idx.wav")
                wavFile.writeBytes(AudioTestFixtures.buildWavBytes(44_100, 2, 44_100 * 2, freqLeftHz = 220.0 + idx * 110.0))
                DesktopAudioTrack(
                    id = "track-$idx",
                    uri = "local:track:$idx",
                    title = "Track $idx",
                    artist = "Tester",
                    durationMs = 2_000L,
                    source = DesktopTrackSource.LOCAL_FILE,
                    localPath = wavFile.absolutePath,
                )
            }
            val slowTrack0Gate = CompletableDeferred<Unit>()
            val track0Started = CompletableDeferred<Unit>()
            val openSinksNow = AtomicInteger(0)
            val maxConcurrentOpenSinks = AtomicInteger(0)
            val playingSinksNow = AtomicInteger(0)
            val maxConcurrentPlayingSinks = AtomicInteger(0)
            val createdSinks = CopyOnWriteArrayList<ConcurrencyTrackingSink>()

            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = AudioTestFixtures.FakeSettingsStore(),
                logger = AudioTestFixtures.FakeLogger(),
                scope = this,
                httpClient = OkHttpClient(),
                streamResolver = { track, ahead ->
                    if (!ahead && track.id == "track-0") {
                        track0Started.complete(Unit)
                        slowTrack0Gate.await()
                    }
                    track
                },
                sinkFactory = { sr, ch ->
                    ConcurrencyTrackingSink(
                        sampleRateHz = sr,
                        channels = ch,
                        openNow = openSinksNow,
                        maxOpen = maxConcurrentOpenSinks,
                        playingNow = playingSinksNow,
                        maxPlaying = maxConcurrentPlayingSinks,
                    ).also { createdSinks += it }
                },
            )
            try {
                engine.setQueue(tracks, startIndex = 0, play = true)
                track0Started.await()

                // Rapid double-skip while Track 0 is still blocked inside streamResolver/openDeck.
                engine.next()
                engine.next()
                slowTrack0Gate.complete(Unit)

                assertTrue(awaitUntil { engine.state.value.currentTrack?.id == "track-2" && createdSinks.any { it.framesWritten.get() > 0 } })
                assertEquals(1, maxConcurrentOpenSinks.get(), "Never allow two open AudioOutputSinks concurrently")
                assertEquals(1, maxConcurrentPlayingSinks.get(), "Never allow two playing AudioOutputSinks concurrently")
                assertEquals("track-2", engine.state.value.currentTrack?.id)
            } finally {
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun skipImmediatelyPausesAndFlushesOldSinkBeforeNewTrackOpens() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-skip-silence")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val tracks = (0..1).map { idx ->
                val wavFile = File(workDir, "s$idx.wav")
                wavFile.writeBytes(AudioTestFixtures.buildWavBytes(44_100, 2, 44_100 * 3))
                DesktopAudioTrack(
                    id = "s-$idx",
                    uri = "local:track:s-$idx",
                    title = "Song $idx",
                    artist = "Tester",
                    durationMs = 3_000L,
                    source = DesktopTrackSource.LOCAL_FILE,
                    localPath = wavFile.absolutePath,
                )
            }
            val track1Gate = CompletableDeferred<Unit>()
            val createdSinks = CopyOnWriteArrayList<ConcurrencyTrackingSink>()
            val openNow = AtomicInteger(0)
            val maxOpen = AtomicInteger(0)
            val playNow = AtomicInteger(0)
            val maxPlay = AtomicInteger(0)

            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = AudioTestFixtures.FakeSettingsStore(),
                logger = AudioTestFixtures.FakeLogger(),
                scope = this,
                httpClient = OkHttpClient(),
                streamResolver = { track, ahead ->
                    if (!ahead && track.id == "s-1") track1Gate.await()
                    track
                },
                sinkFactory = { sr, ch ->
                    ConcurrencyTrackingSink(sr, ch, openNow, maxOpen, playNow, maxPlay).also { createdSinks += it }
                },
            )
            try {
                engine.setQueue(tracks, startIndex = 0, play = true)
                assertTrue(awaitUntil { createdSinks.isNotEmpty() && createdSinks.first().framesWritten.get() > 0 })
                val firstSink = createdSinks.first()

                // Skip while Track 1 is blocked on slow internet: Track 0's sink must pause & flush immediately.
                engine.next()
                assertTrue(firstSink.pauseCalls.get() >= 1, "Old sink must pause immediately on skip")
                assertTrue(firstSink.flushCalls.get() >= 1, "Old sink must flush buffered audio immediately on skip")
                assertEquals(0, playNow.get(), "No sink may remain playing while next track is buffering")

                track1Gate.complete(Unit)
                assertTrue(awaitUntil { createdSinks.size >= 2 && createdSinks.last().framesWritten.get() > 0 })
                assertEquals(1, maxOpen.get())
                assertEquals(1, maxPlay.get())
            } finally {
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun pauseDuringSlowBufferingCancelsOpenDeckAndNeverStartsAudioLater() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-pause-buf")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val wavFile = File(workDir, "slow.wav").apply {
                writeBytes(AudioTestFixtures.buildWavBytes(44_100, 2, 44_100))
            }
            val track = DesktopAudioTrack(
                id = "slow-0",
                uri = "local:track:slow-0",
                title = "Slow Track",
                artist = "Tester",
                durationMs = 1_000L,
                source = DesktopTrackSource.LOCAL_FILE,
                localPath = wavFile.absolutePath,
            )
            val resolveStarted = CompletableDeferred<Unit>()
            val resolveGate = CompletableDeferred<Unit>()
            val startCount = AtomicInteger(0)
            val openNow = AtomicInteger(0)
            val maxOpen = AtomicInteger(0)
            val playNow = AtomicInteger(0)
            val maxPlay = AtomicInteger(0)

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
                sinkFactory = { sr, ch ->
                    ConcurrencyTrackingSink(sr, ch, openNow, maxOpen, playNow, maxPlay, onStart = { startCount.incrementAndGet() })
                },
            )
            try {
                engine.setQueue(listOf(track), startIndex = 0, play = true)
                resolveStarted.await()
                engine.pause()
                resolveGate.complete(Unit)
                delay(120L)

                assertFalse(engine.state.value.isPlaying)
                assertFalse(engine.state.value.isBuffering)
                assertEquals(0, startCount.get(), "Cancelled buffering track must never start audio after pause")
            } finally {
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun javaSoundOutputBufferProvidesJitterResistantHeadroom() {
        assertTrue(
            JavaSoundMixerNegotiator.TARGET_BUFFER_MS >= 300L,
            "JavaSound output buffer should be >= 300ms to prevent stuttering under GC/OS jitter",
        )
    }

    @Test
    fun hlsLiveDecoderPrefetchesNextSegmentInBackgroundWithoutAudioThreadStall() = runBlocking {
        val seg1Bytes = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410)
        val seg2Bytes = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410)
        val seg2Requested = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/stream.m3u8") { ex ->
            val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:0.1,\nseg1.wav\n#EXTINF:0.1,\nseg2.wav\n#EXT-X-ENDLIST\n"
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, playlist.size.toLong())
            ex.responseBody.use { it.write(playlist) }
        }
        server.createContext("/seg1.wav") { ex ->
            ex.sendResponseHeaders(200, seg1Bytes.size.toLong())
            ex.responseBody.use { it.write(seg1Bytes) }
        }
        server.createContext("/seg2.wav") { ex ->
            seg2Requested.incrementAndGet()
            ex.sendResponseHeaders(200, seg2Bytes.size.toLong())
            ex.responseBody.use { it.write(seg2Bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://${InetAddress.getLoopbackAddress().hostAddress}:${server.address.port}"
            val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
            HlsLiveDecoder("$baseUrl/stream.m3u8", emptyMap(), client).use { decoder ->
                // Background prefetch thread should fetch seg2 BEFORE seg1 finishes being read.
                assertTrue(awaitUntil { seg2Requested.get() >= 1 }, "Expected seg2 to be prefetched in background")
                val buf = FloatArray(2048 * 2)
                var totalFrames = 0
                while (true) {
                    val n = decoder.readFrames(buf, 2048)
                    if (n <= 0) break
                    totalFrames += n
                }
                assertEquals(8_820, totalFrames)
            }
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

    private class ConcurrencyTrackingSink(
        override val sampleRateHz: Int,
        override val channels: Int,
        private val openNow: AtomicInteger,
        private val maxOpen: AtomicInteger,
        private val playingNow: AtomicInteger,
        private val maxPlaying: AtomicInteger,
        private val onStart: (() -> Unit)? = null,
    ) : AudioOutputSink {
        private val closed = AtomicBoolean(false)
        private val playing = AtomicBoolean(false)
        val pauseCalls = AtomicInteger(0)
        val flushCalls = AtomicInteger(0)
        val framesWritten = AtomicInteger(0)

        init {
            val cur = openNow.incrementAndGet()
            maxOpen.accumulateAndGet(cur, ::maxOf)
        }

        override val deviceName: String = "ConcurrencyTrackingSink"
        override val underrunCount: Long = 0L
        override val bufferedMs: Long = 350L

        override fun start() {
            if (closed.get()) return
            if (playing.compareAndSet(false, true)) {
                val cur = playingNow.incrementAndGet()
                maxPlaying.accumulateAndGet(cur, ::maxOf)
                onStart?.invoke()
            }
        }

        override fun pause() {
            pauseCalls.incrementAndGet()
            if (playing.compareAndSet(true, false)) {
                playingNow.decrementAndGet()
            }
        }

        override fun flush() {
            flushCalls.incrementAndGet()
        }

        override fun setVolume(volume: Float, muted: Boolean) = Unit

        override fun writeInterleavedFloat(samples: FloatArray, frameCount: Int): Int {
            if (closed.get()) return 0
            framesWritten.addAndGet(frameCount)
            LockSupport.parkNanos(3_000_000L)
            return frameCount
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                if (playing.compareAndSet(true, false)) {
                    playingNow.decrementAndGet()
                }
                openNow.decrementAndGet()
            }
        }
    }
}
