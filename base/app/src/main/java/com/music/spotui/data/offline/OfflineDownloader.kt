package com.music.spotui.data.offline

import androidx.compose.runtime.snapshots.SnapshotStateMap
import app.myspoti.extensions.DownloadFile
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.DownloadQuality
import java.io.File
import org.json.JSONObject

/**
 * Downloads songs for offline listening. Spotify only gives the track (title, artist,
 * duration, ISRC); where the audio file is, and that it is the right recording, is the job
 * of a `download-source` extension (docs/extensions/API.md section 3), which answers the files it
 * has, best first. Revera then:
 *
 * 1. fetches the first file that works (a FLAC, a DASH manifest of FLAC frames joined
 *    into one FLAC, or an M4A / MP3) via [OfflineDownloadSource] and [OfflineDownloadTransport];
 * 2. checks what any file must pass, whoever sent it: real, decodable audio whose length
 *    is the song's duration, so a preview or another cut is refused;
 * 3. stages, transcodes (when SMALL), embeds metadata/lyrics/cover ([LyricsEmbedder]), and
 *    atomically commits via [OfflineDownloadCommit] (encrypted private storage, `Download/Revera`,
 *    or user-selected SAF folder);
 * 4. manages worker concurrency, pending queue persistence, retries, and cancellations via
 *    [OfflineDownloadQueue].
 */
object OfflineDownloader {
    data class Request(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val albumId: String,
        val durationMs: Long,
        val coverUrl: String,
        /** The quality chosen for this download ([DownloadQuality.name]); empty = the setting. */
        val quality: String = "",
        /** Preferred download source extension id for this request; empty = track override or global order. */
        val sourceId: String = "",
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", trackId)
            .put("title", title)
            .put("artist", artist)
            .put("album", album)
            .put("albumId", albumId)
            .put("duration", durationMs)
            .put("cover", coverUrl)
            .put("quality", quality)
            .put("source", sourceId)

        companion object {
            fun of(s: SongsModel) = Request(
                trackId = OfflineSongKey.of(s),
                title = s.title,
                artist = s.singer,
                album = s.album,
                albumId = s.albumId,
                durationMs = s.durationMs.toLong(),
                coverUrl = s.coverUri,
            )

            fun fromJson(o: JSONObject) = Request(
                o.getString("id"),
                o.optString("title"),
                o.optString("artist"),
                o.optString("album"),
                o.optString("albumId"),
                o.optLong("duration"),
                o.optString("cover"),
                o.optString("quality"),
                o.optString("source"),
            )
        }
    }

    /** File hosts expect a browser-ish User-Agent on downloads. */
    internal const val DownloadUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    /** The best [downloadFit]. */
    internal const val BEST_FIT = 3

    internal data class FlacStreamInfo(val sampleRate: Int, val bitDepth: Int, val channels: Int, val totalSamples: Long) {
        val durationSeconds: Long get() = totalSamples / sampleRate
    }

    /** Songs queued, downloading, or whose download did not succeed (for the Downloaded list). */
    val requests: SnapshotStateMap<String, Request> get() = OfflineDownloadQueue.requests

    /** Re-queues what was waiting when the app last stopped. */
    fun resumePending() = OfflineDownloadQueue.resumePending()

    /**
     * Whether a download can start now, said in a toast when not: downloads switched off in
     * Settings (instead of a list of failed songs), or no extension giving download files (where to
     * get one, for a download the user asked for). A list is only marked downloaded when this holds.
     */
    fun ready(auto: Boolean = false): Boolean = OfflineDownloadQueue.ready(auto)

    fun enqueue(
        songs: List<SongsModel>,
        quality: DownloadQuality? = null,
        /** Started by the app (a downloaded list keeping in step), not by a tap. */
        auto: Boolean = false,
        /** Optional one-shot download source extension id overriding Settings order for these songs. */
        sourceId: String? = null,
    ) = OfflineDownloadQueue.enqueue(songs, quality, auto, sourceId)

    /** Removes any existing copy of [song] synchronously on IO and re-queues it from [sourceId] (if set). */
    fun redownload(
        song: SongsModel,
        quality: DownloadQuality? = null,
        sourceId: String? = null,
    ) = OfflineDownloadQueue.redownload(song, quality, sourceId)

    internal suspend fun forgetSession() = OfflineDownloadQueue.forgetSession()

    /** Stops a queued or running download (and forgets a failed one). */
    fun cancel(trackId: String) = OfflineDownloadQueue.cancel(trackId)

    /** Stops every running and queued download and empties the queue without deleting finished files. */
    fun stopAll() = OfflineDownloadQueue.stopAll()

    /** Tries a failed or unavailable song again. */
    fun retry(trackId: String) = OfflineDownloadQueue.retry(trackId)

    /** Retries a failed or unavailable track using a specific [sourceId] via [redownload]. */
    fun retryWithSource(trackId: String, sourceId: String) = OfflineDownloadQueue.retryWithSource(trackId, sourceId)

    /** Re-queues every failed or unavailable download currently listed in [requests]. */
    fun retryAllFailed(): Int = OfflineDownloadQueue.retryAllFailed()

    /** Removes the song: the file if downloaded, else its download. */
    fun remove(trackId: String) = OfflineDownloadQueue.remove(trackId)

    fun removeAll() = OfflineDownloadQueue.removeAll()

    internal fun queryQuality(q: DownloadQuality): String = OfflineDownloadSource.queryQuality(q)

    internal suspend fun rangedDownload(
        url: String,
        out: File,
        knownTotal: Long,
        headers: Map<String, String> = emptyMap(),
    ): Boolean = OfflineDownloadTransport.rangedDownload(url, out, knownTotal, headers)

    internal fun flacStreamInfo(head: ByteArray): FlacStreamInfo? = OfflineDownloadSource.flacStreamInfo(head)

    internal fun flacDurationSec(head: ByteArray): Int? = OfflineDownloadSource.flacDurationSec(head)

    internal fun providerWithoutQuality(provider: String): String = OfflineDownloadSource.providerWithoutQuality(provider)

    internal fun downloadSourceLabel(provider: String, actual: FlacStreamInfo): String =
        OfflineDownloadSource.downloadSourceLabel(provider, actual)

    internal fun downloadFit(quality: DownloadQuality, file: DownloadFile): Int =
        OfflineDownloadSource.downloadFit(quality, file)

    internal fun downloadOrder(quality: DownloadQuality, offers: List<List<DownloadFile>>): List<Pair<Int, DownloadFile>> =
        OfflineDownloadSource.downloadOrder(quality, offers)

    internal fun lengthMismatch(seconds: Long, durationMs: Long): String? =
        OfflineDownloadSource.lengthMismatch(seconds, durationMs)

    /** "bytes 100-199/1234" -> 100..199; null when absent or not that shape. */
    fun contentRangeSpan(header: String?): LongRange? = OfflineDownloadTransport.contentRangeSpan(header)

    /** "bytes 0-99/1234" -> 1234; null when absent or "*". */
    fun contentRangeTotal(header: String?): Long? = OfflineDownloadTransport.contentRangeTotal(header)

    /** "US-UM7-17-03861" / "usum71703861" -> "USUM71703861"; null when not an ISRC. */
    fun normalizeIsrc(raw: String): String? = OfflineDownloadSource.normalizeIsrc(raw)

    internal fun publicFileName(title: String, artist: String, trackId: String, ext: String): String =
        OfflineDownloadCommit.publicFileName(title, artist, trackId, ext)

    internal fun mimeForExt(ext: String): String = OfflineDownloadCommit.mimeForExt(ext)
}
