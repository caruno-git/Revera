package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.spotify.bridge.AdSchedule
import app.myspoti.spotify.bridge.PageAuth
import app.myspoti.spotify.bridge.PageDevice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Orchestrates page reloads, auth-stale recovery, lost Connect device recovery, and session/queue
 * restoration when the Web Player page restarts for [SpotifyPlayer].
 */
internal class SpotifyPlayerRecovery(private val player: SpotifyPlayer) {
    private val bridge get() = player.bridge
    private val scope get() = player.scope
    private val clock get() = player.clock

    /** Set while [reloadAndPlayOn] or [reloadPage] runs: that reload says itself what plays next. */
    @Volatile var ownReload = false
    /** Between our reload's start and its new page's "ready": a pick then is held. */
    @Volatile var reloadUnderWay = false
    /** What was playing when the page went away; null when nothing was. */
    @Volatile var playingAtLoss: PlayerState? = null

    /** Reloads for a stale token in a row, and when the last one began. */
    @Volatile var authReloads = 0
    @Volatile private var authReloadAt = 0L
    /** The token went stale while nothing played here: the next resume loads the page again first. */
    @Volatile var authStalePending = false

    private var deviceReloadAt: Long? = null

    /** Pages loaded again in a row because their device never joined. */
    @Volatile private var unjoinedReloads = 0

    fun startWatchers() {
        scope.launch { PageAuth.stale.collect { onAuthStale(it) } }
        scope.launch { PageDevice.lost.collect { onDeviceLost(it) } }
        scope.launch { bridge.ready.collect { onBridgeReadyChanged(it) } }
    }

    private suspend fun onBridgeReadyChanged(ready: Boolean) {
        if (!ready) {
            AdSchedule.clear()
            val now = clock()
            val last = player.lastTrackState ?: player.lastSong?.takeIf { now - player.lastSongUntil < SpotifyPlayer.UNLOAD_NULL_MS }
            if (playingAtLoss == null && !player.remoteActive && !player.engineHolds()) {
                playingAtLoss = last?.takeIf { s -> !s.isPaused && !player.pausedByUser && s.item != null }
                    ?.let { s -> s.copy(positionMs = s.positionAt(now), timestampMs = now) }
            }
            return
        }
        player.pageReadyAt = clock()
        player.stateSync.pageLicences = 0
        authStalePending = false
        player.stateSync.licenceRefusedUri = null
        val lost = playingAtLoss
        playingAtLoss = null
        val own = ownReload
        val mirrored = player.audioControl.mirroring
        player.audioControl.onPageReadyRestoreQuiet()
        when (PageRecoveryRules.pageBack(own, mirrored, player.pickAfterReload != null, lost != null, player.flowControl.liveIntent() != null)) {
            PageRecoveryRules.PageBack.MIRROR -> {
                player.pickAfterReload = null
                if (lost != null) {
                    bridge.logger?.invoke("page back: it mirrors a song played here, ${lost.item?.name} not resumed (the mirror plays its song again)")
                }
            }
            PageRecoveryRules.PageBack.PICK -> {
                val seq = player.stateSeq
                scope.launch {
                    player.awaitPageSettled(seq)
                    playPickAfterReload()
                }
            }
            PageRecoveryRules.PageBack.RESUME -> scope.launch {
                runCatching {
                    player.awaitDeviceJoined()
                    resumeAfterReload(lost ?: return@runCatching)
                }
            }
            PageRecoveryRules.PageBack.INTENT -> {
                val seq = player.stateSeq
                scope.launch {
                    runCatching {
                        player.awaitPageSettled(seq)
                        player.flowControl.playIntent()
                    }
                }
            }
            PageRecoveryRules.PageBack.NOTHING -> {}
        }
        player.repeatRestoreUntil = clock() + SpotifyPlayer.REPEAT_RESTORE_MS
        player.audioControl.onPageReadyRestoreOptions()
    }

    private suspend fun onAuthStale(why: String) {
        if (ownReload || reloadUnderWay || player.reloadHost == null) return
        val now = clock()
        if (authReloads > 0 && now - authReloadAt < SpotifyPlayer.authReloadGap(authReloads)) {
            bridge.logger?.invoke("page token stale ($why): reloaded ${(now - authReloadAt) / 1000} s ago, the next reload waits")
            return
        }
        val playing = player.lastTrackState?.takeIf { !player.pausedByUser && !it.isPaused && it.item != null }
        if (playing == null || (player.remoteActive && pageDeviceJoined()) || player.audioControl.mirroring || player._adPlaying.value) {
            if (!authStalePending) bridge.logger?.invoke("page token stale ($why): the page is loaded again at the next play here")
            authStalePending = true
            return
        }
        authReloads++
        authReloadAt = now
        bridge.logger?.invoke("page token stale ($why): reloading the player (reload $authReloads)")
        reloadAndPlayOn(playing.copy(positionMs = playing.positionAt(now), timestampMs = now), next = false)
    }

