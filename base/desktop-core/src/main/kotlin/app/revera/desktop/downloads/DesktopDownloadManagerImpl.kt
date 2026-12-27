/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.downloads

import app.myspoti.extensions.AudioStream
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop implementation of [DesktopDownloadManager] with extension stream resolution, optional
 * Blowfish decryption, pure-JVM tagging + `.lrc` sidecar output, failure diagnostics,
 * and alternate-source retry persistence.
 */
class DesktopDownloadManagerImpl(
    private val paths: DesktopPaths,
    settingsStore: DesktopSettingsStore,
    private val extensions: DesktopExtensionHost,
    lyricsResolver: DesktopLyricsResolver? = null,
    private val logger: DesktopLogger? = null,
    builtinAudioResolver: DesktopBuiltinAudioResolver? = null,
    fetcher: DesktopStreamFetcher = DesktopDownloadIo.defaultMediaFetcher(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxConcurrentDownloads: Int = 2,
    private val clock: () -> Long = System::currentTimeMillis,
) : DesktopDownloadManager {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val concurrency = Semaphore(maxConcurrentDownloads.coerceAtLeast(1))
    private val stateLock = Any()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activePartFiles = ConcurrentHashMap<String, File>()
    private val requestsByTrackId = ConcurrentHashMap<String, DesktopAudioTrack>()
    private val pipeline = DesktopDownloadPipeline(
        paths = paths,
        settingsStore = settingsStore,
        extensions = extensions,
        lyricsResolver = lyricsResolver,
        logger = logger,
        builtinAudioResolver = builtinAudioResolver,
        fetcher = fetcher,
        dispatcher = dispatcher,
        clock = clock,
    )

    private val _items = MutableStateFlow<List<DesktopDownloadItem>>(emptyList())
    override val items: StateFlow<List<DesktopDownloadItem>> = _items.asStateFlow()

    init {
        val restored = DesktopDownloadIo.loadPersistedItems(paths)
        if (restored.isNotEmpty()) {
            synchronized(stateLock) { _items.value = restored }
        }
    }

    override suspend fun enqueue(
        track: DesktopAudioTrack,
        preferredSourceId: String?,
    ): DesktopDownloadItem {
        requestsByTrackId[track.id] = track
        activeJobs.remove(track.id)?.cancel()

        val initial = DesktopDownloadItem(
            trackId = track.id,
            uri = track.uri,
            title = track.title,
            artist = track.artist,
            album = track.album,
            coverUrl = track.coverUrl,
            durationMs = track.durationMs,
            state = DesktopDownloadState.QUEUED,
            progress = 0f,
            bytesDownloaded = 0L,
            totalBytes = 0L,
            sourceId = preferredSourceId,
            sourceName = preferredSourceId?.let(::sourceDisplayName),
            updatedAtMs = clock(),
        )
        upsertItem(initial)

        val job = scope.launch {
            try {
                concurrency.withPermit { executeDownload(track, preferredSourceId) }
            } catch (e: CancellationException) {
                cleanupPartFile(track.id)
                throw e
            } catch (e: Exception) {
                cleanupPartFile(track.id)
                markFailed(
                    trackId = track.id,
                    rawMessage = e.message ?: e.javaClass.simpleName,
                    triedIds = listOfNotNull(preferredSourceId),
                    lastUsedSourceId = preferredSourceId,
                    isUnavailable = false,
                )
            } finally {
                activeJobs.remove(track.id)
            }
        }
        activeJobs[track.id] = job
        return initial
    }

    override suspend fun retry(trackId: String, alternateSourceId: String?) {
        val existing = _items.value.firstOrNull { it.trackId == trackId } ?: return
        val track = requestsByTrackId[trackId] ?: pipeline.reconstructTrack(existing)
        enqueue(track, preferredSourceId = alternateSourceId)
    }

    override suspend fun retryAllFailed(): Int {
        val retryIds = DesktopDownloadDiagnostics.retryableTrackIds(_items.value)
        for (id in retryIds) {
            retry(id, alternateSourceId = null)
        }
        return retryIds.size
    }

    override suspend fun cancel(trackId: String) {
        activeJobs.remove(trackId)?.cancel()
        cleanupPartFile(trackId)
        updateItem(trackId) { it.copy(state = DesktopDownloadState.CANCELLED, updatedAtMs = clock()) }
    }

    override suspend fun remove(trackId: String, deleteFile: Boolean) {
        activeJobs.remove(trackId)?.cancel()
        cleanupPartFile(trackId)
        val removed = synchronized(stateLock) {
            val existing = _items.value.firstOrNull { it.trackId == trackId }
            val next = _items.value.filterNot { it.trackId == trackId }
            _items.value = next
            DesktopDownloadIo.persistItems(paths, next, logger)
            existing
        }
        requestsByTrackId.remove(trackId)
        if (deleteFile && removed != null) {
            withContext(dispatcher) {
                removed.outputPath?.let { path -> runCatching { File(path).delete() } }
                removed.lrcPath?.let { path -> runCatching { File(path).delete() } }
            }
        }
    }

    override fun downloadedTrack(trackId: String): DesktopDownloadItem? {
        val item = _items.value.firstOrNull { it.trackId == trackId } ?: return null
        if (item.state != DesktopDownloadState.COMPLETED) return null
        val path = item.outputPath ?: return null
        return if (File(path).isFile) item else null
    }

    override fun close() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        activePartFiles.keys.toList().forEach(::cleanupPartFile)
        scope.cancel()
    }

    private suspend fun executeDownload(track: DesktopAudioTrack, preferredSourceId: String?) {
        updateItem(track.id) {
            it.copy(state = DesktopDownloadState.RESOLVING, failureReason = null, updatedAtMs = clock())
        }

        val trackInfo = pipeline.toTrackInfo(track)
        val triedIds = LinkedHashSet<String>()
        val candidates = pipeline.resolveCandidates(track, trackInfo, preferredSourceId, triedIds)
        if (candidates.isEmpty()) {
            if (!preferredSourceId.isNullOrBlank()) triedIds.add(preferredSourceId)
            else extensions.downloadSourceIds().forEach { triedIds.add(it) }
            markFailed(track.id, null, triedIds.toList(), preferredSourceId, isUnavailable = true)
            return
        }

        var lastError: String? = null
        var lastSourceId: String? = preferredSourceId
        for ((sourceId, stream) in candidates) {
            triedIds.add(sourceId)
            lastSourceId = sourceId
            try {
                downloadCandidate(track, sourceId, stream, triedIds.toList())
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                cleanupPartFile(track.id)
                lastError = e.message ?: e.javaClass.simpleName
                logger?.warn(LOG_TAG, "Candidate $sourceId failed for ${track.title}: $lastError")
            }
        }

        markFailed(
            trackId = track.id,
            rawMessage = lastError ?: "Download failed",
            triedIds = triedIds.toList(),
            lastUsedSourceId = lastSourceId,
            isUnavailable = false,
        )
    }

    private suspend fun downloadCandidate(
        track: DesktopAudioTrack,
        sourceId: String,
        stream: AudioStream,
        triedIds: List<String>,
    ) {
        if (stream.url.isBlank()) throw IOException("Source returned no downloadable stream URL")
        val targetDir = pipeline.resolveOutputDirectory()
        val sourceName = sourceDisplayName(sourceId)
        val qualityLabel = stream.qualityLabel()

        updateItem(track.id) {
            it.copy(
                state = DesktopDownloadState.DOWNLOADING,
                progress = 0f,
                bytesDownloaded = 0L,
                totalBytes = 0L,
                sourceId = sourceId,
                sourceName = sourceName,
                triedSourceIds = triedIds,
                qualityLabel = qualityLabel,
                failureReason = null,
                updatedAtMs = clock(),
            )
        }

        val partFile = File(targetDir, ".${DesktopDownloadIo.sanitizeFileName(track.id)}.part")
        activePartFiles[track.id] = partFile

        val downloadedBytes = pipeline.transferToPartFile(stream, partFile) { written, totalBytes, fraction, now ->
            updateItem(track.id, persist = false) { current ->
                current.copy(bytesDownloaded = written, totalBytes = totalBytes, progress = fraction, updatedAtMs = now)
            }
        }

        val ext = DesktopDownloadIo.detectFileExtension(partFile, stream)
        val finalFile = DesktopDownloadIo.allocateFinalFile(targetDir, track, ext, _items.value)
        DesktopDownloadIo.moveReplacing(partFile, finalFile)
        activePartFiles.remove(track.id)

        updateItem(track.id) {
            it.copy(
                state = DesktopDownloadState.TAGGING,
                progress = 1f,
                bytesDownloaded = downloadedBytes,
                totalBytes = maxOf(it.totalBytes, downloadedBytes),
                outputPath = finalFile.absolutePath,
                updatedAtMs = clock(),
            )
        }

        val lrcFile = pipeline.embedTagsBestEffort(track, finalFile)
        updateItem(track.id) {
            it.copy(
                state = DesktopDownloadState.COMPLETED,
                progress = 1f,
                bytesDownloaded = downloadedBytes,
                totalBytes = maxOf(it.totalBytes, downloadedBytes),
                outputPath = finalFile.absolutePath,
                lrcPath = lrcFile?.absolutePath,
                sourceId = sourceId,
                sourceName = sourceName,
                triedSourceIds = triedIds,
                failureReason = null,
                alternateSourceId = null,
                alternateSourceName = null,
                qualityLabel = qualityLabel,
                updatedAtMs = clock(),
            )
        }
    }

    private fun markFailed(
        trackId: String,
        rawMessage: String?,
        triedIds: List<String>,
        lastUsedSourceId: String?,
        isUnavailable: Boolean,
    ) {
        val enabledIds = (extensions.downloadSourceIds() + extensions.audioSourceIds()).distinct()
        val enabledSources = enabledIds.map { TriedDownloadSource(it, sourceDisplayName(it)) }
        val triedSources = triedIds.distinct().map { TriedDownloadSource(it, sourceDisplayName(it)) }
        val alternate = DesktopDownloadDiagnostics.pickAlternateSource(enabledSources, triedSources, lastUsedSourceId)
        val reason = DesktopDownloadDiagnostics.describeFailure(
            rawMessage = rawMessage,
            triedSources = triedSources,
            isUnavailable = isUnavailable,
        )
        updateItem(trackId) { current ->
            current.copy(
                state = if (isUnavailable) DesktopDownloadState.UNAVAILABLE else DesktopDownloadState.FAILED,
                triedSourceIds = triedIds.distinct(),
                failureReason = reason,
                alternateSourceId = alternate?.id,
                alternateSourceName = alternate?.name,
                updatedAtMs = clock(),
            )
        }
    }

    private fun sourceDisplayName(sourceId: String): String =
        extensions.extensions.value.firstOrNull { it.id == sourceId }?.name ?: sourceId

    private fun cleanupPartFile(trackId: String) {
        activePartFiles.remove(trackId)?.let { if (it.exists()) it.delete() }
    }

    private fun upsertItem(item: DesktopDownloadItem) {
        synchronized(stateLock) {
            val current = _items.value
            val idx = current.indexOfFirst { it.trackId == item.trackId }
            val next = if (idx < 0) listOf(item) + current else current.toMutableList().also { it[idx] = item }
            _items.value = next
            DesktopDownloadIo.persistItems(paths, next, logger)
        }
    }

    private fun updateItem(
        trackId: String,
        persist: Boolean = true,
        transform: (DesktopDownloadItem) -> DesktopDownloadItem,
    ) {
        synchronized(stateLock) {
            val current = _items.value
            val idx = current.indexOfFirst { it.trackId == trackId }
            if (idx < 0) return
            val next = current.toMutableList()
            next[idx] = transform(next[idx])
            _items.value = next
            if (persist) DesktopDownloadIo.persistItems(paths, next, logger)
        }
    }

    companion object {
        private const val LOG_TAG = "DesktopDownloads"
    }
}
