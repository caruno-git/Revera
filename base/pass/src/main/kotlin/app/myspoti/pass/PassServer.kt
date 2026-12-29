package app.myspoti.pass

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The receiving side: listens on the local network for one transfer, for [lifetimeMs] at most,
 * and shows [invite] as a QR code meanwhile. A request that does not open with this invitation's
 * key and token is refused; the first good one ends it. [onPayload] applies what came and answers
 * whether it worked; [onDone] is told once, with the payload or null (stopped, timed out).
 */
class PassServer(
    private val deviceName: String,
    private val onPayload: (PassPayload) -> Boolean,
    private val lifetimeMs: Long = 10 * 60_000L,
    private val onDone: (PassPayload?) -> Unit = {},
    host: String? = PassInvite.localAddress(),
) {
    private val keys = PassCrypto.keyPair()
    private val token = PassCrypto.randomBytes(16)
    private val address = host ?: throw IllegalStateException("no local network")
    private val server = ServerSocket().apply { reuseAddress = true; soTimeout = 1_000; bind(InetSocketAddress(InetAddress.getByName(address), 0)) }
    private val started = AtomicBoolean(false)
    private val over = AtomicBoolean(false)
    private val busy = AtomicInteger(0)
    private val active = ConcurrentHashMap.newKeySet<Socket>()
    private val pool = Executors.newFixedThreadPool(MAX_BUSY) { r -> Thread(r, "pass-server-worker").apply { isDaemon = true } }

    val invite = PassInvite(address, server.localPort, keys.public.encoded, token, deviceName)

    fun start(): PassServer {
        if (!over.get() && started.compareAndSet(false, true)) {
            Thread({ serve() }, "pass-server").apply { isDaemon = true; start() }
        }
        return this
    }

    fun stop() {
        if (over.compareAndSet(false, true)) {
            runCatching { server.close() }
            active.toList().forEach { runCatching { it.close() } }
            active.clear()
            pool.shutdownNow()
            onDone(null)
        }
    }

    private fun serve() {
        val until = System.currentTimeMillis() + lifetimeMs
        while (!over.get() && System.currentTimeMillis() < until) {
            val s = runCatching { server.accept() }.getOrNull() ?: continue
            if (over.get()) { runCatching { s.close() }; break }
            if (busy.incrementAndGet() > MAX_BUSY) {
                busy.decrementAndGet()
                runCatching { s.close() }
                continue
            }
            val submitted = runCatching {
                pool.execute {
                    active += s
                    try { runCatching { s.use { handle(it) } } } finally { active -= s; busy.decrementAndGet() }
                }
            }.isSuccess
            if (!submitted) { busy.decrementAndGet(); runCatching { s.close() } }
        }
        stop()
    }

    private fun handle(s: Socket) {
        s.tcpNoDelay = true
        s.soTimeout = HEAD_MS
        val input = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        fun answer(code: Int, text: String) {
            val body = text.encodeToByteArray()
            out.write("HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
            out.write(body); out.flush()
        }
        val headDeadline = System.nanoTime() + HEAD_MS * 1_000_000L
        val request = readLine(input, headDeadline) ?: return
        val headers = generateSequence { readLine(input, headDeadline)?.takeIf { it.isNotEmpty() } }.take(64).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        if (!request.startsWith("POST /pass ")) return answer(404, "not here")
        val length = headers["content-length"]?.toIntOrNull()?.takeIf { it in 1..MAX_BODY } ?: return answer(413, "too large")
        s.soTimeout = BODY_MS
        val bodyDeadline = System.nanoTime() + BODY_MS * 1_000_000L
        // Read incrementally in 64 KB chunks instead of pre-allocating up to MAX_BODY from an unauthenticated Content-Length.
        val bodyStream = ByteArrayOutputStream(minOf(length, CHUNK_SIZE))
        val buf = ByteArray(minOf(length, CHUNK_SIZE))
        var remaining = length
        while (remaining > 0) {
            if (over.get()) return
            val remMs = ((bodyDeadline - System.nanoTime()) / 1_000_000L).toInt()
            if (remMs <= 0) return
            s.soTimeout = remMs
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) return
            bodyStream.write(buf, 0, n)
            remaining -= n
        }
        val payload = runCatching {
            val raw = bodyStream.toByteArray()
            val dot = '.'.code.toByte()
            var d1 = -1
            var d2 = -1
            for (i in raw.indices) {
                if (raw[i] == dot) {
                    if (d1 < 0) d1 = i
                    else if (d2 < 0) d2 = i
                    else return@runCatching null
                }
            }
            if (d1 < 0 || d2 < 0 || d1 > 256 || (d2 - d1 - 1) > 64) return@runCatching null
            val d = Base64.getUrlDecoder()
            val senderKey = d.decode(raw.copyOfRange(0, d1))
            val nonce = d.decode(raw.copyOfRange(d1 + 1, d2))
            val box = d.decode(raw.copyOfRange(d2 + 1, raw.size))
            PassPayload.of(PassCrypto.open(keys, token, PassCrypto.Sealed(senderKey, nonce, box)))
        }.getOrNull() ?: return answer(403, "refused")
        val ok = runCatching { onPayload(payload) }.getOrDefault(false)
        answer(if (ok) 200 else 500, if (ok) "ok" else "not applied")
        if (ok && over.compareAndSet(false, true)) {
            runCatching { server.close() }
            active.toList().forEach { peer -> if (peer !== s) runCatching { peer.close() } }
            onDone(payload)
            pool.shutdownNow()
        }
    }

    private fun readLine(input: InputStream, deadlineNanos: Long): String? {
        val b = StringBuilder()
        while (true) {
            if (System.nanoTime() > deadlineNanos) return null
            val c = input.read()
            if (c < 0) return if (b.isEmpty()) null else b.toString()
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            if (b.length > MAX_HEAD_LINE) return null
            b.append(c.toChar())
        }
    }

    companion object {
        /** Settings, a few extensions and a session: well under this. */
        const val MAX_BODY = 48 * 1024 * 1024
        private const val MAX_BUSY = 4
        private const val HEAD_MS = 5_000
        private const val BODY_MS = 30_000
        private const val CHUNK_SIZE = 64 * 1024
        private const val MAX_HEAD_LINE = 8_192
    }
}

