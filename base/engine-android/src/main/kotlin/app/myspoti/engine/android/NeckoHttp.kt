package app.myspoti.engine.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The native playback engine's [Http] backed by Mozilla's **Necko** networking stack
 * ([GeckoWebExecutor] inside GeckoView), presenting Firefox/Gecko's native TLS and HTTP/2
 * fingerprint instead of Chromium/Cronet or OkHttp.
 */
class NeckoHttp(context: Context, private val timeoutMs: Long = 30_000) : Http {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val seektableCache = ConcurrentHashMap<String, HttpResponse>()
    private val seektableOrder = ConcurrentLinkedQueue<String>()

    @Volatile var status: String = "starting"
        private set

    private fun executor(): GeckoWebExecutor {
        return try {
            GeckoRuntimeHolder.executor(app).also { status = "Necko (GeckoView)" }
        } catch (t: Throwable) {
            status = "unavailable: ${t.message ?: t.javaClass.simpleName}"
            throw IOException("Necko HTTP stack $status", t)
        }
    }

    override suspend fun request(request: HttpRequest): HttpResponse {
        val isSeektable = request.method.equals("GET", true) && request.url.contains("seektables.spotifycdn.com")
        if (isSeektable) {
            seektableCache[request.url]?.let { return it }
        }

        val exec = executor()
        val headers = uploadHeaders(request)
        val primaryFlags = if (isCookieFreeHost(request.url)) {
            GeckoWebExecutor.FETCH_FLAGS_NONE
        } else {
            GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS
        }
        // On retry, switch to an isolated private+anonymous partition so Necko is guaranteed
        // to open a brand-new TCP/TLS socket instead of reusing a dead NAT/VPN connection.
        val retryFlags = GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS or GeckoWebExecutor.FETCH_FLAGS_PRIVATE

        val attemptTimeouts = longArrayOf(minOf(timeoutMs, 5_000L), minOf(timeoutMs, 10_000L))
        var lastError: Throwable? = null
        var response: WebResponse? = null
        for (attempt in 1..2) {
            val builder = WebRequest.Builder(request.url)
                .method(request.method)
                .cacheMode(WebRequest.CACHE_MODE_NO_STORE)
            headers.forEach { (k, v) -> builder.addHeader(k, v) }
            request.body?.let { bytes ->
                val buf = ByteBuffer.allocateDirect(bytes.size)
                buf.put(bytes)
                buf.flip()
                builder.body(buf)
            }
            val webRequest = builder.build()
            val flags = if (attempt == 1) primaryFlags else retryFlags
            val attemptTimeoutMs = attemptTimeouts[attempt - 1]
            try {
                val resp = withTimeoutOrNull(attemptTimeoutMs) {
                    suspendCancellableCoroutine<WebResponse> { cont ->
                        var resultRef: GeckoResult<WebResponse>? = null
                        cont.invokeOnCancellation { main.post { runCatching { resultRef?.cancel() } } }
                        val startFetch = Runnable {
                            if (!cont.isActive) return@Runnable
                            try {
                                GeckoRuntimeHolder.ensureAwake(app)
                                val result = exec.fetch(webRequest, flags)
                                resultRef = result
                                result.accept(
                                    { r ->
                                        if (!cont.isActive) return@accept
                                        if (r == null) cont.resumeWithException(IOException("Necko returned null response"))
                                        else cont.resume(r)
                                    },
                                    { err ->
                                        if (!cont.isActive) return@accept
                                        cont.resumeWithException(
                                            (err as? IOException) ?: IOException(err?.message ?: "Necko fetch failed", err),
                                        )
                                    },
                                )
                            } catch (t: Throwable) {
                                if (cont.isActive) {
                                    cont.resumeWithException(
                                        (t as? IOException) ?: IOException(t.message ?: "Necko fetch error", t),
                                    )
                                }
                            }
                        }
                        if (Looper.myLooper() == Looper.getMainLooper()) startFetch.run() else main.post(startFetch)
                    }
                }
                if (resp != null) {
                    response = resp
                    break
                }
                lastError = IOException("Necko timeout (${attemptTimeoutMs}ms, attempt $attempt)")
                if (attempt == 2) throw lastError
            } catch (e: IOException) {
                lastError = e
                if (attempt == 2) throw e
            }
        }
        val finalResponse = response ?: throw (lastError ?: IOException("Necko fetch failed"))

        val bodyBytes = withContext(Dispatchers.IO) {
            finalResponse.body?.use { it.readBytes() } ?: ByteArray(0)
        }
        val lowerHeaders = LinkedHashMap<String, String>(finalResponse.headers.size)
        for ((k, v) in finalResponse.headers) {
            lowerHeaders[k.lowercase()] = v
        }
        val out = HttpResponse(finalResponse.statusCode, lowerHeaders, bodyBytes)
        if (isSeektable && out.status == 200 && bodyBytes.isNotEmpty()) {
            if (seektableCache.putIfAbsent(request.url, out) == null) {
                seektableOrder.add(request.url)
                while (seektableCache.size > 256) {
                    seektableOrder.poll()?.let { seektableCache.remove(it) } ?: break
                }
            }
        }
        return out
    }

    private fun isCookieFreeHost(url: String): Boolean =
        url.contains("spotifycdn.com", ignoreCase = true) ||
            url.contains("apresolve.spotify.com", ignoreCase = true)

    private fun uploadHeaders(r: HttpRequest): Map<String, String> {
        val h = r.headers.filterKeys { !it.equals("accept-encoding", true) }
        return if (r.body != null && h.keys.none { it.equals("content-type", true) }) {
            h + ("content-type" to "application/octet-stream")
        } else {
            h
        }
    }
}
