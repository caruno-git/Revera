/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.api.canonicalUri
import com.music.spotui.data.entity.SongsModel
import java.util.Locale
import kotlin.math.abs

/**
 * Thread-safe mobile autoplay session state tracking unbounded session deduplication history,
 * sliding original-anchor + recent-completed seeds, active play-time accumulation,
 * and negative fast-skip feedback penalties (matching Desktop's autoplay session model).
 */
internal class MobileAutoplaySessionState(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    private var contextUri: String? = null
    private val exclusionEntries = LinkedHashMap<String, List<String>>()
    private val exclusionKeyCounts = HashMap<String, Int>()
    private val recentSpotifyIds = ArrayDeque<String>()
    private val recentArtistsRing = ArrayDeque<String>()

    private val originalAnchors = ArrayList<SongsModel>()
    private val recentCompleted = ArrayDeque<SongsModel>()

    private val fastSkippedKeys = HashSet<String>()
    private val artistSkipPenalties = HashMap<String, Double>()
    private val artistConsecutiveSkips = HashMap<String, Int>()
    private val artistTempBlockRemaining = HashMap<String, Int>()
    private val seedSkipPenalties = HashMap<String, Double>()
    private val trackProvenance = LinkedHashMap<String, String>()

    // Active listen observation state (guarded by lock).
    private var observedTrack: SongsModel? = null
    private var observedTrackKey: String? = null
    private var observedActiveMs = 0L
    private var observedLastPosMs = 0L
    private var observedLastDurationMs = 0L
    private var observedLastWallMs = 0L
    private var observedWasPlaying = false
    private var observedEverPlayed = false
    private var observedCompletedRecorded = false
    private var observedSkipRecorded = false

    fun resetForContext(contextUri: String?, anchorTracks: List<SongsModel>, currentIndex: Int = 0) {
        val normalized = normalizeContext(contextUri)
        synchronized(lock) { resetForContextLocked(normalized, anchorTracks, currentIndex) }
    }

    fun mergeContextAnchorsIfActive(contextUri: String?, anchorTracks: List<SongsModel>, currentIndex: Int = 0) {
        val normalized = normalizeContext(contextUri)
        synchronized(lock) {
            if (normalized != null && this.contextUri == normalized) {
                val eligible = anchorTracks.filter(MobileAutoplayKeys::isEligibleTrack)
                if (eligible.isNotEmpty()) {
                    originalAnchors.clear()
                    originalAnchors.addAll(
                        MobileAutoplayKeys.sampleSpreadAnchors(eligible, currentIndex, MAX_ORIGINAL_ANCHORS),
                    )
                    eligible.forEach { registerTrackLocked(it, recordArtistRecency = false) }
                }
            } else {
                resetForContextLocked(normalized, anchorTracks, currentIndex)
            }
        }
    }

    fun registerPlayedOrQueued(tracks: List<SongsModel>) {
        if (tracks.isEmpty()) return
        synchronized(lock) {
            for (track in tracks) {
                if (MobileAutoplayKeys.isEligibleTrack(track)) {
                    registerTrackLocked(track, recordArtistRecency = true)
                }
            }
        }
    }

    fun recordProvenance(recommendedTrack: SongsModel, seedKey: String) {
        val cleanSeed = seedKey.trim()
        if (cleanSeed.isEmpty() || !MobileAutoplayKeys.isEligibleTrack(recommendedTrack)) return
        val trackKey = MobileAutoplayKeys.canonicalSeedKey(recommendedTrack)
        synchronized(lock) {
            trackProvenance.remove(trackKey)
            trackProvenance[trackKey] = cleanSeed
            while (trackProvenance.size > MAX_PROVENANCE_ENTRIES) {
                val oldest = trackProvenance.keys.firstOrNull() ?: break
                trackProvenance.remove(oldest)
            }
        }
    }

    fun onPlaybackObserved(track: SongsModel?, isPlaying: Boolean, isBuffering: Boolean, positionMs: Long, durationMs: Long) {
        val now = clockMs()
        synchronized(lock) {
            val eligible = track?.takeIf(MobileAutoplayKeys::isEligibleTrack)
            val newKey = eligible?.let(MobileAutoplayKeys::canonicalSeedKey)
            if (newKey != observedTrackKey) {
                finalizePreviousLocked()
                beginObservedLocked(eligible, newKey, isPlaying, isBuffering, positionMs, durationMs, now)
                return
            }
            if (eligible == null || newKey == null) return
            accumulateSliceLocked(eligible, isPlaying, isBuffering, positionMs, durationMs, now)
            if (!observedCompletedRecorded && !observedSkipRecorded &&
                MobileAutoplayKeys.isCompletedListen(observedActiveMs, observedLastDurationMs)
            ) {
                observedCompletedRecorded = true
                recordCompletedListenLocked(eligible)
            }
        }
    }

    fun onManualSkip(track: SongsModel?, positionMs: Long, durationMs: Long) {
        val eligible = track?.takeIf(MobileAutoplayKeys::isEligibleTrack) ?: return
        val now = clockMs()
        synchronized(lock) {
            val key = MobileAutoplayKeys.canonicalSeedKey(eligible)
            val sameTrack = key == observedTrackKey
            val activeMs: Long
            val effectiveDur: Long
            if (sameTrack) {
                accumulateSliceLocked(eligible, isPlaying = false, isBuffering = false, positionMs, durationMs, now)
                activeMs = observedActiveMs
                effectiveDur = maxOf(observedLastDurationMs, durationMs, eligible.durationMs.toLong())
            } else {
                activeMs = positionMs.coerceAtLeast(0L)
                effectiveDur = maxOf(durationMs, eligible.durationMs.toLong())
            }
            val alreadyCompleted = sameTrack && observedCompletedRecorded
            if (activeMs < MobileAutoplayKeys.fastSkipThresholdMs(effectiveDur)) {
                if (sameTrack) observedSkipRecorded = true
                recordFastSkipLocked(eligible, activeMs)
            } else if (!alreadyCompleted && MobileAutoplayKeys.isCompletedListen(activeMs, effectiveDur)) {
                if (sameTrack) observedCompletedRecorded = true
                recordCompletedListenLocked(eligible)
            }
        }
    }

    fun recordCompletedListen(track: SongsModel) {
        if (!MobileAutoplayKeys.isEligibleTrack(track)) return
        synchronized(lock) { recordCompletedListenLocked(track) }
    }

    fun recordFastSkip(track: SongsModel, activeListenMs: Long) {
        if (!MobileAutoplayKeys.isEligibleTrack(track)) return
        synchronized(lock) { recordFastSkipLocked(track, activeListenMs) }
    }

    fun selectSlidingSeeds(
        currentTrack: SongsModel?,
        queue: List<SongsModel>,
        maxSeeds: Int = MAX_SLIDING_SEEDS,
    ): List<SongsModel> {
        if (maxSeeds <= 0) return emptyList()
        synchronized(lock) {
            val selected = ArrayList<SongsModel>(maxSeeds)
            val seenTracks = HashSet<String>(maxSeeds * 2)
            val seenArtists = HashSet<String>(maxSeeds * 2)

            fun tryAdd(candidate: SongsModel, requireDistinctArtist: Boolean): Boolean {
                if (selected.size >= maxSeeds || !MobileAutoplayKeys.isEligibleTrack(candidate)) return false
                val tKey = MobileAutoplayKeys.canonicalSeedKey(candidate)
                if (tKey in seenTracks || tKey in fastSkippedKeys) return false
                val artistKey = MobileAutoplayKeys.trackPrimaryArtistKey(candidate)
                if (requireDistinctArtist && artistKey.isNotEmpty() && artistKey in seenArtists) return false
                seenTracks += tKey
                if (artistKey.isNotEmpty()) seenArtists += artistKey
                selected += candidate
                return true
            }

            val eligibleAnchors = rankedEligibleAnchorsLocked()
            val eligibleRecent = recentCompleted.asReversed().filter { cand ->
                val artistKey = MobileAutoplayKeys.trackPrimaryArtistKey(cand)
                MobileAutoplayKeys.canonicalSeedKey(cand) !in fastSkippedKeys &&
                    (artistKey.isEmpty() || !isArtistTemporarilyBlockedLocked(artistKey))
            }

            val anchorQuota = if (eligibleRecent.isEmpty()) maxSeeds else (maxSeeds / 2).coerceAtLeast(1)
            for (anchor in eligibleAnchors) {
                if (selected.size >= anchorQuota) break
                tryAdd(anchor, requireDistinctArtist = true)
            }
            for (recent in eligibleRecent) {
                if (selected.size >= maxSeeds) break
                tryAdd(recent, requireDistinctArtist = true)
            }
            for (anchor in eligibleAnchors) {
                if (selected.size >= maxSeeds) break
                tryAdd(anchor, requireDistinctArtist = true)
            }
            if (selected.size < maxSeeds && currentTrack != null && MobileAutoplayKeys.isEligibleTrack(currentTrack)) {
                val curArtist = MobileAutoplayKeys.trackPrimaryArtistKey(currentTrack)
                if (curArtist.isEmpty() || !isArtistTemporarilyBlockedLocked(curArtist)) {
                    tryAdd(currentTrack, requireDistinctArtist = true)
                }
            }
            if (selected.size < maxSeeds) {
                val spreadQueue = MobileAutoplayKeys.sampleSpreadAnchors(
                    queue.filter(MobileAutoplayKeys::isEligibleTrack),
                    queue.lastIndex,
                    maxSeeds * 2,
                )
                for (qTrack in spreadQueue) {
                    if (selected.size >= maxSeeds) break
                    val qArtist = MobileAutoplayKeys.trackPrimaryArtistKey(qTrack)
                    if (qArtist.isEmpty() || !isArtistTemporarilyBlockedLocked(qArtist)) {
                        tryAdd(qTrack, requireDistinctArtist = true)
                    }
                }
            }
            if (selected.size < maxSeeds) {
                val fallback = buildList {
                    addAll(eligibleAnchors)
                    addAll(eligibleRecent)
                    if (currentTrack != null && MobileAutoplayKeys.isEligibleTrack(currentTrack)) add(currentTrack)
                    addAll(queue.filter(MobileAutoplayKeys::isEligibleTrack))
                }
                for (cand in fallback) {
                    if (selected.size >= maxSeeds) break
                    tryAdd(cand, requireDistinctArtist = false)
                }
            }
            return selected
        }
    }

    fun excludeKeysSnapshot(extraTracks: List<SongsModel> = emptyList()): Set<String> = synchronized(lock) {
        HashSet<String>(exclusionKeyCounts.size + extraTracks.size * 3).apply {
            addAll(exclusionKeyCounts.keys)
            extraTracks.forEach { addAll(MobileAutoplayKeys.trackKeys(it)) }
        }
    }

    fun recentSpotifyTrackIds(limit: Int = MAX_RECENT_SPOTIFY_IDS): List<String> =
        if (limit <= 0) emptyList() else synchronized(lock) { recentSpotifyIds.takeLast(limit) }

    fun artistSkipPenalty(artistName: String): Double {
        val key = MobileAutoplayKeys.primaryArtistKey(artistName)
        return if (key.isEmpty()) 0.0 else synchronized(lock) { artistSkipPenalties[key] ?: 0.0 }
    }

    fun isArtistTemporarilyBlocked(artistName: String): Boolean {
        val key = MobileAutoplayKeys.primaryArtistKey(artistName)
        return if (key.isEmpty()) false else synchronized(lock) { isArtistTemporarilyBlockedLocked(key) }
    }

    fun seedSkipPenalty(seedKey: String): Double {
        val clean = seedKey.trim()
        return if (clean.isEmpty()) 0.0 else synchronized(lock) { seedSkipPenalties[clean] ?: 0.0 }
    }

    fun recentArtists(limit: Int = 6): List<String> =
        if (limit <= 0) emptyList() else synchronized(lock) { recentArtistsRing.takeLast(limit) }

    fun activeContextUri(): String? = synchronized(lock) { contextUri }

    fun clear() = synchronized(lock) { clearLocked() }

    private fun resetForContextLocked(normalizedContext: String?, anchorTracks: List<SongsModel>, currentIndex: Int) {
        clearLocked()
        this.contextUri = normalizedContext
        val eligible = anchorTracks.filter(MobileAutoplayKeys::isEligibleTrack)
        if (eligible.isEmpty()) return
        originalAnchors.addAll(
            MobileAutoplayKeys.sampleSpreadAnchors(eligible, currentIndex, MAX_ORIGINAL_ANCHORS),
        )
        eligible.forEach { registerTrackLocked(it, recordArtistRecency = false) }
        val startIdx = currentIndex.coerceIn(0, anchorTracks.lastIndex)
        for (i in (startIdx - 5).coerceAtLeast(0)..startIdx) {
            val track = anchorTracks[i]
            if (MobileAutoplayKeys.isEligibleTrack(track)) recordRecentArtistLocked(track)
        }
    }

    private fun clearLocked() {
        contextUri = null
        exclusionEntries.clear()
        exclusionKeyCounts.clear()
        recentSpotifyIds.clear()
        recentArtistsRing.clear()
        originalAnchors.clear()
        recentCompleted.clear()
        fastSkippedKeys.clear()
        artistSkipPenalties.clear()
        artistConsecutiveSkips.clear()
        artistTempBlockRemaining.clear()
        seedSkipPenalties.clear()
        trackProvenance.clear()
        observedTrack = null
        observedTrackKey = null
        observedActiveMs = 0L
        observedLastPosMs = 0L
        observedLastDurationMs = 0L
        observedLastWallMs = 0L
        observedWasPlaying = false
        observedEverPlayed = false
        observedCompletedRecorded = false
        observedSkipRecorded = false
    }

    private fun finalizePreviousLocked() {
        val prev = observedTrack ?: return
        if (observedCompletedRecorded || observedSkipRecorded) return
        val dur = observedLastDurationMs
        val nearEnd = dur > 0L &&
            observedLastPosMs >= dur - MobileAutoplayKeys.NEAR_END_MARGIN_MS &&
            observedActiveMs > 0L
        if (nearEnd || MobileAutoplayKeys.isCompletedListen(observedActiveMs, dur)) {
            recordCompletedListenLocked(prev)
        } else if (observedEverPlayed &&
            dur > MobileAutoplayKeys.IMPLICIT_SKIP_MIN_DURATION_MS &&
            observedActiveMs < MobileAutoplayKeys.FAST_SKIP_MAX_MS &&
            observedLastPosMs < dur - MobileAutoplayKeys.IMPLICIT_SKIP_END_MARGIN_MS
        ) {
            recordFastSkipLocked(prev, observedActiveMs)
        }
    }

    private fun beginObservedLocked(
        track: SongsModel?,
        key: String?,
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        durationMs: Long,
        nowMs: Long,
    ) {
        observedTrack = track
        observedTrackKey = key
        observedActiveMs = 0L
        observedLastPosMs = positionMs.coerceAtLeast(0L)
        observedLastDurationMs = if (track != null) maxOf(durationMs, track.durationMs.toLong()) else 0L
        observedLastWallMs = nowMs
        val playingNow = track != null && isPlaying && !isBuffering
        observedWasPlaying = playingNow
        observedEverPlayed = playingNow
        observedCompletedRecorded = false
        observedSkipRecorded = false
        if (track != null) registerTrackLocked(track, recordArtistRecency = true)
    }

    private fun accumulateSliceLocked(
        track: SongsModel,
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        durationMs: Long,
        nowMs: Long,
    ) {
        val pos = positionMs.coerceAtLeast(0L)
        val wallDelta = (nowMs - observedLastWallMs).coerceAtLeast(0L)
        val posDelta = pos - observedLastPosMs
        if (observedWasPlaying && wallDelta > 0L) {
            val expectedMax = wallDelta + MobileAutoplayKeys.SEEK_JUMP_TOLERANCE_MS
            val slice = when {
                posDelta in 0L..expectedMax -> minOf(posDelta, wallDelta + 500L)
                abs(posDelta) <= 250L -> 0L
                else -> 0L
            }
            observedActiveMs += slice.coerceAtLeast(0L)
        }
        observedLastPosMs = pos
        observedLastDurationMs = maxOf(observedLastDurationMs, durationMs, track.durationMs.toLong())
        observedLastWallMs = nowMs
        val playingNow = isPlaying && !isBuffering
        observedWasPlaying = playingNow
        if (playingNow) observedEverPlayed = true
    }

    private fun recordCompletedListenLocked(track: SongsModel) {
        registerTrackLocked(track, recordArtistRecency = true)
        val trackKey = MobileAutoplayKeys.canonicalSeedKey(track)
        fastSkippedKeys.remove(trackKey)
        recentCompleted.removeAll { MobileAutoplayKeys.canonicalSeedKey(it) == trackKey }
        recentCompleted.addLast(track)
        while (recentCompleted.size > MAX_RECENT_COMPLETED) recentCompleted.removeFirst()

        val artistKey = MobileAutoplayKeys.trackPrimaryArtistKey(track)
        if (artistKey.isNotEmpty()) artistConsecutiveSkips.remove(artistKey)
        decayPenaltiesLocked(artistSkipPenalties)
        decayPenaltiesLocked(seedSkipPenalties)
        val iter = artistTempBlockRemaining.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val next = entry.value - 1
            if (next <= 0) iter.remove() else entry.setValue(next)
        }
    }

    private fun recordFastSkipLocked(track: SongsModel, activeListenMs: Long) {
        registerTrackLocked(track, recordArtistRecency = true)
        val trackKey = MobileAutoplayKeys.canonicalSeedKey(track)
        fastSkippedKeys += trackKey
        recentCompleted.removeAll { MobileAutoplayKeys.canonicalSeedKey(it) == trackKey }

        val artistKey = MobileAutoplayKeys.trackPrimaryArtistKey(track)
        if (artistKey.isNotEmpty()) {
            val delta = if (activeListenMs < HARD_SKIP_MS) HARD_SKIP_PENALTY else SOFT_SKIP_PENALTY
            artistSkipPenalties[artistKey] = (artistSkipPenalties[artistKey] ?: 0.0) + delta
            val consecutive = (artistConsecutiveSkips[artistKey] ?: 0) + 1
            artistConsecutiveSkips[artistKey] = consecutive
            if (consecutive >= CONSECUTIVE_SKIP_BLOCK_THRESHOLD) {
                artistTempBlockRemaining[artistKey] = TEMP_ARTIST_BLOCK_TTL
            }
        }
        val originSeed = trackProvenance[trackKey]
        if (!originSeed.isNullOrBlank()) {
            seedSkipPenalties[originSeed] = (seedSkipPenalties[originSeed] ?: 0.0) + SEED_SKIP_PENALTY
        }
    }

    private fun registerTrackLocked(track: SongsModel, recordArtistRecency: Boolean) {
        val canonical = MobileAutoplayKeys.canonicalSeedKey(track)
        val keys = MobileAutoplayKeys.trackKeys(track)
        exclusionEntries.remove(canonical)?.let(::decrementKeyCountsLocked)
        exclusionEntries[canonical] = keys
        keys.forEach { exclusionKeyCounts[it] = (exclusionKeyCounts[it] ?: 0) + 1 }
        while (exclusionEntries.size > MAX_HISTORY_TRACKS) {
            val oldest = exclusionEntries.keys.firstOrNull() ?: break
            exclusionEntries.remove(oldest)?.let(::decrementKeyCountsLocked)
        }
        val spotifyId = MobileAutoplayKeys.spotifyIdOf(track)
        if (spotifyId != null) {
            recentSpotifyIds.remove(spotifyId)
            recentSpotifyIds.addLast(spotifyId)
            while (recentSpotifyIds.size > MAX_RECENT_SPOTIFY_IDS) recentSpotifyIds.removeFirst()
        }
        if (recordArtistRecency) recordRecentArtistLocked(track)
    }

    private fun decrementKeyCountsLocked(keys: List<String>) {
        for (k in keys) {
            val count = (exclusionKeyCounts[k] ?: 1) - 1
            if (count <= 0) exclusionKeyCounts.remove(k) else exclusionKeyCounts[k] = count
        }
    }

    private fun recordRecentArtistLocked(track: SongsModel) {
        val artistKey = MobileAutoplayKeys.trackPrimaryArtistKey(track)
        if (artistKey.isEmpty()) return
        recentArtistsRing.addLast(artistKey)
        while (recentArtistsRing.size > MAX_RECENT_ARTISTS) recentArtistsRing.removeFirst()
    }

    private fun rankedEligibleAnchorsLocked(): List<SongsModel> {
        if (originalAnchors.isEmpty()) return emptyList()
        val nonBlocked = originalAnchors.filter { anchor ->
            val artistKey = MobileAutoplayKeys.trackPrimaryArtistKey(anchor)
            MobileAutoplayKeys.canonicalSeedKey(anchor) !in fastSkippedKeys &&
                (artistKey.isEmpty() || !isArtistTemporarilyBlockedLocked(artistKey))
        }
        return nonBlocked.sortedBy { anchor ->
            seedSkipPenalties[MobileAutoplayKeys.canonicalSeedKey(anchor)] ?: 0.0
        }
    }

    private fun isArtistTemporarilyBlockedLocked(artistKey: String): Boolean =
        (artistTempBlockRemaining[artistKey] ?: 0) > 0

    private fun decayPenaltiesLocked(map: MutableMap<String, Double>) {
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val decayed = entry.value * PENALTY_DECAY_FACTOR
            if (decayed < MIN_PENALTY_EPSILON) iter.remove() else entry.setValue(decayed)
        }
    }

    private fun normalizeContext(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("spotify:station:") }?.let(::canonicalUri)

    companion object {
        const val MAX_HISTORY_TRACKS = 500
        const val MAX_ORIGINAL_ANCHORS = 8
        const val MAX_RECENT_COMPLETED = 8
        const val MAX_SLIDING_SEEDS = 4
        const val MAX_RECENT_SPOTIFY_IDS = 40
        private const val MAX_RECENT_ARTISTS = 12
        private const val MAX_PROVENANCE_ENTRIES = 500
        private const val HARD_SKIP_MS = 10_000L
        private const val HARD_SKIP_PENALTY = 1.0
        private const val SOFT_SKIP_PENALTY = 0.5
        private const val SEED_SKIP_PENALTY = 0.4
        private const val CONSECUTIVE_SKIP_BLOCK_THRESHOLD = 2
        private const val TEMP_ARTIST_BLOCK_TTL = 15
        private const val PENALTY_DECAY_FACTOR = 0.85
        private const val MIN_PENALTY_EPSILON = 0.05
    }
}
