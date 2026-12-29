package app.myspoti.spotify.sync

import app.myspoti.api.PlayerState
import app.myspoti.api.sync.ListenSync
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.ListenSyncRules
import app.myspoti.api.sync.ListenSyncRules.Lead
import app.myspoti.api.sync.ListenSyncRules.Want
import app.myspoti.api.sync.ListenSyncStatus
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.QueueTake
import app.myspoti.api.sync.SyncTrack
import app.myspoti.api.sync.TrackIdResolver
import app.myspoti.spotify.sync.SpotifySyncRules.TRACK_PREFIX
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Spotify's listen sync ("Count extension plays on Spotify"): while the local player plays a song an
 * extension streams live, the hidden Web Player page plays the same Spotify track at the same place,
 * unheard and at its lowest quality. The phone stays one Spotify Connect device whatever makes the
 * sound: Spotify's apps (and Myspoti on another phone) see the song and command it. Their pause,
 * seek or skip reach the page, whose state the local player follows here ([ListenSyncHost]); the
 * phone's own controls drive the local player as before, and the page follows it. The play is the
 * page's own, counted by Spotify as any other: nothing is reported besides the page's own playback.
 * Downloads and files of the phone are never synced.
 *
 * The track is the one [resolver] gives for the local song ([TrackIdResolver.KnownIds]: the
 * Spotify id it already carries). The decisions are [ListenSyncRules] and [app.myspoti.api.sync.QueueSyncRules];
 * this runs them on [scope] (the main thread in the app), on the two players' own events and one slow
 * drift check. [clock] is a monotonic clock in ms, [wallClock] the one the page's states are dated with.
 */
