package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.spotify.bridge.service
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates skip intent tracking and watchdog recovery, play-refusal fallback steps, and
 * repeat-mode persistence for [SpotifyPlayer].
 */
internal class SpotifyPlayerFlowControl(private val player: SpotifyPlayer) {
    private val bridge get() = player.bridge
    private val scope get() = player.scope
    private val clock get() = player.clock

    // ── Play refusal fallbacks ──

    /** How far down [onRefused]'s steps the current play went (0: not refused). */
    @Volatile var refusalStep = 0
    @Volatile private var refusalTransferring = false

    /** When each kind of command (play, seek_to, transfer...) was last refused. */
    private val refusedKinds = ConcurrentHashMap<String, Long>()

    /** The page was reloaded once this session for an account refused everything. */
    @Volatile private var refusedReloaded = false
    @Volatile private var refusedAllToldAt = 0L

    /**
     * Spotify refused the last play (`402 COMMAND_FAILED`). Each refusal within the window moves
     * one step down, so a play that works never pays for any of it:
     * 1. the list without picking the song (or by list index when provided);
     * 2. playback taken to this player first, then the song again;
     * 3. the list on shuffle;
     * then the user is told.
     */
    fun onRefused(late: Boolean = false, kind: String? = null) {
        player.probeDrm()
        val now = clock()
        if (late && (player.pausedByUser || player._adPlaying.value || player.remoteActive)) return
        if (kind != null) {
            refusedKinds[kind] = now
            refusedKinds.entries.removeIf { now - it.value > SpotifyPlayer.REFUSED_KINDS_MS }
            if (refusedKinds.size >= 2) {
                refusedEverything()
                return
            }
        }
        val last = player.lastPlay ?: return
        if (now - last.third > if (late) SpotifyPlayer.LATE_REFUSED_WINDOW_MS else SpotifyPlayer.REFUSED_WINDOW_MS) return
        if (!player.lastPlayRefusable) {
            bridge.logger?.invoke("play refused by Spotify: not the user's, left alone")
            return
        }
        if (refusalTransferring) return
        if (player.inJam()) {
            bridge.logger?.invoke("play refused by Spotify in a Jam: left to the host")
            return
        }
        val ctx = last.first
        var step = ++refusalStep
        if (step == 1 && last.second == null) step = ++refusalStep
        player.lastPlay = last.copy(third = now)
        val order = player.lastOrder?.takeIf { it.first == ctx }?.second
        val index = player.lastIndex?.takeIf { last.second != null }
        suspend fun playCtx(track: Uri?, at: Int? = null) = bridge.call("player.play", buildJsonObject {
            put("contextUri", ctx)
            order?.let { uris -> putJsonArray("order") { uris.forEach { add(JsonPrimitive(it)) } } }
            track?.let { put("trackUri", it) }
            at?.let { put("index", it) }
        }, timeoutMs = SpotifyPlayer.PLAY_TIMEOUT_MS, label = "refusal step")
        when (step) {
            1 -> if (index != null) {
                bridge.logger?.invoke("play refused by Spotify: the song asked by its place in the list ($index)")
                scope.launch { runCatching { playCtx(null, index) } }
            } else {
                bridge.logger?.invoke("play refused by Spotify: playing the list without picking the song")
                scope.launch { runCatching { playCtx(null) } }
            }
            2 -> {
                bridge.logger?.invoke("play refused by Spotify: taking playback to this player first")
                scope.launch {
                    refusalTransferring = true
                    try {
                        runCatching { bridge.service("ConnectTransferAPI", "pullToLocalDevice", JsonObject(emptyMap())) }
                            .onFailure { bridge.logger?.invoke("transfer to this player failed: ${it.message}") }
                        delay(SpotifyPlayer.REFUSAL_SETTLE_MS)
                    } finally {
                        refusalTransferring = false
                    }
                    player.lastPlay = last.copy(third = clock())
                    runCatching { playCtx(last.second, index) }
                }
            }
            3 -> {
                bridge.logger?.invoke("play refused by Spotify: playing the list on shuffle")
                scope.launch {
                    runCatching { player.setShuffle(true) }
                    player.lastPlay = last.copy(third = clock())
                    runCatching { playCtx(null) }
                }
            }
            else -> player._refused.tryEmit(Unit)
        }
    }

