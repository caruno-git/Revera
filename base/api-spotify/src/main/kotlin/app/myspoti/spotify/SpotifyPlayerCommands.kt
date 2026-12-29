package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.spotify.bridge.BridgeException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Handles playback transport commands, queue operations, shuffle, and explicit state/queue refresh
 * for [SpotifyPlayer].
 */
internal class SpotifyPlayerCommands(private val player: SpotifyPlayer) {
    private val bridge get() = player.bridge
    private val scope get() = player.scope
    private val clock get() = player.clock

    /** A shuffle setting the page refused (during an ad), and when: set again once the ad is over. */
    @Volatile var shufflePending: Pair<Boolean, Long>? = null

    /** The shuffle the user chose last: a play outside the page ([SpotifyPlayer.outside]) starts with it. */
    @Volatile var shuffleChosen: Boolean? = null

    suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) {
        player.stateSync.userPlays()
        player.outside()?.takeUnless { trackUri?.startsWith("spotify:chapter:") == true || contextUri.startsWith("spotify:audiobook:") }?.let { a ->
            player.pausedByUser = false
            player.userMoveAt = clock()
            val shuffle = if (contextUri.startsWith("spotify:station:") && !order.isNullOrEmpty()) {
                false
            } else {
                shuffleChosen ?: player._state.value?.shuffle
            }
            val played = runCatching { a.play(contextUri, trackUri, index, positionMs, order, shuffle) }
                .onFailure { bridge.logger?.invoke("play outside the page failed (${it.message}): the page plays") }
            if (played.isSuccess) return
        }
        playAsked(contextUri, trackUri, index, positionMs, order, origin = if (player.audioControl.mirroring) "mirror" else "user")
    }

    /** [play], from the user or from a pick of theirs played again here; [origin] for the log. */
    suspend fun playAsked(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?, origin: String) {
        player.userMoveAt = clock()
        player.pickAfterPause = null
        if (player._adPlaying.value) {
            if (trackUri == null || trackUri != player.flowControl.liveIntent()?.item?.uri) player.flowControl.intent = null
            player.lastOrder = order?.let { contextUri to it }
            player.pausedByUser = false
            player.pickBeforeAd = SpotifyPlayerPick(contextUri, trackUri, clock(), order, positionMs, index)
            bridge.logger?.invoke("pick during an ad: ${trackUri ?: contextUri} held until the ad is over")
            return
        }
        player.pickBeforeAd = null
        if (!player.audioControl.mirroring && (player.recovery.reloadUnderWay || (!bridge.ready.value && player.pageReadyAt > 0))) {
            if (trackUri == null || trackUri != player.flowControl.liveIntent()?.item?.uri) player.flowControl.intent = null
            player.lastOrder = order?.let { contextUri to it }
            player.pausedByUser = false
            player.pickAfterReload = SpotifyPlayerPick(contextUri, trackUri, clock(), order, positionMs, index)
            bridge.logger?.invoke("pick during a reload: ${trackUri ?: contextUri} held until the page is back")
            return
        }
        player.pickAfterReload = null
        playNow(contextUri, trackUri, index, positionMs, order, refusable = true, origin = origin)
    }

    /**
     * A play sent to the page; [refusable]: the user's own, whose refusal walks [SpotifyPlayerFlowControl.onRefused]'s steps.
     * [keepsOrder] false: [order] is for this play only, later plays of the list go without it.
     */
    suspend fun playNow(
        contextUri: Uri,
        trackUri: Uri? = null,
        index: Int? = null,
        positionMs: Long? = null,
        order: List<Uri>? = null,
        refusable: Boolean = false,
        keepsOrder: Boolean = true,
        origin: String,
    ) {
        if (contextUri.startsWith(SpotifyPlayer.JAM_LIST_PREFIX) && trackUri != null && !player.inJamSession()) {
            bridge.logger?.invoke("play: the Jam's list $contextUri is over (no Jam now): the song plays alone")
            playNow(trackUri, positionMs = positionMs, refusable = refusable, origin = origin)
            return
        }
        if (trackUri == null || trackUri != player.flowControl.liveIntent()?.item?.uri) player.flowControl.intent = null
        player.lastOrder = order?.takeIf { keepsOrder }?.let { contextUri to it }
        player.lastPlay = Triple(contextUri, trackUri, clock())
        player.lastIndex = index
        player.lastPlayRefusable = refusable
        player.flowControl.refusalStep = 0
        player.pausedByUser = false
        player.repeatRestoreUntil = clock() + SpotifyPlayer.REPEAT_RESTORE_MS
        player.repeatHeldUntil = 0L
        player.audioControl.withFade {
            try {
                player.sendCommand(
                    "player.play",
                    timeoutMs = SpotifyPlayer.PLAY_TIMEOUT_MS,
                    label = origin,
                    args = buildJsonObject {
                        put("contextUri", contextUri)
                        order?.let { uris -> putJsonArray("order") { uris.forEach { add(JsonPrimitive(it)) } } }
                        trackUri?.let { put("trackUri", it) }
                        index?.let { put("index", it) }
                        positionMs?.let { put("positionMs", it) }
                    },
                )
            } catch (e: BridgeException) {
                player.probeDrm()
                throw e
            }
        }
    }

    /**
     * Plays on from [s], a song stuck at its end: what the user asked for meanwhile, the song
     * again under repeat one, or the song after it.
     */
    suspend fun playOn(s: PlayerState, nextUp: List<NowPlaying>? = null) {
        if (player.flowControl.playIntent()) return
        player.pickBeforeAd?.takeIf { clock() - it.at < SpotifyPlayer.PICK_REPLAY_MS }?.let { pick ->
            player.pickBeforeAd = null
            bridge.logger?.invoke("playing the song picked during the ad: ${pick.track ?: pick.context}")
            playNow(pick.context, trackUri = pick.track, index = pick.index, positionMs = pick.positionMs, order = pick.order, refusable = true, origin = "pick during the ad")
            return
        }
        if (player.flowControl.wantedRepeat == Repeat.TRACK && s.item?.let { it.kind != ItemKind.AD } == true) {
            bridge.logger?.invoke("repeat one: ${s.item?.name} played again, not the next song")
            playAgain(s, origin = "repeat one")
            return
        }
        val ctx = s.contextUri
        val onward = SpotifyPlayer.onwardItem(s, nextUp ?: player._queue.value?.nextUp.orEmpty())
        val target = onward?.uri
        val fromAutoplay = onward?.provider == "autoplay"
        val inQueue = target?.let { t -> player.upcoming().firstOrNull { it.uri == t } }
        if (inQueue != null && (s.shuffle || inQueue.provider == "queue" || inQueue.provider == "autoplay") &&
            runCatching { player.sendCommand("queue.skipTo", queueItemRef(inQueue), timeoutMs = SpotifyPlayer.PLAY_TIMEOUT_MS) }.isSuccess) return
        val station = nextUp?.let { target?.let { t -> RepeatRules.stationOrder(t, it) } }
        when {
            target != null && fromAutoplay -> playNow(target, origin = "play on")
            ctx != null && target != null -> playNow(
                ctx,
                trackUri = target,
                order = station ?: player.lastOrder?.takeIf { it.first == ctx }?.second,
                keepsOrder = station == null,
                origin = "play on",
            )
            target != null -> next()
            ctx != null && s.item?.kind == ItemKind.TRACK && RepeatRules.replayList(s) == null -> {
                bridge.logger?.invoke("play on: nothing after ${s.item?.name} (autoplay or a station), the page's next asked for")
                player.sendCommand("player.next")
            }
            ctx != null && s.item?.kind == ItemKind.TRACK -> playNow(ctx, trackUri = s.item?.uri, origin = "play on")
        }
    }

    /**
     * [s]'s song from its start, in its list (with the order it was played in) or alone where
     * the list would not find it ([RepeatRules.replayList]).
     */
    suspend fun playAgain(s: PlayerState, origin: String) {
        val song = s.item ?: return
        val list = RepeatRules.replayList(s)
        playNow(
            list ?: song.uri,
            trackUri = song.uri.takeIf { list != null },
            order = player.lastOrder?.takeIf { list != null && it.first == list }?.second,
            origin = origin,
        )
    }

    /** A handoff needs local output confirmation, not a Connect pause command's reply alone. */
    suspend fun outputPausedForHandoff(): Boolean {
        if (player._shown.value?.isPaused != true || player._adPlaying.value || player.audioControl.mirroring) return false
        if (player.engineHolds()) return player.outside()?.now?.value?.let { !it.playing && !it.buffering } == true
        return player.readMediaElement(requirePauseEvidence = true)?.let { it.paused && it.active != false } == true
    }

    suspend fun resume() {
        player.stateSync.userPlays()
        player.outside()?.let { a -> player.pausedByUser = false; a.resume(); return }
        val pick = player.pickAfterPause?.takeIf { player.pausedByUser }
        player.pickAfterPause = null
        if (pick != null) {
            val now = player._state.value
            val landed = if (pick.track != null) now?.item?.uri == pick.track else now?.contextUri == pick.context
            if (!landed) {
                player.pausedByUser = false
                bridge.logger?.invoke("resume after a paused ad: playing the song picked around it, ${pick.track ?: pick.context}")
                if (player._adPlaying.value) {
                    player.pickBeforeAd = pick
                    resumePage()
                    return
                }
                player.recovery.playOnNewPage {
                    playAsked(pick.context, trackUri = pick.track, index = pick.index, positionMs = pick.positionMs, order = pick.order, origin = "pick held over a paused ad")
                }
                return
            }
        }
        resumePage()
    }

    /** [resume] without counting as the user's play (a restore after a reload, the end of an ad). */
    suspend fun resumePage() {
        player.pausedByUser = false
        player.pageResumeAt = clock()
        val unheard = !player.stallWatch.pageSuspect && clock() - player.lastMediaAt > RESUME_UNHEARD_MS
        if ((player.stallWatch.pageSuspect && !bridge.ping(SpotifyPlayer.RESUME_PING_MS)) ||
            (unheard && !bridge.ping(SpotifyPlayer.RESUME_PING_MS) && !bridge.ping(SpotifyPlayer.RESUME_PING_MS))
        ) {
            player.stallWatch.pageSuspect = false
            val s = player.lastTrackState
            bridge.logger?.invoke("resume: the page stopped answering while paused: loading it again")
            player.recovery.reloadAndPlayOn(s?.copy(isPaused = false, positionMs = s.positionMs, timestampMs = clock()), next = false, frozen = true)
            return
        }
        player.stallWatch.pageSuspect = false
        val stale = player.lastTrackState?.takeIf { player.recovery.authStalePending && player.reloadHost != null }
        if (stale != null) {
            player.recovery.authStalePending = false
            bridge.logger?.invoke("resume: the page's token went stale meanwhile: loading it again")
            player.recovery.reloadAndPlayOn(stale.copy(isPaused = false, timestampMs = clock()), next = false)
            return
        }
        player.audioControl.resumeWithRise()
    }

    suspend fun seek(positionMs: Long) {
        player.forceClockUntil = clock() + 2_000L
        player.outside()?.let { a -> a.seek(positionMs); return }
        player.audioControl.endCrossfade(restore = true)
        player.sendCommand("player.seek", buildJsonObject { put("positionMs", positionMs) })
    }

    suspend fun next() {
        player.pausedByUser = false
        player.pickBeforeAd = null
        player.pickAfterReload = null
        player.userMoveAt = clock()
        player.stateSync.userPlays()
        player.outside()?.let { a -> a.next(); return }
        val movedAt = player.userMoveAt
        val from = player.lastWithSong()?.takeIf { it.next != null }?.item?.uri
        if (player.flowControl.skipsHeld) {
            player.flowControl.stepIntent(1)
            player.flowControl.watchSkip(movedAt, from)
            return
        }
        val elsewhere = player.remoteActive
        val base = player.lastWithSong()
        val after = base?.next?.takeIf { it.kind == ItemKind.TRACK || it.kind == ItemKind.EPISODE }
        if (!elsewhere && after != null && base.item?.kind != ItemKind.AD) {
            player.flowControl.intent = SpotifyPlayerSkipIntent(base.contextUri, after, base.item?.uri, clock())
        }
        val sent = player.flowControl.intent.takeUnless { elsewhere }
        runCatching { player.audioControl.withFade { player.sendCommand("player.next") } }.onFailure { e ->
            if (!player.flowControl.heldError(e, base?.restrictions?.canSkipNext != false)) throw e
            player.flowControl.stepIntent(1)
            player.flowControl.watchSkip(movedAt, from)
            return
        }
        player.flowControl.watchSkip(movedAt, from, sent)
    }

    suspend fun previous() {
        player.pausedByUser = false
        player.pickBeforeAd = null
        player.pickAfterReload = null
        player.userMoveAt = clock()
        player.stateSync.userPlays()
        player.outside()?.let { a -> a.previous(); return }
        if (player.flowControl.skipsHeld) {
            player.flowControl.stepIntent(-1)
            return
        }
        player.flowControl.intent = null
        player.audioControl.withFade {
            val s = player._state.value
            runCatching { player.sendCommand("player.previous") }.onFailure { e ->
                if (player.flowControl.heldError(e, s?.restrictions?.canSkipPrevious == true)) {
                    player.flowControl.stepIntent(-1)
                    return@onFailure
                }
                val pos = s?.positionAt(clock()) ?: 0L
                val before = s?.previous?.takeIf { it.kind == ItemKind.TRACK }?.uri
                val ctx = s?.contextUri
                bridge.logger?.invoke("previous refused (${e.message}): ${if (pos > 3_000 || before == null || ctx == null) "song restarted" else "song before played"}")
                if (pos > 3_000 || before == null || ctx == null) seek(0)
                else playNow(ctx, trackUri = before, order = player.lastOrder?.takeIf { it.first == ctx }?.second, origin = "previous refused")
            }
        }
    }

    suspend fun setShuffle(on: Boolean) {
        shuffleChosen = on
        shufflePending = null
        try {
            player.sendCommand("player.setShuffle", buildJsonObject { put("on", on) })
        } catch (e: BridgeException) {
            if (!player._adPlaying.value) throw e
            shufflePending = on to clock()
            bridge.logger?.invoke("shuffle ${if (on) "on" else "off"} refused during an ad: set again when it is over")
        }
    }

    fun applyPendingShuffleAfterAd(s: PlayerState?) {
        shufflePending?.takeIf { clock() - it.second < SpotifyPlayer.PICK_REPLAY_MS }?.let { (on, _) ->
            if (s?.shuffle != on) scope.launch { runCatching { setShuffle(on) } }
        }
    }

    suspend fun addToQueue(uris: List<Uri>) {
        player.queueRevision.incrementAndGet()
        bridge.call("queue.add", buildJsonObject { putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } } })
    }

    suspend fun removeFromQueue(items: List<NowPlaying>) {
        player.queueRevision.incrementAndGet()
        bridge.call("queue.remove", buildJsonObject {
            putJsonArray("items") { items.forEach { add(queueItemRef(it)) } }
        })
    }

    suspend fun clearQueue() {
        player.queueRevision.incrementAndGet()
        bridge.call("queue.clear")
    }

    suspend fun skipTo(item: NowPlaying) {
        player.pausedByUser = false
        player.userMoveAt = clock()
        player.stateSync.userPlays()
        player.pickBeforeAd = null
        player.pickAfterReload = null
        player.outside()?.let { a ->
            val ctx = player._shown.value?.contextUri ?: player._state.value?.contextUri
            val order = ctx?.let { c -> player.lastOrder?.takeIf { it.first == c }?.second }
            val shuffle = if (ctx?.startsWith("spotify:station:") == true && !order.isNullOrEmpty()) {
                false
            } else {
                shuffleChosen ?: player._state.value?.shuffle
            }
            val skipped = runCatching { a.skipTo(item, ctx, order, shuffle) }
                .onFailure { bridge.logger?.invoke("skipTo outside the page failed (${it.message}): the page skips") }
            if (skipped.isSuccess) return
        }
        val base = player.lastWithSong()
        if (player.flowControl.skipsHeld) {
            player.flowControl.setIntent(base?.contextUri, item, base?.item?.uri)
            return
        }
        if (base?.item?.kind != ItemKind.AD) {
            player.flowControl.intent = SpotifyPlayerSkipIntent(base?.contextUri, item, base?.item?.uri, clock())
        }
        runCatching { player.audioControl.withFade { player.sendCommand("queue.skipTo", queueItemRef(item)) } }.onFailure { e ->
            if (!player.flowControl.heldError(e, base?.restrictions?.canSkipNext != false)) throw e
            player.flowControl.setIntent(base?.contextUri, item, base?.item?.uri)
        }
    }

    suspend fun playNext(uris: List<Uri>) {
        val first = PageRecoveryRules.queueHead(player._queue.value?.queued.orEmpty(), player._queue.value?.nextUp.orEmpty())
        if (first == null) {
            addToQueue(uris)
            return
        }
        insertInQueue(uris, first)
    }

    suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) {
        player.queueRevision.incrementAndGet()
        bridge.call("queue.insert", buildJsonObject {
            putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } }
            put("before", queueItemRef(before))
        })
    }

    suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean) {
        player.queueRevision.incrementAndGet()
        bridge.call("queue.reorder", buildJsonObject {
            putJsonArray("items") { add(queueItemRef(item)) }
            put(if (after) "after" else "before", queueItemRef(target))
        })
    }

    suspend fun setSpeed(speed: Double) {
        val clamped = speed.coerceIn(0.5, 3.5)
        player.outside()?.let { a ->
            a.setSpeed(clamped)
            if (bridge.ready.value) {
                runCatching { bridge.call("player.setSpeed", buildJsonObject { put("speed", clamped) }) }
            }
            player.publish()
            return
        }
        bridge.call("player.setSpeed", buildJsonObject { put("speed", clamped) })
    }

    suspend fun readQueue(): Queue? {
        if (player.playbackReset || !bridge.ready.value) return null
        val before = player._state.value?.item
        val revision = player.queueRevision.get()
        val generation = bridge.pagesGone
        val result = queue(bridge.call("player.queue", quiet = true))
        val after = player._state.value?.item
        return result.takeUnless {
            player.playbackReset || generation != bridge.pagesGone ||
                revision != player.queueRevision.get() || !SpotifyPlayer.sameQueueAnchor(before, after)
        }
    }

    fun publishQueue(q: Queue?) {
        val clean = q?.copy(nextUp = q.nextUp.filter { it.kind != ItemKind.AD }) ?: return
        if (player.recovery.ownReload && PageRecoveryRules.isBlankQueue(clean)) return
        if (player._queue.value != clean) {
            player.queueRevision.incrementAndGet()
            player._queue.value = clean
        }
    }

    suspend fun refresh() {
        if (player.playbackReset || !bridge.ready.value) return
        val generation = bridge.pagesGone
        val seq = player.stateSeq
        val snapshot = playerState(bridge.call("player.state") as? JsonObject)
        if (player.playbackReset || generation != bridge.pagesGone) return
        if (player.stateSeq == seq) player.stateSync.onState(snapshot)
        publishQueue(readQueue())
    }

    suspend fun refreshState() {
        if (player.playbackReset || !bridge.ready.value) return
        val before = player._state.value?.item?.uri
        val generation = bridge.pagesGone
        val seq = player.stateSeq
        val snapshot = playerState(bridge.call("player.state", quiet = true) as? JsonObject)
        if (player.playbackReset || generation != bridge.pagesGone) return
        if (player.stateSeq == seq) player.stateSync.onState(snapshot)
        if (player._state.value?.item?.uri != before) publishQueue(readQueue())
    }

    private companion object {
        /** A page not heard from for this long is pinged before a resume. */
        const val RESUME_UNHEARD_MS = 10_000L
    }
}
