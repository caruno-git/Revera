package com.music.spotui.data.offline

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import app.myspoti.extensions.Action
import app.myspoti.extensions.DownloadFile
import app.myspoti.extensions.ExtensionMediaHttp
import app.myspoti.extensions.PatternedBlowfish
import app.myspoti.extensions.SafeNet
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.DownloadQualityMode
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.getDownloadQualityMode
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.TrackSourceOverrides
import com.music.spotui.extensions.YtmExtensionLookup
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

/**
 * Stage 1 of [OfflineDownloader]: track metadata completion, download-source extension ranking
 * and resolution, audio fetching (direct ranged HTTP or DASH-FLAC remux + Blowfish transform),
 * and container/duration/quality verification.
 */
internal object OfflineDownloadSource {
    private const val TAG = "Offline"
    /** A file may be this much shorter than the song (seconds): more is a preview or a cut. */
    private const val SHORTER_MAX = 5
    /** And this much longer (trailing silence, a longer intro): more is another version. */
    private const val LONGER_MAX = 15
    /** How long the best fit waits for the extensions above it, once it is in. */
    private const val GRACE_BEST_MS = 2_000L
    /** How long a lesser fit waits for a better one from a slower extension. */
    private const val GRACE_MS = 8_000L
    private const val MIN_AUDIO_BYTES = 10_000L

    private val PROVIDER_QUALITY_SUFFIX_RE = Regex("(?i)(?:\\s+(?:\\d{1,2}\\s*-?\\s*bit|hi[- ]?res))+$")
    private val ISRC_RE = Regex("[A-Z]{2}[A-Z0-9]{3}\\d{7}")

    class Unavailable(message: String, val triedSources: List<TriedDownloadSource> = emptyList()) : Exception(message)
    class FetchFailed(message: String, val triedSources: List<TriedDownloadSource>, cause: Throwable? = null) : IOException(message, cause)
    class QualityUnavailable(val quality: String, val triedSources: List<TriedDownloadSource> = emptyList()) :
        IOException("no source delivered the required $quality quality")

    data class Meta(
        val title: String,
        val artist: String,
        val album: String,
        val albumId: String,
        val durationMs: Long,
        val coverUrl: String,
        val isrc: String?,
        val lookupId: String? = null,
        val lookupUri: String? = null,
    )

    class Fetched(
        val provider: String,
        val isrcMatched: Boolean,
        /** The id of the download-source extension that supplied it. */
        val extensionId: String,
        /** The extension of a lossy file kept as served (m4a, mp3); null for a FLAC. */
        val lossy: String? = null,
        /** Source name before the measured quality is appended (encoding may change it). */
        val providerName: String = provider,
        val qualityFallback: Boolean = false,
    )

    /** This download's quality: the one chosen when it started, else Settings (CD when Settings says "ask"). */
    fun qualityOf(r: OfflineDownloader.Request): DownloadQuality =
        DownloadQuality.saved(r.quality)
            ?: DownloadQuality.saved(getDownloadQuality(Graph.app).name)
            ?: DownloadQuality.CD

    /** The quality as a download-source extension is asked for it. */
    fun queryQuality(q: DownloadQuality): String = when (q) {
        DownloadQuality.HI_RES -> "hi-res"
        DownloadQuality.SMALL -> "small"
        else -> "cd"
    }

    /** Keep YTM's identity and tags; existing Spotify-based sources can find the same recording. */
    suspend fun trackMeta(r: OfflineDownloader.Request): Meta {
        val uri = OfflineSongKey.ytmUri(r.trackId) ?: return spotifyMeta(r)
        val original = if (r.title.isBlank() || r.artist.isBlank() || r.durationMs <= 0) {
            YtmRuntime.account.metadata.track(uri)
        } else null
        val title = r.title.ifBlank { original?.name.orEmpty() }
        val artist = r.artist.ifBlank { original?.artists?.joinToString(", ") { it.name }.orEmpty() }
        if (title.isBlank() || artist.isBlank()) throw Unavailable("no track metadata")
        val recording = YtmExtensionLookup.find(uri)
        return Meta(
            title = title,
            artist = artist,
            album = r.album.ifBlank { original?.album?.name.orEmpty() },
            albumId = r.albumId,
            durationMs = r.durationMs.takeIf { it > 0 } ?: original?.durationMs ?: 0L,
            coverUrl = r.coverUrl.ifBlank { original?.album?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty() },
            isrc = recording.isrc,
            lookupId = recording.spotifyId,
            lookupUri = recording.uri,
        )
    }