    private fun refusedEverything() {
        refusalStep = 0
        val now = clock()
        if (now - refusedAllToldAt > SpotifyPlayer.REFUSED_TOLD_GAP_MS) {
            refusedAllToldAt = now
            player._refusedAll.tryEmit(Unit)
        }
        if (refusedReloaded) {
            bridge.logger?.invoke("refused: ${refusedKinds.keys.sorted()}: fallbacks stopped")
            return
        }
        refusedReloaded = true
        bridge.logger?.invoke("refused: ${refusedKinds.keys.sorted()}: fallbacks stopped, the page loaded again once")
        val pick = player.lastPlay
        val order = player.lastOrder?.takeIf { pick != null && it.first == pick.first }?.second
        scope.launch {
            val movedAt = player.userMoveAt
            if (player.reloadPage() && pick != null && player.userMoveAt == movedAt) runCatching {
                player.awaitDeviceJoined()
                player.commands.playAsked(
                    pick.first,
                    trackUri = pick.second,
                    index = player.lastIndex?.takeIf { pick.second != null },
                    positionMs = null,
                    order = order,
                    origin = "after the reload for refusals",
                )
            }
        }
    }

    fun resetRefusalIfMatched(s: PlayerState?) {
        val asked = player.lastPlay
        if (asked == null || clock() - asked.third > SpotifyPlayer.LATE_REFUSED_WINDOW_MS ||
            (if (asked.second != null) s?.item?.uri == asked.second else s?.contextUri == asked.first)
        ) {
            refusalStep = 0
        }
    }

    // ── Skip intent and skip watchdog ──

    @Volatile var intent: SpotifyPlayerSkipIntent? = null
    /** The song and time the intent was last played, so that a slow page is not asked twice. */
    @Volatile private var intentPlayedAt = 0L
    @Volatile private var intentPlayedUri: Uri? = null
    /** The intent is being played after an ad or a reload: skips meanwhile only move it. */
    @Volatile private var playingIntent = false

    /** The page cannot take a skip now. */
    val skipsHeld: Boolean get() = player._adPlaying.value || player.recovery.ownReload || playingIntent || !bridge.ready.value

    fun liveIntent(): SpotifyPlayerSkipIntent? = intent?.takeIf { clock() - it.at < SpotifyPlayer.INTENT_MAX_MS }

    fun stepIntent(by: Int) {
        val base = player.lastWithSong() ?: return
        val current = base.item ?: return
        val seq = listOfNotNull(base.previous) + current + player.upcoming().ifEmpty { listOfNotNull(base.next) }
        val baseIdx = if (base.previous != null) 1 else 0
        val at = liveIntent()?.let { i -> seq.indexOfFirst { it.uri == i.item.uri }.takeIf { it >= 0 } }
        val idx = ((at ?: (baseIdx + if (by > 0) 0 else 1)) + by).coerceIn(0, seq.lastIndex)
        setIntent(base.contextUri, seq[idx], current.uri)
    }

    fun setIntent(context: Uri?, item: NowPlaying, from: Uri?) {
        val now = clock()
        intent = SpotifyPlayerSkipIntent(context, item, from, now, adSeen = player._adPlaying.value || liveIntent()?.adSeen == true)
        bridge.logger?.invoke("skip held (${if (player._adPlaying.value) "ad" else "page reloading"}): ${item.name} goes on next")
        showIntent()
    }

    /** The screen shows the song the user is on, waiting, while the page is elsewhere. */
    fun showIntent() {
        val i = liveIntent() ?: return
        val base = player.lastWithSong() ?: return
        val now = clock()
        player.setPageState(base.copy(item = i.item, positionMs = 0, timestampMs = now, isPaused = false, isBuffering = true))
    }

