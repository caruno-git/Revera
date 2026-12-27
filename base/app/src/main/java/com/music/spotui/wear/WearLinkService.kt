package com.music.spotui.wear

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.myspoti.api.Image
import app.myspoti.api.Track
import app.myspoti.api.account.AccountProviders
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.NativeTokens
import app.myspoti.pass.PassCrypto
import app.myspoti.pass.PassExtension
import app.myspoti.pass.PassInvite
import app.myspoti.pass.PassLink
import app.myspoti.pass.PassPayload
import app.myspoti.spotify.bridge.LogMask
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.ConnectMirrorPref
import com.music.spotui.di.AccountSync
import com.music.spotui.pass.PassAndroid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * What the watch's app asks the phone's: the account's session for the watch's own player (a
 * watch has no browser to sign in with), the playlists to pick from, a playlist's songs (for the
 * watch's own extensions to find their audio) and the extensions themselves. Answered only while
 * this app is signed in. Asked over the Wearable Data Layer ([WearLinkService]) or, when that link
 * is down, straight over the Wi-Fi ([WatchLan]).
 */
object WatchAnswers {
    const val SESSION = "/orpheon/session"
    const val LIBRARY = "/orpheon/library"
    const val TRACKS = "/orpheon/tracks"
    const val EXTENSIONS = "/orpheon/extensions"
    const val LISTEN = "/orpheon/listen"
    private const val MAX_LISTS = 60
    private const val MAX_TRACKS = 500
    private const val WATCH_COVER_MIN_PX = 200

    private fun spotify() = MyspotiRuntime.takeIf { it.isStarted }?.spotify ?: error("the phone's app is not started")

    suspend fun answer(context: Context, path: String, body: String): String = when (path) {
        SESSION -> session(context, body == "fresh")
        LIBRARY -> library(context)
        TRACKS -> tracks(body)
        EXTENSIONS -> extensions(context)
        LISTEN -> { AccountSync.watchReport(body); "ok" }
        else -> error("unknown question")
    }

    private suspend fun session(context: Context, fresh: Boolean): String {
        val c = spotify().http.credentials(fresh)
        // The identity this install already shows the service (NativeTokens.config): the watch presents the same.
        val id = NativeTokens.config(spotify().http)
        // How the watch reaches this phone over the Wi-Fi when the Data Layer is down.
        val lan = WatchLan.ensure(context)
        AppLog.d("watch: session given (the web token ends in ${(c.accessExpiresAtMs - System.currentTimeMillis()) / 60_000} min)")
        return buildJsonObject {
            put("accessToken", c.accessToken); put("accessExpiresAtMs", c.accessExpiresAtMs); put("clientId", c.clientId)
            put("clientToken", c.clientToken); put("clientDeviceId", c.clientDeviceId); put("appVersion", c.appVersion)
            put("userAgent", id.userAgent); put("browserVersion", id.browserVersion); put("secChUa", id.clientHints["sec-ch-ua"].orEmpty())
            put("acceptLanguage", id.acceptLanguage)
            // "Count extension plays on your account", Spotify chosen: the watch mirrors its own extension plays.
            put("listenSync", ConnectMirrorPref.on && AccountProviderPref.id == AccountProviders.SPOTIFY)
            if (lan != null) {
                put("lanSecret", lan.secret); put("lanPort", lan.port); put("lanId", lan.id)
                PassInvite.localAddress()?.let { put("lanHost", it) }
            }
        }.toString()
    }

    private suspend fun library(context: Context): String {
        val lists = spotify().playlists.mine().filter { it.name.isNotBlank() }.take(MAX_LISTS)
        return buildJsonArray {
            add(buildJsonObject {
                put("uri", "spotify:collection:tracks")
                put("name", context.getString(R.string.collection_liked_songs_title))
            })
            lists.forEach { p ->
                add(buildJsonObject {
                    put("uri", p.uri)
                    put("name", p.name)
                    val subtitle = p.owner.orEmpty()
                    if (subtitle.isNotBlank()) put("subtitle", subtitle)
                })
            }
        }.toString()
    }

