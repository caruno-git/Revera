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
import java.util.Locale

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

class LinuxMprisBridge(
    logger: DesktopLogger? = null,
    env: (String) -> String? = System::getenv,
    processStarter: () -> Process = {
        ProcessBuilder(buildPythonBridgeCommand())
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
            threadPrefix = "revera-mpris",
            bridgeLabel = "Linux MPRIS2",
            readyLogMessage = "Linux MPRIS2 service published at $BUS_NAME",
            unavailableDefaultReason = "D-Bus bindings missing",
            initialAvailable = hasSessionBus(env),
            hasCacheDir = cacheDir != null,
            rememberFailedArtwork = true,
            scheduleArtFetchOnReady = true,
            preStartCheck = { hasSessionBus(env) },
            preStartUnavailableLog = "D-Bus session bus not detected; Linux MPRIS2 disabled",
            formatCachedArtFile = WindowsSmtcArtworkCache::toFileUri,
            encodePayload = { metadata, cachedArtUri ->
                val payload = toMprisPayload(metadata, resolvedArtUrl = cachedArtUri)
                encodeMprisPayload(payload) to payload.artUrl
            },
            parseEvent = { line ->
                OsMediaBridgeUtils.parseRawMediaEvent(
                    json = json,
                    line = line,
                    allowPlainCommand = true,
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
            typedExtensions = true,
            localArtworkSubdir = WindowsSmtcArtworkCache.MPRIS_ARTWORK_DIR,
            remoteArtworkSubdir = WindowsSmtcArtworkCache.MPRIS_ARTWORK_DIR,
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
        const val BUS_NAME = "org.mpris.MediaPlayer2.revera"
        const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
        const val PAUSED_POSITION_TOLERANCE_MS = OsMediaBridgeUtils.PAUSED_POSITION_TOLERANCE_MS
        const val PLAYING_DRIFT_TOLERANCE_MS = OsMediaBridgeUtils.PLAYING_DRIFT_TOLERANCE_MS
        private const val TRACK_PATH_PREFIX = "/org/mpris/MediaPlayer2/Track/"
        private const val TAG = "LinuxMpris"

        private val nonDbusSegmentChars = Regex("[^A-Za-z0-9_]")

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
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
        ): Boolean = OsMediaBridgeUtils.shouldSkipUpdate(previous, lastSentPosMs, lastSentAtMs, current, nowMs)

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

        fun parseEventLine(line: String): MprisEvent? =
            when (val parsed = OsMediaBridgeUtils.parseRawMediaEvent(json, line, allowPlainCommand = true, ::parseCommandName)) {
                is ParsedOsMediaEvent.Ready -> MprisEvent.Ready(parsed.available, parsed.reason)
                is ParsedOsMediaEvent.Command -> MprisEvent.Command(parsed.command)
                is ParsedOsMediaEvent.Seek -> MprisEvent.Seek(parsed.positionMs)
                null -> null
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
