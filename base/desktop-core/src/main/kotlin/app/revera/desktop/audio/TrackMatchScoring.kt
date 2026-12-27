/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.TrackInfo
import java.util.Locale
import kotlin.math.abs

/**
 * Shared title, artist, and strict duration matching used across Lossless (Qobuz),
 * SoundCloud v2, and YouTube Music Songs built-in resolvers.
 */
internal object TrackMatchScoring {
    private const val MIN_DURATION_TOLERANCE_MS = 6_000L
    private const val MAX_DURATION_TOLERANCE_MS = 12_000L
    private const val DURATION_TOLERANCE_RATIO = 0.06

    private val PAREN_BRACKET_REGEX = Regex("""\([^)]*\)|\[[^\]]*]""")
    private val NON_WORD_REGEX = Regex("""[^a-z0-9\u0400-\u04ff]+""")
    private val BASE_VARIANT_PENALTIES = listOf(
        "remix", "slowed", "reverb", "nightcore", "sped up", "sped-up",
        "karaoke", "instrumental", "cover", "8d", "bass boosted", "live", "acoustic",
        "snippet", "trimmed", "396hz", "432hz", "type beat", "pitched",
    )

    fun normalizeText(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(PAREN_BRACKET_REGEX, " ")
            .replace(NON_WORD_REGEX, " ")
            .trim()

    fun isStrictDurationMatch(targetMs: Long, candidateMs: Long): Boolean {
        if (targetMs <= 0L || candidateMs <= 0L) return true
        val toleranceMs = (targetMs * DURATION_TOLERANCE_RATIO)
            .toLong()
            .coerceIn(MIN_DURATION_TOLERANCE_MS, MAX_DURATION_TOLERANCE_MS)
        return abs(targetMs - candidateMs) <= toleranceMs
    }

    fun hasTitleOverlap(track: TrackInfo, candTitle: String): Boolean {
        val wantTitle = normalizeText(track.title)
        val normCand = normalizeText(candTitle)
        if (wantTitle.isEmpty() || normCand.isEmpty()) return false
        if (normCand == wantTitle || normCand.contains(wantTitle) || wantTitle.contains(normCand)) {
            return true
        }
        val wantTokens = wantTitle.split(' ').filter { it.length > 1 }.toSet()
        if (wantTokens.isEmpty()) return wantTitle == normCand
        val candTokens = normCand.split(' ').filter { it.length > 1 }.toSet()
        val matched = wantTokens.count { it in candTokens }
        return matched * 100 >= wantTokens.size * 60
    }

    fun hasArtistOverlap(track: TrackInfo, candTitle: String, candArtist: String): Boolean {
        val artistNames = buildList {
            track.artists.forEach { if (it.isNotBlank()) add(it) }
            if (isEmpty() && track.artist.isNotBlank()) {
                track.artist.split(',').forEach { part ->
                    if (part.isNotBlank()) add(part)
                }
            }
        }.map(::normalizeText).filter { it.isNotEmpty() }
        if (artistNames.isEmpty()) return true

        val normArtist = normalizeText(candArtist)
        val normTitle = normalizeText(candTitle)
        val combined = "$normArtist $normTitle"
        return artistNames.any { want ->
            if (want.length >= 2 && (normArtist.contains(want) || normTitle.contains(want))) {
                true
            } else {
                val tokens = want.split(' ').filter { it.length > 1 }
                tokens.isNotEmpty() && tokens.all { it in combined }
            }
        }
    }

    fun scoreCandidate(
        track: TrackInfo,
        candTitle: String,
        candSubtitleOrArtist: String,
        candDurationMs: Long,
        extraPenaltyWords: List<String> = emptyList(),
    ): Int {
        val wantTitle = normalizeText(track.title)
        val wantTitleTokens = wantTitle.split(' ').filter { it.length > 1 }.toSet()
        val wantArtist = normalizeText(track.artists.firstOrNull() ?: track.artist.substringBefore(','))
        val rawLowerTitle = track.title.lowercase(Locale.ROOT)

        var score = 0
        val normTitle = normalizeText(candTitle)
        val normSub = normalizeText(candSubtitleOrArtist)
        val candAllLower = "$candTitle $candSubtitleOrArtist".lowercase(Locale.ROOT)

        if (wantTitle.isNotEmpty() && normTitle.isNotEmpty()) {
            when {
                normTitle == wantTitle -> score += 60
                normTitle.contains(wantTitle) || wantTitle.contains(normTitle) -> score += 40
                wantTitleTokens.isNotEmpty() -> {
                    val candTokens = normTitle.split(' ').toSet()
                    val matched = wantTitleTokens.count { it in candTokens }
                    score += (matched * 35) / wantTitleTokens.size
                }
            }
        }
        if (wantArtist.isNotEmpty() && (normSub.contains(wantArtist) || normTitle.contains(wantArtist))) {
            score += 35
        } else if (hasArtistOverlap(track, candTitle, candSubtitleOrArtist)) {
            score += 25
        }
        if (track.durationMs > 0L && candDurationMs > 0L) {
            val diffMs = abs(track.durationMs - candDurationMs)
            score += when {
                diffMs <= 3_500L -> 35
                diffMs <= 8_000L -> 22
                diffMs <= 12_000L -> 10
                diffMs <= 25_000L -> -20
                else -> -55
            }
        }
        for (word in BASE_VARIANT_PENALTIES) {
            if (word in candAllLower && word !in rawLowerTitle) {
                score -= 35
            }
        }
        for (word in extraPenaltyWords) {
            if (word in candAllLower && word !in rawLowerTitle) {
                score -= 35
            }
        }
        return score
    }
}
