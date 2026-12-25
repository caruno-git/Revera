/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.automix.MixPlan
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

class DesktopCrossfadeAndPrefetchTest {
    @Test
    fun equalPowerCrossfadePreservesConstantEnergy() {
        val steps = 20
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val (outGain, inGain) = DesktopCrossfadeMixer.equalPowerGains(t)
            val energy = outGain * outGain + inGain * inGain
            assertEquals(1.0f, energy, 1e-4f, "Equal-power sum of squares must equal 1 at t=$t")
        }

        val mixer = DesktopCrossfadeMixer()
        val frames = 2048
        val deckA = AudioTestFixtures.sineStereo(44_100, frames, 440.0, 440.0, 0.5f)
        val deckB = AudioTestFixtures.sineStereo(44_100, frames, 773.0, 773.0, 0.5f)
        val out = FloatArray(frames * 2)

        val mixed = mixer.mixBuffers(out, deckA, frames, deckB, frames, 44_100, 2, 0.5f, plan = null)
        assertEquals(frames, mixed)
        val dryRms = AudioTestFixtures.rms(deckA, frames, 2)
        val midRms = AudioTestFixtures.rms(out, frames, 2)
        assertEquals(dryRms, midRms, 0.04, "Uncorrelated equal-power midpoint mix should match single-deck RMS")
    }

    @Test
    fun autoMixPlanAppliesBassSwapAndBoundedLevels() {
        val plan = MixPlan(
            style = MixPlan.Style.BLEND,
            exitA = 120.0,
            entryB = 0.0,
            length = 8.0,
            speedB = 1.0,
            beats = 16,
            swapAt = 0.5,
            beatShare = 0.0625,
            matchB = 1.0,
            restoreSec = 0.0,
            note = "Test 4-bar blend",
        )

        val levelsEarly = plan.levels(0.2)
        val levelsLate = plan.levels(0.8)
        assertTrue(levelsEarly.lowB < -20.0, "Expected incoming bass cut before swapAt")
        assertTrue(levelsLate.lowB > -1.0, "Expected incoming bass restored after swapAt")
        assertTrue(levelsLate.lowA < -20.0, "Expected outgoing bass cut after swapAt")

        val mixer = DesktopCrossfadeMixer()
        val frames = 4096
        val silenceA = FloatArray(frames * 2)
        val subBassB = AudioTestFixtures.sineStereo(44_100, frames, 60.0, 60.0, 0.6f)
        val outEarly = FloatArray(frames * 2)
        val outLate = FloatArray(frames * 2)

        mixer.mixBuffers(outEarly, silenceA, frames, subBassB, frames, 44_100, 2, 0.25f, plan)
        mixer.reset()
        mixer.mixBuffers(outLate, silenceA, frames, subBassB, frames, 44_100, 2, 0.85f, plan)

        val earlyBassRms = AudioTestFixtures.rms(outEarly, frames, 2)
        val lateBassRms = AudioTestFixtures.rms(outLate, frames, 2)
        assertTrue(
            lateBassRms > earlyBassRms * 2.5,
            "Expected bass swap to boost 60 Hz incoming deck after swapAt (early=$earlyBassRms, late=$lateBassRms)",
        )
        assertTrue(outLate.maxOf { abs(it) } <= 0.9886f + 1e-4f)
    }

    @Test
    fun prefetcherRespectsDepthDataSaverTtlAndFailureCooldown() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-prefetch")
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val logger = AudioTestFixtures.FakeLogger()
            val cache = DesktopStreamCache(paths.streamCacheDir, maxBytes = 1024 * 1024)
            val mediaSource = StreamMediaSource(OkHttpClient(), cache)

            // Create 5 local WAV tracks so prefetching doesn't hit the network.
            val wavBytes = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410)
            val tracks = (0..4).map { idx ->
                val f = java.io.File(workDir, "track_$idx.wav")
                f.writeBytes(wavBytes)
                DesktopAudioTrack(
                    id = "t$idx",
                    uri = "spotify:track:t$idx",
                    title = "Track $idx",
                    artist = "Artist",
                    source = DesktopTrackSource.EXTENSION,
                    sourceExtensionId = "ext-primary",
                    localPath = f.absolutePath,
                )
            }

            // 1. Verify prefetchDepth 1..3 resolves exact count with ahead = true.
            val resolvedIds = CopyOnWriteArrayList<Pair<String, Boolean>>()
            val fakeClock = AtomicLong(10_000L)
            val settingsStore = AudioTestFixtures.FakeSettingsStore(
                DesktopSettings(prefetchDepth = 2, dataSaverEnabled = false),
            )
            val prefetcher = DesktopQueuePrefetcher(
                settingsStore = settingsStore,
                streamSource = mediaSource,
                streamResolver = { track, ahead ->
                    resolvedIds += track.id to ahead
                    track
                },
                logger = logger,
                scope = this,
                defaultTtlMs = 5_000L,
                failureCooldownMs = 30_000L,
                nowMs = { fakeClock.get() },
            )

            prefetcher.prefetchUpcoming(tracks, currentIndex = 0)
            waitUntil { prefetcher.prefetchedCount() == 2 }
            assertEquals(listOf("t1" to true, "t2" to true), resolvedIds.sortedBy { it.first })
            assertNotNull(prefetcher.peek("t1"))
            assertNotNull(prefetcher.peek("t2"))
            assertNull(prefetcher.peek("t3"))

            // Increase depth to 3 -> t3 gets prefetched without re-fetching t1/t2.
            settingsStore.update { it.copy(prefetchDepth = 3) }
            prefetcher.prefetchUpcoming(tracks, currentIndex = 0)
            waitUntil { prefetcher.prefetchedCount() == 3 }
            assertNotNull(prefetcher.peek("t3"))
            assertEquals(3, resolvedIds.size)

            // 2. Verify TTL expiry evicts entries once clock advances past expiresAtMs.
            fakeClock.addAndGet(6_000L)
            assertNull(prefetcher.peek("t1"))
            assertEquals(0, prefetcher.prefetchedCount())

            // 3. Verify Data Saver blocks all prefetching.
            resolvedIds.clear()
            settingsStore.update { it.copy(dataSaverEnabled = true, prefetchDepth = 3) }
            prefetcher.prefetchUpcoming(tracks, currentIndex = 0)
            delay(80)
            assertEquals(0, resolvedIds.size)
            assertEquals(0, prefetcher.prefetchedCount())
            prefetcher.close()

            // 4. Verify per-source failure cooldown suppresses immediate retries until cooldown expires.
            val failAttempts = AtomicInteger(0)
            val cooldownStore = AudioTestFixtures.FakeSettingsStore(
                DesktopSettings(prefetchDepth = 1, dataSaverEnabled = false),
            )
            val failPrefetcher = DesktopQueuePrefetcher(
                settingsStore = cooldownStore,
                streamSource = mediaSource,
                streamResolver = { track, _ ->
                    val attempt = failAttempts.incrementAndGet()
                    if (attempt == 1) {
                        throw IOException("Simulated upstream 503")
                    }
                    track
                },
                logger = logger,
                scope = this,
                defaultTtlMs = 5_000L,
                failureCooldownMs = 30_000L,
                nowMs = { fakeClock.get() },
            )
            failPrefetcher.prefetchUpcoming(tracks, currentIndex = 0)
            waitUntil { failPrefetcher.isSourceOnCooldown("ext-primary") }
            assertEquals(1, failAttempts.get())

            // Retry while on cooldown -> skipped.
            failPrefetcher.prefetchUpcoming(tracks, currentIndex = 0)
            delay(60)
            assertEquals(1, failAttempts.get())

            // Advance past cooldown -> succeeds on retry.
            fakeClock.addAndGet(31_000L)
            assertFalse(failPrefetcher.isSourceOnCooldown("ext-primary"))
            failPrefetcher.prefetchUpcoming(tracks, currentIndex = 0)
            waitUntil { failPrefetcher.prefetchedCount() == 1 }
            assertEquals(2, failAttempts.get())
            failPrefetcher.close()
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun dashFlacRemuxerParsesMpdAndRemuxesBoxes() {
        val mpd = """
            <MPD>
              <Period>
                <AdaptationSet>
                  <Representation>
                    <SegmentTemplate initialization="https://cdn.example/init.mp4" media="https://cdn.example/seg_${'$'}Number${'$'}.m4s" startNumber="1">
                      <SegmentTimeline>
                        <S d="4000" r="2"/>
                      </SegmentTimeline>
                    </SegmentTemplate>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val encoded = "data:application/dash+xml;base64," +
            java.util.Base64.getEncoder().encodeToString(mpd.toByteArray(Charsets.UTF_8))
        val plan = DashFlacRemuxer.parseMpd(encoded)
        assertNotNull(plan)
        val parsed = plan ?: return
        assertEquals("https://cdn.example/init.mp4", parsed.initUrl)
        assertEquals(3, parsed.segmentUrls.size)
        assertEquals("https://cdn.example/seg_3.m4s", parsed.segmentUrls[2])

        // Build synthetic init with dfLa + 4-byte STREAMINFO and segment with mdat payload.
        val init = ByteArray(20)
        init[4] = 'd'.code.toByte()
        init[5] = 'f'.code.toByte()
        init[6] = 'L'.code.toByte()
        init[7] = 'a'.code.toByte()
        init[15] = 4
        init[16] = 0x11
        init[17] = 0x22
        init[18] = 0x33
        init[19] = 0x44

        val seg = byteArrayOf(
            0, 0, 0, 12,
            'm'.code.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(),
            0x7A, 0x7B, 0x7C, 0x7D,
        )
        val flac = DashFlacRemuxer.remuxSegmentsToBytes(init, listOf(seg))
        assertEquals("fLaC", String(flac, 0, 4, Charsets.US_ASCII))
        assertEquals(0x80.toByte(), flac[4])
        assertEquals(0x11.toByte(), flac[8])
        assertEquals(0x7A.toByte(), flac[12])
        assertEquals(16, flac.size)
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15)
        }
    }
}
