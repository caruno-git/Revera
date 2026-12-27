/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.canonicalUri
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackState

/**
 * Thread-safe autoplay session state tracking unbounded session deduplication history,
 * sliding original-anchor + recent-completed seeds, active play-time accumulation,
 * and negative fast-skip feedback penalties.
 */
class DesktopAutoplaySessionState(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    private var contextUri: String? = null
    private val exclusionEntries = LinkedHashMap<String, List<String>>()
    private val exclusionKeyCounts = HashMap<String, Int>()
    private val recentSpotifyIds = ArrayDeque<String>()
    private val recentArtistsRing = ArrayDeque<String>()

    private val originalAnchors = ArrayList<DesktopAudioTrack>()
    private val recentCompleted = ArrayDeque<DesktopAudioTrack>()
    private var completedListenCount = 0

    private val fastSkippedKeys = HashSet<String>()
    private val artistSkipPenalties = HashMap<String, Double>()
    private val artistConsecutiveSkips = HashMap<String, Int>()
    private val artistTempBlockRemaining = HashMap<String, Int>()
    private val seedSkipPenalties = HashMap<String, Double>()
    private val trackProvenance = LinkedHashMap<String, String>()
    private val listenObserver = AutoplayListenObserver()

    fun resetForContext(contextUri: String?, anchorTracks: List<DesktopAudioTrack>, currentIndex: Int = 0) {
        val normalized = contextUri?.trim()?.takeIf { it.isNotEmpty() }?.let(::canonicalUri)
        synchronized(lock) { resetForContextLocked(normalized, anchorTracks, currentIndex) }
    }

    fun mergeContextAnchorsIfActive(
        contextUri: String?,
        anchorTracks: List<DesktopAudioTrack>,
        currentIndex: Int = 0,
    ) {
        val normalized = contextUri?.trim()?.takeIf { it.isNotEmpty() }?.let(::canonicalUri)
        synchronized(lock) {
            if (normalized != null && this.contextUri == normalized) {
                val eligible = anchorTracks.filter(::isEligibleTrack)
                if (eligible.isNotEmpty()) {
                    originalAnchors.clear()
                    originalAnchors.addAll(
                        DesktopAutoplaySessionKeys.sampleSpreadAnchors(eligible, currentIndex, MAX_ORIGINAL_ANCHORS),
                    )
                    eligible.forEach { registerTrackLocked(it, recordArtistRecency = false) }
                }
            } else {
                resetForContextLocked(normalized, anchorTracks, currentIndex)
            }
        }
    }

    private fun resetForContextLocked(
        normalizedContextUri: String?,
        anchorTracks: List<DesktopAudioTrack>,
        currentIndex: Int,
    ) {
        clearLocked()
        this.contextUri = normalizedContextUri
        val eligible = anchorTracks.filter(::isEligibleTrack)
        if (eligible.isEmpty()) return
        originalAnchors.addAll(
            DesktopAutoplaySessionKeys.sampleSpreadAnchors(eligible, currentIndex, MAX_ORIGINAL_ANCHORS),
        )
        eligible.forEach { registerTrackLocked(it, recordArtistRecency = false) }
        val startIdx = currentIndex.coerceIn(0, anchorTracks.lastIndex)
        for (i in (startIdx - 5).coerceAtLeast(0)..startIdx) {
            val track = anchorTracks[i]
            if (isEligibleTrack(track)) recordRecentArtistLocked(track)
        }
    }

    fun registerPlayedOrQueued(tracks: List<DesktopAudioTrack>) {
        if (tracks.isEmpty()) return
        synchronized(lock) {
            for (track in tracks) {
                if (isEligibleTrack(track)) registerTrackLocked(track, recordArtistRecency = true)
            }
        }
    }

    fun recordProvenance(recommendedTrack: DesktopAudioTrack, seedKey: String) {
        val cleanSeed = seedKey.trim()
        if (cleanSeed.isEmpty() || !isEligibleTrack(recommendedTrack)) return
        val trackKey = canonicalSeedKey(recommendedTrack)
        synchronized(lock) {
            trackProvenance.remove(trackKey)
            trackProvenance[trackKey] = cleanSeed
            while (trackProvenance.size > MAX_PROVENANCE_ENTRIES) {
                val oldest = trackProvenance.keys.firstOrNull() ?: break
                trackProvenance.remove(oldest)
            }
        }
    }

    fun onPlaybackObserved(state: DesktopPlaybackState) {
        val now = clockMs()
        synchronized(lock) {
            listenObserver.onPlaybackObserved(
                state = state,
                nowMs = now,
                onTrackStarted = { track -> registerTrackLocked(track, recordArtistRecency = true) },
                onCompletedListen = ::recordCompletedListenLocked,
                onFastSkip = ::recordFastSkipLocked,
            )
        }
    }

    fun onManualSkip(state: DesktopPlaybackState) {
        val track = state.currentTrack?.takeIf(::isEligibleTrack) ?: return
        val now = clockMs()
        synchronized(lock) {
            listenObserver.onManualSkip(
                track = track,
                state = state,
                nowMs = now,
                onCompletedListen = ::recordCompletedListenLocked,
                onFastSkip = ::recordFastSkipLocked,
            )
        }
    }

    fun recordCompletedListen(track: DesktopAudioTrack) {
        if (!isEligibleTrack(track)) return
        synchronized(lock) { recordCompletedListenLocked(track) }
    }

    fun recordFastSkip(track: DesktopAudioTrack, activeListenMs: Long) {
        if (!isEligibleTrack(track)) return
        synchronized(lock) { recordFastSkipLocked(track, activeListenMs) }
    }

    fun selectSlidingSeeds(
        currentTrack: DesktopAudioTrack?,
        queue: List<DesktopAudioTrack>,
        maxSeeds: Int = 4,
    ): List<DesktopAudioTrack> {
        if (maxSeeds <= 0) return emptyList()
        synchronized(lock) {
            val selected = ArrayList<DesktopAudioTrack>(maxSeeds)
            val seenTracks = HashSet<String>(maxSeeds * 2)
            val seenArtists = HashSet<String>(maxSeeds * 2)

            fun tryAdd(candidate: DesktopAudioTrack, requireDistinctArtist: Boolean): Boolean {
                if (selected.size >= maxSeeds || !isEligibleTrack(candidate)) return false
                val tKey = canonicalSeedKey(candidate)
                if (tKey in seenTracks || tKey in fastSkippedKeys) return false
                val artistKey = trackPrimaryArtistKey(candidate)
                if (requireDistinctArtist && artistKey.isNotEmpty() && artistKey in seenArtists) return false
                seenTracks += tKey
                if (artistKey.isNotEmpty()) seenArtists += artistKey
                selected += candidate
                return true
            }

            val eligibleAnchors = rankedEligibleAnchorsLocked()
            val eligibleRecent = recentCompleted.asReversed().filter { cand ->
                val artistKey = trackPrimaryArtistKey(cand)
                canonicalSeedKey(cand) !in fastSkippedKeys &&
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
            if (selected.size < maxSeeds && currentTrack != null && isEligibleTrack(currentTrack)) {
                val curArtist = trackPrimaryArtistKey(currentTrack)
                if (curArtist.isEmpty() || !isArtistTemporarilyBlockedLocked(curArtist)) {
                    tryAdd(currentTrack, requireDistinctArtist = true)
                }
            }
            if (selected.size < maxSeeds) {
                val spreadQueue = DesktopAutoplaySessionKeys.sampleSpreadAnchors(
                    queue.filter(::isEligibleTrack),
                    queue.lastIndex,
                    maxSeeds * 2,
                )
                for (qTrack in spreadQueue) {
                    if (selected.size >= maxSeeds) break
                    val qArtist = trackPrimaryArtistKey(qTrack)
                    if (qArtist.isEmpty() || !isArtistTemporarilyBlockedLocked(qArtist)) {
                        tryAdd(qTrack, requireDistinctArtist = true)
                    }
                }
            }
            if (selected.size < maxSeeds) {
                val fallback = buildList {
                    addAll(eligibleAnchors)
                    addAll(eligibleRecent)
                    if (currentTrack != null && isEligibleTrack(currentTrack)) add(currentTrack)
                    addAll(queue.filter(::isEligibleTrack))
                }
                for (cand in fallback) {
                    if (selected.size >= maxSeeds) break
                    tryAdd(cand, requireDistinctArtist = false)
                }
            }
            return selected
        }
    }

    fun excludeKeysSnapshot(extraTracks: List<DesktopAudioTrack> = emptyList()): Set<String> = synchronized(lock) {
        HashSet<String>(exclusionKeyCounts.size + extraTracks.size * 4).apply {
            addAll(exclusionKeyCounts.keys)
            extraTracks.forEach { addAll(trackKeys(it)) }
        }
    }

    fun recentSpotifyTrackIds(limit: Int = 40): List<String> =
        if (limit <= 0) emptyList() else synchronized(lock) { recentSpotifyIds.takeLast(limit) }

    fun artistSkipPenalty(artistName: String): Double {
        val key = primaryArtistKey(artistName)
        return if (key.isEmpty()) 0.0 else synchronized(lock) { artistSkipPenalties[key] ?: 0.0 }
    }

    fun isArtistTemporarilyBlocked(artistName: String): Boolean {
        val key = primaryArtistKey(artistName)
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

    private fun clearLocked() {
        contextUri = null
        exclusionEntries.clear()
        exclusionKeyCounts.clear()
        recentSpotifyIds.clear()
        recentArtistsRing.clear()
        originalAnchors.clear()
        recentCompleted.clear()
        completedListenCount = 0
        fastSkippedKeys.clear()
        artistSkipPenalties.clear()
        artistConsecutiveSkips.clear()
        artistTempBlockRemaining.clear()
        seedSkipPenalties.clear()
        trackProvenance.clear()
        listenObserver.reset()
    }

    private fun recordCompletedListenLocked(track: DesktopAudioTrack) {
        registerTrackLocked(track, recordArtistRecency = true)
        val trackKey = canonicalSeedKey(track)
        fastSkippedKeys.remove(trackKey)
        recentCompleted.removeAll { canonicalSeedKey(it) == trackKey }
        recentCompleted.addLast(track)
        while (recentCompleted.size > MAX_RECENT_COMPLETED) recentCompleted.removeFirst()
        completedListenCount += 1

        val artistKey = trackPrimaryArtistKey(track)
        if (artistKey.isNotEmpty()) artistConsecutiveSkips.remove(artistKey)
        decayPenaltiesLocked(artistSkipPenalties)
        decayPenaltiesLocked(seedSkipPenalties)
        val blockIter = artistTempBlockRemaining.entries.iterator()
        while (blockIter.hasNext()) {
            val entry = blockIter.next()
            val next = entry.value - 1
            if (next <= 0) blockIter.remove() else entry.setValue(next)
        }
    }

    private fun recordFastSkipLocked(track: DesktopAudioTrack, activeListenMs: Long) {
        registerTrackLocked(track, recordArtistRecency = true)
        val trackKey = canonicalSeedKey(track)
        fastSkippedKeys += trackKey
        recentCompleted.removeAll { canonicalSeedKey(it) == trackKey }

        val artistKey = trackPrimaryArtistKey(track)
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

    private fun registerTrackLocked(track: DesktopAudioTrack, recordArtistRecency: Boolean) {
        val canonical = canonicalSeedKey(track)
        val keys = trackKeys(track)
        exclusionEntries.remove(canonical)?.let(::decrementKeyCountsLocked)
        exclusionEntries[canonical] = keys
        keys.forEach { exclusionKeyCounts[it] = (exclusionKeyCounts[it] ?: 0) + 1 }
        while (exclusionEntries.size > MAX_HISTORY_TRACKS) {
            val oldestKey = exclusionEntries.keys.firstOrNull() ?: break
            exclusionEntries.remove(oldestKey)?.let(::decrementKeyCountsLocked)
        }
        val spotifyId = extractSpotifyTrackId(track.uri) ?: extractSpotifyTrackId(track.id)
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

    private fun recordRecentArtistLocked(track: DesktopAudioTrack) {
        val artistKey = trackPrimaryArtistKey(track)
        if (artistKey.isEmpty()) return
        recentArtistsRing.addLast(artistKey)
        while (recentArtistsRing.size > MAX_RECENT_ARTISTS) recentArtistsRing.removeFirst()
    }

    private fun rankedEligibleAnchorsLocked(): List<DesktopAudioTrack> {
        if (originalAnchors.isEmpty()) return emptyList()
        val nonBlocked = originalAnchors.filter { anchor ->
            val artistKey = trackPrimaryArtistKey(anchor)
            val artistPenalty = if (artistKey.isEmpty()) 0.0 else (artistSkipPenalties[artistKey] ?: 0.0)
            canonicalSeedKey(anchor) !in fastSkippedKeys &&
                (artistKey.isEmpty() || !isArtistTemporarilyBlockedLocked(artistKey)) &&
                artistPenalty < HARD_SKIP_PENALTY
        }
        val pool = nonBlocked.ifEmpty { originalAnchors.filter { canonicalSeedKey(it) !in fastSkippedKeys } }
        if (pool.size <= 1) return pool
        val rot = completedListenCount % pool.size
        val rotated = if (rot == 0) pool else pool.drop(rot) + pool.take(rot)
        return rotated.sortedBy { anchor ->
            (artistSkipPenalties[trackPrimaryArtistKey(anchor)] ?: 0.0) +
                (seedSkipPenalties[canonicalSeedKey(anchor)] ?: 0.0)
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

    companion object {
        internal const val MAX_HISTORY_TRACKS = 10_000
        private const val MAX_ORIGINAL_ANCHORS = 16
        private const val MAX_RECENT_COMPLETED = 16
        private const val MAX_RECENT_SPOTIFY_IDS = 40
        private const val MAX_RECENT_ARTISTS = 24
        private const val MAX_PROVENANCE_ENTRIES = 512
        private const val HARD_SKIP_MS = 8_000L
        private const val HARD_SKIP_PENALTY = 2.0
        private const val SOFT_SKIP_PENALTY = 1.2
        private const val SEED_SKIP_PENALTY = 1.0
        private const val CONSECUTIVE_SKIP_BLOCK_THRESHOLD = 2
        private const val TEMP_ARTIST_BLOCK_TTL = 20
        private const val PENALTY_DECAY_FACTOR = 0.85
        private const val MIN_PENALTY_EPSILON = 0.05

        fun trackKeys(track: DesktopAudioTrack): List<String> = DesktopAutoplaySessionKeys.trackKeys(track)
        fun extractSpotifyTrackId(uri: String?): String? = DesktopAutoplaySessionKeys.extractSpotifyTrackId(uri)
        fun canonicalSeedKey(track: DesktopAudioTrack): String = DesktopAutoplaySessionKeys.canonicalSeedKey(track)
        fun primaryArtistKey(artist: String): String = DesktopAutoplaySessionKeys.primaryArtistKey(artist)
        internal fun trackPrimaryArtistKey(track: DesktopAudioTrack): String = DesktopAutoplaySessionKeys.trackPrimaryArtistKey(track)
        internal fun normalizeIsrc(raw: String?): String? = DesktopAutoplaySessionKeys.normalizeIsrc(raw)
        internal fun isAdUri(uri: String?): Boolean = DesktopAutoplaySessionKeys.isAdUri(uri)
        internal fun isEligibleTrack(track: DesktopAudioTrack): Boolean = DesktopAutoplaySessionKeys.isEligibleTrack(track)
        internal fun fastSkipThresholdMs(durationMs: Long): Long = DesktopAutoplaySessionKeys.fastSkipThresholdMs(durationMs)
        internal fun isCompletedListen(activeMs: Long, durationMs: Long): Boolean = DesktopAutoplaySessionKeys.isCompletedListen(activeMs, durationMs)
    }
}
