package app.myspoti.host.android

import android.content.Context
import android.os.Build
import app.myspoti.spotify.bridge.IpFamily
import app.myspoti.spotify.bridge.RelayRoute
import app.myspoti.spotify.bridge.RelayRoutes
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CompressionInterceptor
import okhttp3.Gzip
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.brotli.Brotli
import okhttp3.zstd.Zstd
import okio.Buffer
import okio.BufferedSource
import okio.InflaterSource
import okio.Source
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater

/** A relayed request's answer, whichever network stack carried it. */
internal class RelayAnswer(
    val code: Int,
    val headers: List<Pair<String, String>>,
    val text: String,
    val protocol: String,
    val tls: String?,
    val family: IpFamily?,
) {
    fun header(name: String): String? = headers.lastOrNull { it.first.equals(name, true) }?.second
}

/**
 * HTTP transport, route selection, Chrome-parity header assembly, and URL matching
 * for [ControlRelay]. Strips WebView-identifying headers (`X-Requested-With`, `Cookie`)
 * and routes across OkHttp (default / IPv4 / IPv6), Android 14+ [PlatformStack], and [CronetStack].
 */
internal object ControlRelayTransport {
    const val ACCEPT_ENCODING = "gzip, deflate, br, zstd"

    private object Deflate : CompressionInterceptor.DecompressionAlgorithm {
        override val encoding = "deflate"
        override fun decompress(compressedSource: BufferedSource): Source =
            InflaterSource(compressedSource, Inflater())
    }

    val DECODERS: List<CompressionInterceptor.DecompressionAlgorithm> = listOf(Gzip, Deflate, Brotli, Zstd)

    private val ZSTD_PROBE = byteArrayOf(
        0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte(), 0x04, 0x58, 0x11, 0x00,
        0x00, 0x6f, 0x6b, 0xf9.toByte(), 0x5c, 0x14, 0x16,
    )

