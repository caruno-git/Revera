/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import java.io.File
import java.util.Locale

object DesktopPlatformPaths {
    private const val APP_DIR_WINDOWS = "Revera"
    private const val APP_DIR_MACOS = "Revera"
    private const val APP_DIR_LINUX = "revera"
    private const val APP_DIR_FALLBACK = ".revera"

    fun detectPlatform(osName: String = System.getProperty("os.name").orEmpty()): DesktopPlatform {
        val normalized = osName.trim().lowercase(Locale.ROOT)
        return when {
            normalized.contains("mac") || normalized.contains("darwin") -> DesktopPlatform.MACOS
            normalized.contains("win") -> DesktopPlatform.WINDOWS
            normalized.contains("nux") ||
                normalized.contains("nix") ||
                normalized.contains("aix") ||
                normalized.contains("bsd") -> DesktopPlatform.LINUX
            else -> DesktopPlatform.UNKNOWN
        }
    }

    fun resolve(
        osName: String = System.getProperty("os.name").orEmpty(),
        env: (String) -> String? = System::getenv,
        userHome: File = File(System.getProperty("user.home", ".")),
    ): DesktopPaths = resolveForPlatform(
        platform = detectPlatform(osName),
        env = env,
        userHome = userHome,
    )

    fun resolveForPlatform(
        platform: DesktopPlatform,
        env: (String) -> String? = System::getenv,
        userHome: File = File(System.getProperty("user.home", ".")),
    ): DesktopPaths = when (platform) {
        DesktopPlatform.WINDOWS -> resolveWindows(env, userHome)
        DesktopPlatform.LINUX -> resolveLinux(env, userHome)
        DesktopPlatform.MACOS -> resolveMacOs(userHome)
        DesktopPlatform.UNKNOWN -> resolveFallback(userHome)
    }

    private fun resolveWindows(env: (String) -> String?, userHome: File): DesktopPaths {
        val localAppData = env("LOCALAPPDATA")?.trim()?.takeIf { it.isNotEmpty() }
        val baseDir = if (localAppData != null) {
            File(localAppData, APP_DIR_WINDOWS)
        } else {
            File(File(File(userHome, "AppData"), "Local"), APP_DIR_WINDOWS)
        }
        val cacheDir = File(baseDir, "cache")
        return DesktopPaths(
            configDir = File(baseDir, "config"),
            dataDir = File(baseDir, "data"),
            cacheDir = cacheDir,
            logsDir = File(baseDir, "logs"),
            extensionsDir = File(baseDir, "extensions"),
            downloadsDir = File(baseDir, "downloads"),
            browserProfileDir = File(baseDir, "browser-profile"),
            lyricsCacheDir = File(cacheDir, "lyrics-cache"),
            streamCacheDir = File(cacheDir, "stream-cache"),
        )
    }

    private fun resolveLinux(env: (String) -> String?, userHome: File): DesktopPaths {
        val configHome = resolveXdgRoot(
            rawValue = env("XDG_CONFIG_HOME"),
            fallback = File(userHome, ".config"),
        )
        val dataHome = resolveXdgRoot(
            rawValue = env("XDG_DATA_HOME"),
            fallback = File(File(userHome, ".local"), "share"),
        )
        val cacheHome = resolveXdgRoot(
            rawValue = env("XDG_CACHE_HOME"),
            fallback = File(userHome, ".cache"),
        )
        val configDir = File(configHome, APP_DIR_LINUX)
        val dataDir = File(dataHome, APP_DIR_LINUX)
        val cacheDir = File(cacheHome, APP_DIR_LINUX)
        return DesktopPaths(
            configDir = configDir,
            dataDir = dataDir,
            cacheDir = cacheDir,
            logsDir = File(dataDir, "logs"),
            extensionsDir = File(dataDir, "extensions"),
            downloadsDir = File(dataDir, "downloads"),
            browserProfileDir = File(dataDir, "browser-profile"),
            lyricsCacheDir = File(cacheDir, "lyrics-cache"),
            streamCacheDir = File(cacheDir, "stream-cache"),
        )
    }

    private fun resolveMacOs(userHome: File): DesktopPaths {
        val libraryDir = File(userHome, "Library")
        val appSupport = File(File(libraryDir, "Application Support"), APP_DIR_MACOS)
        val cacheDir = File(File(libraryDir, "Caches"), APP_DIR_MACOS)
        val logsDir = File(File(libraryDir, "Logs"), APP_DIR_MACOS)
        return DesktopPaths(
            configDir = File(appSupport, "config"),
            dataDir = File(appSupport, "data"),
            cacheDir = cacheDir,
            logsDir = logsDir,
            extensionsDir = File(appSupport, "extensions"),
            downloadsDir = File(appSupport, "downloads"),
            browserProfileDir = File(appSupport, "browser-profile"),
            lyricsCacheDir = File(cacheDir, "lyrics-cache"),
            streamCacheDir = File(cacheDir, "stream-cache"),
        )
    }

    private fun resolveFallback(userHome: File): DesktopPaths {
        val baseDir = File(userHome, APP_DIR_FALLBACK)
        val cacheDir = File(baseDir, "cache")
        return DesktopPaths(
            configDir = File(baseDir, "config"),
            dataDir = File(baseDir, "data"),
            cacheDir = cacheDir,
            logsDir = File(baseDir, "logs"),
            extensionsDir = File(baseDir, "extensions"),
            downloadsDir = File(baseDir, "downloads"),
            browserProfileDir = File(baseDir, "browser-profile"),
            lyricsCacheDir = File(cacheDir, "lyrics-cache"),
            streamCacheDir = File(cacheDir, "stream-cache"),
        )
    }

    // XDG spec requires absolute paths; accept POSIX leading '/' as well so Linux paths test cleanly on Windows.
    private fun resolveXdgRoot(rawValue: String?, fallback: File): File {
        val trimmed = rawValue?.trim().orEmpty()
        if (trimmed.isEmpty()) return fallback
        val isAbsolute = trimmed.startsWith("/") || File(trimmed).isAbsolute
        return if (isAbsolute) File(trimmed) else fallback
    }
}
