/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.Action
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionTimeout
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Manifest
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages live Rhino [ExtensionRuntime] instances, lazy lyrics/romanize activation with idle
 * auto-unload, per-extension startup locks, capability snapshots, and hook dispatch.
 */
internal class DesktopExtensionRuntimeManager(
    private val store: DesktopExtensionStore,
    private val sandboxHost: DesktopSandboxHostAdapter,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    debugMonitor: DesktopDebugMonitorImpl?,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class ProvidedSnapshot(
        val audio: List<String> = emptyList(),
        val download: List<String> = emptyList(),
        val lyrics: List<String> = emptyList(),
        val romanize: List<String> = emptyList(),
    )

    private val startLocks = ConcurrentHashMap<String, Any>()
    private val closed = AtomicBoolean(false)
    private val runtimes = ConcurrentHashMap<String, ExtensionRuntime>()
    private val runningSha = ConcurrentHashMap<String, String>()
    private val lazyHooks = ConcurrentHashMap<String, Set<Hook>>()
    private val lastUsedAtMs = ConcurrentHashMap<String, Long>()
    private val inFlightHooks = ConcurrentHashMap<String, AtomicInteger>()
    private val reaperLock = Any()
    private var idleReaperJob: Job? = null

    @Volatile
    private var provided = ProvidedSnapshot()

    val refreshBatcher = DesktopProvidedRefreshBatcher(::recomputeProvided)

    val hookDispatcher = DesktopHookDispatcher(
        dispatcher = dispatcher,
        onLog = store::recordLog,
        onScriptFailure = ::handleScriptFailure,
        onFaultDisable = ::disableWithReason,
        debugMonitor = debugMonitor,
    )

    fun startLockFor(extensionId: String): Any = startLocks.computeIfAbsent(extensionId) { Any() }

    fun activeRuntime(extensionId: String): ExtensionRuntime? = runtimes[extensionId]

    fun activeRuntimeCount(): Int = runtimes.size

    fun providedAudio(): List<String> = provided.audio

    fun providedDownload(): List<String> = provided.download

    fun providedLyrics(): List<String> = provided.lyrics

    fun providedRomanize(): List<String> = provided.romanize

    fun hasRomanizer(): Boolean = provided.romanize.isNotEmpty()

    fun canProvide(extensionId: String, hook: Hook): Boolean {
        val entry = store.registry.find(extensionId)?.takeIf { it.enabled } ?: return false
        if (hookDispatcher.isInactive(entry.id)) return false
        val live = runtimes[entry.id]
        if (live != null) return live.provides(hook)
        return lazyHooks[entry.id]?.contains(hook) == true
    }

    fun buildInstalledEntry(
        pkg: ExtensionPackage,
        before: DesktopInstalledExtension?,
        grantAll: Boolean,
        source: String,
    ): DesktopInstalledExtension {
        val manifest = pkg.manifest
        val id = manifest.id
        val granted = if (grantAll) manifest.asks().map { it.key }.toSet() else before?.granted.orEmpty()
        val rawGrants = if (Action.SPOTIFY_RAW.key in granted) {
            (before?.rawGrants.orEmpty() + manifest.declaredWrites()).distinct()
        } else {
            before?.rawGrants.orEmpty()
        }
        return DesktopInstalledExtension(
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
    }

    fun activateExtension(asked: DesktopInstalledExtension) {
        synchronized(startLockFor(asked.id)) {
            if (closed.get()) return
            val entry = store.registry.find(asked.id)?.takeIf { it.enabled } ?: return
            if (runtimes.containsKey(entry.id) && runningSha[entry.id] == entry.sha256) return
            val pkg = loadAndVerifyPackage(entry) ?: return
            if (isLazyEligible(pkg.manifest)) {
                stopRuntime(entry.id)
                lazyHooks[entry.id] = declaredLazyHooks(pkg.manifest, entry.granted)
                refreshBatcher.request()
                return
            }
            lazyHooks.remove(entry.id)
            startRuntimeLocked(entry, pkg)
        }
    }

    fun startRuntime(asked: DesktopInstalledExtension) {
        synchronized(startLockFor(asked.id)) {
            if (closed.get()) return
            val entry = store.registry.find(asked.id)?.takeIf { it.enabled } ?: return
            if (runtimes.containsKey(entry.id) && runningSha[entry.id] == entry.sha256) return
            val pkg = loadAndVerifyPackage(entry) ?: return
            if (isLazyEligible(pkg.manifest)) {
                lazyHooks[entry.id] = declaredLazyHooks(pkg.manifest, entry.granted)
            } else {
                lazyHooks.remove(entry.id)
            }
            startRuntimeLocked(entry, pkg)?.also {
                if (lazyHooks.containsKey(entry.id)) {
                    scheduleIdleReaperIfNeeded()
                }
            }
        }
    }

    fun ensureRuntimeStarted(extensionId: String): ExtensionRuntime? {
        val resolved = resolveExtensionId(extensionId)
        synchronized(startLockFor(resolved)) {
            if (closed.get()) return null
            val entry = store.registry.find(resolved)?.takeIf { it.enabled } ?: return null
            val existing = runtimes[entry.id]
            if (existing != null && runningSha[entry.id] == entry.sha256) {
                lastUsedAtMs[entry.id] = clockMs()
                return existing
            }
            val pkg = loadAndVerifyPackage(entry) ?: return null
            if (isLazyEligible(pkg.manifest)) {
                lazyHooks[entry.id] = declaredLazyHooks(pkg.manifest, entry.granted)
            } else {
                lazyHooks.remove(entry.id)
            }
            return startRuntimeLocked(entry, pkg)?.also {
                if (lazyHooks.containsKey(entry.id)) {
                    scheduleIdleReaperIfNeeded()
                }
            }
        }
    }

    suspend fun <T> withHookRuntime(
        extensionId: String,
        hook: Hook,
        allowCooldownBypass: Boolean = false,
        block: suspend (ExtensionRuntime) -> T?,
    ): T? {
        val resolved = resolveExtensionId(extensionId)
        val entry = store.registry.find(resolved)?.takeIf { it.enabled } ?: return null
        if (hookDispatcher.isInactive(entry.id)) return null
        if (!allowCooldownBypass && hookDispatcher.cooldownReason(entry.id) != null) return null
        if (!canProvide(entry.id, hook)) return null

        val lock = startLockFor(entry.id)
        var acquiredInFlight = false
        var runtime: ExtensionRuntime? = null
        try {
            val aborted = synchronized(lock) {
                val latest = if (closed.get()) null else store.registry.find(entry.id)?.takeIf { it.enabled }
                if (latest == null) {
                    true
                } else {
                    inFlightHooks.computeIfAbsent(latest.id) { AtomicInteger(0) }.incrementAndGet()
                    acquiredInFlight = true
                    val existing = runtimes[latest.id]
                    if (existing != null && runningSha[latest.id] == latest.sha256) {
                        lastUsedAtMs[latest.id] = clockMs()
                        runtime = existing
                    }
                    false
                }
            }
            if (aborted) return null
            if (runtime == null) {
                runtime = withContext(dispatcher) { ensureRuntimeStarted(entry.id) }
            }
            val active = runtime ?: return null
            if (!active.provides(hook) || hookDispatcher.isInactive(entry.id)) return null
            return block(active)
        } finally {
            if (acquiredInFlight) {
                synchronized(lock) {
                    if (runtimes.containsKey(entry.id)) {
                        lastUsedAtMs[entry.id] = clockMs()
                    }
                    val counter = inFlightHooks[entry.id]
                    if (counter != null && counter.decrementAndGet() <= 0) {
                        counter.set(0)
                    }
                }
                if (lazyHooks.containsKey(entry.id) && runtimes.containsKey(entry.id)) {
                    scheduleIdleReaperIfNeeded()
                }
            }
        }
    }

    fun reapIdleRuntimes(now: Long = clockMs()): Int {
        if (closed.get() || idleTimeoutMs <= 0L) return 0
        var reaped = 0
        for (id in lazyHooks.keys.toList()) {
            val candidate = runtimes[id] ?: continue
            if ((inFlightHooks[id]?.get() ?: 0) > 0) continue
            val lastUsed = lastUsedAtMs[id] ?: 0L
            if (now - lastUsed < idleTimeoutMs) continue
            synchronized(startLockFor(id)) {
                if (closed.get()) return@synchronized
                val live = runtimes[id] ?: return@synchronized
                val inFlight = inFlightHooks[id]?.get() ?: 0
                val currentLastUsed = lastUsedAtMs[id] ?: 0L
                if (live === candidate && inFlight == 0 && now - currentLastUsed >= idleTimeoutMs) {
                    stopRuntime(id)
                    store.recordLog(id, "unloaded after idle timeout")
                    reaped++
                }
            }
        }
        return reaped
    }

    fun stopRuntime(extensionId: String) {
        runningSha.remove(extensionId)
        lastUsedAtMs.remove(extensionId)
        runtimes.remove(extensionId)?.close()
        hookDispatcher.forget(extensionId)
    }

    fun unregisterRuntime(extensionId: String) {
        lazyHooks.remove(extensionId)
        inFlightHooks.remove(extensionId)
        stopRuntime(extensionId)
    }

    fun closeAll(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        synchronized(reaperLock) {
            idleReaperJob?.cancel()
            idleReaperJob = null
        }
        lazyHooks.clear()
        inFlightHooks.clear()
        runtimes.keys.toList().forEach(::stopRuntime)
        return true
    }

    private fun loadAndVerifyPackage(entry: DesktopInstalledExtension): ExtensionPackage? {
        val pkg = store.loadPackage(entry.id)
        if (pkg == null) {
            disableWithReason(entry.id, "Package file is missing")
            return null
        }
        try {
            DesktopBuiltinExtensions.verify(pkg)
        } catch (e: ExtensionException) {
            disableWithReason(entry.id, e.message ?: "Publisher signature verification failed")
            return null
        }
        if (pkg.sha256 != entry.sha256) {
            disableWithReason(entry.id, "Package digest mismatch on disk")
            return null
        }
        return pkg
    }

    private fun startRuntimeLocked(
        entry: DesktopInstalledExtension,
        pkg: ExtensionPackage,
    ): ExtensionRuntime? {
        stopRuntime(entry.id)
        var runtime = ExtensionRuntime(pkg.manifest, pkg.script, sandboxHost, entry.granted)
        return try {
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
                return null
            }
            runtimes[entry.id] = runtime
            runningSha[entry.id] = entry.sha256
            lastUsedAtMs[entry.id] = clockMs()
            hookDispatcher.markLive(entry.id)
            refreshBatcher.request()
            store.recordLog(entry.id, "loaded ${pkg.manifest.version}")
            runtime
        } catch (e: Exception) {
            runtime.close()
            disableWithReason(entry.id, "Failed to load: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private fun scheduleIdleReaperIfNeeded() {
        if (closed.get() || idleTimeoutMs <= 0L) return
        if (lazyHooks.keys.none { runtimes.containsKey(it) }) return
        synchronized(reaperLock) {
            if (closed.get() || idleReaperJob?.isActive == true) return
            idleReaperJob = scope.launch {
                while (!closed.get()) {
                    val delayMs = synchronized(reaperLock) {
                        val next = nextReapDelayMs()
                        if (next == null) {
                            idleReaperJob = null
                        }
                        next
                    } ?: break
                    delay(delayMs)
                    reapIdleRuntimes()
                }
            }
        }
    }

    private fun nextReapDelayMs(): Long? {
        if (idleTimeoutMs <= 0L) return null
        val now = clockMs()
        var minRemaining = Long.MAX_VALUE
        for (id in lazyHooks.keys) {
            if (!runtimes.containsKey(id)) continue
            val inFlight = (inFlightHooks[id]?.get() ?: 0) > 0
            val lastUsed = lastUsedAtMs[id] ?: now
            val remaining = if (inFlight) idleTimeoutMs else (lastUsed + idleTimeoutMs) - now
            if (remaining < minRemaining) {
                minRemaining = remaining
            }
        }
        if (minRemaining == Long.MAX_VALUE) return null
        val maxStep = idleTimeoutMs.coerceAtMost(MAX_REAPER_POLL_MS)
        return minRemaining.coerceIn(MIN_REAPER_DELAY_MS, maxStep)
    }

    fun orderedProviders(hook: Hook, preferredOrder: List<String>): List<Pair<String, ExtensionRuntime>> {
        val ids = when (hook) {
            Hook.AUDIO_SOURCE -> applyUserOrder(provided.audio, preferredOrder)
            Hook.DOWNLOAD_SOURCE -> applyUserOrder(provided.download, preferredOrder)
            Hook.LYRICS -> applyUserOrder(provided.lyrics, preferredOrder)
            Hook.LYRICS_ROMANIZE -> provided.romanize
            else -> emptyList()
        }
        return ids.mapNotNull { activeRuntimePair(it, hook) }
    }

    fun activeRuntimePair(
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

    fun applyUserOrder(ids: List<String>, order: List<String>): List<String> =
        if (order.isEmpty()) ids else ids.sortedBy { id -> order.indexOf(id).let { if (it >= 0) it else Int.MAX_VALUE } }

    fun resolveExtensionId(idOrShort: String): String =
        if (idOrShort in DesktopBuiltinExtensions.SOURCES) DesktopBuiltinExtensions.id(idOrShort)
        else idOrShort.removePrefix("ext:")

    private fun handleScriptFailure(extensionId: String, message: String) {
        store.setError(extensionId, message)
        if (hookDispatcher.recordFailureAndCheckDisable(extensionId)) {
            disableWithReason(extensionId, "Failed 3 times in a row: $message")
        } else {
            store.publishRecords()
        }
    }

    private fun disableWithReason(extensionId: String, reason: String) {
        unregisterRuntime(extensionId)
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

    private fun isProviding(entry: DesktopInstalledExtension, hook: Hook): Boolean {
        if (!entry.enabled || hookDispatcher.isInactive(entry.id)) return false
        val live = runtimes[entry.id]
        if (live != null) return live.provides(hook)
        return lazyHooks[entry.id]?.contains(hook) == true
    }

    companion object {
        private const val SLOW_LOAD_MS = 10_000L
        const val DEFAULT_IDLE_TIMEOUT_MS = 180_000L
        private const val MIN_REAPER_DELAY_MS = 25L
        private const val MAX_REAPER_POLL_MS = 30_000L

        private val LAZY_PRIMARY_ACTIONS = setOf(
            Action.LYRICS_PROVIDE,
            Action.LYRICS_ROMANIZE,
        )

        private val LAZY_ALLOWED_ACTIONS = setOf(
            Action.LYRICS_PROVIDE,
            Action.LYRICS_ROMANIZE,
            Action.NETWORK,
            Action.SPOTIFY_CATALOG,
            Action.STORAGE,
        )

        internal fun isLazyEligible(manifest: Manifest): Boolean {
            if (manifest.ui != null || manifest.provider != null || manifest.settings.isNotEmpty()) {
                return false
            }
            val declared = manifest.declared()
            if (declared.isEmpty()) return false
            val actions = declared.map { Action.of(it.name) ?: return false }.toSet()
            return actions.any { it in LAZY_PRIMARY_ACTIONS } && actions.all { it in LAZY_ALLOWED_ACTIONS }
        }

        internal fun declaredLazyHooks(manifest: Manifest, grantedKeys: Set<String>): Set<Hook> {
            val migrated = Action.migrateGranted(grantedKeys)
            val declared = manifest.actionSet()
            return buildSet {
                if (Action.LYRICS_PROVIDE in declared && Action.LYRICS_PROVIDE.key in migrated) {
                    add(Hook.LYRICS)
                }
                if (Action.LYRICS_ROMANIZE in declared && Action.LYRICS_ROMANIZE.key in migrated) {
                    add(Hook.LYRICS_ROMANIZE)
                }
            }
        }
    }
}
