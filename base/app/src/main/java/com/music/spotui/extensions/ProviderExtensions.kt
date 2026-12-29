package com.music.spotui.extensions

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.myspoti.catalog.MetadataProvider
import app.myspoti.extensions.Action
import app.myspoti.extensions.AudioQuery
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.Hook
import app.myspoti.extensions.HttpRequest
import app.myspoti.extensions.HttpResponse
import app.myspoti.extensions.ProviderSpec
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.HiddenPageHost
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AccountProviderPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Service-agnostic registry and session host for ALL music-service provider extensions
 * (built-in or third-party) that declare `"provider": { ... }` in `manifest.json`.
 *
 * Adding a new music service requires ZERO Kotlin code: install the extension and it appears
 * in Onboarding, Settings, Home, Search, Library, and Catalog automatically.
 */
object ProviderExtensions {
    data class ProviderInfo(val extensionId: String, val name: String, val spec: ProviderSpec)

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val sessions = ConcurrentHashMap<String, HiddenPageHost>()
    private val _signedIn = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val signedInState: StateFlow<Map<String, Boolean>> = _signedIn.asStateFlow()

    /** Holds the extensionId requesting the generic WebView sign-in dialog, or null. */
    val signInRequests = MutableStateFlow<String?>(null)

    /** Bumped whenever any provider extension calls `myspoti.provider.notifyChanged()`. */
    val contentVersion = MutableStateFlow(0L)

    fun installed(): List<ProviderInfo> {
        if (!Extensions.isReady) return emptyList()
        return Extensions.registry.value.extensions.mapNotNull { ext ->
            if (!ext.enabled || Action.PROVIDER_API.key !in ext.granted) return@mapNotNull null
            val spec = Extensions.manifest(ext.id)?.provider ?: return@mapNotNull null
            ProviderInfo(ext.id, ext.name, spec)
        }
    }

    fun keys(): Set<String> = installed().map { it.spec.key }.toSet()
    fun byExtensionId(extensionId: String): ProviderInfo? = installed().firstOrNull { it.extensionId == extensionId }
    fun byKey(key: String): ProviderInfo? = installed().firstOrNull { it.spec.key == key }
    fun byUri(uri: String): ProviderInfo? = uri.substringBefore(':', "").takeIf { it.isNotBlank() }?.let(::byKey)
    fun active(): ProviderInfo? = byKey(AccountProviderPref.id)

    fun isSignedIn(extensionId: String): Boolean = _signedIn.value[extensionId] == true

    fun hostFor(ctx: Context, info: ProviderInfo): HiddenPageHost = sessions.getOrPut(info.extensionId) {
        val profile = if (info.spec.key == "ytmusic") "ytmusic" else "ext-${info.spec.key}"
        val urls = info.spec.sessionUrls.ifEmpty { listOf(info.spec.origin) }
        HiddenPageHost(ctx, profile, info.spec.origin, urls, if (MyspotiRuntime.isStarted) MyspotiRuntime.host.userAgent else null)
    }

    fun cookieMatch(cookieHeader: String?, spec: ProviderSpec): String? {
        if (cookieHeader.isNullOrBlank()) return null
        val names = listOfNotNull(spec.authCookie, spec.fallbackAuthCookie)
        if (names.isEmpty()) return cookieHeader.takeIf { it.isNotBlank() }
        for (name in names) {
            cookieHeader.split(';').forEach { part ->
                val eq = part.indexOf('=')
                if (eq > 0 && part.substring(0, eq).trim() == name) {
                    val value = part.substring(eq + 1).trim()
                    if (value.isNotEmpty()) return value
                }
            }
        }
        return null
    }

    suspend fun refreshSession(ctx: Context, extensionId: String): Boolean {
        val info = byExtensionId(extensionId) ?: return false
        val host = hostFor(ctx, info)
        val header = withContext(Dispatchers.Main.immediate) { host.header(info.spec.origin) }
        val ok = if (info.spec.authCookie == null) true else cookieMatch(header, info.spec) != null
        _signedIn.value = _signedIn.value + (extensionId to ok)
        return ok
    }