    /** The request, completed by Spotify's track (ISRC, and anything the list lacked). */
    private suspend fun spotifyMeta(r: OfflineDownloader.Request): Meta {
        val api = MyspotiRuntime.api
        val uri = "spotify:track:${r.trackId}"
        val t = runCatching { api.catalog.track(uri) }.onFailure { Log.w(TAG, "${r.title}: Spotify track: $it") }.getOrNull()
        val isrc = runCatching { api.catalog.isrc(uri) }.onFailure { Log.w(TAG, "${r.title}: ISRC: $it") }.getOrNull()
        val cover = r.coverUrl.ifBlank { t?.album?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty() }
        return Meta(
            title = r.title.ifBlank { t?.name.orEmpty() },
            artist = r.artist.ifBlank { t?.artists?.joinToString(", ") { it.name }.orEmpty() },
            album = r.album.ifBlank { t?.album?.name.orEmpty() },
            albumId = r.albumId.ifBlank { t?.album?.uri?.substringAfterLast(':').orEmpty() },
            durationMs = r.durationMs.takeIf { it > 0 } ?: t?.durationMs ?: 0L,
            coverUrl = cover,
            isrc = isrc?.let(::normalizeIsrc),
        ).also { if (it.title.isBlank() || it.artist.isBlank()) throw Unavailable("no track metadata") }
    }

    /**
     * Asks the download-source extensions for [meta]'s files and saves the first one that works
     * into [out]: all of them are asked at once, and their files are tried best fit to [quality]
     * first ([downloadFit]; ties: the exact recording, then the user's order, then the order the
     * extension gave). When none of a round's files can be used, the extensions that answered
     * meanwhile are tried. Unavailable when no extension has a file, or none of them could be used.
     */
    suspend fun resolveAndFetch(
        r: OfflineDownloader.Request,
        meta: Meta,
        out: File,
        quality: DownloadQuality,
        watcherScope: CoroutineScope,
        setStatus: suspend (String, OfflineStatus?) -> Unit,
    ): Fetched {
        val track = Extensions.trackInfo(
            meta.lookupId ?: r.trackId,
            meta.title,
            meta.artist,
            meta.album,
            meta.durationMs,
            meta.coverUrl,
            uri = meta.lookupUri,
        ).copy(isrc = meta.isrc)
        val required = getDownloadQualityMode(Graph.app) == DownloadQualityMode.REQUIRE
        var qualityRejected = false
        val seen = mutableListOf<String>()
        val triedMap = LinkedHashMap<String, String>()
        var tried = 0
        var fetchError: Exception? = null
        val preferredSource = r.sourceId.ifBlank {
            TrackSourceOverrides.downloadSourceOf(r.trackId).orEmpty()
        }.takeIf { it.isNotBlank() }
        preferredSource?.let { triedMap[it] = Extensions.manifest(it)?.name ?: it }
        val fetched = Extensions.download(
            track,
            queryQuality(quality),
            fit = { files -> files.maxOf { downloadFit(quality, it) } },
            bestFit = OfflineDownloader.BEST_FIT,
            graceMs = { best -> if (best >= OfflineDownloader.BEST_FIT) GRACE_BEST_MS else GRACE_MS },
            preferredSourceId = preferredSource,
        ) { offers ->
            offers.forEach { triedMap[it.extensionId] = it.name }
            seen += offers.map { it.name }
            val files = downloadOrder(quality, offers.map { it.files })
            Log.i(TAG, "${meta.title}: trying ${files.size} files from ${offers.joinToString { it.name }}")
            files.firstNotNullOfOrNull { (i, file) ->
                if (required && !DownloadQualityPolicy.matches(quality.name, file.lossless, file.bitDepth, file.sampleRate, allowUnknown = true)) {
                    qualityRejected = true
                    return@firstNotNullOfOrNull null
                }
                tried++
                fetchOne(
                    r = r,
                    meta = meta,
                    out = out,
                    file = file,
                    extensionId = offers[i].extensionId,
                    extension = offers[i].name,
                    quality = quality,
                    required = required,
                    watcherScope = watcherScope,
                    setStatus = setStatus,
                    onQualityRejected = { qualityRejected = true },
                    onFetchError = { fetchError = it },
                )
            }
        }
        if (fetched != null) {
            Extensions.downloaded(fetched.extensionId, meta.title)
            return fetched
        }
        val triedList = triedMap.ifEmpty {
            Extensions.sources(Action.DOWNLOAD_SOURCE).filter { it.enabled }.associate { it.id to it.name }
        }.entries.map { (id, name) -> TriedDownloadSource(id, name) }
        if (seen.isEmpty()) throw Unavailable("no download source has this song", triedList)
        fetchError?.let { throw FetchFailed("none of the $tried files from ${seen.joinToString()} could be fetched: ${it.message}", triedList, it) }
        if (required && qualityRejected) throw QualityUnavailable(quality.name, triedList)
        throw Unavailable("none of the $tried files from ${seen.joinToString()} could be used", triedList)
    }

