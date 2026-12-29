package com.music.spotui.connect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import app.myspoti.host.android.AppLog
import app.myspoti.spotify.bridge.LogMask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** A Spotify Connect device found on the network, with what it said on its ZeroConf port. */
data class LanDevice(val service: String, val host: InetAddress, val port: Int, val cpath: String, val info: ZeroconfInfo)

/**
 * Finds the Spotify Connect devices of the local network (mDNS `_spotify-connect._tcp` through
 * NsdManager, which needs no permission; from targetSdk 37 on, Android asks ACCESS_LOCAL_NETWORK
 * for the connections to those addresses, implicitly granted below that), while the device picker is open. The Web Player only
 * lists the devices already logged in to the account; the Spotify app also looks on the network
 * and logs a speaker in when it is tapped. Each device found is asked `getInfo` once.
 */
object LanDiscovery {
    /** The devices that answered, newest last (main thread). */
    val devices = mutableStateListOf<LanDevice>()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nsd: NsdManager? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private var users = 0
    /** Before Android 14 NsdManager resolves one service at a time: the others wait here. */
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    @Volatile private var resolveGen = 0
    private var resolveTimeout: Runnable? = null
    private const val RESOLVE_MS = 5_000L
    private const val MIN_TIMEOUT_MS = 500
    private const val MAX_ANSWER = 64 * 1024