    /**
     * Plays the intent until the page is on it; skips made meanwhile move the intent and the
     * newest one is played. False when there is none.
     */
    suspend fun playIntent(): Boolean {
        if (liveIntent() == null || playingIntent) return liveIntent() != null
        playingIntent = true
        try {
            repeat(SpotifyPlayer.INTENT_PLAYS) {
                val i = liveIntent() ?: return true
                val uri = i.item.uri
                if (player.lastTrackState?.item?.uri == uri) {
                    intent = null
                    return true
                }
                val now = clock()
                if (uri != intentPlayedUri || now - intentPlayedAt >= SpotifyPlayer.INTENT_REPLAY_MS) {
                    intentPlayedUri = uri
                    intentPlayedAt = now
                    bridge.logger?.invoke("playing the song the skips pointed at: ${i.item.name}")
                    val ctx = i.context
                    runCatching {
                        if (ctx != null) player.commands.playNow(ctx, trackUri = uri, order = player.lastOrder?.takeIf { it.first == ctx }?.second, origin = "intent")
                        else player.commands.playNow(uri, origin = "intent")
                    }.onFailure { bridge.logger?.invoke("intent not played: ${it.message}") }
                }
                withTimeoutOrNull(SpotifyPlayer.INTENT_REPLAY_MS) {
                    while (player.lastTrackState?.item?.uri != uri && liveIntent()?.item?.uri == uri) delay(100)
                }
                if (player.lastTrackState?.item?.uri == uri && liveIntent()?.item?.uri == uri) {
                    intent = null
                    return true
                }
            }
            return true
        } finally {
            playingIntent = false
        }
    }

    fun reconcileIntentOnState(s: PlayerState?) {
        val i = liveIntent() ?: run { intent = null; return }
        val uri = s?.item?.uri
        when {
            uri == i.item.uri -> intent = null
            uri == null || uri == i.from -> if (i.adSeen || skipsHeld) showIntent()
            i.adSeen || skipsHeld -> {
                showIntent()
                scope.launch { runCatching { if (!skipsHeld) playIntent() } }
            }
            else -> intent = null
        }
    }

    fun watchSkip(movedAt: Long, from: Uri?, sent: SpotifyPlayerSkipIntent? = null) {
        if (from == null) return
        scope.launch {
            if (sent != null) delay(SpotifyPlayer.NEXT_LOST_MS)
            val retryEarly = sent != null && liveIntent() === sent && !skipsHeld &&
                !player.remoteControl && player.lastTrackState?.item?.uri == from && skipStuck(movedAt, from)
            if (!retryEarly) {
                delay(if (sent == null) SpotifyPlayer.SKIP_WATCH_MS else SpotifyPlayer.SKIP_WATCH_MS - SpotifyPlayer.NEXT_LOST_MS)
                var held = 0L
                while (skipsHeld && held < SpotifyPlayer.SKIP_HELD_MAX_MS && player.userMoveAt == movedAt) {
                    delay(1_000)
                    held += 1_000
                }
            }
            if (!skipStuck(movedAt, from)) return@launch
            bridge.logger?.invoke("skip stuck: still on the same song, playing the next one by name")
            runCatching { replaySkip() }.onFailure { bridge.logger?.invoke("skip replay failed: ${it.message}") }
            delay(SpotifyPlayer.SKIP_REPLAY_MS)
            if (!skipStuck(movedAt, from)) return@launch
            bridge.logger?.invoke("skip stuck for good: loading the page again")
            val s = player.lastWithSong()
            runCatching { player.recovery.reloadAndPlayOn(s, next = true) }
                .onFailure { bridge.logger?.invoke("skip reload failed: ${it.message}") }
        }
    }

    private fun skipStuck(movedAt: Long, from: Uri): Boolean {
        if (player.stateSync.repairsHeld() || player.userMoveAt != movedAt || player.pausedByUser ||
            player._adPlaying.value || player.remoteActive || player.outside() != null
        ) return false
        val uri = player.lastTrackState?.item?.uri
        return uri == null || uri == from
    }