/** The sending side: seals [payload] for [invite] and posts it. Throws with the reason it failed. */
object PassClient {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val SEND_TIMEOUT_MS = 60_000
    private const val MAX_STATUS_LINE = 4_096

    fun send(invite: PassInvite, payload: PassPayload) {
        require(invite.port in 1..65535) { "invalid port: ${invite.port}" }
        val sealed = PassCrypto.seal(invite.key, invite.token, payload.toBytes())
        val e = Base64.getUrlEncoder().withoutPadding()
        val senderKeyBytes = e.encode(sealed.senderKey)
        val nonceBytes = e.encode(sealed.nonce)
        val boxBytes = e.encode(sealed.box)
        val contentLength = senderKeyBytes.size + 1 + nonceBytes.size + 1 + boxBytes.size
        // A plain socket: Android's cleartext rule (no http:// to an address without TLS) is for
        // its HTTP clients; the transfer is encrypted end to end on its own.
        val code = Socket().use { s ->
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(invite.host, invite.port), CONNECT_TIMEOUT_MS)
            s.soTimeout = SEND_TIMEOUT_MS
            val out = s.getOutputStream().buffered()
            out.write("POST /pass HTTP/1.1\r\nHost: ${invite.host}:${invite.port}\r\nContent-Type: application/octet-stream\r\nContent-Length: $contentLength\r\nConnection: close\r\n\r\n".encodeToByteArray())
            out.write(senderKeyBytes)
            out.write('.'.code)
            out.write(nonceBytes)
            out.write('.'.code)
            out.write(boxBytes)
            out.flush()
            val status = readStatusLine(s.getInputStream())
            status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        }
        if (code != 200) throw IOException(when (code) { 403 -> "the other device refused it (its code changed?)"; 500 -> "the other device could not apply it"; else -> "HTTP $code" })
    }

    private fun readStatusLine(input: InputStream): String {
        val b = StringBuilder(64)
        while (b.length < MAX_STATUS_LINE) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) b.append(c.toChar())
        }
        return b.toString()
    }
}
