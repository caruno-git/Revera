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
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@Serializable
data class SmtcMetadataPayload(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String? = null,
    val coverLocalPath: String? = null,
    val coverImagePath: String? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val canNext: Boolean = true,
    val canPrevious: Boolean = true,
)

sealed interface SmtcEvent {
    data class Ready(val available: Boolean, val reason: String? = null) : SmtcEvent
    data class Command(val command: DesktopMediaCommand) : SmtcEvent
    data class Seek(val positionMs: Long) : SmtcEvent
}

@Serializable
private data class RawSmtcEvent(
    val type: String = "",
    val command: String? = null,
    val positionMs: Long? = null,
    val available: Boolean? = null,
    val reason: String? = null,
)

class WindowsSmtcBridge(
    private val logger: DesktopLogger? = null,
    private val processStarter: () -> Process = {
        ProcessBuilder(buildProcessCommand())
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
    private val available = AtomicBoolean(true)
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 32)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    private val artworkCache = WindowsSmtcArtworkCache(
        cacheDir = cacheDir,
        logger = logger,
        coverArtExtractor = coverArtExtractor,
        httpClient = httpClient,
        artworkDownloader = artworkDownloader,
    )
    private val artworkExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "revera-smtc-art").apply { isDaemon = true }
    }

    private var process: Process? = null
    private var stdinWriter: BufferedWriter? = null
    private var readerThread: Thread? = null
    private var stderrThread: Thread? = null
    private var lastMetadata: DesktopMediaMetadata? = null
    private var lastSentMetadata: DesktopMediaMetadata? = null
    private var lastSentCoverImagePath: String? = null
    private var lastSentPosMs: Long = 0L
    private var lastSentAtMs: Long = 0L
    private var pendingArtworkKey: String? = null

    override val supported: Boolean
        get() = !closed.get() && available.get()

    override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
    override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

    override fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        val proc = try {
            processStarter()
        } catch (e: IOException) {
            available.set(false)
            logger?.warn(TAG, "Unable to start Windows SMTC PowerShell host", e)
            return
        } catch (e: SecurityException) {
            available.set(false)
            logger?.warn(TAG, "Security policy prevented starting Windows SMTC host", e)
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

        val outReader = Thread({ readStdoutLoop(proc) }, "revera-smtc-stdout").apply {
            isDaemon = true
            start()
        }
        val errReader = Thread({ drainStderrLoop(proc) }, "revera-smtc-stderr").apply {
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
        val cachedCoverPath = artworkCache.resolveCachedImageFile(
            coverUrl = metadata.coverUrl,
            coverLocalPath = metadata.coverLocalPath,
        )?.absolutePath
        var scheduleArtFetch = false
        val artKey = artworkKeyFor(metadata)

        synchronized(lock) {
            lastMetadata = metadata
            if (cachedCoverPath == null && cacheDir != null && artKey.isNotEmpty() && artKey != pendingArtworkKey) {
                pendingArtworkKey = artKey
                scheduleArtFetch = true
            }
            if (available.get() && stdinWriter != null) {
                val coverChanged = cachedCoverPath != lastSentCoverImagePath
                if (coverChanged || !shouldSkipUpdate(lastSentMetadata, lastSentPosMs, lastSentAtMs, metadata, nowMs)) {
                    val payload = encodeMetadataPayload(metadata, coverImagePath = cachedCoverPath)
                    writePayloadLocked(payload, metadata, cachedCoverPath, nowMs)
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
            lastSentCoverImagePath = null
            pendingArtworkKey = null
        }

        try {
            writerToClose?.close()
        } catch (_: IOException) {
            logger?.debug(TAG, "SMTC stdin already closed during shutdown")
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
                    if (closed.get() || fetched == null || !available.get() || stdinWriter == null) return@synchronized
                    val current = lastMetadata ?: return@synchronized
                    if (artworkKeyFor(current) != artKey) return@synchronized
                    val imagePath = fetched.absolutePath
                    if (imagePath != lastSentCoverImagePath) {
                        val payload = encodeMetadataPayload(current, coverImagePath = imagePath)
                        writePayloadLocked(payload, current, imagePath, nowMs)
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
                logger?.debug(TAG, "Windows SMTC stdout closed: ${e.message}")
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
                    if (line.isNotBlank() && !line.startsWith("#< CLIXML")) {
                        logger?.debug(TAG, "SMTC stderr: $line")
                    }
                }
            }
        } catch (_: IOException) {
            return
        }
    }

    private fun handleEvent(event: SmtcEvent) {
        when (event) {
            is SmtcEvent.Ready -> {
                available.set(event.available)
                if (event.available) {
                    logger?.info(TAG, "Windows SMTC bridge ready")
                    val nowMs = clockMs()
                    val pending = synchronized(lock) { lastMetadata }
                    if (pending != null) {
                        val cachedCoverPath = artworkCache.resolveCachedImageFile(
                            coverUrl = pending.coverUrl,
                            coverLocalPath = pending.coverLocalPath,
                        )?.absolutePath
                        synchronized(lock) {
                            lastMetadata?.let { current ->
                                writePayloadLocked(
                                    encodeMetadataPayload(current, coverImagePath = cachedCoverPath),
                                    current,
                                    cachedCoverPath,
                                    nowMs,
                                )
                            }
                        }
                    }
                } else {
                    logger?.warn(TAG, "Windows SMTC unavailable: ${event.reason ?: "WinRT controls disabled"}")
                }
            }
            is SmtcEvent.Command -> {
                commandsFlow.tryEmit(event.command)
            }
            is SmtcEvent.Seek -> {
                seekCommandsFlow.tryEmit(event.positionMs)
            }
        }
    }

    private fun writePayloadLocked(
        jsonLine: String,
        metadata: DesktopMediaMetadata,
        coverImagePath: String?,
        nowMs: Long,
    ) {
        val writer = stdinWriter ?: return
        try {
            writer.write(jsonLine)
            writer.newLine()
            writer.flush()
            lastSentMetadata = metadata
            lastSentCoverImagePath = coverImagePath
            lastSentPosMs = metadata.positionMs.coerceAtLeast(0L)
            lastSentAtMs = nowMs
        } catch (e: IOException) {
            available.set(false)
            stdinWriter = null
            lastSentMetadata = null
            lastSentCoverImagePath = null
            logger?.warn(TAG, "Failed to send metadata update to Windows SMTC bridge", e)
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
        private const val TAG = "WindowsSmtc"
        const val PAUSED_POSITION_TOLERANCE_MS = 1_000L
        const val PLAYING_DRIFT_TOLERANCE_MS = 1_500L

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun artworkKeyFor(metadata: DesktopMediaMetadata): String {
            val local = metadata.coverLocalPath?.trim().orEmpty()
            val url = metadata.coverUrl?.trim().orEmpty()
            return if (local.isEmpty() && url.isEmpty()) "" else "$local|$url"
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

        fun toPayload(
            metadata: DesktopMediaMetadata,
            coverImagePath: String? = null,
        ): SmtcMetadataPayload = SmtcMetadataPayload(
            trackId = metadata.trackId,
            title = metadata.title,
            artist = metadata.artist,
            album = metadata.album,
            coverUrl = metadata.coverUrl,
            coverLocalPath = metadata.coverLocalPath,
            coverImagePath = coverImagePath,
            durationMs = metadata.durationMs.coerceAtLeast(0L),
            positionMs = metadata.positionMs.coerceAtLeast(0L),
            isPlaying = metadata.isPlaying,
            canNext = metadata.canNext,
            canPrevious = metadata.canPrevious,
        )

        fun encodeMetadataPayload(
            metadata: DesktopMediaMetadata,
            coverImagePath: String? = null,
        ): String = json.encodeToString(SmtcMetadataPayload.serializer(), toPayload(metadata, coverImagePath))

        fun parseCommandName(raw: String): DesktopMediaCommand? =
            when (raw.trim().uppercase(Locale.ROOT)) {
                "PLAY" -> DesktopMediaCommand.PLAY
                "PAUSE" -> DesktopMediaCommand.PAUSE
                "PLAYPAUSE", "PLAY_PAUSE", "TOGGLE_PLAY_PAUSE" -> DesktopMediaCommand.TOGGLE_PLAY_PAUSE
                "NEXT" -> DesktopMediaCommand.NEXT
                "PREVIOUS", "PREV" -> DesktopMediaCommand.PREVIOUS
                "STOP" -> DesktopMediaCommand.STOP
                else -> null
            }

        fun parseEventLine(line: String): SmtcEvent? {
            val trimmed = line.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            val raw = try {
                json.decodeFromString(RawSmtcEvent.serializer(), trimmed)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            return when (raw.type.trim().lowercase(Locale.ROOT)) {
                "ready" -> SmtcEvent.Ready(
                    available = raw.available == true,
                    reason = raw.reason?.takeIf { it.isNotBlank() },
                )
                "command" -> {
                    val cmd = raw.command?.let(::parseCommandName) ?: return null
                    SmtcEvent.Command(cmd)
                }
                "seek" -> {
                    val posMs = raw.positionMs ?: return null
                    SmtcEvent.Seek(posMs.coerceAtLeast(0L))
                }
                else -> null
            }
        }

        fun encodePowerShellScript(script: String): String =
            Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))

        fun buildProcessCommand(): List<String> = listOf(
            "powershell.exe",
            "-NoLogo",
            "-NoProfile",
            "-NonInteractive",
            "-OutputFormat",
            "Text",
            "-EncodedCommand",
            encodePowerShellScript(SMTC_POWERSHELL_SCRIPT),
        )

        internal val SMTC_POWERSHELL_SCRIPT: String
            get() = WINDOWS_SMTC_POWERSHELL_SCRIPT
    }
}
