package app.myspoti.pass

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * A standing link between two devices of the user's that share a [secret] (32 random bytes, given
 * once over a channel already private: the watch's Data Layer, a QR code): one asks, the other
 * answers, straight over the local network. Every question and answer is sealed (AES-256-GCM with a
 * key drawn from the secret); a question is taken once and only within a minute of when it was
 * asked, so one heard on the network cannot be played again.
 *
 * Frames: 4 bytes of length, then the 12-byte nonce and the sealed bytes. A question seals
 * `at \n path \n body` (at: its time in ms); its answer is sealed with the question's nonce as
 * associated data, so it cannot be given to another question.
 */
object PassLink {
    const val SECRET_BYTES = 32
    private const val NONCE = 12
    private const val GCM_TAG_BYTES = 16
    private const val GCM_TAG_BITS = 128
    private const val MAX_FRAME = 64 * 1024 * 1024
    private const val CHUNK_BYTES = 64 * 1024
    private const val CONNECT_MAX_MS = 5_000
    private const val MIN_TIMEOUT_MS = 1_000
    private const val HANDLE_TIMEOUT_MS = 15_000
    private const val MAX_BUSY = 8
    const val WINDOW_MS = 60_000L

    internal fun key(secret: ByteArray): SecretKeySpec {
        require(secret.size == SECRET_BYTES) { "the link's secret is 32 bytes" }
        val k = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }.doFinal("orpheon-link-v1".encodeToByteArray())
        return try {
            SecretKeySpec(k, "AES")
        } finally {
            k.fill(0)
        }
    }

    internal fun seal(key: SecretKeySpec, aad: ByteArray, plain: ByteArray): ByteArray {
        val nonce = PassCrypto.randomBytes(NONCE)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, nonce)); updateAAD(aad) }
        val out = ByteArray(NONCE + c.getOutputSize(plain.size))
        System.arraycopy(nonce, 0, out, 0, NONCE)
        val written = c.doFinal(plain, 0, plain.size, out, NONCE)
        return if (NONCE + written == out.size) out else out.copyOf(NONCE + written)
    }

    internal fun open(key: SecretKeySpec, aad: ByteArray, frame: ByteArray): ByteArray {
        require(frame.size >= NONCE + GCM_TAG_BYTES) { "frame too short" }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, frame, 0, NONCE)); updateAAD(aad) }
        return c.doFinal(frame, NONCE, frame.size - NONCE)
    }

    internal fun nonceOf(frame: ByteArray) = frame.copyOfRange(0, NONCE)

    internal fun write(out: DataOutputStream, frame: ByteArray) { out.writeInt(frame.size); out.write(frame); out.flush() }

    internal fun read(input: DataInputStream): ByteArray = readBounded(input, socket = null, deadlineNanos = 0L)

    private fun readBounded(input: DataInputStream, socket: Socket?, deadlineNanos: Long): ByteArray {
        val n = input.readInt()
        require(n in 1..MAX_FRAME) { "frame of $n bytes" }
        // Read incrementally instead of pre-allocating up to MAX_FRAME from an unauthenticated length prefix.
        val out = ByteArrayOutputStream(minOf(n, CHUNK_BYTES))
        val buf = ByteArray(minOf(n, CHUNK_BYTES))
        var remaining = n
        while (remaining > 0) {
            if (deadlineNanos != 0L) {
                val remMs = ((deadlineNanos - System.nanoTime()) / 1_000_000L).toInt()
                if (remMs <= 0) throw SocketTimeoutException("frame read timed out")
                socket?.soTimeout = remMs
            }
            val got = input.read(buf, 0, minOf(buf.size, remaining))
            if (got < 0) throw EOFException("truncated frame")
            out.write(buf, 0, got)
            remaining -= got
        }
        return out.toByteArray()
    }

    private val QUESTION = "q".encodeToByteArray()
    private fun answerAad(questionNonce: ByteArray) = "a".encodeToByteArray() + questionNonce

    /** Asks [path] with [body] of the device at [host]:[port]; its answer, or throws. */
    fun ask(host: String, port: Int, secret: ByteArray, path: String, body: String = "", timeoutMs: Int = 15_000): String {
        require(port in 1..65535) { "invalid port: $port" }
        val effectiveTimeout = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
        val key = key(secret)
        val question = seal(key, QUESTION, "${System.currentTimeMillis()}\n$path\n$body".encodeToByteArray())
        return Socket().use { s ->
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), effectiveTimeout.coerceAtMost(CONNECT_MAX_MS))
            s.soTimeout = effectiveTimeout
            val deadlineNs = System.nanoTime() + effectiveTimeout * 1_000_000L
            write(DataOutputStream(s.getOutputStream().buffered()), question)
            val response = readBounded(DataInputStream(s.getInputStream().buffered()), s, deadlineNs)
            open(key, answerAad(nonceOf(question)), response).decodeToString()
        }
    }

    /**
     * Answers questions sealed with [secret] on [port] (0: one the system picks), from devices on
     * the local network only. [answer] gets the path and body and gives the answer (a thrown
     * error answers "error: …"). Runs until [close].
     */
    class Server(
        secret: ByteArray, port: Int = 0,
        /** Who may ask, by address: devices of the local network (tests also let the loopback in). */
        private val allowed: (String) -> Boolean = PassInvite::isPrivate,
        private val answer: (path: String, body: String) -> String,
    ) : AutoCloseable {
        private val key = key(secret)
        private val socket = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port)) }
        private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "pass-link").apply { isDaemon = true } }
        private val seen = ConcurrentHashMap<String, Long>()
        private val active = ConcurrentHashMap.newKeySet<Socket>()
        private val busy = AtomicInteger(0)
        private val started = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)
        val port: Int get() = socket.localPort

        fun start(): Server {
            if (!closed.get() && started.compareAndSet(false, true)) {
                Thread({ acceptLoop() }, "pass-link-accept").apply { isDaemon = true }.start()
            }
            return this
        }

        private fun acceptLoop() {
            while (!closed.get()) {
                val s = runCatching { socket.accept() }.getOrNull() ?: continue
                if (closed.get()) { runCatching { s.close() }; break }
                if (busy.incrementAndGet() > MAX_BUSY) {
                    busy.decrementAndGet()
                    runCatching { s.close() }
                    continue
                }
                val submitted = runCatching {
                    pool.execute {
                        active += s
                        try { s.use(::handle) } finally { active -= s; busy.decrementAndGet() }
                    }
                }.isSuccess
                if (!submitted) { busy.decrementAndGet(); runCatching { s.close() } }
            }
        }

        private fun handle(s: Socket) = runCatching {
            // Only a device of the same network asks: an address from elsewhere is not answered.
            val from = s.inetAddress?.hostAddress.orEmpty().removePrefix("::ffff:")
            if (!allowed(from)) return@runCatching
            s.tcpNoDelay = true
            s.soTimeout = HANDLE_TIMEOUT_MS
            val deadlineNs = System.nanoTime() + HANDLE_TIMEOUT_MS * 1_000_000L
            val question = readBounded(DataInputStream(s.getInputStream().buffered()), s, deadlineNs)
            val plain = open(key, QUESTION, question).decodeToString()
            val at = plain.substringBefore('\n').toLongOrNull() ?: return@runCatching
            val now = System.currentTimeMillis()
            if (abs(now - at) > WINDOW_MS) return@runCatching
            // Each question once: a copy of it heard on the network is not answered again.
            val nonce = nonceOf(question)
            seen.entries.removeIf { now - it.value > 2 * WINDOW_MS }
            if (seen.putIfAbsent(Base64.getEncoder().encodeToString(nonce), now) != null) return@runCatching
            val rest = plain.substringAfter('\n')
            val text = runCatching { answer(rest.substringBefore('\n'), rest.substringAfter('\n', "")) }
                .getOrElse { "error: ${it.message ?: it.javaClass.simpleName}" }
            write(DataOutputStream(s.getOutputStream().buffered()), seal(key, answerAad(nonce), text.encodeToByteArray()))
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { socket.close() }
            active.toList().forEach { runCatching { it.close() } }
            active.clear()
            pool.shutdownNow()
        }
    }
}
