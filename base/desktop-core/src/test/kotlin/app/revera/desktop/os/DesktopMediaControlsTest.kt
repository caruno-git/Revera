/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopPlaybackAdapters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class DesktopMediaControlsTest {

    @Test
    fun windowsSmtcEncodesMetadataAndParsesEvents() {
        val metadata = DesktopMediaMetadata(
            trackId = "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
            title = "Midnight \"City\"",
            artist = "M83",
            album = "Hurry Up, We're Dreaming",
            coverUrl = "https://i.scdn.co/image/cover123",
            durationMs = 243_000L,
            positionMs = 15_500L,
            isPlaying = true,
            canNext = true,
            canPrevious = false,
        )

        val encoded = WindowsSmtcBridge.encodeMetadataPayload(metadata)
        assertFalse(encoded.contains('\n'), "Metadata payload must be single-line NDJSON")

        val decoded = Json.decodeFromString(SmtcMetadataPayload.serializer(), encoded)
        assertEquals(metadata.trackId, decoded.trackId)
        assertEquals(metadata.title, decoded.title)
        assertEquals(metadata.artist, decoded.artist)
        assertEquals(metadata.album, decoded.album)
        assertEquals(metadata.coverUrl, decoded.coverUrl)
        assertEquals(243_000L, decoded.durationMs)
        assertEquals(15_500L, decoded.positionMs)
        assertTrue(decoded.isPlaying)
        assertTrue(decoded.canNext)
        assertFalse(decoded.canPrevious)

        assertEquals(
            SmtcEvent.Ready(available = true),
            WindowsSmtcBridge.parseEventLine("""{"type":"ready","available":true}"""),
        )
        assertEquals(
            SmtcEvent.Ready(available = false, reason = "WinRT missing"),
            WindowsSmtcBridge.parseEventLine("""{"type":"ready","available":false,"reason":"WinRT missing"}"""),
        )
        assertEquals(
            SmtcEvent.Command(DesktopMediaCommand.PLAY),
            WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"PLAY"}"""),
        )
        assertEquals(
            SmtcEvent.Command(DesktopMediaCommand.PAUSE),
            WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"pause"}"""),
        )
        assertEquals(
            SmtcEvent.Command(DesktopMediaCommand.NEXT),
            WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"NEXT"}"""),
        )
        assertEquals(
            SmtcEvent.Command(DesktopMediaCommand.PREVIOUS),
            WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"PREVIOUS"}"""),
        )
        assertEquals(
            SmtcEvent.Command(DesktopMediaCommand.STOP),
            WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"STOP"}"""),
        )
        assertEquals(
            SmtcEvent.Seek(42_000L),
            WindowsSmtcBridge.parseEventLine("""{"type":"seek","positionMs":42000}"""),
        )
        assertEquals(
            SmtcEvent.Seek(0L),
            WindowsSmtcBridge.parseEventLine("""{"type":"seek","positionMs":-500}"""),
        )
        assertNull(WindowsSmtcBridge.parseEventLine("not json"))
        assertNull(WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"UNKNOWN"}"""))
    }

    @Test
    fun windowsSmtcDeduplicatesSteadyPlaybackAndPausedTicksAndIncludesWorkingSetTrim() {
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("SetProcessWorkingSetSize"))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("TrimMemory"))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("lastMetaKey"))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("lastCoverUrl"))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("InMemoryRandomAccessStream"))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("CreateFromStream"))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("buttonArgsType"))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("raw == \"6\""))
        assertTrue(WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT.contains("raw == \"7\""))

        var nowMs = 10_000L
        val fakeProcess = FakeSmtcProcess()
        val bridge = WindowsSmtcBridge(
            processStarter = { fakeProcess },
            clockMs = { nowMs },
        )

        try {
            bridge.start()
            val base = DesktopMediaMetadata(
                trackId = "track-42",
                title = "Starlight",
                artist = "Muse",
                album = "Black Holes and Revelations",
                coverUrl = "https://example.org/cover.jpg",
                durationMs = 240_000L,
                positionMs = 5_000L,
                isPlaying = true,
                canNext = true,
                canPrevious = true,
            )

            // Initial payload writes once.
            bridge.updateMetadata(base)
            assertEquals(1, fakeProcess.writtenLines().size)

            // Steady playing ticks within +-1.5s of elapsed wall clock are skipped completely.
            nowMs += 1_000L
            bridge.updateMetadata(base.copy(positionMs = 6_100L))
            nowMs += 4_000L
            bridge.updateMetadata(base.copy(positionMs = 9_900L))
            assertEquals(1, fakeProcess.writtenLines().size)

            // User seek (+60s jump) exceeds 1.5s drift and flushes immediately.
            nowMs += 500L
            bridge.updateMetadata(base.copy(positionMs = 75_000L))
            assertEquals(2, fakeProcess.writtenLines().size)

            // Transition to paused flushes immediately.
            nowMs += 200L
            val paused = base.copy(positionMs = 75_200L, isPlaying = false)
            bridge.updateMetadata(paused)
            assertEquals(3, fakeProcess.writtenLines().size)

            // Repeated paused ticks within 1s tolerance are skipped.
            nowMs += 5_000L
            bridge.updateMetadata(paused.copy(positionMs = 75_200L))
            bridge.updateMetadata(paused.copy(positionMs = 76_000L))
            assertEquals(3, fakeProcess.writtenLines().size)

            // Paused seek >= 1s flushes immediately.
            bridge.updateMetadata(paused.copy(positionMs = 120_000L))
            assertEquals(4, fakeProcess.writtenLines().size)

            // Track change flushes immediately even at same position.
            bridge.updateMetadata(paused.copy(trackId = "track-43", title = "Supermassive Black Hole", positionMs = 120_000L))
            assertEquals(5, fakeProcess.writtenLines().size)
        } finally {
            bridge.close()
            fakeProcess.closeStreams()
        }
    }

    @Test
    fun linuxMprisEncodesMetadataSanitizesPathsAndParsesCommands(@TempDir tempDir: Path) {
        val localCover = tempDir.resolve("cover.jpg").toFile()
        val metadata = DesktopMediaMetadata(
            trackId = "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
            title = "Instant Crush",
            artist = "Daft Punk, Julian Casablancas",
            album = "Random Access Memories",
            coverUrl = "https://example.org/ignored.jpg",
            coverLocalPath = localCover.absolutePath,
            durationMs = 337_000L,
            positionMs = 60_000L,
            isPlaying = true,
            canNext = true,
            canPrevious = true,
        )

        val payload = LinuxMprisBridge.toMprisPayload(metadata)
        assertEquals("Playing", payload.playbackStatus)
        assertEquals(
            "/org/mpris/MediaPlayer2/Track/spotify_track_4cOdK2wGLETKBW3PvgPWqT",
            payload.trackObjectPath,
        )
        assertEquals(listOf("Daft Punk", "Julian Casablancas"), payload.artists)
        assertEquals(337_000_000L, payload.lengthUs)
        assertEquals(60_000_000L, payload.positionUs)
        assertTrue(payload.artUrl.orEmpty().startsWith("file:"))

        val encoded = LinuxMprisBridge.encodeMetadataPayload(metadata)
        assertFalse(encoded.contains('\n'))
        val decoded = Json.decodeFromString(MprisMetadataPayload.serializer(), encoded)
        assertEquals(payload, decoded)

        val stoppedPayload = LinuxMprisBridge.toMprisPayload(
            DesktopMediaMetadata(trackId = "", title = "", artist = "", album = "", isPlaying = false),
        )
        assertEquals("Stopped", stoppedPayload.playbackStatus)
        assertEquals("/org/mpris/MediaPlayer2/Track/current", stoppedPayload.trackObjectPath)

        assertEquals(DesktopMediaCommand.PLAY, LinuxMprisBridge.parseCommandName("Play"))
        assertEquals(DesktopMediaCommand.PAUSE, LinuxMprisBridge.parseCommandName("Pause"))
        assertEquals(DesktopMediaCommand.TOGGLE_PLAY_PAUSE, LinuxMprisBridge.parseCommandName("PlayPause"))
        assertEquals(DesktopMediaCommand.NEXT, LinuxMprisBridge.parseCommandName("Next"))
        assertEquals(DesktopMediaCommand.PREVIOUS, LinuxMprisBridge.parseCommandName("Previous"))
        assertEquals(DesktopMediaCommand.STOP, LinuxMprisBridge.parseCommandName("Stop"))
        assertEquals(DesktopMediaCommand.SHOW_WINDOW, LinuxMprisBridge.parseCommandName("Raise"))
        assertEquals(DesktopMediaCommand.QUIT, LinuxMprisBridge.parseCommandName("Quit"))

        assertEquals(
            MprisEvent.Command(DesktopMediaCommand.TOGGLE_PLAY_PAUSE),
            LinuxMprisBridge.parseEventLine("""{"type":"command","command":"PlayPause"}"""),
        )
        assertEquals(
            MprisEvent.Seek(91_500L),
            LinuxMprisBridge.parseEventLine("""{"type":"seek","positionMs":91500}"""),
        )
        assertEquals(
            MprisEvent.Command(DesktopMediaCommand.NEXT),
            LinuxMprisBridge.parseEventLine("Next"),
        )
        assertNull(LinuxMprisBridge.parseEventLine("   "))
        assertNull(LinuxMprisBridge.parseEventLine("""{"type":"invalid"}"""))
    }

    @Test
    fun mediaControlsFactoryFallsBackGracefullyWhenHeadlessOrDisabled() {
        val headlessWindows = DesktopMediaControls.create(
            platform = DesktopPlatform.WINDOWS,
            enabled = true,
            headless = true,
        )
        assertInstanceOf(NoOpMediaController::class.java, headlessWindows)
        assertFalse(headlessWindows.supported)
        headlessWindows.start()
        headlessWindows.updateMetadata(
            DesktopMediaMetadata(trackId = "1", title = "Song", artist = "Artist", album = "Album"),
        )
        headlessWindows.close()

        val disabledLinux = DesktopMediaControls.create(
            platform = DesktopPlatform.LINUX,
            enabled = false,
            headless = false,
        )
        assertInstanceOf(NoOpMediaController::class.java, disabledLinux)
        assertFalse(disabledLinux.supported)

        val macController = DesktopMediaControls.create(
            platform = DesktopPlatform.MACOS,
            enabled = true,
            headless = false,
        )
        assertInstanceOf(NoOpMediaController::class.java, macController)

        val noBusLinux = LinuxMprisBridge(env = { null })
        assertFalse(noBusLinux.supported)
        noBusLinux.start()
        noBusLinux.close()
    }

    @Test
    fun trayAndFileDialogHelpersProduceExpectedFormats(@TempDir tempDir: Path) {
        assertEquals("Revera", DesktopTrayManager.formatTooltip("", "", false))
        assertEquals("Playing: Track - Artist", DesktopTrayManager.formatTooltip("Track", "Artist", true))
        assertEquals("Paused: Solo Title", DesktopTrayManager.formatTooltip("Solo Title", "", false))

        val longTooltip = DesktopTrayManager.formatTooltip("A".repeat(200), "B", true)
        assertEquals(DesktopTrayManager.MAX_TOOLTIP_LENGTH, longTooltip.length)
        assertTrue(longTooltip.endsWith("..."))

        val icon = DesktopTrayManager.createTrayIconImage(32)
        assertEquals(32, icon.width)
        assertEquals(32, icon.height)

        assertEquals(
            listOf("flac", "mp3", "m4a"),
            DesktopFileDialogs.normalizeExtensions(listOf(".FLAC", "*.mp3", "m4a", "flac", "  ", "../bad")),
        )
        assertEquals(
            "Supported Files (*.flac;*.mp3)|*.flac;*.mp3|All Files (*.*)|*.*",
            DesktopFileDialogs.buildWindowsFileFilter(listOf("flac", ".mp3")),
        )
        assertEquals(
            "Supported Files | *.flac *.mp3",
            DesktopFileDialogs.buildZenityFileFilter(listOf("flac", "mp3")),
        )

        val sampleFile = tempDir.resolve("song.flac").toFile()
        AtomicFileStore.writeTextAtomically(sampleFile, "audio")
        assertEquals(
            listOf("explorer.exe", "/select,${sampleFile.absolutePath}"),
            DesktopFileDialogs.buildRevealCommand(DesktopPlatform.WINDOWS, sampleFile),
        )
        assertEquals(
            listOf("open", "-R", sampleFile.absolutePath),
            DesktopFileDialogs.buildRevealCommand(DesktopPlatform.MACOS, sampleFile),
        )
        assertEquals(
            listOf("xdg-open", tempDir.toFile().absolutePath),
            DesktopFileDialogs.buildRevealCommand(DesktopPlatform.LINUX, sampleFile),
        )

        val headlessDialogs = DesktopFileDialogs(platform = DesktopPlatform.WINDOWS, headless = true)
        assertNull(headlessDialogs.pickDirectory("Pick Folder"))
        assertNull(headlessDialogs.pickFile("Pick Audio", listOf("flac")))
        assertFalse(headlessDialogs.revealInFileManager(File(tempDir.toFile(), "missing/nested/file.mp3")))
    }

    @Test
    fun osIntegrationRoutesCommandsSeeksCallbacksAndMetadata(@TempDir tempDir: Path) = runTest {
        val fakeMedia = FakeMediaController()
        val paths = DesktopPlatformPaths.resolve(
            osName = "Linux",
            env = { key ->
                when (key) {
                    "XDG_CONFIG_HOME" -> tempDir.resolve("cfg").toFile().absolutePath
                    "XDG_DATA_HOME" -> tempDir.resolve("data").toFile().absolutePath
                    "XDG_CACHE_HOME" -> tempDir.resolve("cache").toFile().absolutePath
                    else -> null
                }
            },
            userHome = tempDir.toFile(),
        )

        val integration = DesktopOsIntegrationImpl(
            platform = DesktopPlatform.LINUX,
            paths = paths,
            trayManager = DesktopTrayManager(headless = true),
            mediaController = fakeMedia,
            fileDialogs = DesktopFileDialogs(platform = DesktopPlatform.LINUX, headless = true),
            dispatcher = Dispatchers.Unconfined,
        )

        var showCount = 0
        var quitCount = 0
        val receivedCommands = mutableListOf<DesktopMediaCommand>()
        val receivedSeeks = mutableListOf<Long>()

        val cmdJob = launch(Dispatchers.Unconfined) { integration.commands.collect { receivedCommands += it } }
        val seekJob = launch(Dispatchers.Unconfined) { integration.seekCommands.collect { receivedSeeks += it } }

        integration.start(
            onShowWindow = { showCount++ },
            onQuit = { quitCount++ },
        )

        assertTrue(fakeMedia.started)
        assertTrue(integration.mediaControlsSupported)
        assertFalse(integration.traySupported)

        val track = DesktopMediaMetadata(
            trackId = "track-1",
            title = "Veridis Quo",
            artist = "Daft Punk",
            album = "Discovery",
            durationMs = 345_000L,
            positionMs = 12_000L,
            isPlaying = true,
        )
        integration.updateMediaState(track)
        assertEquals(track, fakeMedia.lastMetadata)

        fakeMedia.emitCommand(DesktopMediaCommand.NEXT)
        fakeMedia.emitCommand(DesktopMediaCommand.SHOW_WINDOW)
        fakeMedia.emitCommand(DesktopMediaCommand.QUIT)
        fakeMedia.emitSeek(88_000L)

        assertEquals(
            listOf(DesktopMediaCommand.NEXT, DesktopMediaCommand.SHOW_WINDOW, DesktopMediaCommand.QUIT),
            receivedCommands,
        )
        assertEquals(listOf(88_000L), receivedSeeks)
        assertEquals(1, showCount)
        assertEquals(1, quitCount)

        cmdJob.cancel()
        seekJob.cancel()
        integration.close()
        assertTrue(fakeMedia.closed)
    }

    @Test
    fun windowsSmtcResolvesLocalAndRemoteArtworkCacheEmitsButtonsAndEnablesSpotifyNextPrev(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val cacheDir = tempDir.resolve("cache").toFile().apply { mkdirs() }
        val fakeProcess = FakeSmtcProcess()
        val samplePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val audioFile = tempDir.resolve("song.flac").toFile().apply { writeText("audio-stub") }

        val bridge = WindowsSmtcBridge(
            processStarter = { fakeProcess },
            cacheDir = cacheDir,
            coverArtExtractor = { path -> if (path == audioFile.absolutePath) samplePng else null },
            artworkDownloader = { _, target ->
                target.parentFile?.mkdirs()
                target.writeBytes(samplePng)
                target
            },
        )
        val received = mutableListOf<DesktopMediaCommand>()
        val collectJob = launch(Dispatchers.Unconfined) { bridge.commands.collect { received += it } }
        try {
            bridge.start()
            fakeProcess.emitStdout("""{"type":"ready","available":true}""")
            fakeProcess.emitStdout("""{"type":"command","command":"NEXT"}""")
            fakeProcess.emitStdout("""{"type":"command","command":"PREVIOUS"}""")
            fakeProcess.emitStdout("""{"type":"command","command":"PLAY"}""")

            val deadline = System.currentTimeMillis() + 3_000L
            while (received.size < 3 && System.currentTimeMillis() < deadline) {
                delay(15L)
            }
            assertEquals(
                listOf(DesktopMediaCommand.NEXT, DesktopMediaCommand.PREVIOUS, DesktopMediaCommand.PLAY),
                received,
            )

            // Remote URL artwork downloads asynchronously and re-emits payload with local coverImagePath.
            bridge.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "sp-1",
                    title = "Red Horizon",
                    artist = "Kino",
                    album = "Pulse",
                    coverUrl = "https://i.scdn.co/image/ab67616d00004851abcdef",
                    isPlaying = true,
                ),
            )
            val artDeadline = System.currentTimeMillis() + 3_000L
            var remotePayloadWithPath: SmtcMetadataPayload? = null
            while (remotePayloadWithPath == null && System.currentTimeMillis() < artDeadline) {
                remotePayloadWithPath = fakeProcess.writtenLines()
                    .map { Json.decodeFromString(SmtcMetadataPayload.serializer(), it) }
                    .lastOrNull { it.trackId == "sp-1" && !it.coverImagePath.isNullOrBlank() }
                if (remotePayloadWithPath == null) delay(15L)
            }
            assertTrue(remotePayloadWithPath != null, "Expected SMTC payload with cached coverImagePath")
            assertTrue(File(remotePayloadWithPath?.coverImagePath.orEmpty()).isFile)

            // Local audio file embedded art extracts to smtc-artwork cache and sets coverImagePath.
            bridge.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "local-1",
                    title = "Local Track",
                    artist = "Artist",
                    album = "Album",
                    coverLocalPath = audioFile.absolutePath,
                    isPlaying = true,
                ),
            )
            val localDeadline = System.currentTimeMillis() + 3_000L
            var localPayloadWithPath: SmtcMetadataPayload? = null
            while (localPayloadWithPath == null && System.currentTimeMillis() < localDeadline) {
                localPayloadWithPath = fakeProcess.writtenLines()
                    .map { Json.decodeFromString(SmtcMetadataPayload.serializer(), it) }
                    .lastOrNull { it.trackId == "local-1" && !it.coverImagePath.isNullOrBlank() }
                if (localPayloadWithPath == null) delay(15L)
            }
            assertTrue(localPayloadWithPath != null, "Expected SMTC payload with extracted local coverImagePath")
            assertTrue(File(localPayloadWithPath?.coverImagePath.orEmpty()).isFile)

            // Spotify tracks always expose canNext/canPrevious even with single-item queue.
            val spotifyTrack = DesktopAudioTrack(
                id = "track-1",
                uri = "spotify:track:track-1",
                title = "Track",
                artist = "Artist",
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
            val adapted = DesktopPlaybackAdapters.toOsMediaMetadata(
                DesktopPlaybackState(currentTrack = spotifyTrack, queue = listOf(spotifyTrack), isPlaying = true),
                usingRemoteSpotify = false,
            )
            assertTrue(adapted?.canNext == true)
            assertTrue(adapted?.canPrevious == true)
        } finally {
            collectJob.cancel()
            bridge.close()
            fakeProcess.closeStreams()
        }
    }

    private class FakeSmtcProcess : Process() {
        private val stdinCapture = ByteArrayOutputStream()
        private val stdoutWriter = PipedOutputStream()
        private val stdoutStream = PipedInputStream(stdoutWriter)
        private val stderrStream = ByteArrayInputStream(ByteArray(0))
        @Volatile
        private var alive = true

        override fun getOutputStream(): OutputStream = stdinCapture
        override fun getInputStream(): InputStream = stdoutStream
        override fun getErrorStream(): InputStream = stderrStream
        override fun waitFor(): Int = 0
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive
        override fun exitValue(): Int = 0
        override fun destroy() {
            alive = false
            closeStreams()
        }
        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
        override fun isAlive(): Boolean = alive

        fun emitStdout(line: String) {
            stdoutWriter.write("$line\n".toByteArray(Charsets.UTF_8))
            stdoutWriter.flush()
        }

        fun writtenLines(): List<String> =
            stdinCapture.toString(Charsets.UTF_8.name())
                .lineSequence()
                .filter { it.isNotBlank() }
                .toList()

        fun closeStreams() {
            runCatching { stdoutWriter.close() }
            runCatching { stdoutStream.close() }
        }
    }

    private class FakeMediaController : OsMediaController {
        private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 16)
        private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)

        var started = false
        var closed = false
        var lastMetadata: DesktopMediaMetadata? = null

        override val supported: Boolean
            get() = !closed

        override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
        override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

        override fun start() {
            started = true
        }

        override fun updateMetadata(metadata: DesktopMediaMetadata) {
            lastMetadata = metadata
        }

        override fun close() {
            closed = true
        }

        fun emitCommand(command: DesktopMediaCommand) {
            commandsFlow.tryEmit(command)
        }

        fun emitSeek(positionMs: Long) {
            seekCommandsFlow.tryEmit(positionMs)
        }
    }
}
