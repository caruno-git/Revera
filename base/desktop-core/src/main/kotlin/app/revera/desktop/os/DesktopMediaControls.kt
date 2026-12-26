/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopPlatform
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.OkHttpClient
import java.awt.GraphicsEnvironment
import java.io.Closeable
import java.io.File

interface OsMediaController : Closeable {
    val supported: Boolean
    val commands: SharedFlow<DesktopMediaCommand>
    val seekCommands: SharedFlow<Long>

    fun start()

    fun updateMetadata(metadata: DesktopMediaMetadata)
}

class NoOpMediaController : OsMediaController {
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 1)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 1)

    override val supported: Boolean = false
    override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
    override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

    override fun start() {
        // Intentionally inactive on headless or unsupported platforms.
    }

    override fun updateMetadata(metadata: DesktopMediaMetadata) {
        // Intentionally inactive on headless or unsupported platforms.
    }

    override fun close() {
        // Intentionally inactive on headless or unsupported platforms.
    }
}

object DesktopMediaControls {
    fun create(
        platform: DesktopPlatform,
        logger: DesktopLogger? = null,
        enabled: Boolean = true,
        headless: Boolean = GraphicsEnvironment.isHeadless(),
        cacheDir: File? = null,
        coverArtExtractor: ((String) -> ByteArray?)? = null,
        httpClient: OkHttpClient? = null,
    ): OsMediaController {
        if (!enabled || headless) {
            return NoOpMediaController()
        }
        return when (platform) {
            DesktopPlatform.WINDOWS -> WindowsSmtcBridge(
                logger = logger,
                cacheDir = cacheDir,
                coverArtExtractor = coverArtExtractor,
                httpClient = httpClient,
            )
            DesktopPlatform.LINUX -> LinuxMprisBridge(
                logger = logger,
                cacheDir = cacheDir,
                coverArtExtractor = coverArtExtractor,
                httpClient = httpClient,
            )
            DesktopPlatform.MACOS, DesktopPlatform.UNKNOWN -> NoOpMediaController()
        }
    }
}
