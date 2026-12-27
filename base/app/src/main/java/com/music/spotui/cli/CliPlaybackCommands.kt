package com.music.spotui.cli

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.myspoti.api.JamSession
import app.myspoti.engine.BuildConfig
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.AccountSync
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmWebPlayback
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Executes status, playback, devices, navigation, Jam, search, and catalog CLI commands. */
internal object CliPlaybackCommands {
    /** How long `play` waits for its context's songs (Android Auto's own wait), within the CLI's 40 s. */
    private const val READ_MS = 15_000L

    suspend fun status(ctx: Context): JsonElement {
        // What the page streams now (bitrate, codec): one bridge call, for the mirror's quality check.
        val audio = withContext(Dispatchers.Main) {
            if (MyspotiRuntime.isStarted) MyspotiRuntime.spotify.player.audioInfo() else 0 to ""
        }
        return withContext(Dispatchers.Main) {
            val np = SongPlayer.nowPlaying.value
            buildJsonObject {
                put("package", ctx.packageName)
                put("version", BuildConfig.VERSION_NAME)
                put("versionCode", BuildConfig.VERSION_CODE)
                put("debug", BuildConfig.DEBUG)
                put("beta", UpdateChecker.isBeta)
                put("signedIn", ctx.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE).getBoolean("LoggedIn", false))
                put("playing", SongPlayer.isPlaying())
                put("uri", np.uri)
                put("context", np.contextUri)
                put("positionMs", SongPlayer.getCurrentPosition())
                put("durationMs", SongPlayer.getDuration())
                // Who plays: the app's own player (extension stream, download, file) or the account's.
                val local = LocalPlayer.active.value && !SongPlayer.routing
                put("player", if (YtmWebPlayback.active) "ytmusic-web" else if (local) "local" else "account")
                put("routing", SongPlayer.routing)
                // The local player's own view: asked to play, and idle, buffering, ready, or ended.
                if (LocalPlayer.active.value) {
                    put("playWhenReady", LocalPlayer.playWhenReady())
                    put("playbackState", LocalPlayer.playbackState())
                }
                if (local) {
                    LocalPlayer.current()?.let { t ->
                        val streamed = t.uri.scheme == ExtensionAudio.SCHEME
                        put(
                            "source",
                            if (streamed) "audio-source" else if (OfflineStore.byLocalId(t.id) != null) "download" else "file",
                        )
                        if (streamed) {
                            ExtensionAudio.providerOf(t.uri.lastPathSegment.orEmpty())?.let { put("extension", it) }
                        }
                    }
                }
                put("extensions", if (Extensions.isReady) Extensions.registry.value.extensions.size else 0)
                put("ui", CliReceiver.nav.subscriptionCount.value > 0)
                // The listen sync of the account provider and the page under it (Spotify's, when it runs).
                put("mirror", buildMirrorStatus(audio))
            }
        }
    }

    suspend fun play(c: CliCommand.Play): JsonElement {
        // With a context, its songs too, as Android Auto and the phone give them: an audio-source
        // extension plays the list on from the song, under its name. `songs` says how many were
        // handed over (0: none, or a list without the song, which then plays alone as before).
        val page = c.context?.let { pageOf(it) }
        val songs = page?.tracks?.takeIf { it.isNotEmpty() }
        withContext(Dispatchers.Main) {
            page?.let { SongPlayer.registerContextName(it.uri, it.name) }
            SongPlayer.playSong(c.uri, contextUri = c.context, songs = songs)
        }
        val id = c.uri.substringAfterLast(':')
        return if (c.context == null) {
            JsonNull
        } else {
            buildJsonObject {
                put("songs", songs?.takeIf { l -> l.any { it.spotifyTrackId == id } }?.size ?: 0)
            }
        }
    }

    suspend fun pause(): JsonElement = withContext(Dispatchers.Main) {
        SongPlayer.pause(by = "cli")
        JsonNull
    }

    suspend fun resume(): JsonElement = withContext(Dispatchers.Main) {
        SongPlayer.play(by = "cli")
        JsonNull
    }

    suspend fun next(): JsonElement = withContext(Dispatchers.Main) {
        SongPlayer.next()
        JsonNull
    }

    suspend fun previous(): JsonElement = withContext(Dispatchers.Main) {
        SongPlayer.previous()
        JsonNull
    }

    suspend fun devices(): JsonElement {
        val d = MyspotiRuntime.spotify.devices
        try {
            d.refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(CliReceiver.TAG, "devices refresh failed; returning cached list: ${e.message}")
        }
        return buildJsonArray {
            for (x in d.devices.value) {
                add(
                    buildJsonObject {
                        put("id", x.id)
                        put("name", x.name)
                        put("type", x.type)
                        put("active", x.active)
                        put("local", x.local)
                        x.volume?.let { put("volume", (it * 100).toInt()) }
                    },
                )
            }
        }
    }

    suspend fun transfer(c: CliCommand.Transfer): JsonElement {
        MyspotiRuntime.spotify.devices.transfer(c.deviceId)
        return JsonNull
    }

    suspend fun volume(c: CliCommand.Volume): JsonElement = withContext(Dispatchers.Main) {
        SongPlayer.setRemoteVolume(c.level)
        JsonPrimitive(c.level)
    }

    suspend fun nav(ctx: Context, c: CliCommand.Nav): JsonElement {
        if (CliReceiver.nav.subscriptionCount.value == 0) {
            throw CliError("nav: the app's screen is not open (adb shell monkey -p ${ctx.packageName} 1)")
        }
        CliReceiver.nav.emit(c.route)
        return JsonPrimitive(c.route)
    }

    suspend fun search(ctx: Context, c: CliCommand.Search): JsonElement {
        val t0 = SystemClock.elapsedRealtime()
        val pageReady = MyspotiRuntime.isStarted && MyspotiRuntime.spotify.ready.value
        val token = MyspotiRuntime.isStarted && MyspotiRuntime.spotify.http.hasToken()
        val steps = ArrayList<String>()
        var first = -1L
        Api(ctx).searchEverything(c.query).collect { r ->
            val ms = SystemClock.elapsedRealtime() - t0
            when (r) {
                is Response.Success -> {
                    if (first < 0) first = ms
                    steps += "${ms} ms: ${r.data.songs.size} songs, ${r.data.artists.size} artists, ${r.data.albums.size} albums, ${r.data.playlists.size} playlists"
                }
                is Response.Error -> steps += "${ms} ms: error ${r.error}"
                else -> Unit
            }
        }
        return buildJsonObject {
            put("pageReadyAtStart", pageReady)
            put("tokenAtStart", token)
            put("firstResultsMs", first)
            put("totalMs", SystemClock.elapsedRealtime() - t0)
            put("steps", JsonArray(steps.map(::JsonPrimitive)))
            put("httpFellBack", MyspotiRuntime.spotify.httpGql.fellBack.get())
        }
    }

    suspend fun jamJoin(c: CliCommand.JamJoin): JsonElement =
        jamJson(MyspotiRuntime.api.jam.join(c.token))

    suspend fun jamStatus(): JsonElement {
        MyspotiRuntime.api.jam.refresh()
        return jamJson(MyspotiRuntime.api.jam.session.value)
    }

    suspend fun jamLeave(): JsonElement {
        MyspotiRuntime.api.jam.leave()
        return JsonNull
    }

    fun catalogStatus(): JsonElement = CatalogRuntime.status()

    suspend fun catalogUpdate(): JsonElement {
        val r = CatalogRuntime.update()
        return buildJsonObject {
            put("result", r.toString())
            put("status", CatalogRuntime.status())
        }
    }

    fun catalogSource(c: CliCommand.CatalogSource): JsonElement {
        // Debug builds only: a beta always fetches the published scripts.
        if (!BuildConfig.DEBUG) throw CliError(CliReceiver.DISABLED)
        if (!CatalogRuntime.setBaseUrlOverride(c.url)) throw CliError("catalog.source: refused")
        return CatalogRuntime.status()
    }

    private fun buildMirrorStatus(audio: Pair<Int, String>) = buildJsonObject {
        val m = AccountSync.listen.status()
        put("provider", m.provider)
        put("on", m.on)
        put("running", m.running)
        put("handedAway", m.handedAway)
        put("landed", m.landed)
        m.uri?.let { put("uri", it) }
        m.paused?.let { put("paused", it) }
        m.remotePositionMs?.let { put("webPositionMs", it) }
        m.failedUri?.let { put("failedUri", it) }
        put("remoteControl", m.remoteControl)
        m.note?.let { put("note", it) }
        if (MyspotiRuntime.isStarted) {
            val page = MyspotiRuntime.spotify.player
            val s = page.state.value
            put("pageUri", s?.item?.uri ?: "")
            put("pagePaused", s?.isPaused ?: true)
            put("pagePositionMs", s?.positionAt(System.currentTimeMillis()) ?: 0L)
            put("unheard", page.localMute)
            put("quality", page.streamingLevel)
            put("bitrate", audio.first)
            put("codec", audio.second)
            put("playsElsewhere", page.playsElsewhere.value)
        }
        SongPlayer.activeDevice.value?.let { put("activeDevice", it.name) }
    }

    /**
     * The playlist, album or Liked Songs [uri], read to its last song (or what came within
     * [READ_MS]); null when it cannot be read.
     */
    private suspend fun pageOf(uri: String): ContextPageModel? {
        val api = Graph.api
        val id = uri.substringAfterLast(':')
        val flow = when {
            uri.startsWith("spotify:album:") -> api.getAlbumPage(id)
            uri == "spotify:collection:tracks" -> api.getLikedPage()
            uri.startsWith("spotify:playlist:") -> api.getPlaylistPage(id)
            else -> return null
        }
        var read: ContextPageModel? = null
        try {
            withTimeoutOrNull(READ_MS) {
                flow.first {
                    it is Response.Error || (it as? Response.Success)?.data?.also { p -> read = p }?.complete == true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(CliReceiver.TAG, "context page load failed for $uri: ${e.message}")
        }
        return read
    }

    private fun jamJson(s: JamSession?): JsonElement = if (s == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("id", s.id)
            put("token", s.joinToken ?: "")
            put("host", s.isHost)
            put("queueOnly", s.queueOnly)
            put("listensHere", s.listensHere)
            put("members", JsonArray(s.members.map { m -> JsonPrimitive(m.name + if (m.host) " (host)" else "") }))
        }
    }
}
