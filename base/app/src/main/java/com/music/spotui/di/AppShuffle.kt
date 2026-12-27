package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AppShufflePref
import com.music.spotui.ui.screens.SmartShuffle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * App-managed Fisher-Yates shuffle ([AppShufflePref]) for Spotify contexts: draws every song once
 * ([ShuffleOrder]) and plays it as an explicit context order with Spotify's shuffle off.
 */
object AppShuffle {
    private const val TRACK = "spotify:track:"
    private const val LAND_MS = 15_000L
    private const val IMPOSED_MS = 30_000L

    private val main = Handler(Looper.getMainLooper())
    private val gen = AtomicInteger()

    @Volatile private var list: String? = null
    private var order: List<String> = emptyList()
    private var at = -1
    private var plain: List<String>? = null
    private var landed = false
    private var startedAt = 0L
    private var retried = false
    private var due: (() -> Boolean)? = null
    private var dueAfter: String? = null
    private val imposed = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private class Noted(val uri: String, val tracks: List<SongsModel>, val plain: List<String>?, val complete: Boolean)
    @Volatile private var noted: Noted? = null

    private fun usable(contextUri: String): Boolean =
        AppShufflePref.on && contextUri.isNotBlank() && contextUri !in imposed &&
            SmartShuffle.on.value != contextUri && SongPlayer.activeDevice.value == null

    private fun dealable(contextUri: String): Boolean =
        contextUri.startsWith("spotify:playlist:") || contextUri.startsWith("spotify:album:") || contextUri.contains(":collection")

    fun play(p: ContextPageModel, song: SongsModel, plain: List<String>?): Boolean {
        if (!AppShufflePref.on) return false
        noted = Noted(p.uri, p.tracks, plain, p.complete)
        if (!Graph.currentSongState.shuffle.value || !usable(p.uri) || !dealable(p.uri) || song.spotifyTrackId.isBlank()) return false
        val first = TRACK + song.spotifyTrackId
        if (p.complete) return start(p.uri, p.tracks, first, plain)
        val g = gen.incrementAndGet()
        MyspotiRuntime.scope.launch {
            val all = load(p.uri)?.takeIf { l -> l.any { it.spotifyTrackId == song.spotifyTrackId } } ?: p.tracks
            main.post { if (g == gen.get()) start(p.uri, all, first, plain) }
        }
        return true
    }

    fun toggle(on: Boolean): Boolean {
        if (!AppShufflePref.on) return false
        val np = SongPlayer.nowPlaying.value
        val ctx = np.contextUri
        if (!on) {
            val was = list ?: return false
            val back = plain
            val dealt = order.isNotEmpty()
            clear()
            if (ctx != was || SmartShuffle.on.value == was || !np.uri.startsWith(TRACK)) return false
            Graph.currentSongState.shuffle.value = false
            if (!dealt) return true
            whenPlaying {
                val now = SongPlayer.nowPlaying.value
                if (now.contextUri != was || !now.uri.startsWith(TRACK)) return@whenPlaying false
                AppLog.d("shuffle: Myspoti's off, $was back in its order")
                SongPlayer.playSong(now.uri, contextUri = was, order = back, positionMs = SongPlayer.getCurrentPosition(), askExtensions = false)
                true
            }
            return true
        }
        if (!usable(ctx) || !dealable(ctx) || !np.uri.startsWith(TRACK)) return false
        val g = gen.incrementAndGet()
        synchronized(this) {
            list = ctx; order = emptyList(); at = -1
            plain = noted?.takeIf { it.uri == ctx }?.plain
            landed = true; startedAt = SystemClock.elapsedRealtime(); retried = false; due = null
        }
        Graph.currentSongState.shuffle.value = true
        MyspotiRuntime.scope.launch {
            val tracks = load(ctx)
            main.post {
                if (g != gen.get()) return@post
                val now = SongPlayer.nowPlaying.value
                if (tracks == null || now.contextUri != ctx || LocalPlayer.active.value) {
                    clear()
                    if (tracks == null && now.contextUri == ctx) SongPlayer.setPageShuffle(true)
                    return@post
                }
                val back = plain
                whenPlaying {
                    val cur = SongPlayer.nowPlaying.value
                    if (g != gen.get() || cur.contextUri != ctx) return@whenPlaying false
                    start(ctx, tracks, cur.uri, back, SongPlayer.getCurrentPosition()).also {
                        if (!it) { clear(); SongPlayer.setPageShuffle(true) }
                    }
                }
            }
        }
        return true
    }

    fun resume(): Boolean {
        val d = synchronized(this) { dueAfter = null; due.also { due = null } } ?: return false
        return d()
    }

    private fun whenPlaying(block: () -> Boolean) {
        val after = SongPlayer.nowPlaying.value.uri.takeIf { SongPlayer.isPlaying() }
        synchronized(this) { due = block; dueAfter = after }
    }