    /** A responsive page with a dead Connect device needs a new registration, not more commands. */
    private suspend fun onDeviceLost(at: Long) {
        val movedAt = player.userMoveAt
        delay(1_200)
        if (PageDevice.joined.value || PageDevice.commandLostAt < at || ownReload || reloadUnderWay ||
            !bridge.ready.value || player.outside() != null || player.remoteControl || player.audioControl.mirroring ||
            player.pausedByUser || player.stateSync.repairsHeld() || player.userMoveAt != movedAt || player.reloadHost == null
        ) return
        val now = clock()
        if (deviceReloadAt?.let { now - it < 60_000 } == true) return
        val state = player.lastTrackState ?: return
        val pick = player.lastPlay?.takeIf {
            now - it.third in 0..30_000 && it.third >= movedAt && (it.second != state.item?.uri || state.isPaused)
        }
        val resuming = player.pageResumeAt?.let { now - it in 0..30_000 } == true
        if (state.isPaused && pick == null && player.flowControl.liveIntent() == null && !resuming) return
        deviceReloadAt = now
        if (pick != null) {
            player.pickAfterReload = SpotifyPlayerPick(
                pick.first,
                pick.second,
                pick.third,
                player.lastOrder?.takeIf { it.first == pick.first }?.second,
                index = player.lastIndex,
            )
        }
        bridge.logger?.invoke("page command answered DEVICE_NOT_FOUND: rebuilding registration before restoring playback")
        reloadAndPlayOn(state.copy(isPaused = false, positionMs = state.positionAt(now), timestampMs = now), next = false)
    }

    /**
     * Reloads the page, waits for it, then plays from [s]: the song after it ([next], a song
     * stuck at its end or an ad) or [s] itself where it was (a frozen page).
     */
    suspend fun reloadAndPlayOn(s: PlayerState?, next: Boolean = true, frozen: Boolean = false) {
        val reload = (if (frozen) player.recoverFrozenHost ?: player.reloadHost else player.reloadHost) ?: return
        if (player.stateSync.repairsHeld()) {
            bridge.logger?.invoke("reload held: a sign-in page is open or Spotify is limiting or refusing playback")
            return
        }
        val startedAt = clock()
        val nextUp = s?.takeIf { RepeatRules.isStation(it.contextUri) && !it.shuffle && player.lastOrder?.first != it.contextUri }
            ?.let { player._queue.value?.nextUp }
        val queued = player._queue.value?.queued.orEmpty().filter { it.kind == ItemKind.TRACK || it.kind == ItemKind.EPISODE }
        val onward = if (next) s?.let { SpotifyPlayer.onwardItem(it, nextUp ?: player._queue.value?.nextUp.orEmpty()) } else null
        val queuedOnward = PageRecoveryRules.playsQueuedOnward(
            queued.map { it.uri },
            onward?.uri,
            repeatTrack = player.flowControl.wantedRepeat == Repeat.TRACK && s?.item?.let { it.kind != ItemKind.AD } == true,
            pickHeld = player.pickBeforeAd?.takeIf { clock() - it.at < SpotifyPlayer.PICK_REPLAY_MS } != null,
        )
        var playedFromQueue = false
        ownReload = true
        try {
            runCatching {
                if (!reloadAndWait(reload) || player.stateSync.repairsHeld()) return@runCatching
                val seq = player.stateSeq
                if (!PageRecoveryRules.playsAfterOwnReload(player.audioControl.mirroring)) {
                    player.pickAfterReload = null
                    bridge.logger?.invoke("page back after a reload: it mirrors a song played here, the mirror plays it again")
                    return@runCatching
                }
                if (playPickAfterReload()) return@runCatching
                if (s == null) return@runCatching
                if (next) player.awaitPageSettled(seq)
                if (player.stateSync.repairsHeld() || player.pausedByUser) return@runCatching
                if (player.userMoveAt > startedAt && player.flowControl.liveIntent() == null) {
                    bridge.logger?.invoke("page back after a reload: played or picked meanwhile, ${s.item?.name} not played on")
                    return@runCatching
                }
                if (next) playOnNewPage {
                    if (!queuedOnward || onward == null || !playQueuedOnNewPage(onward.uri, queued).also { playedFromQueue = it }) {
                        player.commands.playOn(s, nextUp)
                    }
                } else {
                    val sent = clock()
                    val movedAt = player.userMoveAt
                    val joined = player.awaitDeviceJoined()
                    resumeAfterReload(s, nextUp)
                    if (!joined) player.lastPlay?.takeIf { it.third >= sent }?.let { p ->
                        scope.launch { playWhenJoined(p, movedAt) }
                    }
                }
            }
            if (!player.stateSync.repairsHeld() && !playedFromQueue && queued.isNotEmpty() &&
                PageRecoveryRules.playsAfterOwnReload(player.audioControl.mirroring)
            ) {
                runCatching { requeue(queued) }
                    .onFailure { bridge.logger?.invoke("page back after a reload: the queue was not added again (${it.message})") }
            }
        } finally {
            ownReload = false
            playingAtLoss = null
        }
    }

