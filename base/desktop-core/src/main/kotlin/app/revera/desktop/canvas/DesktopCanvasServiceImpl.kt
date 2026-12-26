/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.canvas

import app.myspoti.api.Uri
import app.myspoti.api.canonicalUri
import app.myspoti.host.cdp.CdpHost
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopCanvasService
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackCanvas
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Resolves, downloads, decodes, and caches Spotify Canvas looping track videos into compact
 * `.rcvs` frame packs under `<cacheDir>/canvas`.
 */
class DesktopCanvasServiceImpl internal constructor(
    private val cacheDir: File,
    private val settingsStore: DesktopSettingsStore,
    private val canvasUrlFetcher: suspend (Uri) -> CanvasUrlLookup,
    private val mp4Downloader: suspend (String) -> ByteArray?,
    private val mp4Decoder: CanvasMp4Decoder,
    private val logger: DesktopLogger,
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxDiskCacheBytes: Long = DesktopCanvasSequenceCodec.DEFAULT_MAX_CACHE_BYTES,
) : DesktopCanvasService {

    sealed interface CanvasUrlLookup {
        data class Found(val videoUrl: String) : CanvasUrlLookup
        data object None : CanvasUrlLookup
        data object TransientFailure : CanvasUrlLookup
    }

    constructor(
        paths: DesktopPaths,
        settingsStore: DesktopSettingsStore,
        spotifyApiProvider: () -> SpotifyApi?,
        cdpHostProvider: () -> CdpHost?,
        httpClient: OkHttpClient,
        logger: DesktopLogger,
        debugMonitor: DesktopDebugMonitorImpl? = null,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        cacheDir = File(paths.cacheDir, CACHE_SUBDIR),
        settingsStore = settingsStore,
        canvasUrlFetcher = { uri -> fetchSpotifyCanvasUrl(spotifyApiProvider, uri, logger) },
        mp4Downloader = { url -> downloadCanvasMp4(httpClient, url, logger) },
        mp4Decoder = CompositeCanvasMp4Decoder(
            listOf(
                FfmpegCanvasDecoder(logger),
                CdpWebCodecsCanvasDecoder(cdpHostProvider, logger),
            ),
        ),
        logger = logger,
        debugMonitor = debugMonitor,
        scope = scope,
    )

    private data class UrlCacheEntry(
        val url: String?,
        val expiresAtMs: Long,
    )

    private val cacheLock = Any()
    private val urlCache = object : LinkedHashMap<String, UrlCacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, UrlCacheEntry>): Boolean =
            size > MAX_URL_CACHE_ENTRIES
    }
    private val readyCache = object : LinkedHashMap<String, DesktopTrackCanvas>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DesktopTrackCanvas>): Boolean =
            size > MAX_READY_CACHE_ENTRIES
    }
    private val inFlight = ConcurrentHashMap<String, Deferred<DesktopTrackCanvas?>>()
    private val writeCounter = AtomicInteger(0)
    private val pruneRunning = AtomicBoolean(false)

    override fun peekReady(trackUri: Uri): DesktopTrackCanvas? {
        val key = normalizeTrackUri(trackUri) ?: return null
        val settings = settingsStore.current()
        if (!settings.showCanvasVideos || settings.dataSaverEnabled) return null
        return synchronized(cacheLock) {
            val cached = readyCache[key] ?: return@synchronized null
            if (cached.sequenceFile.isFile) {
                cached
            } else {
                readyCache.remove(key)
                null
            }
        }
    }

    override suspend fun resolveCanvas(trackUri: Uri): DesktopTrackCanvas? {
        val key = normalizeTrackUri(trackUri) ?: return null
        val settings = settingsStore.current()
        if (!settings.showCanvasVideos || settings.dataSaverEnabled) return null
        peekReady(key)?.let { return it }

        var isOwner = false
        val deferred = inFlight.computeIfAbsent(key) {
            isOwner = true
            scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                loadCanvasInternal(key)
            }
        }
        if (isOwner) {
            deferred.invokeOnCompletion { inFlight.remove(key, deferred) }
        }
        deferred.start()
        return deferred.await()
    }

    override suspend fun warmTrackCanvas(trackUri: Uri) {
        val key = normalizeTrackUri(trackUri) ?: return
        val settings = settingsStore.current()
        if (!settings.showCanvasVideos || settings.dataSaverEnabled) return
        if (peekReady(key) != null) return
        if (inFlight.containsKey(key)) return
        try {
            resolveCanvas(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Canvas prefetch skipped for $key: ${e.message}")
        }
    }

    override suspend fun clearCache() {
        synchronized(cacheLock) {
            urlCache.clear()
            readyCache.clear()
        }
        withContext(Dispatchers.IO) {
            if (cacheDir.isDirectory) {
                cacheDir.listFiles { f -> f.isFile && f.name.endsWith(DesktopCanvasSequenceCodec.FILE_EXTENSION) }
                    ?.forEach { file -> runCatching { file.delete() } }
            }
        }
    }

    private suspend fun loadCanvasInternal(trackUri: Uri): DesktopTrackCanvas? {
        peekReady(trackUri)?.let { return it }
        val startedMs = clockMs()
        val eventId = debugMonitor?.beginEvent(
            kind = DesktopDebugEventKind.CACHE,
            source = "canvas",
            summary = "Canvas ${trackUri.substringAfterLast(':')}",
            detail = trackUri,
        ) ?: -1L

        val videoUrl = resolveCanvasUrlCached(trackUri)
        if (videoUrl == null) {
            finishDebug(eventId, DesktopDebugEventStatus.OK, "No canvas for track", clockMs() - startedMs)
            return null
        }

        val targetFile = sequenceFileForUrl(videoUrl)
        val cachedIndex = DesktopCanvasSequenceCodec.readIndex(targetFile)
        if (cachedIndex != null) {
            touchIfStale(targetFile)
            val ready = buildTrackCanvas(trackUri, videoUrl, cachedIndex)
            rememberReady(trackUri, ready)
            finishDebug(
                eventId,
                DesktopDebugEventStatus.CACHE_HIT,
                "${ready.width}x${ready.height} · ${ready.frameCount}f",
                clockMs() - startedMs,
                targetFile.length(),
            )
            return ready
        }

        val mp4Bytes = mp4Downloader(videoUrl)
        if (mp4Bytes == null || mp4Bytes.isEmpty()) {
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, "MP4 download failed", clockMs() - startedMs)
            return null
        }
        val decoded = mp4Decoder.decodeToFrames(mp4Bytes)
        if (decoded == null || decoded.frames.isEmpty()) {
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, "Canvas decode unavailable", clockMs() - startedMs)
            return null
        }
        val written = DesktopCanvasSequenceCodec.writeAtomically(targetFile, decoded)
        if (written == null) {
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, "Canvas cache write failed", clockMs() - startedMs)
            return null
        }
        scheduleDiskPruneIfNeeded()
        val ready = buildTrackCanvas(trackUri, videoUrl, written)
        rememberReady(trackUri, ready)
        finishDebug(
            eventId,
            DesktopDebugEventStatus.OK,
            "${ready.width}x${ready.height} · ${ready.frameCount}f",
            clockMs() - startedMs,
            targetFile.length(),
        )
        return ready
    }

    private suspend fun resolveCanvasUrlCached(trackUri: Uri): String? {
        val now = clockMs()
        synchronized(cacheLock) {
            val existing = urlCache[trackUri]
            if (existing != null) {
                if (now < existing.expiresAtMs) return existing.url
                urlCache.remove(trackUri)
            }
        }
        return when (val lookup = canvasUrlFetcher(trackUri)) {
            is CanvasUrlLookup.Found -> {
                val cleanUrl = lookup.videoUrl.trim().takeIf { isValidCanvasUrl(it) }
                val ttl = if (cleanUrl != null) URL_HIT_TTL_MS else URL_MISS_TTL_MS
                synchronized(cacheLock) { urlCache[trackUri] = UrlCacheEntry(cleanUrl, clockMs() + ttl) }
                cleanUrl
            }
            CanvasUrlLookup.None -> {
                synchronized(cacheLock) { urlCache[trackUri] = UrlCacheEntry(null, clockMs() + URL_MISS_TTL_MS) }
                null
            }
            CanvasUrlLookup.TransientFailure -> {
                synchronized(cacheLock) { urlCache[trackUri] = UrlCacheEntry(null, clockMs() + FAILURE_COOLDOWN_MS) }
                null
            }
        }
    }

    private fun rememberReady(trackUri: Uri, canvas: DesktopTrackCanvas) {
        synchronized(cacheLock) {
            readyCache[trackUri] = canvas
        }
    }

    private fun sequenceFileForUrl(videoUrl: String): File {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        return File(cacheDir, "${sha256Hex(videoUrl)}${DesktopCanvasSequenceCodec.FILE_EXTENSION}")
    }

    private fun touchIfStale(file: File) {
        val now = clockMs()
        if (now - file.lastModified() > TOUCH_INTERVAL_MS) {
            runCatching { file.setLastModified(now) }
        }
    }

    private fun scheduleDiskPruneIfNeeded() {
        val count = writeCounter.incrementAndGet()
        if (count != 1 && count % PRUNE_EVERY_WRITES != 0) return
        if (!pruneRunning.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                DesktopCanvasSequenceCodec.pruneCacheDir(cacheDir, maxDiskCacheBytes)
            } finally {
                pruneRunning.set(false)
            }
        }
    }

    private fun finishDebug(
        eventId: Long,
        status: DesktopDebugEventStatus,
        detail: String,
        durationMs: Long,
        bytes: Long? = null,
    ) {
        if (eventId > 0L) {
            debugMonitor?.finishEvent(
                id = eventId,
                status = status,
                detail = detail,
                durationMs = durationMs.coerceAtLeast(0L),
                bytes = bytes,
            )
        }
    }

    private fun buildTrackCanvas(
        trackUri: Uri,
        videoUrl: String,
        index: DesktopCanvasSequenceIndex,
    ): DesktopTrackCanvas = DesktopTrackCanvas(
        trackUri = trackUri,
        videoUrl = videoUrl,
        sequenceFile = index.file,
        width = index.width,
        height = index.height,
        frameCount = index.frameCount,
        durationMs = index.durationMs,
    )

    companion object {
        private const val TAG = "DesktopCanvasService"
        private const val CACHE_SUBDIR = "canvas"
        private const val MAX_URL_CACHE_ENTRIES = 128
        private const val MAX_READY_CACHE_ENTRIES = 32
        private const val MAX_MP4_BYTES = 16 * 1024 * 1024
        private const val URL_HIT_TTL_MS = 60 * 60_000L
        private const val URL_MISS_TTL_MS = 15 * 60_000L
        private const val FAILURE_COOLDOWN_MS = 30_000L
        private const val TOUCH_INTERVAL_MS = 60_000L
        private const val PRUNE_EVERY_WRITES = 6

        internal fun normalizeTrackUri(rawUri: Uri): Uri? {
            val trimmed = rawUri.trim()
            if (trimmed.isEmpty()) return null
            val canonical = canonicalUri(trimmed)
            return canonical.takeIf { it.startsWith("spotify:track:") }
        }

        internal fun isValidCanvasUrl(url: String): Boolean {
            val trimmed = url.trim()
            return trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
        }

        private suspend fun fetchSpotifyCanvasUrl(
            spotifyApiProvider: () -> SpotifyApi?,
            trackUri: Uri,
            logger: DesktopLogger,
        ): CanvasUrlLookup {
            val spotify = spotifyApiProvider()?.takeIf { it.ready.value }
                ?: return CanvasUrlLookup.TransientFailure
            return try {
                val canvas = spotify.extras.canvas(trackUri)
                val url = canvas?.videoUrl?.trim().orEmpty()
                if (url.isNotEmpty() && isValidCanvasUrl(url)) {
                    CanvasUrlLookup.Found(url)
                } else {
                    CanvasUrlLookup.None
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Spotify canvas lookup failed for $trackUri: ${e.message}")
                CanvasUrlLookup.TransientFailure
            }
        }

        private suspend fun downloadCanvasMp4(
            httpClient: OkHttpClient,
            videoUrl: String,
            logger: DesktopLogger,
        ): ByteArray? = withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(videoUrl).get().build()
                httpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val contentLength = resp.body.contentLength()
                    if (contentLength > MAX_MP4_BYTES.toLong()) return@use null
                    val bytes = resp.body.bytes()
                    if (bytes.isEmpty() || bytes.size > MAX_MP4_BYTES) null else bytes
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Canvas MP4 download failed: ${e.message}")
                null
            }
        }

        private fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }
}
