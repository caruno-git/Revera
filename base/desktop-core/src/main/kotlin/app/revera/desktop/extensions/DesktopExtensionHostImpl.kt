/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.Action
import app.myspoti.extensions.AudioQuery
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.DownloadFile
import app.myspoti.extensions.DownloadQuery
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionTimeout
import app.myspoti.extensions.Hook
import app.myspoti.extensions.HookBudgets
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.Romanize
import app.myspoti.extensions.SafeNet
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopDownloadQuality
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full Desktop implementation of [DesktopExtensionHost] backed by `:extensions`' Rhino sandbox
 * ([ExtensionRuntime]), preserving Extensions API v1 compatibility and native lyrics codec support.
 */
class DesktopExtensionHostImpl(
    private val paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    spotifyApiProvider: () -> SpotifyApi? = { null },
    nowPlayingProvider: () -> TrackInfo? = { null },
    playbackControlHandler: (String, String, Long?) -> Boolean = { _, _, _ -> false },
    notificationHandler: (String, String) -> Unit = { _, _ -> },
    logger: DesktopLogger? = null,
    httpClient: OkHttpClient = SafeNet.client,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val loadBuiltins: Boolean = true,
    debugMonitor: DesktopDebugMonitorImpl? = null,
) : DesktopExtensionHost {

    private data class ProvidedSnapshot(
        val audio: List<String> = emptyList(),
        val download: List<String> = emptyList(),
        val lyrics: List<String> = emptyList(),
        val romanize: List<String> = emptyList(),
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = DesktopExtensionStore(paths, logger)
    private val startLocks = ConcurrentHashMap<String, Any>()
    private val initialized = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    private val runtimes = ConcurrentHashMap<String, ExtensionRuntime>()
    private val runningSha = ConcurrentHashMap<String, String>()

    private val audioReady = CompletableDeferred<Unit>()
    private val builtinsReady = CompletableDeferred<Unit>()
    private val allReady = CompletableDeferred<Unit>()

    @Volatile
    private var provided = ProvidedSnapshot()

    private val refreshBatcher = DesktopProvidedRefreshBatcher(::recomputeProvided)

    private val hookDispatcher = DesktopHookDispatcher(
        dispatcher = dispatcher,
        onLog = store::recordLog,
        onScriptFailure = ::handleScriptFailure,
        onFaultDisable = ::disableWithReason,
        debugMonitor = debugMonitor,
    )

    override val extensions: StateFlow<List<DesktopExtensionRecord>> = store.extensions
    override val logs: StateFlow<List<DesktopExtensionLogEntry>> = store.logs

    private val _ready = MutableStateFlow(false)
    override val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val sandboxHost = DesktopSandboxHostAdapter(
        settingsStore = settingsStore,
        httpClient = httpClient,
        spotifyApiProvider = spotifyApiProvider,
        nowPlayingProvider = nowPlayingProvider,
        playbackControlHandler = playbackControlHandler,
        notificationHandler = notificationHandler,
        storageLookup = store::storageOf,
        settingLookup = { id, key -> store.settingsOf(id).get(key) },
        rawGrantsLookup = { id -> store.registry.find(id)?.rawGrants.orEmpty() },
        extensionNameLookup = ::extensionName,
        logSink = store::recordLog,
        debugMonitor = debugMonitor,
    )

    override suspend fun initialize() = withContext(dispatcher) {
        if (!initialized.compareAndSet(false, true)) return@withContext
        paths.ensureDirectories()
        var loaded = store.readRegistryFromDisk()
        if (loadBuiltins) {
            loaded = DesktopBuiltinExtensions.seedInto(
                extensionsDir = paths.extensionsDir,
                registry = loaded,
                packageCache = store.packageCache(),
                dispatcher = dispatcher,
            )
        }
        store.replaceRegistry(loaded)

        DesktopExtensionStartup.startAll(
            extensions = loaded.extensions,
            batcher = refreshBatcher,
            isEnabled = { it.enabled },
            grantedOf = { it.granted },
            idOf = { it.id },
            dispatcher = dispatcher,
            startOne = { startRuntime(it) },
            onAudioReady = { audioReady.complete(Unit) },
            onBuiltinsReady = { builtinsReady.complete(Unit) },
            onAllReady = {
                allReady.complete(Unit)
                _ready.value = true
            },
        )
        store.publishRecords()
    }

    override suspend fun installZip(zipFile: File, grantAll: Boolean): DesktopExtensionRecord = withContext(dispatcher) {
        if (!zipFile.isFile) throw ExtensionException("Extension archive not found: ${zipFile.path}")
        if (zipFile.length() > ExtensionPackage.MAX_ZIP) {
            throw ExtensionException("Package exceeds ${ExtensionPackage.MAX_ZIP / (1024 * 1024)} MB limit")
        }
        installBytes(zipFile.readBytes(), zipFile.name, grantAll)
    }

    override suspend fun installBytes(
        zipBytes: ByteArray,
        source: String,
        grantAll: Boolean,
    ): DesktopExtensionRecord = withContext(dispatcher) {
        paths.ensureDirectories()
        val pkg = ExtensionPackage.read(zipBytes)
        DesktopBuiltinExtensions.verify(pkg)
        val id = pkg.manifest.id
        val installed = synchronized(startLockFor(id)) {
            val before = store.registry.find(id)
            if (DesktopBuiltinExtensions.contains(id) &&
                before != null &&
                pkg.sha256 != before.sha256 &&
                pkg.manifest.versionCode <= before.versionCode
            ) {
                throw ExtensionException("Built-in updates require a higher versionCode")
            }
            stopRuntime(id)
            store.savePackage(id, zipBytes, pkg, backupExisting = before != null && before.sha256 != pkg.sha256)

            val manifest = pkg.manifest
            val granted = if (grantAll) manifest.asks().map { it.key }.toSet() else before?.granted.orEmpty()
            val rawGrants = if (Action.SPOTIFY_RAW.key in granted) {
                (before?.rawGrants.orEmpty() + manifest.declaredWrites()).distinct()
            } else {
                before?.rawGrants.orEmpty()
            }
            val entry = DesktopInstalledExtension(
                id = id,
                name = manifest.name,
                version = manifest.version,
                versionCode = manifest.versionCode,
                author = manifest.author,
                description = manifest.description,
                sha256 = pkg.sha256,
                granted = granted,
                enabled = before?.enabled ?: true,
                builtin = DesktopBuiltinExtensions.contains(id),
                actions = manifest.declared().map { it.name },
                hasSettings = manifest.settings.isNotEmpty(),
                disabledReason = null,
                installedAtMs = before?.installedAtMs ?: System.currentTimeMillis(),
                source = source,
                rawGrants = rawGrants,
            )
            store.updateRegistry { it.put(entry) }
            entry
        }
        hookDispatcher.resetFailures(id)
        store.clearError(id)
        store.recordLog(id, "installed ${installed.version} from $source")
        if (installed.enabled) startRuntime(installed)
        refreshBatcher.request()
        store.publishRecords()
        store.recordFor(id) ?: installed.toRecord(null, store.logsFor(id).size)
    }

    override suspend fun uninstall(extensionId: String) = withContext(dispatcher) {
        if (DesktopBuiltinExtensions.contains(extensionId)) {
            setEnabled(extensionId, false)
            return@withContext
        }
        synchronized(startLockFor(extensionId)) {
            stopRuntime(extensionId)
            store.updateRegistry { it.remove(extensionId) }
            hookDispatcher.clearOutcome(extensionId)
            store.deleteExtensionFiles(extensionId)
        }
        refreshBatcher.request()
        store.publishRecords()
    }

    override suspend fun setEnabled(extensionId: String, enabled: Boolean) = withContext(dispatcher) {
        val current = store.registry.find(extensionId) ?: return@withContext
        if (enabled) {
            val next = current.copy(enabled = true, disabledReason = null)
            store.updateRegistry { it.put(next) }
            hookDispatcher.resetFailures(extensionId)
            store.clearError(extensionId)
            startRuntime(next)
            store.recordLog(extensionId, "enabled")
        } else {
            stopRuntime(extensionId)
            store.updateRegistry { it.put(current.copy(enabled = false)) }
            store.recordLog(extensionId, "disabled")
        }
        refreshBatcher.request()
        store.publishRecords()
    }

    override fun getSetting(extensionId: String, key: String): String? = store.settingsOf(extensionId).get(key)

    override fun setSetting(extensionId: String, key: String, jsonValue: String) {
        store.settingsOf(extensionId).set(key, jsonValue)
        val runtime = runtimes[extensionId] ?: return
        if (!runtime.listens(ExtensionRuntime.EVENT_SETTING)) return
        val payload = buildJsonObject { put("key", key) }.toString()
        scope.launch {
            runCatching {
                runInterruptible(dispatcher) { runtime.emit(ExtensionRuntime.EVENT_SETTING, payload, HookBudgets.SETTING) }
            }.onFailure { err ->
                store.recordLog(extensionId, "setting event failed: ${err.message ?: err.javaClass.simpleName}")
            }
        }
    }

    override suspend fun resolveAudio(
        track: TrackInfo,
        ahead: Boolean,
        preferredExtensionId: String?,
    ): AudioStream? {
        if (!audioReady.isCompleted && initialized.get()) {
            withTimeoutOrNull(START_AUDIO_WAIT_MS) { audioReady.await() }
        }
        val settings = settingsStore.current()
        val rawOverride = preferredExtensionId?.takeIf { it.isNotBlank() }
            ?: settings.perTrackSourceOverrides[track.id]
            ?: settings.perTrackSourceOverrides[track.uri]
        val overrideId = rawOverride?.takeUnless {
            it == DesktopLibrespotService.PROVIDER_ID || DesktopBuiltinAudioResolver.isBuiltinProviderId(it)
        }
        val candidates = if (overrideId != null) {
            listOfNotNull(activeRuntimePair(overrideId, Hook.AUDIO_SOURCE))
        } else {
            orderedProviders(Hook.AUDIO_SOURCE, settings.audioSourceOrder)
        }
        if (candidates.isEmpty()) return null
        val input = AudioQuery.toJson(track, ahead)
        for ((id, runtime) in candidates) {
            val stream = hookDispatcher.invoke(id, runtime, Hook.AUDIO_SOURCE, input, HookBudgets.AUDIO, AudioStream::parse)
            if (stream != null) {
                store.recordLog(id, "audio resolved for ${track.title}")
                return stream.copy(providerId = id)
            }
        }
        return null
    }

    override suspend fun resolveDownload(
        track: TrackInfo,
        preferredExtensionId: String?,
    ): List<Pair<String, AudioStream>> {
        if (!allReady.isCompleted && initialized.get()) {
            withTimeoutOrNull(START_WAIT_MS) { allReady.await() }
        }
        val settings = settingsStore.current()
        val quality = when (settings.downloadQuality) {
            DesktopDownloadQuality.BEST, DesktopDownloadQuality.LOSSLESS_ONLY -> "hi-res"
            DesktopDownloadQuality.HIGH_320 -> "cd"
            DesktopDownloadQuality.COMPACT -> "small"
        }
        val pinned = preferredExtensionId?.takeIf { it.isNotBlank() }
        val candidates = if (pinned != null) {
            listOfNotNull(activeRuntimePair(pinned, Hook.DOWNLOAD_SOURCE, allowCooldownBypass = true))
        } else {
            orderedProviders(Hook.DOWNLOAD_SOURCE, settings.downloadSourceOrder)
        }
        if (candidates.isEmpty()) return emptyList()
        val input = DownloadQuery.toJson(track, quality)
        val out = ArrayList<Pair<String, AudioStream>>()
        for ((id, runtime) in candidates) {
            val files = hookDispatcher.invoke(id, runtime, Hook.DOWNLOAD_SOURCE, input, HookBudgets.DOWNLOAD) { raw ->
                DownloadFile.parseList(raw).takeIf { it.isNotEmpty() }
            } ?: continue
            for (file in files) {
                out.add(id to DesktopSandboxHostAdapter.downloadFileToAudioStream(id, file, track.durationMs))
            }
        }
        return out
    }

    override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? =
        resolveLyricsWithMode(track, extensionId, mode = null)

    suspend fun resolveLyricsWithMode(
        track: TrackInfo,
        extensionId: String,
        mode: String? = null,
    ): LyricsResult? {
        val resolvedId = resolveExtensionId(extensionId)
        if (DesktopBuiltinExtensions.contains(resolvedId) && !builtinsReady.isCompleted && initialized.get()) {
            withTimeoutOrNull(START_WAIT_MS) { builtinsReady.await() }
        }
        val entry = store.registry.find(resolvedId)?.takeIf { it.enabled } ?: return null
        val runtime = runtimes[entry.id]?.takeIf { it.provides(Hook.LYRICS) } ?: return null
        val input = if (mode.isNullOrBlank()) {
            track.toJson()
        } else {
            val baseObj = JSON.parseToJsonElement(track.toJson()).jsonObject
            JsonObject(baseObj + ("mode" to JsonPrimitive(mode))).toString()
        }
        val budget = if (DesktopBuiltinExtensions.contains(entry.id)) BUILTIN_LYRICS_MS else HookBudgets.LYRICS
        return hookDispatcher.invoke(entry.id, runtime, Hook.LYRICS, input, budget) { raw ->
            LyricsResult.parse(raw, runtime.manifest.name)
        }
    }

    suspend fun romanizeLyrics(
        track: TrackInfo,
        language: String?,
        lines: Map<Int, String>,
    ): Map<Int, String> {
        if (lines.isEmpty()) return emptyMap()
        val found = LinkedHashMap<Int, String>()
        for ((id, runtime) in orderedProviders(Hook.LYRICS_ROMANIZE, emptyList())) {
            val missing = lines.filterKeys { it !in found }
            if (missing.isEmpty()) break
            val request = Romanize.request(track, language, missing)
            val result = hookDispatcher.invoke(id, runtime, Hook.LYRICS_ROMANIZE, request, HookBudgets.ROMANIZE) { raw ->
                Romanize.parse(raw).filterKeys { it in missing }.ifEmpty { null }
            } ?: continue
            found.putAll(result)
        }
        return found
    }

    fun hasRomanizer(): Boolean = provided.romanize.isNotEmpty()

    override fun audioSourceIds(): List<String> =
        applyUserOrder(provided.audio, settingsStore.current().audioSourceOrder)

    override fun downloadSourceIds(): List<String> =
        applyUserOrder(provided.download, settingsStore.current().downloadSourceOrder)

    override fun lyricsSourceIds(): List<String> = provided.lyrics

    fun extensionName(extensionId: String): String? = store.registry.find(resolveExtensionId(extensionId))?.name

    fun cooldownReason(extensionId: String): String? = hookDispatcher.cooldownReason(resolveExtensionId(extensionId))

    fun lastOutcome(extensionId: String): Outcome? = hookDispatcher.lastOutcome(resolveExtensionId(extensionId))

    fun perTrackSourceOverride(trackKey: String): String? = settingsStore.current().perTrackSourceOverrides[trackKey]

    suspend fun setPerTrackSourceOverride(trackKey: String, extensionId: String?) {
        settingsStore.update { current ->
            val next = if (extensionId.isNullOrBlank()) {
                current.perTrackSourceOverrides - trackKey
            } else {
                current.perTrackSourceOverrides + (trackKey to extensionId)
            }
            current.copy(perTrackSourceOverrides = next)
        }
    }

    suspend fun setAudioSourceOrder(order: List<String>) {
        settingsStore.update { it.copy(audioSourceOrder = order.distinct()) }
        refreshBatcher.request()
    }

    suspend fun setDownloadSourceOrder(order: List<String>) {
        settingsStore.update { it.copy(downloadSourceOrder = order.distinct()) }
        refreshBatcher.request()
    }

    override fun logsFor(extensionId: String): List<DesktopExtensionLogEntry> =
        store.logsFor(resolveExtensionId(extensionId))

    override fun clearLogs(extensionId: String?) =
        store.clearLogs(extensionId?.let(::resolveExtensionId))

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runtimes.keys.toList().forEach(::stopRuntime)
        store.closeAll()
        scope.cancel()
    }

    private fun startRuntime(asked: DesktopInstalledExtension) {
        synchronized(startLockFor(asked.id)) {
            if (closed.get()) return
            val entry = store.registry.find(asked.id)?.takeIf { it.enabled } ?: return
            if (runtimes.containsKey(entry.id) && runningSha[entry.id] == entry.sha256) return
            stopRuntime(entry.id)

            val pkg = store.loadPackage(entry.id) ?: return disableWithReason(entry.id, "Package file is missing")
            try {
                DesktopBuiltinExtensions.verify(pkg)
            } catch (e: ExtensionException) {
                return disableWithReason(entry.id, e.message ?: "Publisher signature verification failed")
            }
            if (pkg.sha256 != entry.sha256) return disableWithReason(entry.id, "Package digest mismatch on disk")

            var runtime = ExtensionRuntime(pkg.manifest, pkg.script, sandboxHost, entry.granted)
            try {
                try {
                    runtime.start()
                } catch (_: ExtensionTimeout) {
                    runtime.close()
                    store.recordLog(entry.id, "slow to start, retrying with extended load budget")
                    runtime = ExtensionRuntime(
                        pkg.manifest,
                        pkg.script,
                        sandboxHost,
                        entry.granted,
                        ExtensionRuntime.Limits(loadMs = SLOW_LOAD_MS),
                    )
                    runtime.start()
                }
                val latest = store.registry.find(entry.id)
                if (closed.get() || latest == null || !latest.enabled || latest.sha256 != entry.sha256) {
                    runtime.close()
                    return
                }
                runtimes[entry.id] = runtime
                runningSha[entry.id] = entry.sha256
                hookDispatcher.markLive(entry.id)
                refreshBatcher.request()
                store.recordLog(entry.id, "loaded ${pkg.manifest.version}")
            } catch (e: Exception) {
                runtime.close()
                disableWithReason(entry.id, "Failed to load: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun stopRuntime(extensionId: String) {
        runningSha.remove(extensionId)
        runtimes.remove(extensionId)?.close()
        hookDispatcher.forget(extensionId)
    }

    private fun handleScriptFailure(extensionId: String, message: String) {
        store.setError(extensionId, message)
        if (hookDispatcher.recordFailureAndCheckDisable(extensionId)) {
            disableWithReason(extensionId, "Failed 3 times in a row: $message")
        } else {
            store.publishRecords()
        }
    }

    private fun disableWithReason(extensionId: String, reason: String) {
        stopRuntime(extensionId)
        store.registry.find(extensionId)?.let { entry ->
            store.updateRegistry { it.put(entry.copy(enabled = false, disabledReason = reason)) }
        }
        store.setError(extensionId, reason)
        store.recordLog(extensionId, "disabled: $reason")
        refreshBatcher.request()
        store.publishRecords()
    }

    private fun recomputeProvided() {
        val current = store.registry
        provided = ProvidedSnapshot(
            audio = current.extensions.filter { isProviding(it, Hook.AUDIO_SOURCE) }.map { it.id },
            download = current.extensions.filter { isProviding(it, Hook.DOWNLOAD_SOURCE) }.map { it.id },
            lyrics = current.extensions.filter { isProviding(it, Hook.LYRICS) }.map { it.id },
            romanize = current.extensions.filter { isProviding(it, Hook.LYRICS_ROMANIZE) }.map { it.id },
        )
    }

    private fun isProviding(entry: DesktopInstalledExtension, hook: Hook): Boolean =
        entry.enabled && runtimes[entry.id]?.provides(hook) == true && !hookDispatcher.isInactive(entry.id)

    private fun orderedProviders(hook: Hook, preferredOrder: List<String>): List<Pair<String, ExtensionRuntime>> {
        val ids = when (hook) {
            Hook.AUDIO_SOURCE -> applyUserOrder(provided.audio, preferredOrder)
            Hook.DOWNLOAD_SOURCE -> applyUserOrder(provided.download, preferredOrder)
            Hook.LYRICS -> applyUserOrder(provided.lyrics, preferredOrder)
            Hook.LYRICS_ROMANIZE -> provided.romanize
            else -> emptyList()
        }
        return ids.mapNotNull { activeRuntimePair(it, hook) }
    }

    private fun activeRuntimePair(
        extensionId: String,
        hook: Hook,
        allowCooldownBypass: Boolean = false,
    ): Pair<String, ExtensionRuntime>? {
        val resolved = resolveExtensionId(extensionId)
        val entry = store.registry.find(resolved)?.takeIf { it.enabled } ?: return null
        val rt = runtimes[entry.id]?.takeIf { it.provides(hook) && !hookDispatcher.isInactive(entry.id) } ?: return null
        if (!allowCooldownBypass && hookDispatcher.cooldownReason(entry.id) != null) return null
        return entry.id to rt
    }

    private fun applyUserOrder(ids: List<String>, order: List<String>): List<String> =
        if (order.isEmpty()) ids else ids.sortedBy { id -> order.indexOf(id).let { if (it >= 0) it else Int.MAX_VALUE } }

    private fun resolveExtensionId(idOrShort: String): String =
        if (idOrShort in DesktopBuiltinExtensions.SOURCES) DesktopBuiltinExtensions.id(idOrShort)
        else idOrShort.removePrefix("ext:")

    private fun startLockFor(extensionId: String): Any = startLocks.computeIfAbsent(extensionId) { Any() }

    companion object {
        private const val SLOW_LOAD_MS = 10_000L
        private const val START_AUDIO_WAIT_MS = 5_000L
        private const val START_WAIT_MS = 20_000L
        internal const val BUILTIN_LYRICS_MS = 8_000L
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
