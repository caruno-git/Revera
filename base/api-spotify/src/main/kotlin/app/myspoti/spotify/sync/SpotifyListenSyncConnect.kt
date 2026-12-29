package app.myspoti.spotify.sync

import app.myspoti.api.Device
import app.myspoti.api.PlayerState
import app.myspoti.api.sync.ListenSyncRules
import app.myspoti.api.sync.ListenSyncRules.Want
import app.myspoti.api.sync.QueueSyncRules
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Handles mirror play dispatch, Connect device handoff/takeback, and periodic drift checks for
 * [SpotifyListenSync].
 */
internal class SpotifyListenSyncConnect(private val sync: SpotifyListenSync) {
    private val page get() = sync.page
    private val host get() = sync.host
    private val scope get() = sync.scope
    private val clock get() = sync.clock
    private val wallClock get() = sync.wallClock

    /** The plays the sync sent lately: song and when ([clock]), newest last. */
    private val recentPlays = ArrayDeque<Pair<String, Long>>()

    /** When the sync took playback back from this phone's Spotify app lately ([clock]), oldest first. */
    private val takenBack = ArrayDeque<Long>()

    private var driftJob: Job? = null

    fun clearOnStop() {
        recentPlays.clear()
        driftJob?.cancel()
        driftJob = null
    }

    /** The songs the sync asked the page to play in the last [SpotifyListenSync.RECENT_MS]. */
    fun recentUris(): List<String> {
        val since = clock() - SpotifyListenSync.RECENT_MS
        return recentPlays.filter { it.second >= since }.map { it.first }
    }

    /** The page plays [uri] from [at], unheard (the sync starts, or goes on with the local player's next song). */
    fun start(uri: String, at: Long, contextUri: String) {
        if (!sync.running) {
            sync.setRunning(true)
            sync.firstPlay = true
            host.syncRunning(true)
            startDriftCheck()
            sync.takeoverGraceUntil = clock() + SpotifyListenSync.RECOVER_MS
            sync.log("on")
        }
        sync.handedAway = false
        sync.previousUri = sync.want?.uri
        sync.want = Want(uri, paused = false)
        sync.landed = false
        sync.retries = 0
        sync.resends = 0
        sync.lastWeb = null
        sync.gapFrom = null
        sync.failedUri = null
        sync.backoffStep = 0
        sync.pendingContext = SpotifySyncRules.playContext(contextUri, uri, sync.missedContexts)
        sync.newSong = true
        val stormWait = sync.licenceGuard.stormHoldRemainingMs(clock())
        if (stormWait > 0) sync.log("$uri held ${stormWait / 1000} s (audio licence backoff)")
        else sync.log("$uri plays unheard on Spotify from $at ms")
        sync.echo.sent(SpotifyListenSync.PLAY_ECHO_MS)
        sync.sendPlay.schedule(maxOf(SpotifyListenSync.START_COALESCE_MS, stormWait))
    }

    fun sendPlayNow() {
        val w = sync.want?.takeIf { sync.running } ?: return
        val context = sync.pendingContext ?: return
        if (w.paused) return
        sync.pendingContext = null
        playNow(w.uri, context, sync.newSong)
        sync.newSong = false
    }

    /**
     * Plays [uri] (in [context]) on the page from the local position, unheard, noted as the sync's own play.
     */
    fun playNow(uri: String, context: String, newSong: Boolean = false) {
        val at = host.local()?.positionMs ?: 0L
        val first = sync.firstPlay
        sync.firstPlay = false
        val now = clock()
        sync.licenceGuard.onPlaySent(now)
        recentPlays.addLast(uri to now)
        while (recentPlays.size > SpotifyListenSync.MAX_RECENT) recentPlays.removeFirst()
        sync.playedContext = context
        sync.recheck.schedule(SpotifyListenSync.PLAY_ECHO_MS + SpotifyListenSync.RECHECK_SLACK_MS)
        sync.command(SpotifyListenSync.PLAY_ECHO_MS) { live ->
            page.setMirroring(true)
            if (!page.localMute) page.setLocalMute(true)
            val device = if (first) activeElsewhere() else null
            if (QueueSyncRules.pullsHere(first, elsewhere = device != null)) {
                sync.log("$device has playback: pulled here before the page plays")
                val pulled = withTimeoutOrNull(SpotifyListenSync.PULL_WAIT_MS) { runCatching { page.pullHere() } }
                if (pulled?.isSuccess != true) sync.log("pull here failed: ${pulled?.exceptionOrNull()?.message ?: "no answer"}")
            }
            if (!live()) return@command
            val s = page.state.value
            val queued = page.queue.value?.queued.orEmpty()
            val way = if (newSong) QueueSyncRules.way(uri, s?.item?.uri, s?.isPaused == false, queued.map { it.uri }) else QueueSyncRules.Way.Play
            if (s?.item?.uri != null && s.item?.uri != uri && s.item?.uri == page.adDueAfter()) {
                sync.log("an ad is due after ${s.item?.uri} on Spotify: $uri plays there after it")
                sync.adExpectedUntil = clock() + SpotifyListenSync.AD_EXPECT_MS
            }
            when (way) {
                QueueSyncRules.Way.Already -> {
                    sync.log("the page plays $uri already (gone on to its queued copy): kept in step")
                    val web = s?.positionAt(wallClock()) ?: at
                    if (abs(web - at) > ListenSyncRules.DRIFT_MS) page.seek(at)
                }
                is QueueSyncRules.Way.Skip -> {
                    sync.log("$uri played from Spotify's queue")
                    page.skipTo(queued[way.index])
                    sync.queueSync.consumed(uri)
                    if (at > ListenSyncRules.DRIFT_MS) page.seek(at)
                }
                QueueSyncRules.Way.Play -> page.play(context, trackUri = uri.takeIf { it != context }, positionMs = at)
            }
        }
    }

