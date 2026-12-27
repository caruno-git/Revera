/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.audio.DesktopAudioEngineImpl
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * End-to-end composition root wiring all `:desktop-core` subsystems into [DesktopAppServices].
 */
class DesktopAppRuntime internal constructor(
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

    internal fun registerShutdownHook() {
        try {
            Runtime.getRuntime().addShutdownHook(shutdownHook)
        } catch (e: IllegalStateException) {
            services.logger.debug(TAG, "JVM shutdown already in progress; skipped hook registration: ${e.message}")
        } catch (e: SecurityException) {
            services.logger.warn(TAG, "Unable to register JVM shutdown hook: ${e.message}")
        }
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
                    runRefreshStep("Access-key lock pause") { playbackController.pause() }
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
                        runRefreshStep("Periodic access-key verify") { services.accessKey.verifyNow() }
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
        runCatching { (services.library as? Closeable)?.close() }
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
        ): DesktopAppRuntime = DesktopAppRuntimeWiring.create(
            pathsOverride = pathsOverride,
            accessKeyConfigOverride = accessKeyConfigOverride,
        )
    }
}
