/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import app.myspoti.api.Device
import app.myspoti.api.MediaKind
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopEqPreset
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopLocalArtist
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalMusicScanner
import app.revera.desktop.contracts.DesktopLocalTrack
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopReverbPreset
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.shell.buildDesktopPalette
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.max
import kotlin.math.min

class DesktopUiAndScreenshotTest {

    @Test
    fun navigatorManagesHistoryPanelsAndSearchFocus() {
        val nav = DesktopNavigator(DesktopRoute.Home)
        assertEquals(DesktopRoute.Home, nav.currentRoute.value)
        assertFalse(nav.canGoBack.value)
        assertFalse(nav.canGoForward.value)

        nav.navigate(DesktopRoute.LocalFiles)
        nav.navigate(DesktopRoute.Downloads)
        assertEquals(DesktopRoute.Downloads, nav.currentRoute.value)
        assertTrue(nav.canGoBack.value)
        assertTrue(nav.back())
        assertEquals(DesktopRoute.LocalFiles, nav.currentRoute.value)
        assertTrue(nav.canGoForward.value)
        assertTrue(nav.forward())
        assertEquals(DesktopRoute.Downloads, nav.currentRoute.value)

        nav.toggleRightPanel(DesktopRightPanel.LYRICS)
        assertEquals(DesktopRightPanel.LYRICS, nav.rightPanel.value)
        nav.toggleRightPanel(DesktopRightPanel.LYRICS)
        assertEquals(DesktopRightPanel.NONE, nav.rightPanel.value)

        val beforeFocus = nav.searchFocusSignal.value
        nav.requestSearchFocus()
        assertTrue(nav.currentRoute.value is DesktopRoute.Search)
        assertEquals(beforeFocus + 1, nav.searchFocusSignal.value)
    }

    @Test
    fun palettesMeetWcagAaContrastAcrossAllThemeModes() {
        for (mode in DesktopThemeMode.entries) {
            val palette = buildDesktopPalette(
                settings = DesktopSettings(themeMode = mode, accentArgb = 0xFF1DB954L),
                adaptiveAccent = if (mode == DesktopThemeMode.IMMERSIVE) Color(0xFFFF5A82) else null,
            )
            assertTrue(
                contrastRatio(palette.textPrimary, palette.page) >= 7.0,
                "$mode primary text contrast too low on page",
            )
            assertTrue(
                contrastRatio(palette.textSecondary, palette.surface) >= 4.5,
                "$mode secondary text contrast too low on surface",
            )
            assertTrue(
                contrastRatio(palette.textMuted, palette.page) >= 4.5,
                "$mode muted text contrast too low on page",
            )
        }
    }

