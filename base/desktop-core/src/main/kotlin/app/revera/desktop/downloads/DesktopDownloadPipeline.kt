/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.downloads

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.PatternedBlowfish
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.lyrics.DesktopLyricsParsers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Candidate resolution, Blowfish-aware stream download, audio-header verification,
 * and best-effort metadata / `.lrc` tag embedding pipeline for [DesktopDownloadManagerImpl].
 */
internal class DesktopDownloadPipeline(
    private val paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val extensions: DesktopExtensionHost,
    private val lyricsResolver: DesktopLyricsResolver?,
    private val logger: DesktopLogger?,
    private val builtinAudioResolver: DesktopBuiltinAudioResolver?,
    private val fetcher: DesktopStreamFetcher,
    private val dispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
) {
    suspend fun resolveCandidates(
        track: DesktopAudioTrack,
        trackInfo: TrackInfo,
        preferredSourceId: String?,
        triedIds: MutableSet<String>,
    ): List<Pair<String, AudioStream>> {
        val fromDownloads = try {
            extensions.resolveDownload(trackInfo, preferredSourceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.warn(LOG_TAG, "Download extension resolution error", e)
            emptyList()
        }
        if (fromDownloads.isNotEmpty()) return fromDownloads

        val fromAudio = try {
            extensions.resolveAudio(trackInfo, ahead = false, preferredExtensionId = preferredSourceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.warn(LOG_TAG, "Audio fallback resolution error", e)
            null
        }
        if (fromAudio != null) {
            val id = fromAudio.providerId ?: preferredSourceId ?: "audio"
            return listOf(id to fromAudio)
        }

        val isBuiltinPreferred = DesktopBuiltinAudioResolver.isBuiltinProviderId(preferredSourceId)
        if (builtinAudioResolver != null && (preferredSourceId == null || isBuiltinPreferred)) {
            val currentSettings = settingsStore.current()
            val fromBuiltin = try {
                builtinAudioResolver.resolve(
                    track = trackInfo,
                    quality = currentSettings.audioQuality,
                    dataSaver = currentSettings.dataSaverEnabled,
                    preferredProviderId = if (isBuiltinPreferred) preferredSourceId else null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger?.warn(LOG_TAG, "Built-in audio fallback resolution error", e)
                null
            }
            if (fromBuiltin != null) {
                val resolvedId = fromBuiltin.providerId ?: DesktopBuiltinAudioResolver.PROVIDER_ID
                return listOf(resolvedId to fromBuiltin)
            }
        }

        val directUrl = track.streamUrl?.takeIf { it.isNotBlank() }
        if (preferredSourceId == null && directUrl != null) {
            triedIds.add(DIRECT_SOURCE_ID)
            return listOf(
                DIRECT_SOURCE_ID to AudioStream(
                    url = directUrl,
                    headers = track.streamHeaders,
                    mimeType = track.mimeType,
                    durationMs = track.durationMs.takeIf { it > 0L },
                    providerId = DIRECT_SOURCE_ID,
                    bitDepth = track.bitDepth,
                    sampleRate = track.sampleRateHz,
                    codec = track.codec,
                ),
            )
        }
        return emptyList()
    }

    suspend fun transferToPartFile(
        stream: AudioStream,
        partFile: File,
        onProgress: (written: Long, totalBytes: Long, fraction: Float, nowMs: Long) -> Unit,
    ): Long = withContext(dispatcher) {
        fetcher.open(stream.url, stream.headers).use { fetched ->
            if (fetched.statusCode !in 200..299) throw IOException("HTTP ${fetched.statusCode}")
            val totalBytes = fetched.contentLength.coerceAtLeast(0L)
            val sourceStream = stream.transform?.let { PatternedBlowfish.open(fetched.inputStream, it) }
                ?: fetched.inputStream
            var written = 0L
            var lastProgressAt = 0L
            FileOutputStream(partFile).use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = sourceStream.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    written += n
                    val now = clock()
                    if (now - lastProgressAt >= PROGRESS_UPDATE_MS || (totalBytes > 0L && written >= totalBytes)) {
                        lastProgressAt = now
                        val fraction = if (totalBytes > 0L) (written.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                        onProgress(written, totalBytes, fraction, now)
                    }
                }
            }
            if (written <= 0L) throw IOException("Source returned an empty audio file")
            DesktopDownloadIo.validateAudioHeader(partFile, stream, fetched.contentType)
            written
        }
    }

    suspend fun embedTagsBestEffort(track: DesktopAudioTrack, finalFile: File): File? {
        val coverBytes = track.coverUrl?.takeIf { it.isNotBlank() }?.let { url ->
            withContext(dispatcher) { DesktopDownloadIo.fetchCoverBytes(fetcher, url) }
        }
        val lyrics = lyricsResolver?.let { resolver ->
            try {
                resolver.resolve(track)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val lrcContent = lyrics?.takeIf { it.lines.isNotEmpty() }?.let(DesktopLyricsParsers::formatLrc)
        val plainLyrics = lyrics?.lines?.joinToString("\n") { it.text }?.takeIf { it.isNotBlank() }
        val metadata = DesktopTrackTagMetadata(
            title = track.title,
            artist = track.artist,
            album = track.album,
            lyricsText = plainLyrics,
            lrcContent = lrcContent,
            coverBytes = coverBytes,
            coverMimeType = coverBytes?.let(DesktopTagEmbedder::detectImageMime),
        )
        return withContext(dispatcher) {
            runCatching { DesktopTagEmbedder.embed(finalFile, metadata).lrcFile }.getOrNull()
        }
    }

    fun resolveOutputDirectory(): File {
        val custom = settingsStore.current().downloadDirectory.trim()
        val dir = if (custom.isNotEmpty()) File(custom) else paths.downloadsDir
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun toTrackInfo(track: DesktopAudioTrack): TrackInfo = TrackInfo(
        id = track.id,
        uri = track.uri,
        title = track.title,
        artist = track.artist,
        artists = track.artists.ifEmpty { if (track.artist.isBlank()) emptyList() else listOf(track.artist) },
        album = track.album,
        durationMs = track.durationMs,
        isrc = track.isrc,
        cover = track.coverUrl,
    )

    fun reconstructTrack(item: DesktopDownloadItem): DesktopAudioTrack = DesktopAudioTrack(
        id = item.trackId,
        uri = item.uri,
        title = item.title,
        artist = item.artist,
        album = item.album,
        durationMs = item.durationMs,
        coverUrl = item.coverUrl,
        source = DesktopTrackSource.DOWNLOAD,
    )

    companion object {
        private const val LOG_TAG = "DesktopDownloads"
        private const val DIRECT_SOURCE_ID = "direct"
        private const val PROGRESS_UPDATE_MS = 120L
    }
}
