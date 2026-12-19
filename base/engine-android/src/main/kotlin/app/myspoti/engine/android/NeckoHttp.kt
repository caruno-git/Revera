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
    // Tracks hosts whose primary Necko HTTP/2 pool has a dead/stalled socket; flips to the
    // alternate isolated pool so subsequent requests go straight to the healthy socket (~250ms)
    // instead of hitting the same dead HTTP/2 connection repeatedly.
    private val usePrivatePool = ConcurrentHashMap<String, Boolean>()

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
        val uri = parseRequestUri(request.url)
        val hostname = checkNotNull(uri.host).lowercase(java.util.Locale.ROOT)
        val host = "${uri.scheme.lowercase(java.util.Locale.ROOT)}://$hostname:${if (uri.port != -1) uri.port else if (uri.scheme.equals("https", true)) 443 else 80}"
        val isSeektable = request.method.equals("GET", true) && uri.scheme.equals("https", true) &&
            (uri.port == -1 || uri.port == 443) && hostname == "seektables.spotifycdn.com"
        if (isSeektable) {
            seektableCache[request.url]?.let { return it }
        }

        val exec = executor()
        val headers = uploadHeaders(request)
        val baseFlags = if (isCookieFreeHost(uri)) {
            GeckoWebExecutor.FETCH_FLAGS_NONE
        } else {
            GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS
        }
        val altFlags = GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS or GeckoWebExecutor.FETCH_FLAGS_PRIVATE
        val startPrivate = usePrivatePool[host] == true

        val isMelody = request.url.contains("/melody/v1/msg/batch", ignoreCase = true)
        val attemptTimeouts = if (isMelody) {
            longArrayOf(minOf(timeoutMs, 5_000L), minOf(timeoutMs, 5_000L))
        } else {
            longArrayOf(minOf(timeoutMs, 10_000L), minOf(timeoutMs, 10_000L))
        }
        val maxAttempts = attemptTimeouts.size
        var lastError: Throwable? = null
        var response: WebResponse? = null
        val contentType = headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value.orEmpty()
        val isTextBody = contentType.startsWith("text/", ignoreCase = true) ||
            contentType.startsWith("application/json", ignoreCase = true)
        for (attempt in 1..maxAttempts) {
            val builder = WebRequest.Builder(request.url)
                .method(request.method)
                .cacheMode(WebRequest.CACHE_MODE_NO_STORE)
            headers.forEach { (k, v) -> builder.addHeader(k, v) }
            request.body?.let { bytes ->
                if (isTextBody) {
                    builder.body(String(bytes, Charsets.UTF_8))
                } else {
                    val buf = ByteBuffer.allocateDirect(bytes.size)
                    buf.put(bytes)
                    buf.flip()
                    builder.body(buf)
                }
            }
            val webRequest = builder.build()
            val useAlt = if (attempt % 2 == 1) startPrivate else !startPrivate
            val flags = if (useAlt) altFlags else baseFlags
            val attemptTimeoutMs = attemptTimeouts[attempt - 1]
            try {
                val resp = withTimeoutOrNull(attemptTimeoutMs) {
                    suspendCancellableCoroutine<WebResponse> { cont ->
                        var resultRef: GeckoResult<WebResponse>? = null
                        cont.invokeOnCancellation { main.post { runCatching { resultRef?.cancel() } } }
                        val startFetch = Runnable {
                            if (!cont.isActive) return@Runnable
                            try {
                                val result = exec.fetch(webRequest, flags)
                                resultRef = result
                                result.accept(
                                    { r ->
                                        if (!cont.isActive) {
                                            runCatching { r?.body?.close() }
                                            return@accept
                                        }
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
                    if (attempt >= 2) usePrivatePool[host] = useAlt
                    response = resp
                    break
                }
                lastError = IOException("Necko timeout (${attemptTimeoutMs}ms, attempt $attempt)")
                if (attempt == maxAttempts) throw lastError
            } catch (e: IOException) {
                lastError = e
                if (attempt == maxAttempts) throw e
            }
        }
        val finalResponse = response ?: throw (lastError ?: IOException("Necko fetch failed"))

        // Own the stream before dispatching: cancellation may prevent the IO block
        // from ever running. Closing outside withContext also covers that path.
        val body = finalResponse.body
        val bodyBytes = try {
            withContext(Dispatchers.IO) { body?.readBytes() ?: ByteArray(0) }
        } finally {
            runCatching { body?.close() }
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

    private fun parseRequestUri(url: String): java.net.URI {
        val uri = try { java.net.URI(url) } catch (e: java.net.URISyntaxException) {
            throw IOException("Invalid HTTP request URI", e)
        }
        if ((!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) ||
            uri.host == null || uri.rawUserInfo != null) throw IOException("Invalid HTTP request origin")
        return uri
    }

    private fun isCookieFreeHost(uri: java.net.URI): Boolean {
        if (!uri.scheme.equals("https", true) || (uri.port != -1 && uri.port != 443)) return false
        val host = uri.host.lowercase(java.util.Locale.ROOT)
        return host == "spotifycdn.com" || host.endsWith(".spotifycdn.com") ||
            host == "apresolve.spotify.com"
    }

    private fun uploadHeaders(r: HttpRequest): Map<String, String> {
        val h = r.headers.filter { (key, value) ->
            !key.equals("accept-encoding", true) &&
                !isAppPackageHeader(key, value, app.packageName)
        }
        return if (r.body != null && h.keys.none { it.equals("content-type", true) }) {
            h + ("content-type" to "application/octet-stream")
        } else {
            h
        }
    }
}
