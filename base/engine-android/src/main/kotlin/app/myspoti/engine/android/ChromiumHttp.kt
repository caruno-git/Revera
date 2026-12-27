// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.content.Context
import android.os.Build
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import com.google.android.gms.net.CronetProviderInstaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.chromium.net.CronetProvider
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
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
    private val backend = CompletableDeferred<ChromiumHttpBackend>()
    @Volatile private var closed = false

    /** "HttpEngine", "Cronet <provider> <version>", "starting", or "unavailable: <why>". */
    @Volatile var status: String = "starting"
        private set

    init {
        if (Build.VERSION.SDK_INT >= 34) {
            executor.execute {
                if (closed) return@execute
                runCatching { PlatformHttpBackend(app, ::acquireBuffer, ::releaseBuffer) }
                    .onSuccess { completeBackend(it, "HttpEngine") }
                    .onFailure { fail(it) }
            }
        } else {
            runCatching {
                CronetProviderInstaller.installProvider(app).addOnCompleteListener { task ->
                    if (closed) return@addOnCompleteListener
                    if (!task.isSuccessful) {
                        fail(task.exception ?: IOException("no Google Play services"))
                        return@addOnCompleteListener
                    }
                    runCatching {
                        val provider = CronetProvider.getAllProviders(app)
                            .firstOrNull { it.isEnabled && it.name != CronetProvider.PROVIDER_NAME_FALLBACK }
                            ?: error("no native Cronet provider")
                        val engine = provider.createBuilder().enableHttp2(true).enableQuic(true).enableBrotli(true).build()
                        val b = CronetHttpBackend(engine, ::acquireBuffer, ::releaseBuffer)
                        completeBackend(b, "Cronet ${provider.name} ${provider.version}")
                    }.onFailure { fail(it) }
                }
            }.onFailure { fail(it) }
        }
    }

    private fun completeBackend(ready: ChromiumHttpBackend, label: String) {
        if (closed) {
            runCatching { ready.close() }
            return
        }
        status = label
        if (!backend.complete(ready)) runCatching { ready.close() }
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
        return withTimeout(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val collector = ChromiumResponseCollector(
                    onDone = { r -> if (cont.isActive) cont.resume(r) },
                    onError = { e -> if (cont.isActive) cont.resumeWithException(e) },
                )
                val cancel = runCatching { b.start(request, uploadHeaders(request), collector, executor) }
                    .getOrElse {
                        cont.resumeWithException(IOException("not sent: ${it.message}", it))
                        return@suspendCancellableCoroutine
                    }
                cont.invokeOnCancellation { cancel() }
            }
        }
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

    companion object {
        private const val MAX_REDIRECTS = 10
        private const val READ_BUFFER_BYTES = 64 * 1024
        private const val MAX_POOLED_BUFFERS = 6

        internal fun validateRedirect(originalUrl: String, targetUrl: String, headers: Map<String, String>, hops: Int): String? {
            if (hops > MAX_REDIRECTS) return "too many redirects"
            val target = runCatching { URI(targetUrl) }.getOrNull() ?: return "invalid redirect URL"
            if (!"https".equals(target.scheme, ignoreCase = true)) return "redirect must use HTTPS"
            val hasCredentials = headers.keys.any {
                it.equals("authorization", ignoreCase = true) || it.equals("client-token", ignoreCase = true)
            }
            if (hasCredentials) {
                val origin = runCatching { URI(originalUrl) }.getOrNull() ?: return "invalid origin URL"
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
