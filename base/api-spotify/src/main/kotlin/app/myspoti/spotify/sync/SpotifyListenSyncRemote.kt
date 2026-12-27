package app.myspoti.spotify.sync

import app.myspoti.api.PlayerState
import app.myspoti.api.sync.ListenSyncRules
import app.myspoti.api.sync.ListenSyncRules.Follow
import app.myspoti.api.sync.ListenSyncRules.Want
import app.myspoti.spotify.sync.SpotifySyncRules.TRACK_PREFIX

/**
 * Processes provider playback states, echo rechecks, licence-failure backoff, and post-ad/reload
 * recovery for [SpotifyListenSync].
 */
internal class SpotifyListenSyncRemote(private val sync: SpotifyListenSync) {
    private val page get() = sync.page
    private val host get() = sync.host
    private val clock get() = sync.clock
    private val wallClock get() = sync.wallClock

    private var ignoredLicenceSkips = 0

    /** The last state [ownState] judged: playing, and on which song. */
    private var ownPlaying = false
    private var ownUri: String? = null

    /**
     * A state of a page that feeds its own ([SyncPage.ownStates]): while the local player plays, a
     * remote command or an echo ([onProviderState]); else playback started or moved to this device
     * from another one, which goes back through the extensions ([SpotifyListenSync.onProviderPlayback]).
     */
    fun ownState(s: PlayerState) {
        if (s.isBuffering) return
        val playing = !s.isPaused
        val moved = playing && (!ownPlaying || ownUri != s.item?.uri)
        ownPlaying = playing
        ownUri = s.item?.uri
        if (host.localActive) {
            if (sync.running) onProviderState(s)
            return
        }
        if (moved || sync.handedAway) sync.onProviderPlayback(s, moved, intended = host.engineIntended)
    }

