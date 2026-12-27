package com.music.spotui.extensions

import app.myspoti.extensions.Catalog
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.GitHubRepo
import app.myspoti.extensions.HookBudgets
import app.myspoti.extensions.Manifest
import app.myspoti.extensions.RawGrant
import app.myspoti.extensions.Setting
import app.myspoti.extensions.SettingSection
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.android.AccountList
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.AppLanguage
import com.music.spotui.data.DataSaver
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.preferences.ProfilePrefs
import com.music.spotui.data.preferences.SpotifyAudioSourcePref
import com.music.spotui.data.writeBytesSafely
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Storage, per-profile settings, logs, package cache, ISRC cache, registry persistence,
 * and repository downloads backing [Extensions].
 */
internal object ExtensionsStore {
    private const val SETTING_MS = HookBudgets.SETTING
    private const val SETTING_PAUSE_MS = 800L
    private const val MAX_INDEX = 1024 * 1024
    private const val ISRC_WAIT_MS = 10_000L
    private const val ISRC_COLD_WAIT_MS = 2_500L

    private val lock = Any()
    private val stores = ConcurrentHashMap<String, FileStore>()
    private val settings = ConcurrentHashMap<String, FileStore>()
    private val logs = ConcurrentHashMap<String, ExtensionLog>()
    private val settingJobs = ConcurrentHashMap<String, Job>()
    private val isrcs = ConcurrentHashMap<String, String>()

    // ── Registry & grants ──

    fun update(change: (Registry) -> Registry) {
        synchronized(lock) {
            val r = change(Extensions._registry.value)
            Extensions._registry.value = r
            runCatching { Registry.write(File(Extensions.dir, "registry.json"), r) }
                .onFailure { AppLog.d("ext: registry not saved: ${it.message}") }
            ExtensionsSourceOrder.keepSessionSource(r)
        }
        // Turned on or off, the order of the sources, the active one: who gives what may have changed.
        ExtensionsSourceOrder.refreshProvided()
    }

    fun addRawGrant(id: String, g: RawGrant) {
        update { r ->
            r.find(id)?.let { e ->
                if (g in e.rawGrants) r else r.put(e.copy(rawGrants = e.rawGrants + g))
            } ?: r
        }
        log(id, "always allowed: $g")
    }

    fun revokeRawGrant(id: String, g: RawGrant) {
        update { r ->
            r.find(id)?.let { e -> r.put(e.copy(rawGrants = e.rawGrants - g)) } ?: r
        }
        log(id, "no longer allowed: $g")
    }

    // ── Packages, manifests & locale ──

    fun manifest(id: String): Manifest? = pkg(id)?.manifest

    fun pkg(id: String): ExtensionPackage? = (Extensions.packages[id] ?: runCatching {
        ExtensionPackage.read(File(Extensions.dir, "$id/package.zip").readBytes())
    }.getOrNull()?.let { Extensions.packages.putIfAbsent(id, it) ?: it }) // an install's newer package is never replaced by an older read
        ?.let { p ->
            val tag = language()
            if (p.manifest.shownIn == tag) p else p.localized(tag).also { Extensions.packages.replace(id, p, it) }
        }

    fun language(): String = if (!Extensions.hasContext) Locale.getDefault().toLanguageTag()
    else AppLanguage.current(Extensions.ctx).ifEmpty {
        Extensions.ctx.resources.configuration.locales[0].toLanguageTag()
    }

    // ── Settings, storage & logs ──

    fun settingValues(id: String): Map<String, String> = settingsOf(id).all()

    fun setSetting(id: String, key: String, json: String?) {
        val s = settingsOf(id)
        if (json == null) s.remove(key) else s.set(key, json)
        val base = Setting.baseKey(key)
        // Typing changes a text field at each key: the extension hears of it once the user pauses.
        settingJobs.remove("$id\u0000$base")?.cancel()
        settingJobs["$id\u0000$base"] = Extensions.scope.launch {
            delay(SETTING_PAUSE_MS)
            sendSetting(id, base, pressed = false)
        }
    }

    fun networkChanged() {
        Extensions._registry.value.extensions.filter { it.enabled }.forEach { e ->
            val keys = manifest(e.id)?.networkKeys(settingsOf(e.id)::get).orEmpty()
            if (keys.isNotEmpty()) {
                Extensions.scope.launch { keys.forEach { sendSetting(e.id, it, pressed = false, network = true) } }
            }
        }
    }