    @Test
    fun rendersKeyDesktopScreensViaSkikoAndExportsVerificationPngs() {
        val configuredDir = System.getProperty("revera.screenshot.dir")?.trim().orEmpty()
        val outDir = if (configuredDir.isNotEmpty()) {
            File(configuredDir)
        } else {
            File(System.getProperty("java.io.tmpdir"), "revera-screenshots")
        }.apply { mkdirs() }
        val services = createFakeServices(File(outDir, "sandbox"))

        renderScreenPng(File(outDir, "01_welcome.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            ReveraDesktopRoot(
                services = services,
                navigator = nav,
                showWelcome = true,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "02_home_player.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            nav.openRightPanel(DesktopRightPanel.LYRICS)
            ReveraDesktopRoot(
                services = services,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "03_settings_dsp.png")) {
            val nav = DesktopNavigator(DesktopRoute.Settings)
            nav.openRightPanel(DesktopRightPanel.DSP)
            ReveraDesktopRoot(
                services = services,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "04_immersive_lyrics.png")) {
            val nav = DesktopNavigator(DesktopRoute.Home)
            nav.setImmersiveFullscreen(true)
            ReveraDesktopRoot(
                services = services,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }

        renderScreenPng(File(outDir, "05_downloads_extensions.png")) {
            val nav = DesktopNavigator(DesktopRoute.Downloads)
            nav.openRightPanel(DesktopRightPanel.STATS)
            ReveraDesktopRoot(
                services = services,
                navigator = nav,
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }
    }

    private fun renderScreenPng(target: File, content: @androidx.compose.runtime.Composable () -> Unit) {
        val scene = ImageComposeScene(
            width = 1280,
            height = 820,
            density = Density(1f),
            content = content,
        )
        try {
            val image = scene.render(nanoTime = 1_000_000_000L)
            val data = image.encodeToData(EncodedImageFormat.PNG)
            assertTrue(data != null, "PNG encoding failed for ${target.name}")
            val bytes = data?.bytes ?: ByteArray(0)
            assertTrue(bytes.size > 4_096, "Rendered PNG looks unexpectedly tiny (${bytes.size} bytes) for ${target.name}")
            target.writeBytes(bytes)
        } finally {
            scene.close()
        }
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        val light = max(l1, l2)
        val dark = min(l1, l2)
        return (light + 0.05) / (dark + 0.05)
    }

    private fun createFakeServices(root: File): DesktopAppServices {
        val paths = DesktopPaths(
            configDir = File(root, "config"),
            dataDir = File(root, "data"),
            cacheDir = File(root, "cache"),
            logsDir = File(root, "logs"),
            extensionsDir = File(root, "extensions"),
            downloadsDir = File(root, "downloads"),
            browserProfileDir = File(root, "browser"),
            lyricsCacheDir = File(root, "lyrics-cache"),
            streamCacheDir = File(root, "stream-cache"),
        ).also { it.ensureDirectories() }

        val sampleTracks = listOf(
            DesktopAudioTrack(
                id = "t1",
                uri = "local:track:t1",
                title = "Midnight Telemetry",
                artist = "Kino Synth",
                album = "Northern Lights",
                durationMs = 234_000L,
                source = DesktopTrackSource.LOCAL_FILE,
                codec = "flac",
                sampleRateHz = 96_000,
                bitDepth = 24,
                bitrateKbps = 2810,
            ),
            DesktopAudioTrack(
                id = "t2",
                uri = "local:track:t2",
                title = "Signal Cascade",
                artist = "Rust Wave",
                album = "Northern Lights",
                durationMs = 198_000L,
                source = DesktopTrackSource.DOWNLOAD,
                codec = "flac",
                sampleRateHz = 44_100,
                bitDepth = 16,
                bitrateKbps = 980,
            ),
        )

        val settingsFlow = MutableStateFlow(
            DesktopSettings(
                accountMode = DesktopAccountMode.NONE,
                themeMode = DesktopThemeMode.DARK,
                onboardingCompleted = true,
                pinnedPlaylistUris = listOf("spotify:playlist:demo1"),
            ),
        )
        val settingsStore = object : DesktopSettingsStore {
            override val settings: StateFlow<DesktopSettings> = settingsFlow
            override fun current(): DesktopSettings = settingsFlow.value
            override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings =
                transform(settingsFlow.value).also { settingsFlow.value = it }
            override suspend fun reload(): DesktopSettings = settingsFlow.value
            override suspend fun reset(): DesktopSettings = DesktopSettings().also { settingsFlow.value = it }
        }

        val auth = object : DesktopAuthSession {
            override val state = MutableStateFlow<DesktopAuthState>(
                DesktopAuthState.Connected(DesktopAccountMode.NONE, "Local & Extensions", "offline", isPremium = false),
            )
            override val accountMode = MutableStateFlow(DesktopAccountMode.NONE)
            override val spotifyApi = MutableStateFlow<SpotifyApi?>(null)
            override val ytmAccount = MutableStateFlow<YtmAccount?>(null)
            override val listenSyncStatus = MutableStateFlow(DesktopListenSyncSnapshot())
            override val detectedBrowsers = MutableStateFlow(
                listOf(DesktopBrowserInfo(DesktopBrowserKind.CHROME, "Google Chrome", "C:\\Chrome\\chrome.exe")),
            )
            override suspend fun discoverBrowsers() = detectedBrowsers.value
            override suspend fun signInSpotify(interactive: Boolean) = state.value
            override suspend fun signInYouTubeMusic(interactive: Boolean) = state.value
            override suspend fun useNoAccountMode() = state.value
            override suspend fun startPassQrReceive(deviceName: String) = "orpheon://pass?v=1&a=192.168.1.20:41234&k=demo&t=demo&n=Revera"
            override suspend fun cancelPassQrReceive() = Unit
            override suspend fun reconnect() = state.value
            override suspend fun signOut() = Unit
            override fun close() = Unit
        }

        val sampleLyrics = DesktopLyrics(
            trackKey = "t1",
            provider = "BetterLyrics",
            synced = true,
            wordSynced = true,
            lines = listOf(
                DesktopLyricLine(
                    startMs = 0L,
                    endMs = 4_000L,
                    text = "Neon signals crossing the midnight wire",
                    words = listOf(
                        DesktopLyricWord(0L, 900L, "Neon "),
                        DesktopLyricWord(900L, 1_900L, "signals "),
                        DesktopLyricWord(1_900L, 2_800L, "crossing "),
                        DesktopLyricWord(2_800L, 4_000L, "the midnight wire"),
                    ),
                ),
                DesktopLyricLine(
                    startMs = 4_000L,
                    endMs = 9_000L,
                    text = "Lossless waves through open glass",
                    words = listOf(
                        DesktopLyricWord(4_000L, 5_500L, "Lossless "),
                        DesktopLyricWord(5_500L, 7_000L, "waves "),
                        DesktopLyricWord(7_000L, 9_000L, "through open glass"),
                    ),
                ),
            ),
        )

        val playback = object : DesktopPlaybackController {
            override val playback = MutableStateFlow(
                DesktopPlaybackState(
                    currentTrack = sampleTracks[0],
                    isPlaying = true,
                    positionMs = 2_400L,
                    durationMs = 234_000L,
                    queue = sampleTracks,
                    queueIndex = 0,
                    stats = DesktopAudioStats(
                        sourceLabel = "Local",
                        codec = "FLAC",
                        container = "FLAC",
                        sampleRateHz = 96_000,
                        bitDepth = 24,
                        bitrateKbps = 2810,
                        channels = 2,
                        decoderBackend = "Rust Symphonia",
                        outputDevice = "WASAPI Default",
                        dspBypassActive = false,
                        eqActive = true,
                        reverbActive = true,
                        speedFactor = 1.0f,
                        pitchFactor = 1.0f,
                        bufferFilledMs = 240L,
                        prefetchedCount = 2,
                    ),
                ),
            )
            override val dsp = MutableStateFlow(
                DesktopDspConfig(
                    eqEnabled = true,
                    eqPreset = DesktopEqPreset.ROCK,
                    bandGainsDb = DesktopEqPreset.ROCK.gainsDb.toList(),
                    preampDb = DesktopEqPreset.ROCK.preampDb,
                    reverbEnabled = true,
                    reverbPreset = DesktopReverbPreset.ROOM,
                    reverbMix = DesktopReverbPreset.ROOM.mix,
                ),
            )
            override val lyrics = MutableStateFlow<DesktopLyricsState>(
                DesktopLyricsState.Loaded(sampleLyrics, listOf("BetterLyrics", "AMLL", "LRCLIB")),
            )
            override val devices = MutableStateFlow(
                listOf(Device("pc", "Revera Desktop", "Computer", active = true, volume = 0.85, local = true)),
            )
            override suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack>) = Unit
            override suspend fun playContext(uri: Uri, startTrackUri: Uri?) = Unit
            override suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?) = Unit
            override suspend fun togglePlayPause() = Unit
            override suspend fun pause() = Unit
            override suspend fun resume() = Unit
            override suspend fun seekTo(positionMs: Long) = Unit
            override suspend fun next() = Unit
            override suspend fun previous() = Unit
            override suspend fun setVolume(volume: Float) = Unit
            override suspend fun setMuted(muted: Boolean) = Unit
            override suspend fun setShuffle(enabled: Boolean) = Unit
            override suspend fun setRepeat(mode: Repeat) = Unit
            override suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) = Unit
            override suspend fun skipToQueueIndex(index: Int) = Unit
            override suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
            override suspend fun removeQueueItem(index: Int) = Unit
            override suspend fun clearQueue() = Unit
            override suspend fun refreshDevices() = Unit
            override suspend fun transferToDevice(deviceId: String) = Unit
            override suspend fun updateDsp(transform: (DesktopDspConfig) -> DesktopDspConfig) {
                dsp.value = transform(dsp.value)
            }
            override suspend fun refreshLyrics(preferredProvider: String?, force: Boolean) = Unit
        }

        val localTracks = listOf(
            DesktopLocalTrack(
                id = "t1",
                path = "Z:\\music\\midnight.flac",
                title = "Midnight Telemetry",
                artist = "Kino Synth",
                album = "Northern Lights",
                durationMs = 234_000L,
                codec = "flac",
                sampleRateHz = 96_000,
                bitDepth = 24,
                bitrateKbps = 2810,
            ),
        )
        val localAlbum = DesktopLocalAlbum("al1", "Northern Lights", "Kino Synth", 2026, localTracks, null)
        val localSnap = DesktopLocalLibrarySnapshot(
            tracks = localTracks,
            albums = listOf(localAlbum),
            artists = listOf(DesktopLocalArtist("Kino Synth", listOf(localAlbum), 1)),
            folders = listOf("Z:\\music" to 1),
        )

        val library = object : DesktopLibraryStore {
            override val homeShelves = MutableStateFlow(
                listOf(
                    DesktopHomeShelf(
                        id = "s1",
                        title = "Local Albums",
                        items = listOf(
                            DesktopMediaItem("local:album:al1", MediaKind.ALBUM, "Northern Lights", "Kino Synth", source = DesktopTrackSource.LOCAL_FILE),
                            DesktopMediaItem("local:album:al2", MediaKind.ALBUM, "Analog Drift", "Rust Wave", source = DesktopTrackSource.LOCAL_FILE),
                            DesktopMediaItem("local:album:al3", MediaKind.ALBUM, "Night Bus", "City Pulse", source = DesktopTrackSource.LOCAL_FILE),
                        ),
                    ),
                ),
            )
            override val homeLoading = MutableStateFlow(false)
            override val homeError = MutableStateFlow<String?>(null)
            override val playlists = MutableStateFlow(
                listOf(DesktopPlaylistSummary("spotify:playlist:demo1", "Night Coding", trackCount = 42, pinned = true)),
            )
            override val likedTracks = MutableStateFlow(sampleTracks)
            override val savedAlbums = MutableStateFlow(homeShelves.value.first().items)
            override val savedArtists = MutableStateFlow(emptyList<DesktopMediaItem>())
            override val savedPodcasts = MutableStateFlow(emptyList<DesktopMediaItem>())
            override val libraryLoading = MutableStateFlow(false)
            override val searchState = MutableStateFlow(DesktopSearchSnapshot())
            override val localLibrary = MutableStateFlow(localSnap)
            override suspend fun refreshHome(force: Boolean) = Unit
            override suspend fun refreshLibrary(force: Boolean) = Unit
            override suspend fun search(query: String) = Unit
            override suspend fun loadContext(uri: Uri) = DesktopContextPage(uri, MediaKind.ALBUM, "Northern Lights", "Kino Synth", tracks = sampleTracks)
            override suspend fun toggleLike(track: DesktopAudioTrack) = true
            override suspend fun isLiked(uri: Uri) = true
            override suspend fun togglePinPlaylist(uri: Uri) = Unit
            override suspend fun scanLocalFolders() = Unit
            override suspend fun addLocalFolder(path: String) = Unit
            override suspend fun removeLocalFolder(path: String) = Unit
        }

        val extensions = object : DesktopExtensionHost {
            override val extensions = MutableStateFlow(
                listOf(
                    DesktopExtensionRecord("app.revera.builtin.lyrics.amll", "AMLL Lyrics", "1.0.0", 1, "Revera", "Word-synced TTML lyrics", true, true, "abc", listOf("lyrics.provide"), false),
                    DesktopExtensionRecord("app.revera.builtin.lyrics.lrclib", "LRCLIB", "1.0.0", 1, "Revera", "Open synced lyrics", true, true, "def", listOf("lyrics.provide"), false),
                ),
            )
            override val logs = MutableStateFlow(emptyList<DesktopExtensionLogEntry>())
            override val ready = MutableStateFlow(true)
            override suspend fun initialize() = Unit
            override suspend fun installZip(zipFile: File, grantAll: Boolean) = extensions.value.first()
            override suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean) = extensions.value.first()
            override suspend fun uninstall(extensionId: String) = Unit
            override suspend fun setEnabled(extensionId: String, enabled: Boolean) = Unit
            override fun getSetting(extensionId: String, key: String): String? = null
            override fun setSetting(extensionId: String, key: String, jsonValue: String) = Unit
            override suspend fun resolveAudio(track: TrackInfo, ahead: Boolean, preferredExtensionId: String?): AudioStream? = null
            override suspend fun resolveDownload(track: TrackInfo, preferredExtensionId: String?) = emptyList<Pair<String, AudioStream>>()
            override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? = null
            override fun audioSourceIds() = listOf("ext.lossless")
            override fun downloadSourceIds() = listOf("ext.lossless")
            override fun lyricsSourceIds() = listOf("amll", "lrclib")
            override fun logsFor(extensionId: String) = emptyList<DesktopExtensionLogEntry>()
            override fun clearLogs(extensionId: String?) = Unit
            override fun close() = Unit
        }

