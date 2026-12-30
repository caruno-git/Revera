/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopPlatform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Pure Google Omaha JSON v3.1 lookup, CRX3/CRX2 safe unpacking, and Widevine CDM directory
 * discovery helpers used by [DesktopSlimWidevineProvisioner].
 */
internal object DesktopSlimWidevineArchive {
    internal const val WIDEVINE_DIR_NAME = "WidevineCdm"
    private const val WIDEVINE_COMPONENT_ID = "oimompecagnajdejgnnjijobebaeigek"
    private const val OMAHA_PROD_VERSION = "135.0.7049.95"
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    internal val VERSION_DIR_REGEX = Regex("""^\d+(\.\d+){1,4}$""")

    internal fun expectedBinaryRelativePath(platform: DesktopPlatform, arch: String): String? {
        val low = arch.lowercase(Locale.ROOT)
        val isArm64 = "aarch64" in low || "arm64" in low
        val isX64 = "amd64" in low || "x86_64" in low || "x64" in low
        return when (platform) {
            DesktopPlatform.WINDOWS -> when {
                isArm64 -> "_platform_specific/win_arm64/widevinecdm.dll"
                isX64 -> "_platform_specific/win_x64/widevinecdm.dll"
                else -> null
            }
            DesktopPlatform.LINUX -> when {
                isArm64 -> "_platform_specific/linux_arm64/libwidevinecdm.so"
                isX64 -> "_platform_specific/linux_x64/libwidevinecdm.so"
                else -> null
            }
            DesktopPlatform.MACOS -> when {
                isArm64 -> "_platform_specific/mac_arm64/libwidevinecdm.dylib"
                isX64 -> "_platform_specific/mac_x64/libwidevinecdm.dylib"
                else -> null
            }
            DesktopPlatform.UNKNOWN -> null
        }
    }

    internal fun buildOmahaQuery(
        platform: DesktopPlatform,
        arch: String,
    ): DesktopSlimWidevineProvisioner.OmahaPlatformQuery? {
        val low = arch.lowercase(Locale.ROOT)
        val isArm64 = "aarch64" in low || "arm64" in low
        val isX64 = "amd64" in low || "x86_64" in low || "x64" in low
        val normArch = when {
            isArm64 -> "arm64"
            isX64 -> "x64"
            else -> return null
        }
        val nacl = if (isArm64) "arm64" else "x86-64"
        return when (platform) {
            DesktopPlatform.WINDOWS -> DesktopSlimWidevineProvisioner.OmahaPlatformQuery("win", "Windows", "10.0.22631", normArch, nacl)
            DesktopPlatform.LINUX -> DesktopSlimWidevineProvisioner.OmahaPlatformQuery("linux", "Linux", "6.8.0", normArch, nacl)
            DesktopPlatform.MACOS -> DesktopSlimWidevineProvisioner.OmahaPlatformQuery("mac", "Mac OS X", "14.0", normArch, nacl)
            DesktopPlatform.UNKNOWN -> null
        }
    }