    /** The songs of the list [uri] (Liked Songs: `spotify:collection:tracks`), at most [MAX_TRACKS]. */
    private suspend fun tracks(uri: String): String {
        val s = spotify()
        return buildJsonArray {
            var count = 0
            var offset: Int? = 0
            while (offset != null && count < MAX_TRACKS) {
                val items: List<Track>
                val nextOffset: Int?
                if (uri == "spotify:collection:tracks") {
                    val page = s.library.likedTracks(offset, 50)
                    items = page.items.map { it.track }
                    nextOffset = page.nextOffset
                } else {
                    val page = s.playlists.tracks(uri, offset, 100)
                    items = page.items
                    nextOffset = page.nextOffset
                }
                for (t in items) {
                    if (count >= MAX_TRACKS) break
                    if (!t.playable || !t.uri.startsWith("spotify:track:")) continue
                    add(buildJsonObject {
                        put("uri", t.uri)
                        put("name", t.name)
                        put("durationMs", t.durationMs)
                        put("artists", buildJsonArray { t.artists.forEach { a -> add(JsonPrimitive(a.name)) } })
                        val albumName = t.album?.name.orEmpty()
                        if (albumName.isNotBlank()) put("album", albumName)
                        pickWatchCover(t.album?.images)?.let { put("cover", it) }
                    })
                    count++
                }
                offset = nextOffset
            }
        }.toString()
    }

    private fun pickWatchCover(images: List<Image>?): String? {
        if (images.isNullOrEmpty()) return null
        var best: Image? = null
        for (img in images) {
            val w = img.width ?: continue
            if (w >= WATCH_COVER_MIN_PX && (best == null || w < (best.width ?: Int.MAX_VALUE))) {
                best = img
            }
        }
        return best?.url ?: images.first().url
    }

    /** The extensions installed on the phone, as the pass carries them (packages, grants, state, store, settings). */
    private fun extensions(context: Context): String =
        PassPayload.JSON.encodeToString(ListSerializer(PassExtension.serializer()), PassAndroid.extensions(context))
}