    fun sectionPlacement(section: SettingSection): SectionPlacement? = Extensions._registry.value.let { r ->
        SectionSettings.place(
            section,
            ExtensionsSourceOrder.line(r, section.action),
            { ExtensionsSourceOrder.sourceEnabled(r, it) },
            ::manifest,
        )
    }

    fun qualityLine(id: String?, section: SettingSection): String? {
        val m = id?.let(::manifest) ?: return null
        return runCatching {
            SectionSettings.qualityLine(m, section, settingsOf(id)::get, DataSaver.metered)
        }.getOrNull()
    }

    fun pressSetting(id: String, key: String) {
        log(id, "setting $key pressed")
        Extensions.scope.launch { sendSetting(id, key, pressed = true) }
    }

    suspend fun sendSetting(id: String, key: String, pressed: Boolean, network: Boolean = false) {
        val rt = Extensions.runtimes[id]?.takeIf { it.listens(ExtensionRuntime.EVENT_SETTING) } ?: return
        val json = buildJsonObject {
            put("key", JsonPrimitive(key))
            if (pressed) put("pressed", JsonPrimitive(true))
            if (network) put("network", JsonPrimitive(true))
        }.toString()
        ExtensionsLifecycle.emitEvent(id, rt, ExtensionRuntime.EVENT_SETTING, json, SETTING_MS, recheck = true)
    }

    fun log(id: String, message: String) {
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        logOf(id).add("$stamp $message")
        Extensions.logTick.value++
        AppLog.d("ext $id: $message")
    }

    fun logLines(id: String): List<String> = logOf(id).lines()

    fun clearLog(id: String) {
        logOf(id).clear()
        Extensions.logTick.value++
    }

    private fun logOf(id: String) = logs.getOrPut(id) { ExtensionLog(File(Extensions.dir, "$id/log.txt")) }

    /**
     * [id]'s settings as the Spotify account in use has them: the first account's `settings.json`,
     * another's `settings-<profile>.json`, copied from the first account on first read.
     */
    fun settingsOf(id: String): FileStore {
        val profile = ProfilePrefs.profile()
        return settings.getOrPut("$profile\u0000$id") {
            val first = File(Extensions.dir, "$id/settings.json")
            if (profile == AccountList.DEFAULT_PROFILE) return@getOrPut FileStore(first)
            val safeProfile = profile.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            val own = File(Extensions.dir, "$id/settings-$safeProfile.json")
            if (!own.exists() && first.exists()) runCatching { first.copyTo(own) }
            FileStore(own)
        }
    }

    fun storeOf(id: String): FileStore = stores.getOrPut(id) { FileStore(File(Extensions.dir, "$id/storage.json")) }

    fun storageValues(id: String): Map<String, String> = storeOf(id).all()

    fun forgetExtension(id: String) {
        settingJobs.entries.removeAll { (k, job) ->
            if (k.startsWith("$id\u0000")) {
                job.cancel()
                true
            } else false
        }
        Extensions.packages.remove(id)
        stores.remove(id)
        settings.keys.removeAll { it.endsWith("\u0000$id") }
        logs.remove(id)
    }

    fun writeBytesAtomically(file: File, bytes: ByteArray) = writeBytesSafely(file, bytes)

    // ── ISRC lookup cache ──

