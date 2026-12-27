/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.extensions.TrackInfo
import app.revera.desktop.audio.AutoEqCatalogLoader
import app.revera.desktop.audio.DesktopAudioEngineImpl
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.canvas.DesktopCanvasServiceImpl
import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.downloads.DesktopDownloadManagerImpl
import app.revera.desktop.extensions.DesktopExtensionCatalogServiceImpl
import app.revera.desktop.extensions.DesktopExtensionHostImpl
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * End-to-end composition root wiring all `:desktop-core` subsystems into [DesktopAppServices].
 */
class DesktopAppRuntime private constructor(
    val services: DesktopAppServices,
    private val scope: CoroutineScope,
    private val audioEngine: DesktopAudioEngineImpl,
    private val playbackController: DesktopPlaybackControllerImpl,
    private val librespotService: DesktopLibrespotService,
) : Closeable {
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val shutdownHook = Thread(
        { closeInternal(fromShutdownHook = true) },
        "revera-desktop-shutdown",
    )

    fun start(onShowWindow: () -> Unit, onQuit: () -> Unit) {
        if (closed.get() || !started.compareAndSet(false, true)) return
        services.os.start(onShowWindow = onShowWindow, onQuit = onQuit)
        observeSessionConnections()
        observeAccessKeyState()
        scope.launch {
            try {
                services.accessKey.initialize()
                services.extensions.initialize()
                val currentSettings = services.settings.current()
                if (currentSettings.localMusicDirectories.isNotEmpty()) {
                    services.library.scanLocalFolders()
                }
                if (currentSettings.onboardingCompleted) {
                    when (currentSettings.accountMode) {
                        DesktopAccountMode.NONE -> {
                            services.auth.useNoAccountMode()
                            services.library.refreshHome(force = false)
                            services.library.refreshLibrary(force = false)
                        }
                        DesktopAccountMode.SPOTIFY -> {
                            signInWithOneRetry { services.auth.signInSpotify(interactive = false) }
                            if (services.auth.spotifyApi.value == null) {
                                services.library.refreshHome(force = false)
                                services.library.refreshLibrary(force = false)
                            }
                        }
                        DesktopAccountMode.YTMUSIC -> {
                            signInWithOneRetry { services.auth.signInYouTubeMusic(interactive = false) }
                            if (services.auth.ytmAccount.value == null) {
                                services.library.refreshHome(force = false)
                                services.library.refreshLibrary(force = false)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn(TAG, "Background cold-start step failed: ${e.message}", e)
            }
        }
    }

    /** Transient browser/profile hiccups on cold start get one silent retry before the user sees anything. */
    private suspend fun signInWithOneRetry(attempt: suspend () -> DesktopAuthState): DesktopAuthState {
        val first = attempt()
        if (first !is DesktopAuthState.Error) return first
        delay(COLD_START_RETRY_DELAY_MS)
        return attempt()
    }

    fun setWindowVisible(visible: Boolean) {
        playbackController.setWindowVisible(visible)
    }

    override fun close() {
        closeInternal(fromShutdownHook = false)
    }

    private fun observeSessionConnections() {
        scope.launch {
            services.auth.spotifyApi.collectLatest { api ->
                if (api == null) return@collectLatest
                if (!api.ready.value) {
                    withTimeoutOrNull(SESSION_READY_WAIT_MS) { api.awaitReady() }
                }
                refreshConnectedLibraryContent("Spotify")
            }
        }
        scope.launch {
            services.auth.ytmAccount.collectLatest { account ->
                if (account == null) return@collectLatest
                refreshConnectedLibraryContent("YouTube Music")
            }
        }
    }

    private fun observeAccessKeyState() {
        scope.launch {
            services.accessKey.state.collectLatest { keyState ->
                if (services.accessKey.config.required && keyState is DesktopAccessKeyState.Locked) {
                    runCatching { playbackController.pause() }
                }
            }
        }
        if (services.accessKey.config.required || services.accessKey.config.isConfigured) {
            scope.launch {
                var ticks = 0
                while (!closed.get()) {
                    delay(KEY_LOCAL_CHECK_INTERVAL_MS)
                    ticks += 1
                    val localState = services.accessKey.checkLocalExpiry()
                    if (localState is DesktopAccessKeyState.Active && ticks % KEY_REMOTE_VERIFY_EVERY_TICKS == 0) {
                        runCatching { services.accessKey.verifyNow() }
                    }
                }
            }
        }
    }

    private suspend fun refreshConnectedLibraryContent(providerLabel: String) {
        coroutineScope {
            launch {
                runRefreshStep("$providerLabel home refresh") {
                    services.library.refreshHome(force = true)
                }
            }
            launch {
                runRefreshStep("$providerLabel library refresh") {
                    services.library.refreshLibrary(force = true)
                }
            }
            launch {
                runRefreshStep("$providerLabel What's New refresh") {
                    services.library.refreshWhatsNew()
                }
            }
            launch {
                runRefreshStep("$providerLabel categories refresh") {
                    services.library.refreshCategories()
                }
            }
        }
    }

    private suspend fun runRefreshStep(label: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.debug(TAG, "$label failed: ${e.message}")
        }
    }

    private fun registerShutdownHook() {
        try {
            Runtime.getRuntime().addShutdownHook(shutdownHook)
        } catch (e: IllegalStateException) {
            services.logger.debug(TAG, "JVM shutdown already in progress; skipped hook registration: ${e.message}")
        } catch (e: SecurityException) {
            services.logger.warn(TAG, "Unable to register JVM shutdown hook: ${e.message}")
        }
    }

    private fun closeInternal(fromShutdownHook: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        if (!fromShutdownHook) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook)
            } catch (e: IllegalStateException) {
                services.logger.debug(TAG, "JVM already shutting down while removing hook: ${e.message}")
            } catch (e: SecurityException) {
                services.logger.debug(TAG, "Unable to remove JVM shutdown hook: ${e.message}")
            }
        }
        runCatching { playbackController.close() }
        runCatching { audioEngine.close() }
        runCatching { librespotService.close() }
        runCatching { services.downloads.close() }
        runCatching { services.extensionCatalog.close() }
        runCatching { services.extensions.close() }
        runCatching { services.auth.close() }
        runCatching { services.os.close() }
        runCatching { (services.logger as? Closeable)?.close() }
        scope.cancel()
    }

    companion object {
        private const val TAG = "DesktopAppRuntime"
        private const val SESSION_READY_WAIT_MS = 10_000L
        private const val COLD_START_RETRY_DELAY_MS = 1_500L
        private const val KEY_LOCAL_CHECK_INTERVAL_MS = 60_000L
        private const val KEY_REMOTE_VERIFY_EVERY_TICKS = 15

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
            val debugMonitor = DesktopDebugMonitorImpl(initialEnabled = settingsStore.current().debugModeEnabled)
            scope.launch {
                settingsStore.settings
                    .map { it.debugModeEnabled }
                    .distinctUntilChanged()
                    .collect { debugMonitor.setEnabled(it) }
            }

            val extensions = DesktopExtensionHostImpl(
                paths = paths,
                settingsStore = settingsStore,
                spotifyApiProvider = { authRef?.spotifyApi?.value },
                nowPlayingProvider = {
                    playbackRef?.playback?.value?.currentTrack?.let { t ->
                        TrackInfo(
                            id = t.id,
                            uri = t.uri,
                            title = t.title,
                            artist = t.artist,
                            artists = t.artists,
                            album = t.album,
                            durationMs = t.durationMs,
                            isrc = t.isrc,
                            cover = t.coverUrl,
                        )
                    }
                },
                playbackControlHandler = { _, action, arg ->
                    val ctrl = playbackRef ?: return@DesktopExtensionHostImpl false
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
                    runCatching { extensions.installBytes(zipBytes, source = "pass", grantAll = true) }
                },
                sessionConnector = app.revera.desktop.host.DefaultDesktopDirectSessionConnector(paths, logger),
                passHostAddressProvider = { app.myspoti.pass.PassInvite.localAddress() },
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

            val autoplayRecommender = DesktopAutoplayRecommender(
                auth = auth,
                library = library,
                builtinAudioResolver = builtinAudioResolver,
                httpClient = httpClient,
                logger = logger,
                contextUriProvider = { playbackRef?.currentContextUri() },
            )

            val audioEngine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = settingsStore,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                streamResolver = { track, ahead ->
                    playbackRef?.resolveStreamForEngine(track, ahead) ?: track
                },
                debugMonitor = debugMonitor,
                streamInvalidator = { failed ->
                    builtinAudioResolver.invalidateStream(
                        TrackInfo(
                            id = failed.id,
                            uri = failed.uri,
                            title = failed.title,
                            artist = failed.artist,
                            artists = failed.artists,
                            album = failed.album,
                            durationMs = failed.durationMs,
                            isrc = failed.isrc,
                            cover = failed.coverUrl,
                        ),
                    )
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
                    autoplayRecommender.recommend(seedTracks, excludeKeys)
                },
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
    }
}
