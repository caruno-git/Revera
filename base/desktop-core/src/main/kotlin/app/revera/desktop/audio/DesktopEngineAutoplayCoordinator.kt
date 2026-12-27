/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates proactive prefetching and reactive end-of-queue continuation for autoplay radio.
 * Ensures single-flight network requests, generation safety across queue switches, and strict
 * deduplication against recently queued tracks.
 */
internal class DesktopEngineAutoplayCoordinator(
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val provider: suspend (seedTrack: DesktopAudioTrack, excludeKeys: Set<String>) -> List<DesktopAudioTrack>,
) {
    private val generation = AtomicLong(0L)
    private val stateLock = Any()

    private var activeJob: Job? = null
    private var activeGeneration: Long = -1L
    private var lastPrefillSeedKey: String? = null

    fun currentGeneration(): Long = generation.get()

    fun onQueueChanged() {
        val jobToCancel: Job?
        synchronized(stateLock) {
            generation.incrementAndGet()
            lastPrefillSeedKey = null
            jobToCancel = activeJob
            activeJob = null
            activeGeneration = -1L
        }
        jobToCancel?.cancel()
    }

    /**
     * Proactively fetches similar tracks once the queue reaches its last track (or second-to-last)
     * so upcoming recommendations appear in the queue and prefetch ahead of the track ending.
     */
    fun maybePrefill(
        seedTrack: DesktopAudioTrack,
        remainingUpcoming: Int,
        repeat: Repeat,
        autoplayEnabled: Boolean,
        queueSnapshot: List<DesktopAudioTrack>,
        onTracksReady: suspend (expectedGeneration: Long, tracks: List<DesktopAudioTrack>) -> Unit,
    ) {
        if (!autoplayEnabled || repeat != Repeat.OFF || seedTrack.isLive || remainingUpcoming > PREFILL_THRESHOLD) {
            return
        }
        val expectedGen = generation.get()
        val seedKey = "$expectedGen|${trackIdentityKey(seedTrack)}"
        synchronized(stateLock) {
            if (activeJob?.isActive == true && activeGeneration == expectedGen) return
            if (lastPrefillSeedKey == seedKey) return
            lastPrefillSeedKey = seedKey
            val excludeKeys = buildExcludeKeys(queueSnapshot)
            val job = scope.launch {
                val tracks = fetchSafe(seedTrack, excludeKeys)
                if (tracks.isNotEmpty() && generation.get() == expectedGen) {
                    onTracksReady(expectedGen, tracks)
                }
            }
            activeJob = job
            activeGeneration = expectedGen
            job.invokeOnCompletion {
                synchronized(stateLock) {
                    if (activeJob === job) {
                        activeJob = null
                    }
                }
            }
        }
    }

    /**
     * Joins an in-flight prefill if one is already running for [expectedGen]; otherwise fetches
     * recommendations synchronously (outside the engine mutex) for immediate queue-end continuation.
     */
    suspend fun awaitOrFetch(
        seedTrack: DesktopAudioTrack,
        expectedGen: Long,
        queueSnapshot: List<DesktopAudioTrack>,
    ): List<DesktopAudioTrack> {
        if (seedTrack.isLive) return emptyList()
        val runningJob = synchronized(stateLock) {
            activeJob?.takeIf { it.isActive && activeGeneration == expectedGen }
        }
        if (runningJob != null) {
            runningJob.join()
            return emptyList()
        }
        if (generation.get() != expectedGen) return emptyList()
        return fetchSafe(seedTrack, buildExcludeKeys(queueSnapshot))
    }

    fun close() {
        onQueueChanged()
    }

    private suspend fun fetchSafe(
        seedTrack: DesktopAudioTrack,
        excludeKeys: Set<String>,
    ): List<DesktopAudioTrack> = try {
        provider(seedTrack, excludeKeys)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "Autoplay recommendation fetch failed for '${seedTrack.title}': ${e.message}")
        emptyList()
    }

    companion object {
        private const val TAG = "DesktopAutoplay"
        private const val PREFILL_THRESHOLD = 1
        private const val MAX_HISTORY_KEYS = 120

        fun buildExcludeKeys(queue: List<DesktopAudioTrack>): Set<String> {
            val out = HashSet<String>(queue.size * 3)
            for (track in queue.takeLast(MAX_HISTORY_KEYS)) {
                addTrackKeys(out, track)
            }
            return out
        }

        fun filterFresh(
            candidates: List<DesktopAudioTrack>,
            existingQueue: List<DesktopAudioTrack>,
        ): List<DesktopAudioTrack> {
            if (candidates.isEmpty()) return emptyList()
            val seen = buildExcludeKeys(existingQueue).toMutableSet()
            val fresh = ArrayList<DesktopAudioTrack>(candidates.size)
            for (cand in candidates) {
                if (cand.title.isBlank() || cand.isLive) continue
                val keys = trackKeys(cand)
                if (keys.any { it in seen }) continue
                seen.addAll(keys)
                fresh += cand
            }
            return fresh
        }

        fun trackIdentityKey(track: DesktopAudioTrack): String =
            track.uri.ifBlank { track.id }.lowercase(Locale.ROOT)

        private fun addTrackKeys(target: MutableSet<String>, track: DesktopAudioTrack) {
            target.addAll(trackKeys(track))
        }

        private fun trackKeys(track: DesktopAudioTrack): List<String> {
            val keys = ArrayList<String>(3)
            track.uri.trim().takeIf { it.isNotEmpty() }?.let { keys += "u:${it.lowercase(Locale.ROOT)}" }
            track.id.trim().takeIf { it.isNotEmpty() }?.let { keys += "i:${it.lowercase(Locale.ROOT)}" }
            val normTitle = TrackMatchScoring.normalizeText(track.title)
            val normArtist = TrackMatchScoring.normalizeText(
                track.artists.firstOrNull()?.takeIf { it.isNotBlank() }
                    ?: track.artist.substringBefore(','),
            )
            if (normTitle.isNotEmpty()) {
                keys += "t:$normArtist|$normTitle"
            }
            return keys
        }
    }
}