    /** A state of the page while the sync runs: a remote command, or our own echo. */
    fun onProviderState(s: PlayerState) {
        val w = sync.want ?: return
        val item = s.item ?: return
        val nowMs = wallClock()
        if (s.isBuffering || page.adPlaying.value || page.licenceLimited()) {
            if (sync.gapFrom == null) sync.gapFrom = sync.lastWeb?.takeIf { it.item?.uri == w.uri }?.positionAt(nowMs)
            return
        }
        if (item.uri != w.uri && clock() < sync.adExpectedUntil) return
        val web = ListenSyncRules.Remote(item.uri, s.isPaused, s.positionAt(nowMs))
        val before = sync.lastWeb?.takeIf { it.item?.uri == w.uri }
        val predicted = before?.takeIf { item.uri == w.uri }?.positionAt(nowMs)
        val wantAt = if (item.uri == w.uri) web.positionMs else before?.positionAt(nowMs)
        val wantLength = (if (item.uri == w.uri) item.durationMs else before?.item?.durationMs) ?: 0L
        val gap = sync.gapFrom
        sync.gapFrom = null
        if (item.uri == w.uri) sync.lastWeb = s
        if (item.uri == w.uri && !s.isPaused) {
            if (sync.failedUri == w.uri) sync.log("the page plays ${w.uri} again")
            if (!sync.landed) sync.queueSync.landed()
            sync.landed = true
            sync.failedUri = null
            sync.backoffStep = 0
            if (!page.licenceRefusedWithin(SpotifyListenSync.LICENCE_SKIP_MS)) {
                sync.licenceGuard.onHealthyPlayback(clock(), SpotifyListenSync.LICENCE_SKIP_MS)
            }
        }
        val now = host.local() ?: return
        val local = ListenSyncRules.Local(
            TRACK_PREFIX + sync.idOf(now.track).orEmpty(),
            now.playing,
            now.positionMs,
            now.knownLengthMs ?: 0L,
            nextUri = now.next?.let(sync::uriOf),
            previousUri = now.previous?.let(sync::uriOf),
        )
        val quiet = sync.echo.quiet()
        if (quiet) sync.recheck.schedule(sync.echo.remainingMs() + SpotifyListenSync.RECHECK_SLACK_MS)
        val sure = sync.landed && clock() >= sync.recoverUntil
        val f = ListenSyncRules.onRemote(
            web,
            w,
            local,
            quiet,
            sure,
            predicted,
            sync.previousUri,
            gap,
            wantAt,
            wantLength,
            sync.connect.recentUris(),
            now.repeatsCurrent,
        )
        if (f != Follow.Nothing && page.licenceRefusedWithin(SpotifyListenSync.LICENCE_SKIP_MS)) {
            handleLicenceFailure(w, web, s, f)
            return
        }
        when (f) {
            Follow.Nothing -> {}
            Follow.Retry -> if (sync.pendingContext != null) Unit else if (sync.retries++ < SpotifyListenSync.MAX_RETRIES) {
                sync.playedContext?.takeIf { it != w.uri && sync.missedContexts.size < SpotifyListenSync.MAX_MISSED }?.let {
                    sync.missedContexts += it
                    sync.log("$it put the page on ${web.uri}: its songs are played alone")
                }
                sync.log("the page did not take ${w.uri}: played again")
                sync.connect.playNow(w.uri, w.uri)
            } else {
                backOff(w)
            }
            Follow.Pause -> {
                sync.log("paused on another device")
                sync.want = w.copy(paused = true)
                host.pause()
            }
            Follow.Resume -> {
                sync.log("resumed on another device")
                sync.want = w.copy(paused = false)
                host.resume()
            }
            is Follow.Seek -> {
                sync.log("moved to ${f.ms} ms on another device")
                host.seekTo(f.ms)
            }
            Follow.Next -> {
                moved(web, s)
                sync.connect.followIfHere(web.uri, "next on another device") { host.next() }
            }
            Follow.Previous -> {
                moved(web, s)
                sync.connect.followIfHere(web.uri, "previous on another device") { host.previous() }
            }
            Follow.Resend -> if (sync.pendingContext != null) Unit else if (sync.resends++ < SpotifyListenSync.MAX_RESENDS) {
                sync.log("the page is still on ${web.uri}, played earlier by the mirror: ${w.uri} sent again")
                sync.connect.playNow(w.uri, w.uri)
            } else {
                backOff(w)
            }
            is Follow.Play -> {
                moved(web, s)
                sync.connect.followIfHere(f.uri, "${f.uri} picked on another device") { host.playRemotePick(item, s.contextUri, f.positionMs) }
            }
            is Follow.Align -> sync.command(SpotifyListenSync.ECHO_MS) { page.seek(f.ms) }
            Follow.Back -> if (sync.pendingContext != null) Unit else {
                sync.log("the page went on to ${web.uri} by itself while ${now.track.title} is to play again here: put back on ${w.uri}, not followed")
                sync.connect.playNow(w.uri, w.uri)
            }
        }
    }

    /** The page's latest state, judged again when the echo window that hid it is over. */
    fun recheckNow() {
        if (!sync.running || !host.localActive || host.routing) return
        if (sync.echo.quiet()) {
            sync.recheck.schedule(sync.echo.remainingMs() + SpotifyListenSync.RECHECK_SLACK_MS)
            return
        }
        page.state.value?.let(::onProviderState)
    }

