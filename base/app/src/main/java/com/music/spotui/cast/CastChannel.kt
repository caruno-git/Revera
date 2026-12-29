package com.music.spotui.cast

import android.annotation.SuppressLint
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * One TLS connection to a Cast device (port 8009 as a rule), carrying [CastMessage]s: the
 * virtual connection to the device, the heartbeat (a PING every 5 s, PONG to its own), and
 * whatever the caller sends. [onMessage] and [onClosed] run on the reading thread.
 *
 * Cast devices present a self-signed certificate: it is accepted without CA chain checks. The
 * optional device authentication (deviceauth namespace) is not used, as for other open senders.
 */
class CastChannel(
    private val host: InetAddress,
    private val port: Int,
    private val onMessage: (CastMessage, JSONObject) -> Unit,
    private val onClosed: (Throwable?) -> Unit,
) {
    /** The id Myspoti speaks under on this connection. */
    val sender = "sender-myspoti-" + Integer.toHexString(sharedRandom.nextInt())
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var out: BufferedOutputStream? = null
    private val closed = AtomicBoolean(false)
    @Volatile private var lastHeardNs = 0L
    private val beat = Executors.newSingleThreadScheduledExecutor { Thread(it, "cast-heartbeat").apply { isDaemon = true } }
    private var beating: ScheduledFuture<*>? = null

    /** The phone's own address on the network the device is on (the media server listens there). */
    val localAddress: InetAddress
        get() = checkNotNull(socket) { "cast: channel not open" }.localAddress

    /** Connects (blocks, at most [timeoutMs]), says CONNECT to the device and starts reading and the heartbeat. */
    fun open(timeoutMs: Int = DEFAULT_TIMEOUT_MS) {
        require(port in 1..65535) { "cast: invalid port $port" }
        val boundedTimeout = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
        val s = sharedSslContext.socketFactory.createSocket() as SSLSocket
        try {
            configureTls(s)
            s.connect(InetSocketAddress(host, port), boundedTimeout)
            // The handshake is bounded too: a device that accepts and stays silent must not hold the caller.
            s.soTimeout = boundedTimeout
            s.tcpNoDelay = true
            s.startHandshake()
            s.soTimeout = 0
        } catch (e: Exception) {
            // Not connected: release the socket and heartbeat thread immediately.
            closed.set(true)
            runCatching { s.close() }
            beat.shutdownNow()
            throw e
        }
        socket = s
        out = BufferedOutputStream(s.outputStream)
        lastHeardNs = System.nanoTime()
        send(CastProtocol.RECEIVER, CastProtocol.NS_CONNECTION, CastProtocol.connect())
        Thread({ readLoop(DataInputStream(s.inputStream.buffered())) }, "cast-read").apply { isDaemon = true }.start()
        beating = beat.scheduleWithFixedDelay({
            if (closed.get()) return@scheduleWithFixedDelay
            if (System.nanoTime() - lastHeardNs > HEARTBEAT_TIMEOUT_NS) {
                close(IOException("no answer for 20 s"))
                return@scheduleWithFixedDelay
            }
            runCatching { sendRaw(CastProtocol.RECEIVER, CastProtocol.NS_HEARTBEAT, PING_PAYLOAD) }
        }, HEARTBEAT_INTERVAL_SEC, HEARTBEAT_INTERVAL_SEC, TimeUnit.SECONDS)
    }

    fun send(destination: String, namespace: String, json: JSONObject) {
        sendRaw(destination, namespace, json.toString())
    }

    private fun sendRaw(destination: String, namespace: String, payload: String) {
        if (closed.get()) throw IOException("cast: connection closed")
        val m = CastMessage(sender, destination, namespace, payload)
        synchronized(this) {
            val sink = out ?: throw IOException("cast: connection not open")
            CastMessage.write(sink, m)
        }
    }

    private fun readLoop(input: DataInputStream) {
        val scratch = ByteArray(4096)
        try {
            while (!closed.get()) {
                val m = CastMessage.read(input, scratch)
                lastHeardNs = System.nanoTime()
                if (m.binary != null) continue
                val json = runCatching { JSONObject(m.payload) }.getOrNull() ?: continue
                if (m.namespace == CastProtocol.NS_HEARTBEAT) {
                    if (json.optString("type") == "PING") runCatching { sendRaw(m.source, CastProtocol.NS_HEARTBEAT, PONG_PAYLOAD) }
                    continue
                }
                onMessage(m, json)
            }
        } catch (e: Exception) {
            close(e)
        }
    }

    /** Closes the connection; [onClosed] hears it once ([why] null: asked by Myspoti). */
    fun close(why: Throwable? = null) {
        if (!closed.compareAndSet(false, true)) return
        beating?.cancel(false)
        beat.shutdown()
        val sink = out
        if (why == null && sink != null) {
            runCatching {
                synchronized(this) {
                    CastMessage.write(sink, CastMessage(sender, CastProtocol.RECEIVER, CastProtocol.NS_CONNECTION, CLOSE_PAYLOAD))
                }
            }
        }
        runCatching { socket?.close() }
        onClosed(why)
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty()) throw CertificateException("cast: empty certificate chain")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000
        const val MIN_TIMEOUT_MS = 500
        const val HEARTBEAT_INTERVAL_SEC = 5L
        const val HEARTBEAT_TIMEOUT_NS = 20_000_000_000L
        const val PING_PAYLOAD = "{\"type\":\"PING\"}"
        const val PONG_PAYLOAD = "{\"type\":\"PONG\"}"
        const val CLOSE_PAYLOAD = "{\"type\":\"CLOSE\"}"
        val sharedRandom = SecureRandom()
        val sharedSslContext: SSLContext by lazy {
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(AnyCertificate), sharedRandom) }
        }

        fun configureTls(socket: SSLSocket) {
            val modern = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
            if (modern.isNotEmpty()) socket.enabledProtocols = modern.toTypedArray()
        }
    }
}
