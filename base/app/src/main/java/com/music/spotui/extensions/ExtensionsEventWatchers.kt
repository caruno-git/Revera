package com.music.spotui.extensions

import androidx.compose.runtime.snapshotFlow
import app.myspoti.extensions.Area
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.HookBudgets
import app.myspoti.extensions.PlaybackArbiter
import app.myspoti.extensions.PlaybackEvent
import app.myspoti.extensions.QueueLookahead
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.android.AppLog
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.IdentityHashMap

/**
 * Background event watchers (`track`, `queue`, `playback`, periodic `status`),
 * silent Spotify mirror lifecycle, playback arbitration, and track snapshot shaping for [Extensions].
 */
internal object ExtensionsEventWatchers {
    private const val TRACK_MS = HookBudgets.TRACK
    private const val NO_LISTENER_MS = 9_000L

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val playback = PlaybackTracker()
    private val playbackOut = Channel<String>(256, BufferOverflow.DROP_OLDEST)
    private var mirrorTimer: Job? = null

    private val arbiter = PlaybackArbiter(priority = { id ->
        ExtensionsSourceOrder.byArea()[Area.PLAYBACK].orEmpty()
            .indexOfFirst { it.id == id }
            .let { if (it < 0) Int.MAX_VALUE else it }
    })

    fun startAll() {
        watchTracks()
        watchPlayback()
        watchStatus()
    }

    // ── Silent Spotify mirror (`player.setLocalMute`, `playback.mirror`) ──

    private fun mirrorStarted(id: String) {
        val name = Extensions._registry.value.find(id)?.name ?: id
        Extensions.mirrorBy.value = name
        LocalPlayer.setMirrorFocus(true)
        did(Area.PLAYBACK, id, "mirrors Spotify silently")
        ExtensionsStore.log(id, "mirror on: Spotify plays unheard on this phone")
        mirrorTimer?.cancel()
        mirrorTimer = Extensions.scope.launch {
            while (Extensions.mirror.active != null) {
                delay((Extensions.mirror.remainingMs() ?: 0L) + 500L)
                val s = SongPlayer.localSnapshot()
                mirrorTick(s.first, s.second)
            }
        }
    }

    private fun mirrorEnded(id: String, reason: String) {
        Extensions.mirrorBy.value = null
        LocalPlayer.setMirrorFocus(false)
        mirrorTimer?.cancel()
        did(Area.PLAYBACK, id, "mirror ended: $reason")
        ExtensionsStore.log(id, "mirror cleared: $reason")
        SongPlayer.unmuteMirrorNow()
    }

    fun mirrorTick(localPlaying: Boolean, trackUri: String?) {
        val a = Extensions.mirror.active ?: return
        Extensions.mirror.check(localPlaying, trackUri)?.let { mirrorEnded(a.extensionId, it) }
    }

    fun mirrorReset(reason: String) {
        val a = Extensions.mirror.active ?: return
        Extensions.mirror.disable(a.extensionId)
        mirrorEnded(a.extensionId, reason)
    }

    fun mirrorStartedBy(id: String) = mirrorStarted(id)

    fun mirrorEndedBy(id: String) = mirrorEnded(id, "the extension turned it off")

    fun mirrorGone(id: String) {
        if (Extensions.mirror.extensionGone(id)) mirrorEnded(id, "the extension stopped, was turned off or removed")
    }

    // ── Activity log & playback arbiter ──

    fun did(area: Area, id: String, text: String) = Extensions.activity.add(area, id, text)

    fun resumePlayback(id: String) = arbiter.resume(id)

    fun arbitrate(id: String, command: String): Boolean {
        val v = arbiter.submit(id, command)
        val name = { x: String -> Extensions._registry.value.find(x)?.name ?: x }
        when {
            v.allowed -> did(Area.PLAYBACK, id, "${commandLabel(command)} by ${name(id)}")
            v.reason == "rate" -> ExtensionsStore.log(id, "playback: too many commands, $command dropped")
            v.reason == "overridden" -> {
                did(Area.PLAYBACK, id, "${commandLabel(command)} by ${name(id)} overridden by ${name(v.winner.orEmpty())}")
                ExtensionsStore.log(id, "playback: $command overridden by ${v.winner}")
            }
        }
        v.suspend?.let { lower ->
            val other = if (lower == id) v.winner.orEmpty() else id
            did(Area.PLAYBACK, lower, "${name(lower)} suspended: it kept undoing ${name(other)}")
            ExtensionsStore.log(lower, "playback commands suspended: it kept contradicting $other")
            Extensions.suspendedNotice.value = lower to other
        }
        return v.allowed
    }

