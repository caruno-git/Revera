/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopWindowBounds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

const val MIN_DESKTOP_WINDOW_WIDTH = 900
const val MIN_DESKTOP_WINDOW_HEIGHT = 600

fun sanitizeWindowBounds(
    bounds: DesktopWindowBounds,
    screenWidth: Int,
    screenHeight: Int,
): DesktopWindowBounds {
    if (screenWidth <= 0 || screenHeight <= 0) {
        return bounds.copy(
            x = null,
            y = null,
            width = bounds.width.coerceAtLeast(MIN_DESKTOP_WINDOW_WIDTH),
            height = bounds.height.coerceAtLeast(MIN_DESKTOP_WINDOW_HEIGHT),
        )
    }

    val clampedWidth = if (screenWidth >= MIN_DESKTOP_WINDOW_WIDTH) {
        bounds.width.coerceIn(MIN_DESKTOP_WINDOW_WIDTH, screenWidth)
    } else {
        MIN_DESKTOP_WINDOW_WIDTH
    }
    val clampedHeight = if (screenHeight >= MIN_DESKTOP_WINDOW_HEIGHT) {
        bounds.height.coerceIn(MIN_DESKTOP_WINDOW_HEIGHT, screenHeight)
    } else {
        MIN_DESKTOP_WINDOW_HEIGHT
    }

    val rawX = bounds.x
    val rawY = bounds.y
    val sanitizedX: Int?
    val sanitizedY: Int?
    if (rawX != null && rawY != null) {
        val maxX = (screenWidth - clampedWidth).coerceAtLeast(0)
        val maxY = (screenHeight - clampedHeight).coerceAtLeast(0)
        sanitizedX = rawX.coerceIn(0, maxX)
        sanitizedY = rawY.coerceIn(0, maxY)
    } else {
        sanitizedX = null
        sanitizedY = null
    }

    return bounds.copy(
        x = sanitizedX,
        y = sanitizedY,
        width = clampedWidth,
        height = clampedHeight,
    )
}

class DesktopSettingsStoreImpl(
    private val settingsFile: File,
    private val logger: DesktopLogger? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : DesktopSettingsStore {

    constructor(
        paths: DesktopPaths,
        logger: DesktopLogger? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clockMs: () -> Long = System::currentTimeMillis,
    ) : this(
        settingsFile = File(paths.configDir, SETTINGS_FILE_NAME),
        logger = logger,
        ioDispatcher = ioDispatcher,
        clockMs = clockMs,
    )

    private val mutex = Mutex()
    private val state = MutableStateFlow(loadFromDisk())

    override val settings: StateFlow<DesktopSettings> = state.asStateFlow()

    override fun current(): DesktopSettings = state.value

    override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings =
        mutex.withLock {
            val previous = state.value
            val updated = transform(previous)
            if (updated != previous || !settingsFile.isFile) {
                withContext(ioDispatcher) {
                    writeToDisk(updated)
                }
            }
            state.value = updated
            updated
        }

    override suspend fun reload(): DesktopSettings = mutex.withLock {
        val loaded = withContext(ioDispatcher) {
            loadFromDisk()
        }
        state.value = loaded
        loaded
    }

    override suspend fun reset(): DesktopSettings = mutex.withLock {
        val defaults = DesktopSettings()
        withContext(ioDispatcher) {
            writeToDisk(defaults)
        }
        state.value = defaults
        defaults
    }

    private fun loadFromDisk(): DesktopSettings {
        val raw = try {
            AtomicFileStore.readTextOrNull(settingsFile)
        } catch (e: IOException) {
            logger?.warn(TAG, "Failed to read settings file, falling back to defaults", e)
            return DesktopSettings()
        } ?: return DesktopSettings()

        if (raw.isBlank()) {
            backupCorruptFile("Settings file was empty")
            return DesktopSettings()
        }

        return try {
            json.decodeFromString(DesktopSettings.serializer(), raw)
        } catch (e: SerializationException) {
            backupCorruptFile("Settings JSON is corrupt: ${e.message}")
            DesktopSettings()
        } catch (e: IllegalArgumentException) {
            backupCorruptFile("Settings JSON contains invalid data: ${e.message}")
            DesktopSettings()
        }
    }

    private fun writeToDisk(value: DesktopSettings) {
        val encoded = json.encodeToString(DesktopSettings.serializer(), value)
        AtomicFileStore.writeTextAtomically(settingsFile, encoded)
    }

    private fun backupCorruptFile(reason: String) {
        val parentDir = settingsFile.absoluteFile.parentFile
        if (parentDir == null || !settingsFile.isFile) {
            logger?.warn(TAG, "$reason; using defaults")
            return
        }
        val backupFile = nextBackupFile(parentDir, clockMs())
        try {
            Files.move(
                settingsFile.toPath(),
                backupFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            logger?.warn(TAG, "$reason; moved corrupt file to ${backupFile.name} and loaded defaults")
        } catch (moveError: IOException) {
            try {
                val bytes = Files.readAllBytes(settingsFile.toPath())
                AtomicFileStore.writeBytesAtomically(backupFile, bytes)
                Files.deleteIfExists(settingsFile.toPath())
                logger?.warn(TAG, "$reason; copied corrupt file to ${backupFile.name} and loaded defaults")
            } catch (copyError: IOException) {
                copyError.addSuppressed(moveError)
                logger?.warn(TAG, "$reason; failed to back up corrupt settings file", copyError)
            }
        }
    }

    private fun nextBackupFile(parentDir: File, timestampMs: Long): File {
        val initial = File(parentDir, "settings.corrupt.$timestampMs.json")
        if (!initial.exists()) return initial
        var suffix = 1
        while (true) {
            val candidate = File(parentDir, "settings.corrupt.$timestampMs.$suffix.json")
            if (!candidate.exists()) return candidate
            suffix++
        }
    }

    companion object {
        const val SETTINGS_FILE_NAME = "settings.json"
        private const val TAG = "SettingsStore"

        val json: Json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun sanitizeWindowBounds(
            bounds: DesktopWindowBounds,
            screenWidth: Int,
            screenHeight: Int,
        ): DesktopWindowBounds = app.revera.desktop.os.sanitizeWindowBounds(
            bounds = bounds,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
    }
}
