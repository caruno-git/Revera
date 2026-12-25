/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import java.io.File

enum class DesktopPlatform(val displayName: String) {
    WINDOWS("Windows"),
    LINUX("Linux"),
    MACOS("macOS"),
    UNKNOWN("Desktop"),
}

enum class DesktopLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

data class DesktopLogEntry(
    val timestampMs: Long,
    val level: DesktopLogLevel,
    val tag: String,
    val message: String,
)

data class DesktopMediaMetadata(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String? = null,
    val coverLocalPath: String? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val canNext: Boolean = true,
    val canPrevious: Boolean = true,
)

enum class DesktopMediaCommand {
    PLAY,
    PAUSE,
    TOGGLE_PLAY_PAUSE,
    NEXT,
    PREVIOUS,
    STOP,
    SHOW_WINDOW,
    QUIT,
}

interface DesktopLogger {
    val entries: StateFlow<List<DesktopLogEntry>>

    fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable? = null)

    fun debug(tag: String, message: String) = log(DesktopLogLevel.DEBUG, tag, message)

    fun info(tag: String, message: String) = log(DesktopLogLevel.INFO, tag, message)

    fun warn(tag: String, message: String, throwable: Throwable? = null) =
        log(DesktopLogLevel.WARN, tag, message, throwable)

    fun error(tag: String, message: String, throwable: Throwable? = null) =
        log(DesktopLogLevel.ERROR, tag, message, throwable)

    suspend fun exportDiagnostics(destination: File): File
}

interface DesktopOsIntegration : Closeable {
    val platform: DesktopPlatform
    val paths: DesktopPaths
    val commands: SharedFlow<DesktopMediaCommand>
    val seekCommands: SharedFlow<Long>
    val traySupported: Boolean
    val mediaControlsSupported: Boolean

    fun start(onShowWindow: () -> Unit, onQuit: () -> Unit)

    fun updateMediaState(metadata: DesktopMediaMetadata)

    fun showNotification(title: String, message: String)

    fun pickDirectory(title: String, initialDir: File? = null): File?

    fun pickFile(title: String, extensions: List<String>, initialDir: File? = null): File?

    fun revealInFileManager(path: File): Boolean
}
