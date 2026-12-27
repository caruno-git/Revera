package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.AdSchedule
import app.myspoti.spotify.bridge.PageAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs

/**
 * Monitors media-element liveliness, frozen renderers, stuck ads, silent/end-of-track stalls,
 * and next-track preloading for [SpotifyPlayer].
 */
internal class SpotifyPlayerStallWatch(private val player: SpotifyPlayer) {
    private val bridge get() = player.bridge
    private val scope get() = player.scope
    private val clock get() = player.clock

    /** The page stopped answering while paused: checked before the next resume. */
    @Volatile var pageSuspect = false
    @Volatile private var adPreSkippedUri: String? = null
    @Volatile private var adReloadedAt = 0L

    /** "current|next" already preloaded. */
    private var preloadedFor: String? = null

    fun start() {
        scope.launch { watchStalls() }
    }

    private suspend fun preloadNextSong(s: PlayerState?, media: SpotifyPlayerMedia?) {
        if (!player.preloadNext || player.audioControl.mirroring || player.engineHolds() || !bridge.ready.value ||
            player.recovery.ownReload || player.remoteActive || s == null || s.isPaused || s.isBuffering ||
            player._adPlaying.value || media == null || media.active == false
        ) return
        val next = s.next?.takeIf { it.kind == ItemKind.TRACK || it.kind == ItemKind.EPISODE } ?: return
        if (s.positionAt(clock()) < SpotifyPlayer.PRELOAD_AFTER_MS) return
        val key = "${s.item?.uri}|${next.uri}"
        if (key == preloadedFor) return
        preloadedFor = key
        runCatching { bridge.call("player.preloadNext", timeoutMs = 5_000, quiet = true) }
    }

    private fun maybePreSkipDueAd(s: PlayerState?) {
        if (player.remoteActive || player.audioControl.mirroring || player._adPlaying.value || !AdBlock.active.value || s == null || s.isPaused) return
        val due = AdSchedule.due.value
        val songUri = s.item?.uri
        val dur = s.item?.durationMs ?: 0L
        val nextUri = due?.nextUri
        val remaining = dur - s.positionMs
        if (due != null && dur > 0L && songUri != null && due.songUri == songUri && !nextUri.isNullOrBlank() &&
            remaining in 1L..1_500L && adPreSkippedUri != songUri
        ) {
            adPreSkippedUri = songUri
            bridge.logger?.invoke("adblock: skipping due ad after $songUri -> $nextUri")
            val ctx = s.contextUri
            scope.launch {
                runCatching {
                    if (ctx != null) player.play(ctx, trackUri = nextUri) else player.play(nextUri)
                }.onFailure { bridge.logger?.invoke("adblock: pre-skip failed: ${it.message}") }
            }
        }
    }

    private suspend fun handleActiveAdTick(now: Long, remoteAdLogged: Boolean): Boolean {
        if (player.remoteActive) {
            if (!remoteAdLogged) bridge.logger?.invoke("ad on another device: nothing done from here")
            return true
        }
        val adSince = player.stateSync.adSince
        if (!player.audioControl.mirroring && AdBlock.active.value && now - adSince > 2_500L && adReloadedAt != adSince) {
            adReloadedAt = adSince
            bridge.logger?.invoke("adblock: local ad stuck for ${(now - adSince) / 1000}s, reloading to resume next track")
            player.recovery.reloadAndPlayOn(player.lastTrackState, next = true)
        } else if (now - player.stateSync.adStateAt > SpotifyPlayer.AD_STATE_RECHECK_MS) {
            val asked = runCatching { bridge.call("player.state", timeoutMs = SpotifyPlayer.MEDIA_TIMEOUT_MS, quiet = true) as? JsonObject }.getOrNull()
            val st = asked?.let { playerState(it) }
            if (st?.item != null) player.stateSync.onState(st)
            if (!player._adPlaying.value) {
                bridge.logger?.invoke("ad flag cleared: the page plays ${player._state.value?.item?.name}")
            } else if (now - player.stateSync.adStateAt > SpotifyPlayer.AD_FLAG_MAX_MS) {
                bridge.logger?.invoke("ad break not reported for ${SpotifyPlayer.AD_FLAG_MAX_MS / 1000}s: flag cleared")
                player.stateSync.adStateAt = 0L
                player._adPlaying.value = false
                runCatching { player.refresh() }
            }
        }
        return remoteAdLogged
    }