    internal fun buildOmahaRequestJson(query: DesktopSlimWidevineProvisioner.OmahaPlatformQuery): String =
        buildJsonObject {
            put(
                "request",
                buildJsonObject {
                    put("@os", query.osShort)
                    put("@updater", "chrome")
                    put("acceptformat", "crx3,puff")
                    put("arch", query.arch)
                    put("dedup", "cr")
                    put("ismachine", false)
                    put("nacl_arch", query.naclArch)
                    put(
                        "os",
                        buildJsonObject {
                            put("arch", query.arch)
                            put("platform", query.osPlatform)
                            put("version", query.osVersion)
                        },
                    )
                    put("prodversion", OMAHA_PROD_VERSION)
                    put("protocol", "3.1")
                    put("updaterversion", OMAHA_PROD_VERSION)
                    put(
                        "app",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("appid", WIDEVINE_COMPONENT_ID)
                                    put("brand", "GGLS")
                                    put("enabled", true)
                                    put("packages", buildJsonObject { put("package", JsonArray(emptyList())) })
                                    put("updatecheck", buildJsonObject {})
                                    put("version", "0.0.0.0")
                                },
                            ),
                        ),
                    )
                },
            )
        }.let { json.encodeToString(JsonObject.serializer(), it) }

    internal fun parseOmahaResponse(rawBody: String): DesktopSlimWidevineProvisioner.OmahaResolvedPackage? {
        val cleaned = rawBody.trimStart().let { text ->
            if (text.startsWith(")]}'")) text.substringAfter('\n', "") else text
        }.trim()
        if (cleaned.isEmpty()) return null
        val root = runCatching { json.parseToJsonElement(cleaned) as? JsonObject }.getOrNull() ?: return null
        val response = root["response"] as? JsonObject ?: return null
        val apps = response["app"] as? JsonArray ?: return null
        val app = apps.firstOrNull() as? JsonObject ?: return null
        val uc = app["updatecheck"] as? JsonObject ?: return null
        val status = (uc["status"] as? JsonPrimitive)?.contentOrNull
        if (!status.equals("ok", ignoreCase = true)) return null
        val manifest = uc["manifest"] as? JsonObject ?: return null
        val version = (manifest["version"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (version.isEmpty() || !VERSION_DIR_REGEX.matches(version)) return null
        val pkgs = (manifest["packages"] as? JsonObject)?.get("package") as? JsonArray ?: return null
        val pkgName = (pkgs.firstOrNull() as? JsonObject)?.get("name")?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?.trim().orEmpty()
        if (pkgName.isEmpty()) return null
        val urlObjs = (uc["urls"] as? JsonObject)?.get("url") as? JsonArray ?: return null
        val bases = urlObjs.mapNotNull { entry ->
            ((entry as? JsonObject)?.get("codebase") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
        val chosenBase = bases.firstOrNull { it.startsWith("https://", ignoreCase = true) }
            ?: bases.firstOrNull()
            ?: return null
        val fullUrl = chosenBase.trimEnd('/') + "/" + pkgName.trimStart('/')
        return DesktopSlimWidevineProvisioner.OmahaResolvedPackage(version = version, url = fullUrl)
    }

    internal fun locateZipOffsetInCrx(bytes: ByteArray): Int {
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            bytes[2] == 3.toByte() && bytes[3] == 4.toByte()
        ) {
            return 0
        }
        if (bytes.size < 12 || bytes[0] != 'C'.code.toByte() || bytes[1] != 'r'.code.toByte() ||
            bytes[2] != '2'.code.toByte() || bytes[3] != '4'.code.toByte()
        ) {
            throw IOException("Unrecognized Widevine archive header")
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.getInt(4)
        return when (version) {
            3 -> {
                val headerLen = bb.getInt(8)
                val offset = 12 + headerLen
                if (headerLen < 0 || offset >= bytes.size) throw IOException("Invalid CRX3 header length")
                offset
            }
            2 -> {
                if (bytes.size < 16) throw IOException("Truncated CRX2 header")
                val pubLen = bb.getInt(8)
                val sigLen = bb.getInt(12)
                val offset = 16 + pubLen + sigLen
                if (pubLen < 0 || sigLen < 0 || offset >= bytes.size) throw IOException("Invalid CRX2 header length")
                offset
            }
            else -> throw IOException("Unsupported CRX version: $version")
        }
    }

    internal fun extractCrxOrZipSafely(archiveFile: File, destDir: File) {
        val allBytes = archiveFile.readBytes()
        val zipOffset = locateZipOffsetInCrx(allBytes)
        destDir.mkdirs()
        val destRoot = destDir.canonicalFile.toPath()
        ZipInputStream(ByteArrayInputStream(allBytes, zipOffset, allBytes.size - zipOffset)).use { zis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                val outFile = File(destDir, entry.name).canonicalFile
                if (!outFile.toPath().startsWith(destRoot)) {
                    throw IOException("Refusing unsafe archive entry: ${entry.name}")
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

    internal fun findBestVersionedWidevine(
        parentDir: File,
        platform: DesktopPlatform,
        arch: String,
    ): DesktopSlimWidevineProvisioner.ValidWidevineDir? {
        if (!parentDir.isDirectory) return null
        val direct = readValidWidevineDir(parentDir, platform, arch)
        val children = parentDir.listFiles()
            ?.filter { it.isDirectory && VERSION_DIR_REGEX.matches(it.name) }
            ?.mapNotNull { readValidWidevineDir(it, platform, arch) }
            .orEmpty()
        return (children + listOfNotNull(direct)).maxWithOrNull(compareBy(VersionComparator) { it.version })
    }

    internal fun findBestSystemWidevine(
        platform: DesktopPlatform,
        arch: String,
        env: (String) -> String? = System::getenv,
        userHome: String? = System.getProperty("user.home"),
    ): DesktopSlimWidevineProvisioner.ValidWidevineDir? {
        val candidates = ArrayList<DesktopSlimWidevineProvisioner.ValidWidevineDir>()
        for (root in systemWidevineSearchRoots(platform, env, userHome)) {
            if (!root.isDirectory) continue
            findBestVersionedWidevine(root, platform, arch)?.let { candidates += it }
            root.listFiles()?.filter { it.isDirectory && VERSION_DIR_REGEX.matches(it.name) }?.forEach { verDir ->
                readValidWidevineDir(File(verDir, WIDEVINE_DIR_NAME), platform, arch)?.let { candidates += it }
            }
        }
        return candidates.maxWithOrNull(compareBy(VersionComparator) { it.version })
    }

    internal fun readValidWidevineDir(
        dir: File,
        platform: DesktopPlatform,
        arch: String,
    ): DesktopSlimWidevineProvisioner.ValidWidevineDir? {
        if (!dir.isDirectory) return null
        val relBin = expectedBinaryRelativePath(platform, arch) ?: return null
        val binFile = File(dir, relBin)
        if (!binFile.isFile || binFile.length() <= 0L) return null
        val manifestFile = File(dir, "manifest.json")
        if (!manifestFile.isFile) return null
        val manifestText = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val obj = runCatching { json.parseToJsonElement(manifestText) as? JsonObject }.getOrNull() ?: return null
        val version = (obj["version"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (version.isEmpty() || !VERSION_DIR_REGEX.matches(version)) return null
        return DesktopSlimWidevineProvisioner.ValidWidevineDir(version = version, dir = dir)
    }

    internal fun markPosixBinaries(root: File, platform: DesktopPlatform) {
        if (platform == DesktopPlatform.WINDOWS) return
        root.walkTopDown().maxDepth(4).forEach { file ->
            if (!file.isFile) return@forEach
            val n = file.name.lowercase(Locale.ROOT)
            if (n.endsWith(".so") || n.endsWith(".dylib")) {
                runCatching { file.setExecutable(true, false) }
            }
        }
    }

    private fun systemWidevineSearchRoots(
        platform: DesktopPlatform,
        env: (String) -> String?,
        userHome: String?,
    ): List<File> = when (platform) {
        DesktopPlatform.WINDOWS -> {
            val progRoots = listOfNotNull(
                env("PROGRAMFILES(X86)")?.takeIf { it.isNotBlank() },
                env("PROGRAMFILES")?.takeIf { it.isNotBlank() },
                env("LOCALAPPDATA")?.takeIf { it.isNotBlank() },
            ).distinct()
            val localAppData = env("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            buildList {
                for (r in progRoots) {
                    add(File(r, """Microsoft\EdgeWebView\Application"""))
                    add(File(r, """Microsoft\Edge\Application"""))
                    add(File(r, """Google\Chrome\Application"""))
                }
                if (localAppData != null) {
                    add(File(localAppData, """Spotify\WidevineCdm"""))
                    add(File(localAppData, """BraveSoftware\Brave-Origin\User Data\WidevineCdm"""))
                    add(File(localAppData, """BraveSoftware\Brave-Browser\User Data\WidevineCdm"""))
                    add(File(localAppData, """Google\Chrome\User Data\WidevineCdm"""))
                    add(File(localAppData, """Microsoft\Edge\User Data\WidevineCdm"""))
                }
            }
        }
        DesktopPlatform.LINUX -> buildList {
            if (!userHome.isNullOrBlank()) {
                add(File(userHome, ".config/BraveSoftware/Brave-Browser/WidevineCdm"))
                add(File(userHome, ".config/BraveSoftware/Brave-Origin/WidevineCdm"))
                add(File(userHome, ".config/google-chrome/WidevineCdm"))
                add(File(userHome, ".config/microsoft-edge/WidevineCdm"))
            }
            add(File("/opt/google/chrome/WidevineCdm"))
            add(File("/opt/microsoft/msedge/WidevineCdm"))
            add(File("/opt/brave.com/brave/WidevineCdm"))
            add(File("/usr/lib/chromium/WidevineCdm"))
        }
        DesktopPlatform.MACOS -> buildList {
            if (!userHome.isNullOrBlank()) {
                add(File(userHome, "Library/Application Support/Spotify/WidevineCdm"))
                add(File(userHome, "Library/Application Support/BraveSoftware/Brave-Browser/WidevineCdm"))
                add(File(userHome, "Library/Application Support/BraveSoftware/Brave-Origin/WidevineCdm"))
                add(File(userHome, "Library/Application Support/Google/Chrome/WidevineCdm"))
                add(File(userHome, "Library/Application Support/Microsoft Edge/WidevineCdm"))
            }
        }
        DesktopPlatform.UNKNOWN -> emptyList()
    }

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
