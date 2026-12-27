// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.content.Context
import androidx.annotation.RequiresApi
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executor

internal interface ChromiumHttpBackend {
    /** Starts [r]; returns how to cancel it. */
    fun start(r: HttpRequest, headers: Map<String, String>, c: ChromiumResponseCollector, executor: Executor): () -> Unit
    fun close()
}

/** One response read to the end, whichever Chromium stack produced it. */
internal class ChromiumResponseCollector(
    val onDone: (HttpResponse) -> Unit,
    val onError: (IOException) -> Unit,
) {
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

    private companion object {
        const val DEFAULT_INITIAL_CAPACITY = 4 * 1024
        const val MAX_INITIAL_CAPACITY = 1024 * 1024
        val EMPTY_BYTES = ByteArray(0)
    }
}

/** Shared redirect validation and direct-buffer lifecycle across Android HttpEngine and Cronet callbacks. */
private class ChromiumRequestSession(
    private val originalUrl: String,
    private val headers: Map<String, String>,
    private val collector: ChromiumResponseCollector,
    private val acquireBuffer: () -> ByteBuffer,
    private val releaseBuffer: (ByteBuffer?) -> Unit,
) {
    private var hops = 0
    private var readBuffer: ByteBuffer? = null

    private fun recycle() {
        val b = readBuffer
        readBuffer = null
        releaseBuffer(b)
    }

    fun allowRedirect(targetUrl: String): Boolean {
        val err = ChromiumHttp.validateRedirect(originalUrl, targetUrl, headers, ++hops)
        if (err != null) {
            collector.onError(IOException(err))
            return false
        }
        return true
    }

    fun startRead(responseHeaders: List<Map.Entry<String, String>>): ByteBuffer {
        collector.prepare(responseHeaders)
        val b = acquireBuffer()
        readBuffer = b
        return b
    }

    fun onChunk(buffer: ByteBuffer) = collector.chunk(buffer)

    fun onSucceeded(status: Int, responseHeaders: List<Map.Entry<String, String>>) {
        recycle()
        collector.done(status, responseHeaders)
    }

    fun onFailed(message: String?, cause: Throwable) {
        recycle()
        collector.onError(IOException(message ?: "failed", cause))
    }

    fun onCanceled() {
        recycle()
        collector.onError(IOException("canceled"))
    }
}

@RequiresApi(34)
internal class PlatformHttpBackend(
    context: Context,
    private val acquireBuffer: () -> ByteBuffer,
    private val releaseBuffer: (ByteBuffer?) -> Unit,
) : ChromiumHttpBackend {
    private val engine = android.net.http.HttpEngine.Builder(context)
        .setEnableBrotli(true).setEnableHttp2(true).setEnableQuic(true).build()

    override fun start(r: HttpRequest, headers: Map<String, String>, c: ChromiumResponseCollector, executor: Executor): () -> Unit {
        val session = ChromiumRequestSession(r.url, headers, c, acquireBuffer, releaseBuffer)
        val callback = object : android.net.http.UrlRequest.Callback {
            override fun onRedirectReceived(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo, url: String) {
                if (session.allowRedirect(url)) q.followRedirect() else q.cancel()
            }
            override fun onResponseStarted(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo) {
                q.read(session.startRead(i.headers.asList))
            }
            override fun onReadCompleted(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo, b: ByteBuffer) {
                session.onChunk(b)
                q.read(b)
            }
            override fun onSucceeded(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo) {
                session.onSucceeded(i.httpStatusCode, i.headers.asList)
            }
            override fun onFailed(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo?, e: android.net.http.HttpException) {
                session.onFailed(e.message, e)
            }
            override fun onCanceled(q: android.net.http.UrlRequest, i: android.net.http.UrlResponseInfo?) {
                session.onCanceled()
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
        override fun rewind(sink: android.net.http.UploadDataSink) {
            at = 0
            sink.onRewindSucceeded()
        }
    }
}

internal class CronetHttpBackend(
    private val engine: org.chromium.net.CronetEngine,
    private val acquireBuffer: () -> ByteBuffer,
    private val releaseBuffer: (ByteBuffer?) -> Unit,
) : ChromiumHttpBackend {
    override fun start(r: HttpRequest, headers: Map<String, String>, c: ChromiumResponseCollector, executor: Executor): () -> Unit {
        val session = ChromiumRequestSession(r.url, headers, c, acquireBuffer, releaseBuffer)
        val callback = object : org.chromium.net.UrlRequest.Callback() {
            override fun onRedirectReceived(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo, url: String) {
                if (session.allowRedirect(url)) q.followRedirect() else q.cancel()
            }
            override fun onResponseStarted(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo) {
                q.read(session.startRead(i.allHeadersAsList))
            }
            override fun onReadCompleted(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo, b: ByteBuffer) {
                session.onChunk(b)
                q.read(b)
            }
            override fun onSucceeded(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo) {
                session.onSucceeded(i.httpStatusCode, i.allHeadersAsList)
            }
            override fun onFailed(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo?, e: org.chromium.net.CronetException) {
                session.onFailed(e.message, e)
            }
            override fun onCanceled(q: org.chromium.net.UrlRequest, i: org.chromium.net.UrlResponseInfo?) {
                session.onCanceled()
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