    /** [track] with its ISRC from Spotify's catalogue when it lacks one (cached in SharedPreferences). */
    suspend fun withIsrc(track: TrackInfo): TrackInfo {
        if (!track.isrc.isNullOrBlank() || track.id.isBlank() || !track.uri.startsWith("spotify:track:")) return track
        val cached = isrcs[track.id] ?: savedIsrc(track.id)?.also { isrcs[track.id] = it }
        if (cached != null) return track.copy(isrc = cached)
        if (!SpotifyAudioSourcePref.on && !MyspotiRuntime.api.ready.value) return track
        val waitMs = if (MyspotiRuntime.api.ready.value) ISRC_WAIT_MS else ISRC_COLD_WAIT_MS
        val known = try {
            withTimeoutOrNull(waitMs) {
                val api = MyspotiRuntime.api
                api.ready.first { it }
                api.catalog.isrc("spotify:track:${track.id}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }?.let(OfflineDownloader::normalizeIsrc)?.also {
            isrcs[track.id] = it
            saveIsrc(track.id, it)
        }
        if (known == null) AppLog.d("audio: no ISRC for ${track.title} (Spotify not ready)")
        return if (known == null) track else track.copy(isrc = known)
    }

    private val isrcPrefs get() = Graph.app.getSharedPreferences("extension_isrcs", 0)

    private fun savedIsrc(id: String): String? = runCatching { isrcPrefs.getString(id, null) }.getOrNull()

    private fun saveIsrc(id: String, isrc: String) {
        runCatching {
            val p = isrcPrefs
            // A few thousand songs at most: forgotten all at once past that (each is a short string).
            if (p.all.size > 3_000) p.edit().clear().apply()
            p.edit().putString(id, isrc).apply()
        }
    }

    // ── Repositories & package downloads ──

    fun addRepository(url: String) {
        update { r -> if (url in r.repositories) r else r.copy(repositories = r.repositories + url) }
    }

    fun removeRepository(url: String) {
        update { r -> r.copy(repositories = r.repositories - url) }
    }

    suspend fun catalog(url: String, fresh: Boolean = false): Catalog = withContext(Dispatchers.IO) {
        // Refresh: a throwaway query makes the CDN in front of raw.githubusercontent.com answer anew.
        val at = if (fresh) url + (if ('?' in url) "&" else "?") + "t=" + System.currentTimeMillis() else url
        val c = Catalog.parse(downloadBytes(at, MAX_INDEX).decodeToString())
        Extensions._registry.value.extensions.forEach { e ->
            c.blocks(e.id, e.sha256)?.let { b ->
                if (e.enabled) ExtensionsLifecycle.disable(e.id, "blocked by ${c.name}: ${b.reason.ifBlank { "no reason given" }}")
            }
        }
        c
    }

    suspend fun fetch(indexUrl: String, entry: Catalog.Entry): ExtensionUpdates.Fetched = withContext(Dispatchers.IO) {
        val repo = entry.repo?.let(GitHubRepo::parse)
        if (repo == null) {
            val (zip, p) = download(indexUrl, entry)
            return@withContext ExtensionUpdates.Fetched(zip, p, null)
        }
        val f = ExtensionUpdates.fromGitHub(repo, expectSha = entry.sha256.ifBlank { null })
        if (f.pkg.manifest.id != entry.id) throw ExtensionException("the package is ${f.pkg.manifest.id}, the store lists ${entry.id}")
        f
    }

    suspend fun download(indexUrl: String, entry: Catalog.Entry): Pair<ByteArray, ExtensionPackage> = withContext(Dispatchers.IO) {
        val bytes = downloadBytes(Catalog.resolve(indexUrl, entry.url), ExtensionPackage.MAX_ZIP)
        if (ExtensionPackage.sha256(bytes) != entry.sha256.lowercase()) {
            throw ExtensionException("the package is not the one the repository lists (sha256 differs)")
        }
        val p = ExtensionPackage.read(bytes)
        if (p.manifest.id != entry.id) throw ExtensionException("the package is ${p.manifest.id}, the repository lists ${entry.id}")
        bytes to p
    }

    suspend fun downloadPackage(url: String): Pair<ByteArray, ExtensionPackage> = withContext(Dispatchers.IO) {
        val bytes = downloadBytes(url, ExtensionPackage.MAX_ZIP)
        bytes to ExtensionPackage.read(bytes)
    }

    /** https only, no cookies, at most [max] bytes. */
    private fun downloadBytes(url: String, max: Int): ByteArray {
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.scheme != "https" || uri.host.isNullOrBlank()) throw ExtensionException("an https address is needed")
        if (DataSaver.active) throw ExtensionException("the data saver is on")
        val c = uri.toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.useCaches = false
        c.setRequestProperty("User-Agent", "Revera-Extensions/1")
        c.setRequestProperty("Cache-Control", "no-cache")
        c.setRequestProperty("Pragma", "no-cache")
        try {
            if (c.responseCode !in 200..299) throw ExtensionException("the server answered ${c.responseCode}")
            val out = ByteArrayOutputStream()
            c.inputStream.use { s ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) throw ExtensionException("larger than ${max / 1024} KB")
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }
}
