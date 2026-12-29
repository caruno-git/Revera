/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopPlatform
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Lightweight discovery of installed Chromium-based browsers (Chrome, Edge, Brave, Chromium)
 * for the opt-in Slim Chromium Spotify Free audio backend. Never spawns browser processes during discovery.
 */
internal object DesktopSlimBrowserDiscovery {
    private data class Candidate(val kind: DesktopBrowserKind, val path: String)

    fun detectPlatform(osName: String = System.getProperty("os.name").orEmpty()): DesktopPlatform {
        val os = osName.lowercase(Locale.ROOT)
        return when {
            "win" in os -> DesktopPlatform.WINDOWS
            "mac" in os || "darwin" in os -> DesktopPlatform.MACOS
            "nux" in os || "nix" in os || "aix" in os -> DesktopPlatform.LINUX
            else -> DesktopPlatform.UNKNOWN
        }
    }

    fun findPreferredBrowser(
        overridePath: String? = null,
        managedRuntimeRoot: File? = null,
        osName: String = System.getProperty("os.name").orEmpty(),
        env: (String) -> String? = System::getenv,
        userHome: String? = System.getProperty("user.home"),
        isExecutable: (String) -> Boolean = ::defaultIsExecutable,
    ): DesktopBrowserInfo? {
        val trimmedOverride = overridePath?.trim().orEmpty()
        if (trimmedOverride.isNotEmpty() && isExecutable(trimmedOverride)) {
            val kind = inferKind(trimmedOverride)
            return DesktopBrowserInfo(
                kind = kind,
                name = kind.displayName,
                executablePath = canonicalPath(trimmedOverride),
            )
        }
        managedRuntimeRoot?.let { root ->
            val bundledExe = DesktopSlimRuntimeProvisioner.findExecutableIn(File(root, "spotify-tv-engine"))
            if (bundledExe != null && isExecutable(bundledExe.path)) {
                return DesktopBrowserInfo(
                    kind = DesktopBrowserKind.EMBEDDED,
                    name = DesktopBrowserKind.EMBEDDED.displayName,
                    executablePath = canonicalPath(bundledExe.path),
                )
            }
        }
        return discoverAll(osName, env, userHome, isExecutable).firstOrNull()
    }

    fun discoverAll(
        osName: String = System.getProperty("os.name").orEmpty(),
        env: (String) -> String? = System::getenv,
        userHome: String? = System.getProperty("user.home"),
        isExecutable: (String) -> Boolean = ::defaultIsExecutable,
    ): List<DesktopBrowserInfo> {
        val candidates = when (detectPlatform(osName)) {
            DesktopPlatform.WINDOWS -> windowsCandidates(env)
            DesktopPlatform.LINUX -> linuxCandidates(env, userHome)
            DesktopPlatform.MACOS -> macCandidates(userHome)
            DesktopPlatform.UNKNOWN -> emptyList()
        }
        val seen = HashSet<String>()
        val found = ArrayList<DesktopBrowserInfo>()
        for (cand in candidates) {
            if (!isExecutable(cand.path)) continue
            val resolved = canonicalPath(cand.path)
            if (!seen.add(resolved.lowercase(Locale.ROOT))) continue
            found += DesktopBrowserInfo(
                kind = cand.kind,
                name = cand.kind.displayName,
                executablePath = resolved,
            )
        }
        return found
    }

    private fun windowsCandidates(env: (String) -> String?): List<Candidate> {
        val roots = listOfNotNull(
            env("PROGRAMFILES")?.takeIf { it.isNotBlank() },
            env("PROGRAMFILES(X86)")?.takeIf { it.isNotBlank() },
            env("LOCALAPPDATA")?.takeIf { it.isNotBlank() },
        ).distinct()
        val relPaths = listOf(
            // Prefer browsers that bundle Widevine CDM natively (Edge, Chrome) before Brave/Chromium,
            // while still discovering Brave Origin and Beta/Nightly variants when Edge/Chrome are absent.
            DesktopBrowserKind.EDGE to """Microsoft\Edge\Application\msedge.exe""",
            DesktopBrowserKind.CHROME to """Google\Chrome\Application\chrome.exe""",
            DesktopBrowserKind.EDGE to """Microsoft\Edge Beta\Application\msedge.exe""",
            DesktopBrowserKind.CHROME to """Google\Chrome Beta\Application\chrome.exe""",
            DesktopBrowserKind.BRAVE to """BraveSoftware\Brave-Browser\Application\brave.exe""",
            DesktopBrowserKind.BRAVE to """BraveSoftware\Brave-Origin\Application\brave.exe""",
            DesktopBrowserKind.BRAVE to """BraveSoftware\Brave-Browser-Beta\Application\brave.exe""",
            DesktopBrowserKind.BRAVE to """BraveSoftware\Brave-Browser-Nightly\Application\brave.exe""",
            DesktopBrowserKind.CHROMIUM to """Chromium\Application\chrome.exe""",
            DesktopBrowserKind.FIREFOX to """Mozilla Firefox\firefox.exe""",
            DesktopBrowserKind.FIREFOX to """Firefox Developer Edition\firefox.exe""",
            DesktopBrowserKind.FIREFOX to """Firefox Nightly\firefox.exe""",
            DesktopBrowserKind.FIREFOX to """Zen Browser\zen.exe""",
            DesktopBrowserKind.FIREFOX to """LibreWolf\librewolf.exe""",
            DesktopBrowserKind.CUSTOM to """Vivaldi\Application\vivaldi.exe""",
        )
        val out = ArrayList<Candidate>(roots.size * relPaths.size)
        for ((kind, rel) in relPaths) {
            for (root in roots) {
                out += Candidate(kind, File(root, rel).path)
            }
        }
        return out
    }

