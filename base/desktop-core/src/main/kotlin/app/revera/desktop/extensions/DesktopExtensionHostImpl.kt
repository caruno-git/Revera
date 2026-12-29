/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.AudioQuery
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.DownloadFile
import app.myspoti.extensions.DownloadQuery
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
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
import kotlinx.coroutines.CancellationException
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
    lazyIdleTimeoutMs: Long = DesktopExtensionRuntimeManager.DEFAULT_IDLE_TIMEOUT_MS,
    clockMs: () -> Long = System::currentTimeMillis,
) : DesktopExtensionHost {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = DesktopExtensionStore(paths, logger)
    private val initialized = AtomicBoolean(false)

    private val audioReady = CompletableDeferred<Unit>()
    private val builtinsReady = CompletableDeferred<Unit>()
    private val allReady = CompletableDeferred<Unit>()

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

    private val runtimeManager = DesktopExtensionRuntimeManager(
        store = store,
        sandboxHost = sandboxHost,
        scope = scope,
        dispatcher = dispatcher,
        debugMonitor = debugMonitor,
        idleTimeoutMs = lazyIdleTimeoutMs,
        clockMs = clockMs,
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
            batcher = runtimeManager.refreshBatcher,
            isEnabled = { it.enabled },
            grantedOf = { it.granted },
            idOf = { it.id },
            dispatcher = dispatcher,
            startOne = { runtimeManager.activateExtension(it) },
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
        val installed = synchronized(runtimeManager.startLockFor(id)) {
            val before = store.registry.find(id)
            if (DesktopBuiltinExtensions.contains(id) &&
                before != null &&
                pkg.sha256 != before.sha256 &&
                pkg.manifest.versionCode <= before.versionCode
            ) {
                throw ExtensionException("Built-in updates require a higher versionCode")
            }
            runtimeManager.unregisterRuntime(id)
            store.savePackage(id, zipBytes, pkg, backupExisting = before != null && before.sha256 != pkg.sha256)
            val entry = runtimeManager.buildInstalledEntry(pkg, before, grantAll, source)
            store.updateRegistry { it.put(entry) }
            entry
        }
        runtimeManager.hookDispatcher.resetFailures(id)
        store.clearError(id)
        store.recordLog(id, "installed ${installed.version} from $source")
        if (installed.enabled) runtimeManager.activateExtension(installed)
        runtimeManager.refreshBatcher.request()
        store.publishRecords()
        store.recordFor(id) ?: installed.toRecord(null, store.logsFor(id).size)
    }

    override suspend fun uninstall(extensionId: String) = withContext(dispatcher) {
        if (DesktopBuiltinExtensions.contains(extensionId)) {
            setEnabled(extensionId, false)
            return@withContext
        }
        synchronized(runtimeManager.startLockFor(extensionId)) {
            runtimeManager.unregisterRuntime(extensionId)
            store.updateRegistry { it.remove(extensionId) }
            runtimeManager.hookDispatcher.clearOutcome(extensionId)
            store.deleteExtensionFiles(extensionId)
        }
        runtimeManager.refreshBatcher.request()
        store.publishRecords()
    }

    override suspend fun setEnabled(extensionId: String, enabled: Boolean) = withContext(dispatcher) {
        val current = store.registry.find(extensionId) ?: return@withContext
        synchronized(runtimeManager.startLockFor(extensionId)) {
            if (enabled) {
                val next = current.copy(enabled = true, disabledReason = null)
                store.updateRegistry { it.put(next) }
                runtimeManager.hookDispatcher.resetFailures(extensionId)
                store.clearError(extensionId)
                runtimeManager.activateExtension(next)
                store.recordLog(extensionId, "enabled")
            } else {
                runtimeManager.unregisterRuntime(extensionId)
                store.updateRegistry { it.put(current.copy(enabled = false)) }
                store.recordLog(extensionId, "disabled")
            }
        }
        runtimeManager.refreshBatcher.request()
        store.publishRecords()
    }

    override fun getSetting(extensionId: String, key: String): String? = store.settingsOf(extensionId).get(key)

    override fun setSetting(extensionId: String, key: String, jsonValue: String) {
        store.settingsOf(extensionId).set(key, jsonValue)
        val runtime = runtimeManager.activeRuntime(extensionId) ?: return
        if (!runtime.listens(ExtensionRuntime.EVENT_SETTING)) return
        val payload = buildJsonObject { put("key", key) }.toString()
        scope.launch {
            try {
                runInterruptible(dispatcher) { runtime.emit(ExtensionRuntime.EVENT_SETTING, payload, HookBudgets.SETTING) }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Exception) {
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
            listOfNotNull(runtimeManager.activeRuntimePair(overrideId, Hook.AUDIO_SOURCE))
        } else {
            runtimeManager.orderedProviders(Hook.AUDIO_SOURCE, settings.audioSourceOrder)
        }
        if (candidates.isEmpty()) return null
        val input = AudioQuery.toJson(track, ahead)
        for ((id, runtime) in candidates) {
            val stream = runtimeManager.hookDispatcher.invoke(
                id,
                runtime,
                Hook.AUDIO_SOURCE,
                input,
                HookBudgets.AUDIO,
                AudioStream::parse,
            )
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
            listOfNotNull(runtimeManager.activeRuntimePair(pinned, Hook.DOWNLOAD_SOURCE, allowCooldownBypass = true))
        } else {
            runtimeManager.orderedProviders(Hook.DOWNLOAD_SOURCE, settings.downloadSourceOrder)
        }
        if (candidates.isEmpty()) return emptyList()
        val input = DownloadQuery.toJson(track, quality)
        val out = ArrayList<Pair<String, AudioStream>>()
        for ((id, runtime) in candidates) {
            val files = runtimeManager.hookDispatcher.invoke(id, runtime, Hook.DOWNLOAD_SOURCE, input, HookBudgets.DOWNLOAD) { raw ->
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
        val resolvedId = runtimeManager.resolveExtensionId(extensionId)
        if (initialized.get()) {
            if (DesktopBuiltinExtensions.contains(resolvedId)) {
                if (!builtinsReady.isCompleted) withTimeoutOrNull(START_WAIT_MS) { builtinsReady.await() }
            } else if (!allReady.isCompleted) {
                withTimeoutOrNull(START_WAIT_MS) { allReady.await() }
            }
        }
        val entry = store.registry.find(resolvedId)?.takeIf { it.enabled } ?: return null
        val input = if (mode.isNullOrBlank()) {
            track.toJson()
        } else {
            val baseObj = JSON.parseToJsonElement(track.toJson()).jsonObject
            JsonObject(baseObj + ("mode" to JsonPrimitive(mode))).toString()
        }
        val budget = if (DesktopBuiltinExtensions.contains(entry.id)) BUILTIN_LYRICS_MS else HookBudgets.LYRICS
        return runtimeManager.withHookRuntime(entry.id, Hook.LYRICS, allowCooldownBypass = true) { runtime ->
            runtimeManager.hookDispatcher.invoke(entry.id, runtime, Hook.LYRICS, input, budget) { raw ->
                LyricsResult.parse(raw, runtime.manifest.name)
            }
        }
    }

    suspend fun romanizeLyrics(
        track: TrackInfo,
        language: String?,
        lines: Map<Int, String>,
    ): Map<Int, String> {
        if (lines.isEmpty()) return emptyMap()
        if (!allReady.isCompleted && initialized.get()) {
            withTimeoutOrNull(START_WAIT_MS) { allReady.await() }
        }
        val found = LinkedHashMap<Int, String>()
        for (id in runtimeManager.providedRomanize()) {
            val missing = lines.filterKeys { it !in found }
            if (missing.isEmpty()) break
            val request = Romanize.request(track, language, missing)
            val result = runtimeManager.withHookRuntime(id, Hook.LYRICS_ROMANIZE) { runtime ->
                runtimeManager.hookDispatcher.invoke(id, runtime, Hook.LYRICS_ROMANIZE, request, HookBudgets.ROMANIZE) { raw ->
                    Romanize.parse(raw).filterKeys { it in missing }.ifEmpty { null }
                }
            } ?: continue
            found.putAll(result)
        }
        return found
    }

    fun hasRomanizer(): Boolean = runtimeManager.hasRomanizer()

    internal fun activeRuntime(extensionId: String): ExtensionRuntime? =
        runtimeManager.activeRuntime(runtimeManager.resolveExtensionId(extensionId))

    internal fun activeRuntimeCount(): Int = runtimeManager.activeRuntimeCount()

    internal fun reapIdleRuntimesNow(): Int = runtimeManager.reapIdleRuntimes()

    override fun audioSourceIds(): List<String> =
        runtimeManager.applyUserOrder(runtimeManager.providedAudio(), settingsStore.current().audioSourceOrder)

    override fun downloadSourceIds(): List<String> =
        runtimeManager.applyUserOrder(runtimeManager.providedDownload(), settingsStore.current().downloadSourceOrder)

    override fun lyricsSourceIds(): List<String> = runtimeManager.providedLyrics()

    fun extensionName(extensionId: String): String? =
        store.registry.find(runtimeManager.resolveExtensionId(extensionId))?.name

    fun cooldownReason(extensionId: String): String? =
        runtimeManager.hookDispatcher.cooldownReason(runtimeManager.resolveExtensionId(extensionId))

    fun lastOutcome(extensionId: String): Outcome? =
        runtimeManager.hookDispatcher.lastOutcome(runtimeManager.resolveExtensionId(extensionId))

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
        runtimeManager.refreshBatcher.request()
    }

    suspend fun setDownloadSourceOrder(order: List<String>) {
        settingsStore.update { it.copy(downloadSourceOrder = order.distinct()) }
        runtimeManager.refreshBatcher.request()
    }

    override fun logsFor(extensionId: String): List<DesktopExtensionLogEntry> =
        store.logsFor(runtimeManager.resolveExtensionId(extensionId))

    override fun clearLogs(extensionId: String?) =
        store.clearLogs(extensionId?.let(runtimeManager::resolveExtensionId))

    override fun close() {
        if (!runtimeManager.closeAll()) return
        store.closeAll()
        scope.cancel()
    }

    companion object {
        private const val START_AUDIO_WAIT_MS = 5_000L
        private const val START_WAIT_MS = 20_000L
        internal const val BUILTIN_LYRICS_MS = 8_000L
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
