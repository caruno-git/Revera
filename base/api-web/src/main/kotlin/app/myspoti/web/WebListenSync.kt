/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.web

import app.myspoti.api.PlayerState
import app.myspoti.api.sync.ListenSync
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.ListenSyncRules
import app.myspoti.api.sync.ListenSyncRules.Follow
import app.myspoti.api.sync.ListenSyncRules.Lead
import app.myspoti.api.sync.ListenSyncRules.Want
import app.myspoti.api.sync.ListenSyncStatus
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.QueueTake
import app.myspoti.api.sync.SyncTrack
import app.myspoti.api.sync.TrackIdResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The listen sync of a provider whose web player has no documented remote control (YouTube Music):
 * while the local player plays a song an extension streams live, the provider's own player in the
 * hidden page ([page]) plays the same track, unheard, at the same place, so the play is a real one in
 * the user's history. The page follows the local player (play, pause, seek, skip, repeat), is put back
 * in step when the two drift apart, and a song it would not take is tried again later. Nothing else
 * commands the page, so what it does by itself is never followed by the local player: a pause of its
 * own is resumed (twice at most, then the song is left alone: the page is not fought), another song it
 * went to is replaced by the asked one, a jump is put back. While the page plays an ad, the sync waits
 * (its commands are held) and puts the page back in step after it; it never skips or blocks one.
 * Only the page's own playback counts the listen: the sync sends no report of its own. Downloads and
 * files of the phone are never synced.
 *
 * The decisions are [ListenSyncRules]'s, as for Spotify; songs are the provider's ids ([isTrackId]
 * checks their form), given by [resolver]. Runs on [scope] (the main thread in the app). [clock] is
 * monotonic (ms), [wallClock] the one the page's states are dated with.
 */
