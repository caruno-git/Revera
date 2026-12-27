/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.canonicalUri
import app.revera.desktop.audio.TrackMatchScoring
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackSource
import java.util.Locale

enum class AutoplayRecSource(val baseWeight: Double) {
    SPOTIFY_PLAYLIST_EXTENDER(3.4),
    SPOTIFY_RADIO_APOLLO(3.2),
    YTM_WATCH_NEXT_ATV(2.6),
    SPOTIFY_INTERNAL_RECOMMENDER(2.4),
    SOUNDCLOUD_RELATED(2.2),
    SPOTIFY_INSPIRED_MIX(2.0),
    YTM_WATCH_NEXT_OMV(1.1),
    LOCAL_LIBRARY(0.8),
}

data class RawAutoplayCandidate(
    val track: DesktopAudioTrack,
    val source: AutoplayRecSource,
    val seedKey: String,
    val rankInSource: Int,
    val musicVideoType: String? = null,
)

data class RankedAutoplayPick(
    val track: DesktopAudioTrack,
    val primarySeedKey: String,
    val score: Double,
    val sources: Set<AutoplayRecSource>,
)

/**
 * Multi-source recommendation fusion, context-aware junk filtering, consensus & affinity
 * reranking, and anti-clumping diversity selection.
 */
class DesktopAutoplayFusionRanker {

    private class MergedCluster(var track: DesktopAudioTrack, val canonicalId: String) {
        val matchedSeeds = LinkedHashSet<String>()
        val matchedSources = LinkedHashSet<AutoplayRecSource>()
        val bestRankPerSource = HashMap<AutoplayRecSource, Int>()
        val bestRankPerSeed = HashMap<String, Int>()
        val aliasKeys = LinkedHashSet<String>()

        fun absorb(cand: RawAutoplayCandidate) {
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
        val bestMinRank: Int,
    )

    fun rank(
        candidates: List<RawAutoplayCandidate>,
        seeds: List<DesktopAudioTrack>,
        excludeKeys: Set<String> = emptySet(),
        hiddenTrackUris: Set<String> = emptySet(),
        relatedArtistsBySeed: Map<String, Set<String>> = emptyMap(),
        sessionState: DesktopAutoplaySessionState? = null,
        queueTail: List<DesktopAudioTrack> = emptyList(),
        limit: Int = DEFAULT_LIMIT,
    ): List<RankedAutoplayPick> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()
        val junkContext = buildJunkContext(seeds)
        val normalizedHidden = hiddenTrackUris
            .map { canonicalUri(it.trim()).lowercase(Locale.ROOT) }
            .filter(String::isNotEmpty)
            .toSet()
        val effectiveExclude = HashSet<String>(excludeKeys.size + seeds.size * 4).apply {
            addAll(excludeKeys)
            seeds.forEach { addAll(DesktopAutoplaySessionState.trackKeys(it)) }
        }

        val clusters = mergeCandidates(candidates, junkContext, effectiveExclude, normalizedHidden, sessionState)
        if (clusters.isEmpty()) return emptyList()

        val seedArtistKeys = seeds.map(DesktopAutoplaySessionState::trackPrimaryArtistKey).filter(String::isNotEmpty).toSet()
        val recentArtistSet = buildRecentArtistSet(sessionState, queueTail)
        val scored = clusters.map { cluster ->
            scoreCluster(cluster, seedArtistKeys, relatedArtistsBySeed, recentArtistSet, sessionState)
        }.sortedWith(
            compareByDescending<ScoredCluster> { it.score }
                .thenByDescending { it.cluster.matchedSources.size }
                .thenByDescending { it.cluster.matchedSeeds.size }
                .thenBy { it.bestMinRank }
                .thenBy { it.cluster.canonicalId },
        )
        return selectDiverse(scored, queueTail, limit)
    }