class SpotifyListenSync(
    internal val page: SyncPage,
    internal val host: ListenSyncHost,
    internal val scope: CoroutineScope,
    internal val clock: () -> Long,
    private val resolver: TrackIdResolver = TrackIdResolver.KnownIds,
    internal val wallClock: () -> Long = System::currentTimeMillis,
) : ListenSync {
    override val provider: String get() = SpotifySyncRules.PROVIDER

    internal val echo = ListenSyncRules.Echo(clock)
    private val lock = Mutex()
    internal val queueSync = SpotifyQueueSync(page, host, scope, ::uriOf, running = { running }, landedOn = ::landedOn)
    internal val licenceGuard = MirrorLicenceGuard()

    /** Bumped when the sync ends: commands still waiting for the lock are dropped. */
    internal var generation = 0

    @Volatile override var running = false
        private set

    internal fun setRunning(value: Boolean) {
        running = value
    }

    internal var want: Want? = null
    internal var previousUri: String? = null
    internal var gapFrom: Long? = null
    private var localUri: String? = null
    private var localWasPlaying = false
    private var localAtMs = 0L
    private var localAtTime = 0L
    internal var landed = false
    internal var retries = 0
    internal var resends = 0
    internal var pendingContext: String? = null
    internal var lastWeb: PlayerState? = null
    private var stalled = false
    internal var failedUri: String? = null
    internal var backoffStep = 0
    internal var playedContext: String? = null
    internal val missedContexts = HashSet<String>()
    internal var recoverUntil = 0L
    internal var takeoverGraceUntil = 0L
    internal var heldForAd = false
    internal var adExpectedUntil = 0L
    internal var handedAway = false
    internal var firstPlay = false
    internal var newSong = false

    /** The end of the last sync (page heard again, quality back): the next command waits for it. */
    private var ending: Job? = null
    private var attached = false
    /** The page's device has not joined [ListenSyncRules.JOIN_WAIT_MS] after it was ready: commanded anyway. */
    private var joinWaitedOut = false

    internal val remote = SpotifyListenSyncRemote(this)
    internal val connect = SpotifyListenSyncConnect(this)

    private val joinWait = Later(scope) {
        if (!page.ready.value || page.adPlaying.value || page.joined.value) return@Later
        joinWaitedOut = true
        if (want != null && running) log("the page's device has not joined Spotify Connect ${ListenSyncRules.JOIN_WAIT_MS / 1000} s after the page was back: its song is sent anyway")
        remote.pageBack()
    }
    internal val recheck: Later = Later(scope) { remote.recheckNow() }
    internal val sendPlay = Later(scope) { connect.sendPlayNow() }
    private val stallCheck = Later(scope) {
        val now = host.local()
        if (!running || now?.buffering != true || !now.playing) return@Later
        log("the local player is buffering: the page waits for it")
        stalled = true
        poke()
    }

    /** Follows the page's Connect status (read by its watcher, no call of its own). Once, at start. */
    override fun attach() {
        if (attached) return
        attached = true
        scope.launch { page.playsElsewhere.collect { away -> if (away) connect.wentAway() else connect.cameBack() } }
        scope.launch {
            combine(page.ready, page.adPlaying, page.joined) { ready, ad, joined ->
                if (ad && running && !heldForAd) {
                    heldForAd = true
                    adExpectedUntil = 0L
                    log("an ad plays on the page: held until its end")
                }
                if (!ready) {
                    joinWaitedOut = false
                    joinWait.cancel()
                } else if (!ad && !joined && page.joinReported && !joinWaitedOut) {
                    joinWait.schedule(ListenSyncRules.JOIN_WAIT_MS)
                }
                pageUsable()
            }.distinctUntilChanged().collect { usable -> if (usable) remote.pageBack() }
        }
        if (page.ownStates) scope.launch { page.state.collect { s -> s?.let(remote::ownState) } }
    }

    /** The page can take commands: loaded, no ad on, its device joined (see [ListenSyncRules.pageUsable]). */
    private fun pageUsable(): Boolean = ListenSyncRules.pageUsable(
        ready = page.ready.value,
        ad = page.adPlaying.value,
        joined = page.joined.value,
        joinReported = page.joinReported,
        waitedOut = joinWaitedOut,
    )

    /** The Spotify id [resolver] gives for [t], or null. */
    internal fun idOf(t: SyncTrack): String? = resolver.idFor(t, SpotifySyncRules.PROVIDER)

    /** The Spotify uri of [t], or null when no id is known for it. */
    internal fun uriOf(t: SyncTrack): String? = idOf(t)?.let { TRACK_PREFIX + it }

    override fun onLocal(now: LocalNow) {
        val id = idOf(now.track)
        val uri = TRACK_PREFIX + id.orEmpty()
        val time = clock()
        val expected = if (uri != localUri) null else localAtMs + if (localWasPlaying) time - localAtTime else 0L
        val moved = ListenSyncRules.localMoved(localWasPlaying, now.playing, expected, now.positionMs)
        if (uri != localUri) {
            localUri = uri
            failedUri = null
            backoffStep = 0
        }
        localWasPlaying = now.playing
        localAtMs = now.positionMs
        localAtTime = time
        if (now.rate != 1f) {
            if (running) stop("the song plays at ${now.rate}×, Spotify plays at 1× only")
            return
        }
        if (!ListenSyncRules.eligible(now.live, id?.takeIf(SpotifySyncRules::isTrackId), host.enabled, host.dataSaver)) {
            if (running) stop(if (now.live) "not mirrored: ${now.track.title}" else "a download or a file of the phone plays")
            return
        }
        if (running) {
            trackStall(now.playing, now.buffering)
            if (landed && !page.licenceRefusedWithin(LICENCE_SKIP_MS)) licenceGuard.onHealthyPlayback(time, LICENCE_SKIP_MS)
        }
        if (running && failedUri == uri && pendingContext != null && moved && now.playing && licenceGuard.holdRemainingMs(time) == 0L) {
            log("tried again on the page at a play or seek: $uri")
            sendPlay.runNow()
        }
        val w = want
        val local = ListenSyncRules.Local(uri, now.playing, now.positionMs, now.durationMs)
        val elsewhere = page.playsElsewhere.value
        when (val lead = ListenSyncRules.onLocal(local, w, stalled, echo.quiet(), webAt(w), previousUri)) {
            Lead.Nothing -> {}
            is Lead.Start -> connect.start(lead.uri, lead.positionMs, now.contextUri)
            Lead.Pause -> {
                want = w?.copy(paused = true)
                if (!elsewhere && pendingContext == null) command(ECHO_MS) { page.pause() }
            }
            is Lead.Resume -> {
                if (elsewhere) {
                    connect.start(uri, now.positionMs, now.contextUri)
                } else if (pendingContext != null) {
                    want = w?.copy(paused = false)
                    val wait = licenceGuard.holdRemainingMs(time)
                    if (wait > 0) sendPlay.schedule(wait) else sendPlay.runNow()
                } else {
                    want = w?.copy(paused = false)
                    command(ECHO_MS) {
                        lead.alignMs?.let { page.seek(it) }
                        page.resume()
                    }
                }
            }
            is Lead.Align -> if (!elsewhere && pendingContext == null) {
                log("${lead.ms - (webAt(w) ?: lead.ms)} ms out of step: the page is put back")
                command(ECHO_MS) { page.seek(lead.ms) }
            }
        }
    }

    /** The local player played its song again from 0:00 (repeat): the page plays it anew too. */
    override fun onLocalRepeat() {
        if (!running || page.playsElsewhere.value) return
        val uri = localUri ?: return
        if (want?.uri != uri) return
        connect.start(uri, 0L, host.local()?.contextUri.orEmpty())
    }

    /** A state of the page while the sync runs: a remote command, or our own echo. */
    override fun onProviderState(s: PlayerState) = remote.onProviderState(s)

    override fun stop(reason: String, pauseRemote: Boolean): Boolean {
        if (!running) return false
        running = false
        generation++
        val heard = pauseRemote && want?.paused == false && !page.playsElsewhere.value
        want = null
        previousUri = null
        lastWeb = null
        gapFrom = null
        landed = false
        stalled = false
        heldForAd = false
        adExpectedUntil = 0L
        recheck.cancel()
        sendPlay.cancel()
        pendingContext = null
        connect.clearOnStop()
        stallCheck.cancel()
        echo.clear()
        host.syncRunning(false)
        log("off: $reason")
        ending = scope.launch {
            lock.withLock {
                if (heard) runCatching { page.pause() }.onFailure { log("ending: pause failed: ${it.message}") }
                runCatching { page.setLocalMute(false) }.onFailure { log("ending: unmute failed: ${it.message}") }
                runCatching { page.setMirroring(false) }.onFailure { log("ending: quality not restored: ${it.message}") }
            }
        }
        return true
    }

    override suspend fun awaitEnded() {
        ending?.join()
    }

    private fun landedOn(uri: String): Boolean = running && landed && want?.uri == uri

    override val waitsBack: Boolean get() = handedAway

    override fun leaving(device: String) {
        if (stop("playback moved to $device", pauseRemote = false)) handedAway = true
    }

    override fun refresh() {
        if (!host.enabled) {
            stop("the setting was turned off")
            failedUri = null
            licenceGuard.reset()
        } else {
            scope.launch { poke() }
        }
    }

    override fun onProviderPlayback(s: PlayerState, moved: Boolean, intended: Boolean) =
        connect.onProviderPlayback(s, moved, intended)

    /** The local player as it is now, judged as a state of it. */
    internal fun poke() {
        if (!host.localActive || host.routing) return
        host.local()?.let(::onLocal)
    }

    /** Where the page should be now on [w]'s song, from its last state; null when unknown. */
    private fun webAt(w: Want?): Long? = if (gapFrom != null) null else {
        lastWeb?.takeIf { w != null && it.item?.uri == w.uri && !it.isBuffering }?.positionAt(wallClock())
    }

    private fun trackStall(playing: Boolean, buffering: Boolean) {
        if (playing && buffering) {
            if (!stalled && !stallCheck.pending) stallCheck.schedule(STALL_MS)
        } else {
            stallCheck.cancel()
            stalled = false
        }
    }

    /**
     * Sends [block] after the sync's earlier commands (and an ending, see [stop]); its answers are its
     * echo for [echoMs]. [block] is told whether this sync still runs (`live`), to check between steps.
     */
    internal fun command(echoMs: Long, block: suspend (live: () -> Boolean) -> Unit) {
        echo.sent(echoMs)
        val gen = generation
        val live = { gen == generation }
        scope.launch {
            lock.withLock {
                if (!live()) return@withLock
                if (!pageUsable()) {
                    log("held: the page is in an ad or reloading")
                    return@withLock
                }
                runCatching { block(live) }.onFailure { log("command failed: ${it.message}") }
                if (!live()) return@withLock
                echo.sent(echoMs)
            }
        }
    }

    override fun status() = ListenSyncStatus(
        provider,
        host.enabled,
        running,
        want?.uri,
        want?.paused,
        landed,
        webAt(want),
        handedAway,
        failedUri,
    )

    override fun localQueueChanged(queued: List<SyncTrack>) = queueSync.localChanged(queued)

    override fun adoptRemoteQueue(localNext: List<SyncTrack>): List<QueueTake> = queueSync.adopt(localNext)

    override fun remoteQueueTaken(taken: List<SyncTrack>) = queueSync.taken(taken)

    internal fun log(line: String) = host.log("mirror: $line")

    companion object {
        const val LICENCE_SKIP_MS = 15_000L
        const val PLAY_ECHO_MS = 6_000L
        const val ECHO_MS = 2_500L
        const val STALL_MS = 1_000L
        const val DRIFT_CHECK_MS = 20_000L
        const val MAX_RETRIES = 1
        const val RECHECK_SLACK_MS = 100L
        const val RECENT_MS = 15_000L
        const val MAX_RECENT = 4
        const val MAX_RESENDS = 2
        const val START_COALESCE_MS = 300L
        const val RECOVER_MS = 10_000L
        const val AD_EXPECT_MS = 8_000L
        const val MAX_MISSED = 32
        const val DEVICES_WAIT_MS = 1_500L
        const val PULL_WAIT_MS = 5_000L
        const val TAKE_BACK_WINDOW_MS = 60_000L
        const val MAX_TAKE_BACKS = 3
    }
}