/** The Data Layer side of [WatchAnswers]: small answers by message, the extensions (large) through a channel. */
class WearLinkService : WearableListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onRequest(nodeId: String, path: String, data: ByteArray): Task<ByteArray>? {
        if (path !in REQUEST_PATHS) return null
        val out = TaskCompletionSource<ByteArray>()
        scope.launch {
            val answer = try {
                withTimeout(ANSWER_MS) { WatchAnswers.answer(applicationContext, path, data.decodeToString()) }
            } catch (e: TimeoutCancellationException) {
                val detail = LogMask.shown(e.message.orEmpty(), 120).ifBlank { e.javaClass.simpleName }
                AppLog.d("watch: $path timed out ($detail)")
                "error: $detail"
            } catch (e: CancellationException) {
                out.setException(e)
                throw e
            } catch (e: Exception) {
                val detail = LogMask.shown(e.message.orEmpty(), 120).ifBlank { e.javaClass.simpleName }
                AppLog.d("watch: $path not answered ($detail)")
                "error: $detail"
            }
            out.setResult(answer.encodeToByteArray())
        }
        return out.task
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != WatchAnswers.EXTENSIONS) return
        scope.launch {
            val client = Wearable.getChannelClient(applicationContext)
            try {
                val text = try {
                    WatchAnswers.answer(applicationContext, channel.path, "")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "error: ${LogMask.shown(e.message.orEmpty(), 120).ifBlank { e.javaClass.simpleName }}"
                }
                client.getOutputStream(channel).await().use { it.write(text.encodeToByteArray()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("watch: extensions not sent (${LogMask.shown(e.message.orEmpty(), 120)})")
            } finally {
                withContext(NonCancellable) { runCatching { client.close(channel).await() } }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val ANSWER_MS = 25_000L
        val REQUEST_PATHS = setOf(WatchAnswers.SESSION, WatchAnswers.LIBRARY, WatchAnswers.TRACKS)
    }
}

/**
 * The phone answering its watch straight over the Wi-Fi ([PassLink], sealed with a secret the
 * watch got over the Data Layer), for when that link is down: Bluetooth off or out of range, the
 * phone's Google services unreachable. Runs while this app's process does, once a watch has asked
 * for the session; announced on the network (NSD, `_revera._tcp`) so the watch finds the phone
 * again when its address changed.
 */
object WatchLan {
    class Link(val secret: String, val port: Int, val id: String)

    private const val PREFS = "pass_watch_link"
    private const val ANSWER_TIMEOUT_MS = 25_000L
    private const val ANSWER_GRACE_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: PassLink.Server? = null
    private var cachedLink: Link? = null
    private var registered: NsdManager.RegistrationListener? = null

    /** Starts the server when a watch was ever linked (the app's start). */
    fun startIfLinked(context: Context) {
        val app = context.applicationContext
        if (app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains("secret")) {
            scope.launch { ensure(app) }
        }
    }

    /** The link's secret, port and id, the server started; null when it could not start. */
    @Synchronized fun ensure(context: Context): Link? = runCatching {
        cachedLink?.takeIf { server != null }?.let { return@runCatching it }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val b64 = Base64.getUrlEncoder().withoutPadding()
        val secret = prefs.getString("secret", null) ?: b64.encodeToString(PassCrypto.randomBytes(PassLink.SECRET_BYTES)).also { prefs.edit().putString("secret", it).apply() }
        val id = prefs.getString("id", null) ?: b64.encodeToString(PassCrypto.randomBytes(6)).also { prefs.edit().putString("id", it).apply() }
        val running = server ?: run {
            val app = context.applicationContext
            val raw = Base64.getUrlDecoder().decode(secret)
            // The same port as before when free: the watch keeps the last one it was told.
            val s = runCatching { PassLink.Server(raw, prefs.getInt("port", 0), answer = answerer(app)) }
                .getOrElse { PassLink.Server(raw, 0, answer = answerer(app)) }
                .start()
            prefs.edit().putInt("port", s.port).apply()
            server = s
            announce(app, s.port, id)
            AppLog.d("watch: Wi-Fi link open on port ${s.port}")
            s
        }
        Link(secret, running.port, id).also { cachedLink = it }
    }.onFailure { AppLog.d("watch: Wi-Fi link not open (${LogMask.shown(it.message.orEmpty(), 120)})") }.getOrNull()

    private fun answerer(context: Context): (String, String) -> String = { path, body ->
        val future = CompletableFuture<String>()
        val job = scope.launch {
            try {
                future.complete(withTimeout(ANSWER_TIMEOUT_MS) { WatchAnswers.answer(context, path, body) })
            } catch (e: TimeoutCancellationException) {
                future.completeExceptionally(e)
            } catch (e: CancellationException) {
                future.cancel(false)
                throw e
            } catch (e: Exception) {
                future.completeExceptionally(e)
            }
        }
        try {
            future.get(ANSWER_TIMEOUT_MS + ANSWER_GRACE_MS, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        } catch (e: TimeoutException) {
            job.cancel()
            throw e
        } catch (e: InterruptedException) {
            job.cancel()
            Thread.currentThread().interrupt()
            throw e
        }
    }

    private fun announce(context: Context, port: Int, id: String) = runCatching {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return@runCatching
        val info = NsdServiceInfo().apply { serviceName = "Revera-$id"; serviceType = "_revera._tcp"; setPort(port) }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { AppLog.d("watch: not announced on the network ($code)") }
            override fun onServiceUnregistered(i: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) = Unit
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        registered = listener
    }
}
