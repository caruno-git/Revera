/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class DesktopOsIntegrationImpl(
    override val platform: DesktopPlatform = DesktopPlatformPaths.detectPlatform(),
    override val paths: DesktopPaths = DesktopPlatformPaths.resolveForPlatform(platform),
    private val logger: DesktopLogger? = null,
    enableMediaControls: Boolean = true,
    coverArtExtractor: ((String) -> ByteArray?)? = null,
    httpClient: OkHttpClient? = null,
    private val trayManager: DesktopTrayManager = DesktopTrayManager(logger = logger),
    private val mediaController: OsMediaController = DesktopMediaControls.create(
        platform = platform,
        logger = logger,
        enabled = enableMediaControls,
        cacheDir = paths.cacheDir,
        coverArtExtractor = coverArtExtractor,
        httpClient = httpClient,
    ),
    private val fileDialogs: DesktopFileDialogs = DesktopFileDialogs(
        platform = platform,
        logger = logger,
    ),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : DesktopOsIntegration {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 64)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 32)

    override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
    override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

    override val traySupported: Boolean
        get() = trayManager.supported

    override val mediaControlsSupported: Boolean
        get() = mediaController.supported

    override fun start(onShowWindow: () -> Unit, onQuit: () -> Unit) {
        if (closed.get() || !started.compareAndSet(false, true)) return
        paths.ensureDirectories()

        scope.launch {
            mediaController.commands.collect { command ->
                if (command == DesktopMediaCommand.SHOW_WINDOW) {
                    onShowWindow()
                } else if (command == DesktopMediaCommand.QUIT) {
                    onQuit()
                }
                commandsFlow.tryEmit(command)
            }
        }

        scope.launch {
            mediaController.seekCommands.collect { positionMs ->
                seekCommandsFlow.tryEmit(positionMs.coerceAtLeast(0L))
            }
        }

        mediaController.start()
        trayManager.start(
            onShowWindow = {
                onShowWindow()
                commandsFlow.tryEmit(DesktopMediaCommand.SHOW_WINDOW)
            },
            onQuit = {
                onQuit()
                commandsFlow.tryEmit(DesktopMediaCommand.QUIT)
            },
            onMediaCommand = { command ->
                commandsFlow.tryEmit(command)
            },
        )
    }

    override fun updateMediaState(metadata: DesktopMediaMetadata) {
        if (closed.get()) return
        trayManager.updatePlayingState(
            title = metadata.title,
            artist = metadata.artist,
            isPlaying = metadata.isPlaying,
        )
        mediaController.updateMetadata(metadata)
    }

    override fun showNotification(title: String, message: String) {
        if (closed.get()) return
        trayManager.showNotification(title = title, message = message)
    }

    override fun pickDirectory(title: String, initialDir: File?): File? =
        fileDialogs.pickDirectory(title = title, initialDir = initialDir)

    override fun pickFile(title: String, extensions: List<String>, initialDir: File?): File? =
        fileDialogs.pickFile(title = title, extensions = extensions, initialDir = initialDir)

    override fun revealInFileManager(path: File): Boolean =
        fileDialogs.revealInFileManager(path)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scope.cancel()
        try {
            mediaController.close()
        } catch (e: Exception) {
            logger?.warn(TAG, "Error closing OS media controller", e)
        }
        try {
            trayManager.close()
        } catch (e: Exception) {
            logger?.warn(TAG, "Error closing desktop tray manager", e)
        }
    }

    companion object {
        private const val TAG = "DesktopOsIntegration"
    }
}
