/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

/**
 * Built-in pure-HTTP smart audio cascade for Free users (and fallback when extensions/Premium are unavailable):
 * 1. Lossless Hi-Fi via ISRC / strict match (Qobuz FLAC / 320 kbps)
 * 2. SoundCloud v2 (underground / indie originals, strictly filtered against previews & variants)
 * 3. YouTube Music Songs-only (Art Tracks only, no music videos, strict duration tolerance)
 *
 * Direct `ytmusic:track:` URIs resolve immediately via YouTube Music, and Spotify podcasts use clear passthrough.
 */
class DesktopBuiltinAudioResolver(
    httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val spotifyApiProvider: () -> SpotifyApi? = { null },
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    searchEndpointUrl: String = YTM_SEARCH_URL,
    playerEndpointUrl: String = YT_PLAYER_URL,
    private val losslessResolver: DesktopLosslessAudioResolver? =
        DesktopLosslessAudioResolver(httpClient = httpClient, logger = logger, clockMs = clockMs),
    private val soundCloudFallback: DesktopSoundCloudAudioFallback =
        DesktopSoundCloudAudioFallback(httpClient = httpClient, logger = logger, clockMs = clockMs),
) {
    internal data class SearchCandidate(
        val videoId: String,
        val title: String,
        val subtitle: String,
        val durationMs: Long,
    )

    internal data class AudioFormatCandidate(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val bitrate: Int,
        val sampleRateHz: Int?,
        val durationMs: Long?,
    )

    private val ytmClient = DesktopYtmAudioClient(
        httpClient = httpClient,
        clockMs = clockMs,
        searchEndpointUrl = searchEndpointUrl,
        playerEndpointUrl = playerEndpointUrl,
    )

    fun invalidateStream(track: TrackInfo) {
        ytmClient.invalidateStream(track)
        losslessResolver?.invalidateStream(track)
        soundCloudFallback.invalidateStream(track)
    }

    suspend fun resolve(
        track: TrackInfo,
        quality: DesktopAudioQuality = DesktopAudioQuality.AUTO,
        dataSaver: Boolean = false,
        preferredProviderId: String? = null,
    ): AudioStream? {
        val startedMs = clockMs()
        val eventId = debugMonitor?.beginEvent(
            kind = DesktopDebugEventKind.HOOK,
            source = preferredProviderId ?: PROVIDER_ID,
            summary = "Resolve ${track.title}",
            detail = "${track.artist} (${track.uri})",
        ) ?: -1L

        try {
            if (track.uri.startsWith("spotify:episode:")) {
                resolveSpotifyEpisodePassthrough(track)?.let { episodeStream ->
                    finishDebug(eventId, DesktopDebugEventStatus.OK, "Podcast passthrough", clockMs() - startedMs)
                    return episodeStream
                }
            }

            val preferCompact = dataSaver || quality == DesktopAudioQuality.LOW
            val directVideoId = extractDirectVideoId(track)

            if (preferredProviderId == DesktopLosslessAudioResolver.PROVIDER_ID) {
                val stream = losslessResolver?.resolve(track, quality, dataSaver)
                finishCascadeResult(eventId, stream, "lossless", "No Lossless Hi-Fi match", startedMs)
                return stream
            }
            if (preferredProviderId == DesktopSoundCloudAudioFallback.PROVIDER_ID) {
                val stream = soundCloudFallback.resolve(track, preferCompact)
                finishCascadeResult(eventId, stream, "soundcloud", "No SoundCloud match", startedMs)
                return stream
            }
            if (preferredProviderId == PROVIDER_ID) {
                val stream = ytmClient.resolveYouTubeMusicSongs(track, directVideoId, preferCompact)
                finishCascadeResult(eventId, stream, "ytmusic", "No YouTube Music Song match", startedMs)
                return stream
            }

            // Staggered hedged smart cascade:
            // Give Qobuz Lossless a brief head start; if it misses or takes >350ms, run SoundCloud
            // and YouTube Music concurrently so misses/underground tracks resolve 3-4x faster while
            // strictly preserving priority (Lossless > SoundCloud > YouTube Music).
            val winning = resolveSmartCascadeHedged(track, directVideoId, quality, dataSaver, preferCompact)
            if (winning != null) {
                finishDebug(eventId, DesktopDebugEventStatus.OK, winning.second, clockMs() - startedMs)
                return winning.first
            }

            finishDebug(eventId, DesktopDebugEventStatus.ERROR, "No Lossless, SoundCloud, or YT Music Song match", clockMs() - startedMs)
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Built-in audio resolve failed for '${track.title}': ${e.message}")
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, e.message ?: e.javaClass.simpleName, clockMs() - startedMs)
            return null
        }
    }

    internal suspend fun findPrimaryYtmVideoId(track: TrackInfo): String? =
        ytmClient.findPrimaryYtmVideoId(track)

    internal suspend fun findRelatedSoundCloudTracks(track: TrackInfo, limit: Int = 15): List<DesktopAudioTrack> =
        soundCloudFallback.findRelatedTracks(track, limit)

    private inline fun <T> safeResolve(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun resolveSmartCascadeHedged(
        track: TrackInfo,
        directVideoId: String?,
        quality: DesktopAudioQuality,
        dataSaver: Boolean,
        preferCompact: Boolean,
    ): Pair<AudioStream, String>? = coroutineScope {
        val losslessJob = losslessResolver?.let { lr ->
            async { safeResolve { lr.resolve(track, quality, dataSaver) } }
        }
        if (losslessJob != null) {
            val fastHit = withTimeoutOrNull(LOSSLESS_HEAD_START_MS) { losslessJob.await() }
            if (fastHit != null) {
                return@coroutineScope fastHit to formatLosslessDetail(fastHit)
            }
        }
        // Start SoundCloud; give it a brief head start so fast SC hits skip YTM completely.
        val scJob = async { safeResolve { soundCloudFallback.resolve(track, preferCompact) } }
        val fastSc = withTimeoutOrNull(SC_HEAD_START_MS) { scJob.await() }
        if (fastSc != null) {
            val earlyHifi = losslessJob?.let { job ->
                if (job.isActive) withTimeoutOrNull(LOSSLESS_MAX_WAIT_MS) { job.await() } else job.await()
            }
            if (earlyHifi != null) {
                return@coroutineScope earlyHifi to formatLosslessDetail(earlyHifi)
            }
            losslessJob?.cancel()
            return@coroutineScope fastSc to formatSoundCloudDetail(fastSc)
        }
        // Launch YouTube Music concurrently right away so all 3 stages race in parallel.
        val ytmJob = async {
            safeResolve {
                ytmClient.resolveYouTubeMusicSongs(track, directVideoId = directVideoId, preferCompact = preferCompact)
            }
        }
        if (losslessJob != null) {
            val hifi = if (losslessJob.isActive) withTimeoutOrNull(LOSSLESS_MAX_WAIT_MS) { losslessJob.await() } else losslessJob.await()
            if (hifi != null) {
                scJob.cancel()
                ytmJob.cancel()
                return@coroutineScope hifi to formatLosslessDetail(hifi)
            }
        }
        val scStream = if (scJob.isActive) withTimeoutOrNull(SC_MAX_WAIT_MS) { scJob.await() } else scJob.await()
        if (scStream != null) {
            losslessJob?.cancel()
            ytmJob.cancel()
            return@coroutineScope scStream to formatSoundCloudDetail(scStream)
        }
        val ytStream = ytmJob.await()
        if (ytStream != null) {
            losslessJob?.cancel()
            scJob.cancel()
            return@coroutineScope ytStream to
                "ytmusic-song ${ytStream.codec ?: "aac"} ${ytStream.sampleRate ?: 44100}Hz"
        }
        val lateLossless = losslessJob?.let { if (it.isActive) withTimeoutOrNull(1_500L) { it.await() } else it.await() }
        if (lateLossless != null) {
            scJob.cancel()
            return@coroutineScope lateLossless to formatLosslessDetail(lateLossless)
        }
        val lateSc = if (scJob.isActive) withTimeoutOrNull(1_500L) { scJob.await() } else null
        if (lateSc != null) {
            return@coroutineScope lateSc to formatSoundCloudDetail(lateSc)
        }
        null
    }

    private fun formatLosslessDetail(stream: AudioStream): String =
        "lossless ${stream.codec ?: "flac"} ${stream.bitDepth ?: 16}bit/${stream.sampleRate ?: 44100}Hz"

    private fun formatSoundCloudDetail(stream: AudioStream): String =
        "soundcloud ${stream.codec ?: "mp3"} ${stream.sampleRate ?: 44100}Hz"

    private fun finishCascadeResult(
        eventId: Long,
        stream: AudioStream?,
        tag: String,
        errorDetail: String,
        startedMs: Long,
    ) {
        if (stream != null) {
            finishDebug(
                eventId,
                DesktopDebugEventStatus.OK,
                "$tag ${stream.codec ?: "audio"} ${stream.sampleRate ?: 44100}Hz",
                clockMs() - startedMs,
            )
        } else {
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, errorDetail, clockMs() - startedMs)
        }
    }

    private suspend fun resolveSpotifyEpisodePassthrough(track: TrackInfo): AudioStream? {
        val sp = spotifyApiProvider()?.takeIf { it.ready.value } ?: return null
        val audio = runCatching { sp.podcasts.audioUrl(track.uri) }.getOrNull() ?: return null
        val url = audio.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
        return AudioStream(
            url = url,
            headers = emptyMap(),
            mimeType = "audio/mpeg",
            durationMs = track.durationMs.takeIf { it > 0L },
            providerId = PROVIDER_ID,
            codec = audio.format.ifBlank { "mp3" },
        )
    }

    private fun finishDebug(id: Long, status: DesktopDebugEventStatus, detail: String, durationMs: Long) {
        if (id > 0L) {
            debugMonitor?.finishEvent(id, status, detail = detail, durationMs = durationMs.coerceAtLeast(0L))
        }
    }

    companion object {
        const val PROVIDER_ID = "revera.builtin.ytmusic"
        private const val TAG = "BuiltinAudioResolver"
        private const val YTM_SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
        private const val YT_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        private const val LOSSLESS_HEAD_START_MS = 350L
        private const val LOSSLESS_MAX_WAIT_MS = 1_100L
        private const val SC_HEAD_START_MS = 350L
        private const val SC_MAX_WAIT_MS = 1_100L

        fun isBuiltinProviderId(providerId: String?): Boolean =
            providerId == PROVIDER_ID ||
                providerId == DesktopSoundCloudAudioFallback.PROVIDER_ID ||
                providerId == DesktopLosslessAudioResolver.PROVIDER_ID

        internal fun extractDirectVideoId(track: TrackInfo): String? =
            DesktopYouTubeMusicParser.extractDirectVideoId(track)

        internal fun buildSearchQuery(track: TrackInfo): String =
            DesktopYouTubeMusicParser.buildSearchQuery(track)

        internal fun parseSearchCandidates(root: JsonObject): List<SearchCandidate> =
            DesktopYouTubeMusicParser.parseSearchCandidates(root)

        internal fun rankCandidates(
            track: TrackInfo,
            candidates: List<SearchCandidate>,
            relaxed: Boolean = false,
        ): List<SearchCandidate> =
            DesktopYouTubeMusicParser.rankCandidates(track, candidates, relaxed)

        internal fun parseAudioFormats(root: JsonObject): List<AudioFormatCandidate> =
            DesktopYouTubeMusicParser.parseAudioFormats(root)

        internal fun selectSymphoniaCompatibleFormat(
            formats: List<AudioFormatCandidate>,
            preferCompact: Boolean,
        ): AudioFormatCandidate? = DesktopYouTubeMusicParser.selectSymphoniaCompatibleFormat(formats, preferCompact)

        internal fun inferCodecLabel(mimeType: String): String =
            DesktopYouTubeMusicParser.inferCodecLabel(mimeType)

        internal fun parseDurationMs(text: String): Long =
            DesktopYouTubeMusicParser.parseDurationMs(text)

        internal fun normalizeText(raw: String): String = TrackMatchScoring.normalizeText(raw)
    }
}
