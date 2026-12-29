package com.music.spotui.extensions

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionStatus
import app.myspoti.extensions.Hook
import app.myspoti.extensions.HookBudgets
import app.myspoti.extensions.StatusBook
import app.myspoti.host.android.AppLog
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Extension `status` health probing, in-flight call tracking, and network / `online` event delivery.
 */
internal object ExtensionsProbe {
    private const val ONLINE_MS = HookBudgets.ONLINE
    private const val STATUS_MS = HookBudgets.STATUS
    internal const val STATUS_EVERY_MS = 5 * 60_000L

    private val probing = ConcurrentHashMap<String, Deferred<Unit>>()
    internal val health = StatusBook()
    /** Active hook calls per extension: a probe would wait behind them, so it is skipped. */
    internal val busy = ConcurrentHashMap<String, Int>()

    @Volatile
    private var networkLost = false

    fun statusOf(id: String): ExtensionStatus? = health.last(id)

    fun forget(id: String) {
        health.forget(id)
        Extensions._statuses.value = health.inactiveNow()
    }

    /** Auth, settings and online events can change credentials; drop any stale inactive probe. */
    suspend fun recheckAfterEvent(id: String, rt: ExtensionRuntime) {
        probing[id]?.join()
        if (Extensions.runtimes[id] !== rt) return
        forget(id)
        probe(id, rt)
    }

    suspend fun probe(id: String, rt: ExtensionRuntime) {
        if ((busy[id] ?: 0) > 0) return
        val mine = Extensions.scope.async(start = CoroutineStart.LAZY) { probeNow(id, rt) }
        val running = probing.putIfAbsent(id, mine)
        if (running != null) {
            mine.cancel()
            running.join()
            return
        }
        mine.invokeOnCompletion { probing.remove(id, mine) }
        mine.await()
    }

    private suspend fun probeNow(id: String, rt: ExtensionRuntime) {
        val t0 = System.currentTimeMillis()
        val s = runInterruptible(Dispatchers.IO) { ExtensionStatus.probe(rt, STATUS_MS) }
        if (Extensions.runtimes[id] !== rt) return
        val ms = System.currentTimeMillis() - t0
        val changed = health.record(id, s)
        if (changed && s.live) Extensions.misses.clear()
        if (changed) ExtensionsSourceOrder.refreshProvided()
        if (changed) {
            ExtensionsStore.log(
                id,
                when (s.state) {
                    "live" -> "status: live${s.detail?.let { " ($it)" } ?: ""} in $ms ms"
                    "inactive" -> "status: inactive: ${s.detail ?: "no detail"} in $ms ms"
                    else -> "status: no answer (${s.detail ?: "no detail"}) in $ms ms, still used"
                },
            )
        }
        Extensions._statuses.value = health.inactiveNow()
    }

    fun probeAll() {
        val entries = Extensions.runtimes.entries.toList()
        if (entries.isEmpty()) return
        Extensions.scope.launch {
            Extensions.providedBatcher.suspendBatch {
                ExtensionStartup.runBounded(entries) { (id, rt) -> probe(id, rt) }
            }
        }
    }

    suspend fun probeStale(hook: Hook) {
        val due = Extensions._registry.value.extensions.mapNotNull { e ->
            Extensions.runtimes[e.id]?.takeIf {
                e.enabled && it.provides(hook) && health.last(e.id) != null && health.stale(e.id, STATUS_EVERY_MS)
            }?.let { e.id to it }
        }
        if (due.isEmpty()) return
        val (wait, behind) = due.partition { (id, _) -> health.inactive(id) }
        behind.forEach { (id, rt) -> Extensions.scope.launch { probe(id, rt) } }
        if (wait.isEmpty()) return
        withTimeoutOrNull(STATUS_MS + 500) {
            coroutineScope { wait.map { (id, rt) -> async { probe(id, rt) } }.forEach { it.await() } }
        }
    }

    // ── Network & `online` markers ──

    private fun isOnline(): Boolean {
        val cm = Extensions.ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun onlineMarker(id: String) = File(Extensions.dir, "$id/online")

    fun askOnline(id: String) {
        runCatching { onlineMarker(id).apply { parentFile?.mkdirs() }.createNewFile() }
        if (isOnline()) deliverOnline(id)
    }

    fun deliverOnlineIfPending(id: String) {
        if (onlineMarker(id).exists() && isOnline()) deliverOnline(id)
    }

    private fun deliverOnline(id: String) {
        val rt = Extensions.runtimes[id] ?: return
        if (!onlineMarker(id).delete()) return
        Extensions.scope.launch { ExtensionsLifecycle.emitEvent(id, rt, ExtensionRuntime.EVENT_ONLINE, "{}", ONLINE_MS, recheck = true) }
    }

    fun watchNetwork() {
        val cm = Extensions.ctx.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
                    Extensions.runtimes.keys.forEach(::deliverOnline)
                    if (networkLost) {
                        networkLost = false
                        probeAll()
                    }
                }

                override fun onLost(network: Network) {
                    networkLost = true
                }
            })
        }.onFailure { AppLog.d("ext: no network callback: ${it.message}") }
    }
}
