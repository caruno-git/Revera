/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** One request from a script, on its own thread. */
fun interface ScriptHttp {
    fun request(method: String, url: String, headers: Map<String, String>, body: String?): Response
}

/** The network for scripts, paced, a failure tried again as long as the service asks to wait. */
class OkHttpScripts(
    client: OkHttpClient,
    private val paceMs: Long = 150,
    private val attempts: Int = 3,
    private val backoffMs: Long = 400,
    private val allowedUrl: ((String) -> Boolean)? = null,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) : ScriptHttp {
    private val safeClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private class InFlight {
        val cancelled = AtomicBoolean(false)
        val cancelLatch = CountDownLatch(1)
        val call = AtomicReference<Call?>(null)

        fun cancel() {
            cancelled.set(true)
            cancelLatch.countDown()
            call.getAndSet(null)?.cancel()
        }

        fun awaitCancelOrDelay(delayMs: Long): Boolean {
            if (cancelled.get() || Thread.currentThread().isInterrupted) return true
            if (delayMs <= 0L) return false
            return try {
                cancelLatch.await(delayMs, TimeUnit.MILLISECONDS) || cancelled.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                true
            }
        }
    }

    private val activeFlights = ConcurrentHashMap.newKeySet<InFlight>()
    private val paceLock = Any()
    private var nextAt = 0L

    /** Cancels any in-flight HTTP call or retry/pacing wait (used when the calling coroutine is cancelled). */
    internal fun cancelActive() {
        for (flight in activeFlights) {
            flight.cancel()
        }
    }

    override fun request(method: String, url: String, headers: Map<String, String>, body: String?): Response {
        val flight = InFlight()
        activeFlights.add(flight)
        try {
            return executeWithRetries(flight, method, url, headers, body)
        } finally {
            activeFlights.remove(flight)
        }
    }

    private fun executeWithRetries(
        flight: InFlight,
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
    ): Response {
        var attempt = 0
        var failure: IOException? = null
        while (attempt < attempts) {
            if (flight.cancelled.get() || Thread.currentThread().isInterrupted) throw IOException("cancelled")
            if (attempt > 0 && flight.awaitCancelOrDelay(backoffMs shl (attempt - 1))) {
                throw IOException("cancelled")
            }
            attempt++
            val waitMs = synchronized(paceLock) {
                val now = System.currentTimeMillis()
                val slot = maxOf(now, nextAt)
                nextAt = slot + paceMs
                slot - now
            }
            if (waitMs > 0L && flight.awaitCancelOrDelay(waitMs)) {
                throw IOException("cancelled")
            }
            try {
                val r = executeWithCheckedRedirects(flight, method, url, headers, body)
                if (r.status != 429 && r.status < 500) return r
                if (attempt == attempts) return r
            } catch (e: IOException) {
                failure = e
                if (flight.cancelled.get() || Thread.currentThread().isInterrupted) throw e
            }
        }
        throw failure ?: IOException("no answer")
    }

    private fun executeWithCheckedRedirects(
        flight: InFlight,
        initialMethod: String,
        initialUrl: String,
        headers: Map<String, String>,
        initialBody: String?,
    ): Response {
        var currentUrl = initialUrl
        var currentMethod = initialMethod
        var currentBody = initialBody
        var hops = 0
        while (true) {
            if (flight.cancelled.get() || Thread.currentThread().isInterrupted) throw IOException("cancelled")
            val builder = Request.Builder().url(currentUrl)
            headers.forEach { (k, v) -> builder.header(k, v) }
            if (currentBody != null) {
                builder.method(currentMethod, currentBody.toRequestBody((headers["Content-Type"] ?: "application/json").toMediaType()))
            } else {
                builder.method(currentMethod, null)
            }
            val call = safeClient.newCall(builder.build())
            flight.call.set(call)
            if (flight.cancelled.get()) {
                call.cancel()
                throw IOException("cancelled")
            }
            try {
                call.execute().use { resp ->
                    val code = resp.code
                    if (code in REDIRECT_CODES) {
                        val location = resp.header("Location")
                        if (!location.isNullOrBlank()) {
                            if (hops >= MAX_REDIRECTS) throw IOException("too many redirects")
                            val resolvedUrl = resp.request.url.resolve(location)
                                ?: throw IOException("invalid redirect url")
                            val resolved = resolvedUrl.toString()
                            if (allowedUrl != null) {
                                if (!allowedUrl.invoke(resolved)) throw IOException("redirect host not allowed")
                            } else if (resolvedUrl.scheme != "https") {
                                throw IOException("redirect must use https")
                            }
                            hops++
                            currentUrl = resolved
                            if (code == 303 || ((code == 301 || code == 302) && currentMethod == "POST")) {
                                currentMethod = "GET"
                                currentBody = null
                            }
                            return@use
                        }
                    }
                    val source = resp.body.source()
                    if (source.request(maxBytes.toLong() + 1L) && source.buffer.size > maxBytes) {
                        throw IOException("response too large")
                    }
                    val text = source.readUtf8()
                    return Response(code, text)
                }
            } finally {
                flight.call.compareAndSet(call, null)
            }
        }
    }

    companion object {
        private const val DEFAULT_MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