    /** Starts looking (each [start] wants one [stop]). Main thread. */
    fun start(context: Context) {
        if (users++ > 0) return
        val m = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: run { users = 0; return }
        nsd = m
        // Found anew each time: a device switched off since is not offered.
        devices.clear()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = log("looking for Spotify Connect devices")
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                main.post {
                    log("discovery failed to start (error $errorCode)")
                    if (listener === this) { listener = null; users = 0 }
                }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { waiting.addLast(info); next() }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { devices.removeAll { it.service == info.serviceName } }
            }
        }
        listener = l
        runCatching { m.discoverServices(Zeroconf.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { log("discovery not available: ${it.javaClass.simpleName}"); listener = null; users = 0 }
    }

    fun stop() {
        if (users == 0 || --users > 0) return
        listener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listener = null
        waiting.clear()
        resolveGen++
        resolveTimeout?.let(main::removeCallbacks)
        resolveTimeout = null
        resolving = false
    }

    private fun next() {
        if (resolving || listener == null) return
        val info = waiting.removeFirstOrNull() ?: return
        val m = nsd ?: return
        resolving = true
        val gen = ++resolveGen
        val timeout = Runnable {
            if (resolveGen == gen && resolving) {
                resolveTimeout = null
                resolving = false
                next()
            }
        }
        resolveTimeout = timeout
        main.postDelayed(timeout, RESOLVE_MS)
        val done = {
            main.post {
                if (resolveGen == gen && resolving) {
                    resolveTimeout?.let(main::removeCallbacks)
                    resolveTimeout = null
                    resolving = false
                    next()
                }
            }
            Unit
        }
        runCatching {
            m.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = done()
                override fun onServiceResolved(s: NsdServiceInfo) {
                    if (resolveGen == gen) found(s)
                    done()
                }
            })
        }.onFailure { done() }
    }

    private fun found(s: NsdServiceInfo) {
        val all = if (Build.VERSION.SDK_INT >= 34) s.hostAddresses else listOfNotNull(s.host)
        var fallbackHost: InetAddress? = null
        var ipv4Host: InetAddress? = null
        for (addr in all) {
            if (!Zeroconf.isLan(addr)) continue
            if (addr is Inet4Address) { ipv4Host = addr; break }
            if (fallbackHost == null) fallbackHost = addr
        }
        val host = ipv4Host ?: fallbackHost ?: return
        val cpath = s.attributes["CPath"]?.let { String(it, Charsets.UTF_8) }
        scope.launch {
            val info = try {
                getInfo(host, s.port, cpath)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (info == null) { log("a device on the network did not answer getInfo"); return@launch }
            // Brand, model and the kind of login only: no name, id or account.
            log("found ${info.brand.ifBlank { "?" }} ${info.model.ifBlank { "" }} (login ${info.tokenType.ifBlank { "?" }}, zeroconf ${info.version.ifBlank { "?" }}, " +
                "${if (info.activeUser.isBlank()) "no user" else "a user"} logged in, availability ${info.availability.ifBlank { "-" }}, " +
                "key ${if (info.publicKey == Zeroconf.INVALID_KEY) "INVALID" else if (info.publicKey.isBlank()) "none" else "valid"}, spotifyError ${info.spotifyError})")
            val d = LanDevice(s.serviceName, host, s.port, Zeroconf.path(cpath), info)
            main.post {
                val at = devices.indexOfFirst { it.info.deviceId == info.deviceId }
                if (at >= 0) devices[at] = d else devices += d
            }
        }
    }

    suspend fun getInfo(host: InetAddress, port: Int, cpath: String?): ZeroconfInfo? = withContext(Dispatchers.IO) {
        call(host, port, Zeroconf.infoRequest(host.hostAddress.orEmpty(), port, cpath))
            ?.takeIf { it.first == 200 }
            ?.let { Zeroconf.parseInfo(it.second) }
    }

    private class RawBuffer : ByteArrayOutputStream() {
        fun raw(): ByteArray = buf
        fun length(): Int = count
    }

    /**
     * One plain HTTP exchange with a LAN device. A socket, not OkHttp: the app does not allow cleartext
     * HTTP (`usesCleartextTraffic=false`), which is right for everything but a speaker's own port.
     */
    fun call(host: InetAddress, port: Int, request: ByteArray, timeoutMs: Int = 5_000): Pair<Int, String>? {
        if (!Zeroconf.isLan(host) || port !in 1..65535) return null
        val boundedTimeout = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
        return runCatching {
            Socket().use { s ->
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), boundedTimeout)
                s.soTimeout = boundedTimeout
                val deadlineNs = System.nanoTime() + boundedTimeout * 1_000_000L
                s.getOutputStream().apply { write(request); flush() }
                val out = RawBuffer()
                val buf = ByteArray(4096)
                var headerEnd = -1
                var contentLength = -1
                var chunked = false
                // Read to the end of the answer incrementally (no O(N^2) toByteArray copies per read).
                while (out.length() < MAX_ANSWER) {
                    val remMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                    if (remMs <= 0) break
                    s.soTimeout = remMs
                    val prev = out.length()
                    val n = try { s.getInputStream().read(buf, 0, minOf(buf.size, MAX_ANSWER - prev)) } catch (_: SocketTimeoutException) { -1 }
                    if (n < 0) break
                    out.write(buf, 0, n)
                    val raw = out.raw()
                    val len = out.length()
                    if (headerEnd < 0) {
                        headerEnd = Zeroconf.indexOf(raw, len, Zeroconf.HEADER_END, prev - 3)
                        if (headerEnd >= 0) {
                            val head = String(raw, 0, headerEnd, Charsets.ISO_8859_1).split("\r\n")
                            chunked = head.any { it.startsWith("Transfer-Encoding:", true) && it.contains("chunked", true) }
                            if (!chunked) {
                                contentLength = head.firstNotNullOfOrNull { l ->
                                    l.takeIf { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toIntOrNull()
                                } ?: -1
                            }
                        }
                    }
                    if (headerEnd >= 0) {
                        val bodyStart = headerEnd + 4
                        if (chunked) {
                            if (Zeroconf.indexOf(raw, len, Zeroconf.CHUNK_END, maxOf(headerEnd, prev - 4)) >= 0 || (len >= headerEnd + 7 && raw[bodyStart] == '0'.code.toByte())) break
                        } else if (contentLength >= 0 && len - bodyStart >= contentLength) {
                            break
                        }
                    }
                }
                Zeroconf.parseResponse(out.raw(), out.length())
            }
        }.getOrNull()
    }

    private fun log(line: String) { AppLog.d("lan: ${LogMask.redact(line)}") }
}