    private fun mergeCandidates(
        candidates: List<RawAutoplayCandidate>,
        junkContext: JunkFilterContext,
        effectiveExclude: Set<String>,
        normalizedHidden: Set<String>,
        sessionState: DesktopAutoplaySessionState?,
    ): List<MergedCluster> {
        val aliasToCluster = HashMap<String, MergedCluster>(candidates.size * 2)
        val liveClusters = LinkedHashSet<MergedCluster>()
        for (cand in candidates) {
            val track = cand.track
            if (!DesktopAutoplaySessionState.isEligibleTrack(track)) continue
            if (isAutoplayJunk(track, junkContext, cand.musicVideoType)) continue
            val canonicalLower = canonicalUri(track.uri.trim()).lowercase(Locale.ROOT)
            if (canonicalLower.isNotEmpty() && canonicalLower in normalizedHidden) continue
            if (DesktopAutoplaySessionState.trackKeys(track).any { it in effectiveExclude }) continue
            val primaryArtist = DesktopAutoplaySessionState.trackPrimaryArtistKey(track)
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
        relatedArtistsBySeed: Map<String, Set<String>>,
        recentArtistSet: Set<String>,
        sessionState: DesktopAutoplaySessionState?,
    ): ScoredCluster {
        val track = cluster.track
        val artistKey = DesktopAutoplaySessionState.trackPrimaryArtistKey(track)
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
        val artistPenalty = if (artistKey.isEmpty()) 0.0 else (sessionState?.artistSkipPenalty(artistKey) ?: 0.0)
        val bestSeedPenalty = if (cluster.matchedSeeds.isEmpty() || sessionState == null) 0.0
            else cluster.matchedSeeds.minOf { sessionState.seedSkipPenalty(it) }
        val recentPenalty = if (artistKey.isNotEmpty() && artistKey in recentArtistSet) 1.0 else 0.0

        val total = sourceBase +
            MULTI_SEED_WEIGHT * (cluster.matchedSeeds.size - 1).coerceAtLeast(0) +
            CROSS_SOURCE_WEIGHT * (cluster.matchedSources.size - 1).coerceAtLeast(0) +
            RELATED_ARTIST_WEIGHT * relatedScore +
            SAME_SEED_ARTIST_WEIGHT * (if (isSeedArtist) 1.0 else 0.0) +
            SPOTIFY_URI_WEIGHT * (if (track.uri.startsWith("spotify:track:")) 1.0 else 0.0) -
            ARTIST_SKIP_PENALTY_WEIGHT * artistPenalty -
            SEED_SKIP_PENALTY_WEIGHT * bestSeedPenalty -
            RECENT_ARTIST_PENALTY_WEIGHT * recentPenalty

        val primarySeed = cluster.matchedSeeds.minWithOrNull(
            compareBy<String> { sessionState?.seedSkipPenalty(it) ?: 0.0 }
                .thenBy { cluster.bestRankPerSeed[it] ?: Int.MAX_VALUE },
        ).orEmpty()
        return ScoredCluster(
            cluster = cluster, score = total, primarySeedKey = primarySeed,
            artistKey = artistKey, albumKey = albumKey, isSeedArtist = isSeedArtist,
            bestMinRank = cluster.bestRankPerSource.values.minOrNull() ?: Int.MAX_VALUE,
        )
    }

    private fun selectDiverse(
        sorted: List<ScoredCluster>,
        queueTail: List<DesktopAudioTrack>,
        limit: Int,
    ): List<RankedAutoplayPick> {
        val diverseFloor = (sorted.firstOrNull()?.score ?: 0.0) * DIVERSE_SCORE_RATIO
        val maxSeedArtistCount = maxOf(1, (limit * MAX_SEED_ARTIST_SHARE).toInt())
        val picked = ArrayList<RankedAutoplayPick>(limit)
        val used = BooleanArray(sorted.size)
        val artistCounts = HashMap<String, Int>()
        var seedArtistPicked = 0
        val recentArtists = ArrayList<String>(limit + STRICT_ARTIST_SPACING).apply {
            queueTail.takeLast(STRICT_ARTIST_SPACING).forEach { add(DesktopAutoplaySessionState.trackPrimaryArtistKey(it)) }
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

        fun fillPass(predicate: (ScoredCluster) -> Boolean) {
            while (picked.size < limit) {
                val chosen = sorted.indices.firstOrNull { !used[it] && predicate(sorted[it]) } ?: break
                val item = sorted[chosen]
                used[chosen] = true
                if (item.artistKey.isNotEmpty()) artistCounts[item.artistKey] = (artistCounts[item.artistKey] ?: 0) + 1
                if (item.isSeedArtist) seedArtistPicked += 1
                recentArtists += item.artistKey
                recentAlbums += item.albumKey
                picked += RankedAutoplayPick(item.cluster.track, item.primarySeedKey, item.score, item.cluster.matchedSources.toSet())
            }
        }

        // Pass 1: strict 4-track artist spacing, max 2/artist, 3-track album spacing, 35% seed-artist cap.
        fillPass { c ->
            (c.artistKey.isEmpty() || (artistCounts[c.artistKey] ?: 0) < MAX_PER_ARTIST) &&
                !inTail(recentArtists, c.artistKey, STRICT_ARTIST_SPACING) &&
                !inTail(recentAlbums, c.albumKey, STRICT_ALBUM_SPACING) &&
                !(c.isSeedArtist && seedArtistPicked >= maxSeedArtistCount && hasDiverseNonSeedRemaining())
        }
        // Pass 2a: relax artist spacing to 2, drop album spacing and seed cap.
        fillPass { c ->
            (c.artistKey.isEmpty() || (artistCounts[c.artistKey] ?: 0) < MAX_PER_ARTIST) &&
                !inTail(recentArtists, c.artistKey, RELAXED_ARTIST_SPACING)
        }
        // Pass 2b: avoid consecutive same-artist tracks when sparse.
        fillPass { c -> !inTail(recentArtists, c.artistKey, 1) }
        // Pass 2c: last resort when only one artist remains.
        fillPass { true }
        return picked
    }

    private fun buildRecentArtistSet(sessionState: DesktopAutoplaySessionState?, queueTail: List<DesktopAudioTrack>): Set<String> =
        HashSet<String>(12).apply {
            sessionState?.recentArtists(RECENT_ARTIST_WINDOW)?.filter(String::isNotEmpty)?.let(::addAll)
            queueTail.takeLast(RECENT_ARTIST_WINDOW).map(DesktopAutoplaySessionState::trackPrimaryArtistKey)
                .filter(String::isNotEmpty).let(::addAll)
        }

    internal data class JunkFilterContext(
        val allowShortTracks: Boolean = false,
        val allowLongTracks: Boolean = false,
        val allowedAlwaysJunk: Set<String> = emptySet(),
        val allowedModifiers: Set<String> = emptySet(),
        val allowUnreleased: Boolean = false,
    )

    companion object {
        private const val DEFAULT_LIMIT = 12
        private const val MIN_DURATION_MS = 50_000L
        private const val MAX_DURATION_MS = 12L * 60_000L
        private const val RANK_DECAY = 0.12
        private const val MULTI_SEED_WEIGHT = 2.5
        private const val CROSS_SOURCE_WEIGHT = 2.0
        private const val RELATED_ARTIST_WEIGHT = 1.6
        private const val SAME_SEED_ARTIST_WEIGHT = 0.4
        private const val SPOTIFY_URI_WEIGHT = 0.6
        private const val ARTIST_SKIP_PENALTY_WEIGHT = 3.5
        private const val SEED_SKIP_PENALTY_WEIGHT = 1.8
        private const val RECENT_ARTIST_PENALTY_WEIGHT = 1.5
        private const val STRICT_ARTIST_SPACING = 4
        private const val RELAXED_ARTIST_SPACING = 2
        private const val STRICT_ALBUM_SPACING = 3
        private const val MAX_PER_ARTIST = 2
        private const val MAX_SEED_ARTIST_SHARE = 0.35
        private const val DIVERSE_SCORE_RATIO = 0.60
        private const val RECENT_ARTIST_WINDOW = 6

        internal const val MUSIC_VIDEO_TYPE_UGC = "MUSIC_VIDEO_TYPE_UGC"
        internal const val MUSIC_VIDEO_TYPE_OMV = "MUSIC_VIDEO_TYPE_OMV"
        internal const val MUSIC_VIDEO_TYPE_ATV = "MUSIC_VIDEO_TYPE_ATV"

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

        internal fun buildJunkContext(seeds: List<DesktopAudioTrack>): JunkFilterContext {
            if (seeds.isEmpty()) return JunkFilterContext()
            val seedTitles = seeds.joinToString(" ") { it.title }
            return JunkFilterContext(
                allowShortTracks = seeds.any { it.durationMs in 1L until MIN_DURATION_MS },
                allowLongTracks = seeds.any { it.durationMs > MAX_DURATION_MS },
                allowedAlwaysJunk = ALWAYS_JUNK_REGEXES.filterValues { it.containsMatchIn(seedTitles) }.keys,
                allowedModifiers = CONTEXT_MODIFIER_REGEXES.filterValues { it.containsMatchIn(seedTitles) }.keys,
                allowUnreleased = UNRELEASED_REGEX.containsMatchIn(seedTitles) || THROWAWAY_REGEX.containsMatchIn(seedTitles),
            )
        }

        internal fun isAutoplayJunk(
            track: DesktopAudioTrack,
            context: JunkFilterContext = JunkFilterContext(),
            musicVideoType: String? = null,
        ): Boolean {
            if (musicVideoType.equals(MUSIC_VIDEO_TYPE_UGC, ignoreCase = true)) return true
            if (track.isLive || DesktopAutoplaySessionState.isAdUri(track.uri)) return true
            if (!context.allowShortTracks && track.durationMs in 1L until MIN_DURATION_MS) return true
            if (!context.allowLongTracks && track.durationMs > MAX_DURATION_MS) return true
            val title = track.title
            if (ALWAYS_JUNK_REGEXES.any { (t, r) -> t !in context.allowedAlwaysJunk && r.containsMatchIn(title) }) return true
            if (!context.allowUnreleased && UNRELEASED_REGEX.containsMatchIn(title)) return true
            return CONTEXT_MODIFIER_REGEXES.any { (t, r) -> t !in context.allowedModifiers && r.containsMatchIn(title) }
        }

        private fun buildMergeKeys(track: DesktopAudioTrack): List<String> {
            val keys = ArrayList<String>(3)
            DesktopAutoplaySessionState.normalizeIsrc(track.isrc)?.let { keys += "isrc:$it" }
            DesktopAutoplaySessionState.extractSpotifyTrackId(track.uri)?.let { keys += "sp:${it.lowercase(Locale.ROOT)}" }
            val normTitle = TrackMatchScoring.normalizeText(track.title)
            val normArtist = DesktopAutoplaySessionState.trackPrimaryArtistKey(track)
            if (normTitle.isNotEmpty() && normArtist.isNotEmpty()) keys += "t:$normArtist|$normTitle"
            if (keys.isEmpty()) {
                val uri = canonicalUri(track.uri.trim()).lowercase(Locale.ROOT)
                if (uri.isNotEmpty()) keys += "u:$uri" else if (track.id.isNotBlank()) keys += "i:${track.id.trim().lowercase(Locale.ROOT)}"
            }
            return keys
        }

        private fun mergeTrackMetadata(a: DesktopAudioTrack, b: DesktopAudioTrack): DesktopAudioTrack {
            val primary = when {
                a.uri.startsWith("spotify:track:") && !b.uri.startsWith("spotify:track:") -> a
                b.uri.startsWith("spotify:track:") && !a.uri.startsWith("spotify:track:") -> b
                a.source == DesktopTrackSource.SPOTIFY_WEB && b.source != DesktopTrackSource.SPOTIFY_WEB -> a
                b.source == DesktopTrackSource.SPOTIFY_WEB && a.source != DesktopTrackSource.SPOTIFY_WEB -> b
                else -> a
            }
            val secondary = if (primary === a) b else a
            return primary.copy(
                artist = primary.artist.ifBlank { secondary.artist },
                artists = primary.artists.ifEmpty { secondary.artists },
                primaryArtistUri = primary.primaryArtistUri ?: secondary.primaryArtistUri,
                album = primary.album.ifBlank { secondary.album },
                albumUri = primary.albumUri ?: secondary.albumUri,
                durationMs = if (primary.durationMs > 0L) primary.durationMs else secondary.durationMs,
                coverUrl = primary.coverUrl ?: secondary.coverUrl,
                isrc = DesktopAutoplaySessionState.normalizeIsrc(primary.isrc)
                    ?: DesktopAutoplaySessionState.normalizeIsrc(secondary.isrc),
            )
        }

        private fun normalizedDistinctAlbumKey(track: DesktopAudioTrack): String {
            if (track.album.isBlank()) return ""
            val normAlbum = TrackMatchScoring.normalizeText(track.album)
            return if (normAlbum.isEmpty() || normAlbum == TrackMatchScoring.normalizeText(track.title)) "" else normAlbum
        }
    }
}