    private fun linuxCandidates(env: (String) -> String?, userHome: String?): List<Candidate> {
        val pathDirs = env("PATH").orEmpty()
            .split(File.pathSeparatorChar)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("/usr/bin", "/usr/local/bin", "/snap/bin", "/var/lib/flatpak/exports/bin") }
        val bins = listOf(
            DesktopBrowserKind.CHROME to listOf("google-chrome-stable", "google-chrome"),
            DesktopBrowserKind.EDGE to listOf("microsoft-edge-stable", "microsoft-edge"),
            DesktopBrowserKind.BRAVE to listOf("brave-browser", "brave-browser-stable", "brave-origin", "brave"),
            DesktopBrowserKind.CHROMIUM to listOf("chromium", "chromium-browser"),
            DesktopBrowserKind.FIREFOX to listOf("firefox", "firefox-esr", "firefox-bin", "firefox-developer-edition", "zen-browser", "librewolf"),
            DesktopBrowserKind.CUSTOM to listOf("vivaldi-stable", "vivaldi"),
        )
        val out = ArrayList<Candidate>()
        for ((kind, names) in bins) {
            for (dir in pathDirs) {
                for (bin in names) {
                    out += Candidate(kind, File(dir, bin).path)
                }
            }
        }
        val optFixed = listOf(
            DesktopBrowserKind.CHROME to "/opt/google/chrome/chrome",
            DesktopBrowserKind.EDGE to "/opt/microsoft/msedge/msedge",
            DesktopBrowserKind.BRAVE to "/opt/brave.com/brave/brave",
            DesktopBrowserKind.BRAVE to "/opt/brave.com/brave-origin/brave",
            DesktopBrowserKind.CHROMIUM to "/usr/lib/chromium/chromium",
            DesktopBrowserKind.FIREFOX to "/usr/lib/firefox/firefox",
            DesktopBrowserKind.FIREFOX to "/opt/firefox/firefox",
            DesktopBrowserKind.FIREFOX to "/snap/bin/firefox",
        )
        optFixed.forEach { (kind, path) -> out += Candidate(kind, path) }
        if (!userHome.isNullOrBlank()) {
            out += Candidate(DesktopBrowserKind.CHROME, "$userHome/.local/bin/google-chrome")
            out += Candidate(DesktopBrowserKind.CHROMIUM, "$userHome/.local/bin/chromium")
        }
        return out
    }

    private fun macCandidates(userHome: String?): List<Candidate> {
        val bases = listOfNotNull(
            "/Applications",
            userHome?.takeIf { it.isNotBlank() }?.let { "$it/Applications" },
        )
        val rels = listOf(
            DesktopBrowserKind.EDGE to "Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
            DesktopBrowserKind.CHROME to "Google Chrome.app/Contents/MacOS/Google Chrome",
            DesktopBrowserKind.BRAVE to "Brave Browser.app/Contents/MacOS/Brave Browser",
            DesktopBrowserKind.BRAVE to "Brave Origin.app/Contents/MacOS/Brave Origin",
            DesktopBrowserKind.CHROMIUM to "Chromium.app/Contents/MacOS/Chromium",
            DesktopBrowserKind.FIREFOX to "Firefox.app/Contents/MacOS/firefox",
            DesktopBrowserKind.FIREFOX to "Firefox Developer Edition.app/Contents/MacOS/firefox",
            DesktopBrowserKind.FIREFOX to "Zen Browser.app/Contents/MacOS/zen",
            DesktopBrowserKind.FIREFOX to "LibreWolf.app/Contents/MacOS/librewolf",
        )
        return bases.flatMap { base -> rels.map { (kind, rel) -> Candidate(kind, "$base/$rel") } }
    }

    private fun inferKind(path: String): DesktopBrowserKind {
        val low = path.lowercase(Locale.ROOT)
        return when {
            "brave" in low -> DesktopBrowserKind.BRAVE
            "edge" in low || "msedge" in low -> DesktopBrowserKind.EDGE
            "firefox" in low || "librewolf" in low || "waterfox" in low || "floorp" in low ||
                low.endsWith("zen.exe") || low.endsWith("/zen") || "zen-browser" in low -> DesktopBrowserKind.FIREFOX
            "chromium" in low -> DesktopBrowserKind.CHROMIUM
            "chrome" in low -> DesktopBrowserKind.CHROME
            else -> DesktopBrowserKind.CUSTOM
        }
    }

    private fun defaultIsExecutable(path: String): Boolean {
        val file = File(path)
        return file.isFile && file.canExecute()
    }

    private fun canonicalPath(path: String): String = try {
        File(path).canonicalPath
    } catch (_: IOException) {
        File(path).absolutePath
    }
}
