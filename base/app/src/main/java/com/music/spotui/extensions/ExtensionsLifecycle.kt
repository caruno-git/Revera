package com.music.spotui.extensions

import android.app.Application
import android.widget.Toast
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.Area
import app.myspoti.extensions.AuthResult
import app.myspoti.extensions.Clash
import app.myspoti.extensions.Conflicts
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionTimeout
import app.myspoti.extensions.Manifest
import app.myspoti.extensions.Origin
import app.myspoti.extensions.Setting
import app.myspoti.extensions.Snapshot
import app.myspoti.host.android.AppLog
import com.music.spotui.data.preferences.ExtensionNetworkPref
import com.music.spotui.data.preferences.GeniusPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Extension initialization, install/uninstall, enable/disable, sandbox lifecycle
 * (`start`/`stop`/`disable`), and auth/profile transitions for [Extensions].
 */
internal object ExtensionsLifecycle {
    private const val SLOW_LOAD_MS = 10_000L

    private val failures = FailureCounter()
    private val runningSha = ConcurrentHashMap<String, String>()
    private val startLocks = ConcurrentHashMap<String, Any>()

    fun init(application: Application) {
        if (Extensions.isReady) return
        ExtensionNetworkPref.init(application)
        Extensions.ctx = application
        BuiltinExtensions.initialize(application)
        Extensions.dir = File(application.filesDir, "extensions")
        Extensions._registry.value = Registry.read(File(Extensions.dir, "registry.json")).let { r ->
            if (r.extensions.none { e -> e.rawGrants.any { it.tooBroad } }) r
            else r.extensions.fold(r) { acc, e ->
                if (e.rawGrants.any { it.tooBroad }) acc.put(e.copy(rawGrants = e.rawGrants.filterNot { it.tooBroad })) else acc
            }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            Extensions.guard.state.collect { if (it.isEmpty()) Extensions.blocksTick.value++ }
        }
        Extensions.scope.launch {
            File(Extensions.dir, "inbox").takeIf { it.exists() }?.deleteRecursively()
            BuiltinExtensions.installBundled()
            ProviderExtensions.refreshAllSessions(Extensions.ctx)
            ExtensionUpdates.readCachedBlocks()
            ExtensionStartup.startAll(
                extensions = Extensions._registry.value.extensions,
                batcher = Extensions.providedBatcher,
                startOne = { start(it, probe = false) },
                onAudioReady = { Extensions.audioStarted.complete(Unit) },
                onBuiltinsReady = { Extensions.builtinsStarted.complete(Unit) },
                onAllReady = { Extensions.started.complete(Unit) },
            )
            ExtensionsProbe.probeAll()
            ExtensionUpdates.daily()
        }
        ExtensionsEventWatchers.startAll()
        ExtensionsProbe.watchNetwork()
        ExtensionLook.watch()
        ExtensionsSourceOrder.watchProvided()
    }

    fun plan(p: ExtensionPackage): InstallPlan {
        val installed = Extensions._registry.value.find(p.manifest.id)
        return InstallPlan.of(p.manifest, installed, installed?.let { it.accepted?.toManifest() ?: ExtensionsStore.manifest(it.id) })
    }

    fun clashes(m: Manifest): List<Clash> = Extensions._registry.value.let { r ->
        val enabled = r.byPriority(Area.PLAYBACK.key, r.extensions.filter { it.enabled && it.id != m.id }) { it.id }
            .mapNotNull { ExtensionsStore.manifest(it.id) }
        Conflicts.clashes(m, enabled, r.active)
    }

