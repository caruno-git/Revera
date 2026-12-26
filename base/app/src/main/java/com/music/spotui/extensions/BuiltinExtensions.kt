package com.music.spotui.extensions

import android.app.Application
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.PublisherSignature
import app.myspoti.extensions.Snapshot
import java.io.File

/** Reserved identities and publisher trust live in the APK, never in an extension's manifest. */
object BuiltinExtensions {
    enum class Kind { LYRICS, PROVIDER }

    data class BuiltinSpec(
        val id: String,
        val asset: String,
        val updateUrl: String,
        val kind: Kind,
        val defaultEnabled: () -> Boolean = { true },
    )

    val sources = listOf("spotify", "amll", "betterlyrics", "lyricsplus", "lrcred", "kugou", "lrclib", "netease", "genius")
    private const val LYRICS_PREFIX = "app.revera.builtin.lyrics."
    const val YTMUSIC_ID = "app.revera.builtin.provider.ytmusic"
    private const val CHANNEL = "https://revera.caruno.wtf/carunodev/Revera/releases/download/builtin-extensions"

    val specs: List<BuiltinSpec> = sources.map { source ->
        BuiltinSpec(
            id = LYRICS_PREFIX + source,
            asset = "$source.zip",
            updateUrl = "$CHANNEL/$source.zip",
            kind = Kind.LYRICS,
            defaultEnabled = { source != "genius" || com.music.spotui.data.preferences.GeniusPref.on },
        )
    } + BuiltinSpec(
        id = YTMUSIC_ID,
        asset = "ytmusic.zip",
        updateUrl = "$CHANNEL/ytmusic.zip",
        kind = Kind.PROVIDER,
        defaultEnabled = { true },
    )

    private val specsById: Map<String, BuiltinSpec> = specs.associateBy { it.id }

    @Volatile private var publicKey = ""
    @Volatile private var appRef: Application? = null
    @Volatile private var bundledLoaded = false
    private val bundledLock = Any()
    private val bundled = linkedMapOf<String, Pair<ByteArray, ExtensionPackage>>()

    fun id(source: String) = LYRICS_PREFIX + source
    fun contains(id: String) = id in specsById
    fun isLyrics(id: String) = specsById[id]?.kind == Kind.LYRICS
    fun isProvider(id: String) = specsById[id]?.kind == Kind.PROVIDER
    fun enabled(source: String): Boolean = Extensions.registry.value.find(id(source))?.enabled == true
    fun ytmEnabled(): Boolean = !Extensions.isReady || (Extensions.registry.value.find(YTMUSIC_ID)?.enabled == true)

    /**
     * Reads only the pinned publisher key on startup so `Application.onCreate` never blocks the
     * first frame unzipping and verifying all bundled archives; the archives load on IO in
     * [installBundled].
     */
    fun initialize(application: Application) {
        appRef = application
        if (publicKey.isBlank()) {
            publicKey = application.assets.open("builtin-extensions/publisher.key").bufferedReader().use { it.readText().trim() }
        }
    }

    private suspend fun ensureBundledLoaded() {
        if (bundledLoaded) return
        val app = appRef ?: return
        val loaded = java.util.concurrent.ConcurrentHashMap<String, Pair<ByteArray, ExtensionPackage>>()
        ExtensionStartup.runBounded(specs) { spec ->
            val zip = app.assets.open("builtin-extensions/${spec.asset}").use { it.readBytes() }
            val pkg = ExtensionPackage.read(zip)
            check(pkg.manifest.id == spec.id) { "expected ${spec.id}, got ${pkg.manifest.id}" }
            PublisherSignature.verify(pkg, publicKey)
            loaded[pkg.manifest.id] = zip to pkg
        }
        synchronized(bundledLock) {
            if (!bundledLoaded) {
                bundled.clear()
                specs.forEach { spec ->
                    loaded[spec.id]?.let { bundled[spec.id] = it }
                }
                bundledLoaded = true
            }
        }
    }

    /** Every reserved package, including the APK baseline, authenticates to the pinned publisher. */
    fun verify(pkg: ExtensionPackage) {
        if (!pkg.manifest.id.startsWith("app.revera.builtin.")) return
        if (!contains(pkg.manifest.id)) throw ExtensionException("unknown reserved built-in identity")
        PublisherSignature.verify(pkg, publicKey)
    }