        val downloads = object : DesktopDownloadManager {
            override val items = MutableStateFlow(
                listOf(
                    DesktopDownloadItem(
                        trackId = "t2",
                        uri = "local:track:t2",
                        title = "Signal Cascade",
                        artist = "Rust Wave",
                        album = "Northern Lights",
                        durationMs = 198_000L,
                        state = DesktopDownloadState.COMPLETED,
                        progress = 1f,
                        outputPath = "Z:\\downloads\\Rust Wave - Signal Cascade.flac",
                        qualityLabel = "FLAC · 16-bit · 44.1 kHz",
                        sourceName = "Lossless Ext",
                    ),
                    DesktopDownloadItem(
                        trackId = "t3",
                        uri = "spotify:track:t3",
                        title = "Echo Chamber",
                        artist = "Subcarrier",
                        album = "Static",
                        durationMs = 212_000L,
                        state = DesktopDownloadState.FAILED,
                        failureReason = "Primary Source · Rate limited (HTTP 429)",
                        alternateSourceId = "ext.backup",
                        alternateSourceName = "Backup FLAC",
                    ),
                ),
            )
            override suspend fun enqueue(track: DesktopAudioTrack, preferredSourceId: String?) = items.value.first()
            override suspend fun retry(trackId: String, alternateSourceId: String?) = Unit
            override suspend fun retryAllFailed() = 1
            override suspend fun cancel(trackId: String) = Unit
            override suspend fun remove(trackId: String, deleteFile: Boolean) = Unit
            override fun downloadedTrack(trackId: String) = items.value.firstOrNull { it.trackId == trackId && it.state == DesktopDownloadState.COMPLETED }
            override fun close() = Unit
        }

