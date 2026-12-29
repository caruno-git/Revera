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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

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
}