    /** Follows a remote move only while this phone is still Spotify Connect's active device. */
    fun followIfHere(uri: String, line: String, follow: () -> Unit) {
        val gen = sync.generation
        scope.launch {
            val device = activeElsewhere()
            if (gen != sync.generation || !sync.running) return@launch
            if (!ListenSyncRules.followsRemote(device != null)) {
                sync.log("$uri plays on $device, which took playback: the local player stops, not followed")
                sync.handedAway = true
                host.stop()
                return@launch
            }
            sync.log(line)
            follow()
        }
    }

    /** The name of the device of the account that is Spotify Connect's active one when it is not this page, or null. */
    suspend fun activeElsewhere(): String? {
        if (page.playsElsewhere.value) return page.devices.value.firstOrNull { it.active && !it.local }?.name ?: "another device"
        withTimeoutOrNull(SpotifyListenSync.DEVICES_WAIT_MS) { runCatching { page.refreshDevices() } }
        return page.devices.value.firstOrNull { it.active && !it.local }?.name
    }

    /** Another device of the account took playback while synced. */
    fun wentAway() {
        if (!sync.running || sync.want == null) return
        val left = maxOf(sync.recoverUntil, sync.takeoverGraceUntil) - clock()
        if (left > 0) {
            if (sync.want?.paused == false) sync.log("another device seems to play while the page settles: checked again in ${left / 1000} s")
            scope.launch {
                delay(left + 500)
                if (page.playsElsewhere.value) wentAway()
            }
            return
        }
        val gen = sync.generation
        scope.launch {
            withTimeoutOrNull(SpotifyListenSync.DEVICES_WAIT_MS) { runCatching { page.refreshDevices() } }
            if (gen != sync.generation || !sync.running || !page.playsElsewhere.value) return@launch
            val app = SpotifySyncRules.ownPhoneApp(page.devices.value, page.phoneName)
            if (app != null && takeBackFrom(app)) return@launch
            if (sync.want?.paused != false) return@launch
            val device = app?.name ?: page.devices.value.firstOrNull { it.active && !it.local }?.name ?: "another device"
            sync.log("$device took playback: the local player stops")
            sync.handedAway = true
            host.stop()
        }
    }

    /** Pulls playback back from this phone's Spotify app when it grabbed the mirrored track. */
    private fun takeBackFrom(app: Device): Boolean {
        val w = sync.want ?: return false
        val s = page.state.value
        val uri = s?.item?.uri
        if (uri != null && uri != w.uri) {
            sync.log("this phone's Spotify app plays $uri, not ${w.uri}: picked there, it keeps playback")
            return false
        }
        val now = clock()
        while (takenBack.isNotEmpty() && now - takenBack.first() > SpotifyListenSync.TAKE_BACK_WINDOW_MS) takenBack.removeFirst()
        if (takenBack.size >= SpotifyListenSync.MAX_TAKE_BACKS) {
            sync.log("this phone's Spotify app took playback again (${takenBack.size} times in ${SpotifyListenSync.TAKE_BACK_WINDOW_MS / 1000} s): left to it")
            return false
        }
        takenBack.addLast(now)
        sync.takeoverGraceUntil = now + SpotifyListenSync.RECOVER_MS
        sync.firstPlay = true
        val plays = s != null && !s.isPaused && !s.isBuffering
        if (w.paused && !plays) {
            sync.log("this phone's Spotify app (${app.name}) took ${w.uri}, paused: pulled back at the local player's resume")
            return true
        }
        sync.log("this phone's Spotify app (${app.name}) took ${w.uri}: pulled back to the page, the song goes on here")
        val local = host.local()
        start(w.uri, local?.positionMs ?: 0L, local?.contextUri.orEmpty())
        if (w.paused) host.resume()
        return true
    }

    /** This page is Connect's active device again. */
    fun cameBack() {
        if (sync.handedAway) page.state.value?.let { sync.onProviderPlayback(it, moved = false, intended = host.engineIntended) }
    }

    fun onProviderPlayback(s: PlayerState, moved: Boolean, intended: Boolean) {
        if (host.localActive || host.routing) return
        val playingHere = !s.isPaused && !s.isBuffering && s.item != null && !page.playsElsewhere.value
        if (!playingHere) return
        val back = ListenSyncRules.backHere(playingHere, sync.handedAway, moved, intended, host.enabled)
        sync.handedAway = false
        if (!back) return
        scope.launch {
            val device = activeElsewhere()
            if (ListenSyncRules.backHere(playingHere, true, moved, intended, host.enabled, activeElsewhere = device != null)) {
                host.playHereAgain()
            } else if (device != null) {
                sync.handedAway = true
                sync.log("playback plays on $device, not on this phone: not taken back")
            }
        }
    }

    /** Between events the two clocks can part slowly: looked at again every [SpotifyListenSync.DRIFT_CHECK_MS]. */
    private fun startDriftCheck() {
        driftJob?.cancel()
        driftJob = scope.launch {
            while (true) {
                delay(SpotifyListenSync.DRIFT_CHECK_MS)
                if (host.local()?.audible == true) sync.poke()
            }
        }
    }
}
