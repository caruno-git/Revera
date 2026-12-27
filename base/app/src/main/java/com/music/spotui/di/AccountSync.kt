package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.api.account.AccountProviders
import app.myspoti.api.sync.ListenSync
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.ListenSyncStatus
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.QueueTake
import app.myspoti.api.sync.SyncTrack
import app.myspoti.api.sync.TrackIdResolver
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PhoneName
import app.myspoti.spotify.sync.EngineSyncPage
import app.myspoti.spotify.sync.SpotifyApiPage
import app.myspoti.spotify.sync.SpotifyListenSync
import app.myspoti.spotify.sync.SpotifySyncRules
import com.music.spotui.data.DataSaver
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.ConnectMirrorPref
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The app's side of the account provider's listen sync ([ListenSync], "Count extension plays on your
 * account"): creates the sync for the chosen provider ([AccountProviderPref]) and bridges
 * [LocalPlayer] / [SongPlayer] via [ListenSyncHost]. One provider runs at a time.
 */
internal fun isMirrorEligibleLocal(
    uriScheme: String?,
    downloadedTrackId: String?,
    downloadedIsEpisode: Boolean,
    online: Boolean,
): Boolean = when {
    uriScheme == ExtensionAudio.SCHEME -> true
    downloadedTrackId != null && !downloadedIsEpisode && online && SpotifySyncRules.isTrackId(downloadedTrackId) -> true
    else -> false
}

object AccountSync {
    /** Spotify's mirror on the native engine ([NativeAudio], [EngineSyncPage]): no page in it. */
    private const val SPOTIFY_ENGINE = "spotify:engine"
    private const val LIVE_KEPT = 64
    private const val WATCH_GRACE_MS = 60_000L

    /** The providers' syncs made so far (each on first use; Spotify's reads its page only once the session runs). */
    private val made = LinkedHashMap<String, ListenSync>()
    private var attachedAll = false
    private var lastKey: String? = null
    private val trackResolver = TrackIdResolver.chain(TrackIdResolver.KnownIds, CatalogIds)

    private fun key(): String = AccountProviderPref.id.let { id ->
        if (id != AccountProviders.YTMUSIC && id != AccountProviders.NONE && NativeAudio.on) SPOTIFY_ENGINE else id
    }

    /** Whether the local player gives up audio focus while the sync [key] runs ([on]): only for a page that plays. */
    internal fun mirrorYieldsFocus(on: Boolean, key: String?): Boolean = on && key != SPOTIFY_ENGINE

    private fun make(provider: String): ListenSync = when (provider) {
        AccountProviders.YTMUSIC -> YtmRuntime.account.listenSync(
            Host, MyspotiRuntime.scope, SystemClock::elapsedRealtime, trackResolver,
        )
        AccountProviders.NONE -> NoSync
        SPOTIFY_ENGINE -> SpotifyListenSync(
            page = EngineSyncPage(
                NativeAudio, MyspotiRuntime.scope,
                log = { AppLog.d("mirror: engine: $it") },
                name = { PhoneName.of(Graph.app) },
            ),
            host = Host,
            scope = MyspotiRuntime.scope,
            clock = SystemClock::elapsedRealtime,
            resolver = trackResolver,
        )
        else -> SpotifyListenSync(
            page = SpotifyApiPage(
                api = { MyspotiRuntime.spotify },
                licenceLimited = { MyspotiRuntime.host.licenseLimited() },
                licenceRefused = { MyspotiRuntime.host.licenceRefusedWithin(it) },
            ),
            host = Host,
            scope = MyspotiRuntime.scope,
            clock = SystemClock::elapsedRealtime,
            resolver = trackResolver,
        )
    }

    /**
     * The chosen provider's listen sync (main thread). Spotify's moves between the engine and the
     * page when the engine is turned on or off or left aside: the other one's run ends first.
     */
    val listen: ListenSync
        get() {
            val key = key()
            val previous = lastKey
            lastKey = key
            if (previous != null && previous != key) made[previous]?.stop(
                if (key == SPOTIFY_ENGINE) "the mirror moves to the native engine"
                else "the mirror moves to the page (the native engine is off or left aside)",
            )
            val sync = made[key] ?: make(key).also { s -> made[key] = s; if (attachedAll) s.attach() }
            if (previous != null && previous != key) sync.refresh()
            return sync
        }

    private val provider: String get() = AccountProviderPref.id

    /**
     * The sync holds Spotify's page (Spotify is the provider and its page's sync runs): the page's
     * states are the sync's then, and Spotify's page must not be paused or unmuted by the app meanwhile.
     */
    val holdsSpotifyPage: Boolean get() = provider == AccountProviders.SPOTIFY && made[AccountProviders.SPOTIFY]?.running == true

    /** The sync holds the account's Spotify playback, on the page or on the native engine. */
    val holdsSpotify: Boolean get() = holdsSpotifyPage ||
        (provider == AccountProviders.SPOTIFY && made[SPOTIFY_ENGINE]?.running == true)

    /** The user chose another provider: the others' syncs end (one at a time), the chosen one looks at the local player. */
    fun providerChanged() {
        val key = key()
        for ((id, sync) in made) if (id != key) sync.stop("the account provider changed")
        listen.refresh()
    }

    /** The songs an extension streams (or will), as the sync sees them: only those are looked up in the catalog. */
    private val live = LinkedHashSet<SyncTrack>()

    private fun noteLive(t: SyncTrack) = synchronized(live) {
        live.remove(t)
        live.add(t)
        while (live.size > LIVE_KEPT) live.remove(live.first())
    }

    private object CatalogIds : TrackIdResolver {
        override fun idFor(track: SyncTrack, provider: String): String? {
            if (!ConnectMirrorPref.on || DataSaver.active) return null
            if (synchronized(live) { track !in live }) return null
            return CatalogRuntime.trackIds.idFor(track, provider)
        }
    }

    /** Once, at start (SongPlayer's init). */
    fun attach() {
        // Read at start: a new install stores its default (off) before an update could take it for an older install.
        ConnectMirrorPref.on
        attachedAll = true
        listen.attach()
    }

    /** [t] as the sync sees it: its Spotify id, title, artist, and duration. */
    fun trackOf(t: LocalTrack): SyncTrack = SyncTrack(
        ids = LocalPlayer.spotifyIdOf(t).takeIf { it.isNotBlank() }?.let { mapOf(SpotifySyncRules.PROVIDER to it) }.orEmpty(),
        title = t.title, artists = listOf(t.artist).filter { it.isNotBlank() }, durationMs = t.durationMs,
    ).also { if (it.ids[provider].isNullOrBlank() && t.uri.scheme == ExtensionAudio.SCHEME) noteLive(it) }

    private fun idTrack(spotifyId: String): SyncTrack? =
        spotifyId.takeIf { it.isNotBlank() }?.let { SyncTrack(ids = mapOf(SpotifySyncRules.PROVIDER to it)) }

    /** The local player on [t], whose state is [playing], [positionMs], [durationMs]; the rest read now. */
    fun localNow(t: LocalTrack, playing: Boolean, positionMs: Long, durationMs: Long): LocalNow {
        val (previous, next) = LocalPlayer.neighbourIds()
        val downloaded = OfflineStore.byLocalId(t.id)
        val live = isMirrorEligibleLocal(
            uriScheme = t.uri.scheme,
            downloadedTrackId = downloaded?.trackId,
            downloadedIsEpisode = downloaded?.isEpisode == true,
            online = OfflineStore.isOnline(Graph.app),
        )
        return LocalNow(
            track = trackOf(t), live = live,
            playing = playing, positionMs = positionMs, durationMs = durationMs,
            knownLengthMs = LocalPlayer.knownLength(), buffering = LocalPlayer.isBuffering(), audible = LocalPlayer.isPlaying(),
            rate = LocalPlayer.rate(), repeatsCurrent = LocalPlayer.repeatsCurrent(),
            previous = idTrack(previous), next = idTrack(next), contextUri = LocalPlayer.contextUri,
        )
    }

    fun onLocal(t: LocalTrack, playing: Boolean, positionMs: Long, durationMs: Long) {
        listen.onLocal(localNow(t, playing, positionMs, durationMs))
    }

    fun localQueueChanged() { listen.localQueueChanged(LocalPlayer.queuedTracks().map(::trackOf)) }

    /** Adopts remote queued items right after [at] in [list] when enabled. */
    fun withRemoteQueue(list: List<LocalTrack>, at: Int): Pair<List<LocalTrack>, List<LocalTrack>> {
        val next = list.drop(at + 1)
        val takes = listen.adoptRemoteQueue(next.map(::trackOf))
        val taken = takes.mapNotNull { take ->
            when (take) {
                is QueueTake.Local -> next[take.index]
                is QueueTake.Remote -> ExtensionAudio.queueTrack(SongPlayer.songOf(take.item))
            }
        }
        if (taken.isEmpty()) return list to emptyList()
        val matched = takes.count { it is QueueTake.Local }
        listen.remoteQueueTaken(taken.map(::trackOf))
        return (list.take(at + 1) + taken + next.drop(matched)) to taken
    }

    // --- The watch ---------------------------------------------------------------------------

    private class Watch(val now: LocalNow, val at: Long)
    @Volatile private var watch: Watch? = null
    private val main = Handler(Looper.getMainLooper())
    private val watchGone = Runnable { if (watch != null) { watch = null; listen.stop("the watch said nothing past its song's end") } }

    /** The watch plays (from its extensions) and the phone's own local player does not: the sync follows the watch. */
    val watchActive: Boolean get() = watch != null && !LocalPlayer.active.value

    private fun watchNow(): LocalNow? = watch?.let { w ->
        if (!w.now.playing) w.now
        else w.now.copy(
            positionMs = (w.now.positionMs + (SystemClock.elapsedRealtime() - w.at))
                .coerceAtMost(w.now.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE),
        )
    }

    /** Handles watch extension playback state reports when the phone's local player is inactive. */
    fun watchReport(body: String) {
        val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return
        fun text(k: String) = (o[k] as? JsonPrimitive)?.content
        main.post {
            main.removeCallbacks(watchGone)
            val uri = text("uri")?.takeIf { it.isNotBlank() }
            if (text("stopped") == "true" || uri == null) {
                if (watch != null) { watch = null; if (!LocalPlayer.active.value) listen.stop("the watch stopped") }
                return@post
            }
            val duration = text("durationMs")?.toLongOrNull() ?: 0L
            val position = text("positionMs")?.toLongOrNull() ?: 0L
            val playing = text("playing") == "true"
            val artists = (o["artists"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            val track = SyncTrack(
                ids = uri.takeIf { it.startsWith("spotify:track:") }
                    ?.let { mapOf(SpotifySyncRules.PROVIDER to it.substringAfterLast(':')) }.orEmpty(),
                title = text("name").orEmpty(), artists = artists, durationMs = duration,
            )
            val reported = LocalNow(track = track, live = true, playing = playing, positionMs = position, durationMs = duration)
            watch = Watch(reported, SystemClock.elapsedRealtime())
            AppLog.d("watch plays ${text("name")} (${if (playing) "playing" else "paused"} at ${position / 1000} s)")
            if (LocalPlayer.active.value) return@post
            listen.onLocal(watchNow() ?: reported)
            if (playing && duration > 0L) main.postDelayed(watchGone, (duration - position).coerceAtLeast(0L) + WATCH_GRACE_MS)
        }
    }

    private object Host : ListenSyncHost {
        override fun local(): LocalNow? =
            LocalPlayer.current()?.let { localNow(it, LocalPlayer.playWhenReady(), LocalPlayer.position(), LocalPlayer.duration()) }
                ?: watchNow()

        override fun queued(): List<SyncTrack> = LocalPlayer.queuedTracks().map(::trackOf)
        override val localActive: Boolean get() = LocalPlayer.active.value || watch != null
        override val routing: Boolean get() = SongPlayer.routing

        override val enabled: Boolean
            get() = ConnectMirrorPref.on && !YtmWebPlayback.active && when (provider) {
                AccountProviders.YTMUSIC -> YtmRuntime.signedIn
                AccountProviders.NONE -> false
                else -> true
            }

        override val dataSaver: Boolean get() = DataSaver.active
        override val engineIntended: Boolean get() = SongPlayer.engineIntended()

        override fun pause() { LocalPlayer.pause() }
        override fun resume() { LocalPlayer.resume() }
        override fun seekTo(ms: Long) { LocalPlayer.seekTo(ms) }
        override fun next() { LocalPlayer.next() }
        override fun previous() { LocalPlayer.previousItem() }
        override fun stop() { LocalPlayer.stop() }

        override fun playRemotePick(item: NowPlaying, contextUri: String?, positionMs: Long) {
            SongPlayer.followRemotePlay(item, contextUri, positionMs)
        }

        override fun playHereAgain() { SongPlayer.backThroughExtensions() }

        override fun syncRunning(on: Boolean) {
            if (on && provider == AccountProviders.SPOTIFY) Extensions.mirrorReset("Myspoti plays the song on Spotify itself")
            if (on && provider == AccountProviders.SPOTIFY && lastKey != SPOTIFY_ENGINE) NativeAudio.leaveForMirror()
            LocalPlayer.setMirrorFocus(mirrorYieldsFocus(on, lastKey))
        }

        override fun log(line: String) { AppLog.d(line) }
    }
}

/** No account provider: nothing is synced, nothing is read. */
private object NoSync : ListenSync {
    override val provider: String = AccountProviders.NONE
    override val running = false
    override val waitsBack = false
    override fun attach() {}
    override fun onLocal(now: LocalNow) {}
    override fun onLocalRepeat() {}
    override fun onProviderState(s: PlayerState) {}
    override fun onProviderPlayback(s: PlayerState, moved: Boolean, intended: Boolean) {}
    override fun stop(reason: String, pauseRemote: Boolean) = false
    override suspend fun awaitEnded() {}
    override fun leaving(device: String) {}
    override fun refresh() {}
    override fun status() = ListenSyncStatus(provider, false, false, null, null, false, null, false, null, remoteControl = false, note = "no account provider chosen")
    override fun localQueueChanged(queued: List<SyncTrack>) {}
    override fun adoptRemoteQueue(localNext: List<SyncTrack>): List<QueueTake> = emptyList()
    override fun remoteQueueTaken(taken: List<SyncTrack>) {}
}
