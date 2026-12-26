/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopPlatform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class DesktopPlatformPathsTest {

    @Test
    fun detectsPlatformFromOsName() {
        assertEquals(DesktopPlatform.WINDOWS, DesktopPlatformPaths.detectPlatform("Windows 11"))
        assertEquals(DesktopPlatform.WINDOWS, DesktopPlatformPaths.detectPlatform("Windows 10"))
        assertEquals(DesktopPlatform.LINUX, DesktopPlatformPaths.detectPlatform("Linux"))
        assertEquals(DesktopPlatform.LINUX, DesktopPlatformPaths.detectPlatform("FreeBSD"))
        assertEquals(DesktopPlatform.MACOS, DesktopPlatformPaths.detectPlatform("Mac OS X"))
        assertEquals(DesktopPlatform.MACOS, DesktopPlatformPaths.detectPlatform("Darwin"))
        assertEquals(DesktopPlatform.UNKNOWN, DesktopPlatformPaths.detectPlatform("Plan9"))
        assertEquals(DesktopPlatform.UNKNOWN, DesktopPlatformPaths.detectPlatform(""))
    }

    @Test
    fun resolvesWindowsPathsUsingLocalAppData(@TempDir tempDir: Path) {
        val localAppData = tempDir.resolve("LocalAppData").toFile()
        val home = tempDir.resolve("Home").toFile()
        val paths = DesktopPlatformPaths.resolve(
            osName = "Windows 11",
            env = { key -> if (key == "LOCALAPPDATA") localAppData.absolutePath else null },
            userHome = home,
        )

        val expectedBase = File(localAppData, "Revera")
        assertEquals(File(expectedBase, "config"), paths.configDir)
        assertEquals(File(expectedBase, "data"), paths.dataDir)
        assertEquals(File(expectedBase, "cache"), paths.cacheDir)
        assertEquals(File(expectedBase, "logs"), paths.logsDir)
        assertEquals(File(expectedBase, "extensions"), paths.extensionsDir)
        assertEquals(File(expectedBase, "downloads"), paths.downloadsDir)
        assertEquals(File(expectedBase, "browser-profile"), paths.browserProfileDir)
        assertEquals(File(File(expectedBase, "cache"), "lyrics-cache"), paths.lyricsCacheDir)
        assertEquals(File(File(expectedBase, "cache"), "stream-cache"), paths.streamCacheDir)
    }

    @Test
    fun resolvesWindowsFallbackWhenLocalAppDataMissing(@TempDir tempDir: Path) {
        val home = tempDir.resolve("UserHome").toFile()
        val paths = DesktopPlatformPaths.resolve(
            osName = "Windows 10",
            env = { null },
            userHome = home,
        )

        val expectedBase = File(File(File(home, "AppData"), "Local"), "Revera")
        assertEquals(File(expectedBase, "config"), paths.configDir)
        assertEquals(File(expectedBase, "data"), paths.dataDir)
        assertEquals(File(expectedBase, "logs"), paths.logsDir)
        assertEquals(File(expectedBase, "browser-profile"), paths.browserProfileDir)
    }

    @Test
    fun resolvesLinuxXdgCustomOverrides(@TempDir tempDir: Path) {
        val xdgConfig = tempDir.resolve("xdg-config").toFile()
        val xdgData = tempDir.resolve("xdg-data").toFile()
        val xdgCache = tempDir.resolve("xdg-cache").toFile()
        val home = tempDir.resolve("linux-home").toFile()
        val envMap = mapOf(
            "XDG_CONFIG_HOME" to xdgConfig.absolutePath,
            "XDG_DATA_HOME" to xdgData.absolutePath,
            "XDG_CACHE_HOME" to xdgCache.absolutePath,
        )

        val paths = DesktopPlatformPaths.resolve(
            osName = "Linux",
            env = { key -> envMap[key] },
            userHome = home,
        )

        assertEquals(File(xdgConfig, "revera"), paths.configDir)
        assertEquals(File(xdgData, "revera"), paths.dataDir)
        assertEquals(File(xdgCache, "revera"), paths.cacheDir)
        assertEquals(File(File(xdgData, "revera"), "logs"), paths.logsDir)
        assertEquals(File(File(xdgData, "revera"), "extensions"), paths.extensionsDir)
        assertEquals(File(File(xdgData, "revera"), "downloads"), paths.downloadsDir)
        assertEquals(File(File(xdgData, "revera"), "browser-profile"), paths.browserProfileDir)
        assertEquals(File(File(xdgCache, "revera"), "lyrics-cache"), paths.lyricsCacheDir)
        assertEquals(File(File(xdgCache, "revera"), "stream-cache"), paths.streamCacheDir)
    }

    @Test
    fun resolvesLinuxDefaultsAndIgnoresRelativeXdgValues(@TempDir tempDir: Path) {
        val home = tempDir.resolve("linux-default-home").toFile()
        val envMap = mapOf(
            "XDG_CONFIG_HOME" to "relative/config",
            "XDG_DATA_HOME" to "   ",
        )

        val paths = DesktopPlatformPaths.resolve(
            osName = "Linux",
            env = { key -> envMap[key] },
            userHome = home,
        )

        assertEquals(File(File(home, ".config"), "revera"), paths.configDir)
        assertEquals(File(File(File(home, ".local"), "share"), "revera"), paths.dataDir)
        assertEquals(File(File(home, ".cache"), "revera"), paths.cacheDir)
    }

    @Test
    fun resolvesMacOsLibraryDirectories(@TempDir tempDir: Path) {
        val home = tempDir.resolve("mac-home").toFile()
        val paths = DesktopPlatformPaths.resolve(
            osName = "Mac OS X",
            env = { null },
            userHome = home,
        )

        val appSupport = File(File(File(home, "Library"), "Application Support"), "Revera")
        val caches = File(File(File(home, "Library"), "Caches"), "Revera")
        val logs = File(File(File(home, "Library"), "Logs"), "Revera")

        assertEquals(File(appSupport, "config"), paths.configDir)
        assertEquals(File(appSupport, "data"), paths.dataDir)
        assertEquals(caches, paths.cacheDir)
        assertEquals(logs, paths.logsDir)
        assertEquals(File(appSupport, "extensions"), paths.extensionsDir)
        assertEquals(File(appSupport, "downloads"), paths.downloadsDir)
        assertEquals(File(appSupport, "browser-profile"), paths.browserProfileDir)
        assertEquals(File(caches, "lyrics-cache"), paths.lyricsCacheDir)
        assertEquals(File(caches, "stream-cache"), paths.streamCacheDir)
    }

    @Test
    fun ensureDirectoriesCreatesAllResolvedFolders(@TempDir tempDir: Path) {
        val paths = DesktopPlatformPaths.resolve(
            osName = "Windows 11",
            env = { key -> if (key == "LOCALAPPDATA") tempDir.toFile().absolutePath else null },
            userHome = tempDir.toFile(),
        )

        paths.ensureDirectories()

        assertTrue(paths.configDir.isDirectory)
        assertTrue(paths.dataDir.isDirectory)
        assertTrue(paths.cacheDir.isDirectory)
        assertTrue(paths.logsDir.isDirectory)
        assertTrue(paths.extensionsDir.isDirectory)
        assertTrue(paths.downloadsDir.isDirectory)
        assertTrue(paths.browserProfileDir.isDirectory)
        assertTrue(paths.lyricsCacheDir.isDirectory)
        assertTrue(paths.streamCacheDir.isDirectory)
    }
}
