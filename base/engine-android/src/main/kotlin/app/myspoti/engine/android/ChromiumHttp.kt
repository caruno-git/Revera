// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The engine's [Http] on Chromium's network stack, so spclient, the licence server and the CDN see
 * Chrome's TLS and HTTP/2 fingerprint, not OkHttp's: the platform's `android.net.http.HttpEngine`
 * on Android 14+ (Cronet in the system), Cronet from Google Play services before, as the relay's
 * PlatformStack and CronetStack do (host-android). No fallback to another stack: a different
 * fingerprint under a Chrome user agent is worse than a clear failure.
 *
 * Chromium writes its own Accept-Encoding and decodes what it asked for (gzip, br, and zstd where
 * the stack supports it), so the core's headers go out as given and bodies come back decoded. It
 * adds no X-Requested-With (that one is the WebView's) and no cookie.
 */
class ChromiumHttp(context: Context, private val timeoutMs: Long = 30_000) : Http, AutoCloseable {
    private val app = context.applicationContext
    private val executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "engine-http").apply { isDaemon = true } }
    private val bufferPool = ArrayBlockingQueue<ByteBuffer>(MAX_POOLED_BUFFERS)
    private val backend = CompletableDeferred<Backend>()
    @Volatile private var closed = false

    /** "HttpEngine", "Cronet <provider> <version>", "starting", or "unavailable: <why>". */
    @Volatile var status: String = "starting"
        private set

    init {
        if (Build.VERSION.SDK_INT >= 34) {
            executor.execute {
                if (closed) return@execute
                runCatching { PlatformBackend(app, ::acquireBuffer, ::releaseBuffer) }
                    .onSuccess {
                        if (closed) {
                            runCatching { it.close() }
                        } else {
                            status = "HttpEngine"
                            if (!backend.complete(it)) runCatching { it.close() }
                        }
                    }
                    .onFailure { fail(it) }
            }
        } else {
            runCatching {
                com.google.android.gms.net.CronetProviderInstaller.installProvider(app).addOnCompleteListener { task ->
                    if (closed) return@addOnCompleteListener
                    if (!task.isSuccessful) return@addOnCompleteListener fail(task.exception ?: IOException("no Google Play services"))
                    runCatching {
                        val provider = org.chromium.net.CronetProvider.getAllProviders(app)
                            .firstOrNull { it.isEnabled && it.name != org.chromium.net.CronetProvider.PROVIDER_NAME_FALLBACK }
                            ?: error("no native Cronet provider")
                        val engine = provider.createBuilder().enableHttp2(true).enableQuic(true).enableBrotli(true).build()
                        val b = CronetBackend(engine, ::acquireBuffer, ::releaseBuffer)
                        if (closed) {
                            runCatching { b.close() }
                        } else {
                            status = "Cronet ${provider.name} ${provider.version}"
                            if (!backend.complete(b)) runCatching { b.close() }
                        }
                    }.onFailure { fail(it) }
                }
            }.onFailure { fail(it) }
        }
    }

    private fun acquireBuffer(): ByteBuffer =
        bufferPool.poll()?.apply { clear() } ?: ByteBuffer.allocateDirect(READ_BUFFER_BYTES)

    private fun releaseBuffer(buffer: ByteBuffer?) {
        if (buffer == null || closed) return
        buffer.clear()
        bufferPool.offer(buffer)
    }

    override fun close() {
        if (closed) return
        closed = true
        bufferPool.clear()
        if (backend.isCompleted) {
            runCatching { backend.getCompleted().close() }
        } else {
            backend.completeExceptionally(IOException("ChromiumHttp closed"))
        }
        executor.shutdown()
    }

    private fun fail(t: Throwable) {
        status = "unavailable: ${t.message ?: t.javaClass.simpleName}"
        backend.completeExceptionally(IOException("Chromium HTTP stack $status", t))
    }

    override suspend fun request(request: HttpRequest): HttpResponse {
        val b = backend.await()
        // A failure like any other, not withTimeout's CancellationException: that one silently ended
        // the loops of the engine that waited for the answer.
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val collector = Collector(
                    onDone = { r -> if (cont.isActive) cont.resume(r) },
                    onError = { e -> if (cont.isActive) cont.resumeWithException(e) },
                )
                val cancel = runCatching { b.start(request, uploadHeaders(request), collector, executor) }
                    .getOrElse { cont.resumeWithException(IOException("not sent: ${it.message}", it)); return@suspendCancellableCoroutine }
                cont.invokeOnCancellation { cancel() }
            }
        } ?: throw IOException("no answer within $timeoutMs ms")
    }

    /**
     * Chromium refuses an upload without a content type. The browser sent none on the licence POST
     * (a fetch of raw bytes, NATIVE-PLAYBACK.md section 2); octet-stream is the neutral one. Known
     * deviation, the only header this class adds.
     */
    private fun uploadHeaders(r: HttpRequest): Map<String, String> {
        var hasAcceptEncoding = false
        var hasContentType = false
        for (k in r.headers.keys) {
            if (!hasAcceptEncoding && k.equals("accept-encoding", true)) hasAcceptEncoding = true
            if (!hasContentType && k.equals("content-type", true)) hasContentType = true
        }
        val needsContentType = r.body != null && !hasContentType
        if (!hasAcceptEncoding && !needsContentType) return r.headers
        val h = LinkedHashMap<String, String>(r.headers.size + if (needsContentType) 1 else 0)
        for ((k, v) in r.headers) {
            if (!k.equals("accept-encoding", true)) h[k] = v
        }
        if (needsContentType) h["content-type"] = "application/octet-stream"
        return h
    }

    /** One response read to the end, whichever stack produced it. */
    private class Collector(val onDone: (HttpResponse) -> Unit, val onError: (IOException) -> Unit) {
        private val out = ByteAccumulator()

        fun prepare(headers: List<Map.Entry<String, String>>) {
            var contentLength = -1
            var hasContentEncoding = false
            for (entry in headers) {
                val k = entry.key
                if (k.equals("content-length", ignoreCase = true)) {
                    val parsed = entry.value.trim().toLongOrNull()
                    if (parsed != null && parsed in 1L..MAX_INITIAL_CAPACITY.toLong()) {
                        contentLength = parsed.toInt()
                    }
                } else if (k.equals("content-encoding", ignoreCase = true)) {
                    hasContentEncoding = true
                }
            }
            val cap = when {
                contentLength > 0 && !hasContentEncoding -> contentLength
                contentLength > 0 -> minOf(contentLength * 2, MAX_INITIAL_CAPACITY)
                else -> DEFAULT_INITIAL_CAPACITY
            }
            out.reserve(cap)
        }

        fun chunk(buffer: ByteBuffer) {
            buffer.flip()
            val n = buffer.remaining()
            if (n > 0) out.append(buffer, n)
            buffer.clear()
        }

        fun done(status: Int, headers: List<Map.Entry<String, String>>) {
            val h = LinkedHashMap<String, String>(((headers.size * 4) / 3) + 1)
            for (entry in headers) {
                val key = entry.key.lowercase(Locale.ROOT)
                val existing = h[key]
                h[key] = if (existing != null) "$existing, ${entry.value}" else entry.value
            }
            onDone(HttpResponse(status, h, out.toByteArray()))
        }
    }

    private class ByteAccumulator {
        private var buf = EMPTY_BYTES
        private var count = 0

        fun reserve(capacity: Int) {
            if (capacity > buf.size) {
                buf = if (count == 0) ByteArray(capacity) else buf.copyOf(capacity)
            }
        }

        fun append(buffer: ByteBuffer, n: Int) {
            val needed = count + n
            if (needed > buf.size) {
                val grown = maxOf(buf.size shl 1, needed, DEFAULT_INITIAL_CAPACITY)
                buf = if (count == 0) ByteArray(grown) else buf.copyOf(grown)
            }
            buffer.get(buf, count, n)
            count = needed
        }

        fun toByteArray(): ByteArray = when {
            count == 0 -> EMPTY_BYTES
            count == buf.size -> buf
            else -> buf.copyOf(count)
        }
    }

    private interface Backend {
        /** Starts [r]; returns how to cancel it. */
        fun start(r: HttpRequest, headers: Map<String, String>, c: Collector, executor: java.util.concurrent.Executor): () -> Unit
        fun close()
    }

    @RequiresApi(34)
    private class PlatformBackend(
        context: Context,
        private val acquireBuffer: () -> ByteBuffer,
        private val releaseBuffer: (ByteBuffer?) -> Unit,
    ) : Backend {
        private val engine = android.net.http.HttpEngine.Builder(context)
            .setEnableBrotli(true).setEnableHttp2(true).setEnableQuic(true).build()

        override fun start(r: HttpRequest, headers: Map<String, String>, c: Collector, executor: java.util.concurrent.Executor): () -> Unit {
            val callback = object : android.net.http.UrlRequest.Callback {
                private var hops = 0
                private var readBuffer: ByteBuffer? = null

                private fun recycle() {
                    val b = readBuffer
                    readBuffer = null
                    releaseBuffer(b)
                }

                override fun onRedirectReceived(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo, url: String) {
                    val err = validateRedirect(r.url, url, headers, ++hops)
                    if (err != null) {
                        c.onError(IOException(err))
                        q.cancel()
                    } else {
                        q.followRedirect()
                    }
                }
                override fun onResponseStarted(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo) {
                    c.prepare(i.headers.asList)
                    val b = acquireBuffer()
                    readBuffer = b
                    q.read(b)
                }
                override fun onReadCompleted(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo, b: ByteBuffer) { c.chunk(b); q.read(b) }
                override fun onSucceeded(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo) {
                    recycle()
                    c.done(i.httpStatusCode, i.headers.asList)
                }
                override fun onFailed(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo?, e: android.net.http.HttpException) {
                    recycle()
                    c.onError(IOException(e.message ?: "failed", e))
                }
                override fun onCanceled(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo?) {
                    recycle()
                    c.onError(IOException("canceled"))
                }
            }
            val builder = engine.newUrlRequestBuilder(r.url, executor, callback).setHttpMethod(r.method)
            headers.forEach { (k, v) -> builder.addHeader(k, v) }
            r.body?.let { builder.setUploadDataProvider(BytesUpload(it), executor) }
            val request = builder.build()
            request.start()
            return { request.cancel() }
        }

        override fun close() {
            runCatching { engine.shutdown() }
        }
    }

    @RequiresApi(34)
    private class BytesUpload(private val bytes: ByteArray) : android.net.http.UploadDataProvider() {
        private var at = 0
        override fun getLength(): Long = bytes.size.toLong()
        override fun read(sink: android.net.http.UploadDataSink, buffer: ByteBuffer) {
            val n = minOf(buffer.remaining(), bytes.size - at)
            buffer.put(bytes, at, n)
            at += n
            sink.onReadSucceeded(false)
        }
        override fun rewind(sink: android.net.http.UploadDataSink) { at = 0; sink.onRewindSucceeded() }
    }

    private class CronetBackend(
        private val engine: org.chromium.net.CronetEngine,
        private val acquireBuffer: () -> ByteBuffer,
        private val releaseBuffer: (ByteBuffer?) -> Unit,
    ) : Backend {
        override fun start(r: HttpRequest, headers: Map<String, String>, c: Collector, executor: java.util.concurrent.Executor): () -> Unit {
            val callback = object : org.chromium.net.UrlRequest.Callback() {
                private var hops = 0
                private var readBuffer: ByteBuffer? = null

                private fun recycle() {
                    val b = readBuffer
                    readBuffer = null
                    releaseBuffer(b)
                }

                override fun onRedirectReceived(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo, url: String) {
                    val err = validateRedirect(r.url, url, headers, ++hops)
                    if (err != null) {
                        c.onError(IOException(err))
                        q.cancel()
                    } else {
                        q.followRedirect()
                    }
                }
                override fun onResponseStarted(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo) {
                    c.prepare(i.allHeadersAsList)
                    val b = acquireBuffer()
                    readBuffer = b
                    q.read(b)
                }
                override fun onReadCompleted(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo, b: ByteBuffer) { c.chunk(b); q.read(b) }
                override fun onSucceeded(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo) {
                    recycle()
                    c.done(i.httpStatusCode, i.allHeadersAsList)
                }
                override fun onFailed(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo?, e: org.chromium.net.CronetException) {
                    recycle()
                    c.onError(IOException(e.message ?: "failed", e))
                }
                override fun onCanceled(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo?) {
                    recycle()
                    c.onError(IOException("canceled"))
                }
            }
            val builder = engine.newUrlRequestBuilder(r.url, callback, executor).setHttpMethod(r.method)
            headers.forEach { (k, v) -> builder.addHeader(k, v) }
            r.body?.let { builder.setUploadDataProvider(org.chromium.net.UploadDataProviders.create(it), executor) }
            val request = builder.build()
            request.start()
            return { request.cancel() }
        }

        override fun close() {
            runCatching { engine.shutdown() }
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 10
        private const val READ_BUFFER_BYTES = 64 * 1024
        private const val MAX_POOLED_BUFFERS = 6
        private const val DEFAULT_INITIAL_CAPACITY = 4 * 1024
        private const val MAX_INITIAL_CAPACITY = 1024 * 1024
        private val EMPTY_BYTES = ByteArray(0)

        internal fun validateRedirect(originalUrl: String, targetUrl: String, headers: Map<String, String>, hops: Int): String? {
            if (hops > MAX_REDIRECTS) return "too many redirects"
            val target = runCatching { java.net.URI(targetUrl) }.getOrNull() ?: return "invalid redirect URL"
            if (!"https".equals(target.scheme, ignoreCase = true)) return "redirect must use HTTPS"
            val hasCredentials = headers.keys.any {
                it.equals("authorization", ignoreCase = true) || it.equals("client-token", ignoreCase = true)
            }
            if (hasCredentials) {
                val origin = runCatching { java.net.URI(originalUrl) }.getOrNull() ?: return "invalid origin URL"
                val sameScheme = origin.scheme.equals(target.scheme, ignoreCase = true)
                val sameHost = origin.host != null && origin.host.equals(target.host, ignoreCase = true)
                val originPort = if (origin.port == -1) 443 else origin.port
                val targetPort = if (target.port == -1) 443 else target.port
                if (!sameScheme || !sameHost || originPort != targetPort) {
                    return "cross-origin redirect rejected for credentialed request"
                }
            }
            return null
        }
    }
}
