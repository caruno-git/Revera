/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Discovers or lazily provisions Revera's self-contained headless Chromium runtime (with AAC +
 * Widevine support) into `<dataDir>/runtime/spotify-tv-engine/` when the host machine has no
 * compatible system runtime (e.g., Linux without Chrome/Brave/Chromium or debloated Windows
 * without Microsoft Edge).
 */
internal class DesktopSlimRuntimeProvisioner(
    private val httpClient: OkHttpClient,
    private val runtimeRoot: File,
    private val logger: DesktopLogger,
    private val releaseApiUrl: String = BRAVE_LATEST_RELEASE_API,
    private val osName: String = System.getProperty("os.name").orEmpty(),
    private val osArch: String = System.getProperty("os.arch").orEmpty(),
) {
    private val lock = Mutex()

    fun findInstalled(): DesktopBrowserInfo? = findExecutableIn(engineDir())?.let { exe ->
        DesktopBrowserInfo(
            kind = DesktopBrowserKind.EMBEDDED,
            name = DesktopBrowserKind.EMBEDDED.displayName,
            executablePath = exe.canonicalPath,
        )
    }

    suspend fun ensureInstalled(onProgress: (Int) -> Unit = {}): DesktopBrowserInfo? = lock.withLock {
        findInstalled()?.let { return@withLock it }
        val assetSuffix = selectAssetSuffix(
            platform = DesktopSlimBrowserDiscovery.detectPlatform(osName),
            arch = osArch,
        ) ?: return@withLock null

        withContext(Dispatchers.IO) {
            try {
                onProgress(0)
                val downloadUrl = resolveReleaseAssetUrl(assetSuffix)
                    ?: throw IOException("No portable Spotify TV runtime available for $osName ($osArch)")
                runtimeRoot.mkdirs()
                val archive = File(runtimeRoot, "spotify-tv-engine.zip.part")
                val staging = File(runtimeRoot, "spotify-tv-engine.staging")
                val target = engineDir()
                runCatching { archive.delete() }
                runCatching { staging.deleteRecursively() }

                downloadArchive(downloadUrl, archive) { pct -> onProgress(pct.coerceIn(0, 90)) }
                onProgress(92)
                extractZipSafely(archive, staging)
                runCatching { archive.delete() }
                markPosixExecutables(staging)

                val exe = findExecutableIn(staging)
                    ?: throw IOException("Downloaded runtime archive did not contain a launchable executable")
                if (target.exists()) target.deleteRecursively()
                if (!staging.renameTo(target)) {
                    staging.copyRecursively(target, overwrite = true)
                    staging.deleteRecursively()
                }
                val finalExe = findExecutableIn(target) ?: exe
                markPosixExecutables(target)
                onProgress(100)
                logger.info(TAG, "Provisioned self-contained Spotify TV engine at ${finalExe.absolutePath}")
                DesktopBrowserInfo(
                    kind = DesktopBrowserKind.EMBEDDED,
                    name = DesktopBrowserKind.EMBEDDED.displayName,
                    executablePath = finalExe.canonicalPath,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Failed to provision self-contained Spotify TV engine: ${e.message}", e)
                null
            }
        }
    }

    private fun engineDir(): File = File(runtimeRoot, ENGINE_DIR_NAME)

    private fun resolveReleaseAssetUrl(suffix: String): String? {
        val req = Request.Builder()
            .url(releaseApiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Revera-Desktop")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Runtime release lookup failed (HTTP ${resp.code})")
            }
            val body = resp.body.string()
            val root = json.parseToJsonElement(body) as? JsonObject ?: return null
            val assets = root["assets"] as? JsonArray ?: return null
            val matching = assets.mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val url = (obj["browser_download_url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                if (!name.endsWith(suffix, ignoreCase = true)) return@mapNotNull null
                if (name.contains("origin", ignoreCase = true)) return@mapNotNull null
                name to url
            }
            return matching.firstOrNull { (name, _) ->
                name.startsWith("brave-browser-", ignoreCase = true) || name.startsWith("brave-v", ignoreCase = true)
            }?.second ?: matching.firstOrNull()?.second
        }
    }

    private fun downloadArchive(url: String, dest: File, onPercent: (Int) -> Unit) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Revera-Desktop")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Runtime download failed (HTTP ${resp.code})")
            }
            val total = resp.body.contentLength().takeIf { it > 0L } ?: -1L
            var downloaded = 0L
            var lastReported = -1
            val buf = ByteArray(64 * 1024)
            resp.body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val pct = ((downloaded * 90L) / total).toInt().coerceIn(0, 90)
                            if (pct != lastReported) {
                                lastReported = pct
                                onPercent(pct)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun extractZipSafely(zipFile: File, destDir: File) {
        destDir.mkdirs()
        val destRoot = destDir.canonicalFile.toPath()
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                val outFile = File(destDir, entry.name).canonicalFile
                if (!outFile.toPath().startsWith(destRoot)) {
                    throw IOException("Refusing unsafe zip entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        while (true) {
                            val read = zis.read(buf)
                            if (read < 0) break
                            fos.write(buf, 0, read)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    private fun markPosixExecutables(root: File) {
        if (DesktopSlimBrowserDiscovery.detectPlatform(osName) == DesktopPlatform.WINDOWS) return
        root.walkTopDown().maxDepth(4).forEach { file ->
            if (!file.isFile) return@forEach
            val n = file.name.lowercase(Locale.ROOT)
            if (n in POSIX_EXEC_NAMES || n.endsWith(".so") || ".so." in n) {
                runCatching { file.setExecutable(true, false) }
            }
        }
    }

    companion object {
        private const val TAG = "SpotifyTvRuntime"
        private const val ENGINE_DIR_NAME = "spotify-tv-engine"
        private const val BRAVE_LATEST_RELEASE_API = "https://api.github.com/repos/brave/brave-browser/releases/latest"
        private val json = Json { ignoreUnknownKeys = true }

        private val WINDOWS_EXEC_NAMES = listOf("brave.exe", "msedge.exe", "chrome.exe")
        private val POSIX_EXEC_NAMES = setOf(
            "brave",
            "brave-browser",
            "chrome",
            "chromium",
            "chrome_crashpad_handler",
            "chrome-sandbox",
            "brave browser",
        )

        internal fun selectAssetSuffix(platform: DesktopPlatform, arch: String): String? {
            val lowArch = arch.lowercase(Locale.ROOT)
            val isArm64 = "aarch64" in lowArch || "arm64" in lowArch
            val isX64 = "amd64" in lowArch || "x86_64" in lowArch || "x64" in lowArch
            return when (platform) {
                DesktopPlatform.WINDOWS -> when {
                    isX64 -> "win32-x64.zip"
                    isArm64 -> "win32-arm64.zip"
                    else -> null
                }
                DesktopPlatform.LINUX -> when {
                    isX64 -> "linux-amd64.zip"
                    isArm64 -> "linux-arm64.zip"
                    else -> null
                }
                DesktopPlatform.MACOS -> when {
                    isArm64 -> "darwin-arm64.zip"
                    isX64 -> "darwin-x64.zip"
                    else -> null
                }
                DesktopPlatform.UNKNOWN -> null
            }
        }

        internal fun findExecutableIn(root: File): File? {
            if (!root.isDirectory) return null
            val platform = DesktopSlimBrowserDiscovery.detectPlatform()
            val targets = when (platform) {
                DesktopPlatform.WINDOWS -> WINDOWS_EXEC_NAMES
                DesktopPlatform.MACOS -> listOf("Brave Browser", "Chromium", "Google Chrome")
                else -> listOf("brave", "chrome", "chromium")
            }
            for (target in targets) {
                val direct = File(root, target)
                if (direct.isFile) return direct
            }
            return root.walkTopDown()
                .maxDepth(4)
                .firstOrNull { f ->
                    f.isFile && targets.any { t -> f.name.equals(t, ignoreCase = platform == DesktopPlatform.WINDOWS) }
                }
        }
    }
}
