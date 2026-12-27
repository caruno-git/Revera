/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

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

class WindowsSmtcBridge internal constructor(
    logger: DesktopLogger?,
    processStarter: () -> Process,
    clockMs: () -> Long,
    cacheDir: File?,
    coverArtExtractor: ((String) -> ByteArray?)?,
    httpClient: OkHttpClient?,
    artworkDownloader: ((String, File) -> File?)?,
    nativeBackend: WindowsSmtcNativeBackend?,
) : OsMediaController {

    constructor(
        logger: DesktopLogger? = null,
        processStarter: () -> Process = DEFAULT_PROCESS_STARTER,
        clockMs: () -> Long = System::currentTimeMillis,
        cacheDir: File? = null,
        coverArtExtractor: ((String) -> ByteArray?)? = null,
        httpClient: OkHttpClient? = null,
        artworkDownloader: ((String, File) -> File?)? = null,
    ) : this(
        logger = logger,
        processStarter = processStarter,
        clockMs = clockMs,
        cacheDir = cacheDir,
        coverArtExtractor = coverArtExtractor,
        httpClient = httpClient,
        artworkDownloader = artworkDownloader,
        nativeBackend = if (processStarter === DEFAULT_PROCESS_STARTER) NativeWindowsSmtc else null,
    )

    private val artworkCache = WindowsSmtcArtworkCache(
        cacheDir = cacheDir,
        logger = logger,
        coverArtExtractor = coverArtExtractor,
        httpClient = httpClient,
        artworkDownloader = artworkDownloader,
    )

    private val createProcessHost: () -> OsMediaProcessHost = {
        OsMediaProcessHost(
            spec = OsMediaBridgeSpec(
                tag = TAG,
                threadPrefix = "revera-smtc",
                bridgeLabel = "Windows SMTC",
                readyLogMessage = READY_LOG_MESSAGE,
                unavailableDefaultReason = UNAVAILABLE_DEFAULT_REASON,
                initialAvailable = true,
                hasCacheDir = cacheDir != null,
                rememberFailedArtwork = false,
                scheduleArtFetchOnReady = false,
                shouldLogStderrLine = { line -> line.isNotBlank() && !line.startsWith("#< CLIXML") },
                formatCachedArtFile = { it.absolutePath },
                encodePayload = { metadata, cachedCoverPath ->
                    encodeMetadataPayload(metadata, coverImagePath = cachedCoverPath) to cachedCoverPath
                },
                parseEvent = ::parseRawEvent,
            ),
            logger = logger,
            processStarter = processStarter,
            clockMs = clockMs,
            artworkCache = artworkCache,
        )
    }

    private val delegate: OsMediaController = if (nativeBackend != null && nativeBackend.isAvailable()) {
        NativeWindowsSmtcController(
            backend = nativeBackend,
            fallbackFactory = createProcessHost,
            logger = logger,
            clockMs = clockMs,
            artworkCache = artworkCache,
            hasCacheDir = cacheDir != null,
        )
    } else {
        createProcessHost()
    }

    internal val isUsingNativeBackend: Boolean
        get() = (delegate as? NativeWindowsSmtcController)?.isNativeModeActive == true

    override val supported: Boolean
        get() = delegate.supported

    override val commands: SharedFlow<DesktopMediaCommand>
        get() = delegate.commands

    override val seekCommands: SharedFlow<Long>
        get() = delegate.seekCommands

    override fun start() = delegate.start()

    override fun updateMetadata(metadata: DesktopMediaMetadata) = delegate.updateMetadata(metadata)

    override fun close() = delegate.close()

    private class NativeWindowsSmtcController(
        private val backend: WindowsSmtcNativeBackend,
        private val fallbackFactory: () -> OsMediaProcessHost,
        private val logger: DesktopLogger?,
        private val clockMs: () -> Long,
        private val artworkCache: WindowsSmtcArtworkCache,
        private val hasCacheDir: Boolean,
    ) : OsMediaController {

        private val lock = Any()
        private val started = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)
        private val available = AtomicBoolean(true)
        private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 32)
        private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)
        private val artworkExecutorLazy = lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "revera-smtc-art").apply { isDaemon = true }
            }
        }

        @Volatile
        private var fallbackHost: OsMediaProcessHost? = null

        private var fallbackScope: CoroutineScope? = null
        private var nativeActive: Boolean = false
        private var pollerThread: Thread? = null
        private var lastMetadata: DesktopMediaMetadata? = null
        private var lastSentMetadata: DesktopMediaMetadata? = null
        private var lastSentArtPath: String? = null
        private var lastSentPosMs: Long = 0L
        private var lastSentAtMs: Long = 0L
        private var pendingArtworkKey: String? = null

        val isNativeModeActive: Boolean
            get() = fallbackHost == null

        override val supported: Boolean
            get() {
                if (closed.get()) return false
                val fb = fallbackHost
                return if (fb != null) fb.supported else available.get()
            }

        override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
        override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

        override fun start() {
            if (closed.get() || !started.compareAndSet(false, true)) return
            if (!backend.start()) {
                logger?.warn(TAG, "Native Windows SMTC failed to start; falling back to PowerShell bridge")
                activateFallbackHost()
                return
            }

            val poller = Thread({ pollEventsLoop() }, "revera-smtc-events").apply {
                isDaemon = true
            }
            val pendingToFlush: DesktopMediaMetadata?
            synchronized(lock) {
                if (closed.get()) {
                    backend.close()
                    return
                }
                nativeActive = true
                pollerThread = poller
                pendingToFlush = lastMetadata
                poller.start()
            }
            if (pendingToFlush != null) {
                updateMetadata(pendingToFlush)
            }
        }

        override fun updateMetadata(metadata: DesktopMediaMetadata) {
            if (closed.get()) return
            fallbackHost?.let { host ->
                host.updateMetadata(metadata)
                return
            }

            val nowMs = clockMs()
            val cachedArtPath = artworkCache.resolveCachedImageFile(
                coverUrl = metadata.coverUrl,
                coverLocalPath = metadata.coverLocalPath,
            )?.absolutePath
            val artKey = OsMediaBridgeUtils.artworkKeyFor(metadata)
            var scheduleArtFetch = false
            var delegatedFallback: OsMediaProcessHost? = null

            synchronized(lock) {
                val activeFallback = fallbackHost
                if (activeFallback != null) {
                    delegatedFallback = activeFallback
                    return@synchronized
                }
                lastMetadata = metadata
                if (cachedArtPath == null &&
                    hasCacheDir &&
                    artKey.isNotEmpty() &&
                    artKey != pendingArtworkKey
                ) {
                    pendingArtworkKey = artKey
                    scheduleArtFetch = true
                }
                if (nativeActive && available.get()) {
                    val artChanged = cachedArtPath != lastSentArtPath
                    if (artChanged || !OsMediaBridgeUtils.shouldSkipUpdate(lastSentMetadata, lastSentPosMs, lastSentAtMs, metadata, nowMs)) {
                        val jsonLine = encodeMetadataPayload(metadata, coverImagePath = cachedArtPath)
                        sendPayloadLocked(jsonLine, metadata, cachedArtPath, nowMs)
                    }
                }
            }

            delegatedFallback?.let { host ->
                host.updateMetadata(metadata)
                return
            }
            if (scheduleArtFetch) {
                submitArtworkFetch(metadata, artKey)
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            available.set(false)
            if (artworkExecutorLazy.isInitialized()) {
                artworkExecutorLazy.value.shutdownNow()
            }
            val wasNative: Boolean
            val poller: Thread?
            val fbHost: OsMediaProcessHost?
            val fbScope: CoroutineScope?
            synchronized(lock) {
                wasNative = nativeActive
                poller = pollerThread
                fbHost = fallbackHost
                fbScope = fallbackScope
                nativeActive = false
                pollerThread = null
                fallbackHost = null
                fallbackScope = null
                lastSentMetadata = null
                lastSentArtPath = null
                pendingArtworkKey = null
            }
            fbScope?.cancel()
            fbHost?.close()
            if (wasNative) {
                backend.close()
            }
            poller?.interrupt()
        }

        private fun activateFallbackHost() {
            val host = fallbackFactory()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val pendingToReplay: DesktopMediaMetadata?
            synchronized(lock) {
                if (closed.get()) {
                    scope.cancel()
                    host.close()
                    return
                }
                fallbackHost = host
                fallbackScope = scope
                pendingToReplay = lastMetadata
            }
            scope.launch { host.commands.collect { commandsFlow.tryEmit(it) } }
            scope.launch { host.seekCommands.collect { seekCommandsFlow.tryEmit(it) } }
            host.start()
            if (pendingToReplay != null) {
                host.updateMetadata(pendingToReplay)
            }
        }

        private fun submitArtworkFetch(metadata: DesktopMediaMetadata, artKey: String) {
            if (closed.get()) return
            val executor = artworkExecutorLazy.value
            if (executor.isShutdown) return
            try {
                executor.execute {
                    if (closed.get() || fallbackHost != null) return@execute
                    val fetched = artworkCache.fetchImageFile(metadata.coverUrl, metadata.coverLocalPath)
                    val nowMs = clockMs()
                    synchronized(lock) {
                        if (pendingArtworkKey == artKey) {
                            pendingArtworkKey = null
                        }
                        if (fetched == null || closed.get() || !nativeActive || !available.get() || fallbackHost != null) {
                            return@synchronized
                        }
                        val current = lastMetadata ?: return@synchronized
                        if (OsMediaBridgeUtils.artworkKeyFor(current) != artKey) return@synchronized
                        val fetchedPath = fetched.absolutePath
                        if (fetchedPath != lastSentArtPath) {
                            val jsonLine = encodeMetadataPayload(current, coverImagePath = fetchedPath)
                            sendPayloadLocked(jsonLine, current, fetchedPath, nowMs)
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                synchronized(lock) {
                    if (pendingArtworkKey == artKey) pendingArtworkKey = null
                }
            }
        }

        private fun pollEventsLoop() {
            try {
                while (!closed.get()) {
                    val line = backend.pollEvent(NATIVE_POLL_TIMEOUT_MS) ?: continue
                    if (line == NativeWindowsSmtc.CLOSED_SENTINEL) break
                    val event = parseRawEvent(line) ?: continue
                    when (event) {
                        is ParsedOsMediaEvent.Ready -> handleReady(event)
                        is ParsedOsMediaEvent.Command -> commandsFlow.tryEmit(event.command)
                        is ParsedOsMediaEvent.Seek -> seekCommandsFlow.tryEmit(event.positionMs)
                    }
                }
            } finally {
                if (!closed.get()) {
                    available.set(false)
                }
            }
        }

        private fun handleReady(event: ParsedOsMediaEvent.Ready) {
            available.set(event.available)
            if (!event.available) {
                logger?.warn(TAG, "Windows SMTC unavailable: ${event.reason ?: UNAVAILABLE_DEFAULT_REASON}")
                return
            }
            logger?.info(TAG, READY_LOG_MESSAGE)
            val nowMs = clockMs()
            val pending = synchronized(lock) { lastMetadata } ?: return
            val cachedArtPath = artworkCache.resolveCachedImageFile(
                coverUrl = pending.coverUrl,
                coverLocalPath = pending.coverLocalPath,
            )?.absolutePath
            val artKey = OsMediaBridgeUtils.artworkKeyFor(pending)
            synchronized(lock) {
                if (closed.get() || !nativeActive || !available.get()) return@synchronized
                val current = lastMetadata ?: return@synchronized
                val currentKey = OsMediaBridgeUtils.artworkKeyFor(current)
                val artForCurrent = if (currentKey == artKey) cachedArtPath else null
                if (lastSentMetadata != current || lastSentArtPath != artForCurrent) {
                    val jsonLine = encodeMetadataPayload(current, coverImagePath = artForCurrent)
                    sendPayloadLocked(jsonLine, current, artForCurrent, nowMs)
                }
            }
        }

        private fun sendPayloadLocked(
            jsonLine: String,
            metadata: DesktopMediaMetadata,
            artPath: String?,
            nowMs: Long,
        ) {
            if (backend.updateMetadata(jsonLine)) {
                lastSentMetadata = metadata
                lastSentArtPath = artPath
                lastSentPosMs = metadata.positionMs.coerceAtLeast(0L)
                lastSentAtMs = nowMs
            } else {
                available.set(false)
                lastSentMetadata = null
                lastSentArtPath = null
                logger?.warn(TAG, "Failed to push metadata update to native Windows SMTC bridge")
            }
        }
    }

    companion object {
        private const val TAG = "WindowsSmtc"
        private const val READY_LOG_MESSAGE = "Windows SMTC bridge ready"
        private const val UNAVAILABLE_DEFAULT_REASON = "WinRT controls disabled"
        private const val NATIVE_POLL_TIMEOUT_MS = 1_000L
        const val PAUSED_POSITION_TOLERANCE_MS = OsMediaBridgeUtils.PAUSED_POSITION_TOLERANCE_MS
        const val PLAYING_DRIFT_TOLERANCE_MS = OsMediaBridgeUtils.PLAYING_DRIFT_TOLERANCE_MS

        private val DEFAULT_PROCESS_STARTER: () -> Process = {
            ProcessBuilder(buildProcessCommand())
                .redirectErrorStream(false)
                .start()
        }

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun parseRawEvent(line: String): ParsedOsMediaEvent? =
            OsMediaBridgeUtils.parseRawMediaEvent(
                json = json,
                line = line,
                allowPlainCommand = false,
                commandParser = ::parseCommandName,
            )

        internal fun createWithNativeBackend(
            nativeBackend: WindowsSmtcNativeBackend?,
            logger: DesktopLogger? = null,
            processStarter: () -> Process = DEFAULT_PROCESS_STARTER,
            clockMs: () -> Long = System::currentTimeMillis,
            cacheDir: File? = null,
            coverArtExtractor: ((String) -> ByteArray?)? = null,
            httpClient: OkHttpClient? = null,
            artworkDownloader: ((String, File) -> File?)? = null,
        ): WindowsSmtcBridge = WindowsSmtcBridge(
            logger = logger,
            processStarter = processStarter,
            clockMs = clockMs,
            cacheDir = cacheDir,
            coverArtExtractor = coverArtExtractor,
            httpClient = httpClient,
            artworkDownloader = artworkDownloader,
            nativeBackend = nativeBackend,
        )

        fun shouldSkipUpdate(
            previous: DesktopMediaMetadata?,
            lastSentPosMs: Long,
            lastSentAtMs: Long,
            current: DesktopMediaMetadata,
            nowMs: Long,
        ): Boolean = OsMediaBridgeUtils.shouldSkipUpdate(previous, lastSentPosMs, lastSentAtMs, current, nowMs)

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

        fun parseEventLine(line: String): SmtcEvent? =
            when (val parsed = parseRawEvent(line)) {
                is ParsedOsMediaEvent.Ready -> SmtcEvent.Ready(parsed.available, parsed.reason)
                is ParsedOsMediaEvent.Command -> SmtcEvent.Command(parsed.command)
                is ParsedOsMediaEvent.Seek -> SmtcEvent.Seek(parsed.positionMs)
                null -> null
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
