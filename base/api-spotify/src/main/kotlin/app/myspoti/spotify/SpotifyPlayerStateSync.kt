package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.spotify.bridge.PageAuth
import app.myspoti.spotify.report.Refusal402
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Handles pushed bridge events, playback state synchronization (ad breaks, track changes,
 * skip-chain protection, playback holds), and Widevine licence observation for [SpotifyPlayer].
 */
internal class SpotifyPlayerStateSync(private val player: SpotifyPlayer) {
    private val bridge get() = player.bridge
    private val scope get() = player.scope
    private val clock get() = player.clock

    @Volatile var adSince = 0L
    /** When the page last reported the ad break (its end can be lost on the way). */
    @Volatile var adStateAt = 0L

    /** The song last paused by the hold: paused once, so a play the user asks for on it stands. */
    @Volatile private var heldPausedUri: Uri? = null
    /** The page was seen paused during the hold: its pause took, no other song is paused by it. */
    @Volatile private var heldPauseTook = false

    /** Audio licences Spotify refused (403) in a row. */
    private val licenceRefusals = LicenceRefusals(SpotifyPlayer.LICENCE_REFUSALS, SpotifyPlayer.LICENCE_REFUSALS_MS)
    /** Audio licence server errors (5xx) in a row during direct playback. */
    private val licenceServerErrors = LicenceRefusals(SpotifyPlayer.LICENCE_SERVER_ERRORS, SpotifyPlayer.LICENCE_SERVER_ERRORS_MS)

    /** Spotify refuses this account its audio licences: playback paused and repairs held until user plays. */
    @Volatile var licenceRefusedHold = false
    /** The song whose own licence was refused (a 403 before [SpotifyPlayer.PRELOAD_AFTER_MS]), and when. */
    @Volatile var licenceRefusedUri: Uri? = null
    @Volatile var licenceRefusedAt = 0L
    @Volatile var licenceServerErrorAt = 0L
    @Volatile var pageLicences = 0

    @Volatile private var appUserActedAt = Long.MIN_VALUE / 2
    private val skipChain = TrackChanges.Chain()
    private val commandsExplained = TrackChanges.Commands()

    /** Repairs wait: held by the host ([SpotifyPlayer.recoveryHeld]), or licences refused ([licenceRefusedHold]). */
    fun repairsHeld(): Boolean = player.recoveryHeld() || licenceRefusedHold