    /**
     * [file] saved into [out] and checked, or null when it could not be fetched or is not the song
     * ([onFetchError] hears of a failure that is not a refusal).
     */
    private suspend fun fetchOne(
        r: OfflineDownloader.Request,
        meta: Meta,
        out: File,
        file: DownloadFile,
        extensionId: String,
        extension: String,
        quality: DownloadQuality,
        required: Boolean,
        watcherScope: CoroutineScope,
        setStatus: suspend (String, OfflineStatus?) -> Unit,
        onQualityRejected: () -> Unit,
        onFetchError: (Exception) -> Unit,
    ): Fetched? {
        currentCoroutineContext().ensureActive()
        setStatus(r.trackId, OfflineStatus.Downloading(-1f))
        val provider = file.provider ?: extension
        var label = provider
        val ok = try {
            val fetchedBytes = when {
                file.format == "dash-flac" -> runInterruptible(Dispatchers.IO) {
                    DashFlacRemux.download("data:application/dash+xml;base64,${file.manifest}", out, file.headers)
                }
                else -> {
                    val fileUrl = file.url ?: throw IOException("download source returned no URL")
                    OfflineDownloadTransport.fetchWithProgress(
                        trackId = r.trackId,
                        url = fileUrl,
                        out = out,
                        headers = file.headers,
                        watcherScope = watcherScope,
                        setStatus = setStatus,
                    )
                }
            }
            fetchedBytes && out.length() >= MIN_AUDIO_BYTES && applyTransformIfPresent(out, file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "${meta.title}: $label ${file.format}: ${e.message}")
            if (e !is ExtensionMediaHttp.Refused && !SafeNet.isRefusal(e)) onFetchError(e)
            false
        }
        if (!ok) return null
        var matchesQuality = false
        val refused = runCatching {
            if (file.lossless) {
                val actual = checkFlacHeader(out, meta)
                label = downloadSourceLabel(provider, actual)
                matchesQuality = DownloadQualityPolicy.matches(quality.name, true, actual.bitDepth, actual.sampleRate)
                if (file.bitDepth != null && file.bitDepth != actual.bitDepth) {
                    Log.i(TAG, "${meta.title}: source labelled ${file.bitDepth}-bit, file is ${actual.bitDepth}-bit")
                }
            } else {
                checkAudio(out, meta)
                label = "${providerWithoutQuality(provider)} ${file.format.uppercase(Locale.ROOT)}"
                matchesQuality = DownloadQualityPolicy.matches(quality.name, false, null, null)
            }
        }.exceptionOrNull()
        if (refused != null) {
            Log.i(TAG, "${meta.title}: $label: ${refused.message}")
            return null
        }
        if (required && !matchesQuality) {
            onQualityRejected()
            out.delete()
            Log.i(TAG, "${meta.title}: rejected $label, required ${quality.name}")
            return null
        }
        if (!file.lossless) {
            Log.i(TAG, "${meta.title}: saved $label ${file.format}")
            return Fetched(label, file.isrcMatched, extensionId, lossy = file.format, qualityFallback = !matchesQuality)
        }
        Log.i(TAG, "${meta.title}: saved FLAC from $label")
        return Fetched(label, file.isrcMatched, extensionId, providerName = provider, qualityFallback = !matchesQuality)
    }

