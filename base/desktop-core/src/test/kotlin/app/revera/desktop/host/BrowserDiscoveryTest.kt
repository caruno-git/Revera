/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopPlatform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BrowserDiscoveryTest {

    @Test
    fun `discovers Windows browsers across Program Files, Program Files x86, LocalAppData, and PATH`() {
        val chromePath = "Z:\\Program Files\\Google\\Chrome\\Application\\chrome.exe"
        val edgePath = "Z:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe"
        val bravePath = "Z:\\Users\\tester\\AppData\\Local\\BraveSoftware\\Brave-Browser\\Application\\brave.exe"
        val chromiumPath = "Z:\\Tools\\bin\\chromium.exe"

        val env = FakeBrowserEnvironment(
            osName = "Windows 11",
            envVars = mapOf(
                "ProgramFiles" to "Z:\\Program Files",
                "ProgramFiles(x86)" to "Z:\\Program Files (x86)",
                "LOCALAPPDATA" to "Z:\\Users\\tester\\AppData\\Local",
                "PATH" to "Z:\\Tools\\bin;Z:\\Program Files\\Google\\Chrome\\Application",
            ),
            executablePaths = setOf(chromePath, edgePath, bravePath, chromiumPath),
            versions = mapOf(chromePath to "132.0.6834.110"),
        )
        val discovery = BrowserDiscovery(env)

        assertEquals(DesktopPlatform.WINDOWS, discovery.platform())
        val found = discovery.discover(probeVersions = true)

        assertEquals(
            listOf(
                DesktopBrowserKind.CHROME,
                DesktopBrowserKind.EDGE,
                DesktopBrowserKind.BRAVE,
                DesktopBrowserKind.CHROMIUM,
            ),
            found.map { it.kind },
        )
        assertEquals(chromePath, found.first().executablePath)
        assertEquals("132.0.6834.110", found.first().version)
        assertEquals(edgePath, found[1].executablePath)
        assertEquals(bravePath, found[2].executablePath)
        assertEquals(chromiumPath, found[3].executablePath)
    }

    @Test
    fun `discovers Linux browsers across standard bin, snap, flatpak, and PATH with symlink dedup`() {
        val chromeBin = "/usr/bin/google-chrome"
        val chromeStableLink = "/usr/bin/google-chrome-stable"
        val chromiumSnap = "/snap/bin/chromium"
        val edgeFlatpak = "/var/lib/flatpak/exports/bin/com.microsoft.Edge"
        val braveUserFlatpak = "/home/alex/.local/share/flatpak/exports/bin/com.brave.Browser"

        val env = FakeBrowserEnvironment(
            osName = "Linux",
            homeDir = "/home/alex",
            envVars = mapOf("PATH" to "/usr/local/bin:/usr/bin"),
            executablePaths = setOf(
                chromeBin,
                chromeStableLink,
                chromiumSnap,
                edgeFlatpak,
                braveUserFlatpak,
            ),
            canonicalAliases = mapOf(
                chromeStableLink to "/opt/google/chrome/google-chrome",
                chromeBin to "/opt/google/chrome/google-chrome",
            ),
        )
        val discovery = BrowserDiscovery(env)

        assertEquals(DesktopPlatform.LINUX, discovery.platform())
        val found = discovery.discover()

        assertEquals(
            listOf(
                DesktopBrowserKind.CHROME,
                DesktopBrowserKind.CHROMIUM,
                DesktopBrowserKind.EDGE,
                DesktopBrowserKind.BRAVE,
            ),
            found.map { it.kind },
        )
        assertEquals("/opt/google/chrome/google-chrome", found[0].executablePath)
        assertEquals(chromiumSnap, found[1].executablePath)
        assertEquals(edgeFlatpak, found[2].executablePath)
        assertEquals(braveUserFlatpak, found[3].executablePath)
    }

    @Test
    fun `discovers macOS browsers in system and user Applications bundles`() {
        val chromeMac = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
        val braveMac = "/Users/alex/Applications/Brave Browser.app/Contents/MacOS/Brave Browser"
        val edgeMac = "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"

        val env = FakeBrowserEnvironment(
            osName = "Mac OS X",
            homeDir = "/Users/alex",
            executablePaths = setOf(chromeMac, braveMac, edgeMac),
        )
        val discovery = BrowserDiscovery(env)

        assertEquals(DesktopPlatform.MACOS, discovery.platform())
        val found = discovery.discover()

        assertEquals(
            listOf(DesktopBrowserKind.CHROME, DesktopBrowserKind.EDGE, DesktopBrowserKind.BRAVE),
            found.map { it.kind },
        )
        assertEquals(chromeMac, discovery.resolvePreferred()?.executablePath)
    }

    @Test
    fun `places valid custom browser override first and deduplicates identical canonical path`() {
        val chromeBin = "/usr/bin/google-chrome"
        val edgeBin = "/usr/bin/microsoft-edge"
        val customAlias = "/home/alex/bin/my-browser"

        val env = FakeBrowserEnvironment(
            osName = "Linux",
            executablePaths = setOf(chromeBin, edgeBin, customAlias),
            canonicalAliases = mapOf(customAlias to chromeBin),
        )
        val discovery = BrowserDiscovery(env)

        val found = discovery.discover(overridePath = customAlias)
        assertEquals(2, found.size)
        assertEquals(DesktopBrowserKind.CUSTOM, found[0].kind)
        assertEquals(chromeBin, found[0].executablePath)
        assertEquals(DesktopBrowserKind.EDGE, found[1].kind)
        assertEquals(found[0], discovery.resolvePreferred(overridePath = customAlias))
    }

    @Test
    fun `ignores invalid custom override and falls back to auto-discovered browser`() {
        val chromiumBin = "/usr/local/bin/chromium"
        val env = FakeBrowserEnvironment(
            osName = "Linux",
            executablePaths = setOf(chromiumBin),
        )
        val discovery = BrowserDiscovery(env)

        assertNull(discovery.validateOverride("/nonexistent/browser"))
        assertNull(discovery.validateOverride("   "))

        val found = discovery.discover(overridePath = "/nonexistent/browser")
        assertEquals(1, found.size)
        assertEquals(DesktopBrowserKind.CHROMIUM, found.single().kind)
        assertEquals(chromiumBin, found.single().executablePath)
    }

    @Test
    fun `returns empty list when no browsers are installed on unknown platform`() {
        val env = FakeBrowserEnvironment(osName = "Plan9")
        val discovery = BrowserDiscovery(env)

        assertEquals(DesktopPlatform.UNKNOWN, discovery.platform())
        assertTrue(discovery.discover().isEmpty())
        assertNull(discovery.resolvePreferred())
    }
}