    /** The pick held over our reload ([SpotifyPlayer.pickAfterReload]), played on the new page. */
    suspend fun playPickAfterReload(): Boolean {
        val pick = player.pickAfterReload ?: return false
        player.pickAfterReload = null
        if (player.pausedByUser) {
            player.pickAfterPause = pick
            return true
        }
        if (player.flowControl.liveIntent() != null) return false
        bridge.logger?.invoke("playing the song picked before the ad or the reload, on the new page: ${pick.track ?: pick.context}")
        playOnNewPage {
            runCatching {
                player.commands.playNow(
                    pick.context,
                    trackUri = pick.track,
                    index = pick.index,
                    positionMs = pick.positionMs,
                    order = pick.order,
                    refusable = true,
                    origin = "pick after reload",
                )
            }
        }
        return true
    }

    /**
     * Our play on a page just loaded: sent once its device has joined, and sent again once when
     * Spotify answered DEVICE_NOT_FOUND to it, unless something else was played or skipped meanwhile.
     */
    suspend fun playOnNewPage(play: suspend () -> Unit) {
        val joined = player.awaitDeviceJoined()
        val sent = clock()
        val movedAt = player.userMoveAt
        play()
        val p = player.lastPlay?.takeIf { it.third >= sent } ?: return
        if (!joined) scope.launch { playWhenJoined(p, movedAt) }
        else unjoinedReloads = 0
        scope.launch {
            withTimeoutOrNull(SpotifyPlayer.DEVICE_LOST_WAIT_MS) { while (PageDevice.commandLostAt < sent) delay(100) } ?: return@launch
            if (player.userMoveAt != movedAt || player.lastPlay?.third != p.third) return@launch
            bridge.logger?.invoke("play on the new page answered DEVICE_NOT_FOUND: sent again once the device has joined")
            player.awaitDeviceJoined()
            if (player.userMoveAt != movedAt || player.lastPlay?.third != p.third) return@launch
            runCatching {
                player.commands.playNow(
                    p.first,
                    trackUri = p.second,
                    index = player.lastIndex,
                    order = player.lastOrder?.takeIf { it.first == p.first }?.second,
                    refusable = player.lastPlayRefusable,
                    origin = "sent again after DEVICE_NOT_FOUND",
                )
            }
        }
    }

    private suspend fun playWhenJoined(p: Triple<Uri, Uri?, Long>, movedAt: Long) {
        fun ours() = player.userMoveAt == movedAt && player.lastPlay?.third == p.third && !player.pausedByUser
        fun heard() = player._state.value?.let { it.item != null && !it.isPaused } == true && player.lastMedia?.paused == false
        var joined = withTimeoutOrNull(SpotifyPlayer.UNJOINED_WAIT_MS) { PageDevice.joined.first { it } } != null
        if (!ours() || heard()) return
        if (!joined && unjoinedReloads < SpotifyPlayer.UNJOINED_RELOADS) {
            unjoinedReloads++
            bridge.logger?.invoke("page device still not joined ${SpotifyPlayer.UNJOINED_WAIT_MS / 1000} s after our play: loading the page again (attempt $unjoinedReloads)")
            if (!reloadPage() || !ours()) return
            playOnNewPage { replay(p, "sent again on a page loaded again") }
            return
        }
        if (!joined) {
            bridge.logger?.invoke("page device never joined after $unjoinedReloads loads: the play is sent again if it joins")
            joined = withTimeoutOrNull(SpotifyPlayer.UNJOINED_REPLAY_MS) { PageDevice.joined.first { it } } != null
            if (!joined || !ours() || heard()) return
        }
        unjoinedReloads = 0
        bridge.logger?.invoke("page device joined after our play: sent again")
        replay(p, "sent again once the device joined")
    }

    private suspend fun replay(p: Triple<Uri, Uri?, Long>, origin: String) {
        runCatching {
            player.commands.playNow(
                p.first,
                trackUri = p.second,
                index = player.lastIndex,
                order = player.lastOrder?.takeIf { it.first == p.first }?.second,
                refusable = player.lastPlayRefusable,
                origin = origin,
            )
        }
    }