    private suspend fun applyTransformIfPresent(out: File, file: DownloadFile): Boolean {
        val spec = file.transform ?: return true
        return runInterruptible(Dispatchers.IO) {
            val staged = File.createTempFile("download-transform-", ".partial", out.parentFile)
            try {
                out.inputStream().use { input ->
                    staged.outputStream().use { output ->
                        PatternedBlowfish.transform(input, output, spec)
                    }
                }
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("transform cancelled")
                Files.move(staged.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                staged.delete()
            }
            true
        }
    }

    /**
     * A STREAMINFO read on the saved file: anything that is not a FLAC file (an encrypted or
     * AAC stream) is refused, a preview or another cut is caught (the header states the real
     * length). Bit depth and sample rate come from the file, not the extension's label.
     */
    private fun checkFlacHeader(file: File, meta: Meta): OfflineDownloader.FlacStreamInfo {
        val actual = runCatching {
            file.inputStream().use { s ->
                val head = ByteArray(42)
                var off = 0
                while (off < head.size) {
                    val n = s.read(head, off, head.size - off)
                    if (n < 0) break
                    off += n
                }
                flacStreamInfo(head.copyOf(off))
            }
        }.getOrNull() ?: throw Unavailable("the source did not send a FLAC file")
        checkLength(actual.durationSeconds, meta)
        Log.d(TAG, "${meta.title}: FLAC ${actual.durationSeconds}s, ${actual.bitDepth}-bit, ${actual.sampleRate} Hz")
        return actual
    }

    /** An M4A / MP3 as served: the phone's own extractor must find an audio track of the song's length. */
    private fun checkAudio(file: File, meta: Meta) {
        val extractor = MediaExtractor()
        val seconds = try {
            extractor.setDataSource(file.path)
            val format = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw Unavailable("the source did not send an audio file")
            if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1_000_000 else -1L
        } catch (e: IOException) {
            throw Unavailable("the file could not be read: ${e.message}")
        } finally {
            extractor.release()
        }
        // No length in the track's header (some MP3 streams): the file's own metadata is asked next.
        val known = seconds.takeIf { it > 0 } ?: runCatching {
            MediaMetadataRetriever().let { r ->
                try {
                    r.setDataSource(file.path)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000)
                } finally {
                    r.release()
                }
            }
        }.getOrNull()?.takeIf { it > 0 }
        if (known != null) checkLength(known, meta)
        else Log.w(TAG, "${meta.title}: length of the file unknown, not compared with the song's")
    }

    private fun checkLength(seconds: Long, meta: Meta) {
        lengthMismatch(seconds, meta.durationMs)?.let { throw Unavailable("backed out: $it") }
    }

    // ── Pure helpers (unit-tested via OfflineDownloader facade) ──

