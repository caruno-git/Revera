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
 * Samples diverse seed tracks across the entire playlist/queue (not just the last song), enforces
 * single-flight network requests, generation safety across queue switches, and strict deduplication.
 */
internal class DesktopEngineAutoplayCoordinator(
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val provider: suspend (seedTracks: List<DesktopAudioTrack>, excludeKeys: Set<String>) -> List<DesktopAudioTrack>,
) {
    private val generation = AtomicLong(0L)
    private val stateLock = Any()

    private var activeJob: Job? = null
    private var activeGeneration: Long = -1L
    private var lastPrefillSeedKey: String? = null
    private var originalQueueCount: Int = 0

    fun currentGeneration(): Long = generation.get()

    fun onQueueChanged(initialQueueSize: Int = 0) {
        val jobToCancel: Job?
        synchronized(stateLock) {
            generation.incrementAndGet()
            lastPrefillSeedKey = null
            originalQueueCount = initialQueueSize.coerceAtLeast(0)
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
        currentTrack: DesktopAudioTrack,
        currentIndex: Int,
        remainingUpcoming: Int,
        repeat: Repeat,
        autoplayEnabled: Boolean,
        queueSnapshot: List<DesktopAudioTrack>,
        onTracksReady: suspend (expectedGeneration: Long, tracks: List<DesktopAudioTrack>) -> Unit,
    ) {
        if (!autoplayEnabled || repeat != Repeat.OFF || currentTrack.isLive || remainingUpcoming > PREFILL_THRESHOLD) {
            return
        }
        val expectedGen = generation.get()
        val seedKey = "$expectedGen|${queueSnapshot.size}|${trackIdentityKey(currentTrack)}"
        synchronized(stateLock) {
            if (activeJob?.isActive == true && activeGeneration == expectedGen) return
            if (lastPrefillSeedKey == seedKey) return
            lastPrefillSeedKey = seedKey
            val seeds = selectPlaylistSeeds(queueSnapshot, currentIndex, originalQueueCount)
            if (seeds.isEmpty()) return
            val excludeKeys = buildExcludeKeys(queueSnapshot)
            val job = scope.launch {
                val tracks = fetchSafe(seeds, excludeKeys)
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
        currentTrack: DesktopAudioTrack,
        currentIndex: Int,
        expectedGen: Long,
        queueSnapshot: List<DesktopAudioTrack>,
    ): List<DesktopAudioTrack> {
        if (currentTrack.isLive) return emptyList()
        val (runningJob, baseSize) = synchronized(stateLock) {
            activeJob?.takeIf { it.isActive && activeGeneration == expectedGen } to originalQueueCount
        }
        if (runningJob != null) {
            runningJob.join()
            return emptyList()
        }
        if (generation.get() != expectedGen) return emptyList()
        val seeds = selectPlaylistSeeds(queueSnapshot, currentIndex, baseSize)
        if (seeds.isEmpty()) return emptyList()
        return fetchSafe(seeds, buildExcludeKeys(queueSnapshot))
    }

    fun close() {
        onQueueChanged(0)
    }

    private suspend fun fetchSafe(
        seeds: List<DesktopAudioTrack>,
        excludeKeys: Set<String>,
    ): List<DesktopAudioTrack> = try {
        provider(seeds, excludeKeys)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "Autoplay recommendation fetch failed: ${e.message}")
        emptyList()
    }

    companion object {
        private const val TAG = "DesktopAutoplay"
        private const val PREFILL_THRESHOLD = 1
        private const val MAX_HISTORY_KEYS = 120
        internal const val MAX_PLAYLIST_SEEDS = 4

        /**
         * Picks up to [maxSeeds] diverse tracks representing the whole playlist/queue instead of
         * relying solely on the final played track. Prefers distinct artists spread across the
         * user's original playlist slice first, then fills any remaining slots with evenly spaced tracks.
         */
        internal fun selectPlaylistSeeds(
            queue: List<DesktopAudioTrack>,
            currentIndex: Int,
            originalQueueCount: Int = 0,
            maxSeeds: Int = MAX_PLAYLIST_SEEDS,
        ): List<DesktopAudioTrack> {
            val nonLive = queue.filterNot { it.isLive }
            if (nonLive.isEmpty()) return emptyList()
            val pool = if (originalQueueCount in 1..queue.size) {
                queue.take(originalQueueCount).filterNot { it.isLive }.ifEmpty { nonLive }
            } else {
                nonLive
            }
            if (pool.size <= maxSeeds) {
                val ordered = ArrayList<DesktopAudioTrack>(pool.size)
                val seenArtists = HashSet<String>()
                // Spread distinct artists across the playlist, not just the last song.
                for (t in pool) {
                    val artistKey = primaryArtistKey(t)
                    if (artistKey.isEmpty() || seenArtists.add(artistKey)) ordered += t
                }
                for (t in pool) {
                    if (t !in ordered) ordered += t
                }
                return ordered.take(maxSeeds)
            }

            val sampleIndices = LinkedHashSet<Int>()
            sampleIndices += 0
            sampleIndices += pool.size / 3
            sampleIndices += (pool.size * 2) / 3
            if (currentIndex in pool.indices) {
                sampleIndices += currentIndex
            } else {
                sampleIndices += pool.lastIndex
            }

            val selected = ArrayList<DesktopAudioTrack>(maxSeeds)
            val seenArtists = HashSet<String>()
            val seenIds = HashSet<String>()

            fun tryAdd(track: DesktopAudioTrack, requireDistinctArtist: Boolean): Boolean {
                if (selected.size >= maxSeeds) return false
                val idKey = trackIdentityKey(track)
                if (idKey in seenIds) return false
                val artistKey = primaryArtistKey(track)
                if (requireDistinctArtist && artistKey.isNotEmpty() && artistKey in seenArtists) return false
                seenIds += idKey
                if (artistKey.isNotEmpty()) seenArtists += artistKey
                selected += track
                return true
            }

            // Pass 1: distinct artists from representative spread points across the playlist.
            for (idx in sampleIndices) {
                tryAdd(pool[idx], requireDistinctArtist = true)
            }
            // Pass 2: scan the full playlist for additional distinct artists if slots remain.
            if (selected.size < maxSeeds) {
                val step = (pool.size / (maxSeeds * 2)).coerceAtLeast(1)
                var i = 0
                while (i < pool.size && selected.size < maxSeeds) {
                    tryAdd(pool[i], requireDistinctArtist = true)
                    i += step
                }
            }
            // Pass 3: fill remaining slots from spread points even if same artist (single-artist album).
            for (idx in sampleIndices) {
                if (selected.size >= maxSeeds) break
                tryAdd(pool[idx], requireDistinctArtist = false)
            }
            return selected
        }

        private fun primaryArtistKey(track: DesktopAudioTrack): String =
            TrackMatchScoring.normalizeText(
                track.artists.firstOrNull()?.takeIf { it.isNotBlank() }
                    ?: track.artist.substringBefore(','),
            )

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
            val normArtist = primaryArtistKey(track)
            if (normTitle.isNotEmpty()) {
                keys += "t:$normArtist|$normTitle"
            }
            return keys
        }
    }
}
