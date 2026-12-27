package com.music.spotui.extensions

import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.SafeNet
import com.music.spotui.data.DataSaver
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * SafeNet-routed HTTPS client and small disk cache backing [ExtensionUpdates] and [ExtensionStore].
 */
internal object ExtensionUpdateHttp {
    private const val MAX_REDIRECTS = 5
    private const val MAX_TEXT = 512 * 1024

    private val httpClient by lazy {
        SafeNet.client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** https only, no cookies, routed through [SafeNet.client] with manual redirect validation and cross-origin Authorization stripping. */
    fun get(
        url: String,
        max: Int,
        follow: Boolean = true,
        accept: String? = null,
        method: String = "GET",
        body: String? = null,
        token: String? = null,
    ): ExtensionUpdates.Answer {
        val initial = url.toHttpUrlOrNull()
        if (initial == null || initial.scheme != "https" || initial.host.isBlank()) {
            throw ExtensionException("an https address is needed")
        }
        SafeNet.checkUrlHost(initial.host)
        if (DataSaver.active) throw ExtensionException("the data saver is on")
        var currentUrl: HttpUrl = initial
        var currentMethod = method
        var currentBody = body
        var redirects = 0
        while (true) {
            val sameOrigin = currentUrl.scheme == initial.scheme && currentUrl.host == initial.host && currentUrl.port == initial.port
            val rb = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "Revera-Extensions/1")
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
            accept?.let { rb.header("Accept", it) }
            if (token != null && sameOrigin) rb.header("Authorization", "Bearer $token")
            val reqBody = when {
                currentBody != null -> currentBody.toByteArray().toRequestBody(
                    (if (currentBody.startsWith("{")) "application/json" else "application/x-www-form-urlencoded").toMediaType(),
                )
                currentMethod == "POST" || currentMethod == "PUT" || currentMethod == "PATCH" -> ByteArray(0).toRequestBody(null)
                else -> null
            }
            rb.method(currentMethod, reqBody)
            httpClient.newCall(rb.build()).execute().use { r ->
                val status = r.code
                val location = r.header("Location")
                if (follow && location != null && status in setOf(301, 302, 303, 307, 308)) {
                    if (++redirects > MAX_REDIRECTS) throw ExtensionException("too many redirects")
                    val next = currentUrl.resolve(location) ?: throw ExtensionException("invalid redirect address")
                    if (next.scheme != "https" || next.host.isBlank()) throw ExtensionException("an https address is needed")
                    SafeNet.checkUrlHost(next.host)
                    if (status == 303 || ((status == 301 || status == 302) && currentMethod == "POST")) {
                        currentMethod = "GET"
                        currentBody = null
                    }
                    currentUrl = next
                    return@use
                }
                val bytes = if (status in 200..299) {
                    r.body.byteStream().use { s ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = s.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > max) throw ExtensionException("larger than ${max / 1024} KB")
                        }
                        out.toByteArray()
                    }
                } else null
                return ExtensionUpdates.Answer(status, bytes, location, currentUrl.toString())
            }
        }
    }

    /**
     * [url]'s body, from the cache when younger than [maxAgeMs], else fetched and kept; null on 404.
     * [force] (Refresh) skips the cache and reports a failure instead of falling back to the old copy.
     */
    fun cached(url: String, maxAgeMs: Long, max: Int = MAX_TEXT, force: Boolean = false): String? {
        val f = File(Extensions.dir, "cache/" + ExtensionPackage.sha256(url.toByteArray()).take(24))
        if (!force && f.isFile && System.currentTimeMillis() - f.lastModified() < maxAgeMs) return f.readText().ifEmpty { null }
        val a = runCatching {
            get(url, max, accept = if (url.startsWith("https://api.github.com/")) "application/vnd.github+json" else null)
        }.getOrElse {
            if (f.isFile && !force) return f.readText().ifEmpty { null } else throw it
        }
        if (a.status == 404) {
            writeAtomically(f, "")
            return null
        }
        if (a.status !in 200..299) {
            // A rate limit (403 / 429) keeps the old copy even on Refresh: hosts allow few searches a minute without an account.
            val limited = a.status == 403 || a.status == 429
            if (f.isFile && (!force || limited)) return f.readText().ifEmpty { null }
            val host = runCatching { URI(url).host }.getOrNull() ?: "the host"
            val suffix = if (limited) " (too many requests: try again in a few minutes)" else ""
            throw ExtensionException("$host answered ${a.status}$suffix")
        }
        val text = a.body?.decodeToString().orEmpty()
        writeAtomically(f, text)
        return text
    }
}
