/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.myspoti.api.AlbumRef
import app.myspoti.api.ArtistRef
import app.myspoti.api.Track
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import app.revera.desktop.runtime.DesktopPlaybackAdapters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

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

        assertEquals(SmtcEvent.Ready(available = true), WindowsSmtcBridge.parseEventLine("""{"type":"ready","available":true}"""))
        assertEquals(
            SmtcEvent.Ready(available = false, reason = "WinRT missing"),
            WindowsSmtcBridge.parseEventLine("""{"type":"ready","available":false,"reason":"WinRT missing"}"""),
        )
        assertEquals(SmtcEvent.Command(DesktopMediaCommand.PLAY), WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"PLAY"}"""))
        assertEquals(SmtcEvent.Command(DesktopMediaCommand.PAUSE), WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"pause"}"""))
        assertEquals(SmtcEvent.Command(DesktopMediaCommand.NEXT), WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"NEXT"}"""))
        assertEquals(SmtcEvent.Command(DesktopMediaCommand.PREVIOUS), WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"PREVIOUS"}"""))
        assertEquals(SmtcEvent.Command(DesktopMediaCommand.STOP), WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"STOP"}"""))
        assertEquals(SmtcEvent.Seek(42_000L), WindowsSmtcBridge.parseEventLine("""{"type":"seek","positionMs":42000}"""))
        assertEquals(SmtcEvent.Seek(0L), WindowsSmtcBridge.parseEventLine("""{"type":"seek","positionMs":-500}"""))
        assertNull(WindowsSmtcBridge.parseEventLine("not json"))
        assertNull(WindowsSmtcBridge.parseEventLine("""{"type":"command","command":"UNKNOWN"}"""))
    }

    @Test
    fun windowsSmtcDeduplicatesSteadyPlaybackAndPausedTicksAndIncludesWorkingSetTrim() {
        val script = WindowsSmtcBridge.SMTC_POWERSHELL_SCRIPT
        listOf(
            "SetProcessWorkingSetSize", "TrimMemory", "lastMetaKey", "lastCoverUrl",
            "InMemoryRandomAccessStream", "CreateFromStream", "buttonArgsType",
            "raw == \"6\"", "raw == \"7\"",
        ).forEach { token -> assertTrue(script.contains(token), "Missing SMTC token: $token") }

        var nowMs = 10_000L
        val fakeProcess = FakeMediaProcess()
        val bridge = WindowsSmtcBridge(processStarter = { fakeProcess }, clockMs = { nowMs })
        try {
            bridge.start()
            val base = DesktopMediaMetadata(
                trackId = "track-42", title = "Starlight", artist = "Muse", album = "Black Holes and Revelations",
                coverUrl = "https://example.org/cover.jpg", durationMs = 240_000L, positionMs = 5_000L, isPlaying = true,
            )
            bridge.updateMetadata(base)
            assertEquals(1, fakeProcess.writtenLines().size)

            nowMs += 1_000L; bridge.updateMetadata(base.copy(positionMs = 6_100L))
            nowMs += 4_000L; bridge.updateMetadata(base.copy(positionMs = 9_900L))
            assertEquals(1, fakeProcess.writtenLines().size)

            nowMs += 500L; bridge.updateMetadata(base.copy(positionMs = 75_000L))
            assertEquals(2, fakeProcess.writtenLines().size)

            nowMs += 200L
            val paused = base.copy(positionMs = 75_200L, isPlaying = false)
            bridge.updateMetadata(paused)
            assertEquals(3, fakeProcess.writtenLines().size)

            nowMs += 5_000L
            bridge.updateMetadata(paused.copy(positionMs = 75_200L))
            bridge.updateMetadata(paused.copy(positionMs = 76_000L))
            assertEquals(3, fakeProcess.writtenLines().size)

            bridge.updateMetadata(paused.copy(positionMs = 120_000L))
            assertEquals(4, fakeProcess.writtenLines().size)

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
        )

        val payload = LinuxMprisBridge.toMprisPayload(metadata)
        assertEquals("Playing", payload.playbackStatus)
        assertEquals("/org/mpris/MediaPlayer2/Track/spotify_track_4cOdK2wGLETKBW3PvgPWqT", payload.trackObjectPath)
        assertEquals(listOf("Daft Punk", "Julian Casablancas"), payload.artists)
        assertEquals(337_000_000L, payload.lengthUs)
        assertEquals(60_000_000L, payload.positionUs)
        assertTrue(payload.artUrl.orEmpty().startsWith("file:///"))

        val encoded = LinuxMprisBridge.encodeMetadataPayload(metadata)
        assertFalse(encoded.contains('\n'))
        assertEquals(payload, Json.decodeFromString(MprisMetadataPayload.serializer(), encoded))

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
        assertEquals(MprisEvent.Seek(91_500L), LinuxMprisBridge.parseEventLine("""{"type":"seek","positionMs":91500}"""))
        assertEquals(MprisEvent.Command(DesktopMediaCommand.NEXT), LinuxMprisBridge.parseEventLine("Next"))
        assertNull(LinuxMprisBridge.parseEventLine("   "))
        assertNull(LinuxMprisBridge.parseEventLine("""{"type":"invalid"}"""))
    }

    @Test
    fun linuxMprisResolvesSpotifyUrisUpgradesCdnAndRejectsNonImageAudioPaths(@TempDir tempDir: Path) {
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273deadbeef",
            LinuxMprisBridge.resolveArtUrl(null, "spotify:image:ab67616d0000b273deadbeef"),
        )
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273deadbeef",
            LinuxMprisBridge.resolveArtUrl(null, "spotify:image:ab67616d00004851deadbeef"),
        )
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273123456",
            LinuxMprisBridge.resolveArtUrl(null, "https://i.scdn.co/image/ab67616d00004851123456"),
        )
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273789abc",
            LinuxMprisBridge.resolveArtUrl(null, "https://i.scdn.co/image/ab67616d00001e02789abc"),
        )
        assertEquals("file:///home/tester/cover.png", LinuxMprisBridge.resolveArtUrl("file:/home/tester/cover.png", null))

        val flacFile = tempDir.resolve("Enter Sandman.flac").toFile()
        val mp3File = tempDir.resolve("Fairytale.mp3").toFile()
        assertNull(LinuxMprisBridge.resolveArtUrl(flacFile.absolutePath, null))
        assertNull(LinuxMprisBridge.resolveArtUrl(mp3File.absolutePath, "file:///music/song.flac"))
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273feedface",
            LinuxMprisBridge.resolveArtUrl(flacFile.absolutePath, "spotify:image:ab67616d00001e02feedface"),
        )

        val payload = LinuxMprisBridge.toMprisPayload(
            DesktopMediaMetadata(
                trackId = "dl-1", title = "Enter Sandman", artist = "Metallica", album = "Metallica",
                coverUrl = "https://cdn-images.dzcdn.net/images/cover/abc/1000x1000.jpg",
                coverLocalPath = flacFile.absolutePath, isPlaying = true,
            ),
        )
        assertEquals("https://cdn-images.dzcdn.net/images/cover/abc/1000x1000.jpg", payload.artUrl)
    }

    @Test
    fun linuxMprisExtractsEmbeddedArtWithRealExtensionsAndCachesRemoteCovers(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val cacheDir = tempDir.resolve("cache").toFile().apply { mkdirs() }
        val flacFile = tempDir.resolve("kawakiwoameku.flac").toFile().apply { writeText("flac-stub") }
        val mp3File = tempDir.resolve("natsuyo.mp3").toFile().apply { writeText("mp3-stub") }
        val webpFile = tempDir.resolve("fairytale.flac").toFile().apply { writeText("flac-webp-stub") }
        val artlessFile = tempDir.resolve("artless.mp3").toFile().apply { writeText("mp3-no-art") }

        val samplePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
        val sampleJpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00)
        val sampleWebp = "RIFF\u0010\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)

        val extractCalls = AtomicInteger(0)
        val downloadCalls = AtomicInteger(0)
        val fakeProcess = FakeMediaProcess()
        var nowMs = 1_000L

        val bridge = LinuxMprisBridge(
            env = { if (it == "DBUS_SESSION_BUS_ADDRESS") "unix:path=/tmp/fake-bus" else null },
            processStarter = { fakeProcess },
            clockMs = { nowMs },
            cacheDir = cacheDir,
            coverArtExtractor = { path ->
                extractCalls.incrementAndGet()
                when (path) {
                    flacFile.absolutePath -> samplePng
                    mp3File.absolutePath -> sampleJpg
                    webpFile.absolutePath -> sampleWebp
                    else -> null
                }
            },
            artworkDownloader = { _, target ->
                downloadCalls.incrementAndGet()
                target.parentFile?.mkdirs()
                target.writeBytes(samplePng)
                target
            },
        )
        try {
            bridge.start()
            fakeProcess.emitStdout("""{"type":"ready","available":true}""")

            suspend fun verifyLocalExtraction(trackId: String, audio: File, expectedExt: String) {
                bridge.updateMetadata(
                    DesktopMediaMetadata(trackId = trackId, title = trackId, artist = "Artist", album = "Album", coverLocalPath = audio.absolutePath, isPlaying = true),
                )
                val resolved = fakeProcess.awaitMprisPayload { it.title == trackId && it.artUrl.orEmpty().startsWith("file:///") }
                assertNotNull(resolved, "Expected extracted MPRIS artUrl for $trackId")
                val payloads = fakeProcess.writtenLines()
                    .map { Json.decodeFromString(MprisMetadataPayload.serializer(), it) }
                    .filter { it.title == trackId }
                assertTrue(payloads.none { it.artUrl.orEmpty().endsWith(".flac") || it.artUrl.orEmpty().endsWith(".mp3") })
                val artUri = resolved?.artUrl.orEmpty()
                assertTrue(artUri.endsWith(".$expectedExt"), "Expected .$expectedExt art file, got $artUri")
                assertTrue(WindowsSmtcArtworkCache.fileFromUri(artUri)?.isFile == true)
            }

            verifyLocalExtraction("local-png", flacFile, "png")
            verifyLocalExtraction("local-jpg", mp3File, "jpg")
            verifyLocalExtraction("local-webp", webpFile, "webp")

            bridge.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "sp-remote-1", title = "Enter Sandman", artist = "Metallica", album = "Metallica",
                    coverUrl = "spotify:image:ab67616d00004851cafebabe", isPlaying = true,
                ),
            )
            val remoteCached = fakeProcess.awaitMprisPayload { it.title == "Enter Sandman" && it.artUrl.orEmpty().startsWith("file:///") }
            val remotePayloads = fakeProcess.writtenLines()
                .map { Json.decodeFromString(MprisMetadataPayload.serializer(), it) }
                .filter { it.title == "Enter Sandman" }
            assertEquals("https://i.scdn.co/image/ab67616d0000b273cafebabe", remotePayloads.first().artUrl)
            assertNotNull(remoteCached)
            assertTrue(remoteCached?.artUrl.orEmpty().endsWith(".png"))
            assertEquals(1, downloadCalls.get())

            val sharedUrl = "https://cdn-images.dzcdn.net/images/cover/shared/1000x1000.jpg"
            val sharedImg = File(File(cacheDir, "artwork").apply { mkdirs() }, "${WindowsSmtcArtworkCache.sha256Hex(sharedUrl)}.img")
            sharedImg.writeBytes(sampleJpg)
            bridge.updateMetadata(
                DesktopMediaMetadata(trackId = "dz-shared", title = "Shared Cover", artist = "Artist", album = "Album", coverUrl = sharedUrl, isPlaying = true),
            )
            val sharedCached = fakeProcess.awaitMprisPayload { it.title == "Shared Cover" && it.artUrl.orEmpty().startsWith("file:///") }
            assertTrue(sharedCached?.artUrl.orEmpty().endsWith(".jpg"))
            assertEquals(1, downloadCalls.get(), "Shared .img cache hit should avoid network download")

            val callsBeforeArtless = extractCalls.get()
            val artlessMeta = DesktopMediaMetadata(
                trackId = "artless-1", title = "No Cover", artist = "Artist", album = "Album",
                coverLocalPath = artlessFile.absolutePath, durationMs = 180_000L, positionMs = 1_000L, isPlaying = true,
            )
            bridge.updateMetadata(artlessMeta)
            val artlessDeadline = System.currentTimeMillis() + 2_000L
            while (extractCalls.get() == callsBeforeArtless && System.currentTimeMillis() < artlessDeadline) delay(15L)
            delay(50L)
            repeat(5) { idx ->
                nowMs += 200L
                bridge.updateMetadata(artlessMeta.copy(positionMs = 1_000L + (idx + 1) * 200L))
            }
            delay(60L)
            assertEquals(callsBeforeArtless + 1, extractCalls.get())

            val created = DesktopMediaControls.create(
                platform = DesktopPlatform.LINUX, enabled = true, headless = false,
                cacheDir = cacheDir, coverArtExtractor = { samplePng },
            )
            assertInstanceOf(LinuxMprisBridge::class.java, created)
            created.close()
        } finally {
            bridge.close()
            fakeProcess.closeStreams()
        }
    }

    @Test
    fun linuxMprisDeduplicatesSteadyPlaybackTicksAndFlushesOnSeekPauseOrTrackChange() {
        var nowMs = 5_000L
        val fakeProcess = FakeMediaProcess()
        val bridge = LinuxMprisBridge(
            env = { if (it == "DBUS_SESSION_BUS_ADDRESS") "unix:path=/tmp/fake-bus" else null },
            processStarter = { fakeProcess },
            clockMs = { nowMs },
        )
        try {
            bridge.start()
            val base = DesktopMediaMetadata(
                trackId = "track-1", title = "Enter Sandman", artist = "Metallica", album = "Metallica",
                coverUrl = "https://cdn.example/cover.jpg", durationMs = 331_000L, positionMs = 2_000L, isPlaying = true,
            )
            bridge.updateMetadata(base)
            assertEquals(1, fakeProcess.writtenLines().size)

            repeat(10) { idx ->
                nowMs += 200L
                bridge.updateMetadata(base.copy(positionMs = 2_000L + (idx + 1) * 200L))
            }
            assertEquals(1, fakeProcess.writtenLines().size, "Steady 200ms ticks must be deduplicated")

            nowMs += 200L; bridge.updateMetadata(base.copy(positionMs = 95_000L))
            assertEquals(2, fakeProcess.writtenLines().size, "Seek jump must flush immediately")

            nowMs += 200L
            val paused = base.copy(positionMs = 95_200L, isPlaying = false)
            bridge.updateMetadata(paused)
            assertEquals(3, fakeProcess.writtenLines().size, "Pause transition must flush immediately")

            nowMs += 3_000L; bridge.updateMetadata(paused.copy(positionMs = 95_500L))
            assertEquals(3, fakeProcess.writtenLines().size)

            bridge.updateMetadata(paused.copy(trackId = "track-2", title = "Fairytale", positionMs = 0L))
            assertEquals(4, fakeProcess.writtenLines().size)
        } finally {
            bridge.close()
            fakeProcess.closeStreams()
        }
    }

    @Test
    fun linuxMprisPythonScriptCompilesAndDeduplicatesPropertiesChanged(@TempDir tempDir: Path) {
        val pythonExe = PythonMprisScriptTestHarness.findPython3Executable()
        assumeTrue(pythonExe != null, "Python 3 not available in test environment")
        val error = PythonMprisScriptTestHarness.verifySyntaxAndRuntimeBehavior(
            pythonExe = pythonExe.orEmpty(),
            tempDir = tempDir.toFile(),
            scriptSource = LinuxMprisBridge.PYTHON_MPRIS_SCRIPT,
        )
        assertEquals("", error, error)
    }

    @Test
    fun playbackAdaptersAndAlbumMapperPreserveCoverUrls(@TempDir tempDir: Path) {
        val audioFile = tempDir.resolve("downloaded.flac").toFile().apply { writeText("audio") }
        val downloads = FakeSingleDownloadManager(
            DesktopDownloadItem(
                trackId = "dl-cover", uri = "deezer:track:dl-cover", title = "Track", artist = "Artist", album = "Album",
                coverUrl = "https://cdn.example/offline-cover.jpg", state = DesktopDownloadState.COMPLETED,
                outputPath = audioFile.absolutePath,
            ),
        )
        val enriched = DesktopPlaybackAdapters.enrichTrackWithDownload(
            DesktopAudioTrack(id = "dl-cover", uri = "deezer:track:dl-cover", title = "Track", artist = "Artist", coverUrl = null),
            downloads,
        )
        assertEquals(audioFile.absolutePath, enriched.localPath)
        assertEquals("https://cdn.example/offline-cover.jpg", enriched.coverUrl)

        val bareTrack = Track(
            uri = "deezer:track:1", name = "Song", durationMs = 200_000L,
            artists = listOf(ArtistRef("deezer:artist:1", "Artist")),
            album = AlbumRef("deezer:album:1", "Album", emptyList()),
        )
        val mapped = bareTrack.toAudioTrack(DesktopTrackSource.EXTENSION, fallbackCoverUrl = "https://cdn.example/album-640.jpg")
        assertEquals("https://cdn.example/album-640.jpg", mapped.coverUrl)
    }

    @Test
    fun mediaControlsFactoryFallsBackGracefullyWhenHeadlessOrDisabled() {
        val headlessWindows = DesktopMediaControls.create(platform = DesktopPlatform.WINDOWS, enabled = true, headless = true)
        assertInstanceOf(NoOpMediaController::class.java, headlessWindows)
        assertFalse(headlessWindows.supported)
        headlessWindows.start()
        headlessWindows.updateMetadata(DesktopMediaMetadata(trackId = "1", title = "Song", artist = "Artist", album = "Album"))
        headlessWindows.close()

        val disabledLinux = DesktopMediaControls.create(platform = DesktopPlatform.LINUX, enabled = false, headless = false)
        assertInstanceOf(NoOpMediaController::class.java, disabledLinux)
        assertFalse(disabledLinux.supported)

        val macController = DesktopMediaControls.create(platform = DesktopPlatform.MACOS, enabled = true, headless = false)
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

        assertEquals(listOf("flac", "mp3", "m4a"), DesktopFileDialogs.normalizeExtensions(listOf(".FLAC", "*.mp3", "m4a", "flac", "  ", "../bad")))
        assertEquals("Supported Files (*.flac;*.mp3)|*.flac;*.mp3|All Files (*.*)|*.*", DesktopFileDialogs.buildWindowsFileFilter(listOf("flac", ".mp3")))
        assertEquals("Supported Files | *.flac *.mp3", DesktopFileDialogs.buildZenityFileFilter(listOf("flac", "mp3")))

        val sampleFile = tempDir.resolve("song.flac").toFile()
        AtomicFileStore.writeTextAtomically(sampleFile, "audio")
        assertEquals(listOf("explorer.exe", "/select,${sampleFile.absolutePath}"), DesktopFileDialogs.buildRevealCommand(DesktopPlatform.WINDOWS, sampleFile))
        assertEquals(listOf("open", "-R", sampleFile.absolutePath), DesktopFileDialogs.buildRevealCommand(DesktopPlatform.MACOS, sampleFile))
        assertEquals(listOf("xdg-open", tempDir.toFile().absolutePath), DesktopFileDialogs.buildRevealCommand(DesktopPlatform.LINUX, sampleFile))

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
            platform = DesktopPlatform.LINUX, paths = paths, trayManager = DesktopTrayManager(headless = true),
            mediaController = fakeMedia, fileDialogs = DesktopFileDialogs(platform = DesktopPlatform.LINUX, headless = true),
            dispatcher = Dispatchers.Unconfined,
        )

        var showCount = 0; var quitCount = 0
        val receivedCommands = mutableListOf<DesktopMediaCommand>()
        val receivedSeeks = mutableListOf<Long>()
        val cmdJob = launch(Dispatchers.Unconfined) { integration.commands.collect { receivedCommands += it } }
        val seekJob = launch(Dispatchers.Unconfined) { integration.seekCommands.collect { receivedSeeks += it } }

        integration.start(onShowWindow = { showCount++ }, onQuit = { quitCount++ })
        assertTrue(fakeMedia.started); assertTrue(integration.mediaControlsSupported); assertFalse(integration.traySupported)

        val track = DesktopMediaMetadata(
            trackId = "track-1", title = "Veridis Quo", artist = "Daft Punk", album = "Discovery",
            durationMs = 345_000L, positionMs = 12_000L, isPlaying = true,
        )
        integration.updateMediaState(track)
        assertEquals(track, fakeMedia.lastMetadata)

        fakeMedia.emitCommand(DesktopMediaCommand.NEXT)
        fakeMedia.emitCommand(DesktopMediaCommand.SHOW_WINDOW)
        fakeMedia.emitCommand(DesktopMediaCommand.QUIT)
        fakeMedia.emitSeek(88_000L)

        assertEquals(listOf(DesktopMediaCommand.NEXT, DesktopMediaCommand.SHOW_WINDOW, DesktopMediaCommand.QUIT), receivedCommands)
        assertEquals(listOf(88_000L), receivedSeeks)
        assertEquals(1, showCount); assertEquals(1, quitCount)

        cmdJob.cancel(); seekJob.cancel(); integration.close()
        assertTrue(fakeMedia.closed)
    }

    @Test
    fun windowsSmtcResolvesLocalAndRemoteArtworkCacheEmitsButtonsAndEnablesSpotifyNextPrev(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val cacheDir = tempDir.resolve("cache").toFile().apply { mkdirs() }
        val fakeProcess = FakeMediaProcess()
        val samplePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val audioFile = tempDir.resolve("song.flac").toFile().apply { writeText("audio-stub") }

        val bridge = WindowsSmtcBridge(
            processStarter = { fakeProcess },
            cacheDir = cacheDir,
            coverArtExtractor = { path -> if (path == audioFile.absolutePath) samplePng else null },
            artworkDownloader = { _, target -> target.parentFile?.mkdirs(); target.writeBytes(samplePng); target },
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
            while (received.size < 3 && System.currentTimeMillis() < deadline) delay(15L)
            assertEquals(listOf(DesktopMediaCommand.NEXT, DesktopMediaCommand.PREVIOUS, DesktopMediaCommand.PLAY), received)

            bridge.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "sp-1", title = "Red Horizon", artist = "Kino", album = "Pulse",
                    coverUrl = "https://i.scdn.co/image/ab67616d00004851abcdef", isPlaying = true,
                ),
            )
            val remotePayloadWithPath = fakeProcess.awaitSmtcPayload { it.trackId == "sp-1" && !it.coverImagePath.isNullOrBlank() }
            assertNotNull(remotePayloadWithPath, "Expected SMTC payload with cached coverImagePath")
            assertTrue(File(remotePayloadWithPath?.coverImagePath.orEmpty()).isFile)

            bridge.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "local-1", title = "Local Track", artist = "Artist", album = "Album",
                    coverLocalPath = audioFile.absolutePath, isPlaying = true,
                ),
            )
            val localPayloadWithPath = fakeProcess.awaitSmtcPayload { it.trackId == "local-1" && !it.coverImagePath.isNullOrBlank() }
            assertNotNull(localPayloadWithPath, "Expected SMTC payload with extracted local coverImagePath")
            assertTrue(File(localPayloadWithPath?.coverImagePath.orEmpty()).isFile)

            val spotifyTrack = DesktopAudioTrack(
                id = "track-1", uri = "spotify:track:track-1", title = "Track", artist = "Artist", source = DesktopTrackSource.SPOTIFY_WEB,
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
}