    private val DECODING: CompressionInterceptor by lazy {
        val zstd = runCatching {
            Buffer().write(ZSTD_PROBE).let { Zstd.decompress(it) }
                .let { Buffer().apply { writeAll(it) } }.readUtf8() == "ok"
        }.getOrElse { e ->
            AppLog.d("relay: zstd decoder unavailable (${e.javaClass.simpleName}): Accept-Encoding without zstd")
            false
        }
        CompressionInterceptor(*DECODERS.filter { zstd || it !== Zstd }.toTypedArray())
    }

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .addInterceptor(DECODING)
            .eventListener(RelayEvents)
            .build()
    }

    private val v4Client by lazy { http.newBuilder().dns(FamilyDns(IpFamily.V4)).build() }
    private val v6Client by lazy { http.newBuilder().dns(FamilyDns(IpFamily.V6)).build() }

    private val RELAYED = Regex("^https://[a-z0-9-]+(\\.[a-z0-9-]+)*\\.spotify\\.com/(connect-state|track-playback)/v1/")
    private val NOT_RELAYED = Regex("^https://(accounts|challenge|www)\\.spotify\\.com/")
    private val REPORTS = Regex("^https://[a-z0-9-]+(\\.[a-z0-9-]+)*\\.spotify\\.com/melody/v1/msg/")
    private val COMMAND = Regex("/connect-state/v1/(player/command|connect/transfer)/")
    private val PLAYBACK_REPORT = Regex("/track-playback/v1/devices/[^/]+/state")
    private val NOT_CARRIED = setOf("host", "content-length", "connection", "accept-encoding", "x-requested-with", "cookie")

    val routes = RelayRoutes {
        when {
            Build.VERSION.SDK_INT >= 34 -> RelayRoute.HTTP_ENGINE
            CronetStack.available -> RelayRoute.CRONET
            else -> null
        }
    }

    fun resetConnections() = http.connectionPool.evictAll()

    fun isRelayed(url: String): Boolean =
        (RELAYED.containsMatchIn(url) || REPORTS.containsMatchIn(url)) && !NOT_RELAYED.containsMatchIn(url)

    fun isCommandUrl(url: String): Boolean = COMMAND.containsMatchIn(url)

    fun isPlaybackReportUrl(url: String): Boolean = PLAYBACK_REPORT.containsMatchIn(url)

    fun isSpotifyHttps(url: String): Boolean = runCatching {
        val u = URI(url)
        val h = u.host?.lowercase() ?: return false
        u.scheme == "https" && (h == "spotify.com" || h.endsWith(".spotify.com")) && !NOT_RELAYED.containsMatchIn(url)
    }.getOrDefault(false)

    fun shortRoute(route: RelayRoute): String = when (route) {
        RelayRoute.DEFAULT -> "okhttp"
        RelayRoute.IPV4 -> "okhttp-v4"
        RelayRoute.IPV6 -> "okhttp-v6"
        else -> route.name
    }

    fun routeLabel(route: RelayRoute): String = when (route) {
        RelayRoute.DEFAULT -> "okhttp(no cookies, chrome headers)"
        RelayRoute.IPV4 -> "okhttp-v4"
        RelayRoute.IPV6 -> "okhttp-v6"
        else -> route.name
    }

    fun relayHeaders(given: JSONObject, page: JSONObject?, userAgent: String, language: String, secChUa: String): Headers {
        val headers = Headers.Builder()
        given.keys().forEach { key ->
            if (key.lowercase() !in NOT_CARRIED) runCatching { headers.add(key, given.getString(key)) }
        }
        fun fromPage(name: String, fallback: String): String =
            page?.optString(name)?.takeIf { it.isNotEmpty() } ?: fallback
        headers["User-Agent"] = fromPage("userAgent", userAgent)
        headers["Origin"] = "https://open.spotify.com"
        headers["Referer"] = "https://open.spotify.com/"
        if (headers["Accept"] == null) headers["Accept"] = "*/*"
        if (headers["Priority"] == null) headers["Priority"] = "u=1, i"
        headers["Sec-Fetch-Site"] = "same-site"
        headers["Sec-Fetch-Mode"] = "cors"
        headers["Sec-Fetch-Dest"] = "empty"
        headers["Accept-Language"] = fromPage("acceptLanguage", language)
        headers["sec-ch-ua"] = fromPage("brands", secChUa)
        headers["sec-ch-ua-mobile"] = fromPage("mobile", "?0")
        headers["sec-ch-ua-platform"] = "\"${fromPage("platform", "Linux")}\""
        return headers.build()
    }

    private fun clientFor(route: RelayRoute): OkHttpClient = when (route) {
        RelayRoute.IPV4 -> v4Client
        RelayRoute.IPV6 -> v6Client
        else -> http
    }

    fun fetch(
        appContext: Context,
        route: RelayRoute,
        url: String,
        method: String,
        headers: Headers,
        sent: String?,
        done: (RelayAnswer?, String?) -> Unit,
    ) {
        if (route == RelayRoute.HTTP_ENGINE && Build.VERSION.SDK_INT >= 34) {
            PlatformStack.fetch(
                context = appContext,
                url = url,
                method = method,
                headers = headers,
                sent = sent,
                allowRedirect = ::isSpotifyHttps,
            ) { code, heads, text, protocol, error ->
                done(if (error == null) RelayAnswer(code, heads, text, protocol, null, null) else null, error)
            }
            return
        }
        if (route == RelayRoute.CRONET) {
            CronetStack.fetch(
                url = url,
                method = method,
                headers = headers,
                sent = sent,
                allowRedirect = ::isSpotifyHttps,
            ) { code, heads, text, protocol, error ->
                done(if (error == null) RelayAnswer(code, heads, text, protocol, null, null) else null, error)
            }
            return
        }
        val payload = if (method == "GET" || method == "HEAD") null else (sent ?: "").toByteArray().toRequestBody(null)
        val tag = RelayTag()
        val request = Request.Builder().url(url).headers(headers).method(method, payload).tag(RelayTag::class.java, tag).build()
        clientFor(route).newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = done(null, e.message)

            override fun onResponse(call: Call, response: Response) {
                val answer = runCatching {
                    response.use {
                        RelayAnswer(
                            it.code,
                            it.headers.map { h -> h.first to h.second },
                            it.body.string(),
                            it.protocol.toString(),
                            it.handshake?.tlsVersion?.javaName,
                            tag.family,
                        )
                    }
                }
                done(answer.getOrNull(), answer.exceptionOrNull()?.message)
            }
        })
    }

    /** Sends the previous page's deregistration DELETE with the new page's headers. */
    fun sayGoodbye(registrationUrl: String, headers: Headers, old: String, seq: Long, debuggable: Boolean) {
        val request = Request.Builder()
            .url(PlayerDeviceRecord.deviceUrl(registrationUrl, old))
            .headers(headers)
            .delete(PlayerDeviceRecord.goodbye(seq).toByteArray().toRequestBody(null))
            .build()
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                AppLog.d("previous player device: goodbye failed: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) = response.use {
                val tag = if (debuggable) " #${ControlRelayDiagnostics.shortHash(old)}" else ""
                AppLog.d("previous player device$tag taken off -> ${it.code}")
                if (it.code >= 400) AppLog.d("goodbye error body: ${it.body.string().take(200)}")
            }
        })
    }
}