class WebListenSync(
    override val provider: String,
    private val page: SyncPagePlayer,
    private val host: ListenSyncHost,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val isTrackId: (String) -> Boolean,
    private val resolver: TrackIdResolver = TrackIdResolver.KnownIds,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val timing: Timing = Timing(),
) : ListenSync {
    /**
     * The sync's waits. [playEchoMs]: a play is answered within that (a page load for a provider
     * that loads a page per song); [echoMs]: a pause, resume or seek.
     */
    data class Timing(
        val playEchoMs: Long = 15_000,
        val echoMs: Long = 2_500,
        val startCoalesceMs: Long = 300,
        val stallMs: Long = 1_000,
        val driftCheckMs: Long = 20_000,
        val recheckSlackMs: Long = 100,
        val recoverMs: Long = 10_000,
        val maxRetries: Int = 1,
        val maxSelfResumes: Int = 2,
        /** The page's playback standing still that long while it should play: the page is reloaded (0: never). */
        val pageStallMs: Long = 25_000,
        /** Never two reloads for a stall closer than that. */
        val pageReloadGapMs: Long = 60_000,
        /** How often the page's playback is looked at while the sync runs. */
        val watchMs: Long = 5_000,
    )

    private val state = WebSyncState()
    private val commander = WebSyncCommander(page, scope, clock, ::log)
    private val monitors = WebSyncMonitors(scope, clock, timing)
    private var attached = false

    @Volatile override var running = false
        private set

    private val recheck = Later(scope) { recheckNow() }
    private val sendPlay = Later(scope) { sendPlayNow() }
    private val stallCheck = Later(scope) {
        val now = host.local()
        if (!running || now?.buffering != true || !now.playing) return@Later
        log("the local player is buffering: the page waits for it")
        state.stalled = true
        poke()
    }

    override fun attach() {
        if (attached) return
        attached = true
        scope.launch {
            page.state.collect { s ->
                s?.let { monitors.recordPageState(it, state.want?.uri) }
                onPage(s)
            }
        }
        // The page usable again (an ad over, a reload not of the sync's own): put back in step.
        scope.launch {
            combine(page.ready, page.adPlaying) { ready, ad -> ready && !ad }.distinctUntilChanged()
                .collect { usable -> if (usable && !commander.commanding) pageBack() }
        }
    }

    private fun idOf(t: SyncTrack): String? = resolver.idFor(t, provider)?.takeIf(isTrackId)

    override fun onLocal(now: LocalNow) {
        val id = idOf(now.track)
        val uri = id.orEmpty()
        val moved = state.updateLocal(uri, now.playing, now.positionMs, clock())
        if (now.rate != 1f) {
            if (running) stop("the song plays at ${now.rate}×, the page plays at 1× only")
            return
        }
        if (!ListenSyncRules.eligible(now.live, id, host.enabled, host.dataSaver)) {
            if (running) stop(if (now.live) "not synced: ${now.track.title}" else "a download or a file of the phone plays")
            return
        }
        if (running) trackStall(now.playing, now.buffering)
        // The user's own play or seek tries a song again: one backing off, or one left alone.
        if (running && moved && now.playing) {
            if (state.failedUri == uri && state.pendingStart) {
                log("tried again on the page at a play or seek: $uri")
                sendPlay.runNow()
            } else if (state.gaveUp == uri) {
                log("tried again on the page at a play or seek: $uri")
                state.gaveUp = null
                state.selfResumes = 0
                state.note = null
                start(uri, now.positionMs)
                return
            }
        }
        val w = state.want
        val local = ListenSyncRules.Local(uri, now.playing, now.positionMs, now.durationMs)
        val webPos = state.webPositionAt(w, wallClock())
        when (val lead = ListenSyncRules.onLocal(local, w, state.stalled, commander.isQuiet(), webPos, state.previousUri)) {
            Lead.Nothing -> {}
            is Lead.Start -> start(lead.uri, lead.positionMs)
            Lead.Pause -> {
                state.want = w?.copy(paused = true)
                if (!state.pendingStart && state.gaveUp != w?.uri) commander.send(timing.echoMs) { page.pause() }
            }
            is Lead.Resume -> {
                state.want = w?.copy(paused = false)
                if (state.gaveUp != w?.uri) {
                    if (state.pendingStart) sendPlay.runNow()
                    else commander.send(timing.echoMs) { lead.alignMs?.let { page.seek(it) }; page.resume() }
                }
            }
            is Lead.Align -> if (!state.pendingStart && state.gaveUp != w?.uri) {
                log("${lead.ms - (webPos ?: lead.ms)} ms out of step: the page is put back")
                commander.send(timing.echoMs) { page.seek(lead.ms) }
            }
        }
    }

    /** The local song plays again from 0:00 (repeat): played anew on the page, a new play. */
    override fun onLocalRepeat() {
        if (!running) return
        val uri = state.localUri ?: return
        if (state.want?.uri != uri) return
        start(uri, 0L)
    }

    /** No other app commands this page: the app's states of another provider's page are not this sync's. */
    override fun onProviderState(s: PlayerState) {}

    override fun onProviderPlayback(s: PlayerState, moved: Boolean, intended: Boolean) {}

    /** A state of the page: the sync's own echo, the page's own doing (put right), or the drift. */
    private fun onPage(s: PageState?) {
        if (!running || s == null) return
        val w = state.want ?: return
        val nowMs = wallClock()
        if (s.buffering || s.ad || page.adPlaying.value) {
            if (state.gapFrom == null) state.gapFrom = state.lastWeb?.takeIf { it.trackId == w.uri }?.positionAt(nowMs)
            return
        }
        val id = s.trackId ?: return
        val web = ListenSyncRules.Remote(id, s.paused, s.positionAt(nowMs))
        val before = state.lastWeb?.takeIf { it.trackId == w.uri }
        val predicted = before?.takeIf { id == w.uri }?.positionAt(nowMs)
        val wantAt = if (id == w.uri) web.positionMs else before?.positionAt(nowMs)
        val wantLength = if (id == w.uri) s.durationMs else before?.durationMs ?: 0L
        val gap = state.gapFrom
        state.gapFrom = null
        if (id == w.uri) state.lastWeb = s
        if (id == w.uri && !s.paused && state.markLanded(w.uri)) log("the page plays ${w.uri} again")
        val now = host.local() ?: return
        val local = ListenSyncRules.Local(idOf(now.track).orEmpty(), now.playing, now.positionMs, now.knownLengthMs ?: 0L)
        val quiet = commander.isQuiet()
        if (quiet) recheck.schedule(commander.echoRemainingMs() + timing.recheckSlackMs)
        val sure = state.landed && clock() >= state.recoverUntil
        val follow = ListenSyncRules.onRemote(
            web, w, local, quiet, sure, predicted, state.previousUri, gap, wantAt, wantLength,
            state.recentUris(clock()), now.repeatsCurrent,
        )
        if (state.gaveUp == w.uri) return
        applyFollow(follow, web, w, local)
    }

    private fun applyFollow(follow: Follow, web: ListenSyncRules.Remote, w: Want, local: ListenSyncRules.Local) {
        when (follow) {
            Follow.Nothing -> {}
            Follow.Retry -> if (!state.pendingStart) {
                if (state.retries++ < timing.maxRetries) { log("the page did not take ${w.uri}: played again"); playNow(w.uri) } else backOff(w)
            }
            Follow.Resend -> if (!state.pendingStart) {
                if (state.resends++ < timing.maxRetries + 1) { log("the page is still on ${web.uri}: ${w.uri} sent again"); playNow(w.uri) } else backOff(w)
            }
            // Nobody else commands the page: a pause is its own (a prompt, a hidden page held). Resumed, not fought.
            Follow.Pause -> if (state.selfResumes++ < timing.maxSelfResumes) {
                log("the page paused by itself: resumed")
                commander.send(timing.echoMs) { page.resume() }
            } else giveUp(w, "the page keeps pausing by itself: ${w.uri} plays here alone")
            Follow.Resume -> { log("the page plays while the local player is paused: paused"); commander.send(timing.echoMs) { page.pause() } }
            is Follow.Seek -> { log("the page moved by itself to ${follow.ms} ms: put back"); commander.send(timing.echoMs) { page.seek(local.positionMs) } }
            // Another song on the page (its own autoplay or suggestion): never followed, the asked one is played again.
            Follow.Next, Follow.Previous, is Follow.Play -> if (!state.pendingStart) {
                if (state.retries++ < timing.maxRetries + 1) { log("the page went to ${web.uri} by itself: put back on ${w.uri}"); playNow(w.uri) } else backOff(w)
            }
            is Follow.Align -> commander.send(timing.echoMs) { page.seek(follow.ms) }
            Follow.Back -> if (!state.pendingStart) { log("the page went on by itself while the song is to play again here: put back on ${w.uri}"); playNow(w.uri) }
        }
    }

    private fun recheckNow() {
        if (!running || !host.localActive || host.routing) return
        if (commander.isQuiet()) { recheck.schedule(commander.echoRemainingMs() + timing.recheckSlackMs); return }
        onPage(page.state.value)
    }

    /** A song the page would not take: tried again after [ListenSyncRules.backoffMs] or at the next play or seek here. */
    private fun backOff(w: Want) {
        val delayMs = state.markBackOff(w.uri, timing.maxRetries)
        log("the page would not play ${w.uri}: the stream plays alone, tried again in ${delayMs / 1000} s or at the next play or seek")
        commander.send(timing.echoMs) { page.pause() }
        sendPlay.schedule(delayMs)
    }

    /** The page will not keep [w]'s song playing by itself: it is paused and left alone (the local song plays on). */
    private fun giveUp(w: Want, why: String) {
        state.markGiveUp(w.uri, why)
        log(why)
        sendPlay.cancel()
        commander.send(timing.echoMs) { page.pause() }
    }

    /** The page is usable again (an ad over, a reload): it is put back on the local song, where it is. */
    private fun pageBack() {
        val w = state.want?.takeIf { running } ?: return
        if (state.gaveUp == w.uri || state.pendingStart) return
        state.recoverUntil = clock() + timing.recoverMs
        if (page.state.value?.trackId == w.uri) {
            log("the page is back (ad over or reloaded): put back in step")
            commander.send(timing.echoMs) {
                page.seek(host.local()?.positionMs ?: 0L)
                if (w.paused) page.pause() else page.resume()
            }
        } else {
            log("the page is back (ad over or reloaded): ${w.uri} played there again")
            state.preparePageBackReplay()
            commander.markEcho(timing.playEchoMs)
            sendPlay.schedule(timing.startCoalesceMs)
        }
    }

    private fun start(uri: String, at: Long) {
        if (!running) {
            running = true
            host.syncRunning(true)
            monitors.start(
                isAudible = { host.local()?.audible == true },
                onDriftCheck = ::poke,
                shouldExpectPlayback = ::expectsPlaybackAt,
                onStallReload = {
                    log("the page's playback stands still: loaded again, ${state.want?.uri} put back once it is ready")
                    state.clearForStallReload()
                    commander.reloadPage()
                },
            )
            log("on")
        }
        state.beginTrack(uri)
        log("$uri plays unheard on $provider from $at ms")
        commander.markEcho(timing.playEchoMs)
        sendPlay.schedule(timing.startCoalesceMs)
    }

    private fun expectsPlaybackAt(now: Long): Boolean {
        val w = state.want ?: return false
        return running && !w.paused && state.landed && commander.isUsable() && !state.pendingStart && !state.stalled &&
            state.gaveUp != w.uri && state.failedUri != w.uri && now >= state.recoverUntil && host.local()?.audible == true
    }

    private fun sendPlayNow() {
        val w = state.want?.takeIf { running } ?: return
        if (!state.pendingStart || w.paused) return
        state.pendingStart = false
        playNow(w.uri)
    }

    /** Plays [uri] on the page from the local position (read when the page can seek). */
    private fun playNow(uri: String) {
        state.recordPlay(uri, clock())
        recheck.schedule(timing.playEchoMs + timing.recheckSlackMs)
        commander.send(timing.playEchoMs) { live ->
            if (!live()) return@send
            page.play(uri) { host.local()?.positionMs ?: 0L }
        }
    }

    override fun stop(reason: String, pauseRemote: Boolean): Boolean {
        if (!running) return false
        running = false
        state.clearForStop()
        recheck.cancel()
        sendPlay.cancel()
        stallCheck.cancel()
        monitors.stop()
        host.syncRunning(false)
        log("off: $reason")
        // The page never plays by itself: what it played for the sync is paused (nobody would hear it).
        commander.stopAndRelease()
        return true
    }

    override suspend fun awaitEnded() { commander.awaitEnded() }

    override val waitsBack: Boolean get() = false

    override fun leaving(device: String) { stop("playback moved to $device") }

    override fun refresh() {
        if (!host.enabled) {
            stop("the setting was turned off or the account signed out")
            state.failedUri = null
            state.gaveUp = null
        } else scope.launch { poke() }
    }

    private fun poke() {
        if (!host.localActive || host.routing) return
        host.local()?.let(::onLocal)
    }

    private fun trackStall(playing: Boolean, buffering: Boolean) {
        if (playing && buffering) {
            if (!state.stalled && !stallCheck.pending) stallCheck.schedule(timing.stallMs)
        } else {
            stallCheck.cancel()
            state.stalled = false
        }
    }

    override fun status() = ListenSyncStatus(
        provider, host.enabled, running, state.want?.uri?.let { "$provider:track:$it" }, state.want?.paused,
        state.landed, state.webPositionAt(state.want, wallClock()),
        handedAway = false, failedUri = (state.failedUri ?: state.gaveUp)?.let { "$provider:track:$it" },
        remoteControl = false, note = state.note ?: if (running && !page.ready.value) "the page is loading or signed out" else null,
    )

    /** The provider's queue is not read or written: no documented way. */
    override fun localQueueChanged(queued: List<SyncTrack>) {}
    override fun adoptRemoteQueue(localNext: List<SyncTrack>): List<QueueTake> = emptyList()
    override fun remoteQueueTaken(taken: List<SyncTrack>) {}

    private fun log(line: String) = host.log("$provider sync: $line")

    companion object {
        const val RECENT_MS = 15_000L
        const val MAX_RECENT = 4
    }
}
