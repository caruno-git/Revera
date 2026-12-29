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
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

    @Test
    fun streamCacheEnforcesLruByteCapAndCleansStaleTempFiles() {
        assertEquals(256L * 1024L * 1024L, DesktopStreamCache.DEFAULT_MAX_BYTES)
        val workDir = AudioTestFixtures.createTempWorkDir("revera-stream-cache")
        try {
            val clock = AtomicLong(2_000_000L)
            val staleAgeMs = 15L * 60L * 1000L

            // Pre-seed a stale .tmp file (> 15 min old) and an active recent .tmp file.
            val staleTmpOnInit = File(workDir, "orphan_init.mp3.tmp").apply {
                writeBytes(ByteArray(128) { 1 })
                setLastModified(clock.get() - staleAgeMs - 5_000L)
            }
            val freshTmp = File(workDir, "active_download.mp3.tmp").apply {
                writeBytes(ByteArray(128) { 2 })
                setLastModified(clock.get() - 30_000L)
            }

            val cache = DesktopStreamCache(
                cacheDir = workDir,
                maxBytes = 10_000L,
                staleTempMaxAgeMs = staleAgeMs,
                clockMs = { clock.get() },
            )
            assertFalse(staleTmpOnInit.exists(), "Expected init to clean up stale .tmp file")
            assertTrue(freshTmp.exists(), "Expected init to preserve active recent .tmp file")

            val payload = ByteArray(4_000) { (it and 0x7F).toByte() }
            cache.putBytes("track:1", payload, "mp3")
            clock.addAndGet(1_000L)
            cache.putBytes("track:2", payload, "mp3")
            assertEquals(8_000L, cache.totalSizeBytes())

            // Touch track:1 so track:2 becomes the least-recently-used entry.
            clock.addAndGet(1_000L)
            assertNotNull(cache.get("track:1", "mp3"))

            // Plant another stale .tmp file and commit track:3 (12,000 > 10,000) -> evicts track:2 and stale .tmp.
            val staleTmpDuringEvict = File(workDir, "abandoned_evict.flac.tmp").apply {
                writeBytes(ByteArray(256) { 3 })
                setLastModified(clock.get() - staleAgeMs - 1_000L)
            }
            clock.addAndGet(1_000L)
            cache.putBytes("track:3", payload, "mp3")

            assertNull(cache.get("track:2", "mp3"), "Expected LRU entry track:2 to be evicted")
            assertNotNull(cache.get("track:1", "mp3"), "Expected touched entry track:1 to remain cached")
            assertNotNull(cache.get("track:3", "mp3"), "Expected newest entry track:3 to remain cached")
            assertEquals(8_000L, cache.totalSizeBytes())
            assertFalse(staleTmpDuringEvict.exists(), "Expected eviction to purge stale .tmp file")
            assertTrue(freshTmp.exists(), "Expected active .tmp file to remain untouched while fresh")

            // Advance clock past staleAgeMs and trigger eviction check -> freshTmp is now stale and purged.
            clock.addAndGet(staleAgeMs + 10_000L)
            cache.evictIfNeeded()
            assertFalse(freshTmp.exists(), "Expected aged .tmp file to be purged after exceeding max age")
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun prefetcherDeduplicatesRepeatedTrackIdsAndCancelsInFlightHttpOnRapidSkip() = runBlocking {
        val workDir = AudioTestFixtures.createTempWorkDir("revera-prefetch-cancel")
        val wavBytes = AudioTestFixtures.buildWavBytes(44_100, 2, 4_410)
        val server = CancellableStreamTestServer(wavBytes)
        try {
            val paths = AudioTestFixtures.createPaths(workDir)
            val logger = AudioTestFixtures.FakeLogger()
            val cache = DesktopStreamCache(paths.streamCacheDir, maxBytes = 8L * 1024L * 1024L)
            val httpClient = OkHttpClient.Builder().build()
            val mediaSource = StreamMediaSource(httpClient, cache)
            val settingsStore = AudioTestFixtures.FakeSettingsStore(
                DesktopSettings(prefetchDepth = 3, dataSaverEnabled = false),
            )

            val resolverCounts = ConcurrentHashMap<String, AtomicInteger>()
            val prefetcher = DesktopQueuePrefetcher(
                settingsStore = settingsStore,
                streamSource = mediaSource,
                streamResolver = { track, _ ->
                    resolverCounts.computeIfAbsent(track.id) { AtomicInteger(0) }.incrementAndGet()
                    track
                },
                logger = logger,
                scope = this,
            )

            fun remoteTrack(id: String, path: String): DesktopAudioTrack = DesktopAudioTrack(
                id = id,
                uri = "spotify:track:$id",
                title = "Track $id",
                artist = "Artist",
                source = DesktopTrackSource.EXTENSION,
                sourceExtensionId = "ext-primary",
                streamUrl = "http://127.0.0.1:${server.port}/$path",
                codec = "wav",
            )

            val t0 = remoteTrack("t0", "fast_0.wav")
            val dup = remoteTrack("dup", "slow_dup.wav")
            val t2 = remoteTrack("t2", "fast_2.wav")
            val t3 = remoteTrack("t3", "fast_3.wav")
            val t4 = remoteTrack("t4", "fast_4.wav")

            // Queue contains duplicate 'dup' entries inside the 3-track lookahead window after index 0.
            val queue = listOf(t0, dup, dup, t2, t3, t4)

            val linearTargets = prefetcher.selectUpcomingTracks(queue, currentIndex = 0, depth = 3)
            assertEquals(listOf("dup", "t2"), linearTargets.map { it.id })

            val shuffledTargets = prefetcher.selectUpcomingTracks(
                queue = queue,
                currentIndex = 0,
                depth = 3,
                shuffleOrder = listOf(0, 1, 2, 3, 4, 5),
            )
            assertEquals(listOf("dup", "t2"), shuffledTargets.map { it.id })

            // Start prefetch at index 0: 'dup' enters slow streaming HTTP response, 't2' completes immediately.
            prefetcher.prefetchUpcoming(queue, currentIndex = 0)
            assertTrue(server.slowStreamStarted.await(2, TimeUnit.SECONDS), "Expected slow HTTP stream for 'dup' to start")
            waitUntil { prefetcher.peek("t2") != null }

            assertEquals(1, resolverCounts["dup"]?.get(), "Duplicate track.id in lookahead must resolve only once")
            assertEquals(1, server.requestCounts["/slow_dup.wav"]?.get(), "Duplicate track.id must issue only one HTTP call")

            // Rapidly skip ahead to index 3 (t2) so 'dup' leaves lookahead and its OkHttp Call is cancelled immediately.
            val skipStartNs = System.nanoTime()
            prefetcher.prefetchUpcoming(queue, currentIndex = 3)
            assertTrue(
                server.slowStreamDisconnected.await(1, TimeUnit.SECONDS),
                "Expected in-flight OkHttp stream to disconnect immediately on rapid track skip",
            )
            waitUntil { prefetcher.activeJobCount() == 0 && prefetcher.peek("t3") != null && prefetcher.peek("t4") != null }
            val cancelElapsedMs = (System.nanoTime() - skipStartNs) / 1_000_000L

            assertTrue(cancelElapsedMs < 1_500L, "Cancellation took too long (${cancelElapsedMs}ms)")
            assertNull(prefetcher.peek("dup"))
            assertFalse(
                prefetcher.isSourceOnCooldown("ext-primary"),
                "Cancelled prefetch must not penalize source with failure cooldown",
            )
            val leftoverTemps = paths.streamCacheDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue(leftoverTemps.isEmpty(), "Cancelled download must clean up partial .tmp files")

            prefetcher.close()
        } finally {
            server.close()
            workDir.deleteRecursively()
        }
    }

    private class CancellableStreamTestServer(
        private val fastWavBytes: ByteArray,
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val pool = Executors.newCachedThreadPool { r ->
            Thread(r, "prefetch-cancel-test-server").apply { isDaemon = true }
        }
        val port: Int = serverSocket.localPort
        val requestCounts = ConcurrentHashMap<String, AtomicInteger>()
        val slowStreamStarted = CountDownLatch(1)
        val slowStreamDisconnected = CountDownLatch(1)
        private val activeSockets = CopyOnWriteArrayList<java.net.Socket>()

        init {
            pool.execute {
                while (running.get()) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    activeSockets += client
                    pool.execute {
                        try {
                            handleClient(client)
                        } finally {
                            activeSockets -= client
                        }
                    }
                }
            }
        }

        private fun handleClient(client: java.net.Socket) {
            client.use { socket ->
                val input = socket.getInputStream()
                val reader = input.bufferedReader(Charsets.US_ASCII)
                val reqLine = reader.readLine().orEmpty()
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                }
                val path = reqLine.split(' ').getOrNull(1).orEmpty()
                requestCounts.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                val out = socket.getOutputStream()

                if (path == "/slow_dup.wav") {
                    val declaredLen = fastWavBytes.size * 8
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: audio/wav\r\n" +
                        "Content-Length: $declaredLen\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray(Charsets.US_ASCII))
                    out.write(fastWavBytes, 0, minOf(512, fastWavBytes.size))
                    out.flush()
                    slowStreamStarted.countDown()

                    // Block on client socket read until OkHttp Call.cancel() closes/resets the connection.
                    socket.soTimeout = 4_000
                    try {
                        while (running.get()) {
                            if (input.read() < 0) break
                        }
                    } catch (_: IOException) {
                        // Client cancelled OkHttp Call and reset/closed the socket.
                    } finally {
                        slowStreamDisconnected.countDown()
                    }
                } else {
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: audio/wav\r\n" +
                        "Content-Length: ${fastWavBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray(Charsets.US_ASCII))
                    out.write(fastWavBytes)
                    out.flush()
                }
            }
        }

        override fun close() {
            running.set(false)
            for (s in activeSockets) {
                try {
                    s.close()
                } catch (_: IOException) {
                    // Already closed.
                }
            }
            try {
                serverSocket.close()
            } catch (_: IOException) {
                // Socket already closed.
            }
            pool.shutdownNow()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15)
        }
    }
}