    suspend fun install(
        zip: ByteArray,
        supplied: ExtensionPackage,
        granted: Set<String>,
        source: String,
        clashes: List<Clash> = emptyList(),
        keepNew: (Clash) -> Boolean = { true },
        noticeAccepted: Boolean = true,
        origin: Origin? = null,
        accepted: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        val p = ExtensionPackage.read(zip)
        if (p.sha256 != supplied.sha256 || p.manifest.id != supplied.manifest.id) {
            throw ExtensionException("package changed before installation")
        }
        BuiltinExtensions.verify(p)
        val id = p.manifest.id
        ExtensionUpdates.blocked(id, p.sha256)?.let {
            throw ExtensionException("blocked by Revera: ${it.reason.ifBlank { "no reason given" }}")
        }
        val (e, before) = synchronized(startLocks.getOrPut(id) { Any() }) {
            val before = Extensions._registry.value.find(id)
            if (BuiltinExtensions.contains(id) && before != null && p.sha256 != before.sha256 && p.manifest.versionCode <= before.versionCode) {
                throw ExtensionException("built-in updates need a higher version code")
            }
            val beforeManifest = before?.let { ExtensionsStore.manifest(id) }
            stop(id)
            val folder = File(Extensions.dir, id).apply { mkdirs() }
            val current = File(folder, "package.zip")
            if (before != null && current.isFile && before.sha256 != p.sha256) {
                current.copyTo(File(folder, "previous.zip"), overwrite = true)
            }
            ExtensionsStore.writeBytesAtomically(current, zip)
            File(folder, "staging.zip").delete()
            Extensions.packages[id] = p
            var startOff = false
            ExtensionsStore.update { r ->
                val (settled, off) = Clashes.apply(r, id, clashes, keepNew)
                startOff = off
                settled.copy(noticeAccepted = if (noticeAccepted) settled.noticeAccepted + id else settled.noticeAccepted)
            }
            clashes.filter { keepNew(it) && it.kind != Clash.Kind.EXCLUSIVE }.forEach {
                stop(it.otherId)
                ExtensionsStore.log(it.otherId, "turned off: replaced by $id")
            }
            val effectiveOrigin = origin ?: before?.origin
            val e = InstalledExtension(
                id = id, name = p.manifest.name, version = p.manifest.version, versionCode = p.manifest.versionCode,
                author = p.manifest.author, sha256 = p.sha256, granted = granted,
                enabled = !startOff && (before?.enabled ?: true),
                disabledReason = if (startOff) "kept the extension it conflicts with" else null,
                installedAt = before?.installedAt ?: System.currentTimeMillis(), source = source,
                origin = effectiveOrigin,
                accepted = if (accepted) Snapshot.of(p.manifest, effectiveOrigin?.repo, p.script, effectiveOrigin)
                else before?.accepted ?: beforeManifest?.let { Snapshot.of(it, before.origin?.repo) },
                previous = if (before != null && before.sha256 != p.sha256) {
                    KeptVersion(before.version, before.versionCode, before.sha256, before.origin)
                } else before?.previous,
                declinedVersionCode = before?.declinedVersionCode ?: 0,
                lastCheck = before?.lastCheck ?: 0,
                rawGrants = (before?.rawGrants.orEmpty() +
                    if (Action.SPOTIFY_RAW.key in granted) p.manifest.declaredWrites() else emptyList()).distinct(),
            )
            ExtensionsStore.update { r -> r.put(e).let { if (before == null) it.firstOnInstall(id, p.manifest) else it } }
            e to before
        }
        failures.reset(id)
        clearError(id)
        ExtensionsStore.log(
            id,
            if (before == null) "installed ${p.manifest.version} from $source" else "updated ${before.version} → ${p.manifest.version}",
        )
        start(e)
        if (before == null) {
            p.manifest.welcome?.takeIf { p.manifest.problems().isEmpty() }?.let { Extensions.welcome.value = id to it }
        }
    }

    suspend fun uninstall(id: String) = withContext(Dispatchers.IO) {
        if (BuiltinExtensions.contains(id)) {
            setEnabled(id, false).join()
            return@withContext
        }
        stop(id)
        ExtensionsStore.update { it.remove(id) }
        ExtensionsStore.forgetExtension(id)
        clearError(id)
        runningSha.remove(id)
        ExtensionAudio.forgetAll()
        ExtensionAuth.forget(id)
        ExtensionAttestation.reset(id)
        File(Extensions.dir, id).deleteRecursively()
        AppLog.d("ext $id: uninstalled")
    }

