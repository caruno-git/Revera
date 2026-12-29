/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.os.AtomicFileStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.Locale

/**
 * Firefox Gecko Media Plugin (`gmp-widevinecdm`) staging and `user.js` generation for the
 * headless Firefox WebDriver BiDi Spotify TV worker.
 *
 * Firefox consumes the same Google Widevine CDM binaries as Chromium (`oimompecagnajdejgnnjijobebaeigek`)
 * but expects a flattened layout directly inside `<profileDir>/gmp-widevinecdm/<version>/`
 * (`manifest.json` + binary + optional `.sig`) paired with `media.gmp-widevinecdm.*` preferences.
 */
internal object DesktopSlimFirefoxSupport {
    private const val GMP_DIR_NAME = "gmp-widevinecdm"
    private val VERSION_REGEX = Regex("""^\d+(\.\d+){1,4}$""")
    private val json = Json { ignoreUnknownKeys = true }

    internal data class ValidFirefoxGmpDir(val version: String, val dir: File)

    fun flatBinaryFileName(platform: DesktopPlatform): String? = when (platform) {
        DesktopPlatform.WINDOWS -> "widevinecdm.dll"
        DesktopPlatform.LINUX -> "libwidevinecdm.so"
        DesktopPlatform.MACOS -> "libwidevinecdm.dylib"
        DesktopPlatform.UNKNOWN -> null
    }

    fun firefoxAbi(platform: DesktopPlatform, arch: String): String? {
        val low = arch.lowercase(Locale.ROOT)
        val isArm64 = "aarch64" in low || "arm64" in low
        val isX64 = "amd64" in low || "x86_64" in low || "x64" in low
        return when (platform) {
            DesktopPlatform.WINDOWS -> when {
                isArm64 -> "aarch64-msvc-aarch64"
                isX64 -> "x86_64-msvc-x64"
                else -> null
            }
            DesktopPlatform.LINUX, DesktopPlatform.MACOS -> when {
                isArm64 -> "aarch64-gcc3"
                isX64 -> "x86_64-gcc3"
                else -> null
            }
            DesktopPlatform.UNKNOWN -> null
        }
    }

    fun findExistingProfileGmp(profileDir: File, platform: DesktopPlatform): ValidFirefoxGmpDir? {
        val gmpRoot = File(profileDir, GMP_DIR_NAME)
        if (!gmpRoot.isDirectory) return null
        return gmpRoot.listFiles()
            ?.filter { it.isDirectory && VERSION_REGEX.matches(it.name) }
            ?.mapNotNull { readValidFlatGmpDir(it, platform) }
            ?.maxWithOrNull(compareBy(VersionComparator) { it.version })
    }

    fun findSystemFirefoxGmp(
        platform: DesktopPlatform,
        env: (String) -> String? = System::getenv,
        userHome: String? = System.getProperty("user.home"),
    ): ValidFirefoxGmpDir? {
        val profileParents = systemFirefoxProfileRoots(platform, env, userHome)
        val found = ArrayList<ValidFirefoxGmpDir>()
        for (parent in profileParents) {
            if (!parent.isDirectory) continue
            parent.listFiles()?.filter { it.isDirectory }?.forEach { profile ->
                findExistingProfileGmp(profile, platform)?.let { found += it }
            }
        }
        return found.maxWithOrNull(compareBy(VersionComparator) { it.version })
    }