    suspend fun reloadPage(): Boolean {
        val reload = player.reloadHost ?: return false
        if (player.stateSync.repairsHeld()) {
            bridge.logger?.invoke("reload held: a sign-in page is open or Spotify is limiting or refusing playback")
            return false
        }
        ownReload = true
        try {
            val back = reloadAndWait(reload)
            if (back && PageRecoveryRules.playsAfterOwnReload(player.audioControl.mirroring)) playPickAfterReload()
            return back
        } finally {
            ownReload = false
            playingAtLoss = null
        }
    }

    private suspend fun reloadAndWait(reload: suspend () -> Unit): Boolean {
        val gone = bridge.pagesGone
        PageDevice.pageGone()
        reloadUnderWay = true
        try {
            reload()
            return withTimeoutOrNull(45_000) {
                delay(1_500)
                bridge.ready.first { it && bridge.pagesGone != gone }
            } != null
        } finally {
            reloadUnderWay = false
        }
    }

    private suspend fun requeue(queued: List<NowPlaying>) {
        delay(SpotifyPlayer.REQUEUE_WAIT_MS)
        val playing = player._state.value?.item?.uri
        val has = player._queue.value?.queued.orEmpty().map { it.uri }
        val missing = PageRecoveryRules.requeued(queued.map { it.uri }, playing, has)
        if (missing.isEmpty()) return
        bridge.logger?.invoke("page back after a reload: ${missing.size} queued songs added to the queue again")
        player.playNext(missing)
    }

    private suspend fun playQueuedOnNewPage(targetUri: Uri, queued: List<NowPlaying>): Boolean {
        requeue(queued)
        if (player.flowControl.liveIntent() != null) return false
        val q = player.readQueue() ?: player._queue.value ?: return false
        player.commands.publishQueue(q)
        val item = (q.queued + q.nextUp).firstOrNull { it.uri == targetUri } ?: return false
        bridge.logger?.invoke("page back after a reload: ${item.name} played from the restored queue")
        return runCatching { player.sendCommand("queue.skipTo", queueItemRef(item), timeoutMs = SpotifyPlayer.PLAY_TIMEOUT_MS) }.isSuccess
    }

    private suspend fun resumeAfterReload(lost: PlayerState, nextUp: List<NowPlaying>? = null) {
        if (player.engineHolds() || player.remoteActive) {
            bridge.logger?.invoke("page back after a reload: playback is held by another player, the old page song is not resumed")
            return
        }
        if (player.stateSync.licenceRefusedHold) {
            bridge.logger?.invoke("page back after a reload: nothing resumed, Spotify refuses this account's licences")
            return
        }
        if (player.flowControl.liveIntent() != null) {
            val seq = player.stateSeq
            withTimeoutOrNull(SpotifyPlayer.RESTORE_WAIT_MS) { while (player.stateSeq == seq) delay(100) }
            player.flowControl.playIntent()
            return
        }
        val item = lost.item ?: return
        val uri = item.uri
        val at = lost.positionMs
        var since = player.lastPlay?.third ?: 0L
        val seq = player.stateSeq
        withTimeoutOrNull(SpotifyPlayer.RESTORE_WAIT_MS) { while (player.stateSeq == seq || player._state.value?.item == null) delay(100) }
        bridge.logger?.invoke("page back after a reload: ${item.name} goes on at ${at / 1000} s")
        for (attempt in 1..SpotifyPlayer.RESTORE_ATTEMPTS) {
            if (player.pausedByUser || player.engineHolds() || player.remoteActive || (player.lastPlay?.third ?: 0L) != since) return
            val s = player._state.value
            if (s != null && s.item?.uri == uri && !s.isPaused) return
            runCatching {
                if (s?.item?.uri == uri) {
                    player.commands.resumePage()
                    if (abs(s.positionMs - at) > 5_000) player.seek(at)
                } else {
                    val ctx = if (item.provider == "autoplay") uri else lost.contextUri ?: player.lastSong?.contextUri ?: uri
                    val station = nextUp?.takeIf { ctx == lost.contextUri }?.let { RepeatRules.stationOrder(uri, it) }
                    player.commands.playNow(
                        ctx,
                        trackUri = uri.takeIf { ctx != it },
                        positionMs = at,
                        order = station ?: player.lastOrder?.takeIf { it.first == ctx }?.second,
                        keepsOrder = station == null,
                        origin = "restore",
                    )
                }
            }.onFailure { bridge.logger?.invoke("restore attempt $attempt failed: ${it.message}") }
            since = player.lastPlay?.third ?: 0L
            val ok = withTimeoutOrNull(SpotifyPlayer.RESTORE_CHECK_MS) { player._state.first { it?.item?.uri == uri && !it.isPaused } }
            if (ok != null) return
            delay(SpotifyPlayer.RESTORE_GAP_MS * attempt)
        }
        bridge.logger?.invoke("page back after a reload: ${item.name} did not start again")
    }
}
