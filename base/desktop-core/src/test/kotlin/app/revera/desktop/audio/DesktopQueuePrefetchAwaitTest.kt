/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

class DesktopQueuePrefetchAwaitTest {

    @Test
    fun awaitAndConsumeJoinsInFlightPrefetchJobAndReusesCachedResult() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-prefetch-await")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val logger = AudioTestFixtures.FakeLogger()
            val cache = DesktopStreamCache(paths.streamCacheDir, maxBytes = 2L * 1024L * 1024L)
            val mediaSource = StreamMediaSource(OkHttpClient(), cache)
            val wavBytes = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410)

            val files = (0..3).map { idx ->
                File(workDir, "track_$idx.wav").apply { writeBytes(wavBytes) }
            }
            val tracks = files.mapIndexed { idx, file ->
                DesktopAudioTrack(
                    id = "t$idx",
                    uri = "spotify:track:t$idx",
                    title = "Track $idx",
                    artist = "Artist $idx",
                    source = DesktopTrackSource.EXTENSION,
                    sourceExtensionId = "ext-primary",
                    localPath = file.absolutePath,
                )
            }

            val t1ResolveStarted = CompletableDeferred<Unit>()
            val releaseT1Resolve = CompletableDeferred<Unit>()
            val resolveCounts = ConcurrentHashMap<String, AtomicInteger>()

            val settingsStore = AudioTestFixtures.FakeSettingsStore(
                DesktopSettings(prefetchDepth = 2, dataSaverEnabled = false),
            )
            val prefetcher = DesktopQueuePrefetcher(
                settingsStore = settingsStore,
                streamSource = mediaSource,
                streamResolver = { track, _ ->
                    resolveCounts.computeIfAbsent(track.id) { AtomicInteger(0) }.incrementAndGet()
                    if (track.id == "t1") {
                        t1ResolveStarted.complete(Unit)
                        releaseT1Resolve.await()
                    }
                    track.copy(codec = "wav")
                },
                logger = logger,
                scope = this,
            )

            // Start prefetch while playing t0: t1 enters in-flight resolve, t2 finishes immediately.
            prefetcher.prefetchUpcoming(tracks, currentIndex = 0)
            t1ResolveStarted.await()

            // Simulate advancing queue to t1: prefetchUpcoming(currentIndex = 1) must preserve t1's in-flight job.
            prefetcher.prefetchUpcoming(tracks, currentIndex = 1)
            assertTrue(prefetcher.activeJobCount() >= 1)

            // Deck opener awaits t1 via awaitAndConsume while t1 finishes resolving.
            val opener = DesktopEngineDeckOpener(
                prefetcher = prefetcher,
                streamSource = mediaSource,
                streamResolver = { track, _ ->
                    resolveCounts.computeIfAbsent(track.id) { AtomicInteger(0) }.incrementAndGet()
                    track
                },
                streamInvalidator = null,
                debugMonitor = null,
                logger = logger,
            )

            val openDeferred = async { opener.openDeck(queueIndex = 1, track = tracks[1]) }
            delay(40L)
            releaseT1Resolve.complete(Unit)

            val deck = openDeferred.await()
            try {
                assertEquals("t1", deck.track.id)
                assertEquals("wav", deck.track.codec)
                assertEquals(1, resolveCounts["t1"]?.get(), "In-flight prefetch must be joined rather than cancelled and re-resolved")
            } finally {
                deck.decoder.close()
            }

            // Already-completed t2 returns immediately from cache without spawning another resolve.
            val t2Hit = prefetcher.awaitAndConsume("t2", maxWaitMs = 1_000L)
            assertNotNull(t2Hit)
            assertEquals(files[2].absolutePath, t2Hit?.cachedFile?.absolutePath)
            assertEquals(1, resolveCounts["t2"]?.get())

            prefetcher.close()
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun awaitAndConsumeCancelsInFlightJobWhenWaitTimesOut() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-prefetch-timeout")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val logger = AudioTestFixtures.FakeLogger()
            val cache = DesktopStreamCache(paths.streamCacheDir, maxBytes = 1024L * 1024L)
            val mediaSource = StreamMediaSource(OkHttpClient(), cache)
            val wavFile = File(workDir, "slow.wav").apply {
                writeBytes(AudioTestFixtures.buildWavBytes(44_100, 2, 2_205))
            }
            val t0 = DesktopAudioTrack("t0", "spotify:track:t0", "T0", "A", localPath = wavFile.absolutePath)
            val t1 = DesktopAudioTrack("t1", "spotify:track:t1", "T1", "A", localPath = wavFile.absolutePath)

            val started = CompletableDeferred<Unit>()
            val neverFinishes = CompletableDeferred<Unit>()
            val settingsStore = AudioTestFixtures.FakeSettingsStore(
                DesktopSettings(prefetchDepth = 1, dataSaverEnabled = false),
            )
            val prefetcher = DesktopQueuePrefetcher(
                settingsStore = settingsStore,
                streamSource = mediaSource,
                streamResolver = { track, _ ->
                    if (track.id == "t1") {
                        started.complete(Unit)
                        neverFinishes.await()
                    }
                    track
                },
                logger = logger,
                scope = this,
            )

            prefetcher.prefetchUpcoming(listOf(t0, t1), currentIndex = 0)
            started.await()

            val result = prefetcher.awaitAndConsume("t1", maxWaitMs = 60L)
            assertNull(result)
            val deadline = System.currentTimeMillis() + 1_000L
            while (prefetcher.activeJobCount() > 0 && System.currentTimeMillis() < deadline) {
                delay(15L)
            }
            assertEquals(0, prefetcher.activeJobCount())
            prefetcher.close()
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun engineNeverPrefetchesUntilCurrentTrackIsActivelyPlayingThenCachesSequentially() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-prefetch-order")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val logger = AudioTestFixtures.FakeLogger()
            val settingsStore = AudioTestFixtures.FakeSettingsStore(
                DesktopSettings(prefetchDepth = 2, dataSaverEnabled = false),
            )
            val wavBytes = AudioTestFixtures.buildWavBytes(44_100, 2, 44_100 * 3)
            val tracks = (0..3).map { idx ->
                val f = File(workDir, "track_$idx.wav").apply { writeBytes(wavBytes) }
                DesktopAudioTrack(
                    id = "t$idx",
                    uri = "spotify:track:t$idx",
                    title = "Track $idx",
                    artist = "Artist",
                    durationMs = 3_000L,
                    source = DesktopTrackSource.EXTENSION,
                    sourceExtensionId = "ext-primary",
                    localPath = null,
                ) to f
            }
            val filesById = tracks.associate { (t, f) -> t.id to f }

            val t0Entered = CompletableDeferred<Unit>()
            val releaseT0 = CompletableDeferred<Unit>()
            val t1Started = CompletableDeferred<Unit>()
            val releaseT1 = CompletableDeferred<Unit>()
            val resolveOrder = CopyOnWriteArrayList<Pair<String, Boolean>>()
            val sinks = CopyOnWriteArrayList<NullAudioSink>()

            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = settingsStore,
                logger = logger,
                scope = this,
                httpClient = OkHttpClient(),
                streamResolver = { track, ahead ->
                    resolveOrder += track.id to ahead
                    if (track.id == "t0" && !ahead) {
                        t0Entered.complete(Unit)
                        releaseT0.await()
                    }
                    if (track.id == "t1" && ahead) {
                        t1Started.complete(Unit)
                        releaseT1.await()
                    }
                    track.copy(localPath = filesById[track.id]?.absolutePath, codec = "wav")
                },
                sinkFactory = { sr, ch ->
                    NullAudioSink(sr, ch) { _, _ -> LockSupport.parkNanos(4_000_000L) }.also { sinks += it }
                },
                prefetchStartDelayMs = 40L,
                prefetchRapidSkipDelayMs = 80L,
            )
            try {
                // 1. Start queue with t0 blocked in resolver -> NO prefetch must start while t0 buffers.
                engine.setQueue(tracks.map { it.first }, startIndex = 0, play = true)
                t0Entered.await()
                delay(140L)
                assertEquals(
                    listOf("t0" to false),
                    resolveOrder.toList(),
                    "Upcoming tracks must not resolve/cache before the active track starts playing",
                )

                // Queue edits while still buffering also must not trigger premature prefetch.
                engine.setShuffle(false)
                delay(80L)
                assertEquals(listOf("t0" to false), resolveOrder.toList())

                // 2. Release t0 -> t0 plays audible frames first, then t1 starts prefetching ALONE (not t2 yet!).
                releaseT0.complete(Unit)
                t1Started.await()
                assertTrue(
                    sinks.sumOf { it.totalFramesWritten } > 0L,
                    "Current track must have written audible PCM frames before prefetch starts",
                )
                delay(80L)
                assertFalse(
                    resolveOrder.any { it.first == "t2" },
                    "Sequential prefetch must finish +1 (t1) before starting +2 (t2)",
                )

                // 3. Release t1 -> t2 now caches next.
                releaseT1.complete(Unit)
                val deadline = System.currentTimeMillis() + 2_000L
                while (!resolveOrder.any { it.first == "t2" && it.second } && System.currentTimeMillis() < deadline) {
                    delay(15L)
                }
                assertEquals(
                    listOf("t0" to false, "t1" to true, "t2" to true),
                    resolveOrder.toList(),
                )
            } finally {
                releaseT0.complete(Unit)
                releaseT1.complete(Unit)
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun engineDoesNotPrefetchWhilePausedUntilResumed() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-prefetch-paused")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val logger = AudioTestFixtures.FakeLogger()
            val settingsStore = AudioTestFixtures.FakeSettingsStore(
                DesktopSettings(prefetchDepth = 2, dataSaverEnabled = false),
            )
            val wavBytes = AudioTestFixtures.buildWavBytes(44_100, 2, 44_100 * 3)
            val files = (0..2).map { idx -> File(workDir, "p_$idx.wav").apply { writeBytes(wavBytes) } }
            val tracks = files.mapIndexed { idx, _ ->
                DesktopAudioTrack(
                    id = "p$idx",
                    uri = "spotify:track:p$idx",
                    title = "Paused $idx",
                    artist = "Artist",
                    durationMs = 3_000L,
                    source = DesktopTrackSource.EXTENSION,
                )
            }
            val resolveOrder = CopyOnWriteArrayList<Pair<String, Boolean>>()
            val engine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = settingsStore,
                logger = logger,
                scope = this,
                httpClient = OkHttpClient(),
                streamResolver = { track, ahead ->
                    resolveOrder += track.id to ahead
                    val idx = track.id.removePrefix("p").toInt()
                    track.copy(localPath = files[idx].absolutePath, codec = "wav")
                },
                sinkFactory = { sr, ch -> NullAudioSink(sr, ch) { _, _ -> LockSupport.parkNanos(4_000_000L) } },
                prefetchStartDelayMs = 30L,
                prefetchRapidSkipDelayMs = 60L,
            )
            try {
                engine.setQueue(tracks, startIndex = 0, play = false)
                delay(160L)
                assertFalse(
                    resolveOrder.any { it.second },
                    "Paused queue must not prefetch upcoming tracks before playback starts",
                )

                engine.resume()
                val deadline = System.currentTimeMillis() + 2_000L
                while (resolveOrder.count { it.second } < 2 && System.currentTimeMillis() < deadline) {
                    delay(15L)
                }
                assertEquals(listOf("p0" to false, "p1" to true, "p2" to true), resolveOrder.toList())
            } finally {
                engine.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }
}
