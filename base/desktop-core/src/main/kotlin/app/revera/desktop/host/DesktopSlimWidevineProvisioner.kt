/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Ensures Widevine CDM is installed and enabled inside the isolated Spotify TV browser profile.
 *
 * Google Chrome and Microsoft Edge bundle `WidevineCdm` alongside their binaries, whereas Brave
 * (including Brave Origin and the Built-in Engine), unbundled Chromium, and Mozilla Firefox
 * require explicit profile opt-in plus staged CDM binaries (`WidevineCdm/<version>/` on Chromium
 * or flattened `gmp-widevinecdm/<version>/` + `user.js` on Firefox).
 */
internal class DesktopSlimWidevineProvisioner(
    private val httpClient: OkHttpClient,
    private val runtimeRoot: File,
    private val logger: DesktopLogger,
    private val omahaApiUrl: String = OMAHA_UPDATE_URL,
    private val osName: String = System.getProperty("os.name").orEmpty(),
    private val osArch: String = System.getProperty("os.arch").orEmpty(),
    private val env: (String) -> String? = System::getenv,
    private val userHome: String? = System.getProperty("user.home"),
) {
    private val downloadLock = Mutex()

    suspend fun ensureWidevineInProfile(
        profileDir: File,
        browser: DesktopBrowserInfo,
    ): Boolean = withContext(Dispatchers.IO) {
        val platform = DesktopSlimBrowserDiscovery.detectPlatform(osName)
        if (browser.kind == DesktopBrowserKind.FIREFOX) {
            return@withContext ensureFirefoxWidevineInProfile(profileDir, platform)
        }
        if (isBraveBased(browser)) {
            configureBraveProfilePrefs(profileDir)
        }
        if (!needsComponentWidevine(browser, platform, osArch)) {
            return@withContext true
        }
        val profileWvRoot = File(profileDir, DesktopSlimWidevineArchive.WIDEVINE_DIR_NAME)
        DesktopSlimWidevineArchive.findBestVersionedWidevine(profileWvRoot, platform, osArch)?.let { existing ->
            writeLinuxHintIfNeeded(profileWvRoot, existing.dir, platform)
            return@withContext true
        }
        val source = resolveOrDownloadWidevine(platform, osArch) ?: return@withContext false
        stageIntoProfile(source, profileWvRoot, platform)
    }

    private suspend fun ensureFirefoxWidevineInProfile(
        profileDir: File,
        platform: DesktopPlatform,
    ): Boolean {
        DesktopSlimFirefoxSupport.findExistingProfileGmp(profileDir, platform)?.let { existing ->
            DesktopSlimFirefoxSupport.writeFirefoxUserJs(profileDir, existing.version, platform, osArch)
            return true
        }
        DesktopSlimFirefoxSupport.findSystemFirefoxGmp(platform, env, userHome)?.let { localGmp ->
            val staged = DesktopSlimFirefoxSupport.stageFlatGmpDir(localGmp, profileDir, platform)
            if (staged != null) {
                DesktopSlimFirefoxSupport.writeFirefoxUserJs(profileDir, staged, platform, osArch)
                logger.info(TAG, "Reused local Firefox Widevine GMP v$staged from ${localGmp.dir.absolutePath}")
                return true
            }
        }
        val source = resolveOrDownloadWidevine(platform, osArch)
        if (source != null) {
            val staged = DesktopSlimFirefoxSupport.stageChromiumWidevineAsFirefoxGmp(source, profileDir, platform, osArch)
            if (staged != null) {
                DesktopSlimFirefoxSupport.writeFirefoxUserJs(profileDir, staged, platform, osArch)
                logger.info(TAG, "Staged Firefox Widevine GMP v$staged into ${File(profileDir, "gmp-widevinecdm/$staged").absolutePath}")
                return true
            }
        }
        DesktopSlimFirefoxSupport.writeFirefoxUserJs(profileDir, widevineVersion = null, platform = platform, arch = osArch)
        return false
    }

    private suspend fun resolveOrDownloadWidevine(
        platform: DesktopPlatform,
        arch: String,
    ): ValidWidevineDir? {
        val cacheRoot = File(runtimeRoot, CACHE_DIR_NAME)
        DesktopSlimWidevineArchive.findBestVersionedWidevine(cacheRoot, platform, arch)?.let { return it }
        DesktopSlimWidevineArchive.findBestSystemWidevine(platform, arch, env, userHome)?.let { local ->
            logger.info(TAG, "Reusing local Widevine CDM v${local.version} from ${local.dir.absolutePath}")
            return local
        }
        return downloadLock.withLock {
            DesktopSlimWidevineArchive.findBestVersionedWidevine(cacheRoot, platform, arch)?.let { return@withLock it }
            downloadFromOmaha(cacheRoot, platform, arch)
        }
    }

    private fun stageIntoProfile(
        source: ValidWidevineDir,
        profileWvRoot: File,
        platform: DesktopPlatform,
    ): Boolean {
        val targetDir = File(profileWvRoot, source.version)
        val stagingDir = File(profileWvRoot, "${source.version}.staging")
        return try {
            profileWvRoot.mkdirs()
            runCatching { stagingDir.deleteRecursively() }
            source.dir.copyRecursively(stagingDir, overwrite = true)
            DesktopSlimWidevineArchive.markPosixBinaries(stagingDir, platform)
            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!stagingDir.renameTo(targetDir)) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
            DesktopSlimWidevineArchive.markPosixBinaries(targetDir, platform)
            writeLinuxHintIfNeeded(profileWvRoot, targetDir, platform)
            logger.info(TAG, "Staged Widevine CDM v${source.version} into ${targetDir.absolutePath}")
            true
        } catch (e: Exception) {
            runCatching { stagingDir.deleteRecursively() }
            logger.warn(TAG, "Failed to stage Widevine CDM v${source.version}: ${e.message}", e)
            false
        }
    }

    private fun downloadFromOmaha(
        cacheRoot: File,
        platform: DesktopPlatform,
        arch: String,
    ): ValidWidevineDir? {
        val query = DesktopSlimWidevineArchive.buildOmahaQuery(platform, arch) ?: return null
        return try {
            val resolved = resolveOmahaDownload(query)
                ?: throw IOException("Google Omaha returned no Widevine CDM update for ${query.osShort}/${query.arch}")
            cacheRoot.mkdirs()
            val crxFile = File(cacheRoot, "widevine-cdm.crx3.part")
            val stagingDir = File(cacheRoot, "${resolved.version}.staging")
            runCatching { crxFile.delete() }
            runCatching { stagingDir.deleteRecursively() }

            downloadFile(resolved.url, crxFile)
            DesktopSlimWidevineArchive.extractCrxOrZipSafely(crxFile, stagingDir)
            runCatching { crxFile.delete() }
            DesktopSlimWidevineArchive.markPosixBinaries(stagingDir, platform)

            val manifestVer = DesktopSlimWidevineArchive.readValidWidevineDir(stagingDir, platform, arch)?.version
                ?: throw IOException("Downloaded Widevine CDM package failed integrity check")
            val finalDir = File(cacheRoot, manifestVer)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
            DesktopSlimWidevineArchive.markPosixBinaries(finalDir, platform)
            logger.info(TAG, "Downloaded Widevine CDM v$manifestVer into ${finalDir.absolutePath}")
            ValidWidevineDir(version = manifestVer, dir = finalDir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Failed to download Widevine CDM component: ${e.message}", e)
            null
        }
    }

    private fun resolveOmahaDownload(query: OmahaPlatformQuery): OmahaResolvedPackage? {
        val payload = DesktopSlimWidevineArchive.buildOmahaRequestJson(query)
        val req = Request.Builder()
            .url(omahaApiUrl)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("User-Agent", OMAHA_USER_AGENT)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Widevine component lookup failed (HTTP ${resp.code})")
            }
            return DesktopSlimWidevineArchive.parseOmahaResponse(resp.body.string())
        }
    }

    private fun downloadFile(url: String, dest: File) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", OMAHA_USER_AGENT)
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Widevine CDM download failed (HTTP ${resp.code})")
            }
            val buf = ByteArray(64 * 1024)
            resp.body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                    }
                }
            }
        }
    }

    internal data class ValidWidevineDir(val version: String, val dir: File)

    internal data class OmahaPlatformQuery(
        val osShort: String,
        val osPlatform: String,
        val osVersion: String,
        val arch: String,
        val naclArch: String,
    )

    internal data class OmahaResolvedPackage(val version: String, val url: String)

    companion object {
        private const val TAG = "SpotifyTvWidevine"
        private const val CACHE_DIR_NAME = "widevine-cdm"
        private const val LINUX_HINT_FILE = "latest-component-updated-widevine-cdm"
        private const val OMAHA_UPDATE_URL = "https://update.googleapis.com/service/update2/json"
        private const val OMAHA_USER_AGENT = "Chrome/135.0.7049.95"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

        internal fun isBraveBased(browser: DesktopBrowserInfo): Boolean =
            browser.kind == DesktopBrowserKind.BRAVE ||
                browser.kind == DesktopBrowserKind.EMBEDDED ||
                browser.executablePath.contains("brave", ignoreCase = true)

        internal fun needsComponentWidevine(
            browser: DesktopBrowserInfo,
            platform: DesktopPlatform = DesktopSlimBrowserDiscovery.detectPlatform(),
            arch: String = System.getProperty("os.arch").orEmpty(),
        ): Boolean = !hasBundledWidevineNextToExecutable(File(browser.executablePath), platform, arch)

        internal fun hasBundledWidevineNextToExecutable(
            executable: File,
            platform: DesktopPlatform,
            arch: String,
        ): Boolean {
            val parent = executable.absoluteFile.parentFile ?: return false
            if (!parent.isDirectory) return false
            val wvName = DesktopSlimWidevineArchive.WIDEVINE_DIR_NAME
            if (DesktopSlimWidevineArchive.readValidWidevineDir(File(parent, wvName), platform, arch) != null) {
                return true
            }
            val versionSubdirs = parent.listFiles()
                ?.filter { it.isDirectory && DesktopSlimWidevineArchive.VERSION_DIR_REGEX.matches(it.name) }
                .orEmpty()
            for (verDir in versionSubdirs) {
                if (DesktopSlimWidevineArchive.readValidWidevineDir(File(verDir, wvName), platform, arch) != null) {
                    return true
                }
            }
            if (platform == DesktopPlatform.MACOS) {
                val frameworks = parent.parentFile?.let { File(it, "Frameworks") }
                if (frameworks != null && frameworks.isDirectory) {
                    return frameworks.walkTopDown().maxDepth(6).any { f ->
                        f.isDirectory && f.name == wvName &&
                            DesktopSlimWidevineArchive.readValidWidevineDir(f, platform, arch) != null
                    }
                }
            }
            return false
        }

        internal fun configureBraveProfilePrefs(profileDir: File) {
            profileDir.mkdirs()
            mergeJsonFile(File(profileDir, "Local State")) { root ->
                mergeNestedObject(root, "brave") {
                    put("widevine_opted_in", JsonPrimitive(true))
                }
            }
            val defaultDir = File(profileDir, "Default").apply { mkdirs() }
            mergeJsonFile(File(defaultDir, "Preferences")) { root ->
                mergeNestedObject(root, "brave") {
                    put("ask_widevine_install", JsonPrimitive(false))
                }
            }
        }

        internal fun writeLinuxHintIfNeeded(profileWvRoot: File, versionDir: File, platform: DesktopPlatform) {
            if (platform != DesktopPlatform.LINUX) return
            val canonicalPath = runCatching { versionDir.canonicalPath }.getOrElse { versionDir.absolutePath }
            val hintObj = buildJsonObject { put("Path", canonicalPath) }
            val hintFile = File(profileWvRoot, LINUX_HINT_FILE)
            runCatching { AtomicFileStore.writeTextAtomically(hintFile, json.encodeToString(JsonObject.serializer(), hintObj)) }
        }

        internal fun expectedBinaryRelativePath(platform: DesktopPlatform, arch: String): String? =
            DesktopSlimWidevineArchive.expectedBinaryRelativePath(platform, arch)

        internal fun parseOmahaResponse(rawBody: String): OmahaResolvedPackage? =
            DesktopSlimWidevineArchive.parseOmahaResponse(rawBody)

        internal fun extractCrxOrZipSafely(archiveFile: File, destDir: File) =
            DesktopSlimWidevineArchive.extractCrxOrZipSafely(archiveFile, destDir)

        private fun mergeJsonFile(file: File, transform: (JsonObject) -> JsonObject) {
            val existing = runCatching { AtomicFileStore.readTextOrNull(file) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() }
                ?: JsonObject(emptyMap())
            val updated = transform(existing)
            runCatching {
                AtomicFileStore.writeTextAtomically(file, json.encodeToString(JsonObject.serializer(), updated))
            }
        }

        private fun mergeNestedObject(
            root: JsonObject,
            key: String,
            mutate: MutableMap<String, JsonElement>.() -> Unit,
        ): JsonObject {
            val out = LinkedHashMap<String, JsonElement>(root)
            val existingChild = (root[key] as? JsonObject)?.let { LinkedHashMap(it) } ?: LinkedHashMap()
            existingChild.mutate()
            out[key] = JsonObject(existingChild)
            return JsonObject(out)
        }
    }
}