    /**
     * Every [WATCH_TICK_MS]: the page answers (else it is frozen and reloaded), the song it
     * says it plays is heard (its media element moves), the sound is on, an ad break's end is
     * not missed, and a song stuck between two others moves on.
     */
    private suspend fun watchStalls() {
        var key: String? = null
        var since = 0L
        var attempts = 0
        var remoteAdLogged = false
        var frozenReloadAt = 0L
        var frozenMisses = 0
        var tick = 0
        var lastMediaTime = -1.0
        var silentSince = 0L
        var stillSince = 0L
        var dueAt = 0L
        fun notStalled() {
            stillSince = 0L
            player._stalled.value = false
        }
        while (true) {
            if (player.playbackReset) {
                withTimeoutOrNull(WATCH_IDLE_TICK_MS) { player.watchWake.receive() }
                continue
            }
            val quiet = !player._adPlaying.value && player._state.value.let { it == null || it.isPaused }
            val elsewhere = !quiet && !player._adPlaying.value && ((player.remoteActive && pageDeviceJoined()) || player.engineHolds())
            val mirrorOnly = !quiet && !elsewhere && player.audioControl.mirroring && !player._adPlaying.value
            val tickMs = when {
                quiet -> WATCH_IDLE_TICK_MS
                elsewhere -> WATCH_ELSEWHERE_TICK_MS
                mirrorOnly -> WATCH_MIRROR_TICK_MS
                else -> WATCH_TICK_MS
            }
            val lookIn = if (dueAt > 0) (dueAt - clock()).coerceIn(DUE_TICK_MIN_MS, tickMs) else tickMs
            dueAt = 0L
            if (quiet || elsewhere) {
                player.watchWake.tryReceive()
                if (withTimeoutOrNull(lookIn) { player.watchWake.receive() } != null) delay(WAKE_SETTLE_MS)
            } else {
                delay(lookIn)
            }
            if (player.playbackReset) continue
            tick++
            if (!bridge.ready.value || player.recovery.ownReload || player.recoveryHeld()) {
                key = null; attempts = 0; silentSince = 0L; frozenMisses = 0; notStalled(); continue
            }
            val now = clock()
            val read = runCatching { player.readMediaElement() }
            if (read.isFailure && bridge.ready.value && !bridge.ping() && bridge.ready.value) {
                notStalled()
                if (quiet) {
                    if (++frozenMisses >= FROZEN_MISSES) pageSuspect = true
                    key = null; silentSince = 0L; continue
                }
                frozenMisses++
                if (frozenMisses < FROZEN_MISSES) {
                    key = null; silentSince = 0L; continue
                }
                if (now - frozenReloadAt > SpotifyPlayer.FROZEN_RELOAD_GAP_MS) {
                    frozenReloadAt = now
                    frozenMisses = 0
                    bridge.logger?.invoke("page not answering ($FROZEN_MISSES misses in a row): reloading the player")
                    val playing = player.lastTrackState?.takeIf { !player.pausedByUser && !it.isPaused && !player.remoteActive && !player.engineHolds() }
                    player.recovery.reloadAndPlayOn(playing?.copy(positionMs = playing.positionAt(now), timestampMs = now), next = false, frozen = true)
                    key = null; attempts = 0; silentSince = 0L
                }
                continue
            }
            frozenMisses = 0
            pageSuspect = false
            val media = read.getOrNull()
            player.lastMedia = media
            player.lastMediaAt = now
            player._playsElsewhere.value = player.remoteActive
            if (media != null) player.flowControl.repeatOnRead()
            val s = player._state.value
            preloadNextSong(s, media)
            player.audioControl.tickCrossfade(s, media, now)
            maybePreSkipDueAd(s)
            player.audioControl.ensureQuietForUri(s?.item?.uri)
            if (tick % SpotifyPlayer.VOLUME_CHECK_TICKS == 0) player.audioControl.guardVolume(s, media)
            if (!player._adPlaying.value) remoteAdLogged = false
            if (player._adPlaying.value) {
                notStalled()
                remoteAdLogged = handleActiveAdTick(now, remoteAdLogged)
                key = null; silentSince = 0L
                continue
            }
            if ((player.remoteActive && pageDeviceJoined()) || player.engineHolds()) {
                if (key != null || attempts != 0) bridge.logger?.invoke("another device plays: nothing repaired from here")
                key = null; attempts = 0; silentSince = 0L; notStalled()
                continue
            }
            val fading = player.audioControl.isFading
            val heardHere = s != null && !s.isPaused && !s.isBuffering && media != null && media.active != false
            val playingHere = heardHere && !fading
            val moved = media != null && !media.paused && abs(media.time - lastMediaTime) > 0.25
            lastMediaTime = media?.time ?: -1.0
            silentSince = if (playingHere && !moved) (if (silentSince == 0L) now else silentSince) else 0L
            stillSince = if (heardHere && !moved) (if (stillSince == 0L) now else stillSince) else 0L
            val waiting = media != null && (media.paused || media.readyState in 0 until SpotifyPlayer.HAVE_FUTURE_DATA)
            player._stalled.value = stillSince != 0L && (waiting || now - stillSince >= WATCH_TICK_MS)
            val silentThreshold = if (media != null && SpotifyPlayer.isActivelyBuffering(media.readyState, media.networkState, media.paused, media.error, media.keyWaits)) {
                SpotifyPlayer.BUFFERING_STALL_MS
            } else {
                SpotifyPlayer.SILENT_MS
            }
            val silent = silentSince != 0L && now - silentSince >= silentThreshold
            val reason = s?.let { SpotifyPlayer.stallOf(it, now, player.pausedByUser) } ?: (if (silent) SpotifyPlayer.SILENT else null)
            if (player.stateSync.repairsHeld()) {
                key = null; attempts = 0; notStalled(); continue
            }
            if (playingHere && moved) player.recovery.authReloads = 0
            if (s == null || reason == null) {
                if (!SpotifyPlayer.silentKept(key, s?.item?.uri, heardHere && !moved)) {
                    key = null; attempts = 0
                }
                continue
            }
            val k = "${s.item?.uri}|$reason"
            val wait = when (reason) {
                "past the end" -> SpotifyPlayer.END_STUCK_MS
                SpotifyPlayer.SILENT -> 0L
                else -> SpotifyPlayer.STUCK_MS
            }
            if (k != key) {
                key = k; since = now; attempts = 0
                if (reason != SpotifyPlayer.SILENT) {
                    dueAt = now + wait
                    continue
                }
            }
            if (now - since < wait) {
                dueAt = since + wait
                continue
            }
            if (attempts >= 2 && (reason == "past the end" || reason == "paused at the end") &&
                (player.flowControl.wantedRepeat ?: s.repeat) != Repeat.TRACK
            ) continue
            since = now
            attempts++
            silentSince = 0L
            val refusedAgo = player.stateSync.licenceRefusedAt.takeIf { it > 0 }?.let { "; last licence 403 ${(now - it) / 1000} s ago" }.orEmpty() +
                player.stateSync.licenceServerErrorAt.takeIf { it > 0 }?.let { "; last licence 5xx ${(now - it) / 1000} s ago" }.orEmpty()
            bridge.logger?.invoke("player stalled ($reason) on ${s.item?.name}, attempt $attempts; media element: ${media?.describe() ?: "none"}$refusedAgo")
            if (player.stateSync.licenceRefusedUri != null && s.item?.uri == player.stateSync.licenceRefusedUri && !player.audioControl.mirroring) {
                key = null; attempts = 0
                player.stateSync.refusedLicences("refused for ${s.item?.name}, which then stalled")
                continue
            }
            val onward = reason == "past the end" || reason == "paused at the end"
            val recoveryMove = player.userMoveAt
            if (attempts == 1 && !bridge.ping()) attempts = 2
            if (player.stateSync.repairsHeld() || player.pausedByUser || player.userMoveAt != recoveryMove ||
                !SpotifyPlayer.sameQueueAnchor(player.lastWithSong()?.item, s.item)
            ) {
                key = null; attempts = 0; notStalled(); continue
            }
            if (attempts == 1 && SpotifyPlayer.staleTokenStall(now - PageAuth.licenceUnauthorizedAt, media?.keyWaits ?: 0)) {
                bridge.logger?.invoke("a licence was answered 401: the page's token is stale, reloading")
                attempts = 2
            }
            if (onward && (player.flowControl.wantedRepeat ?: s.repeat) != Repeat.TRACK) {
                if (attempts == 1) {
                    runCatching {
                        if (!player.stateSync.repairsHeld() && !player.pausedByUser && player.userMoveAt == recoveryMove &&
                            SpotifyPlayer.sameQueueAnchor(player.lastWithSong()?.item, s.item) && !player.engineHolds() && !player.remoteActive
                        ) {
                            bridge.logger?.invoke("stall recovery: advancing existing queue, no context restart")
                            bridge.call("player.next", timeoutMs = SpotifyPlayer.PLAY_TIMEOUT_MS)
                        }
                    }.onFailure { if (it is CancellationException) throw it }
                } else {
                    bridge.logger?.invoke("stall recovery: next not confirmed; holding queue rather than restarting context")
                    key = k; attempts = 2; since = now
                }
                continue
            }
            if (attempts == 1) {
                runCatching { if (onward) player.commands.playOn(s) else player.seek(s.positionAt(now)) }
                    .onFailure { if (it is CancellationException) throw it }
            } else {
                attempts = 0
                player.recovery.reloadAndPlayOn(if (onward) s else s.copy(positionMs = s.positionAt(now), timestampMs = now), next = onward)
            }
        }
    }

    private companion object {
        const val FROZEN_MISSES = 2
        const val WATCH_TICK_MS = 2_000L
        const val WATCH_IDLE_TICK_MS = 60_000L
        const val WATCH_ELSEWHERE_TICK_MS = 30_000L
        const val WATCH_MIRROR_TICK_MS = 10_000L
        const val WAKE_SETTLE_MS = 400L
        const val DUE_TICK_MIN_MS = 500L
    }
}