    fun setEnabled(
        id: String,
        on: Boolean,
        clashes: List<Clash> = emptyList(),
        keepNew: (Clash) -> Boolean = { true },
    ): Job = Extensions.scope.launch {
        val e = Extensions._registry.value.find(id) ?: return@launch
        if (on) {
            ExtensionUpdates.blocked(id, e.sha256)?.let {
                disable(id, "blocked by Revera: ${it.reason.ifBlank { "no reason given" }}")
                return@launch
            }
            if (Clashes.apply(Extensions._registry.value, id, clashes, keepNew).second) return@launch
            ExtensionsStore.update { Clashes.apply(it, id, clashes, keepNew).first }
            clashes.filter { keepNew(it) && it.kind != Clash.Kind.EXCLUSIVE }.forEach {
                stop(it.otherId)
                ExtensionsStore.log(it.otherId, "turned off: replaced by $id")
            }
            ExtensionsEventWatchers.resumePlayback(id)
            val now = e.copy(enabled = true, disabledReason = null)
            ExtensionsStore.update { it.put(now) }
            failures.reset(id)
            clearError(id)
            start(now)
        } else {
            stop(id)
            ExtensionsStore.update { it.put(e.copy(enabled = false)) }
            ExtensionsStore.log(id, "turned off")
        }
        if (id == BuiltinExtensions.id("genius") && GeniusPref.on != on) GeniusPref.set(Extensions.ctx, on)
        if (ExtensionsStore.manifest(id)?.provider != null) ProviderExtensions.onToggle(Extensions.ctx, id, on)
    }

    suspend fun acceptAll(id: String) = withContext(Dispatchers.IO) {
        val e = Extensions._registry.value.find(id) ?: return@withContext
        val m = ExtensionsStore.manifest(id) ?: return@withContext
        ExtensionsStore.update { it.put(e.copy(granted = Grants.keys(m), disabledReason = null)) }
        ExtensionsStore.log(id, "accepted all its actions")
    }

    // ── Sandboxes ──

    fun start(asked: InstalledExtension, probe: Boolean = true) {
        synchronized(startLocks.getOrPut(asked.id) { Any() }) {
            val e = Extensions._registry.value.find(asked.id) ?: return@synchronized
            if (!e.enabled) return@synchronized
            if (Extensions.runtimes.containsKey(e.id)) {
                if (runningSha[e.id] == e.sha256) return@synchronized else stop(e.id)
            }
            val p = ExtensionsStore.pkg(e.id) ?: run { disable(e.id, "its package is missing"); return@synchronized }
            try {
                BuiltinExtensions.verify(p)
            } catch (ex: ExtensionException) {
                disable(e.id, ex.message ?: "publisher verification failed")
                return@synchronized
            }
            if (p.sha256 != e.sha256) { disable(e.id, "its package changed on the phone"); return@synchronized }
            ExtensionUpdates.blocked(e.id, e.sha256)?.let {
                disable(e.id, "blocked by Revera: ${it.reason.ifBlank { "no reason given" }}")
                return@synchronized
            }
            if (Grants.refused(e, p.manifest).isNotEmpty()) {
                disable(e.id, "it waits for your OK on its page")
                return@synchronized
            }
            var rt = ExtensionRuntime(p.manifest, p.script, ExtensionsAndroidHost, e.granted)
            var startedOk = false
            try {
                try {
                    rt.start()
                } catch (_: ExtensionTimeout) {
                    rt.close()
                    ExtensionsStore.log(e.id, "slow to load: trying once more")
                    rt = ExtensionRuntime(
                        p.manifest, p.script, ExtensionsAndroidHost, e.granted,
                        ExtensionRuntime.Limits(loadMs = SLOW_LOAD_MS),
                    )
                    rt.start()
                }
                val now = Extensions._registry.value.find(e.id)
                if (now == null || !now.enabled || now.sha256 != e.sha256) return@synchronized
                Extensions.runtimes[e.id] = rt
                runningSha[e.id] = e.sha256
                startedOk = true
                Extensions.misses.clear()
                ExtensionsSourceOrder.refreshProvided()
                ExtensionsStore.log(
                    e.id,
                    "loaded ${p.manifest.version} (granted: ${e.granted.sorted().joinToString().ifBlank { "nothing" }})",
                )
                ExtensionsProbe.deliverOnlineIfPending(e.id)
                if (probe) Extensions.scope.launch { ExtensionsProbe.probe(e.id, rt) }
            } catch (ex: Exception) {
                rt.close()
                disable(e.id, "did not load: ${ex.message ?: ex}")
            } finally {
                if (!startedOk) rt.close()
            }
        }
    }

