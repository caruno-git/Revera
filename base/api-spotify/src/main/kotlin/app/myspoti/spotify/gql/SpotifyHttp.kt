package app.myspoti.spotify.gql

import app.myspoti.spotify.bridge.Bridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class HttpException(val code: Int, message: String) : Exception("HTTP $code: $message")

/**
 * Where the host keeps the client token across launches, per client device id (the token is
 * minted for one): it lasts about 14 days, and minting one at every launch cost a round trip
 * before the first fresh read, and showed Spotify a pattern no browser tab has.
 */
interface ClientTokenStore {
    fun load(deviceId: String): String?
    fun save(deviceId: String, text: String)
}

/**
 * Direct HTTP to Spotify with the Web Player's credentials: the web token from the bridge,
 * and a client token minted here and kept about 14 days.
 */
class SpotifyHttp(
    private val http: OkHttpClient,
    bridge: Bridge,
    private val language: String = "en",
    private val browserUserAgent: String? = null,
    deviceId: String = UUID.randomUUID().toString(),
    tokenStore: ClientTokenStore? = null,
) {
    private val tokenManager = SpotifyHttpTokens(http, bridge, browserUserAgent, deviceId, tokenStore)

    /**
     * Another account's device id (each account kept here has its own, so Spotify is not shown
     * several accounts on one client): the client token minted for the last one is dropped.
     */
    fun useDeviceId(id: String) = tokenManager.useDeviceId(id)

    /** Drops the cached web token (it belongs to one account); the client token is kept. */
    suspend fun forgetWebToken() = tokenManager.forgetWebToken()

    /** The credentials [send] uses, for a client on another HTTP stack (the native playback engine). */
    class Credentials(
        val accessToken: String,
        val accessExpiresAtMs: Long,
        val clientId: String,
        /** The page's `clientVersion` (`spotify-app-version`). */
        val appVersion: String,
        val clientToken: String,
        /** The `js_sdk_data.device_id` the client token was minted with. */
        val clientDeviceId: String,
    )

    /**
     * The web token from the page and the client token kept here, refreshed exactly as for [send]:
     * [forceRefresh] (after a 401 elsewhere) asks the page for a new web token.
     */
    suspend fun credentials(forceRefresh: Boolean = false): Credentials = tokenManager.credentials(forceRefresh)

    /** True when the page's token belongs to a signed-in user. */
    suspend fun isSignedIn(): Boolean = tokenManager.isSignedIn()

    /** What the token in hand says (null: none yet), without asking the page; for logs only. */
    fun signedInHint(): Boolean? = tokenManager.signedInHint()

    /** Whether a request can go out now without the page (a token in hand or kept from the last launch). */
    fun hasToken(): Boolean = tokenManager.hasToken()

    private fun Request.Builder.applyAccountHeaders(w: SpotifyWebToken, c: SpotifyClientToken): Request.Builder {
        header("authorization", "Bearer ${w.access}")
            .header("client-token", c.value)
            .header("spotify-app-version", w.appVersion)
        return if (SpotifyDesktopClientToken.isDesktopClientId(w.clientId)) {
            header("app-platform", SpotifyDesktopClientToken.desktopAppPlatform())
        } else {
            header("app-platform", "WebPlayer")
                .header("origin", "https://open.spotify.com")
                .header("referer", "https://open.spotify.com/")
        }
    }

    /** Sends a request with browser headers. Returns the status and body text. */
    suspend fun send(
        method: String,
        url: String,
        body: String? = null,
        contentType: String = JSON_TYPE,
        accept: String = "application/json",
        cancellable: Boolean = method == "GET",
    ): Pair<Int, String> {
        requireSpotifyHttps(url)
        val (w, c) = tokenManager.tokens()
        val builder = Request.Builder().url(url)
            .applyAccountHeaders(w, c)
            .header("accept", accept)
            .header("accept-language", language)
            .header("user-agent", browserUserAgent ?: USER_AGENT)
        // Bytes keep the content type exactly as given (OkHttp appends a charset to String bodies).
        builder.method(
            method,
            body?.toByteArray()?.toRequestBody(mediaTypeFor(contentType))
                ?: if (method == "GET" || method == "DELETE") null else EMPTY_BODY,
        )
        val call = http.newCall(builder.build())
        val result = if (cancellable) call.executeCancellable()
        else withContext(Dispatchers.IO) { call.execute().use { it.code to it.body.string() } }
        if (result.first == 401) tokenManager.clearWebTokenOnUnauthorized(clearStored = true)
        return result
    }

    /** Runs the call asynchronously via OkHttp enqueue; when the coroutine is cancelled, the call is cancelled at once. */
    private suspend fun Call.executeCancellable(): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { it.code to it.body.string() }
                    if (cont.isActive) cont.resume(result)
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    /** What [sendRaw] got back: the status, lower-case header names (values joined by ", "), the body text. */
    data class RawResponse(val status: Int, val headers: Map<String, String>, val body: String)

    /**
     * Any method on a Spotify address, for the extensions' raw door. `*.spotify.com` gets the
     * account's credentials as every other call here; `*.spotifycdn.com` gets none.
     */
    suspend fun sendRaw(method: String, url: String, body: ByteArray?, headers: Map<String, String>): RawResponse {
        val target = url.toHttpUrl()
        val kind = rawTarget(target.scheme, target.host) ?: throw IllegalArgumentException("not a Spotify address: ${target.host}")
        val m = method.uppercase()
        require(m in RAW_METHODS) { "method $method" }
        val extra = headers.filterKeys { it.lowercase() !in RAW_DROPPED }
        val contentType = extra.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: JSON_TYPE
        val builder = Request.Builder().url(target)
        if (kind == RawTarget.ACCOUNT) {
            val (w, c) = tokenManager.tokens()
            builder.applyAccountHeaders(w, c)
        }
        builder.header("accept", "application/json")
            .header("accept-language", language)
            .header("user-agent", browserUserAgent ?: USER_AGENT)
        extra.forEach { (k, v) -> if (!k.equals("content-type", true)) builder.header(k, v) }
        val payload = body?.toRequestBody(mediaTypeFor(contentType))
            ?: if (m == "GET" || m == "HEAD" || m == "DELETE") null else EMPTY_BODY
        builder.method(m, payload)
        val result = withContext(Dispatchers.IO) {
            http.newCall(builder.build()).execute().use { r ->
                RawResponse(
                    r.code,
                    r.headers.names().associate { n -> n.lowercase() to r.headers.values(n).joinToString(", ") },
                    if (m == "HEAD") "" else r.body.string(),
                )
            }
        }
        if (result.status == 401 && kind == RawTarget.ACCOUNT) tokenManager.clearWebTokenOnUnauthorized(clearStored = false)
        return result
    }

    /** A protobuf call on a spclient service: the account's credentials and headers, bytes in and out. */
    suspend fun sendProto(method: String, url: String, body: ByteArray?): Pair<Int, ByteArray> {
        requireSpotifyHttps(url)
        val (w, c) = tokenManager.tokens()
        val request = Request.Builder().url(url)
            .applyAccountHeaders(w, c)
            .header("accept", "application/x-protobuf")
            .header("accept-language", language)
            .header("user-agent", browserUserAgent ?: USER_AGENT)
            .method(method, body?.toRequestBody(PROTO_MEDIA_TYPE) ?: if (method == "GET" || method == "DELETE") null else EMPTY_BODY)
            .build()
        val result = withContext(Dispatchers.IO) { http.newCall(request).execute().use { it.code to it.body.bytes() } }
        if (result.first == 401) tokenManager.clearWebTokenOnUnauthorized(clearStored = false)
        return result
    }

    suspend fun getJson(url: String): JsonElement? {
        val (code, text) = send("GET", url)
        return when (code) {
            200 -> Bridge.json.parseToJsonElement(text)
            204, 404 -> null
            else -> throw HttpException(code, text.take(200))
        }
    }

    /** Who a raw request may go to: the account's own hosts (with its credentials) or Spotify's public CDN. */
    enum class RawTarget { ACCOUNT, PUBLIC }

    companion object {
        private val RAW_METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
        /** The credentials and what the transport sets itself: never taken from an extension. */
        private val RAW_DROPPED = setOf(
            "authorization", "client-token", "cookie", "host", "content-length", "connection", "transfer-encoding",
            "x-requested-with", "origin", "referer", "app-platform", "spotify-app-version",
        )

        /** Enforces HTTPS on `spotify.com` or `*.spotify.com` before attaching account credentials. */
        internal fun requireSpotifyHttps(url: String) {
            val parsed = url.toHttpUrl()
            val host = parsed.host.lowercase()
            require(parsed.scheme == "https" && (host == "spotify.com" || host.endsWith(".spotify.com"))) {
                "not a Spotify HTTPS host: $host"
            }
        }

        /** [RawTarget] for https on `spotify.com` / `*.spotify.com` / `spotifycdn.com` / `*.spotifycdn.com`; null for anything else. */
        fun rawTarget(scheme: String, host: String): RawTarget? {
            if (scheme != "https") return null
            val h = host.lowercase()
            return when {
                h == "spotify.com" || h.endsWith(".spotify.com") -> RawTarget.ACCOUNT
                h == "spotifycdn.com" || h.endsWith(".spotifycdn.com") -> RawTarget.PUBLIC
                else -> null
            }
        }

        /** How long a signed-in check answers from the token just fetched (see isSignedIn). */
        const val SIGNED_IN_FRESH_MS = 10_000L
        const val JSON_TYPE = "application/json;charset=UTF-8"
        const val USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/155.0.0.0 Safari/537.36"

        private val JSON_MEDIA_TYPE = JSON_TYPE.toMediaType()
        private val PLAIN_JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val PROTO_MEDIA_TYPE = "application/x-protobuf".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)

        private fun mediaTypeFor(type: String) = when (type) {
            JSON_TYPE -> JSON_MEDIA_TYPE
            "application/json" -> PLAIN_JSON_MEDIA_TYPE
            else -> type.toMediaType()
        }
    }
}