    /** Suppresses a licence-induced page skip/pause/retry and backs off further mirror plays. */
    private fun handleLicenceFailure(w: Want, web: ListenSyncRules.Remote, s: PlayerState, f: Follow) {
        if (sync.pendingContext != null) {
            if (!s.isPaused && web.uri != w.uri && !sync.echo.quiet() && sync.licenceGuard.shouldPauseRunaway(web.uri)) {
                sync.command(SpotifyListenSync.ECHO_MS) { page.pause() }
            }
            return
        }
        if (!MirrorLicenceGuard.triggersBackoff(f)) {
            if (MirrorLicenceGuard.affectsLocal(f) && ignoredLicenceSkips++ % 10 == 0) {
                sync.log("ignored page state ($f) on ${web.uri} after a licence failure")
            }
            return
        }
        val backoff = sync.licenceGuard.recordFailure(clock())
        if (ignoredLicenceSkips++ % 10 == 0 || backoff.storm) {
            sync.log(MirrorLicenceGuard.describeFailure(f, web.uri, w.uri, backoff))
        }
        sync.failedUri = w.uri
        sync.landed = false
        sync.lastWeb = null
        sync.gapFrom = null
        sync.retries = SpotifyListenSync.MAX_RETRIES
        sync.resends = SpotifyListenSync.MAX_RESENDS
        sync.recheck.cancel()
        if (!s.isPaused && sync.licenceGuard.shouldPauseRunaway(web.uri)) {
            sync.command(SpotifyListenSync.ECHO_MS) { page.pause() }
        }
        sync.pendingContext = SpotifySyncRules.playContext(host.local()?.contextUri.orEmpty(), w.uri, sync.missedContexts)
        sync.newSong = false
        sync.sendPlay.schedule(backoff.delayMs)
    }

    /** Pauses the page and schedules a backed-off retry when the page refuses to play [w]. */
    private fun backOff(w: Want) {
        val delayMs = ListenSyncRules.backoffMs(sync.backoffStep++)
        sync.failedUri = w.uri
        sync.log("the page would not play ${w.uri}: the stream plays alone, tried again in ${delayMs / 1000} s or at the next play or seek")
        sync.landed = false
        sync.lastWeb = null
        sync.gapFrom = null
        sync.retries = SpotifyListenSync.MAX_RETRIES
        sync.resends = SpotifyListenSync.MAX_RESENDS
        sync.command(SpotifyListenSync.ECHO_MS) { page.pause() }
        sync.pendingContext = w.uri
        sync.newSong = false
        sync.sendPlay.schedule(delayMs)
    }

    /** The page is usable again after an ad or a reload: restore the local player's song there. */
    fun pageBack() {
        val afterAd = sync.heldForAd
        sync.heldForAd = false
        sync.adExpectedUntil = 0L
        val w = sync.want?.takeIf { sync.running } ?: return
        sync.log(if (afterAd) "the ad is over: ${w.uri} played there again, where the local player is" else "the page is back (reloaded): ${w.uri} played there again")
        sync.landed = false
        sync.retries = 0
        sync.resends = 0
        sync.lastWeb = null
        sync.gapFrom = null
        sync.recoverUntil = clock() + SpotifyListenSync.RECOVER_MS
        sync.pendingContext = SpotifySyncRules.playContext(host.local()?.contextUri.orEmpty(), w.uri, sync.missedContexts)
        sync.newSong = false
        sync.echo.sent(SpotifyListenSync.PLAY_ECHO_MS)
        val holdWait = sync.licenceGuard.holdRemainingMs(clock())
        when {
            w.paused -> {
                sync.sendPlay.cancel()
                sync.command(SpotifyListenSync.ECHO_MS) { page.pause() }
            }
            holdWait > 0 -> sync.sendPlay.schedule(holdWait)
            afterAd -> sync.sendPlay.runNow()
            else -> sync.sendPlay.schedule(SpotifyListenSync.START_COALESCE_MS)
        }
    }

    /** The page went to [web]'s song by a remote command: that is what it is asked to be on now. */
    private fun moved(web: ListenSyncRules.Remote, s: PlayerState) {
        sync.previousUri = sync.want?.uri
        sync.want = Want(web.uri, web.paused)
        sync.landed = true
        sync.retries = 0
        sync.resends = 0
        sync.lastWeb = s
        sync.gapFrom = null
        sync.failedUri = null
        sync.backoffStep = 0
        sync.echo.sent(SpotifyListenSync.PLAY_ECHO_MS)
    }
}