        val lyrics = object : DesktopLyricsResolver {
            override suspend fun resolve(track: DesktopAudioTrack, preferredProvider: String?, forceRefresh: Boolean) = sampleLyrics
            override fun cached(trackKey: String) = sampleLyrics
            override fun availableProviders() = listOf("BetterLyrics", "AMLL", "LRCLIB")
            override suspend fun clearCache() = Unit
        }

        val localMusic = object : DesktopLocalMusicScanner {
            override val snapshot = MutableStateFlow(localSnap)
            override suspend fun scan(directories: List<String>, excludedFolders: Set<String>) = localSnap
            override fun readCoverArt(trackPath: String): ByteArray? = null
        }

        val os = object : DesktopOsIntegration {
            override val platform = DesktopPlatform.WINDOWS
            override val paths = paths
            override val commands: SharedFlow<DesktopMediaCommand> = MutableSharedFlow()
            override val seekCommands: SharedFlow<Long> = MutableSharedFlow()
            override val traySupported = true
            override val mediaControlsSupported = true
            override fun start(onShowWindow: () -> Unit, onQuit: () -> Unit) = Unit
            override fun updateMediaState(metadata: DesktopMediaMetadata) = Unit
            override fun showNotification(title: String, message: String) = Unit
            override fun pickDirectory(title: String, initialDir: File?): File? = null
            override fun pickFile(title: String, extensions: List<String>, initialDir: File?): File? = null
            override fun revealInFileManager(path: File) = true
            override fun close() = Unit
        }

        val logger = object : DesktopLogger {
            override val entries = MutableStateFlow(
                listOf(DesktopLogEntry(System.currentTimeMillis(), DesktopLogLevel.INFO, "Revera", "Desktop runtime initialized")),
            )
            override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) = Unit
            override suspend fun exportDiagnostics(destination: File) = destination
        }

        return DesktopAppServices(
            settings = settingsStore,
            auth = auth,
            playback = playback,
            library = library,
            extensions = extensions,
            downloads = downloads,
            lyrics = lyrics,
            localMusic = localMusic,
            os = os,
            logger = logger,
            autoEqCatalog = {
                listOf(
                    DesktopAutoEqProfile("Sennheiser HD 650", "oratory1990", List(10) { 0f }, -4.2f),
                    DesktopAutoEqProfile("Sony WH-1000XM5", "AutoEQ", List(10) { 0f }, -3.5f),
                )
            },
        )
    }
}
