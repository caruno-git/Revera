/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.extensions.TrackInfo
import app.revera.desktop.audio.AutoEqCatalogLoader
import app.revera.desktop.audio.DesktopAudioEngineImpl
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.downloads.DesktopDownloadManagerImpl
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import app.revera.desktop.host.DesktopAuthSessionManager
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
import kotlinx.coroutines.launch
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
) : Closeable {
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    fun start(onShowWindow: () -> Unit, onQuit: () -> Unit) {
        if (closed.get() || !started.compareAndSet(false, true)) return
        services.os.start(onShowWindow = onShowWindow, onQuit = onQuit)
        scope.launch {
            try {
                services.extensions.initialize()
                services.auth.discoverBrowsers()
                val currentSettings = services.settings.current()
                if (currentSettings.localMusicDirectories.isNotEmpty()) {
                    services.library.scanLocalFolders()
                }
                if (currentSettings.onboardingCompleted) {
                    when (currentSettings.accountMode) {
                        DesktopAccountMode.NONE -> services.auth.useNoAccountMode()
                        DesktopAccountMode.SPOTIFY -> services.auth.signInSpotify(interactive = false)
                        DesktopAccountMode.YTMUSIC -> services.auth.signInYouTubeMusic(interactive = false)
                    }
                    services.library.refreshHome(force = false)
                    services.library.refreshLibrary(force = false)
                    if (currentSettings.accountMode != DesktopAccountMode.NONE &&
                        services.auth.state.value is DesktopAuthState.Connected
                    ) {
                        scope.launch {
                            try {
                                services.library.refreshWhatsNew()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                services.logger.debug(TAG, "Background What's New refresh failed: ${e.message}")
                            }
                        }
                        scope.launch {
                            try {
                                services.library.refreshCategories()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                services.logger.debug(TAG, "Background categories refresh failed: ${e.message}")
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

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { playbackController.close() }
        runCatching { audioEngine.close() }
        runCatching { services.downloads.close() }
        runCatching { services.extensions.close() }
        runCatching { services.auth.close() }
        runCatching { services.os.close() }
        scope.cancel()
    }

    companion object {
        private const val TAG = "DesktopAppRuntime"

        fun create(pathsOverride: DesktopPaths? = null): DesktopAppRuntime {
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

            val os = DesktopOsIntegrationImpl(
                platform = platform,
                paths = paths,
                logger = logger,
                enableMediaControls = settingsStore.current().enableOsMediaControls,
            )

            var authRef: DesktopAuthSessionManager? = null
            var playbackRef: DesktopPlaybackControllerImpl? = null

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
            )
            authRef = auth

            val localMusic = DesktopLocalMusicScannerImpl(paths = paths, logger = logger)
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

            val audioEngine = DesktopAudioEngineImpl(
                paths = paths,
                settingsStore = settingsStore,
                logger = logger,
                scope = scope,
                httpClient = httpClient,
                streamResolver = { track, ahead ->
                    playbackRef?.resolveStreamForEngine(track, ahead) ?: track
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
            )
            playbackRef = playbackController

            val radioService = DesktopRadioServiceImpl(
                paths = paths,
                httpClient = httpClient,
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
            )
            return DesktopAppRuntime(services, scope, audioEngine, playbackController)
        }
    }
}
