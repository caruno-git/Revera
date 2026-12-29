/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.canonicalUri
import app.revera.desktop.audio.TrackMatchScoring
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackState
import java.util.Locale
import kotlin.math.abs

/**
 * Pure track identity normalization, eligibility, skip/completion thresholds, and
 * spread-anchor sampling helpers shared by [DesktopAutoplaySessionState] and the autoplay pipeline.
 */
internal object DesktopAutoplaySessionKeys {
    const val COMPLETED_LISTEN_MS = 25_000L
    const val SHORT_TRACK_THRESHOLD_MS = 50_000L
    const val FAST_SKIP_MAX_MS = 20_000L
    const val SEEK_JUMP_TOLERANCE_MS = 4_000L
    const val NEAR_END_MARGIN_MS = 8_000L
    const val IMPLICIT_SKIP_END_MARGIN_MS = 15_000L
    const val IMPLICIT_SKIP_MIN_DURATION_MS = 30_000L

    private val BASE62_22_REGEX = Regex("""^[A-Za-z0-9]{22}$""")
    private val SPOTIFY_ID_TOKEN_REGEX = Regex("""^[A-Za-z0-9]{4,40}$""")
    private val OPEN_SPOTIFY_TRACK_REGEX = Regex("""^https?://open\.spotify\.com/track/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)

    fun trackKeys(track: DesktopAudioTrack): List<String> {
        val keys = ArrayList<String>(5)
        val trimmedUri = track.uri.trim()
        if (trimmedUri.isNotEmpty()) keys += "u:${canonicalUri(trimmedUri).lowercase(Locale.ROOT)}"
        val spotifyId = extractSpotifyTrackId(trimmedUri) ?: extractSpotifyTrackId(track.id)
        if (spotifyId != null) keys += "i:${spotifyId.lowercase(Locale.ROOT)}"
        val bareId = track.id.trim().substringAfterLast(':')
        if (bareId.isNotEmpty()) {
            val idKey = "i:${bareId.lowercase(Locale.ROOT)}"
            if (idKey !in keys) keys += idKey
        }
        normalizeIsrc(track.isrc)?.let { keys += "isrc:$it" }
        val normTitle = TrackMatchScoring.normalizeText(track.title)
        if (normTitle.isNotEmpty()) keys += "t:${trackPrimaryArtistKey(track)}|$normTitle"
        return keys
    }

    fun extractSpotifyTrackId(uri: String?): String? {
        val raw = uri?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (raw.startsWith("spotify:track:", ignoreCase = true)) {
            val id = raw.substring("spotify:track:".length).substringBefore('?').substringBefore(':').trim()
            return id.takeIf { SPOTIFY_ID_TOKEN_REGEX.matches(it) }
        }
        OPEN_SPOTIFY_TRACK_REGEX.find(raw)?.groupValues?.getOrNull(1)?.let { id ->
            return id.takeIf { SPOTIFY_ID_TOKEN_REGEX.matches(it) }
        }
        return raw.takeIf { BASE62_22_REGEX.matches(it) }
    }

    fun canonicalSeedKey(track: DesktopAudioTrack): String {
        val uri = track.uri.trim()
        if (uri.isNotEmpty()) return canonicalUri(uri).lowercase(Locale.ROOT)
        val id = track.id.trim()
        if (id.isNotEmpty()) return id.lowercase(Locale.ROOT)
        return "t:${trackPrimaryArtistKey(track)}|${TrackMatchScoring.normalizeText(track.title)}"
    }

    fun primaryArtistKey(artist: String): String =
        TrackMatchScoring.normalizeText(artist.substringBefore(','))

    fun trackPrimaryArtistKey(track: DesktopAudioTrack): String =
        primaryArtistKey(track.artists.firstOrNull()?.takeIf { it.isNotBlank() } ?: track.artist)

    fun normalizeIsrc(raw: String?): String? =
        raw?.trim()?.replace("-", "")?.replace(" ", "")?.uppercase(Locale.ROOT)?.takeIf { it.length >= 8 }

    fun isAdUri(uri: String?): Boolean {
        val trimmed = uri?.trim().orEmpty()
        return trimmed.startsWith("spotify:ad:", ignoreCase = true) ||
            trimmed.startsWith("spotify:local:ad:", ignoreCase = true)
    }

    fun isEligibleTrack(track: DesktopAudioTrack): Boolean =
        !track.isLive && !isAdUri(track.uri) && track.title.isNotBlank()

    fun fastSkipThresholdMs(durationMs: Long): Long =
        minOf(FAST_SKIP_MAX_MS, if (durationMs > 0L) (durationMs * 35L) / 100L else FAST_SKIP_MAX_MS)

    fun isCompletedListen(activeMs: Long, durationMs: Long): Boolean =
        activeMs > 0L && if (durationMs in 1L until SHORT_TRACK_THRESHOLD_MS) {
            activeMs >= durationMs / 2L
        } else {
            activeMs >= COMPLETED_LISTEN_MS
        }

    fun sampleSpreadAnchors(tracks: List<DesktopAudioTrack>, currentIndex: Int, maxCount: Int): List<DesktopAudioTrack> {
        if (tracks.isEmpty() || maxCount <= 0) return emptyList()
        if (tracks.size == 1) return tracks
        val target = minOf(tracks.size, maxCount)
        val chosen = ArrayList<DesktopAudioTrack>(target)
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

        fun tryPick(track: DesktopAudioTrack, distinctArtist: Boolean) {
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

/**
 * Tracks active playback time on the currently playing track (ignoring pauses and seek jumps)
 * to classify completed listens and explicit/implicit fast skips. Callers must hold the
 * enclosing session state lock.
 */
internal class AutoplayListenObserver {
    private var observedTrack: DesktopAudioTrack? = null
    private var observedTrackKey: String? = null
    private var observedActiveMs = 0L
    private var observedLastPosMs = 0L
    private var observedLastDurationMs = 0L
    private var observedLastWallMs = 0L
    private var observedWasPlaying = false
    private var observedEverPlayed = false
    private var observedCompletedRecorded = false
    private var observedSkipRecorded = false

    fun reset() {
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

    fun onPlaybackObserved(
        state: DesktopPlaybackState,
        nowMs: Long,
        onTrackStarted: (DesktopAudioTrack) -> Unit,
        onCompletedListen: (DesktopAudioTrack) -> Unit,
        onFastSkip: (DesktopAudioTrack, Long) -> Unit,
    ) {
        val track = state.currentTrack?.takeIf(DesktopAutoplaySessionKeys::isEligibleTrack)
        val newKey = track?.let(DesktopAutoplaySessionKeys::canonicalSeedKey)
        if (newKey != observedTrackKey) {
            finalizePreviousTrack(onCompletedListen, onFastSkip)
            beginObservedTrack(track, newKey, state, nowMs, onTrackStarted)
            return
        }
        if (track == null || newKey == null) return
        accumulateSlice(state, track, nowMs)
        if (!observedCompletedRecorded && !observedSkipRecorded &&
            DesktopAutoplaySessionKeys.isCompletedListen(observedActiveMs, observedLastDurationMs)
        ) {
            observedCompletedRecorded = true
            onCompletedListen(track)
        }
    }

    fun onManualSkip(
        track: DesktopAudioTrack,
        state: DesktopPlaybackState,
        nowMs: Long,
        onCompletedListen: (DesktopAudioTrack) -> Unit,
        onFastSkip: (DesktopAudioTrack, Long) -> Unit,
    ) {
        val key = DesktopAutoplaySessionKeys.canonicalSeedKey(track)
        val sameTrack = key == observedTrackKey
        val activeMs: Long
        val durationMs: Long
        if (sameTrack) {
            accumulateSlice(state, track, nowMs)
            activeMs = observedActiveMs
            durationMs = maxOf(observedLastDurationMs, state.durationMs, track.durationMs)
        } else {
            activeMs = state.positionMs.coerceAtLeast(0L)
            durationMs = maxOf(state.durationMs, track.durationMs)
        }
        val alreadyCompleted = sameTrack && observedCompletedRecorded
        if (activeMs < DesktopAutoplaySessionKeys.fastSkipThresholdMs(durationMs)) {
            if (sameTrack) observedSkipRecorded = true
            onFastSkip(track, activeMs)
        } else if (!alreadyCompleted && DesktopAutoplaySessionKeys.isCompletedListen(activeMs, durationMs)) {
            if (sameTrack) observedCompletedRecorded = true
            onCompletedListen(track)
        }
    }

    private fun finalizePreviousTrack(
        onCompletedListen: (DesktopAudioTrack) -> Unit,
        onFastSkip: (DesktopAudioTrack, Long) -> Unit,
    ) {
        val prev = observedTrack ?: return
        if (observedCompletedRecorded || observedSkipRecorded) return
        val dur = observedLastDurationMs
        val nearEnd = dur > 0L &&
            observedLastPosMs >= dur - DesktopAutoplaySessionKeys.NEAR_END_MARGIN_MS &&
            observedActiveMs > 0L
        if (nearEnd || DesktopAutoplaySessionKeys.isCompletedListen(observedActiveMs, dur)) {
            onCompletedListen(prev)
        } else if (observedEverPlayed &&
            dur > DesktopAutoplaySessionKeys.IMPLICIT_SKIP_MIN_DURATION_MS &&
            observedActiveMs < DesktopAutoplaySessionKeys.FAST_SKIP_MAX_MS &&
            observedLastPosMs < dur - DesktopAutoplaySessionKeys.IMPLICIT_SKIP_END_MARGIN_MS
        ) {
            onFastSkip(prev, observedActiveMs)
        }
    }

    private fun beginObservedTrack(
        track: DesktopAudioTrack?,
        key: String?,
        state: DesktopPlaybackState,
        nowMs: Long,
        onTrackStarted: (DesktopAudioTrack) -> Unit,
    ) {
        observedTrack = track
        observedTrackKey = key
        observedActiveMs = 0L
        observedLastPosMs = state.positionMs.coerceAtLeast(0L)
        observedLastDurationMs = if (track != null) maxOf(state.durationMs, track.durationMs) else 0L
        observedLastWallMs = nowMs
        val playingNow = track != null && state.isPlaying && !state.isBuffering
        observedWasPlaying = playingNow
        observedEverPlayed = playingNow
        observedCompletedRecorded = false
        observedSkipRecorded = false
        if (track != null) onTrackStarted(track)
    }

    private fun accumulateSlice(state: DesktopPlaybackState, track: DesktopAudioTrack, nowMs: Long) {
        val playingNow = state.isPlaying && !state.isBuffering
        observedLastDurationMs = maxOf(observedLastDurationMs, state.durationMs, track.durationMs)
        if (observedWasPlaying && playingNow) {
            val wallDelta = (nowMs - observedLastWallMs).coerceAtLeast(0L)
            val posDelta = state.positionMs - observedLastPosMs
            val isSeekJump = posDelta < 0L || abs(posDelta - wallDelta) > DesktopAutoplaySessionKeys.SEEK_JUMP_TOLERANCE_MS
            if (!isSeekJump && posDelta > 0L) {
                observedActiveMs += if (wallDelta > 0L) minOf(wallDelta, posDelta) else posDelta
            }
        }
        observedLastPosMs = state.positionMs.coerceAtLeast(0L)
        observedLastWallMs = nowMs
        observedWasPlaying = playingNow
        if (playingNow) observedEverPlayed = true
    }
}
