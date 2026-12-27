/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.Base64
import java.util.Locale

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

class WindowsSmtcBridge(
    logger: DesktopLogger? = null,
    processStarter: () -> Process = {
        ProcessBuilder(buildProcessCommand())
            .redirectErrorStream(false)
            .start()
    },
    clockMs: () -> Long = System::currentTimeMillis,
    cacheDir: File? = null,
    coverArtExtractor: ((String) -> ByteArray?)? = null,
    httpClient: OkHttpClient? = null,
    artworkDownloader: ((String, File) -> File?)? = null,
) : OsMediaController {

    private val host = OsMediaProcessHost(
        spec = OsMediaBridgeSpec(
            tag = TAG,
            threadPrefix = "revera-smtc",
            bridgeLabel = "Windows SMTC",
            readyLogMessage = "Windows SMTC bridge ready",
            unavailableDefaultReason = "WinRT controls disabled",
            initialAvailable = true,
            hasCacheDir = cacheDir != null,
            rememberFailedArtwork = false,
            scheduleArtFetchOnReady = false,
            shouldLogStderrLine = { line -> line.isNotBlank() && !line.startsWith("#< CLIXML") },
            formatCachedArtFile = { it.absolutePath },
            encodePayload = { metadata, cachedCoverPath ->
                encodeMetadataPayload(metadata, coverImagePath = cachedCoverPath) to cachedCoverPath
            },
            parseEvent = { line ->
                OsMediaBridgeUtils.parseRawMediaEvent(
                    json = json,
                    line = line,
                    allowPlainCommand = false,
                    commandParser = ::parseCommandName,
                )
            },
        ),
        logger = logger,
        processStarter = processStarter,
        clockMs = clockMs,
        artworkCache = WindowsSmtcArtworkCache(
            cacheDir = cacheDir,
            logger = logger,
            coverArtExtractor = coverArtExtractor,
            httpClient = httpClient,
            artworkDownloader = artworkDownloader,
        ),
    )

    override val supported: Boolean
        get() = host.supported

    override val commands: SharedFlow<DesktopMediaCommand>
        get() = host.commands

    override val seekCommands: SharedFlow<Long>
        get() = host.seekCommands

    override fun start() = host.start()

    override fun updateMetadata(metadata: DesktopMediaMetadata) = host.updateMetadata(metadata)

    override fun close() = host.close()

    companion object {
        private const val TAG = "WindowsSmtc"
        const val PAUSED_POSITION_TOLERANCE_MS = OsMediaBridgeUtils.PAUSED_POSITION_TOLERANCE_MS
        const val PLAYING_DRIFT_TOLERANCE_MS = OsMediaBridgeUtils.PLAYING_DRIFT_TOLERANCE_MS

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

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
            when (val parsed = OsMediaBridgeUtils.parseRawMediaEvent(json, line, allowPlainCommand = false, ::parseCommandName)) {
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
