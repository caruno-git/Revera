/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.MediaKind
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotBackend
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.DesktopLosslessAudioResolver
import app.revera.desktop.audio.PcmAudioDecoder
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.InMemorySettingsStore
import app.revera.desktop.host.RecordingDesktopLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DesktopSourceSwitchingTest {

    private val logger = RecordingDesktopLogger()

    private fun createPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config").apply { mkdirs() },
        dataDir = File(root, "data").apply { mkdirs() },
        cacheDir = File(root, "cache").apply { mkdirs() },
        logsDir = File(root, "logs").apply { mkdirs() },
        extensionsDir = File(root, "ext").apply { mkdirs() },
        downloadsDir = File(root, "dl").apply { mkdirs() },
        browserProfileDir = File(root, "bp").apply { mkdirs() },
        lyricsCacheDir = File(root, "ly").apply { mkdirs() },
        streamCacheDir = File(root, "st").apply { mkdirs() },
    )

    private fun createReadyLibrespotService(paths: DesktopPaths): DesktopLibrespotService {
        val backend = object : DesktopLibrespotBackend {
            override val isAvailable: Boolean = true
            override fun connectCached(cacheDir: String): String = status(cacheDir)
            override fun connectAccessToken(cacheDir: String, accessToken: String): String = status(cacheDir)
            override fun status(cacheDir: String): String =
                """{"connected":true,"premium":true,"username":"tester","hasSavedCredentials":true,"error":""}"""
            override fun disconnect(cacheDir: String, clearSaved: Boolean) = Unit
            override fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder? = null
            override fun lastError(): String = ""
        }
        return DesktopLibrespotService(
            paths = paths,
            httpClient = OkHttpClient(),
            logger = logger,
            backend = backend,
        )
    }

    private fun createMockBuiltinResolver(hitCounter: AtomicInteger): DesktopBuiltinAudioResolver {
        val searchJson = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchEndpoint":{"videoId":"dQw4w9WgXcQ"}}}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"they'll post it online"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"overtonight · 2:45"}]}}}]}}]}}]}}}}]}}}"""
        val playerJson = """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":140,"url":"https://builtin.example.invalid/aac140","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":131000,"audioSampleRate":"44100","approxDurationMs":"165000"}]}}"""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                val payload = when {
                    path.endsWith("/search") -> searchJson
                    path.endsWith("/player") -> {
                        hitCounter.incrementAndGet()
                        playerJson
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        return DesktopBuiltinAudioResolver(
            httpClient = mockHttp,
            logger = logger,
            searchEndpointUrl = "https://mock.revera.invalid/search",
            playerEndpointUrl = "https://mock.revera.invalid/player",
        )
    }

    @Test
    fun resolveStreamForEngineHonorsExplicitLibrespotExtensionAndBuiltinOverrides(@TempDir tmpDir: Path) = runBlocking {
        val paths = createPaths(tmpDir.toFile())
        val librespotService = createReadyLibrespotService(paths)
        val settingsStore = InMemorySettingsStore()
        val downloads = EmptyDownloadManager()
        val builtinHits = AtomicInteger(0)
        val builtinResolver = createMockBuiltinResolver(builtinHits)
        val extensions = RecordingExtensionHost()

        val baseTrack = DesktopAudioTrack(
            id = "6yZzK6O3NRSv5TxcQMFmX3",
            uri = "spotify:track:6yZzK6O3NRSv5TxcQMFmX3",
            title = "they'll post it online",
            artist = "overtonight",
            durationMs = 165_000L,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )

        // 1. Explicit Spotify Direct (librespot) routes straight to librespot:// without touching extensions or builtin.
        val resolvedLibrespot = DesktopPlaybackAdapters.resolveStreamForEngine(
            track = baseTrack.copy(sourceExtensionId = DesktopLibrespotService.PROVIDER_ID),
            ahead = false,
            downloads = downloads,
            settingsStore = settingsStore,
            extensions = extensions,
            routingToExtension = AtomicBoolean(false),
            builtinAudioResolver = builtinResolver,
            librespotService = librespotService,
        )
        assertEquals("librespot://spotify:track:6yZzK6O3NRSv5TxcQMFmX3", resolvedLibrespot.streamUrl)
        assertEquals(DesktopLibrespotService.PROVIDER_ID, resolvedLibrespot.sourceExtensionId)
        assertEquals(320, resolvedLibrespot.bitrateKbps)
        assertEquals(0, extensions.resolveCalls.get())
        assertEquals(0, builtinHits.get())

        // 2. Explicit extension override (e.g. Qobuz) bypasses librespot and resolves via that extension first.
        val resolvedExt = DesktopPlaybackAdapters.resolveStreamForEngine(
            track = baseTrack.copy(sourceExtensionId = "ext.qobuz"),
            ahead = false,
            downloads = downloads,
            settingsStore = settingsStore,
            extensions = extensions,
            routingToExtension = AtomicBoolean(false),
            builtinAudioResolver = builtinResolver,
            librespotService = librespotService,
        )
        assertEquals("https://qobuz.example.invalid/track.flac", resolvedExt.streamUrl)
        assertEquals("ext.qobuz", resolvedExt.sourceExtensionId)
        assertEquals("flac", resolvedExt.codec)
        assertEquals("ext.qobuz", extensions.lastPreferredId)
        assertEquals(1, extensions.resolveCalls.get())
        assertEquals(0, builtinHits.get())

        // 3. Explicit Built-in override bypasses BOTH librespot and extensions, resolving via builtinAudioResolver.
        val resolvedBuiltin = DesktopPlaybackAdapters.resolveStreamForEngine(
            track = baseTrack.copy(sourceExtensionId = DesktopBuiltinAudioResolver.PROVIDER_ID),
            ahead = false,
            downloads = downloads,
            settingsStore = settingsStore,
            extensions = extensions,
            routingToExtension = AtomicBoolean(false),
            builtinAudioResolver = builtinResolver,
            librespotService = librespotService,
        )
        assertEquals("https://builtin.example.invalid/aac140", resolvedBuiltin.streamUrl)
        assertEquals(DesktopBuiltinAudioResolver.PROVIDER_ID, resolvedBuiltin.sourceExtensionId)
        assertEquals("aac", resolvedBuiltin.codec)
        assertEquals(1, extensions.resolveCalls.get(), "Extensions must be bypassed for explicit built-in override")
        assertEquals(1, builtinHits.get())

        // 4. Settings perTrackSourceOverrides is also respected when track.sourceExtensionId is null.
        settingsStore.update { it.copy(perTrackSourceOverrides = mapOf(baseTrack.id to "ext.qobuz")) }
        val resolvedFromSetting = DesktopPlaybackAdapters.resolveStreamForEngine(
            track = baseTrack,
            ahead = false,
            downloads = downloads,
            settingsStore = settingsStore,
            extensions = extensions,
            routingToExtension = AtomicBoolean(false),
            builtinAudioResolver = builtinResolver,
            librespotService = librespotService,
        )
        assertEquals("ext.qobuz", resolvedFromSetting.sourceExtensionId)
        assertEquals(2, extensions.resolveCalls.get())

        librespotService.close()
    }

    @Test
    fun playWithSourcePreservesPositionOnCurrentTrackAndResetsOnOtherTrack(@TempDir tmpDir: Path) = runBlocking {
        val paths = createPaths(tmpDir.toFile())
        val settingsStore = InMemorySettingsStore()
        val currentTrack = DesktopAudioTrack(
            id = "track-active",
            uri = "spotify:track:track-active",
            title = "they'll post it online",
            artist = "overtonight",
            durationMs = 165_000L,
            source = DesktopTrackSource.SPOTIFY_WEB,
            sourceExtensionId = DesktopLibrespotService.PROVIDER_ID,
            streamUrl = "librespot://spotify:track:track-active",
            codec = "vorbis",
            bitrateKbps = 320,
        )
        val otherTrack = DesktopAudioTrack(
            id = "track-other",
            uri = "spotify:track:track-other",
            title = "another song",
            artist = "other artist",
            durationMs = 200_000L,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )
        val fakeEngine = FakeRecordingAudioEngine(
            DesktopPlaybackState(
                currentTrack = currentTrack,
                isPlaying = true,
                positionMs = 47_250L,
                durationMs = 165_000L,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settingsStore,
            auth = StubAuthSession(),
            library = StubLibraryStore(),
            extensions = RecordingExtensionHost(),
            downloads = EmptyDownloadManager(),
            lyricsResolver = StubLyricsResolver(),
            audioEngine = fakeEngine,
            os = StubOsIntegration(paths),
            logger = logger,
            scope = scope,
        )
        try {
            // Switch active track from Spotify Direct to Qobuz -> preserves position 47_250 ms & clears stale metadata.
            controller.playWithSource(currentTrack, "ext.qobuz")
            assertEquals(47_250L, fakeEngine.lastPlayPositionMs)
            assertEquals("ext.qobuz", fakeEngine.lastPlayedTrack?.sourceExtensionId)
            assertNull(fakeEngine.lastPlayedTrack?.streamUrl)
            assertNull(fakeEngine.lastPlayedTrack?.codec)
            assertNull(fakeEngine.lastPlayedTrack?.bitrateKbps)
            assertEquals("ext.qobuz", settingsStore.current().perTrackSourceOverrides[currentTrack.id])

            // Switch active track back to Auto (null) -> preserves position and clears per-track override.
            fakeEngine.updatePosition(52_900L)
            controller.playWithSource(currentTrack, null)
            assertEquals(52_900L, fakeEngine.lastPlayPositionMs)
            assertNull(fakeEngine.lastPlayedTrack?.sourceExtensionId)
            assertFalse(settingsStore.current().perTrackSourceOverrides.containsKey(currentTrack.id))

            // Play a different track with Built-in source -> starts at position 0 ms.
            controller.playWithSource(otherTrack, DesktopBuiltinAudioResolver.PROVIDER_ID)
            assertEquals(0L, fakeEngine.lastPlayPositionMs)
            assertEquals(DesktopBuiltinAudioResolver.PROVIDER_ID, fakeEngine.lastPlayedTrack?.sourceExtensionId)
            assertTrue(settingsStore.current().perTrackSourceOverrides[otherTrack.id] == DesktopBuiltinAudioResolver.PROVIDER_ID)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun playWithSourceRejectsUnavailableExplicitSourceWithoutClobberingCurrentPlayback(@TempDir tmpDir: Path) = runBlocking {
        val paths = createPaths(tmpDir.toFile())
        val settingsStore = InMemorySettingsStore()
        val currentTrack = DesktopAudioTrack(
            id = "7BtajZvJRI3xAFNFbRb2HJ",
            uri = "spotify:track:7BtajZvJRI3xAFNFbRb2HJ",
            title = "we were in the bar",
            artist = "overtonight",
            durationMs = 138_000L,
            source = DesktopTrackSource.EXTENSION,
            sourceExtensionId = DesktopBuiltinAudioResolver.PROVIDER_ID,
            streamUrl = "https://existing.example.invalid/stream.m4a",
        )
        val fakeEngine = FakeRecordingAudioEngine(
            DesktopPlaybackState(currentTrack = currentTrack, isPlaying = true, positionMs = 12_000L),
        )
        val emptyHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val emptyResolver = DesktopBuiltinAudioResolver(
            httpClient = emptyHttp,
            logger = logger,
            searchEndpointUrl = "https://mock.revera.invalid/search",
            playerEndpointUrl = "https://mock.revera.invalid/player",
            losslessResolver = null,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = DesktopPlaybackControllerImpl(
            settingsStore = settingsStore,
            auth = StubAuthSession(),
            library = StubLibraryStore(),
            extensions = RecordingExtensionHost(),
            downloads = EmptyDownloadManager(),
            lyricsResolver = StubLyricsResolver(),
            audioEngine = fakeEngine,
            os = StubOsIntegration(paths),
            logger = logger,
            scope = scope,
            builtinAudioResolver = emptyResolver,
        )
        try {
            val err = runCatching {
                controller.playWithSource(currentTrack, DesktopLosslessAudioResolver.PROVIDER_ID)
            }.exceptionOrNull()
            assertTrue(err is IllegalStateException, "Expected clear failure when explicit source has no match")
            assertTrue(err?.message.orEmpty().contains("Hi-Fi Lossless"))
            assertNull(fakeEngine.lastPlayedTrack, "Current playback must not be stopped when explicit source misses")
            assertFalse(settingsStore.current().perTrackSourceOverrides.containsKey(currentTrack.id))
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    private class RecordingExtensionHost : DesktopExtensionHost {
        val resolveCalls = AtomicInteger(0)
        var lastPreferredId: String? = null

        override val extensions = MutableStateFlow<List<DesktopExtensionRecord>>(emptyList())
        override val logs = MutableStateFlow<List<DesktopExtensionLogEntry>>(emptyList())
        override val ready = MutableStateFlow(true)
        override suspend fun initialize() = Unit
        override suspend fun installZip(zipFile: File, grantAll: Boolean): DesktopExtensionRecord = error("unused")
        override suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean): DesktopExtensionRecord =
            error("unused")
        override suspend fun uninstall(extensionId: String) = Unit
        override suspend fun setEnabled(extensionId: String, enabled: Boolean) = Unit
        override fun getSetting(extensionId: String, key: String): String? = null
        override fun setSetting(extensionId: String, key: String, jsonValue: String) = Unit
        override suspend fun resolveAudio(
            track: TrackInfo,
            ahead: Boolean,
            preferredExtensionId: String?,
        ): AudioStream {
            resolveCalls.incrementAndGet()
            lastPreferredId = preferredExtensionId
            val id = preferredExtensionId ?: "ext.qobuz"
            return AudioStream(
                url = "https://qobuz.example.invalid/track.flac",
                headers = emptyMap(),
                mimeType = "audio/flac",
                durationMs = track.durationMs,
                providerId = id,
                bitDepth = 24,
                sampleRate = 96_000,
                codec = "flac",
            )
        }
        override suspend fun resolveDownload(
            track: TrackInfo,
            preferredExtensionId: String?,
        ): List<Pair<String, AudioStream>> = emptyList()
        override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? = null
        override fun audioSourceIds(): List<String> = listOf("ext.qobuz")
        override fun downloadSourceIds(): List<String> = emptyList()
        override fun lyricsSourceIds(): List<String> = emptyList()
        override fun logsFor(extensionId: String): List<DesktopExtensionLogEntry> = emptyList()
        override fun clearLogs(extensionId: String?) = Unit
        override fun close() = Unit
    }

    private class EmptyDownloadManager : DesktopDownloadManager {
        override val items = MutableStateFlow<List<DesktopDownloadItem>>(emptyList())
        override suspend fun enqueue(track: DesktopAudioTrack, preferredSourceId: String?): DesktopDownloadItem =
            error("unused")
        override suspend fun retry(trackId: String, alternateSourceId: String?) = Unit
        override suspend fun retryAllFailed(): Int = 0
        override suspend fun cancel(trackId: String) = Unit
        override suspend fun remove(trackId: String, deleteFile: Boolean) = Unit
        override fun downloadedTrack(trackId: String): DesktopDownloadItem? = null
        override fun close() = Unit
    }

    private class FakeRecordingAudioEngine(
        initialState: DesktopPlaybackState,
    ) : DesktopAudioEngine {
        private val _state = MutableStateFlow(initialState)
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())

        var lastPlayedTrack: DesktopAudioTrack? = null
        var lastPlayPositionMs: Long = -1L

        fun updatePosition(positionMs: Long) {
            _state.value = _state.value.copy(positionMs = positionMs)
        }

        override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) {
            lastPlayedTrack = track
            lastPlayPositionMs = positionMs
            _state.value = _state.value.copy(currentTrack = track, positionMs = positionMs, isPlaying = true)
        }

        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) = Unit
        override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) = Unit
        override suspend fun removeFromQueue(index: Int) = Unit
        override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun skipToIndex(index: Int) = Unit
        override suspend fun pause() = Unit
        override suspend fun resume() = Unit
        override suspend fun togglePlayPause() = Unit
        override suspend fun seekTo(positionMs: Long) = Unit
        override suspend fun next() = Unit
        override suspend fun previous() = Unit
        override suspend fun setVolume(volume: Float) = Unit
        override suspend fun setMuted(muted: Boolean) = Unit
        override suspend fun setShuffle(enabled: Boolean) = Unit
        override suspend fun setRepeat(mode: Repeat) = Unit
        override fun updateDsp(config: DesktopDspConfig) = Unit
        override fun close() = Unit
    }

    private class StubAuthSession : DesktopAuthSession {
        override val state = MutableStateFlow<DesktopAuthState>(DesktopAuthState.SignedOut)
        override val accountMode = MutableStateFlow(DesktopAccountMode.SPOTIFY)
        override val spotifyApi = MutableStateFlow<SpotifyApi?>(null)
        override val ytmAccount = MutableStateFlow<YtmAccount?>(null)
        override val listenSyncStatus = MutableStateFlow(DesktopListenSyncSnapshot())
        override val detectedBrowsers = MutableStateFlow<List<DesktopBrowserInfo>>(emptyList())
        override suspend fun discoverBrowsers(): List<DesktopBrowserInfo> = emptyList()
        override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean): DesktopAuthState = state.value
        override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean): DesktopAuthState = state.value
        override suspend fun useNoAccountMode(): DesktopAuthState = state.value
        override suspend fun startPassQrReceive(deviceName: String): String = ""
        override suspend fun cancelPassQrReceive() = Unit
        override suspend fun reconnect(): DesktopAuthState = state.value
        override suspend fun signOut() = Unit
        override fun close() = Unit
    }

    private class StubLibraryStore : DesktopLibraryStore {
        override val homeShelves = MutableStateFlow<List<DesktopHomeShelf>>(emptyList())
        override val homeLoading = MutableStateFlow(false)
        override val homeError = MutableStateFlow<String?>(null)
        override val playlists = MutableStateFlow<List<DesktopPlaylistSummary>>(emptyList())
        override val likedTracks = MutableStateFlow<List<DesktopAudioTrack>>(emptyList())
        override val savedAlbums = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
        override val savedArtists = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
        override val savedPodcasts = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
        override val libraryLoading = MutableStateFlow(false)
        override val searchState = MutableStateFlow(DesktopSearchSnapshot())
        override val localLibrary = MutableStateFlow(DesktopLocalLibrarySnapshot())
        override suspend fun refreshHome(force: Boolean) = Unit
        override suspend fun refreshLibrary(force: Boolean) = Unit
        override suspend fun search(query: String) = Unit
        override suspend fun loadContext(uri: Uri): DesktopContextPage =
            DesktopContextPage(uri = uri, kind = MediaKind.PLAYLIST, title = "")
        override suspend fun toggleLike(track: DesktopAudioTrack): Boolean = false
        override suspend fun isLiked(uri: Uri): Boolean = false
        override suspend fun togglePinPlaylist(uri: Uri) = Unit
        override suspend fun scanLocalFolders() = Unit
        override suspend fun addLocalFolder(path: String) = Unit
        override suspend fun removeLocalFolder(path: String) = Unit
    }

    private class StubLyricsResolver : DesktopLyricsResolver {
        override suspend fun resolve(
            track: DesktopAudioTrack,
            preferredProvider: String?,
            forceRefresh: Boolean,
        ): DesktopLyrics? = null
        override fun cached(trackKey: String): DesktopLyrics? = null
        override fun availableProviders(): List<String> = emptyList()
        override suspend fun clearCache() = Unit
    }

    private class StubOsIntegration(override val paths: DesktopPaths) : DesktopOsIntegration {
        override val platform = DesktopPlatform.WINDOWS
        override val commands = MutableSharedFlow<DesktopMediaCommand>()
        override val seekCommands = MutableSharedFlow<Long>()
        override val traySupported = false
        override val mediaControlsSupported = false
        override fun start(onShowWindow: () -> Unit, onQuit: () -> Unit) = Unit
        override fun updateMediaState(metadata: DesktopMediaMetadata) = Unit
        override fun showNotification(title: String, message: String) = Unit
        override fun pickDirectory(title: String, initialDir: File?): File? = null
        override fun pickFile(title: String, extensions: List<String>, initialDir: File?): File? = null
        override fun revealInFileManager(path: File): Boolean = false
        override fun close() = Unit
    }
}
