package com.music.spotui.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Default route availability, including Wi-Fi whose router has lost internet access. */
object NetworkStatus {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client by lazy {
        okhttp3.OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).build()
    }
    private val reachability = InternetReachability(scope, ::probe)
    val available get() = reachability.available
    val checking: Boolean get() = initialized && available.value == null
    @Volatile private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        fun update(network: Network? = cm.activeNetwork, caps: NetworkCapabilities? = cm.getNetworkCapabilities(network)) {
            reachability.update(network,
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true)
        }
        update()
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                // Android delivers capabilities immediately after onAvailable; querying here races it.
                override fun onAvailable(network: Network) = Unit
                override fun onLost(network: Network) = update()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (network == cm.activeNetwork) update(network, caps)
                }
            })
        }
        initialized = true
    }

    /** Unknown lasts at most three seconds; it must not skip streamed queue entries as offline. */
    fun isOnline(context: Context): Boolean {
        if (DataSaver.active) return false
        if (initialized) return available.value != false
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    suspend fun awaitOnline(): Boolean = !DataSaver.active && (!initialized || available.first { it != null } == true)

    /** Stop a screen's request as soon as the default connection is lost. */
    suspend fun <T> read(block: suspend () -> T): T {
        if (DataSaver.active) throw NoInternetConnection()
        return if (initialized) reachability.read(block) else block()
    }

    private suspend fun probe(): Boolean {
        if (DataSaver.active) return false
        // Either music service answering over TLS proves the route works even when Android's
        // validation endpoint is blocked by a VPN. No cookies, credentials or response body.
        return coroutineScope {
            val answers = Channel<Boolean>(2)
            val jobs = listOf("https://open.spotify.com/", "https://music.youtube.com/").map { url ->
                launch { answers.send(reachable(url)) }
            }
            try {
                repeat(2) { if (answers.receive()) return@coroutineScope true }
                false
            } finally { jobs.forEach { it.cancel() }; answers.close() }
        }
    }

    private suspend fun reachable(url: String): Boolean = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).head().build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { continuation.resume(false) }
            override fun onResponse(call: Call, response: Response) {
                response.use { continuation.resume(it.code in 200..499) }
            }
        })
    }
}