    /** Seed once; app upgrades never replace a newer external version or re-enable a disabled one. */
    suspend fun installBundled() {
        ensureBundledLoaded()
        val seeded = mutableListOf<InstalledExtension>()
        bundled.forEach { (id, pair) ->
            val (zip, pkg) = pair
            val spec = specsById[id] ?: return@forEach
            val before = Extensions.registry.value.find(id)
            if (before != null) {
                val running = Extensions.pkg(id)
                if (running != null && runCatching { verify(running) }.isSuccess && before.sha256 == running.sha256 && before.versionCode >= pkg.manifest.versionCode) return@forEach
                if (before.versionCode < pkg.manifest.versionCode && running != null && runCatching { verify(running) }.isSuccess) {
                    // A newer bundled baseline follows the same permission gate as an external update.
                    stage(zip, pkg, manual = true)
                    return@forEach
                }
            }
            val folder = File(Extensions.dir, id).apply { mkdirs() }
            Extensions.writeBytesAtomically(File(folder, "package.zip"), zip)
            Extensions.packages[id] = pkg
            seeded += InstalledExtension(
                id, pkg.manifest.name, pkg.manifest.version, pkg.manifest.versionCode, pkg.manifest.author,
                pkg.sha256, pkg.manifest.asks().map { it.key }.toSet(), enabled = before?.enabled ?: spec.defaultEnabled(),
                installedAt = before?.installedAt ?: System.currentTimeMillis(), source = "builtin",
                accepted = Snapshot.of(pkg.manifest, null, pkg.script),
            )
        }
        if (seeded.isNotEmpty()) {
            Extensions.update { r -> seeded.fold(r) { acc, e -> acc.put(e) } }
        }
    }

    suspend fun check(id: String, manual: Boolean): ExtensionUpdates.Result {
        val spec = specsById[id] ?: return ExtensionUpdates.Result.FAILED
        val response = ExtensionUpdates.get(spec.updateUrl, ExtensionPackage.MAX_ZIP)
        if (response.status == 404) return ExtensionUpdates.Result.UP_TO_DATE
        val bytes = response.body ?: throw ExtensionException("built-in update server answered ${response.status}")
        val pkg = ExtensionPackage.read(bytes)
        if (pkg.manifest.id != id) throw ExtensionException("the update belongs to another extension")
        verify(pkg)
        return stage(bytes, pkg, manual)
    }

    private suspend fun stage(bytes: ByteArray, pkg: ExtensionPackage, manual: Boolean): ExtensionUpdates.Result {
        val id = pkg.manifest.id
        val e = Extensions.registry.value.find(id) ?: return ExtensionUpdates.Result.FAILED
        if (pkg.manifest.versionCode <= e.versionCode) return ExtensionUpdates.Result.UP_TO_DATE
        if (!manual && pkg.manifest.versionCode <= e.declinedVersionCode) return ExtensionUpdates.Result.DECLINED
        ExtensionUpdates.blocked(id, pkg.sha256)?.let { return ExtensionUpdates.Result.BLOCKED }
        if (!app.myspoti.extensions.Catalog.Entry(id, pkg.manifest.name, pkg.manifest.version, pkg.manifest.versionCode, pkg.manifest.apiVersion, pkg.manifest.author, url = "", sha256 = "", minAppVersion = pkg.manifest.minAppVersion).compatible(app.myspoti.engine.BuildConfig.VERSION_NAME)) return ExtensionUpdates.Result.INCOMPATIBLE
        val accepted = e.accepted?.toManifest() ?: Extensions.manifest(id)
        val plan = InstallPlan.of(pkg.manifest, e, accepted) as? InstallPlan.Update ?: return ExtensionUpdates.Result.FAILED
        // Publisher authentication does not grant new capabilities: those use the consent card.
        val changes = app.myspoti.extensions.UpdateGate.diff(e.accepted ?: Snapshot.of(accepted ?: pkg.manifest, null), Snapshot.of(pkg.manifest, null, pkg.script))
        if (changes.isNotEmpty()) {
            Extensions.writeBytesAtomically(File(Extensions.dir, "$id/staging.zip"), bytes)
            Extensions.update { r -> r.find(id)?.let { r.put(it.copy(pendingUpdate = PendingUpdate(KeptVersion(pkg.manifest.version, pkg.manifest.versionCode, pkg.sha256), changes, pkg.manifest.changelog))) } ?: r }
            return ExtensionUpdates.Result.NEEDS_OK
        }
        Extensions.install(bytes, pkg, Grants.replacing(pkg.manifest, plan.refused), "builtin")
        return ExtensionUpdates.Result.APPLIED
    }
}
