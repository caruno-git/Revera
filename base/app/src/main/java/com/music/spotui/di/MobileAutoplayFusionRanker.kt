/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import java.util.Locale

internal enum class MobileAutoplaySource(val baseWeight: Double) {
    SPOTIFY_PLAYLIST_EXTENDER(3.4),
    SPOTIFY_RADIO_APOLLO(3.2),
    SPOTIFY_INTERNAL_RECOMMENDER(2.4),
    SPOTIFY_INSPIRED_MIX(1.6),
}

internal data class MobileRawAutoplayCandidate(
    val track: SongsModel,
    val source: MobileAutoplaySource,
    val seedKey: String,
    val rankInSource: Int,
)

internal data class MobileRankedAutoplayPick(
    val track: SongsModel,
    val primarySeedKey: String,
    val score: Double,
    val sources: Set<MobileAutoplaySource>,
)

/**
 * Multi-source recommendation fusion, context-aware junk filtering, consensus & affinity
 * reranking, Liked-Songs flood protection, and anti-clumping diversity selection for mobile.
 */
internal class MobileAutoplayFusionRanker {

    private class MergedCluster(var track: SongsModel, val canonicalId: String) {
        val matchedSeeds = LinkedHashSet<String>()
        val matchedSources = LinkedHashSet<MobileAutoplaySource>()
        val bestRankPerSource = HashMap<MobileAutoplaySource, Int>()
        val bestRankPerSeed = HashMap<String, Int>()
        val aliasKeys = LinkedHashSet<String>()

        fun absorb(cand: MobileRawAutoplayCandidate) {
            track = mergeTrackMetadata(track, cand.track)
            if (cand.seedKey.isNotBlank()) {
                matchedSeeds += cand.seedKey
                val prev = bestRankPerSeed[cand.seedKey]
                if (prev == null || cand.rankInSource < prev) bestRankPerSeed[cand.seedKey] = cand.rankInSource
            }
            matchedSources += cand.source
            val prevRank = bestRankPerSource[cand.source]
            if (prevRank == null || cand.rankInSource < prevRank) bestRankPerSource[cand.source] = cand.rankInSource
        }

        fun absorbCluster(other: MergedCluster) {
            track = mergeTrackMetadata(track, other.track)
            matchedSeeds.addAll(other.matchedSeeds)
            matchedSources.addAll(other.matchedSources)
            other.bestRankPerSource.forEach { (src, rank) ->
                val cur = bestRankPerSource[src]
                if (cur == null || rank < cur) bestRankPerSource[src] = rank
            }
            other.bestRankPerSeed.forEach { (seed, rank) ->
                val cur = bestRankPerSeed[seed]
                if (cur == null || rank < cur) bestRankPerSeed[seed] = rank
            }
            aliasKeys.addAll(other.aliasKeys)
        }
    }

    private data class ScoredCluster(
        val cluster: MergedCluster,
        val score: Double,
        val primarySeedKey: String,
        val artistKey: String,
        val albumKey: String,
        val isSeedArtist: Boolean,
        val isLiked: Boolean,
        val bestMinRank: Int,
    )

    fun rank(
        candidates: List<MobileRawAutoplayCandidate>,
        seeds: List<SongsModel>,
        excludeKeys: Set<String> = emptySet(),
        hiddenTrackIds: Set<String> = emptySet(),
        likedTrackIds: Set<String> = emptySet(),
        penalizeLikedFlood: Boolean = true,
        relatedArtistsBySeed: Map<String, Set<String>> = emptyMap(),
        sessionState: MobileAutoplaySessionState? = null,
        queueTail: List<SongsModel> = emptyList(),
        limit: Int = DEFAULT_LIMIT,
    ): List<MobileRankedAutoplayPick> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()
        val junkContext = buildJunkContext(seeds)
        val normalizedHidden = hiddenTrackIds
            .mapNotNull(MobileAutoplayKeys::extractSpotifyTrackId)
            .map { it.lowercase(Locale.ROOT) }
            .toSet()
        val normalizedLiked = if (penalizeLikedFlood) {
            likedTrackIds
                .mapNotNull(MobileAutoplayKeys::extractSpotifyTrackId)
                .map { it.lowercase(Locale.ROOT) }
                .toSet()
        } else {
            emptySet()
        }
        val effectiveExclude = HashSet<String>(excludeKeys.size + seeds.size * 3).apply {
            addAll(excludeKeys)
            seeds.forEach { addAll(MobileAutoplayKeys.trackKeys(it)) }
        }

