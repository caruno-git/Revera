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

internal sealed interface ParsedOsMediaEvent {
    data class Ready(val available: Boolean, val reason: String? = null) : ParsedOsMediaEvent
    data class Command(val command: DesktopMediaCommand) : ParsedOsMediaEvent
    data class Seek(val positionMs: Long) : ParsedOsMediaEvent
}

@Serializable
private data class RawOsMediaEvent(
    val type: String = "",
    val command: String? = null,
    val positionMs: Long? = null,
    val available: Boolean? = null,
    val reason: String? = null,
)

internal object OsMediaBridgeUtils {
    const val PAUSED_POSITION_TOLERANCE_MS = 1_000L
    const val PLAYING_DRIFT_TOLERANCE_MS = 1_500L

    fun artworkKeyFor(metadata: DesktopMediaMetadata): String {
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

    fun parseRawMediaEvent(
        json: Json,
        line: String,
        allowPlainCommand: Boolean,
        commandParser: (String) -> DesktopMediaCommand?,
    ): ParsedOsMediaEvent? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("{")) {
            if (!allowPlainCommand) return null
            val direct = commandParser(trimmed) ?: return null
            return ParsedOsMediaEvent.Command(direct)
        }
        if (!trimmed.endsWith("}")) return null
        val raw = try {
            json.decodeFromString(RawOsMediaEvent.serializer(), trimmed)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        return when (raw.type.trim().lowercase(Locale.ROOT)) {
            "ready" -> ParsedOsMediaEvent.Ready(
                available = raw.available == true,
                reason = raw.reason?.takeIf { it.isNotBlank() },
            )
            "command" -> {
                val cmd = raw.command?.let(commandParser) ?: return null
                ParsedOsMediaEvent.Command(cmd)
            }
            "seek" -> {
                val posMs = raw.positionMs ?: return null
                ParsedOsMediaEvent.Seek(posMs.coerceAtLeast(0L))
            }
            else -> null
        }
    }