    suspend fun refreshAllSessions(ctx: Context) {
        installed().forEach { info ->
            try {
                refreshSession(ctx, info.extensionId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("provider ${info.extensionId}: session refresh failed: ${e.message}")
            }
        }
    }

    fun markSignedIn(extensionId: String, ok: Boolean) {
        _signedIn.value = _signedIn.value + (extensionId to ok)
        contentVersion.value++
    }

    suspend fun signOut(ctx: Context, extensionId: String) {
        val info = byExtensionId(extensionId) ?: return
        val host = sessions[extensionId] ?: hostFor(ctx, info)
        withContext(Dispatchers.Main.immediate) { host.clear() }
        _signedIn.value = _signedIn.value + (extensionId to false)
        contentVersion.value++
    }

    // ── Generic host bridge for `myspoti.provider.*` ──

    suspend fun http(ctx: Context, extensionId: String, req: HttpRequest): HttpResponse {
        val info = byExtensionId(extensionId) ?: throw ExtensionException("extension declares no provider")
        if (DataSaver.active) throw IllegalStateException("the data saver is on")
        val spec = info.spec
        val host = hostFor(ctx, info)
        val cookieHeader = if (spec.authScheme == "none") null else withContext(Dispatchers.Main.immediate) { host.header(spec.origin) }
        val client = MyspotiRuntime.apiHttp.newBuilder()
            .callTimeout(req.timeout.toLong().coerceIn(1_000L, 30_000L), TimeUnit.MILLISECONDS)
            .build()
        val rb = Request.Builder().url(req.url)
        req.headers.forEach { (k, v) ->
            if (!k.equals("cookie", true) && !k.equals("authorization", true) && !k.equals("host", true)) {
                rb.header(k, v)
            }
        }
        applyProviderAuth(rb, extensionId, info, cookieHeader)
        val contentType = req.headers.entries.firstOrNull { it.key.equals("content-type", true) }
            ?.value?.toMediaTypeOrNull() ?: "application/json".toMediaTypeOrNull()
        val body = req.body?.toRequestBody(contentType)
        val method = req.method.uppercase()
        val requestBody = if (method == "GET" || method == "HEAD") null else (body ?: ByteArray(0).toRequestBody(null))
        rb.method(method, requestBody)
        return withContext(Dispatchers.IO) {
            client.newCall(rb.build()).execute().use { r ->
                if (r.code == 401 || r.code == 403) _signedIn.value = _signedIn.value + (extensionId to false)
                val headers = LinkedHashMap<String, String>()
                for (i in 0 until r.headers.size) headers[r.headers.name(i)] = r.headers.value(i)
                HttpResponse(r.code, headers, r.body.string())
            }
        }
    }

    private fun applyProviderAuth(
        rb: Request.Builder,
        extensionId: String,
        info: ProviderInfo,
        cookieHeader: String?,
    ) {
        val spec = info.spec
        if (!cookieHeader.isNullOrBlank()) rb.header("Cookie", cookieHeader)
        if (spec.authScheme == "sapisidhash") {
            val sid = cookieMatch(cookieHeader, spec) ?: run {
                _signedIn.value = _signedIn.value + (extensionId to false)
                throw IllegalStateException("${info.name}: not signed in")
            }
            if (_signedIn.value[extensionId] != true) _signedIn.value = _signedIn.value + (extensionId to true)
            val nowSec = System.currentTimeMillis() / 1000L
            val sha1 = MessageDigest.getInstance("SHA-1").digest("$nowSec $sid ${spec.origin}".toByteArray())
                .joinToString("") { "%02x".format(it) }
            rb.header("Origin", spec.origin)
            rb.header("X-Origin", spec.origin)
            rb.header("Referer", "${spec.origin}/")
            rb.header("X-Goog-AuthUser", "0")
            rb.header("Authorization", "SAPISIDHASH ${nowSec}_$sha1")
        } else if (spec.authCookie != null && cookieMatch(cookieHeader, spec) != null && _signedIn.value[extensionId] != true) {
            _signedIn.value = _signedIn.value + (extensionId to true)
        }
    }

    private fun readCookiesNow(ctx: Context, info: ProviderInfo): Boolean {
        if (info.spec.authCookie == null) return true
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return cookieMatch(hostFor(ctx, info).cookies().getCookie(info.spec.origin), info.spec) != null
        }
        val latch = CountDownLatch(1)
        var ok = false
        mainHandler.post {
            ok = runCatching { cookieMatch(hostFor(ctx, info).cookies().getCookie(info.spec.origin), info.spec) != null }
                .getOrDefault(false)
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        return ok
    }

    fun sessionJson(ctx: Context, extensionId: String): String {
        val info = byExtensionId(extensionId) ?: return """{"signedIn":false,"active":false}"""
        val signedIn = _signedIn.value[extensionId] ?: readCookiesNow(ctx, info).also {
            _signedIn.value = _signedIn.value + (extensionId to it)
        }
        return JSONObject()
            .put("signedIn", signedIn)
            .put("active", AccountProviderPref.id == info.spec.key)
            .put("key", info.spec.key)
            .toString()
    }

    fun action(ctx: Context, extensionId: String, op: String, arg: String?): String {
        byExtensionId(extensionId) ?: throw ExtensionException("extension declares no provider")
        when (op) {
            "signIn" -> signInRequests.value = extensionId
            "signOut" -> MyspotiRuntime.scope.launch { signOut(ctx, extensionId) }
            "notifyChanged" -> contentVersion.value++
            else -> throw ExtensionException("unknown provider action: $op")
        }
        return """{"ok":true}"""
    }

    fun onToggle(ctx: Context, extensionId: String, on: Boolean) {
        if (!on) {
            sessions[extensionId]?.let { host -> mainHandler.post { host.unload() } }
            ExtensionAudio.forgetAll()
        } else {
            MyspotiRuntime.scope.launch {
                try {
                    refreshSession(ctx, extensionId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.d("provider $extensionId: refresh on toggle failed: ${e.message}")
                }
            }
        }
        contentVersion.value++
    }

    // ── Generic `provider-call` helpers ──

    suspend fun call(info: ProviderInfo, op: String, payload: JSONObject = JSONObject(), timeoutMs: Long = 20_000L): String? {
        val req = JSONObject().put("op", op).put("payload", payload).toString()
        return Extensions.callBuiltinHook(info.extensionId, Action.PROVIDER_API, Hook.PROVIDER_CALL, req, timeoutMs) { it }
    }

    suspend fun audioFrom(info: ProviderInfo, track: TrackInfo, timeoutMs: Long = Extensions.PICK_AUDIO_MS): AudioStream? {
        val trusted = BuiltinExtensions.isProvider(info.extensionId)
        val input = AudioQuery.toJson(track, false)
        return Extensions.callBuiltinHook(info.extensionId, Action.AUDIO_SOURCE, Hook.AUDIO_SOURCE, input, timeoutMs) { raw ->
            AudioStream.parse(raw, allowWebVideoId = trusted)?.copy(
                providerId = if (info.spec.key == "ytmusic") BuiltinAudioSources.YTM else info.extensionId,
            )
        }
    }

    fun homeFlow(info: ProviderInfo, facet: String = "", continuation: String? = null): Flow<Response<HomeFeedModel>> = flow {
        emit(Response.Loading())
        try {
            val payload = JSONObject().put("facet", facet).apply { continuation?.let { put("continuation", it) } }
            val raw = call(info, "home", payload) ?: throw IllegalStateException("${info.name}: empty home response")
            emit(Response.Success(ProviderModels.homeFeed(info.spec.key, raw)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(Response.Error(e.message ?: info.name))
        }
    }

    fun libraryFlow(info: ProviderInfo): Flow<Response<List<LibraryEntry>>> = flow {
        emit(Response.Loading())
        try {
            val raw = call(info, "library") ?: throw IllegalStateException("${info.name}: empty library response")
            emit(Response.Success(ProviderModels.library(raw)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(Response.Error(e.message ?: info.name))
        }
    }

    fun contextFlow(info: ProviderInfo, op: String, uri: String, type: String, maxPages: Int = 20): Flow<Response<ContextPageModel>> = flow {
        emit(Response.Loading())
        try {
            val firstRaw = call(info, op, JSONObject().put("uri", uri)) ?: throw IllegalStateException("${info.name}: empty $op response")
            var token = ProviderModels.continuationOf(firstRaw)
            val first = ProviderModels.contextPage(firstRaw, uri, type, complete = token == null)
            val tracks = LinkedHashMap<String, SongsModel>()
            first.tracks.forEach { tracks.putIfAbsent(it.url.ifBlank { "${it.id}:${it.title}" }, it) }
            val current = first.copy(tracks = tracks.values.toList(), complete = token == null)
            emit(Response.Success(current))

            val seenTokens = mutableSetOf<String>()
            var pages = 1
            while (token != null && seenTokens.add(token) && pages < maxPages) {
                val pageRaw = call(info, op, JSONObject().put("uri", uri).put("continuation", token)) ?: break
                val pageTracks = JSONObject(pageRaw).optJSONArray("tracks")?.let(ProviderModels::songs).orEmpty()
                val beforeSize = tracks.size
                pageTracks.forEach { tracks.putIfAbsent(it.url.ifBlank { "${it.id}:${it.title}" }, it) }
                token = ProviderModels.continuationOf(pageRaw)
                pages++
                val more = token != null && pages < maxPages
                if (tracks.size > beforeSize || !more) {
                    emit(Response.Success(current.copy(tracks = tracks.values.toList(), complete = !more)))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(Response.Error(e.message ?: info.name))
        }
    }

    /** Generic [MetadataProvider] backed by any installed provider extension's `provider-call` hook. */
    class ExtensionMetadataProvider(val info: ProviderInfo) : MetadataProvider by ProviderExtensionMetadata(info)

    fun metadataProviders(): List<MetadataProvider> = installed().map(::ExtensionMetadataProvider)
}
