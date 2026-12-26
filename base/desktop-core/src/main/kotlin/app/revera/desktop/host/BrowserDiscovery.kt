/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopPlatform
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

interface BrowserEnvironment {
    val osName: String
    val pathSeparator: String

    fun env(name: String): String?

    fun userHome(): String?

    fun isExecutableFile(path: String): Boolean

    fun canonicalPath(path: String): String

    fun probeVersion(executablePath: String): String?
}

class SystemBrowserEnvironment : BrowserEnvironment {
    override val osName: String
        get() = System.getProperty("os.name").orEmpty()

    override val pathSeparator: String
        get() = File.pathSeparator

    override fun env(name: String): String? = System.getenv(name)

    override fun userHome(): String? = System.getProperty("user.home")

    override fun isExecutableFile(path: String): Boolean {
        val file = File(path)
        return file.isFile && file.canExecute()
    }

    override fun canonicalPath(path: String): String =
        try {
            File(path).canonicalPath
        } catch (_: IOException) {
            File(path).absolutePath
        }

    override fun probeVersion(executablePath: String): String? {
        val isWindows = osName.lowercase(Locale.ROOT).contains("win")
        if (isWindows) {
            // Avoid spawning Chromium with --version on Windows, where it opens a window instead of printing.
            val parent = File(executablePath).parentFile ?: return null
            val dirs = parent.listFiles() ?: return null
            return dirs
                .asSequence()
                .filter { it.isDirectory && VERSION_DIR_REGEX.matches(it.name) }
                .map { it.name }
                .sortedWith(VERSION_COMPARATOR)
                .lastOrNull()
        }
        return try {
            val process = ProcessBuilder(executablePath, "--version")
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(VERSION_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                return null
            }
            if (process.exitValue() != 0) return null
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            VERSION_TOKEN_REGEX.find(output)?.value ?: output.takeIf { it.isNotEmpty() }
        } catch (_: IOException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    companion object {
        private const val VERSION_PROBE_TIMEOUT_MS = 2_000L
        private val VERSION_DIR_REGEX = Regex("""^\d+\.\d+\.\d+\.\d+$""")
        private val VERSION_TOKEN_REGEX = Regex("""\d+\.\d+\.\d+\.\d+""")
        private val VERSION_COMPARATOR = Comparator<String> { a, b ->
            val pa = a.split('.')
            val pb = b.split('.')
            val count = maxOf(pa.size, pb.size)
            for (i in 0 until count) {
                val va = pa.getOrNull(i)?.toIntOrNull() ?: 0
                val vb = pb.getOrNull(i)?.toIntOrNull() ?: 0
                if (va != vb) return@Comparator va.compareTo(vb)
            }
            0
        }
    }
}

class BrowserDiscovery(
    private val environment: BrowserEnvironment = SystemBrowserEnvironment(),
) {
    private data class Candidate(
        val kind: DesktopBrowserKind,
        val path: String,
    )

    fun platform(): DesktopPlatform {
        val os = environment.osName.lowercase(Locale.ROOT)
        return when {
            "win" in os -> DesktopPlatform.WINDOWS
            "mac" in os || "darwin" in os -> DesktopPlatform.MACOS
            "nux" in os || "nix" in os || "aix" in os -> DesktopPlatform.LINUX
            else -> DesktopPlatform.UNKNOWN
        }
    }

    fun validateOverride(
        overridePath: String?,
        probeVersion: Boolean = false,
    ): DesktopBrowserInfo? {
        val trimmed = overridePath?.trim().orEmpty()
        if (trimmed.isEmpty() || !environment.isExecutableFile(trimmed)) return null
        val canonical = environment.canonicalPath(trimmed)
        val version = if (probeVersion) environment.probeVersion(canonical) else null
        return DesktopBrowserInfo(
            kind = DesktopBrowserKind.CUSTOM,
            name = DesktopBrowserKind.CUSTOM.displayName,
            executablePath = canonical,
            version = version,
        )
    }

    fun discover(
        overridePath: String? = null,
        probeVersions: Boolean = false,
    ): List<DesktopBrowserInfo> {
        val currentPlatform = platform()
        val caseInsensitivePaths = currentPlatform == DesktopPlatform.WINDOWS
        val seen = LinkedHashSet<String>()
        val discovered = ArrayList<DesktopBrowserInfo>()

        fun normalizeKey(path: String): String =
            if (caseInsensitivePaths) path.lowercase(Locale.ROOT) else path

        validateOverride(overridePath, probeVersion = probeVersions)?.let { custom ->
            if (seen.add(normalizeKey(custom.executablePath))) {
                discovered += custom
            }
        }

        val candidates = when (currentPlatform) {
            DesktopPlatform.WINDOWS -> windowsCandidates()
            DesktopPlatform.LINUX -> linuxCandidates()
            DesktopPlatform.MACOS -> macOsCandidates()
            DesktopPlatform.UNKNOWN -> emptyList()
        }

        for (candidate in candidates) {
            if (!environment.isExecutableFile(candidate.path)) continue
            val canonical = environment.canonicalPath(candidate.path)
            if (!seen.add(normalizeKey(canonical))) continue
            val version = if (probeVersions) environment.probeVersion(canonical) else null
            discovered += DesktopBrowserInfo(
                kind = candidate.kind,
                name = candidate.kind.displayName,
                executablePath = canonical,
                version = version,
            )
        }

        return discovered
    }

    fun resolvePreferred(
        overridePath: String? = null,
        probeVersions: Boolean = false,
    ): DesktopBrowserInfo? = discover(overridePath, probeVersions).firstOrNull()

    private fun windowsCandidates(): List<Candidate> {
        val roots = linkedSetOf<String>()
        listOf(
            envAny("ProgramFiles", "PROGRAMFILES"),
            envAny("ProgramFiles(x86)", "PROGRAMFILES(X86)"),
            envAny("LOCALAPPDATA", "LocalAppData"),
        ).forEach { dir ->
            if (!dir.isNullOrBlank()) roots += dir.trimEnd('\\', '/')
        }

        val relativeTargets = listOf(
            DesktopBrowserKind.CHROME to listOf(
                "Google\\Chrome\\Application\\chrome.exe",
                "Google\\Chrome Beta\\Application\\chrome.exe",
                "Google\\Chrome SxS\\Application\\chrome.exe",
            ),
            DesktopBrowserKind.CHROMIUM to listOf(
                "Chromium\\Application\\chrome.exe",
                "Ungoogled Chromium\\Application\\chrome.exe",
            ),
            DesktopBrowserKind.EDGE to listOf(
                "Microsoft\\Edge\\Application\\msedge.exe",
                "Microsoft\\Edge Beta\\Application\\msedge.exe",
            ),
            DesktopBrowserKind.BRAVE to listOf(
                "BraveSoftware\\Brave-Browser\\Application\\brave.exe",
            ),
        )

        val candidates = ArrayList<Candidate>()
        for ((kind, relPaths) in relativeTargets) {
            for (root in roots) {
                for (rel in relPaths) {
                    candidates += Candidate(kind, "$root\\$rel")
                }
            }
        }

        val pathDirs = pathEntries()
        val pathExecutables = listOf(
            DesktopBrowserKind.CHROME to listOf("chrome.exe"),
            DesktopBrowserKind.CHROMIUM to listOf("chromium.exe"),
            DesktopBrowserKind.EDGE to listOf("msedge.exe"),
            DesktopBrowserKind.BRAVE to listOf("brave.exe"),
        )
        for ((kind, names) in pathExecutables) {
            for (dir in pathDirs) {
                val base = dir.trimEnd('\\', '/')
                for (name in names) {
                    candidates += Candidate(kind, "$base\\$name")
                }
            }
        }
        return candidates
    }

    private fun linuxCandidates(): List<Candidate> {
        val searchDirs = linkedSetOf(
            "/usr/bin",
            "/usr/local/bin",
            "/snap/bin",
            "/var/lib/flatpak/exports/bin",
        )
        environment.userHome()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { home ->
            searchDirs += "$home/.local/share/flatpak/exports/bin"
        }
        pathEntries().forEach { dir ->
            val trimmed = dir.trimEnd('/')
            if (trimmed.isNotEmpty()) searchDirs += trimmed
        }

        val binaryNames = listOf(
            DesktopBrowserKind.CHROME to listOf(
                "google-chrome",
                "google-chrome-stable",
                "google-chrome-beta",
                "com.google.Chrome",
            ),
            DesktopBrowserKind.CHROMIUM to listOf(
                "chromium",
                "chromium-browser",
                "org.chromium.Chromium",
                "ungoogled-chromium",
            ),
            DesktopBrowserKind.EDGE to listOf(
                "microsoft-edge",
                "microsoft-edge-stable",
                "microsoft-edge-beta",
                "com.microsoft.Edge",
            ),
            DesktopBrowserKind.BRAVE to listOf(
                "brave-browser",
                "brave",
                "com.brave.Browser",
            ),
        )

        val candidates = ArrayList<Candidate>()
        for ((kind, names) in binaryNames) {
            for (dir in searchDirs) {
                for (name in names) {
                    candidates += Candidate(kind, "$dir/$name")
                }
            }
        }
        candidates += Candidate(DesktopBrowserKind.CHROME, "/opt/google/chrome/chrome")
        candidates += Candidate(DesktopBrowserKind.EDGE, "/opt/microsoft/msedge/msedge")
        candidates += Candidate(DesktopBrowserKind.BRAVE, "/opt/brave.com/brave/brave")
        return candidates
    }

    private fun macOsCandidates(): List<Candidate> {
        val appRoots = linkedSetOf("/Applications")
        environment.userHome()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { home ->
            appRoots += "$home/Applications"
        }

        val bundles = listOf(
            DesktopBrowserKind.CHROME to listOf(
                "Google Chrome.app/Contents/MacOS/Google Chrome",
                "Google Chrome Beta.app/Contents/MacOS/Google Chrome Beta",
            ),
            DesktopBrowserKind.CHROMIUM to listOf(
                "Chromium.app/Contents/MacOS/Chromium",
            ),
            DesktopBrowserKind.EDGE to listOf(
                "Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
            ),
            DesktopBrowserKind.BRAVE to listOf(
                "Brave Browser.app/Contents/MacOS/Brave Browser",
            ),
        )

        val candidates = ArrayList<Candidate>()
        for ((kind, relPaths) in bundles) {
            for (root in appRoots) {
                for (rel in relPaths) {
                    candidates += Candidate(kind, "$root/$rel")
                }
            }
        }

        val pathDirs = pathEntries()
        val pathNames = listOf(
            DesktopBrowserKind.CHROME to listOf("google-chrome"),
            DesktopBrowserKind.CHROMIUM to listOf("chromium"),
            DesktopBrowserKind.EDGE to listOf("microsoft-edge"),
            DesktopBrowserKind.BRAVE to listOf("brave-browser"),
        )
        for ((kind, names) in pathNames) {
            for (dir in pathDirs) {
                val base = dir.trimEnd('/')
                if (base.isEmpty()) continue
                for (name in names) {
                    candidates += Candidate(kind, "$base/$name")
                }
            }
        }
        return candidates
    }

    private fun envAny(vararg names: String): String? {
        for (name in names) {
            val value = environment.env(name)
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun pathEntries(): List<String> {
        val raw = envAny("PATH", "Path") ?: return emptyList()
        val sep = environment.pathSeparator.ifEmpty { File.pathSeparator }
        return raw.split(sep).map { it.trim() }.filter { it.isNotEmpty() }
    }
}
