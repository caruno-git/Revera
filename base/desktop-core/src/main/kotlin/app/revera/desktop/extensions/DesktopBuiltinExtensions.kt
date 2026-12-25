/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.PublisherSignature
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loads, authenticates, and seeds the 9 publisher-signed built-in lyrics packages bundled on the
 * JVM classpath at `/builtin-extensions/`.
 */
object DesktopBuiltinExtensions {
    val SOURCES: List<String> = listOf(
        "spotify",
        "amll",
        "betterlyrics",
        "lyricsplus",
        "lrcred",
        "kugou",
        "lrclib",
        "netease",
        "genius",
    )

    const val PREFIX: String = "app.revera.builtin.lyrics."
    private const val RESERVED_PREFIX: String = "app.revera.builtin."
    private const val RESOURCE_DIR: String = "/builtin-extensions/"

    class BundledPackage(
        val source: String,
        val id: String,
        val zipBytes: ByteArray,
        val pkg: ExtensionPackage,
    )

    private val lock = Any()
    private val verifiedDigests = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var cachedPublicKey: String = ""
    @Volatile
    private var cachedPackages: List<BundledPackage>? = null

    internal val diskSeedWrites = AtomicInteger(0)

    fun id(source: String): String = PREFIX + source

    fun shortName(extensionId: String): String? =
        if (contains(extensionId)) extensionId.removePrefix(PREFIX) else null

    fun contains(extensionId: String): Boolean =
        extensionId.startsWith(PREFIX) && extensionId.removePrefix(PREFIX) in SOURCES

    fun publicKey(): String {
        val current = cachedPublicKey
        if (current.isNotBlank()) return current
        synchronized(lock) {
            if (cachedPublicKey.isNotBlank()) return cachedPublicKey
            val stream = DesktopBuiltinExtensions::class.java.getResourceAsStream("${RESOURCE_DIR}publisher.key")
                ?: throw ExtensionException("Bundled publisher.key resource is missing")
            val loaded = stream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
            if (loaded.isBlank()) throw ExtensionException("Bundled publisher.key is empty")
            cachedPublicKey = loaded
            return loaded
        }
    }

    /** Verifies publisher authenticity for any reserved `app.revera.builtin.*` package. */
    fun verify(pkg: ExtensionPackage) {
        val manifestId = pkg.manifest.id
        if (!manifestId.startsWith(RESERVED_PREFIX)) return
        if (!contains(manifestId)) {
            throw ExtensionException("Unknown reserved built-in identity: $manifestId")
        }
        val digestKey = "$manifestId:${pkg.sha256}"
        if (verifiedDigests.contains(digestKey)) return
        PublisherSignature.verify(pkg, publicKey())
        verifiedDigests.add(digestKey)
    }

    /** Loads and verifies all 9 signed built-in lyrics packages from classpath resources. */
    suspend fun loadAll(dispatcher: CoroutineDispatcher = Dispatchers.IO): List<BundledPackage> {
        cachedPackages?.let { return it }
        val key = publicKey()
        val loadedById = ConcurrentHashMap<String, BundledPackage>()
        DesktopExtensionStartup.runBounded(SOURCES, dispatcher = dispatcher) { source ->
            val resourcePath = "$RESOURCE_DIR$source.zip"
            val stream = DesktopBuiltinExtensions::class.java.getResourceAsStream(resourcePath)
                ?: throw ExtensionException("Bundled built-in extension missing: $resourcePath")
            val zipBytes = stream.use { it.readBytes() }
            val pkg = ExtensionPackage.read(zipBytes)
            val expectedId = id(source)
            if (pkg.manifest.id != expectedId) {
                throw ExtensionException("Built-in manifest id mismatch: expected $expectedId, got ${pkg.manifest.id}")
            }
            val digestKey = "$expectedId:${pkg.sha256}"
            if (!verifiedDigests.contains(digestKey)) {
                PublisherSignature.verify(pkg, key)
                verifiedDigests.add(digestKey)
            }
            loadedById[expectedId] = BundledPackage(source, expectedId, zipBytes, pkg)
        }
        val ordered = SOURCES.mapNotNull { loadedById[id(it)] }
        synchronized(lock) {
            if (cachedPackages == null) {
                cachedPackages = ordered
            }
            return cachedPackages ?: ordered
        }
    }

    /**
     * Seeds verified built-ins into [extensionsDir] without re-writing unchanged on-disk packages,
     * replacing a newer valid external update, or re-enabling a built-in the user previously disabled.
     */
    suspend fun seedInto(
        extensionsDir: File,
        registry: DesktopExtensionRegistry,
        packageCache: MutableMap<String, ExtensionPackage>,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        nowMs: Long = System.currentTimeMillis(),
    ): DesktopExtensionRegistry {
        val bundled = loadAll(dispatcher)
        var updated = registry
        for (item in bundled) {
            val existing = updated.find(item.id)
            val packageFile = File(File(extensionsDir, item.id), "package.zip")
            if (existing != null && packageFile.isFile) {
                if (existing.sha256 == item.pkg.sha256 &&
                    existing.versionCode == item.pkg.manifest.versionCode &&
                    packageFile.length() == item.zipBytes.size.toLong()
                ) {
                    packageCache[item.id] = item.pkg
                    continue
                }
                val installedPkg = packageCache[item.id] ?: runCatching {
                    ExtensionPackage.read(packageFile.readBytes())
                }.getOrNull()?.also { packageCache[item.id] = it }
                val validInstalled = installedPkg != null &&
                    runCatching { verify(installedPkg) }.isSuccess &&
                    installedPkg.sha256 == existing.sha256
                if (validInstalled && existing.versionCode >= item.pkg.manifest.versionCode) {
                    continue
                }
            }
            DesktopAtomicFiles.writeBytes(packageFile, item.zipBytes)
            diskSeedWrites.incrementAndGet()
            packageCache[item.id] = item.pkg
            val manifest = item.pkg.manifest
            val installed = DesktopInstalledExtension(
                id = item.id,
                name = manifest.name,
                version = manifest.version,
                versionCode = manifest.versionCode,
                author = manifest.author,
                description = manifest.description,
                sha256 = item.pkg.sha256,
                granted = manifest.asks().map { it.key }.toSet(),
                enabled = existing?.enabled ?: true,
                builtin = true,
                actions = manifest.declared().map { it.name },
                hasSettings = manifest.settings.isNotEmpty(),
                disabledReason = if (existing?.enabled == false) existing.disabledReason else null,
                installedAtMs = existing?.installedAtMs ?: nowMs,
                source = "builtin",
                rawGrants = existing?.rawGrants.orEmpty(),
            )
            updated = updated.put(installed)
        }
        return updated
    }
}