    fun stop(id: String) {
        ExtensionsEventWatchers.mirrorGone(id)
        runningSha.remove(id)
        Extensions.runtimes.remove(id)?.close()
        ExtensionAuth.cancel(id)
        ExtensionConfirm.cancel(id)
        ExtensionsProbe.forget(id)
        ExtensionsHookRouter.forgetCooldown(id)
        ExtensionsHookRouter.dismissSignIn(id)
        Extensions.misses.clear()
        ExtensionsSourceOrder.refreshProvided()
    }

    fun succeeded(id: String) = failures.succeeded(id)

    fun failed(id: String, message: String) {
        setError(id, message)
        if (failures.failed(id)) disable(id, "failed 3 times in a row: $message")
    }

    fun disable(id: String, reason: String) {
        stop(id)
        val e = Extensions._registry.value.find(id) ?: return
        ExtensionsStore.update { it.put(e.copy(enabled = false, disabledReason = reason)) }
        setError(id, reason)
        ExtensionsStore.log(id, "turned off: $reason")
        Extensions.main.post {
            Toast.makeText(
                Extensions.ctx,
                Extensions.ctx.getString(R.string.extension_turned_off, e.name, reason),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun setError(id: String, message: String) {
        Extensions._errors.value = Extensions._errors.value + (id to message)
    }

    private fun clearError(id: String) {
        Extensions._errors.value = Extensions._errors.value - id
    }

    suspend fun emitEvent(
        id: String,
        rt: ExtensionRuntime,
        event: String,
        json: String,
        timeoutMs: Long,
        recheck: Boolean = false,
    ) {
        try {
            runInterruptible(Dispatchers.IO) { rt.emit(event, json, timeoutMs) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(id, e.toString())
            return
        }
        if (recheck) ExtensionsProbe.recheckAfterEvent(id, rt)
    }

    fun authDone(id: String, result: AuthResult) {
        val rt = Extensions.runtimes[id] ?: return
        ExtensionsStore.log(id, "sign-in ${result.id}: ${if (result.url != null) "reached the callback" else result.error}")
        if (result.url != null) ExtensionsHookRouter.dismissSignIn(id)
        val json = Json.encodeToString(AuthResult.serializer(), result)
        Extensions.scope.launch { emitEvent(id, rt, ExtensionRuntime.EVENT_AUTH, json, Extensions.AUTH_MS, recheck = true) }
    }

    fun profileChanged() {
        if (!Extensions.isReady) return
        Extensions._registry.value.extensions.filter { it.enabled }.forEach { e ->
            val keys = ExtensionsStore.settingsOf(e.id).all().keys.map(Setting::baseKey).distinct()
            if (keys.isNotEmpty()) {
                Extensions.scope.launch { keys.forEach { ExtensionsStore.sendSetting(e.id, it, pressed = false) } }
            }
            ExtensionsProbe.health.forget(e.id)
            Extensions.runtimes[e.id]?.let { rt -> Extensions.scope.launch { ExtensionsProbe.probe(e.id, rt) } }
        }
        Extensions._statuses.value = ExtensionsProbe.health.inactiveNow()
        ExtensionsSourceOrder.refreshProvided()
    }
}