    fun destroyProcess(proc: Process) {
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
}

internal class OsMediaBridgeSpec(
    val tag: String,
    val threadPrefix: String,
    val bridgeLabel: String,
    val readyLogMessage: String,
    val unavailableDefaultReason: String,
    val initialAvailable: Boolean,
    val hasCacheDir: Boolean,
    val rememberFailedArtwork: Boolean,
    val scheduleArtFetchOnReady: Boolean,
    val preStartCheck: () -> Boolean = { true },
    val preStartUnavailableLog: String? = null,
    val shouldLogStderrLine: (String) -> Boolean = { it.isNotBlank() },
    val formatCachedArtFile: (File) -> String,
    val encodePayload: (DesktopMediaMetadata, String?) -> Pair<String, String?>,
    val parseEvent: (String) -> ParsedOsMediaEvent?,
)

/**
 * Shared NDJSON subprocess host for OS media control bridges (Windows SMTC & Linux MPRIS2):
 * manages child process I/O threads, metadata tick deduplication, and background artwork caching.
 */
internal class OsMediaProcessHost(
    private val spec: OsMediaBridgeSpec,
    private val logger: DesktopLogger?,
    private val processStarter: () -> Process,
    private val clockMs: () -> Long,
    private val artworkCache: WindowsSmtcArtworkCache,
) : OsMediaController {

    private val lock = Any()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val available = AtomicBoolean(spec.initialAvailable)
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 32)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    private val artworkExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "${spec.threadPrefix}-art").apply { isDaemon = true }
    }

    private var process: Process? = null
    private var stdinWriter: BufferedWriter? = null
    private var readerThread: Thread? = null
    private var stderrThread: Thread? = null
    private var lastMetadata: DesktopMediaMetadata? = null
    private var lastSentMetadata: DesktopMediaMetadata? = null
    private var lastSentArtToken: String? = null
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
        if (!spec.preStartCheck()) {
            available.set(false)
            spec.preStartUnavailableLog?.let { logger?.info(spec.tag, it) }
            return
        }

        val proc = try {
            processStarter()
        } catch (e: IOException) {
            available.set(false)
            logger?.warn(spec.tag, "Unable to start ${spec.bridgeLabel} helper process", e)
            return
        } catch (e: SecurityException) {
            available.set(false)
            logger?.warn(spec.tag, "Security policy prevented starting ${spec.bridgeLabel} helper", e)
            return
        }

        synchronized(lock) {
            if (closed.get()) {
                OsMediaBridgeUtils.destroyProcess(proc)
                return
            }
            process = proc
            stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
        }

        val outReader = Thread({ readStdoutLoop(proc) }, "${spec.threadPrefix}-stdout").apply {
            isDaemon = true
            start()
        }
        val errReader = Thread({ drainStderrLoop(proc) }, "${spec.threadPrefix}-stderr").apply {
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
        val cachedArtValue = artworkCache.resolveCachedImageFile(
            coverUrl = metadata.coverUrl,
            coverLocalPath = metadata.coverLocalPath,
        )?.let(spec.formatCachedArtFile)
        val artKey = OsMediaBridgeUtils.artworkKeyFor(metadata)
        var scheduleArtFetch = false

        synchronized(lock) {
            lastMetadata = metadata
            if (spec.rememberFailedArtwork && cachedArtValue != null && failedArtworkKey == artKey) {
                failedArtworkKey = null
            }
            val blockedByFailure = spec.rememberFailedArtwork && artKey == failedArtworkKey
            if (cachedArtValue == null &&
                spec.hasCacheDir &&
                artKey.isNotEmpty() &&
                artKey != pendingArtworkKey &&
                !blockedByFailure
            ) {
                pendingArtworkKey = artKey
                scheduleArtFetch = true
            }
            if (available.get() && stdinWriter != null) {
                val (jsonLine, artToken) = spec.encodePayload(metadata, cachedArtValue)
                val artChanged = artToken != lastSentArtToken
                if (artChanged || !OsMediaBridgeUtils.shouldSkipUpdate(lastSentMetadata, lastSentPosMs, lastSentAtMs, metadata, nowMs)) {
                    writePayloadLocked(jsonLine, metadata, artToken, nowMs)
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
            lastSentArtToken = null
            pendingArtworkKey = null
            failedArtworkKey = null
        }

        try {
            writerToClose?.close()
        } catch (_: IOException) {
            logger?.debug(spec.tag, "${spec.bridgeLabel} stdin already closed during shutdown")
        }
        if (procToStop != null) {
            OsMediaBridgeUtils.destroyProcess(procToStop)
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
                        if (spec.rememberFailedArtwork) failedArtworkKey = artKey
                        return@synchronized
                    }
                    if (closed.get() || !available.get() || stdinWriter == null) return@synchronized
                    val current = lastMetadata ?: return@synchronized
                    if (OsMediaBridgeUtils.artworkKeyFor(current) != artKey) return@synchronized
                    val fetchedArtValue = spec.formatCachedArtFile(fetched)
                    val (jsonLine, artToken) = spec.encodePayload(current, fetchedArtValue)
                    if (artToken != lastSentArtToken) {
                        writePayloadLocked(jsonLine, current, artToken, nowMs)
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
                    val event = spec.parseEvent(line) ?: continue
                    handleEvent(event)
                }
            }
        } catch (e: IOException) {
            if (!closed.get()) {
                logger?.debug(spec.tag, "${spec.bridgeLabel} stdout closed: ${e.message}")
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
                    if (spec.shouldLogStderrLine(line)) {
                        logger?.debug(spec.tag, "${spec.bridgeLabel} stderr: $line")
                    }
                }
            }
        } catch (_: IOException) {
            return
        }
    }

    private fun handleEvent(event: ParsedOsMediaEvent) {
        when (event) {
            is ParsedOsMediaEvent.Ready -> handleReady(event)
            is ParsedOsMediaEvent.Command -> commandsFlow.tryEmit(event.command)
            is ParsedOsMediaEvent.Seek -> seekCommandsFlow.tryEmit(event.positionMs)
        }
    }

    private fun handleReady(event: ParsedOsMediaEvent.Ready) {
        available.set(event.available)
        if (!event.available) {
            logger?.warn(spec.tag, "${spec.bridgeLabel} unavailable: ${event.reason ?: spec.unavailableDefaultReason}")
            return
        }
        logger?.info(spec.tag, spec.readyLogMessage)
        val nowMs = clockMs()
        val pending = synchronized(lock) { lastMetadata } ?: return
        val cachedArtValue = artworkCache.resolveCachedImageFile(
            coverUrl = pending.coverUrl,
            coverLocalPath = pending.coverLocalPath,
        )?.let(spec.formatCachedArtFile)
        val artKey = OsMediaBridgeUtils.artworkKeyFor(pending)
        var scheduleArtFetch = false
        synchronized(lock) {
            lastMetadata?.let { current ->
                val currentKey = OsMediaBridgeUtils.artworkKeyFor(current)
                val artForCurrent = if (currentKey == artKey) cachedArtValue else null
                val (jsonLine, artToken) = spec.encodePayload(current, artForCurrent)
                writePayloadLocked(jsonLine, current, artToken, nowMs)
                val blockedByFailure = spec.rememberFailedArtwork && currentKey == failedArtworkKey
                if (spec.scheduleArtFetchOnReady &&
                    artForCurrent == null &&
                    spec.hasCacheDir &&
                    currentKey.isNotEmpty() &&
                    currentKey == artKey &&
                    currentKey != pendingArtworkKey &&
                    !blockedByFailure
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

    private fun writePayloadLocked(
        jsonLine: String,
        metadata: DesktopMediaMetadata,
        artToken: String?,
        nowMs: Long,
    ) {
        val writer = stdinWriter ?: return
        try {
            writer.write(jsonLine)
            writer.newLine()
            writer.flush()
            lastSentMetadata = metadata
            lastSentArtToken = artToken
            lastSentPosMs = metadata.positionMs.coerceAtLeast(0L)
            lastSentAtMs = nowMs
        } catch (e: IOException) {
            available.set(false)
            stdinWriter = null
            lastSentMetadata = null
            lastSentArtToken = null
            logger?.warn(spec.tag, "Failed to write metadata update to ${spec.bridgeLabel} helper", e)
        }
    }
}
