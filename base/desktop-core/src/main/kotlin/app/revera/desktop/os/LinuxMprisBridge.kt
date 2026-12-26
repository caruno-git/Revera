/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@Serializable
data class MprisMetadataPayload(
    val playbackStatus: String,
    val trackObjectPath: String,
    val title: String,
    val artists: List<String>,
    val album: String,
    val artUrl: String? = null,
    val lengthUs: Long = 0L,
    val positionUs: Long = 0L,
    val canGoNext: Boolean = true,
    val canGoPrevious: Boolean = true,
)

sealed interface MprisEvent {
    data class Ready(val available: Boolean, val reason: String? = null) : MprisEvent
    data class Command(val command: DesktopMediaCommand) : MprisEvent
    data class Seek(val positionMs: Long) : MprisEvent
}

@Serializable
private data class RawMprisEvent(
    val type: String = "",
    val command: String? = null,
    val positionMs: Long? = null,
    val available: Boolean? = null,
    val reason: String? = null,
)

class LinuxMprisBridge(
    private val logger: DesktopLogger? = null,
    private val env: (String) -> String? = System::getenv,
    private val processStarter: () -> Process = {
        ProcessBuilder(buildPythonBridgeCommand())
            .redirectErrorStream(false)
            .start()
    },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val cacheDir: File? = null,
    coverArtExtractor: ((String) -> ByteArray?)? = null,
    httpClient: OkHttpClient? = null,
    artworkDownloader: ((String, File) -> File?)? = null,
) : OsMediaController {

    private val lock = Any()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val available = AtomicBoolean(hasSessionBus(env))
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 32)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    private val artworkCache = WindowsSmtcArtworkCache(
        cacheDir = cacheDir,
        logger = logger,
        coverArtExtractor = coverArtExtractor,
        httpClient = httpClient,
        artworkDownloader = artworkDownloader,
        typedExtensions = true,
        localArtworkSubdir = WindowsSmtcArtworkCache.MPRIS_ARTWORK_DIR,
        remoteArtworkSubdir = WindowsSmtcArtworkCache.MPRIS_ARTWORK_DIR,
    )
    private val artworkExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "revera-mpris-art").apply { isDaemon = true }
    }

    private var process: Process? = null
    private var stdinWriter: BufferedWriter? = null
    private var readerThread: Thread? = null
    private var stderrThread: Thread? = null
    private var lastMetadata: DesktopMediaMetadata? = null
    private var lastSentMetadata: DesktopMediaMetadata? = null
    private var lastSentArtUrl: String? = null
    private var lastSentPosMs: Long = 0L
    private var lastSentAtMs: Long = 0L
    private var pendingArtworkKey: String? = null
    private var failedArtworkKey: String? = null

    override val supported: Boolean
        get() = !closed.get() && available.get()

    override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
    override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

    override fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        if (!hasSessionBus(env)) {
            available.set(false)
            logger?.info(TAG, "D-Bus session bus not detected; Linux MPRIS2 disabled")
            return
        }

        val proc = try {
            processStarter()
        } catch (e: IOException) {
            available.set(false)
            logger?.warn(TAG, "Unable to start Linux MPRIS2 helper process", e)
            return
        } catch (e: SecurityException) {
            available.set(false)
            logger?.warn(TAG, "Security policy prevented starting Linux MPRIS2 helper", e)
            return
        }

        synchronized(lock) {
            if (closed.get()) {
                destroyProcess(proc)
                return
            }
            process = proc
            stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
        }

        val outReader = Thread({ readStdoutLoop(proc) }, "revera-mpris-stdout").apply {
            isDaemon = true
            start()
        }
        val errReader = Thread({ drainStderrLoop(proc) }, "revera-mpris-stderr").apply {
            isDaemon = true
            start()
        }
        synchronized(lock) {
            readerThread = outReader
            stderrThread = errReader
        }
    }

    override fun updateMetadata(metadata: DesktopMediaMetadata) {
        if (closed.get()) return
        val nowMs = clockMs()
        val cachedArtUri = artworkCache.resolveCachedImageFile(
            coverUrl = metadata.coverUrl,
            coverLocalPath = metadata.coverLocalPath,
        )?.let(WindowsSmtcArtworkCache::toFileUri)
        val artKey = artworkKeyFor(metadata)
        var scheduleArtFetch = false

        synchronized(lock) {
            lastMetadata = metadata
            if (cachedArtUri != null && failedArtworkKey == artKey) {
                failedArtworkKey = null
            }
            if (cachedArtUri == null &&
                cacheDir != null &&
                artKey.isNotEmpty() &&
                artKey != pendingArtworkKey &&
                artKey != failedArtworkKey
            ) {
                pendingArtworkKey = artKey
                scheduleArtFetch = true
            }
            if (available.get() && stdinWriter != null) {
                val payload = toMprisPayload(metadata, resolvedArtUrl = cachedArtUri)
                val artChanged = payload.artUrl != lastSentArtUrl
                if (artChanged || !shouldSkipUpdate(lastSentMetadata, lastSentPosMs, lastSentAtMs, metadata, nowMs)) {
                    writePayloadLocked(encodeMprisPayload(payload), metadata, payload.artUrl, nowMs)
                }
            }
        }

        if (scheduleArtFetch) {
            submitArtworkFetch(metadata, artKey)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        available.set(false)
        artworkExecutor.shutdownNow()
        val procToStop: Process?
        val writerToClose: BufferedWriter?
        val outThread: Thread?
        val errThread: Thread?
        synchronized(lock) {
            procToStop = process
            writerToClose = stdinWriter
            outThread = readerThread
            errThread = stderrThread
            process = null
            stdinWriter = null
            readerThread = null
            stderrThread = null
            lastSentMetadata = null
            lastSentArtUrl = null
            pendingArtworkKey = null
            failedArtworkKey = null
        }

        try {
            writerToClose?.close()
        } catch (_: IOException) {
            logger?.debug(TAG, "MPRIS stdin already closed during shutdown")
        }
        if (procToStop != null) {
            destroyProcess(procToStop)
        }
        outThread?.interrupt()
        errThread?.interrupt()
    }

    private fun submitArtworkFetch(metadata: DesktopMediaMetadata, artKey: String) {
        if (closed.get() || artworkExecutor.isShutdown) return
        try {
            artworkExecutor.execute {
                if (closed.get()) return@execute
                val fetched = artworkCache.fetchImageFile(metadata.coverUrl, metadata.coverLocalPath)
                val nowMs = clockMs()
                synchronized(lock) {
                    if (pendingArtworkKey == artKey) {
                        pendingArtworkKey = null
                    }
                    if (fetched == null) {
                        failedArtworkKey = artKey
                        return@synchronized
                    }
                    if (closed.get() || !available.get() || stdinWriter == null) return@synchronized
                    val current = lastMetadata ?: return@synchronized
                    if (artworkKeyFor(current) != artKey) return@synchronized
                    val fetchedUri = WindowsSmtcArtworkCache.toFileUri(fetched)
                    if (fetchedUri != lastSentArtUrl) {
                        val payload = toMprisPayload(current, resolvedArtUrl = fetchedUri)
                        writePayloadLocked(encodeMprisPayload(payload), current, payload.artUrl, nowMs)
                    }
                }
            }
        } catch (_: Exception) {
            synchronized(lock) {
                if (pendingArtworkKey == artKey) pendingArtworkKey = null
            }
        }
    }

    private fun readStdoutLoop(proc: Process) {
        try {
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                while (!closed.get()) {
                    val line = reader.readLine() ?: break
                    val event = parseEventLine(line) ?: continue
                    handleEvent(event)
                }
            }
        } catch (e: IOException) {
            if (!closed.get()) {
                logger?.debug(TAG, "Linux MPRIS2 stdout closed: ${e.message}")
            }
        } finally {
            if (!closed.get()) {
                available.set(false)
            }
        }
    }

    private fun drainStderrLoop(proc: Process) {
        try {
            BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { reader ->
                while (!closed.get()) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank()) {
                        logger?.debug(TAG, "MPRIS stderr: $line")
                    }
                }
            }
        } catch (_: IOException) {
            return
        }
    }

    private fun handleEvent(event: MprisEvent) {
        when (event) {
            is MprisEvent.Ready -> {
                available.set(event.available)
                if (event.available) {
                    logger?.info(TAG, "Linux MPRIS2 service published at $BUS_NAME")
                    val nowMs = clockMs()
                    val pending = synchronized(lock) { lastMetadata }
                    if (pending != null) {
                        val cachedArtUri = artworkCache.resolveCachedImageFile(
                            coverUrl = pending.coverUrl,
                            coverLocalPath = pending.coverLocalPath,
                        )?.let(WindowsSmtcArtworkCache::toFileUri)
                        val artKey = artworkKeyFor(pending)
                        var scheduleArtFetch = false
                        synchronized(lock) {
                            lastMetadata?.let { current ->
                                val currentKey = artworkKeyFor(current)
                                val artUriForCurrent = if (currentKey == artKey) cachedArtUri else null
                                val payload = toMprisPayload(current, resolvedArtUrl = artUriForCurrent)
                                writePayloadLocked(encodeMprisPayload(payload), current, payload.artUrl, nowMs)
                                if (artUriForCurrent == null &&
                                    cacheDir != null &&
                                    currentKey.isNotEmpty() &&
                                    currentKey == artKey &&
                                    currentKey != pendingArtworkKey &&
                                    currentKey != failedArtworkKey
                                ) {
                                    pendingArtworkKey = currentKey
                                    scheduleArtFetch = true
                                }
                            }
                        }
                        if (scheduleArtFetch) {
                            submitArtworkFetch(pending, artKey)
                        }
                    }
                } else {
                    logger?.warn(TAG, "Linux MPRIS2 unavailable: ${event.reason ?: "D-Bus bindings missing"}")
                }
            }
            is MprisEvent.Command -> {
                commandsFlow.tryEmit(event.command)
            }
            is MprisEvent.Seek -> {
                seekCommandsFlow.tryEmit(event.positionMs)
            }
        }
    }

    private fun writePayloadLocked(
        jsonLine: String,
        metadata: DesktopMediaMetadata,
        artUrl: String?,
        nowMs: Long,
    ) {
        val writer = stdinWriter ?: return
        try {
            writer.write(jsonLine)
            writer.newLine()
            writer.flush()
            lastSentMetadata = metadata
            lastSentArtUrl = artUrl
            lastSentPosMs = metadata.positionMs.coerceAtLeast(0L)
            lastSentAtMs = nowMs
        } catch (e: IOException) {
            available.set(false)
            stdinWriter = null
            lastSentMetadata = null
            lastSentArtUrl = null
            logger?.warn(TAG, "Failed to write metadata update to Linux MPRIS2 helper", e)
        }
    }

    private fun destroyProcess(proc: Process) {
        try {
            if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) {
                proc.destroy()
                if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            proc.destroyForcibly()
        }
    }

    companion object {
        const val BUS_NAME = "org.mpris.MediaPlayer2.revera"
        const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
        const val PAUSED_POSITION_TOLERANCE_MS = 1_000L
        const val PLAYING_DRIFT_TOLERANCE_MS = 1_500L
        private const val TRACK_PATH_PREFIX = "/org/mpris/MediaPlayer2/Track/"
        private const val TAG = "LinuxMpris"

        private val nonDbusSegmentChars = Regex("[^A-Za-z0-9_]")

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun artworkKeyFor(metadata: DesktopMediaMetadata): String {
            val local = metadata.coverLocalPath?.trim().orEmpty()
            val url = metadata.coverUrl?.trim().orEmpty()
            return if (local.isEmpty() && url.isEmpty()) "" else "$local|$url"
        }

        fun hasSessionBus(env: (String) -> String? = System::getenv): Boolean {
            val directAddress = env("DBUS_SESSION_BUS_ADDRESS")?.trim().orEmpty()
            if (directAddress.isNotEmpty()) return true
            val runtimeDir = env("XDG_RUNTIME_DIR")?.trim().orEmpty()
            return runtimeDir.isNotEmpty() && File(runtimeDir, "bus").exists()
        }

        fun buildTrackObjectPath(trackId: String): String {
            val cleaned = nonDbusSegmentChars.replace(trackId.trim(), "_")
                .trim('_')
                .take(96)
            return TRACK_PATH_PREFIX + cleaned.ifEmpty { "current" }
        }

        fun resolveArtUrl(coverLocalPath: String?, coverUrl: String?): String? {
            resolveDirectLocalImageUri(coverLocalPath)?.let { return it }
            val rawUrl = coverUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (rawUrl.startsWith("file:", ignoreCase = true)) {
                return if (WindowsSmtcArtworkCache.hasImageExtension(rawUrl)) {
                    WindowsSmtcArtworkCache.normalizeFileUri(rawUrl)
                } else {
                    null
                }
            }
            if (rawUrl.startsWith("http://", ignoreCase = true) ||
                rawUrl.startsWith("https://", ignoreCase = true) ||
                rawUrl.startsWith("spotify:image:", ignoreCase = true)
            ) {
                return WindowsSmtcArtworkCache.resolveArtworkUrlCandidates(rawUrl).firstOrNull()
            }
            return resolveDirectLocalImageUri(rawUrl)
        }

        private fun resolveDirectLocalImageUri(rawPath: String?): String? {
            val local = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (!WindowsSmtcArtworkCache.hasImageExtension(local)) return null
            return if (local.startsWith("file:", ignoreCase = true)) {
                WindowsSmtcArtworkCache.normalizeFileUri(local)
            } else {
                WindowsSmtcArtworkCache.toFileUri(File(local))
            }
        }

        fun shouldSkipUpdate(
            previous: DesktopMediaMetadata?,
            lastSentPosMs: Long,
            lastSentAtMs: Long,
            current: DesktopMediaMetadata,
            nowMs: Long,
        ): Boolean {
            if (previous == null) return false
            val curDur = current.durationMs.coerceAtLeast(0L)
            val prevDur = previous.durationMs.coerceAtLeast(0L)
            if (previous.trackId != current.trackId ||
                previous.title != current.title ||
                previous.artist != current.artist ||
                previous.album != current.album ||
                previous.coverUrl != current.coverUrl ||
                previous.coverLocalPath != current.coverLocalPath ||
                prevDur != curDur ||
                previous.isPlaying != current.isPlaying ||
                previous.canNext != current.canNext ||
                previous.canPrevious != current.canPrevious
            ) {
                return false
            }
            val curPos = current.positionMs.coerceAtLeast(0L)
            if (!current.isPlaying) {
                return abs(curPos - lastSentPosMs) < PAUSED_POSITION_TOLERANCE_MS
            }
            val elapsedMs = (nowMs - lastSentAtMs).coerceAtLeast(0L)
            val expectedPosMs = (lastSentPosMs + elapsedMs).let { projected ->
                if (curDur > 0L) projected.coerceAtMost(curDur) else projected
            }
            return abs(curPos - expectedPosMs) <= PLAYING_DRIFT_TOLERANCE_MS
        }

        fun toMprisPayload(
            metadata: DesktopMediaMetadata,
            resolvedArtUrl: String? = null,
        ): MprisMetadataPayload {
            val playbackStatus = when {
                metadata.isPlaying -> "Playing"
                metadata.trackId.isBlank() && metadata.title.isBlank() -> "Stopped"
                else -> "Paused"
            }
            val artists = metadata.artist
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf(metadata.artist.trim()).filter { it.isNotEmpty() } }

            return MprisMetadataPayload(
                playbackStatus = playbackStatus,
                trackObjectPath = buildTrackObjectPath(metadata.trackId),
                title = metadata.title,
                artists = artists,
                album = metadata.album,
                artUrl = resolvedArtUrl ?: resolveArtUrl(metadata.coverLocalPath, metadata.coverUrl),
                lengthUs = metadata.durationMs.coerceAtLeast(0L) * 1_000L,
                positionUs = metadata.positionMs.coerceAtLeast(0L) * 1_000L,
                canGoNext = metadata.canNext,
                canGoPrevious = metadata.canPrevious,
            )
        }

        fun encodeMprisPayload(payload: MprisMetadataPayload): String =
            json.encodeToString(MprisMetadataPayload.serializer(), payload)

        fun encodeMetadataPayload(
            metadata: DesktopMediaMetadata,
            resolvedArtUrl: String? = null,
        ): String = encodeMprisPayload(toMprisPayload(metadata, resolvedArtUrl))

        fun parseCommandName(name: String): DesktopMediaCommand? =
            when (name.trim().uppercase(Locale.ROOT)) {
                "PLAY" -> DesktopMediaCommand.PLAY
                "PAUSE" -> DesktopMediaCommand.PAUSE
                "PLAYPAUSE", "PLAY_PAUSE", "TOGGLE_PLAY_PAUSE" -> DesktopMediaCommand.TOGGLE_PLAY_PAUSE
                "NEXT" -> DesktopMediaCommand.NEXT
                "PREVIOUS", "PREV" -> DesktopMediaCommand.PREVIOUS
                "STOP" -> DesktopMediaCommand.STOP
                "RAISE", "SHOW_WINDOW" -> DesktopMediaCommand.SHOW_WINDOW
                "QUIT" -> DesktopMediaCommand.QUIT
                else -> null
            }

        fun parseEventLine(line: String): MprisEvent? {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return null
            if (!trimmed.startsWith("{")) {
                val direct = parseCommandName(trimmed) ?: return null
                return MprisEvent.Command(direct)
            }
            if (!trimmed.endsWith("}")) return null
            val raw = try {
                json.decodeFromString(RawMprisEvent.serializer(), trimmed)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            return when (raw.type.trim().lowercase(Locale.ROOT)) {
                "ready" -> MprisEvent.Ready(
                    available = raw.available == true,
                    reason = raw.reason?.takeIf { it.isNotBlank() },
                )
                "command" -> {
                    val cmd = raw.command?.let(::parseCommandName) ?: return null
                    MprisEvent.Command(cmd)
                }
                "seek" -> {
                    val posMs = raw.positionMs ?: return null
                    MprisEvent.Seek(posMs.coerceAtLeast(0L))
                }
                else -> null
            }
        }

        fun buildPythonBridgeCommand(): List<String> = listOf(
            "python3",
            "-u",
            "-c",
            PYTHON_MPRIS_SCRIPT,
        )

        internal val PYTHON_MPRIS_SCRIPT: String =
            buildLinuxMprisPythonScript(BUS_NAME, OBJECT_PATH)
    }
}
