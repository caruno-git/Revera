package app.myspoti.engine.android

import android.content.Context
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The native playback engine's [Http] backed by Mozilla's **Necko** networking stack
 * ([GeckoWebExecutor] inside GeckoView), presenting Firefox/Gecko's native TLS, HTTP/2 and
 * HTTP/3 fingerprint instead of Chromium/Cronet or OkHttp.
 */
class NeckoHttp(context: Context, private val timeoutMs: Long = 30_000) : Http {
    private val app = context.applicationContext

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
        val exec = executor()
        val builder = WebRequest.Builder(request.url)
            .method(request.method)
            .cacheMode(WebRequest.CACHE_MODE_NO_STORE)

        val headers = uploadHeaders(request)
        headers.forEach { (k, v) -> builder.addHeader(k, v) }

        request.body?.let { bytes ->
            val buf = ByteBuffer.allocateDirect(bytes.size)
            buf.put(bytes)
            buf.flip()
            builder.body(buf)
        }

        val webRequest = builder.build()
        val response = withTimeout(timeoutMs) {
            suspendCancellableCoroutine<WebResponse> { cont ->
                val result = exec.fetch(webRequest, GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS)
                cont.invokeOnCancellation { runCatching { result.cancel() } }
                result.accept(
                    { resp ->
                        if (!cont.isActive) return@accept
                        if (resp == null) cont.resumeWithException(IOException("Necko returned null response"))
                        else cont.resume(resp)
                    },
                    { err ->
                        if (!cont.isActive) return@accept
                        cont.resumeWithException(
                            (err as? IOException) ?: IOException(err?.message ?: "Necko fetch failed", err),
                        )
                    },
                )
            }
        }

        val bodyBytes = withContext(Dispatchers.IO) {
            response.body?.use { it.readBytes() } ?: ByteArray(0)
        }
        val lowerHeaders = LinkedHashMap<String, String>(response.headers.size)
        for ((k, v) in response.headers) {
            lowerHeaders[k.lowercase()] = v
        }
        return HttpResponse(response.statusCode, lowerHeaders, bodyBytes)
    }

    private fun uploadHeaders(r: HttpRequest): Map<String, String> {
        val h = r.headers.filterKeys { !it.equals("accept-encoding", true) }
        return if (r.body != null && h.keys.none { it.equals("content-type", true) }) {
            h + ("content-type" to "application/octet-stream")
        } else {
            h
        }
    }
}
