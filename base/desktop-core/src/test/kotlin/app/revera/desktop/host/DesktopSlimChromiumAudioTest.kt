/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class DesktopSlimChromiumAudioTest {

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config").apply { mkdirs() },
        dataDir = File(root, "data").apply { mkdirs() },
        cacheDir = File(root, "cache").apply { mkdirs() },
        logsDir = File(root, "logs").apply { mkdirs() },
        extensionsDir = File(root, "ext").apply { mkdirs() },
        downloadsDir = File(root, "dl").apply { mkdirs() },
        browserProfileDir = File(root, "bp").apply { mkdirs() },
        lyricsCacheDir = File(root, "ly").apply { mkdirs() },
        streamCacheDir = File(root, "st").apply { mkdirs() },
    )

    @Test
    fun discoveryFindsInstalledChromiumOnWindowsLinuxAndHonorsOverride() {
        val winFound = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Windows 11",
            env = { key -> if (key == "PROGRAMFILES") """C:\Program Files""" else null },
            isExecutable = { it.endsWith("msedge.exe", ignoreCase = true) },
        )
        assertNotNull(winFound)
        assertEquals(DesktopBrowserKind.EDGE, winFound?.kind)

        val linuxFound = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Linux",
            env = { key -> if (key == "PATH") "/usr/bin" else null },
            isExecutable = { it == "/usr/bin/brave-browser" || it.endsWith("brave-browser") },
        )
        assertNotNull(linuxFound)
        assertEquals(DesktopBrowserKind.BRAVE, linuxFound?.kind)

        val custom = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            overridePath = "/opt/custom/chromium",
            osName = "Linux",
            isExecutable = { it == "/opt/custom/chromium" },
        )
        assertNotNull(custom)
        assertEquals(DesktopBrowserKind.CHROMIUM, custom?.kind)
    }

    @Test
    fun slimCommandUsesStrippedFlagsNeverPassesMuteAudioAndAdaptsByPlatform(@TempDir tmpDir: Path) {
        val browser = DesktopBrowserInfo(DesktopBrowserKind.CHROME, "Google Chrome", "/usr/bin/google-chrome")
        val profile = File(tmpDir.toFile(), "profile")

        val winArgs = DesktopSlimChromiumAudioHost.buildSlimCommand(browser, profile, port = 41234, useHiddenAppWindow = true)
        assertTrue(winArgs.contains("--disable-gpu"))
        assertTrue(winArgs.contains("--disable-extensions"))
        assertTrue(winArgs.contains("--blink-settings=imagesEnabled=false"))
        assertTrue(winArgs.contains("--renderer-process-limit=1"))
        assertTrue(winArgs.contains("--autoplay-policy=no-user-gesture-required"))
        assertTrue(winArgs.contains("--app=about:blank"))
        assertFalse(winArgs.any { it.contains("mute-audio", ignoreCase = true) })

        val linuxArgs = DesktopSlimChromiumAudioHost.buildSlimCommand(browser, profile, port = 41234, useHiddenAppWindow = false)
        assertTrue(linuxArgs.contains("--headless=new"))
        assertTrue(linuxArgs.contains("about:blank"))
        assertFalse(linuxArgs.any { it.contains("mute-audio", ignoreCase = true) })
    }

    @Test
    fun hostReportsClearErrorWhenCookiesOrBrowserAreMissingWithoutSpawningProcess(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = DesktopSlimChromiumAudioHost(
            paths = testPaths(tmpDir.toFile()),
            httpClient = OkHttpClient(),
            logger = RecordingDesktopLogger(),
            parentScope = scope,
            browserFinder = { null },
        )
        try {
            assertFalse(host.start(emptyList(), null, adBlockEnabled = true))
            assertTrue(host.status.value.lastError.orEmpty().contains("cookie", ignoreCase = true))
            assertFalse(host.status.value.running)

            assertFalse(host.start(listOf(PassCookie("sp_dc", "test-cookie")), null, adBlockEnabled = true))
            assertTrue(host.status.value.lastError.orEmpty().contains("Chromium", ignoreCase = true))
            assertFalse(host.status.value.running)

            host.stop()
            assertFalse(host.status.value.enabled)
        } finally {
            host.close()
            scope.cancel()
        }
    }
}