    private fun songMoved(uri: String) {
        val d = synchronized(this) {
            if (due == null || !ShuffleOrder.songOver(dueAfter, uri, TRACK)) return
            dueAfter = null
            due.also { due = null }
        } ?: return
        main.post { d() }
    }

    private fun start(uri: String, tracks: List<SongsModel>, first: String, back: List<String>?, positionMs: Long? = null): Boolean {
        val songs = tracks.filter { it.spotifyTrackId.isNotBlank() }.associateBy { TRACK + it.spotifyTrackId }
        val uris = songs.keys.toList()
        if (first !in songs) return false
        val (dealt, from) = synchronized(this) {
            gen.incrementAndGet()
            val same = list == uri && landed && order.isNotEmpty() && SongPlayer.nowPlaying.value.contextUri == uri
            val kept = if (same) ShuffleOrder.refresh(order, at, uris) else null
            val picked = kept?.let { (o, a) -> ShuffleOrder.pick(o, a, first) }
            val dealt = picked ?: (ShuffleOrder.draw(uris, first) to 0)
            list = uri; order = dealt.first; at = dealt.second; plain = back
            landed = same; startedAt = SystemClock.elapsedRealtime(); retried = false; due = null; dueAfter = null
            dealt
        }
        val song = songs.getValue(dealt[from])
        AppLog.d("shuffle: Myspoti's order for $uri, ${dealt.size} songs, playing at ${from + 1}")
        val state = Graph.currentSongState
        SongPlayer.setPageShuffle(false)
        state.shuffle.value = true
        state.updateQueue(dealt.mapNotNull(songs::get))
        SongPlayer.playSong(song.url, contextUri = uri, order = dealt, positionMs = positionMs, askExtensions = false)
        return true
    }

    fun onPage(contextUri: String, uri: String, shuffle: Boolean, trusted: Boolean): Boolean {
        songMoved(uri)
        var told: String? = null
        var restore = false
        val mine = synchronized(this) {
            val l = list ?: return false
            when {
                !AppShufflePref.on || SmartShuffle.on.value == l -> { clearLocked(); false }
                contextUri != l -> if (landed || SystemClock.elapsedRealtime() - startedAt > LAND_MS) {
                    clearLocked(); restore = !shuffle; restore
                } else {
                    true
                }
                else -> {
                    landed = true
                    order.indexOf(uri).takeIf { it >= 0 }?.let { at = it }
                    if (!shuffle || !trusted) {
                        true
                    } else if (SystemClock.elapsedRealtime() - startedAt > IMPOSED_MS) {
                        clearLocked(); false
                    } else if (!retried) {
                        retried = true
                        SongPlayer.setPageShuffle(false)
                        true
                    } else {
                        imposed += l; told = l; clearLocked(); false
                    }
                }
            }
        }
        if (restore) SongPlayer.setPageShuffle(true)
        told?.let { l ->
            AppLog.d("shuffle: Spotify keeps its own shuffle on $l, Myspoti's order left")
            main.post { Toast.makeText(Graph.app, Graph.app.getString(R.string.myspoti_shuffle_imposed), Toast.LENGTH_LONG).show() }
        }
        return mine
    }

    fun unshuffled(contextUri: String, sent: List<String>?): List<String>? =
        synchronized(this) { if (list == contextUri && sent != null && sent == order) plain else sent }

    fun forget() {
        val was = list
        clear()
        noted = null
        if (was != null && SongPlayer.nowPlaying.value.contextUri == was) SongPlayer.setPageShuffle(true)
    }

    private fun clear() = synchronized(this) { clearLocked() }

    private fun clearLocked() {
        gen.incrementAndGet()
        list = null; order = emptyList(); at = -1; plain = null; landed = false; due = null; dueAfter = null
    }

    private suspend fun load(contextUri: String): List<SongsModel>? {
        noted?.takeIf { it.uri == contextUri && it.complete && it.tracks.isNotEmpty() }?.let { return it.tracks }
        val api = Graph.api
        val id = contextUri.substringAfterLast(':')
        val flow: Flow<Response<ContextPageModel>> = when {
            contextUri.contains(":collection") -> api.getLikedPage()
            contextUri.startsWith("spotify:playlist:") -> api.getPlaylistPage(id)
            contextUri.startsWith("spotify:album:") -> api.getAlbumPage(id)
            else -> return null
        }
        val page = withContext(Dispatchers.IO) {
            try {
                flow.filterIsInstance<Response.Success<ContextPageModel>>().lastOrNull()?.data
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                AppLog.d("shuffle: full context load failed: ${ex.javaClass.simpleName}")
                null
            }
        }
        return page?.takeIf { it.complete }?.tracks?.takeIf { it.isNotEmpty() }
    }
}