    fun stageFlatGmpDir(
        source: ValidFirefoxGmpDir,
        profileDir: File,
        platform: DesktopPlatform,
    ): String? {
        val gmpRoot = File(profileDir, GMP_DIR_NAME).apply { mkdirs() }
        val targetDir = File(gmpRoot, source.version)
        val stagingDir = File(gmpRoot, "${source.version}.staging")
        return try {
            runCatching { stagingDir.deleteRecursively() }
            source.dir.copyRecursively(stagingDir, overwrite = true)
            markPosixBinary(stagingDir, platform)
            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!stagingDir.renameTo(targetDir)) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
            markPosixBinary(targetDir, platform)
            source.version
        } catch (_: Exception) {
            runCatching { stagingDir.deleteRecursively() }
            null
        }
    }

    fun stageChromiumWidevineAsFirefoxGmp(
        source: DesktopSlimWidevineProvisioner.ValidWidevineDir,
        profileDir: File,
        platform: DesktopPlatform,
        arch: String,
    ): String? {
        val relBin = DesktopSlimWidevineProvisioner.expectedBinaryRelativePath(platform, arch) ?: return null
        val srcBin = File(source.dir, relBin)
        if (!srcBin.isFile || srcBin.length() <= 0L) return null
        val srcManifest = File(source.dir, "manifest.json")
        if (!srcManifest.isFile) return null

        val gmpRoot = File(profileDir, GMP_DIR_NAME).apply { mkdirs() }
        val targetDir = File(gmpRoot, source.version)
        val stagingDir = File(gmpRoot, "${source.version}.staging")
        return try {
            runCatching { stagingDir.deleteRecursively() }
            stagingDir.mkdirs()
            srcManifest.copyTo(File(stagingDir, "manifest.json"), overwrite = true)
            val srcLicense = File(source.dir, "LICENSE")
            if (srcLicense.isFile) srcLicense.copyTo(File(stagingDir, "LICENSE"), overwrite = true)
            val flatBinName = flatBinaryFileName(platform) ?: return null
            srcBin.copyTo(File(stagingDir, flatBinName), overwrite = true)
            val srcSig = File("${srcBin.path}.sig")
            if (srcSig.isFile) srcSig.copyTo(File(stagingDir, "$flatBinName.sig"), overwrite = true)
            markPosixBinary(stagingDir, platform)
            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!stagingDir.renameTo(targetDir)) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
            markPosixBinary(targetDir, platform)
            source.version
        } catch (_: Exception) {
            runCatching { stagingDir.deleteRecursively() }
            null
        }
    }

    fun writeFirefoxUserJs(
        profileDir: File,
        widevineVersion: String?,
        platform: DesktopPlatform,
        arch: String,
    ) {
        profileDir.mkdirs()
        val abi = firefoxAbi(platform, arch)
        val version = widevineVersion?.trim()?.takeIf { it.isNotEmpty() }
        val lines = buildList {
            add("""user_pref("media.eme.enabled", true);""")
            add("""user_pref("media.gmp-widevinecdm.enabled", true);""")
            add("""user_pref("media.gmp-widevinecdm.visible", true);""")
            if (version != null) {
                add("""user_pref("media.gmp-widevinecdm.version", "${escapeJs(version)}");""")
                if (!abi.isNullOrBlank()) {
                    add("""user_pref("media.gmp-widevinecdm.abi", "${escapeJs(abi)}");""")
                }
                add("""user_pref("media.gmp-widevinecdm.autoupdate", false);""")
                add("""user_pref("media.gmp-manager.updateEnabled", false);""")
            } else {
                add("""user_pref("media.gmp-widevinecdm.autoupdate", true);""")
                add("""user_pref("media.gmp-manager.updateEnabled", true);""")
            }
            add("""user_pref("media.autoplay.default", 0);""")
            add("""user_pref("media.autoplay.blocking_policy", 0);""")
            add("""user_pref("permissions.default.image", 2);""")
            add("""user_pref("dom.webdriver.enabled", false);""")
            add("""user_pref("privacy.trackingprotection.enabled", false);""")
            add("""user_pref("browser.shell.checkDefaultBrowser", false);""")
            add("""user_pref("toolkit.telemetry.enabled", false);""")
            add("""user_pref("dom.min_background_timeout_value", 4);""")
            add("""user_pref("browser.tabs.unloadOnLowMemory", false);""")
            add("""user_pref("browser.sessionstore.resume_from_crash", false);""")
            add("""user_pref("browser.startup.homepage_override.mstone", "ignore");""")
            add("""user_pref("datareporting.policy.firstRunURL", "");""")
        }
        runCatching {
            AtomicFileStore.writeTextAtomically(File(profileDir, "user.js"), lines.joinToString("\n") + "\n")
        }
    }

    private fun readValidFlatGmpDir(dir: File, platform: DesktopPlatform): ValidFirefoxGmpDir? {
        val binName = flatBinaryFileName(platform) ?: return null
        val binFile = File(dir, binName)
        if (!binFile.isFile || binFile.length() <= 0L) return null
        val manifestFile = File(dir, "manifest.json")
        if (!manifestFile.isFile) return null
        val raw = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val version = (obj["version"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (version.isEmpty() || !VERSION_REGEX.matches(version)) return null
        return ValidFirefoxGmpDir(version = version, dir = dir)
    }

    private fun systemFirefoxProfileRoots(
        platform: DesktopPlatform,
        env: (String) -> String?,
        userHome: String?,
    ): List<File> = when (platform) {
        DesktopPlatform.WINDOWS -> listOfNotNull(
            env("APPDATA")?.takeIf { it.isNotBlank() }?.let { File(it, """Mozilla\Firefox\Profiles""") },
            env("APPDATA")?.takeIf { it.isNotBlank() }?.let { File(it, """zen\Profiles""") },
            env("APPDATA")?.takeIf { it.isNotBlank() }?.let { File(it, """librewolf\Profiles""") },
        )
        DesktopPlatform.LINUX -> buildList {
            if (!userHome.isNullOrBlank()) {
                add(File(userHome, ".mozilla/firefox"))
                add(File(userHome, ".zen"))
                add(File(userHome, ".librewolf"))
                add(File(userHome, "snap/firefox/common/.mozilla/firefox"))
            }
        }
        DesktopPlatform.MACOS -> buildList {
            if (!userHome.isNullOrBlank()) {
                add(File(userHome, "Library/Application Support/Firefox/Profiles"))
                add(File(userHome, "Library/Application Support/zen/Profiles"))
            }
        }
        DesktopPlatform.UNKNOWN -> emptyList()
    }

    private fun markPosixBinary(dir: File, platform: DesktopPlatform) {
        if (platform == DesktopPlatform.WINDOWS) return
        val binName = flatBinaryFileName(platform) ?: return
        runCatching { File(dir, binName).setExecutable(true, false) }
    }

    private fun escapeJs(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private val VersionComparator = Comparator<String> { a, b ->
        val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val cmp = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
            if (cmp != 0) return@Comparator cmp
        }
        0
    }
}