    private fun commandLabel(command: String) = when (command) {
        "next" -> "Skipped"
        "previous" -> "Went back"
        "pause" -> "Paused"
        "play", "resume" -> "Played"
        "seek" -> "Moved in the song"
        else -> command.replaceFirstChar { it.uppercase() }
    }

    // ── Background watchers ──

    private fun watchStatus() {
        mainScope.launch {
            while (true) {
                delay(60_000)
                if (!MusicVideoController.inForeground && !SongPlayer.isPlaying()) continue
                // This loop runs on the main thread for the life of the app: one failed round must not end it.
                try {
                    Extensions.runtimes.forEach { (id, rt) ->
                        if (ExtensionsProbe.health.stale(id, ExtensionsProbe.STATUS_EVERY_MS)) {
                            Extensions.scope.launch { ExtensionsProbe.probe(id, rt) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.d("ext: status round failed: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    @OptIn(FlowPreview::class)
    private fun watchTracks() {
        mainScope.launch {
            // Not while a song is shown loading (the extensions asked for it): it is told once it plays.
            snapshotFlow { if (SongPlayer.routing) "" else SongPlayer.nowPlaying.value.uri }
                .filter { it.isNotBlank() }
                .distinctUntilChanged()
                // The title and the length follow the uri a moment later.
                .debounce(1_500)
                .collect {
                    try {
                        val track = currentTrack() ?: return@collect
                        val (origin, providerId) = currentOrigin()
                        val json = PlaybackEvent.trackEventJson(track, origin, providerId)
                        Extensions.runtimes.forEach { (id, rt) ->
                            Extensions.scope.launch {
                                ExtensionsLifecycle.emitEvent(id, rt, ExtensionRuntime.EVENT_TRACK, json, TRACK_MS)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.d("ext: track event failed: ${e.javaClass.simpleName}: ${e.message}")
                    }
                }
        }
    }

    private fun watchQueue() {
        mainScope.launch {
            val delivered = IdentityHashMap<ExtensionRuntime, String>()
            while (true) {
                delay(1_000)
                val listeners = Extensions.runtimes.values.filter { it.listens(ExtensionRuntime.EVENT_QUEUE) }
                delivered.keys.retainAll(listeners.toSet())
                if (listeners.isEmpty() || SongPlayer.routing) continue
                val q = SongPlayer.engineQueue.value
                val next = QueueLookahead.next(q.queued + q.nextUp).map { item ->
                    val s = item.song
                    val info = trackInfo(s.spotifyTrackId, s.title, s.singer, s.album, s.durationMs.toLong(), s.coverUri)
                    Json.parseToJsonElement(info.copy(uri = item.uri).toJson())
                }
                val json = JsonObject(mapOf("next" to JsonArray(next))).toString()
                for (rt in listeners) {
                    if (delivered[rt] == json) continue
                    delivered[rt] = json
                    try {
                        withContext(Dispatchers.IO) {
                            runInterruptible { rt.emit(ExtensionRuntime.EVENT_QUEUE, json, TRACK_MS) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ExtensionsLifecycle.failed(rt.manifest.id, e.javaClass.simpleName)
                    }
                }
            }
        }
    }

    fun skipAsked(direction: String) = playback.skipAsked(direction, System.currentTimeMillis())

    private fun watchPlayback() {
        watchQueue()
        Extensions.scope.launch {
            for (json in playbackOut) {
                Extensions.runtimes.forEach { (id, rt) ->
                    if (rt.listens(ExtensionRuntime.EVENT_PLAYBACK)) {
                        ExtensionsLifecycle.emitEvent(id, rt, ExtensionRuntime.EVENT_PLAYBACK, json, TRACK_MS)
                    }
                }
            }
        }
        mainScope.launch {
            var idle = 0
            var listening = false
            while (true) {
                // Once a second while something plays; nothing playing (stopped for 3 s), every 3 s.
                delay(if (idle >= 3) 3_000 else 1_000)
                if (Extensions.runtimes.values.none { it.listens(ExtensionRuntime.EVENT_PLAYBACK) }) {
                    if (listening) {
                        playback.observe(null, System.currentTimeMillis())
                        listening = false
                    }
                    // No extension listens (the usual case): check every 10 s instead of waking main thread every second.
                    delay(NO_LISTENER_MS)
                    continue
                }
                listening = true
                val snap = runCatching { playbackSnapshot() }.getOrNull()
                // A blank moment between two songs is not a stop: three seconds of nothing is.
                idle = if (snap == null) idle + 1 else 0
                if (snap == null && idle < 3) continue
                playback.observe(snap, System.currentTimeMillis()).forEach { playbackOut.trySend(it.toJson()) }
            }
        }
    }

    // ── Track & playback snapshots ──

    private fun playbackSnapshot(): PlaybackTracker.Snapshot? {
        if (SongPlayer.routing) return null
        if (LocalPlayer.active.value) {
            val t = LocalPlayer.current() ?: return null
            val spotifyId = LocalPlayer.spotifyIdOf(t)
            val duration = LocalPlayer.duration()
            val (origin, providerId) = originOf(t)
            return PlaybackTracker.Snapshot(
                key = "local:${t.id}:${t.uri}",
                track = trackInfo(spotifyId, t.title, t.artist, t.album, duration, t.artUri.toString()),
                source = PlaybackEvent.LOCAL,
                playing = LocalPlayer.isPlaying(),
                positionMs = LocalPlayer.position(),
                durationMs = duration,
                contextUri = LocalPlayer.contextUri,
                shuffle = LocalPlayer.shuffled,
                origin = origin,
                providerId = providerId,
            )
        }
        val np = SongPlayer.nowPlaying.value
        if (np.uri.isBlank()) return null
        val info = currentTrack() ?: return null
        return PlaybackTracker.Snapshot(
            key = "spotify:${np.uri}",
            track = info.copy(uri = np.uri),
            source = PlaybackEvent.SPOTIFY,
            playing = SongPlayer.isPlaying(),
            positionMs = SongPlayer.getCurrentPosition(),
            durationMs = SongPlayer.getDuration(),
            contextUri = np.contextUri,
            shuffle = SongPlayer.isShuffleOn(),
        )
    }

    private fun currentOrigin(): Pair<String, String?> {
        val t = if (LocalPlayer.active.value) LocalPlayer.current() else null
        return if (t == null) PlaybackEvent.ORIGIN_SPOTIFY to null else originOf(t)
    }

    private fun originOf(t: LocalTrack): Pair<String, String?> {
        if (t.uri.scheme == ExtensionAudio.SCHEME) {
            return PlaybackEvent.ORIGIN_AUDIO_SOURCE to ExtensionAudio.providerOf(t.uri.lastPathSegment.orEmpty())
        }
        val offline = OfflineStore.byLocalId(t.id)
        return if (offline != null) PlaybackEvent.ORIGIN_DOWNLOAD to offline.providerId else PlaybackEvent.ORIGIN_LOCAL_FILE to null
    }

    fun currentTrack(): TrackInfo? {
        val t = runCatching { SongPlayer.currentLyricsTrack() }.getOrNull() ?: return null
        // A podcast episode / audiobook chapter has no track id; take its uri from nowPlaying so rich-presence gets real id/kind.
        val playing = SongPlayer.nowPlaying.value.uri
        val uri = playing.takeIf { it.startsWith("spotify:") }.orEmpty()
        return trackInfo(t.trackId, t.title, t.artist, t.album, t.durationMs, t.coverUrl, uri)
    }

    fun trackInfo(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
        uri: String? = null,
    ): TrackInfo {
        val fullUri = uri?.takeIf { it.isNotBlank() } ?: when {
            trackId.startsWith("episode:") -> "spotify:episode:" + trackId.removePrefix("episode:")
            trackId.isBlank() -> ""
            else -> "spotify:track:$trackId"
        }
        val id = fullUri.substringAfterLast(':').takeIf { fullUri.isNotBlank() }.orEmpty()
        val kind = when {
            fullUri.startsWith("spotify:episode:") -> "episode"
            fullUri.startsWith("spotify:ad:") -> "ad"
            else -> "track"
        }
        val artists = artist.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
        return TrackInfo(
            id = id,
            uri = fullUri,
            kind = kind,
            title = title,
            artist = artists.firstOrNull().orEmpty(),
            artists = artists,
            album = album,
            durationMs = durationMs,
            cover = cover?.takeIf { it.startsWith("http") },
        )
    }
}