    fun startEventCollector() {
        scope.launch {
            bridge.events.collect { (type, payload) ->
                when (type) {
                    "state" -> onState(playerState(payload))
                    "queue" -> if (!player.playbackReset) player.commands.publishQueue(queue(payload))
                    "refused" -> player.flowControl.onRefused(
                        late = ((payload as? JsonObject)?.get("late") as? JsonPrimitive)?.booleanOrNull == true,
                        kind = ((payload as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull,
                    )
                    "drm" -> (payload as? JsonObject)?.let {
                        player._drmMissing.value = (it["ok"] as? JsonPrimitive)?.booleanOrNull == false
                    }
                    "licence" -> (payload as? JsonObject)?.let { onLicence(it) }
                }
            }
        }
    }

    fun noteUserAction() {
        appUserActedAt = clock()
        player.queueRevision.incrementAndGet()
        skipChain.reset()
    }

    /** The user plays (a pick, a skip, play): repairs may run again. */
    fun userPlays() {
        player.playbackReset = false
        player.resetPause?.cancel()
        player.resetPause = null
        player.watchWake.trySend(Unit)
        licenceServerErrors.reset()
        if (!licenceRefusedHold) return
        licenceRefusedHold = false
        heldPausedUri = null
        heldPauseTook = false
        bridge.logger?.invoke("played after the licences were refused: repairs back on")
    }

    /** Observes Widevine audio licence answers reported by the page. */
    fun onLicence(msg: JsonObject) {
        val url = (msg["url"] as? JsonPrimitive)?.contentOrNull ?: return
        val status = (msg["status"] as? JsonPrimitive)?.intOrNull ?: 0
        val now = clock()
        val s = player._state.value
        if (pageLicences++ < SpotifyPlayer.PAGE_LICENCES_LOGGED) {
            bridge.logger?.invoke(
                "page licence #$pageLicences: $status ${url.substringAfter("widevine-license", url).take(60)} on ${s?.item?.uri ?: "nothing"}, " +
                    if (player.pageReadyAt > 0) "${now - player.pageReadyAt} ms after ready" else "page not ready",
            )
        }
        if (status == 401) PageAuth.unauthorized("page licence", licence = true, now = clock())
        if (!LicenceRefusals.isAudio(url)) return
        if (status in 200..299) {
            licenceServerErrors.reset()
            return
        }
        if (player.audioControl.mirroring || player.remoteActive) return
        if (status == 403) {
            licenceRefusedAt = now
            licenceRefusedUri = s?.takeIf { it.positionAt(now) < SpotifyPlayer.PRELOAD_AFTER_MS }?.item?.uri
            if (licenceRefusals.record(now)) {
                refusedLicences("403 x${SpotifyPlayer.LICENCE_REFUSALS} in ${SpotifyPlayer.LICENCE_REFUSALS_MS / 1000} s")
            }
        } else if (LicenceRefusals.isServerErrorStatus(status)) {
            licenceServerErrorAt = now
            if (licenceServerErrors.record(now)) {
                refusedLicences(
                    "$status x${SpotifyPlayer.LICENCE_SERVER_ERRORS} in ${SpotifyPlayer.LICENCE_SERVER_ERRORS_MS / 1000} s",
                    serverError = true,
                )
            }
        }
    }

    /** Pauses once, tells the user and holds every repair until they play ([licenceRefusedHold]). */
    fun refusedLicences(why: String, serverError: Boolean = false) {
        if (licenceRefusedHold) return
        licenceRefusedHold = true
        skipChain.reset()
        heldPausedUri = player._state.value?.item?.uri
        heldPauseTook = false
        val lead = if (serverError) "Spotify audio licence server errors" else "Spotify refuses this account's audio licences"
        bridge.logger?.invoke("$lead ($why): paused, no reload nor replay until the next play")
        if (serverError) player._skipChained.tryEmit(Unit) else player._licencesRefused.tryEmit(Unit)
        scope.launch { runCatching { player.pause() } }
    }

    fun onState(s: PlayerState?) {
        if (player.playbackReset) return
        player.stateSeq++
        player.watchWake.trySend(Unit)
        player.audioControl.onStateCrossfade(s)
        if (s?.item?.kind == ItemKind.AD) {
            handleAdState(s)
            return
        }
        val adJustEnded = player._adPlaying.value
        player._adPlaying.value = false
        if (adJustEnded) handleAdEnded(s)

        player.flowControl.resetRefusalIfMatched(s)
        val repeatBefore = player.lastTrackState ?: player.lastSong?.takeIf {
            clock() - player.lastSongUntil in 0..SpotifyPlayer.UNLOAD_NULL_MS
        }
        if (s?.item != null) player.lastSong = s
        else if (player.lastTrackState?.item != null) player.lastSongUntil = clock()
        if (s?.item?.uri != player.lastTrackState?.item?.uri) player._stalled.value = false
        noteTrackChange(player.lastTrackState, s, adJustEnded)
        val shown = s?.let { player.flowControl.followRepeat(it, repeatBefore) }
        player.lastTrackState = shown
        player.setPageState(shown)
        if (s?.item != null && !s.isPaused && !player.pausedByUser) player.pickAfterPause = null
        enforcePlaybackHold(s)
        player.flowControl.reconcileIntentOnState(s)
    }

    private fun handleAdState(s: PlayerState) {
        if (!player._adPlaying.value) {
            adSince = clock()
            bridge.logger?.invoke("ad break started")
            Refusal402.adBreak()
            val p = player.lastPlay
            val came = p?.takeIf {
                adSince - it.third < SpotifyPlayer.PICK_AD_MS && it.second != null && player.lastTrackState?.item?.uri != it.second
            }?.let {
                SpotifyPlayerPick(it.first, it.second, it.third, player.lastOrder?.takeIf { o -> o.first == it.first }?.second, index = player.lastIndex)
            }
            player.pickBeforeAd = if (PageRecoveryRules.keepsPickBeforeAd(player.audioControl.mirroring)) came ?: player.pickBeforeAd else null
        }
        adStateAt = clock()
        player._adPlaying.value = true
        player.flowControl.intent = player.flowControl.intent?.copy(adSeen = true)
        player.setPageState(player.lastTrackState?.copy(isBuffering = true) ?: s.copy(item = null))
        player.flowControl.showIntent()
    }

    private fun handleAdEnded(s: PlayerState?) {
        bridge.logger?.invoke("ad break over after ${(clock() - adSince) / 1000} s: ${s?.item?.name ?: "nothing"}${if (s?.isPaused == true) " (paused)" else ""}")
        player.repeatRestoreUntil = clock() + SpotifyPlayer.REPEAT_RESTORE_MS

        val beforeAd = player.lastTrackState
        val songBeforeAd = beforeAd?.item
        if (player.flowControl.wantedRepeat == Repeat.TRACK && player.pickBeforeAd == null &&
            player.flowControl.liveIntent() == null && player.userMoveAt < adSince &&
            !player.pausedByUser && !player.remoteActive && !player.mirrored && !player.recovery.ownReload && bridge.ready.value &&
            beforeAd != null && songBeforeAd != null && songBeforeAd.kind == ItemKind.TRACK &&
            s != null && s.item?.kind == ItemKind.TRACK && s.item?.uri != songBeforeAd.uri
        ) {
            bridge.logger?.invoke("ad break over: repeat one, ${songBeforeAd.name} played again instead of ${s.item?.name}")
            scope.launch {
                runCatching { player.commands.playAgain(beforeAd, origin = "repeat one after an ad") }
                    .onFailure { bridge.logger?.invoke("repeat one after the ad refused: ${it.message}") }
            }
        }

        val pick = player.pickBeforeAd
        if (pick != null && !PageRecoveryRules.keepsPickBeforeAd(player.audioControl.mirroring)) {
            player.pickBeforeAd = null
            bridge.logger?.invoke("song picked before the ad: left to the mirror (the page only mirrors)")
        } else if (pick != null && player.pausedByUser) {
            player.pickBeforeAd = null
            val landed = if (pick.track != null) s?.item?.uri == pick.track else s?.contextUri == pick.context
            if (!landed) {
                player.pickAfterPause = pick
                bridge.logger?.invoke("song picked before the ad: paused by the user, played on their resume")
            }
        } else if (pick != null) {
            player.pickBeforeAd = null
            val landed = if (pick.track != null) s?.item?.uri == pick.track else s?.contextUri == pick.context
            if (!landed && clock() - pick.at < SpotifyPlayer.PICK_REPLAY_MS && player.flowControl.liveIntent() == null) {
                if (player.recovery.ownReload || !bridge.ready.value) {
                    player.pickAfterReload = pick
                    bridge.logger?.invoke("song picked before the ad: played once the page is back")
                } else {
                    bridge.logger?.invoke("song picked before the ad not played: asked again")
                    scope.launch {
                        runCatching {
                            player.commands.playAsked(
                                pick.context,
                                trackUri = pick.track,
                                index = pick.index,
                                positionMs = pick.positionMs,
                                order = pick.order,
                                origin = "pick asked again after the ad",
                            )
                        }
                    }
                }
            }
        }

        player.commands.applyPendingShuffleAfterAd(s)

        if (s?.item != null && s.isPaused && !player.pausedByUser && s.item?.kind != ItemKind.AD) {
            val playedAt = player.lastPlay?.third
            val uri = s.item?.uri
            scope.launch {
                delay(SpotifyPlayer.AD_END_SETTLE_MS)
                val now = player._state.value
                if (now != null && now.item?.uri == uri && now.isPaused && !player.pausedByUser && !player._adPlaying.value &&
                    player.flowControl.liveIntent() == null && player.lastPlay?.third == playedAt &&
                    !player.remoteActive && !player.mirrored && !licenceRefusedHold
                ) {
                    bridge.logger?.invoke("paused after the ad break, nobody paused: ${now.item?.name} resumed")
                    runCatching { player.commands.resumePage() }
                }
            }
        }
    }

    private fun enforcePlaybackHold(s: PlayerState?) {
        val held = player.playbackHeld() || (licenceRefusedHold && !player.audioControl.mirroring && !player.remoteActive)
        if (!held) {
            heldPausedUri = null
            heldPauseTook = false
        } else if (s?.item != null && s.isPaused) {
            heldPauseTook = true
        } else if (!heldPauseTook && s?.item != null && !s.isPaused && !s.isBuffering && s.item?.uri != heldPausedUri) {
            heldPausedUri = s.item?.uri
            bridge.logger?.invoke("playback held (${if (player.playbackHeld()) "Spotify limiting" else "audio licence errors"}): ${s.item?.name} paused")
            scope.launch { runCatching { player.pause() } }
        }
    }

    private fun noteTrackChange(old: PlayerState?, s: PlayerState?, adJustEnded: Boolean) {
        val from = old?.item ?: return
        val to = s?.item ?: return
        if (from.uri == to.uri || from.kind == ItemKind.AD || player.remoteActive) return
        val now = clock()
        val played = old.positionAt(now)
        val play = player.lastPlay
        val commandAt = maxOf(player.userMoveAt, play?.third ?: 0L)
        val target = play?.takeIf { it.third >= player.userMoveAt }?.second
        val used = commandsExplained.used(commandAt, to.uri, target)
        val measured = TrackChanges.cause(
            played,
            from.durationMs,
            now - commandAt,
            adJustEnded,
            player.audioControl.crossfadeArmed,
            commandUsed = used,
        )
        val cause = if (measured == TrackChanges.Cause.OWN && now - appUserActedAt in 0..TrackChanges.COMMAND_MS) {
            TrackChanges.Cause.COMMAND
        } else {
            measured
        }
        val list = if (old.contextUri == s.contextUri) "in ${s.contextUri}" else "${old.contextUri} -> ${s.contextUri}"
        bridge.logger?.invoke(
            "track change: ${from.name} -> ${to.name} (${cause.text}, left at ${TrackChanges.clock(played)} of ${TrackChanges.clock(from.durationMs)}, $list" +
                "${if (player.playbackHeld()) ", playback held" else ""}${if (player.mirrored) ", mirroring" else ""})",
        )
        if (player.playbackHeld() || licenceRefusedHold || player.mirrored) {
            skipChain.reset()
            return
        }
        if (skipChain.record(cause, played, now)) {
            bridge.logger?.invoke("skip chain: the page moved on by itself three times in a row after a few seconds each (now on ${to.name}): paused")
            player._skipChained.tryEmit(Unit)
            scope.launch { runCatching { player.pause() } }
        }
    }
}
