/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.pass.PassInvite
import app.revera.desktop.audio.AutoEqCatalogLoader
import app.revera.desktop.audio.DesktopAudioEngineImpl
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.canvas.DesktopCanvasServiceImpl
import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.downloads.DesktopDownloadManagerImpl
import app.revera.desktop.extensions.DesktopExtensionCatalogServiceImpl
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import app.revera.desktop.host.DefaultDesktopDirectSessionConnector
import app.revera.desktop.host.DesktopAuthSessionManager
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.keys.DesktopAccessKeyConfigLoader
import app.revera.desktop.keys.DesktopAccessKeyManager
import app.revera.desktop.local.DesktopLocalMusicScannerImpl
import app.revera.desktop.lyrics.DesktopLyricsResolverImpl
import app.revera.desktop.os.DesktopAppLog
import app.revera.desktop.os.DesktopOsIntegrationImpl
import app.revera.desktop.os.DesktopPlatformPaths
import app.revera.desktop.os.DesktopSettingsStoreImpl
import app.revera.desktop.radio.DesktopRadioServiceImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Composition root wiring all `:desktop-core` subsystems into [DesktopAppRuntime].
 */
internal object DesktopAppRuntimeWiring {
    private const val TAG = "DesktopAppRuntime"

    fun create(
        pathsOverride: DesktopPaths? = null,
        accessKeyConfigOverride: DesktopAccessKeyConfig? = null,
    ): DesktopAppRuntime {
        val platform = DesktopPlatformPaths.detectPlatform()
        val paths = (pathsOverride ?: DesktopPlatformPaths.resolveForPlatform(platform)).also {
            it.ensureDirectories()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        var settingsStoreRef: DesktopSettingsStoreImpl? = null
        val logger = DesktopAppLog(
            paths = paths,
            platform = platform,
            settingsProvider = { settingsStoreRef?.current() },
        )
        val settingsStore = DesktopSettingsStoreImpl(paths = paths, logger = logger)
        settingsStoreRef = settingsStore

        val localMusic = DesktopLocalMusicScannerImpl(paths = paths, logger = logger)
        val os = DesktopOsIntegrationImpl(
            platform = platform,
            paths = paths,
            logger = logger,
            enableMediaControls = settingsStore.current().enableOsMediaControls,
            coverArtExtractor = { localMusic.readCoverArt(it) },
            httpClient = httpClient,
        )

        var authRef: DesktopAuthSessionManager? = null
        var playbackRef: DesktopPlaybackControllerImpl? = null
        val debugMonitor = createDebugMonitor(scope, settingsStore)

        val extensions = createExtensionHost(
            paths = paths,
            settingsStore = settingsStore,
            scope = scope,
            os = os,
            logger = logger,
            debugMonitor = debugMonitor,
            authProvider = { authRef },
            playbackProvider = { playbackRef },
        )

        val librespotService = DesktopLibrespotService(
            paths = paths,
            httpClient = httpClient,
            logger = logger,
        )
        val slimChromiumHost = DesktopSlimChromiumAudioHost(
            paths = paths,
            httpClient = httpClient,
            logger = logger,
            parentScope = scope,
            debugMonitor = debugMonitor,
        )

        val auth = DesktopAuthSessionManager(
            paths = paths,
            settingsStore = settingsStore,
            logger = logger,
            scope = scope,
            httpClient = httpClient,
            onPassExtension = { _, zipBytes ->
                try {
                    extensions.installBytes(zipBytes, source = "pass", grantAll = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "Failed to install extension received via Pass: ${e.message}", e)
                }
            },
            sessionConnector = DefaultDesktopDirectSessionConnector(paths, logger),
            passHostAddressProvider = { PassInvite.localAddress() },
            librespotService = librespotService,
            slimChromiumHost = slimChromiumHost,
        )
        authRef = auth

        val builtinAudioResolver = DesktopBuiltinAudioResolver(
            httpClient = httpClient,
            logger = logger,
            spotifyApiProvider = { auth.spotifyApi.value },
            debugMonitor = debugMonitor,
        )
        val lyricsResolver = DesktopLyricsResolverImpl(
            paths = paths,
            settingsStore = settingsStore,
            extensions = extensions,
            logger = logger,
        )
        val downloads = DesktopDownloadManagerImpl(
            paths = paths,
            settingsStore = settingsStore,
            extensions = extensions,
            lyricsResolver = lyricsResolver,
            logger = logger,
            builtinAudioResolver = builtinAudioResolver,
        )
        val library = DesktopLibraryStoreImpl(
            paths = paths,
            settingsStore = settingsStore,
            auth = auth,
            localMusic = localMusic,
            downloads = downloads,
            logger = logger,
            httpClient = httpClient,
        )

        val autoplaySession = DesktopAutoplaySessionState()
        val autoplayRecommender = DesktopAutoplayRecommender(
            auth = auth,
            library = library,
            builtinAudioResolver = builtinAudioResolver,
            httpClient = httpClient,
            logger = logger,
            contextUriProvider = { playbackRef?.currentContextUri() },
            hiddenTrackUrisProvider = { settingsStore.current().hiddenTrackUris },
        )

        val audioEngine = createAudioEngine(
            paths = paths,
            settingsStore = settingsStore,
            logger = logger,
            scope = scope,
            httpClient = httpClient,
            debugMonitor = debugMonitor,
            builtinAudioResolver = builtinAudioResolver,
            librespotService = librespotService,
            autoplayRecommender = autoplayRecommender,
            autoplaySession = autoplaySession,
            playbackProvider = { playbackRef },
        )

        val playbackController = DesktopPlaybackControllerImpl(
            settingsStore = settingsStore,
            auth = auth,
            library = library,
            extensions = extensions,
            downloads = downloads,
            lyricsResolver = lyricsResolver,
            audioEngine = audioEngine,
            os = os,
            logger = logger,
            scope = scope,
            builtinAudioResolver = builtinAudioResolver,
            librespotService = librespotService,
            slimChromiumHost = slimChromiumHost,
            autoplayRecommender = autoplayRecommender,
            autoplaySession = autoplaySession,
            httpClient = httpClient,
        )
        playbackRef = playbackController

        val radioService = DesktopRadioServiceImpl(
            paths = paths,
            httpClient = httpClient,
            logger = logger,
        )
        val accessKeyConfig = accessKeyConfigOverride ?: DesktopAccessKeyConfigLoader.load()
        val accessKeyManager = DesktopAccessKeyManager(
            paths = paths,
            config = accessKeyConfig,
            httpClient = httpClient,
            logger = logger,
        )
        val canvasService = DesktopCanvasServiceImpl(
            paths = paths,
            settingsStore = settingsStore,
            spotifyApiProvider = { auth.spotifyApi.value },
            httpClient = httpClient,
            logger = logger,
            debugMonitor = debugMonitor,
            scope = scope,
        )
        val extensionCatalog = DesktopExtensionCatalogServiceImpl(
            paths = paths,
            settingsStore = settingsStore,
            extensions = extensions,
            logger = logger,
        )

        val services = DesktopAppServices(
            settings = settingsStore,
            auth = auth,
            playback = playbackController,
            library = library,
            extensions = extensions,
            downloads = downloads,
            lyrics = lyricsResolver,
            localMusic = localMusic,
            os = os,
            logger = logger,
            autoEqCatalog = { AutoEqCatalogLoader.loadCatalog() },
            radio = radioService,
            debug = debugMonitor,
            accessKey = accessKeyManager,
            canvas = canvasService,
            extensionCatalog = extensionCatalog,
        )
        val runtime = DesktopAppRuntime(services, scope, audioEngine, playbackController, librespotService)
        runtime.registerShutdownHook()
        return runtime
    }

    private fun createDebugMonitor(
        scope: CoroutineScope,
        settingsStore: DesktopSettingsStoreImpl,
    ): DesktopDebugMonitorImpl {
        val debugMonitor = DesktopDebugMonitorImpl(initialEnabled = settingsStore.current().debugModeEnabled)
        scope.launch {
            settingsStore.settings
                .map { it.debugModeEnabled }
                .distinctUntilChanged()
                .collect { debugMonitor.setEnabled(it) }
        }
        return debugMonitor
    }

    private fun createExtensionHost(
        paths: DesktopPaths,
        settingsStore: DesktopSettingsStoreImpl,
        scope: CoroutineScope,
        os: DesktopOsIntegrationImpl,
        logger: DesktopAppLog,
        debugMonitor: DesktopDebugMonitorImpl,
        authProvider: () -> DesktopAuthSessionManager?,
        playbackProvider: () -> DesktopPlaybackControllerImpl?,
    ): DesktopExtensionHostImpl = DesktopExtensionHostImpl(
        paths = paths,
        settingsStore = settingsStore,
        spotifyApiProvider = { authProvider()?.spotifyApi?.value },
        nowPlayingProvider = {
            playbackProvider()?.playback?.value?.currentTrack?.let(DesktopPlaybackAdapters::toExtensionTrackInfo)
        },
        playbackControlHandler = { _, action, arg ->
            val ctrl = playbackProvider() ?: return@DesktopExtensionHostImpl false
            scope.launch {
                when (action) {
                    "play" -> ctrl.resume()
                    "pause" -> ctrl.pause()
                    "next" -> ctrl.next()
                    "previous" -> ctrl.previous()
                    "seek" -> if (arg != null) ctrl.seekTo(arg)
                }
            }
            true
        },
        notificationHandler = { extId, text ->
            os.showNotification(extId, text)
        },
        logger = logger,
        debugMonitor = debugMonitor,
    )

    private fun createAudioEngine(
        paths: DesktopPaths,
        settingsStore: DesktopSettingsStoreImpl,
        logger: DesktopAppLog,
        scope: CoroutineScope,
        httpClient: OkHttpClient,
        debugMonitor: DesktopDebugMonitorImpl,
        builtinAudioResolver: DesktopBuiltinAudioResolver,
        librespotService: DesktopLibrespotService,
        autoplayRecommender: DesktopAutoplayRecommender,
        autoplaySession: DesktopAutoplaySessionState,
        playbackProvider: () -> DesktopPlaybackControllerImpl?,
    ): DesktopAudioEngineImpl {
        var audioEngineRef: DesktopAudioEngineImpl? = null
        val engine = DesktopAudioEngineImpl(
            paths = paths,
            settingsStore = settingsStore,
            logger = logger,
            scope = scope,
            httpClient = httpClient,
            streamResolver = { track, ahead ->
                playbackProvider()?.resolveStreamForEngine(track, ahead) ?: track
            },
            debugMonitor = debugMonitor,
            streamInvalidator = { failed ->
                builtinAudioResolver.invalidateStream(DesktopPlaybackAdapters.toExtensionTrackInfo(failed))
            },
            librespotOpener = { spotifyUri ->
                val current = settingsStore.current()
                librespotService.openTrackDecoder(
                    trackUri = spotifyUri,
                    quality = current.audioQuality,
                    dataSaver = current.dataSaverEnabled,
                )
            },
            autoplayProvider = { seedTracks, excludeKeys ->
                val state = audioEngineRef?.state?.value
                val queueTail = state?.queue?.takeLast(6).orEmpty()
                autoplayRecommender.recommendBatch(
                    seedTrack = state?.currentTrack ?: seedTracks.firstOrNull(),
                    contextUri = playbackProvider()?.currentContextUri(),
                    sessionState = autoplaySession,
                    extraExcludeKeys = excludeKeys,
                    fallbackSeeds = seedTracks,
                    queueTail = queueTail,
                    limit = 12,
                    requireSpotifyUris = false,
                )
            },
            autoplaySession = autoplaySession,
        )
        audioEngineRef = engine
        return engine
    }
}