        val clusters = mergeCandidates(candidates, junkContext, effectiveExclude, normalizedHidden, sessionState)
        if (clusters.isEmpty()) return emptyList()

        val seedArtistKeys = seeds
            .map(MobileAutoplayKeys::trackPrimaryArtistKey)
            .filter(String::isNotEmpty)
            .toSet()
        val recentArtistSet = buildRecentArtistSet(sessionState, queueTail)
        val scored = clusters.map { cluster ->
            scoreCluster(
                cluster = cluster,
                seedArtistKeys = seedArtistKeys,
                normalizedLiked = normalizedLiked,
                relatedArtistsBySeed = relatedArtistsBySeed,
                recentArtistSet = recentArtistSet,
                sessionState = sessionState,
            )
        }.sortedWith(
            compareByDescending<ScoredCluster> { it.score }
                .thenByDescending { it.cluster.matchedSources.size }
                .thenByDescending { it.cluster.matchedSeeds.size }
                .thenBy { it.bestMinRank }
                .thenBy { it.cluster.canonicalId },
        )
        return selectDiverse(scored, queueTail, limit, capLikedFlood = normalizedLiked.isNotEmpty())
    }

    private fun mergeCandidates(
        candidates: List<MobileRawAutoplayCandidate>,
        junkContext: JunkFilterContext,
        effectiveExclude: Set<String>,
        normalizedHidden: Set<String>,
        sessionState: MobileAutoplaySessionState?,
    ): List<MergedCluster> {
        val aliasToCluster = HashMap<String, MergedCluster>(candidates.size * 2)
        val liveClusters = LinkedHashSet<MergedCluster>()
        for (cand in candidates) {
            val track = cand.track
            if (!MobileAutoplayKeys.isEligibleTrack(track)) continue
            if (isAutoplayJunk(track, junkContext)) continue
            val spId = MobileAutoplayKeys.spotifyIdOf(track)?.lowercase(Locale.ROOT)
            if (spId != null && spId in normalizedHidden) continue
            if (MobileAutoplayKeys.trackKeys(track).any { it in effectiveExclude }) continue
            val primaryArtist = MobileAutoplayKeys.trackPrimaryArtistKey(track)
            if (primaryArtist.isNotEmpty() && sessionState?.isArtistTemporarilyBlocked(primaryArtist) == true) continue

            val mergeKeys = buildMergeKeys(track)
            if (mergeKeys.isEmpty()) continue
            val matched = LinkedHashSet<MergedCluster>()
            mergeKeys.forEach { aliasToCluster[it]?.let { c -> matched += c } }
            val target = if (matched.isEmpty()) {
                MergedCluster(track, mergeKeys.first()).also { liveClusters += it }
            } else {
                val primary = matched.first()
                for (extra in matched.drop(1)) {
                    primary.absorbCluster(extra)
                    liveClusters.remove(extra)
                    extra.aliasKeys.forEach { aliasToCluster[it] = primary }
                }
                primary
            }
            target.absorb(cand)
            mergeKeys.forEach { k -> target.aliasKeys += k; aliasToCluster[k] = target }
        }
        return liveClusters.toList()
    }

    private fun scoreCluster(
        cluster: MergedCluster,
        seedArtistKeys: Set<String>,
        normalizedLiked: Set<String>,
        relatedArtistsBySeed: Map<String, Set<String>>,
        recentArtistSet: Set<String>,
        sessionState: MobileAutoplaySessionState?,
    ): ScoredCluster {
        val track = cluster.track
        val artistKey = MobileAutoplayKeys.trackPrimaryArtistKey(track)
        val albumKey = normalizedDistinctAlbumKey(track)
        val sourceBase = cluster.bestRankPerSource.entries.sumOf { (src, rank) ->
            src.baseWeight / (1.0 + RANK_DECAY * rank.coerceAtLeast(0))
        }
        val relatedHits = if (artistKey.isEmpty()) 0 else relatedArtistsBySeed.values.count { artistKey in it }
        val relatedScore = when {
            relatedHits >= 2 -> 1.5
            relatedHits == 1 -> 1.0
            else -> 0.0
        }
        val isSeedArtist = artistKey.isNotEmpty() && artistKey in seedArtistKeys
        val spId = MobileAutoplayKeys.spotifyIdOf(track)?.lowercase(Locale.ROOT)
        val isLiked = spId != null && spId in normalizedLiked
        val artistPenalty = if (artistKey.isEmpty()) 0.0 else (sessionState?.artistSkipPenalty(artistKey) ?: 0.0)
        val bestSeedPenalty = if (cluster.matchedSeeds.isEmpty() || sessionState == null) {
            0.0
        } else {
            cluster.matchedSeeds.minOf { sessionState.seedSkipPenalty(it) }
        }
        val recentPenalty = if (artistKey.isNotEmpty() && artistKey in recentArtistSet) 1.0 else 0.0
        // When a track came ONLY from Spotify's personalized inspiredby-mix and is already in Liked Songs,
        // penalize it harder so fresh catalog/apollo tracks always lead.
        val likedPenalty = when {
            !isLiked -> 0.0
            cluster.matchedSources == setOf(MobileAutoplaySource.SPOTIFY_INSPIRED_MIX) -> LIKED_MIX_ONLY_PENALTY
            else -> LIKED_FLOOD_PENALTY
        }

        val total = sourceBase +
            MULTI_SEED_WEIGHT * (cluster.matchedSeeds.size - 1).coerceAtLeast(0) +
            CROSS_SOURCE_WEIGHT * (cluster.matchedSources.size - 1).coerceAtLeast(0) +
            RELATED_ARTIST_WEIGHT * relatedScore +
            SAME_SEED_ARTIST_WEIGHT * (if (isSeedArtist) 1.0 else 0.0) -
            ARTIST_SKIP_PENALTY_WEIGHT * artistPenalty -
            SEED_SKIP_PENALTY_WEIGHT * bestSeedPenalty -
            RECENT_ARTIST_PENALTY_WEIGHT * recentPenalty -
            likedPenalty

        val primarySeed = cluster.matchedSeeds.minWithOrNull(
            compareBy<String> { sessionState?.seedSkipPenalty(it) ?: 0.0 }
                .thenBy { cluster.bestRankPerSeed[it] ?: Int.MAX_VALUE },
        ).orEmpty()
        return ScoredCluster(
            cluster = cluster,
            score = total,
            primarySeedKey = primarySeed,
            artistKey = artistKey,
            albumKey = albumKey,
            isSeedArtist = isSeedArtist,
            isLiked = isLiked,
            bestMinRank = cluster.bestRankPerSource.values.minOrNull() ?: Int.MAX_VALUE,
        )
    }

    private fun selectDiverse(
        sorted: List<ScoredCluster>,
        queueTail: List<SongsModel>,
        limit: Int,
        capLikedFlood: Boolean,
    ): List<MobileRankedAutoplayPick> {
        val diverseFloor = (sorted.firstOrNull()?.score ?: 0.0) * DIVERSE_SCORE_RATIO
        val maxSeedArtistCount = maxOf(1, (limit * MAX_SEED_ARTIST_SHARE).toInt())
        val maxLikedCount = maxOf(1, (limit * MAX_LIKED_SHARE).toInt())
        val picked = ArrayList<MobileRankedAutoplayPick>(limit)
        val used = BooleanArray(sorted.size)
        val artistCounts = HashMap<String, Int>()
        var seedArtistPicked = 0
        var likedPicked = 0
        val recentArtists = ArrayList<String>(limit + STRICT_ARTIST_SPACING).apply {
            queueTail.takeLast(STRICT_ARTIST_SPACING).forEach { add(MobileAutoplayKeys.trackPrimaryArtistKey(it)) }
        }
        val recentAlbums = ArrayList<String>(limit + STRICT_ALBUM_SPACING).apply {
            queueTail.takeLast(STRICT_ALBUM_SPACING).forEach { add(normalizedDistinctAlbumKey(it)) }
        }

        fun inTail(list: List<String>, value: String, window: Int): Boolean {
            if (value.isEmpty() || window <= 0) return false
            for (i in (list.size - window).coerceAtLeast(0) until list.size) {
                if (list[i] == value) return true
            }
            return false
        }

        fun hasDiverseNonSeedRemaining(): Boolean = sorted.indices.any { i ->
            if (used[i]) return@any false
            val c = sorted[i]
            !c.isSeedArtist && c.score >= diverseFloor &&
                (c.artistKey.isEmpty() || (artistCounts[c.artistKey] ?: 0) < MAX_PER_ARTIST) &&
                !inTail(recentArtists, c.artistKey, STRICT_ARTIST_SPACING) &&
                !inTail(recentAlbums, c.albumKey, STRICT_ALBUM_SPACING)
        }

        fun hasFreshNonLikedRemaining(): Boolean = sorted.indices.any { i ->
            if (used[i]) return@any false
            val c = sorted[i]
            !c.isLiked &&
                (c.artistKey.isEmpty() || (artistCounts[c.artistKey] ?: 0) < MAX_PER_ARTIST) &&
                !inTail(recentArtists, c.artistKey, RELAXED_ARTIST_SPACING)
        }

        fun fillPass(predicate: (ScoredCluster) -> Boolean) {
            while (picked.size < limit) {
                val chosen = sorted.indices.firstOrNull { !used[it] && predicate(sorted[it]) } ?: break
                val item = sorted[chosen]
                used[chosen] = true
                if (item.artistKey.isNotEmpty()) artistCounts[item.artistKey] = (artistCounts[item.artistKey] ?: 0) + 1
                if (item.isSeedArtist) seedArtistPicked += 1
                if (item.isLiked) likedPicked += 1
                recentArtists += item.artistKey
                recentAlbums += item.albumKey
                picked += MobileRankedAutoplayPick(
                    track = item.cluster.track,
                    primarySeedKey = item.primarySeedKey,
                    score = item.score,
                    sources = item.cluster.matchedSources.toSet(),
                )
            }
        }

        // Pass 1: strict 4-track artist spacing, max 2/artist, 3-track album spacing, seed-artist & liked-flood caps.
        fillPass { c ->
            (c.artistKey.isEmpty() || (artistCounts[c.artistKey] ?: 0) < MAX_PER_ARTIST) &&
                !inTail(recentArtists, c.artistKey, STRICT_ARTIST_SPACING) &&
                !inTail(recentAlbums, c.albumKey, STRICT_ALBUM_SPACING) &&
                !(c.isSeedArtist && seedArtistPicked >= maxSeedArtistCount && hasDiverseNonSeedRemaining()) &&
                !(capLikedFlood && c.isLiked && likedPicked >= maxLikedCount && hasFreshNonLikedRemaining())
        }
        // Pass 2a: relax artist spacing to 2, keep liked cap while fresh non-liked tracks exist.
        fillPass { c ->
            (c.artistKey.isEmpty() || (artistCounts[c.artistKey] ?: 0) < MAX_PER_ARTIST) &&
                !inTail(recentArtists, c.artistKey, RELAXED_ARTIST_SPACING) &&
                !(capLikedFlood && c.isLiked && likedPicked >= maxLikedCount && hasFreshNonLikedRemaining())
        }
        // Pass 2b: avoid consecutive same-artist tracks when sparse.
        fillPass { c -> !inTail(recentArtists, c.artistKey, 1) }
        // Pass 2c: last resort when only one artist remains.
        fillPass { true }
        return picked
    }

    private fun buildRecentArtistSet(sessionState: MobileAutoplaySessionState?, queueTail: List<SongsModel>): Set<String> =
        HashSet<String>(12).apply {
            sessionState?.recentArtists(RECENT_ARTIST_WINDOW)?.filter(String::isNotEmpty)?.let(::addAll)
            queueTail.takeLast(RECENT_ARTIST_WINDOW)
                .map(MobileAutoplayKeys::trackPrimaryArtistKey)
                .filter(String::isNotEmpty)
                .let(::addAll)
        }

    internal data class JunkFilterContext(
        val allowShortTracks: Boolean = false,
        val allowLongTracks: Boolean = false,
        val allowedAlwaysJunk: Set<String> = emptySet(),
        val allowedModifiers: Set<String> = emptySet(),
        val allowUnreleased: Boolean = false,
    )

    companion object {
        private const val DEFAULT_LIMIT = 15
        private const val MIN_DURATION_MS = 50_000L
        private const val MAX_DURATION_MS = 12L * 60_000L
        private const val RANK_DECAY = 0.12
        private const val MULTI_SEED_WEIGHT = 2.5
        private const val CROSS_SOURCE_WEIGHT = 2.0
        private const val RELATED_ARTIST_WEIGHT = 1.6
        private const val SAME_SEED_ARTIST_WEIGHT = 0.4
        private const val ARTIST_SKIP_PENALTY_WEIGHT = 3.5
        private const val SEED_SKIP_PENALTY_WEIGHT = 1.8
        private const val RECENT_ARTIST_PENALTY_WEIGHT = 1.5
        private const val LIKED_FLOOD_PENALTY = 1.8
        private const val LIKED_MIX_ONLY_PENALTY = 3.0
        private const val STRICT_ARTIST_SPACING = 4
        private const val RELAXED_ARTIST_SPACING = 2
        private const val STRICT_ALBUM_SPACING = 3
        private const val MAX_PER_ARTIST = 2
        private const val MAX_SEED_ARTIST_SHARE = 0.35
        private const val MAX_LIKED_SHARE = 0.20
        private const val DIVERSE_SCORE_RATIO = 0.60
        private const val RECENT_ARTIST_WINDOW = 6

        private val ALWAYS_JUNK_REGEXES = listOf(
            "ytpmv", "ytp", "earrape", "1 hour", "10 hours", "10 hour",
            "looped", "reaction", "tutorial", "gameplay", "full album",
            "compilation", "amv", "mmd", "shorts", "tiktok", "karaoke",
        ).associateWith(::wordBoundaryRegex)

        private val CONTEXT_MODIFIER_REGEXES = listOf(
            "slowed", "reverb", "nightcore", "daycore", "sped up", "sped-up",
            "8d audio", "remix", "mashup", "bootleg", "cover", "piano cover",
            "guitar cover", "acoustic", "live at", "live version",
            "instrumental", "extended", "edit",
        ).associateWith(::wordBoundaryRegex)

        private val UNRELEASED_REGEX = wordBoundaryRegex("unreleased")
        private val THROWAWAY_REGEX = wordBoundaryRegex("throwaway")

        private fun wordBoundaryRegex(term: String): Regex {
            val pattern = term.trim().split(' ').joinToString("""\s+""") { Regex.escape(it) }
            return Regex("""\b$pattern\b""", RegexOption.IGNORE_CASE)
        }

        internal fun buildJunkContext(seeds: List<SongsModel>): JunkFilterContext {
            if (seeds.isEmpty()) return JunkFilterContext()
            val seedTitles = seeds.joinToString(" ") { it.title }
            return JunkFilterContext(
                allowShortTracks = seeds.any { it.durationMs.toLong() in 1L until MIN_DURATION_MS },
                allowLongTracks = seeds.any { it.durationMs.toLong() > MAX_DURATION_MS },
                allowedAlwaysJunk = ALWAYS_JUNK_REGEXES.filterValues { it.containsMatchIn(seedTitles) }.keys,
                allowedModifiers = CONTEXT_MODIFIER_REGEXES.filterValues { it.containsMatchIn(seedTitles) }.keys,
                allowUnreleased = UNRELEASED_REGEX.containsMatchIn(seedTitles) || THROWAWAY_REGEX.containsMatchIn(seedTitles),
            )
        }

        internal fun isAutoplayJunk(track: SongsModel, context: JunkFilterContext = JunkFilterContext()): Boolean {
            if (track.isEpisode || track.isChapter || MobileAutoplayKeys.isAdUri(track.url)) return true
            val dur = track.durationMs.toLong()
            if (!context.allowShortTracks && dur in 1L until MIN_DURATION_MS) return true
            if (!context.allowLongTracks && dur > MAX_DURATION_MS) return true
            val title = track.title
            if (ALWAYS_JUNK_REGEXES.any { (t, r) -> t !in context.allowedAlwaysJunk && r.containsMatchIn(title) }) return true
            if (!context.allowUnreleased && UNRELEASED_REGEX.containsMatchIn(title)) return true
            return CONTEXT_MODIFIER_REGEXES.any { (t, r) -> t !in context.allowedModifiers && r.containsMatchIn(title) }
        }

        private fun buildMergeKeys(track: SongsModel): List<String> {
            val keys = ArrayList<String>(2)
            MobileAutoplayKeys.spotifyIdOf(track)?.let { keys += "sp:${it.lowercase(Locale.ROOT)}" }
            val normTitle = MobileAutoplayKeys.normalizeText(track.title)
            val normArtist = MobileAutoplayKeys.trackPrimaryArtistKey(track)
            if (normTitle.isNotEmpty() && normArtist.isNotEmpty()) keys += "t:$normArtist|$normTitle"
            return keys
        }

        private fun mergeTrackMetadata(a: SongsModel, b: SongsModel): SongsModel {
            val primary = if (a.durationMs > 0 || b.durationMs <= 0) a else b
            val secondary = if (primary === a) b else a
            return primary.copy(
                album = primary.album.ifBlank { secondary.album },
                albumId = primary.albumId.ifBlank { secondary.albumId },
                singer = primary.singer.ifBlank { secondary.singer },
                coverUri = primary.coverUri.ifBlank { secondary.coverUri },
                durationMs = if (primary.durationMs > 0) primary.durationMs else secondary.durationMs,
                artistIds = primary.artistIds.ifEmpty { secondary.artistIds },
                explicit = primary.explicit || secondary.explicit,
            )
        }

        private fun normalizedDistinctAlbumKey(track: SongsModel): String {
            if (track.album.isBlank()) return ""
            val normAlbum = MobileAutoplayKeys.normalizeText(track.album)
            return if (normAlbum.isEmpty() || normAlbum == MobileAutoplayKeys.normalizeText(track.title)) "" else normAlbum
        }
    }
}
