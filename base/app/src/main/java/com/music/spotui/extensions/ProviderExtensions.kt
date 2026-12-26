package com.music.spotui.extensions

import android.content.Context
import app.myspoti.api.Album
import app.myspoti.api.ArtistPage
import app.myspoti.api.Page
import app.myspoti.api.SearchResults
import app.myspoti.api.Track
import app.myspoti.api.Uri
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
import app.myspoti.host.android.HiddenPageHost
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.preferences.AccountProviderPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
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
            runCatching { refreshSession(ctx, info.extensionId) }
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
        if (com.music.spotui.data.DataSaver.active) throw IllegalStateException("the data saver is on")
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
        if (!cookieHeader.isNullOrBlank()) rb.header("Cookie", cookieHeader)
        if (spec.authScheme == "sapisidhash") {
            val sid = cookieMatch(cookieHeader, spec)
                ?: run {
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
        val body = req.body?.toRequestBody(req.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value?.toMediaTypeOrNull() ?: "application/json".toMediaTypeOrNull())
        rb.method(req.method.uppercase(), if (req.method.equals("GET", true) || req.method.equals("HEAD", true)) null else (body ?: ByteArray(0).toRequestBody(null)))
        return withContext(Dispatchers.IO) {
            client.newCall(rb.build()).execute().use { r ->
                if (r.code == 401 || r.code == 403) _signedIn.value = _signedIn.value + (extensionId to false)
                val headers = LinkedHashMap<String, String>()
                for (i in 0 until r.headers.size) headers[r.headers.name(i)] = r.headers.value(i)
                HttpResponse(r.code, headers, r.body.string())
            }
        }
    }

    private fun readCookiesNow(ctx: Context, info: ProviderInfo): Boolean {
        if (info.spec.authCookie == null) return true
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            return cookieMatch(hostFor(ctx, info).cookies().getCookie(info.spec.origin), info.spec) != null
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        main.post {
            ok = runCatching { cookieMatch(hostFor(ctx, info).cookies().getCookie(info.spec.origin), info.spec) != null }.getOrDefault(false)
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
            "signOut" -> kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launchIfReady { signOut(ctx, extensionId) }
            "notifyChanged" -> contentVersion.value++
            else -> throw ExtensionException("unknown provider action: $op")
        }
        return """{"ok":true}"""
    }

    private fun kotlinx.coroutines.CoroutineScope.launchIfReady(block: suspend () -> Unit) {
        MyspotiRuntime.scope.launch { block() }
    }

    fun onToggle(ctx: Context, extensionId: String, on: Boolean) {
        if (!on) {
            sessions[extensionId]?.let { host -> android.os.Handler(android.os.Looper.getMainLooper()).post { host.unload() } }
            ExtensionAudio.forgetAll()
        } else {
            MyspotiRuntime.scope.launch { runCatching { refreshSession(ctx, extensionId) } }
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
            AudioStream.parse(raw, allowWebVideoId = trusted)?.copy(providerId = if (info.spec.key == "ytmusic") BuiltinAudioSources.YTM else info.extensionId)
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
            val tracks = LinkedHashMap<String, com.music.spotui.data.entity.SongsModel>()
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
    class ExtensionMetadataProvider(val info: ProviderInfo) : MetadataProvider {
        override val id: String = info.spec.key

        override suspend fun searchTracks(query: String, offset: Int, limit: Int): Page<app.myspoti.catalog.Hit> {
            val raw = call(info, "search", JSONObject().put("query", query).put("limit", limit).put("type", "tracks"))
                ?: return Page(emptyList(), offset, 0, null)
            val p = ProviderModels.trackPage(raw, offset)
            return Page(p.items.map { app.myspoti.catalog.Hit(it) }, p.offset, p.total, p.nextOffset)
        }

        override suspend fun searchAlbums(query: String, offset: Int, limit: Int): Page<Album> {
            val raw = call(info, "search", JSONObject().put("query", query).put("limit", limit))
                ?: return Page(emptyList(), offset, 0, null)
            return ProviderModels.searchResults(raw).albums
        }

        override suspend fun searchArtists(query: String, offset: Int, limit: Int): Page<app.myspoti.api.Artist> {
            val raw = call(info, "search", JSONObject().put("query", query).put("limit", limit))
                ?: return Page(emptyList(), offset, 0, null)
            return ProviderModels.searchResults(raw).artists
        }

        override suspend fun find(title: String, artist: String, limit: Int): List<app.myspoti.catalog.Hit> =
            searchTracks("$title $artist", 0, limit).items

        override suspend fun byIsrc(isrc: String): List<app.myspoti.catalog.Hit> = emptyList()

        override suspend fun track(id: String): app.myspoti.catalog.Hit {
            val uri = if (id.contains(':')) id else "${info.spec.key}:track:$id"
            val raw = call(info, "track", JSONObject().put("uri", uri)) ?: error("${info.name}: track not found")
            return app.myspoti.catalog.Hit(ProviderModels.track(JSONObject(raw)))
        }

        override suspend fun album(id: String): Album {
            val uri = if (id.contains(':')) id else "${info.spec.key}:album:$id"
            val raw = call(info, "album", JSONObject().put("uri", uri)) ?: error("${info.name}: album not found")
            return ProviderModels.album(JSONObject(raw))
        }

        override suspend fun albumTracks(id: String, offset: Int, limit: Int): Page<app.myspoti.catalog.Hit> {
            val uri = if (id.contains(':')) id else "${info.spec.key}:album:$id"
            val raw = call(info, "album", JSONObject().put("uri", uri)) ?: return Page(emptyList(), offset, 0, null)
            val items = ProviderModels.trackPage(raw, offset).items.map { app.myspoti.catalog.Hit(it) }
            return Page(items, offset, items.size, null)
        }

        override suspend fun artist(id: String): app.myspoti.api.Artist {
            val uri = if (id.contains(':')) id else "${info.spec.key}:artist:$id"
            val raw = call(info, "artist", JSONObject().put("uri", uri)) ?: error("${info.name}: artist not found")
            return ProviderModels.artist(JSONObject(raw))
        }

        override suspend fun topTracks(id: String): List<app.myspoti.catalog.Hit> {
            val uri = if (id.contains(':')) id else "${info.spec.key}:artist:$id"
            val raw = call(info, "artist", JSONObject().put("uri", uri)) ?: return emptyList()
            val o = JSONObject(raw)
            val arr = o.optJSONArray("topTracks") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { t -> app.myspoti.catalog.Hit(ProviderModels.track(t)) } }
        }

        override suspend fun discography(id: String, offset: Int, limit: Int): Page<Album> =
            Page(emptyList(), offset, 0, null)

        override suspend fun related(id: String): List<app.myspoti.api.Artist> = emptyList()
    }

    fun metadataProviders(): List<MetadataProvider> = installed().map { ExtensionMetadataProvider(it) }
}
