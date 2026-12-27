package app.myspoti.wear

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import app.myspoti.pass.PassInvite
import app.myspoti.pass.PassLink
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Direct Wi-Fi transport to the phone ([PassLink]) when the Wearable Data Layer is unavailable.
 * Keeps the shared link secret/address cached across [PhoneLink] instances and rediscovers the
 * phone via DNS-SD (`_revera._tcp`) when its LAN address changes.
 */
internal class WearLanTransport(
    private val context: Context,
    private val store: WatchStore,
) {
    private class LanLink(
        val json: JsonObject,
        val secret: ByteArray,
        val port: Int,
        val id: String,
        val host: String,
        val rawJson: String,
    )

    /** Persists updated Wi-Fi link credentials received inside a session payload from the phone. */
    fun updateFromSession(read: JsonObject) {
        val lanSecret = read.text("lanSecret")
        if (lanSecret.isBlank()) return
        val lanRaw = JsonObject(
            mapOf(
                "secret" to JsonPrimitive(lanSecret),
                "port" to JsonPrimitive(read.text("lanPort")),
                "id" to (read["lanId"] ?: JsonPrimitive("")),
                "host" to (read["lanHost"] ?: JsonPrimitive("")),
            ),
        ).toString()
        if (cachedLink?.rawJson != lanRaw) {
            store.putSecret(LINK, lanRaw)
            cachedLink = parseLanLink(lanRaw)
        }
    }

    /** Sends [path]/[body] to the phone over Wi-Fi: last known address first, then NSD discovery. */
    suspend fun ask(path: String, body: String): String = withContext(Dispatchers.IO) {
        val link = cachedLink ?: store.secret(LINK)?.let(::parseLanLink)?.also { cachedLink = it }
            ?: throw IllegalStateException("no Wi-Fi link yet")
        fun at(host: String, port: Int): String = PassLink.ask(host, port, link.secret, path, body).also {
            if (it.startsWith("error:")) throw IllegalStateException(it.removePrefix("error:").trim())
        }
        val last = link.host
        if (last.isNotBlank() && PassInvite.isPrivate(last) && link.port > 0) {
            wearCatchNonCancel { at(last, link.port) }.getOrNull()?.let { return@withContext it }
        }
        val found = find(link.id) ?: throw IllegalStateException("the phone is not on this network")
        val updatedRaw = JsonObject(
            link.json + mapOf(
                "host" to JsonPrimitive(found.first),
                "port" to JsonPrimitive(found.second.toString()),
            ),
        ).toString()
        if (updatedRaw != link.rawJson) {
            store.putSecret(LINK, updatedRaw)
            cachedLink = parseLanLink(updatedRaw)
        }
        at(found.first, found.second)
    }

    /** The phone's announce on this network (`Revera-<id>` / `Orpheon-<id>`): address and port, or null. */
    private suspend fun find(id: String): Pair<String, Int>? {
        if (id.isBlank()) return null
        val nsd = context.getSystemService(NsdManager::class.java) ?: return null
        val stopped = AtomicBoolean(false)
        val resolved = AtomicBoolean(false)
        var activeListener: NsdManager.DiscoveryListener? = null
        val infoCallbacks = CopyOnWriteArrayList<Any>()
        fun stopDiscovery() {
            if (stopped.compareAndSet(false, true)) {
                activeListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    unregisterCallbacksApi34(nsd, infoCallbacks)
                }
            }
        }
        return try {
            withTimeoutOrNull(FIND_MS) {
                suspendCancellableCoroutine { cont ->
                    fun finish(result: Pair<String, Int>?) {
                        if (resolved.compareAndSet(false, true) && cont.isActive) {
                            stopDiscovery()
                            cont.resume(result)
                        }
                    }
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onServiceFound(info: NsdServiceInfo) {
                            if (info.serviceName != "Revera-$id" && info.serviceName != "Orpheon-$id") return
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                resolveApi34(nsd, info, infoCallbacks) { host, port -> finish(host to port) }
                            } else {
                                resolveLegacy(nsd, info) { host, port -> finish(host to port) }
                            }
                        }

                        override fun onDiscoveryStarted(type: String) = Unit
                        override fun onDiscoveryStopped(type: String) = Unit
                        override fun onServiceLost(info: NsdServiceInfo) = Unit
                        override fun onStartDiscoveryFailed(type: String, code: Int) = finish(null)
                        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
                    }
                    activeListener = listener
                    runCatching {
                        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
                    }.onFailure {
                        finish(null)
                    }
                    cont.invokeOnCancellation { stopDiscovery() }
                }
            }
        } finally {
            stopDiscovery()
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun resolveApi34(
        nsd: NsdManager,
        info: NsdServiceInfo,
        callbacks: CopyOnWriteArrayList<Any>,
        onResolved: (String, Int) -> Unit,
    ) {
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                val host = pickPrivateHost(serviceInfo.hostAddresses) ?: return
                if (serviceInfo.port > 0) onResolved(host, serviceInfo.port)
            }

            override fun onServiceLost() = Unit
            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        callbacks.add(callback)
        runCatching {
            nsd.registerServiceInfoCallback(info, Executor { it.run() }, callback)
        }.onFailure {
            callbacks.remove(callback)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterCallbacksApi34(nsd: NsdManager, callbacks: CopyOnWriteArrayList<Any>) {
        for (cb in callbacks) {
            val typed = cb as? NsdManager.ServiceInfoCallback ?: continue
            runCatching { nsd.unregisterServiceInfoCallback(typed) }
        }
        callbacks.clear()
    }

    private fun resolveLegacy(
        nsd: NsdManager,
        info: NsdServiceInfo,
        onResolved: (String, Int) -> Unit,
    ) {
        runCatching {
            nsd.resolveService(
                info,
                object : NsdManager.ResolveListener {
                    override fun onServiceResolved(r: NsdServiceInfo) {
                        val host = r.host?.hostAddress ?: return
                        if (PassInvite.isPrivate(host) && r.port > 0) onResolved(host, r.port)
                    }

                    override fun onResolveFailed(r: NsdServiceInfo, code: Int) = Unit
                },
            )
        }
    }

    private fun pickPrivateHost(addresses: List<InetAddress>): String? {
        var fallback: String? = null
        for (addr in addresses) {
            val host = addr.hostAddress ?: continue
            if (!PassInvite.isPrivate(host)) continue
            if (addr is Inet4Address) return host
            if (fallback == null) fallback = host
        }
        return fallback
    }

    private fun parseLanLink(raw: String): LanLink? = runCatching {
        val obj = Json.parseToJsonElement(raw).jsonObject
        val secretText = obj.text("secret")
        if (secretText.isBlank()) return@runCatching null
        LanLink(
            json = obj,
            secret = Base64.getUrlDecoder().decode(secretText),
            port = obj.text("port").toIntOrNull() ?: 0,
            id = obj.text("id"),
            host = obj.text("host"),
            rawJson = raw,
        )
    }.getOrNull()

    private fun JsonObject.text(key: String): String = this[key]?.jsonPrimitive?.content.orEmpty()

    private companion object {
        const val LINK = "link"
        const val SERVICE_TYPE = "_revera._tcp"
        const val FIND_MS = 5_000L
        @Volatile var cachedLink: LanLink? = null
    }
}
