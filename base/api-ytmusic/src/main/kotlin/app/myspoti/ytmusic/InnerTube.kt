/* SPDX-License-Identifier: GPL-3.0-only
 *
 * The request shape (the WEB_REMIX client, the X-Origin and auth headers) follows InnerTune
 * (https://github.com/z-huang/InnerTune, GPL-3.0, innertube/.../InnerTube.kt). No API key is sent.
 */
package app.myspoti.ytmusic

import app.myspoti.api.account.SignedOut
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The web app's own API (`music.youtube.com/youtubei/v1/…`) on the user's session: the cookies of
 * their sign-in ([cookies], read from the host's browser when asked) and the auth header made from
 * them. Reads browse, search and watch-next, and applies supported menu commands on explicit user actions.
 * It does not extract media streams. [clientVersion] is the web app's own, read from the page when it is up.
 */
class InnerTube(
    private val http: OkHttpClient,
    private val cookies: suspend () -> String?,
    private val clientVersion: () -> String = { DEFAULT_CLIENT_VERSION },
    private val language: () -> String = { "en" },
    private val country: () -> String = { "US" },
    private val userAgent: String = DESKTOP_USER_AGENT,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private class CachedCookie(val header: String, val sapisid: String, val atMs: Long)

    private val cookieLock = Mutex()
    @Volatile private var cachedAuth: CachedCookie? = null

    /** Incremented on library/rating mutations so [YtmLibrary] drops stale pagination cursors. */
    internal val mutationVersion = AtomicLong(0L)

    /** Drops the cached cookie header (e.g. on sign-out or account switch). */
    fun invalidateCookies() { cachedAuth = null }

    private suspend fun cookieAuth(): CachedCookie? {
        val now = System.currentTimeMillis()
        cachedAuth?.takeIf { now - it.atMs < COOKIE_CACHE_MS }?.let { return it }
        return cookieLock.withLock {
            val t = System.currentTimeMillis()
            cachedAuth?.takeIf { t - it.atMs < COOKIE_CACHE_MS }?.let { return@withLock it }
            val fresh = cookies()
            val sid = Ytm.sapisid(fresh)
            if (fresh != null && sid != null) {
                CachedCookie(fresh, sid, System.currentTimeMillis()).also { cachedAuth = it }
            } else {
                cachedAuth = null
                null
            }
        }
    }

    suspend fun browse(browseId: String, params: String? = null): JsonObject = post("browse", body {
        put("browseId", browseId)
        if (!params.isNullOrBlank()) put("params", params)
    })

    /** Execute only the supported service commands supplied by YTM's own item menus. */
    suspend fun execute(command: JsonObject) {
        val feedback = command.obj("feedbackEndpoint")
        val like = command.obj("likeEndpoint")
        val edit = command.obj("playlistEditEndpoint")
        when {
            feedback != null -> executeFeedback(feedback)
            like != null -> executeLike(like)
            edit != null -> executePlaylistEdit(edit)
            else -> throw IllegalArgumentException("Unsupported YouTube Music action")
        }
        mutationVersion.incrementAndGet()
    }

    private suspend fun executeFeedback(feedback: JsonObject) {
        val token = feedback.str("feedbackToken")?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("YTM feedback token missing")
        val responses = post("feedback", body { put("feedbackTokens", JsonArray(listOf(JsonPrimitive(token)))) }).arr("feedbackResponses")
        check(responses?.any { it.asObj()?.bool("isProcessed") == true } == true &&
            responses.none { it.asObj()?.bool("isProcessed") == false }) { "YouTube Music did not apply the action" }
    }

    private suspend fun executeLike(like: JsonObject) {
        val endpoint = when (like.str("status")) {
            "LIKE" -> "like/like"; "INDIFFERENT" -> "like/removelike"; "DISLIKE" -> "like/dislike"
            else -> throw IllegalArgumentException("Unsupported YTM rating")
        }
        val target = like.obj("target") ?: throw IllegalArgumentException("YTM rating target missing")
        require(target.keys.any { it == "videoId" || it == "playlistId" }) { "Unsupported YTM rating target" }
        post(endpoint, body { put("target", target); like["likeParams"]?.let { put("params", it) } })
    }

    private suspend fun executePlaylistEdit(edit: JsonObject) {
        require(!edit.str("playlistId").isNullOrBlank())
        val status = post("browse/edit_playlist", body { edit.forEach { (k, v) -> put(k, v) } }).str("status")
        check(status == null || status == "STATUS_SUCCEEDED") { "YouTube Music refused playlist edit" }
    }

    /** The next page of a list, by the token its previous page gave. */
    suspend fun browseMore(token: String): JsonObject =
        post("browse", body { put("continuation", token) }, mapOf("ctoken" to token, "continuation" to token, "type" to "next"))

    suspend fun search(query: String): JsonObject = post("search", body { put("query", query) })

    /** The watch-next list of a song: its own row first (title, artists, album, length). */
    suspend fun next(videoId: String): JsonObject = post("next", body { put("videoId", videoId); put("isAudioOnly", true) })

    internal suspend fun request(endpoint: String, payload: JsonObject): JsonObject =
        post(endpoint, body { payload.forEach { (k, v) -> put(k, v) } }).also {
            if (endpoint.contains("edit") || endpoint.startsWith("like/") || endpoint == "feedback") mutationVersion.incrementAndGet()
        }

    private inline fun body(fill: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", clientVersion())
                put("hl", language())
                put("gl", country())
            }
        }
        fill()
    }

    private suspend fun post(endpoint: String, body: JsonObject, query: Map<String, String> = emptyMap()): JsonObject {
        val auth = cookieAuth() ?: throw SignedOut(Ytm.PROVIDER)
        val request = Request.Builder()
            .url(BASE_URL.newBuilder().addPathSegments(endpoint).addQueryParameter("prettyPrint", "false")
                .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build())
            .post(body.toString().toRequestBody(JSON))
            .header("User-Agent", userAgent)
            .header("Origin", Ytm.ORIGIN)
            .header("X-Origin", Ytm.ORIGIN)
            .header("Referer", Ytm.HOME_URL)
            .header("X-Goog-AuthUser", "0")
            .header("X-YouTube-Client-Name", CLIENT_NAME_NUMBER)
            .header("X-YouTube-Client-Version", clientVersion())
            .header("Cookie", auth.header)
            .header("Authorization", Ytm.authorization(auth.sapisid, nowSeconds()))
            .build()
        val call = http.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val answer = response.use { r ->
                            if (r.code == 401 || r.code == 403) {
                                invalidateCookies()
                                throw SignedOut(Ytm.PROVIDER)
                            }
                            if (!r.isSuccessful) throw YtmHttpFailure(r.code, r.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1000L))
                            val text = r.body.string()
                            val parsed = try { json.parseToJsonElement(text) as? JsonObject } catch (_: SerializationException) { null }
                                ?: throw IOException("${Ytm.PROVIDER}: $endpoint answer is not JSON")
                            if (parsed["error"] != null) throw IOException("${Ytm.PROVIDER}: $endpoint rejected the action")
                            parsed
                        }
                        if (cont.isActive) cont.resume(answer)
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            })
        }
    }

    companion object {
        private const val COOKIE_CACHE_MS = 30_000L
        /** The web app's version when the page has not said its own yet (it answers older ones too). */
        const val DEFAULT_CLIENT_VERSION = "1.20251103.01.00"
        /** WEB_REMIX's number in the client-name header. */
        private const val CLIENT_NAME_NUMBER = "67"
        const val DESKTOP_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        private val BASE_URL = "${Ytm.ORIGIN}/youtubei/v1".toHttpUrl()
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** Safe structured failure: response bodies, cookies and authorization are never propagated. */
class YtmHttpFailure(val status: Int, val retryAfterMs: Long?) : IOException("YouTube Music HTTP $status")
