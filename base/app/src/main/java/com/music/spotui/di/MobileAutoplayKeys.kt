/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.api.canonicalUri
import com.music.spotui.data.entity.SongsModel
import java.text.Normalizer
import java.util.Locale

/**
 * Pure track identity normalization, eligibility checks, listen/skip thresholds, and spread-anchor
 * sampling helpers for mobile autoplay radio.
 */
internal object MobileAutoplayKeys {
    const val COMPLETED_LISTEN_MS = 25_000L
    const val SHORT_TRACK_THRESHOLD_MS = 50_000L
    const val FAST_SKIP_MAX_MS = 20_000L
    const val SEEK_JUMP_TOLERANCE_MS = 4_000L
    const val NEAR_END_MARGIN_MS = 8_000L
    const val IMPLICIT_SKIP_END_MARGIN_MS = 15_000L
    const val IMPLICIT_SKIP_MIN_DURATION_MS = 30_000L

    private val BASE62_22_REGEX = Regex("""^[A-Za-z0-9]{22}$""")
    private val SPOTIFY_ID_TOKEN_REGEX = Regex("""^[A-Za-z0-9]{4,40}$""")
    private val OPEN_SPOTIFY_TRACK_REGEX =
        Regex("""^https?://open\.spotify\.com/track/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val DIACRITICS_REGEX = Regex("""\p{Mn}+""")
    private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}]+""")
    private val FEAT_BRACKET_REGEX = Regex("""\s*[\(\[]\s*(feat|ft|featuring)\.?\s+.*?[\)\]]""", RegexOption.IGNORE_CASE)
    private val FEAT_TAIL_REGEX = Regex("""\s+(feat|ft|featuring)\.?\s+.*$""", RegexOption.IGNORE_CASE)

    fun normalizeText(raw: String): String {
        val stripped = FEAT_TAIL_REGEX.replace(FEAT_BRACKET_REGEX.replace(raw, " "), " ")
        val decomposed = Normalizer.normalize(stripped, Normalizer.Form.NFKD)
        val noDiacritics = DIACRITICS_REGEX.replace(decomposed, "")
        return NON_ALNUM_REGEX.replace(noDiacritics.lowercase(Locale.ROOT), " ").trim()
    }

    fun extractSpotifyTrackId(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val head = trimmed.substringBefore('|').trim()
        if (head.startsWith("spotify:track:", ignoreCase = true)) {
            val id = head.substring("spotify:track:".length).substringBefore('?').substringBefore(':').trim()
            return id.takeIf { SPOTIFY_ID_TOKEN_REGEX.matches(it) }
        }
        OPEN_SPOTIFY_TRACK_REGEX.find(head)?.groupValues?.getOrNull(1)?.let { id ->
            return id.takeIf { SPOTIFY_ID_TOKEN_REGEX.matches(it) }
        }
        return head.takeIf { BASE62_22_REGEX.matches(it) }
    }

    fun spotifyIdOf(song: SongsModel): String? =
        extractSpotifyTrackId(song.spotifyTrackId) ?: extractSpotifyTrackId(song.url)

    fun spotifyUriOf(song: SongsModel): String? =
        spotifyIdOf(song)?.let { "spotify:track:$it" }

    fun primaryArtistUriOf(song: SongsModel): String? {
        val first = song.artistIds.firstOrNull { it.isNotBlank() }?.trim() ?: return null
        return when {
            first.startsWith("spotify:artist:") -> first
            SPOTIFY_ID_TOKEN_REGEX.matches(first) -> "spotify:artist:$first"
            else -> null
        }
    }

    fun primaryArtistKey(artist: String): String =
        normalizeText(artist.substringBefore(',').substringBefore('&'))

    fun trackPrimaryArtistKey(song: SongsModel): String = primaryArtistKey(song.singer)

    fun canonicalSeedKey(song: SongsModel): String {
        spotifyIdOf(song)?.let { return "spotify:track:${it.lowercase(Locale.ROOT)}" }
        val url = song.url.trim().substringBefore('|')
        if (url.isNotEmpty()) return canonicalUri(url).lowercase(Locale.ROOT)
        return "t:${trackPrimaryArtistKey(song)}|${normalizeText(song.title)}"
    }

    fun trackKeys(song: SongsModel): List<String> {
        val keys = ArrayList<String>(4)
        spotifyIdOf(song)?.let { id ->
            val low = id.lowercase(Locale.ROOT)
            keys += "i:$low"
            keys += "u:spotify:track:$low"
        }
        val normTitle = normalizeText(song.title)
        if (normTitle.isNotEmpty()) {
            keys += "t:${trackPrimaryArtistKey(song)}|$normTitle"
        }
        if (keys.isEmpty()) {
            val raw = song.url.trim().substringBefore('|').lowercase(Locale.ROOT)
            if (raw.isNotEmpty()) keys += "u:$raw"
        }
        return keys
    }

    fun isAdUri(uri: String?): Boolean {
        val t = uri?.trim().orEmpty()
        return t.startsWith("spotify:ad:", ignoreCase = true) ||
            t.startsWith("spotify:local:ad:", ignoreCase = true)
    }

    fun isEligibleTrack(song: SongsModel): Boolean =
        song.playable &&
            !song.isEpisode &&
            !song.isChapter &&
            !isAdUri(song.url) &&
            song.title.isNotBlank() &&
            spotifyIdOf(song) != null

    fun fastSkipThresholdMs(durationMs: Long): Long =
        minOf(FAST_SKIP_MAX_MS, if (durationMs > 0L) (durationMs * 35L) / 100L else FAST_SKIP_MAX_MS)

    fun isCompletedListen(activeMs: Long, durationMs: Long): Boolean =
        activeMs > 0L && if (durationMs in 1L until SHORT_TRACK_THRESHOLD_MS) {
            activeMs >= durationMs / 2L
        } else {
            activeMs >= COMPLETED_LISTEN_MS
        }

    fun sampleSpreadAnchors(tracks: List<SongsModel>, currentIndex: Int, maxCount: Int): List<SongsModel> {
        if (tracks.isEmpty() || maxCount <= 0) return emptyList()
        if (tracks.size == 1) return tracks
        val target = minOf(tracks.size, maxCount)
        val chosen = ArrayList<SongsModel>(target)
        val seenIds = HashSet<String>(target * 2)
        val seenArtists = HashSet<String>(target * 2)
        val spreadIndices = LinkedHashSet<Int>(target * 2)
        if (currentIndex in tracks.indices) spreadIndices += currentIndex
        spreadIndices += 0
        for (slot in 1 until target) {
            spreadIndices += ((slot.toLong() * tracks.lastIndex) / (target - 1).coerceAtLeast(1))
                .toInt()
                .coerceIn(0, tracks.lastIndex)
        }
        spreadIndices += tracks.lastIndex

        fun tryPick(track: SongsModel, distinctArtist: Boolean) {
            if (chosen.size >= target) return
            val id = canonicalSeedKey(track)
            if (id in seenIds) return
            val artist = trackPrimaryArtistKey(track)
            if (distinctArtist && artist.isNotEmpty() && artist in seenArtists) return
            seenIds += id
            if (artist.isNotEmpty()) seenArtists += artist
            chosen += track
        }

        spreadIndices.forEach { tryPick(tracks[it], distinctArtist = true) }
        if (chosen.size < target) tracks.forEach { tryPick(it, distinctArtist = true) }
        if (chosen.size < target) spreadIndices.forEach { tryPick(tracks[it], distinctArtist = false) }
        return chosen
    }
}
