/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopDownloadQuality
import app.revera.desktop.contracts.DesktopDspSettings
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.contracts.DesktopWindowBounds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class DesktopSettingsStoreTest {

    @Test
    fun atomicFileStoreWritesOverwritesAndLeavesNoTempFiles(@TempDir tempDir: Path) {
        val target = tempDir.resolve("nested/state.json").toFile()
        assertNull(AtomicFileStore.readTextOrNull(target))

        AtomicFileStore.writeTextAtomically(target, "first-version")
        assertEquals("first-version", AtomicFileStore.readTextOrNull(target))

        AtomicFileStore.writeTextAtomically(target, "second-version-updated")
        assertEquals("second-version-updated", AtomicFileStore.readTextOrNull(target))

        val parentDir = target.parentFile
        val leftovers = parentDir?.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue(leftovers.isEmpty(), "Expected no leftover .tmp files, found: $leftovers")
    }

    @Test
    fun persistsAndReloadsFullSettingsRoundtrip(@TempDir tempDir: Path) = runTest {
        val settingsFile = tempDir.resolve("config/settings.json").toFile()
        val store = DesktopSettingsStoreImpl(settingsFile = settingsFile)
        assertEquals(DesktopSettings(), store.current())

        val expected = DesktopSettings(
            accountMode = DesktopAccountMode.SPOTIFY,
            themeMode = DesktopThemeMode.AMOLED,
            accentArgb = 0xFF33AAFFL,
            liteGpuMode = true,
            closeToTray = false,
            minimizeToTray = true,
            enableMediaKeys = false,
            enableOsMediaControls = true,
            audioQuality = DesktopAudioQuality.LOSSLESS,
            downloadQuality = DesktopDownloadQuality.HIGH_320,
            downloadDirectory = "/music/downloads",
            localMusicDirectories = listOf("/music/flac", "/music/vinyl"),
            excludedLocalFolders = setOf("/music/flac/samples"),
            lyricsOrder = listOf("lrclib", "spotify", "genius"),
            audioSourceOrder = listOf("ext.lossless", "spotify"),
            downloadSourceOrder = listOf("ext.lossless"),
            perTrackSourceOverrides = mapOf("spotify:track:abc" to "ext.lossless"),
            wordSyncedLyrics = false,
            showLyricsTranslation = false,
            showLyricsRomanization = true,
            lyricsExtraSources = true,
            listenSyncEnabled = false,
            dataSaverEnabled = true,
            prefetchDepth = 4,
            browserExecutableOverride = "/usr/bin/chromium",
            windowBounds = DesktopWindowBounds(x = 140, y = 90, width = 1440, height = 900, maximized = true),
            dsp = DesktopDspSettings(
                eqEnabled = true,
                eqPresetName = "ROCK",
                customBandGainsDb = listOf(4f, 3f, 1f, 0f, -1f, 0f, 1f, 2f, 3f, 4f),
                customPreampDb = -3.5f,
                autoEqEnabled = true,
                autoEqName = "HD 650",
                spatialEnabled = true,
                spatialWidth = 1.8f,
                reverbEnabled = true,
                reverbPresetName = "HALL",
                reverbMix = 0.35f,
                speed = 1.05f,
                pitch = 0.98f,
                linkPitchToSpeed = true,
                normalizeVolume = true,
                normalizeTargetLufs = -16.0f,
                crossfadeSeconds = 6,
                autoMixEnabled = true,
                bitPerfectBypass = false,
            ),
            pinnedPlaylistUris = listOf("spotify:playlist:12345"),
            recentSearches = listOf("M83", "Daft Punk"),
            sidebarCollapsed = true,
            onboardingCompleted = true,
            language = "ru",
            uiScale = 1.15f,
            sidebarWidthDp = 280,
            rightPanelWidthDp = 410,
            playlistsSectionCollapsed = true,
            showTopBarUpdates = true,
            showTopBarFriends = true,
            showPlayerNowPlayingButton = false,
            showPlayerLyricsButton = false,
            showPlayerQueueButton = true,
            showPlayerDspButton = true,
            showPlayerDevicesButton = false,
            showSidebarWhatsNew = true,
            showSidebarLiveRadio = true,
            showSidebarRecents = false,
            showSidebarRecap = true,
        )

        val saved = store.update { expected }
        assertEquals(expected, saved)
        assertEquals(expected, store.settings.value)
        assertTrue(settingsFile.isFile)

        val reloadedStore = DesktopSettingsStoreImpl(settingsFile = settingsFile)
        assertEquals(expected, reloadedStore.current())
        assertEquals(expected, reloadedStore.reload())
    }

    @Test
    fun recoversFromCorruptSettingsFileByBackingItUp(@TempDir tempDir: Path) = runTest {
        val configDir = tempDir.resolve("config").toFile()
        val settingsFile = File(configDir, DesktopSettingsStoreImpl.SETTINGS_FILE_NAME)
        val corruptContent = "{ malformed json content"
        AtomicFileStore.writeTextAtomically(settingsFile, corruptContent)

        val store = DesktopSettingsStoreImpl(
            settingsFile = settingsFile,
            clockMs = { 1700000123456L },
        )

        assertEquals(DesktopSettings(), store.current())
        val backupFile = File(configDir, "settings.corrupt.1700000123456.json")
        assertTrue(backupFile.isFile, "Expected corrupt settings backup at ${backupFile.path}")
        assertEquals(corruptContent, AtomicFileStore.readTextOrNull(backupFile))
        assertFalse(settingsFile.exists())

        store.update { it.copy(onboardingCompleted = true) }
        assertTrue(settingsFile.isFile)
        assertTrue(DesktopSettingsStoreImpl(settingsFile = settingsFile).current().onboardingCompleted)
    }

    @Test
    fun ignoresUnknownJsonKeysDuringReload(@TempDir tempDir: Path) = runTest {
        val settingsFile = tempDir.resolve("settings.json").toFile()
        AtomicFileStore.writeTextAtomically(
            settingsFile,
            """{"themeMode":"IMMERSIVE","futureUnknownFlag":true,"nestedUnknown":{"a":1}}""",
        )

        val store = DesktopSettingsStoreImpl(settingsFile = settingsFile)
        assertEquals(DesktopThemeMode.IMMERSIVE, store.current().themeMode)

        val resetResult = store.reset()
        assertEquals(DesktopSettings(), resetResult)
        assertEquals(DesktopThemeMode.DARK, DesktopSettingsStoreImpl(settingsFile = settingsFile).current().themeMode)
    }

    @Test
    fun concurrentUpdatesSerializeCleanlyWithoutLosingChanges(@TempDir tempDir: Path) = runTest {
        val settingsFile = tempDir.resolve("concurrent-settings.json").toFile()
        val store = DesktopSettingsStoreImpl(settingsFile = settingsFile)

        val jobs = (1..25).map { index ->
            async {
                store.update { current ->
                    current.copy(recentSearches = current.recentSearches + "query-$index")
                }
            }
        }
        jobs.awaitAll()

        val finalSearches = store.current().recentSearches
        assertEquals(25, finalSearches.size)
        assertEquals((1..25).map { "query-$it" }.toSet(), finalSearches.toSet())
        assertEquals(finalSearches, DesktopSettingsStoreImpl(settingsFile = settingsFile).current().recentSearches)
    }

    @Test
    fun sanitizeWindowBoundsClampsUndersizedOversizedAndOffScreenGeometry() {
        val tooSmall = sanitizeWindowBounds(
            bounds = DesktopWindowBounds(x = 50, y = 60, width = 400, height = 300, maximized = false),
            screenWidth = 1920,
            screenHeight = 1080,
        )
        assertEquals(DesktopWindowBounds(x = 50, y = 60, width = 900, height = 600, maximized = false), tooSmall)

        val offScreenPositive = sanitizeWindowBounds(
            bounds = DesktopWindowBounds(x = 5000, y = 3000, width = 1280, height = 820, maximized = false),
            screenWidth = 1920,
            screenHeight = 1080,
        )
        assertEquals(DesktopWindowBounds(x = 640, y = 260, width = 1280, height = 820, maximized = false), offScreenPositive)

        val offScreenNegative = sanitizeWindowBounds(
            bounds = DesktopWindowBounds(x = -600, y = -300, width = 1280, height = 820, maximized = true),
            screenWidth = 1920,
            screenHeight = 1080,
        )
        assertEquals(DesktopWindowBounds(x = 0, y = 0, width = 1280, height = 820, maximized = true), offScreenNegative)

        val oversized = sanitizeWindowBounds(
            bounds = DesktopWindowBounds(x = 10, y = 10, width = 4000, height = 2400, maximized = false),
            screenWidth = 1920,
            screenHeight = 1080,
        )
        assertEquals(DesktopWindowBounds(x = 0, y = 0, width = 1920, height = 1080, maximized = false), oversized)

        val centered = DesktopSettingsStoreImpl.sanitizeWindowBounds(
            bounds = DesktopWindowBounds(x = null, y = null, width = 500, height = 400, maximized = false),
            screenWidth = 1920,
            screenHeight = 1080,
        )
        assertEquals(DesktopWindowBounds(x = null, y = null, width = 900, height = 600, maximized = false), centered)

        val unknownScreen = sanitizeWindowBounds(
            bounds = DesktopWindowBounds(x = 100, y = 100, width = 700, height = 500, maximized = false),
            screenWidth = 0,
            screenHeight = 0,
        )
        assertEquals(DesktopWindowBounds(x = null, y = null, width = 900, height = 600, maximized = false), unknownScreen)
    }
}
