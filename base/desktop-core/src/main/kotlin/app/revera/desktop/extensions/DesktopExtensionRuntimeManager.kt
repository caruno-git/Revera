/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.Action
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionTimeout
import app.myspoti.extensions.Hook
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CoroutineDispatcher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages live Rhino [ExtensionRuntime] instances, per-extension startup locks, capability
 * snapshots, failure auto-disable policies, and hook dispatch for [DesktopExtensionHostImpl].
 */
internal class DesktopExtensionRuntimeManager(
    private val store: DesktopExtensionStore,
    private val sandboxHost: DesktopSandboxHostAdapter,
    dispatcher: CoroutineDispatcher,
    debugMonitor: DesktopDebugMonitorImpl?,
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

    fun providedAudio(): List<String> = provided.audio

    fun providedDownload(): List<String> = provided.download

    fun providedLyrics(): List<String> = provided.lyrics

    fun hasRomanizer(): Boolean = provided.romanize.isNotEmpty()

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

    fun startRuntime(asked: DesktopInstalledExtension) {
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

    fun stopRuntime(extensionId: String) {
        runningSha.remove(extensionId)
        runtimes.remove(extensionId)?.close()
        hookDispatcher.forget(extensionId)
    }

    fun closeAll(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        runtimes.keys.toList().forEach(::stopRuntime)
        return true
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

    companion object {
        private const val SLOW_LOAD_MS = 10_000L
    }
}
