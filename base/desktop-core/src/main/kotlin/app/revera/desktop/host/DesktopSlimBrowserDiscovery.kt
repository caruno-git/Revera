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
            // Prefer Microsoft Edge first on Windows: preinstalled on Windows 10/11 (no Chrome needed)
            // and runs leaner under --headless=new with full Widevine + AAC support.
            DesktopBrowserKind.EDGE to """Microsoft\Edge\Application\msedge.exe""",
            DesktopBrowserKind.BRAVE to """BraveSoftware\Brave-Browser\Application\brave.exe""",
            DesktopBrowserKind.CHROME to """Google\Chrome\Application\chrome.exe""",
            DesktopBrowserKind.CHROMIUM to """Chromium\Application\chrome.exe""",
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
            DesktopBrowserKind.BRAVE to listOf("brave-browser", "brave-browser-stable", "brave"),
            DesktopBrowserKind.EDGE to listOf("microsoft-edge-stable", "microsoft-edge"),
            DesktopBrowserKind.CHROME to listOf("google-chrome-stable", "google-chrome"),
            DesktopBrowserKind.CHROMIUM to listOf("chromium", "chromium-browser"),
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
            DesktopBrowserKind.BRAVE to "/opt/brave.com/brave/brave",
            DesktopBrowserKind.EDGE to "/opt/microsoft/msedge/msedge",
            DesktopBrowserKind.CHROMIUM to "/usr/lib/chromium/chromium",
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
            DesktopBrowserKind.BRAVE to "Brave Browser.app/Contents/MacOS/Brave Browser",
            DesktopBrowserKind.CHROME to "Google Chrome.app/Contents/MacOS/Google Chrome",
            DesktopBrowserKind.CHROMIUM to "Chromium.app/Contents/MacOS/Chromium",
        )
        return bases.flatMap { base -> rels.map { (kind, rel) -> Candidate(kind, "$base/$rel") } }
    }

    private fun inferKind(path: String): DesktopBrowserKind {
        val low = path.lowercase(Locale.ROOT)
        return when {
            "brave" in low -> DesktopBrowserKind.BRAVE
            "edge" in low || "msedge" in low -> DesktopBrowserKind.EDGE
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