    /** The first metadata block must be the complete, 34-byte FLAC STREAMINFO block. */
    fun flacStreamInfo(head: ByteArray): OfflineDownloader.FlacStreamInfo? {
        if (head.size < 42 || String(head, 0, 4, Charsets.US_ASCII) != "fLaC") return null
        if ((head[4].toInt() and 0x7F) != 0 || head[5] != 0.toByte() || head[6] != 0.toByte() || head[7] != 34.toByte()) return null
        // Bytes 18..25: sample rate (20 bits), channels (3), bits/sample (5), total samples (36).
        var bits = 0L
        for (i in 18..25) bits = (bits shl 8) or (head[i].toLong() and 0xFF)
        val sampleRate = (bits ushr 44).toInt()
        val channels = ((bits ushr 41) and 7).toInt() + 1
        val bitDepth = ((bits ushr 36) and 31).toInt() + 1
        val totalSamples = bits and 0xFFFFFFFFFL
        if (sampleRate !in 1..768_000 || bitDepth !in 4..32 || totalSamples <= 0) return null
        return OfflineDownloader.FlacStreamInfo(sampleRate, bitDepth, channels, totalSamples)
    }

    /** Length from a checked FLAC STREAMINFO header. */
    fun flacDurationSec(head: ByteArray): Int? = flacStreamInfo(head)?.durationSeconds?.toInt()

    /** Strip descriptive quality suffixes before appending what the file actually contains. */
    fun providerWithoutQuality(provider: String): String =
        provider.trim().replace(PROVIDER_QUALITY_SUFFIX_RE, "").trim()

    fun downloadSourceLabel(provider: String, actual: OfflineDownloader.FlacStreamInfo): String {
        val rate = if (actual.sampleRate % 1000 == 0) (actual.sampleRate / 1000).toString()
        else "%.1f".format(Locale.ROOT, actual.sampleRate / 1000.0)
        return "${providerWithoutQuality(provider)} ${actual.bitDepth}-bit · $rate kHz"
    }

    /**
     * How well [file] fits [quality], up to [OfflineDownloader.BEST_FIT]: hi-res wants more than
     * 16-bit or 48 kHz, CD a 16-bit FLAC (a bigger one next), small a file kept as served (a FLAC
     * is encoded to AAC on the phone). A lossy file for CD or hi-res comes last, but is still kept as served.
     */
    fun downloadFit(quality: DownloadQuality, file: DownloadFile): Int = when (quality) {
        DownloadQuality.SMALL -> if (file.lossless) 2 else 3
        DownloadQuality.HI_RES -> when {
            !file.lossless -> 1
            (file.bitDepth ?: 0) > 16 || (file.sampleRate ?: 0) > 48_000 -> 3
            else -> 2
        }
        else -> when {
            !file.lossless -> 1
            (file.bitDepth ?: 16) > 16 -> 2
            else -> 3
        }
    }

    /**
     * The files of a round's [offers] (best first, as [Extensions.download] gave them) in the
     * order they are tried, each with its offer's index: best fit, then the exact recording
     * (found by ISRC), then the offers' order, then each extension's own order.
     */
    fun downloadOrder(quality: DownloadQuality, offers: List<List<DownloadFile>>): List<Pair<Int, DownloadFile>> =
        offers.flatMapIndexed { i, files -> files.map { i to it } }
            .sortedWith(
                compareByDescending<Pair<Int, DownloadFile>> { downloadFit(quality, it.second) }
                    .thenByDescending { it.second.isrcMatched },
            )

    /** Why a file of [seconds] is not the song of [durationMs], or null when it is (or the song's length is unknown). */
    fun lengthMismatch(seconds: Long, durationMs: Long): String? {
        val expected = durationMs / 1000
        return when {
            expected <= 0 -> null
            seconds < expected - SHORTER_MAX -> "the file is ${seconds}s, the song ${expected}s (a preview)"
            seconds > expected + LONGER_MAX -> "the file is ${seconds}s, the song ${expected}s (another version)"
            else -> null
        }
    }

    /** "US-UM7-17-03861" / "usum71703861" -> "USUM71703861"; null when not an ISRC. */
    fun normalizeIsrc(raw: String): String? =
        raw.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }.takeIf { ISRC_RE.matches(it) }
}
