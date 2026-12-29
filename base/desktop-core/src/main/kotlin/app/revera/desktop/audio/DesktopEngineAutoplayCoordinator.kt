/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.runtime.DesktopAutoplaySessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates proactive prefetching and reactive end-of-queue continuation for autoplay radio.
 * Delegates sliding seed selection and unbounded deduplication to [DesktopAutoplaySessionState]
 * when supplied, enforces single-flight requests, generation safety, and empty-batch retry recovery.
 */
internal class DesktopEngineAutoplayCoordinator(
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val provider: suspend (seedTracks: List<DesktopAudioTrack>, excludeKeys: Set<String>) -> List<DesktopAudioTrack>,
    private val sessionState: DesktopAutoplaySessionState? = null,
    private val prefillThresholdProvider: () -> Int = { DEFAULT_PREFILL_THRESHOLD },
) {
    private val generation = AtomicLong(0L)
    private val stateLock = Any()

    private var activeJob: Job? = null
    private var activeGeneration: Long = -1L
    private var lastPrefillAttemptKey: String? = null
    private var lastJobProducedTracks: Boolean = false
    private var originalQueueCount: Int = 0
    private val coordinatorHistory = LinkedHashMap<String, List<String>>()

    fun currentGeneration(): Long = generation.get()

    fun onQueueChanged(initialQueueSize: Int = 0) {
        val jobToCancel: Job?
        synchronized(stateLock) {
            generation.incrementAndGet()
            lastPrefillAttemptKey = null
            lastJobProducedTracks = false
            originalQueueCount = initialQueueSize.coerceAtLeast(0)
            coordinatorHistory.clear()
            jobToCancel = activeJob
            activeJob = null
            activeGeneration = -1L
        }
        jobToCancel?.cancel()
    }

    /**
     * Proactively fetches similar tracks when upcoming queue depth drops to or below the prefill
     * threshold so Smart Cascade prefetching completes ahead of crossfade/track transitions.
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
        val threshold = prefillThresholdProvider().coerceAtLeast(1)
        if (!autoplayEnabled || repeat != Repeat.OFF || currentTrack.isLive || remainingUpcoming > threshold) {
            return
        }
        val expectedGen = generation.get()
        val trackKey = trackIdentityKey(currentTrack)
        val attemptKey = "$expectedGen|${queueSnapshot.size}|$trackKey"
        synchronized(stateLock) {
            if (activeJob?.isActive == true && activeGeneration == expectedGen) return
            if (lastPrefillAttemptKey == attemptKey) return
            lastPrefillAttemptKey = attemptKey
            lastJobProducedTracks = false
            recordCoordinatorHistoryLocked(queueSnapshot)
            val seeds = selectSeedsLocked(currentTrack, queueSnapshot, currentIndex)
            if (seeds.isEmpty()) return
            val excludeKeys = buildSessionExcludeKeysLocked(queueSnapshot)
            val job = scope.launch {
                val tracks = fetchSafe(seeds, excludeKeys)
                val stillCurrent = generation.get() == expectedGen
                if (tracks.isNotEmpty() && stillCurrent) {
                    synchronized(stateLock) {
                        if (generation.get() == expectedGen) {
                            lastJobProducedTracks = true
                            recordCoordinatorHistoryLocked(tracks)
                        }
                    }
                    sessionState?.registerPlayedOrQueued(tracks)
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
     * Joins an in-flight prefill if one is already running for [expectedGen]; if no job is running
     * or the joined prefill returned empty, fetches synchronously for immediate queue continuation.
     */
    suspend fun awaitOrFetch(
        currentTrack: DesktopAudioTrack,
        currentIndex: Int,
        expectedGen: Long,
        queueSnapshot: List<DesktopAudioTrack>,
    ): List<DesktopAudioTrack> {
        if (currentTrack.isLive) return emptyList()
        val runningJob = synchronized(stateLock) {
            activeJob?.takeIf { it.isActive && activeGeneration == expectedGen }
        }
        if (runningJob != null) {
            runningJob.join()
            val produced = synchronized(stateLock) {
                generation.get() == expectedGen && lastJobProducedTracks
            }
            if (produced) return emptyList()
        }
        if (generation.get() != expectedGen) return emptyList()
        val (seeds, excludeKeys) = synchronized(stateLock) {
            recordCoordinatorHistoryLocked(queueSnapshot)
            selectSeedsLocked(currentTrack, queueSnapshot, currentIndex) to
                buildSessionExcludeKeysLocked(queueSnapshot)
        }
        if (seeds.isEmpty()) return emptyList()
        val fetched = fetchSafe(seeds, excludeKeys)
        if (fetched.isNotEmpty() && generation.get() == expectedGen) {
            synchronized(stateLock) {
                if (generation.get() == expectedGen) {
                    recordCoordinatorHistoryLocked(fetched)
                }
            }
            sessionState?.registerPlayedOrQueued(fetched)
        }
        return fetched
    }

    fun close() {
        onQueueChanged(0)
    }

    private fun selectSeedsLocked(
        currentTrack: DesktopAudioTrack,
        queueSnapshot: List<DesktopAudioTrack>,
        currentIndex: Int,
    ): List<DesktopAudioTrack> {
        val sliding = sessionState?.selectSlidingSeeds(currentTrack, queueSnapshot, MAX_PLAYLIST_SEEDS)
        if (!sliding.isNullOrEmpty()) return sliding
        return selectPlaylistSeeds(queueSnapshot, currentIndex, originalQueueCount)
    }

    private fun recordCoordinatorHistoryLocked(tracks: List<DesktopAudioTrack>) {
        for (track in tracks) {
            if (track.isLive) continue
            val idKey = trackIdentityKey(track)
            if (idKey.isEmpty()) continue
            coordinatorHistory.remove(idKey)
            coordinatorHistory[idKey] = trackKeys(track)
            while (coordinatorHistory.size > MAX_HISTORY_TRACKS) {
                val oldest = coordinatorHistory.keys.firstOrNull() ?: break
                coordinatorHistory.remove(oldest)
            }
        }
    }

    private fun buildSessionExcludeKeysLocked(queueSnapshot: List<DesktopAudioTrack>): Set<String> {
        val out = HashSet<String>(coordinatorHistory.size * 4 + queueSnapshot.size * 4)
        for (keys in coordinatorHistory.values) {
            out.addAll(keys)
        }
        sessionState?.excludeKeysSnapshot(queueSnapshot)?.let { out.addAll(it) }
        for (track in queueSnapshot) {
            out.addAll(trackKeys(track))
        }
        return out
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
        internal const val DEFAULT_PREFILL_THRESHOLD = 3
        internal const val MAX_HISTORY_TRACKS = DesktopAutoplaySessionState.MAX_HISTORY_TRACKS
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

            for (idx in sampleIndices) {
                tryAdd(pool[idx], requireDistinctArtist = true)
            }
            if (selected.size < maxSeeds) {
                val step = (pool.size / (maxSeeds * 2)).coerceAtLeast(1)
                var i = 0
                while (i < pool.size && selected.size < maxSeeds) {
                    tryAdd(pool[i], requireDistinctArtist = true)
                    i += step
                }
            }
            for (idx in sampleIndices) {
                if (selected.size >= maxSeeds) break
                tryAdd(pool[idx], requireDistinctArtist = false)
            }
            return selected
        }

        private fun primaryArtistKey(track: DesktopAudioTrack): String =
            DesktopAutoplaySessionState.trackPrimaryArtistKey(track)

        fun buildExcludeKeys(queue: List<DesktopAudioTrack>): Set<String> {
            val slice = if (queue.size > MAX_HISTORY_TRACKS) queue.takeLast(MAX_HISTORY_TRACKS) else queue
            val out = HashSet<String>(slice.size * 4)
            for (track in slice) {
                out.addAll(trackKeys(track))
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

        internal fun trackKeys(track: DesktopAudioTrack): List<String> =
            DesktopAutoplaySessionState.trackKeys(track)
    }
}