    private suspend fun replaySkip() {
        val pending = liveIntent()
        val base = player.lastWithSong()
        val target = pending?.item ?: base?.next?.takeIf { it.kind == ItemKind.TRACK || it.kind == ItemKind.EPISODE } ?: return
        val ctx = if (pending != null) pending.context else base?.contextUri
        if (ctx != null) player.commands.playNow(ctx, trackUri = target.uri, order = player.lastOrder?.takeIf { it.first == ctx }?.second, origin = "skip watchdog")
        else player.commands.playNow(target.uri, origin = "skip watchdog")
    }

    fun heldError(e: Throwable, allowed: Boolean): Boolean {
        val m = e.message.orEmpty()
        return skipsHeld || SpotifyPlayer.RELOADING.any { it in m } || (allowed && "not allowed" in m)
    }

    // ── Repeat mode persistence ──

    /**
     * The repeat mode the user chose last, the one value of it ([followRepeat]): put back where a
     * play, a reload or the loop leaves the page on less, taken from the page where another device
     * changed it.
     */
    @Volatile var wantedRepeat: Repeat? = null

    /** The repeat a page reported while [elsewhere] was not known ([RepeatRules.Report.WAIT]), judged at the watcher's read. */
    @Volatile private var repeatUnread: Repeat? = null

    fun followRepeat(s: PlayerState, before: PlayerState?): PlayerState {
        repeatUnread = null
        val want = wantedRepeat ?: return s
        if (s.item == null || s.repeat == want) return s
        val now = clock()
        val afterPlay = now < player.repeatRestoreUntil
        val elsewhere = elsewhere()
        val how = RepeatRules.onReport(
            want,
            s.repeat,
            held = now < player.repeatHeldUntil,
            afterOwnPlay = afterPlay,
            atLoop = RepeatRules.atLoop(want, before, s, now),
            elsewhere = elsewhere,
            mirrored = player.mirrored,
        )
        when (how) {
            RepeatRules.Report.SET_AGAIN -> {
                player.repeatRestoreUntil = 0L
                player.repeatHeldUntil = now + RepeatRules.REPEAT_HOLD_MS
                bridge.logger?.invoke("repeat is ${s.repeat} ${if (afterPlay) "after a play" else "at the loop"}, $want was chosen: set again")
                scope.launch { runCatching { setRepeat(want) } }
            }
            RepeatRules.Report.THEIRS -> {
                wantedRepeat = s.repeat
                bridge.logger?.invoke("repeat is ${s.repeat} from the page${if (elsewhere == true) " (another device plays)" else ""}: $want no longer kept")
            }
            RepeatRules.Report.WAIT -> repeatUnread = s.repeat
            RepeatRules.Report.KEPT, RepeatRules.Report.IGNORED -> {}
        }
        return if (how == RepeatRules.Report.KEPT || how == RepeatRules.Report.SET_AGAIN || how == RepeatRules.Report.WAIT) s.copy(repeat = want) else s
    }

    private fun elsewhere(): Boolean? = when {
        player.lastPlay?.let { it.third >= player.lastMediaAt } == true -> false
        player.lastMedia == null -> null
        else -> player.remoteActive
    }

    fun repeatOnRead() {
        val reported = repeatUnread ?: return
        repeatUnread = null
        val want = wantedRepeat ?: return
        if (elsewhere() != false) return
        player.repeatRestoreUntil = 0L
        player.repeatHeldUntil = clock() + RepeatRules.REPEAT_HOLD_MS
        bridge.logger?.invoke("repeat is $reported before the element was read, $want was chosen: set again")
        scope.launch { runCatching { setRepeat(want) } }
    }

    fun restoreRepeat(mode: Repeat) {
        if (wantedRepeat != null) return
        wantedRepeat = mode
        player.repeatRestoreUntil = maxOf(player.repeatRestoreUntil, clock() + SpotifyPlayer.REPEAT_RESTORE_MS)
    }

    suspend fun setRepeat(mode: Repeat) {
        wantedRepeat = mode
        repeatUnread = null
        player.repeatHeldUntil = clock() + RepeatRules.REPEAT_HOLD_MS
        bridge.call("player.setRepeat", buildJsonObject { put("mode", mode.ordinal) })
    }
}
