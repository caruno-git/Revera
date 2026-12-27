package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.engine.VolumeLevel
import app.myspoti.spotify.bridge.Bridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * The Web Player's own player, driven through the bridge.
 *
 * Ads: Spotify's own, played to their end on this page as Spotify sends them (nothing is
 * muted, skipped or left out here). [adPlaying] says an ad is on; ads are never exposed in
 * [state] (the last song stays there, buffering), and what the user asks for meanwhile (the page
 * refuses every play and skip then, "ad_disallow") is held and played once the ad is over.
 * The ad blocker only acts on a Spotify Connect device this player sends the music to
 * ([app.myspoti.spotify.bridge.AdBlock]).
 *
 * Stalls: on some phones the page stops between two songs (stuck past the end, paused at
 * the end with a next song, buffering for ever). After [STUCK_MS] the next song is played;
 * if that does not help either, [reloadHost] reloads the page and playback resumes there.
 */
class SpotifyPlayer(internal val bridge: Bridge, internal val scope: CoroutineScope) : Player {
    /** The bridge's clock (epoch ms): a virtual one in tests. */
    internal val clock = bridge.clock

    /** True while this account is a member of a Jam: playback stays on the host's device (no transfer here). */
    var inJam: () -> Boolean = { false }
    /** Whether this account is in a Jam at all (host or member): a Jam's list is only played then. */
    var inJamSession: () -> Boolean = { false }

    /** The page's state, as it reports it: what the repairs judge. */
    internal val _state = MutableStateFlow<PlayerState?>(null)
    internal val _shown = MutableStateFlow<PlayerState?>(null)
    @Volatile internal var playbackReset = false
    internal var resetPause: Job? = null

    /**
     * The state the app shows: the page's, with the native engine's own playback laid over it while
     * the engine plays the account's songs ([EngineStates.overlay]): the page only relays that one,
     * seconds late, and with no page up the engine's alone.
     */
    override val state: StateFlow<PlayerState?> = _shown

    /** The page's state, as [state] would be without the engine. */
    val pageState: StateFlow<PlayerState?> = _state

    internal val queueRevision = AtomicLong()
    internal val _queue = MutableStateFlow<Queue?>(null)
    override val queue: StateFlow<Queue?> = _queue

    internal val _adPlaying = MutableStateFlow(false)
    /** An ad is playing (the page plays it to its end). */
    val adPlaying: StateFlow<Boolean> = _adPlaying

    internal val _stalled = MutableStateFlow(false)
    /**
     * The state says this phone plays, but its sound stands still: the media element waits for
     * data (a slow network) or is paused.
     */
    val stalled: StateFlow<Boolean> = _stalled

    internal val _refused = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Spotify refused a play even after the retry (free accounts in some countries can't pick a song). */
    val refused: SharedFlow<Unit> = _refused

    internal val _refusedAll = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Spotify refuses this player every kind of command, whichever way the host sent them. */
    val refusedAll: SharedFlow<Unit> = _refusedAll

    internal val _drmMissing = MutableStateFlow(false)
    /** The WebView has no working Widevine: nothing Spotify streams can play on this device. */
    val drmMissing: StateFlow<Boolean> = _drmMissing

    internal val _licencesRefused = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Spotify refuses this account its audio licences: playback was paused, the UI says so. */
    val licencesRefused: SharedFlow<Unit> = _licencesRefused

    internal val _playsElsewhere = MutableStateFlow(false)
    /** [remoteActive] as the watcher last read it (no call of its own). */
    val playsElsewhere: StateFlow<Boolean> = _playsElsewhere

    internal val _skipChained = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** The page moved on by itself through several songs after a few seconds each: it was paused. */
    val skipChained: SharedFlow<Unit> = _skipChained

    /** Reloads the Web Player page (set by the host); used when a stalled player does not recover. */
    @Volatile var reloadHost: (suspend () -> Unit)? = null
    /** Replaces an unresponsive page's WebView; ordinary reloads may reuse its stuck renderer. */
    @Volatile var recoverFrozenHost: (suspend () -> Unit)? = null
    /** True while Spotify is limiting this client (a storm of `429` on the audio licences). */
    @Volatile var recoveryHeld: () -> Boolean = { false }
    /** True while Spotify refuses this client its audio licences (set by the host). */
    @Volatile var playbackHeld: () -> Boolean = { false }
    /** Loads the song after the current one in advance (see "player.preloadNext"); on by default. */
    @Volatile var preloadNext = true
    /** True while the user is controlling another Spotify Connect device (e.g. PC). */
    @Volatile var remoteControl: Boolean = false

    /** The account's audio outside the page (the native engine), when the host has one; see [AccountAudio]. */
    @Volatile var audio: AccountAudio? = null
        set(value) {
            field = value
            audioWatch?.cancel()
            audioWatch = value?.now?.let { now -> scope.launch { now.collect { publish() } } }
            publish()
        }
    private var audioWatch: Job? = null

    // Shared mutable playback/page coordination state used by internal collaborators.
    private var shownBy: AccountAudio? = null
    @Volatile internal var forceClockUntil = 0L
    @Volatile internal var lastTrackState: PlayerState? = null
    @Volatile internal var lastSong: PlayerState? = null
    @Volatile internal var lastSongUntil = 0L
    @Volatile internal var stateSeq = 0
    @Volatile internal var pausedByUser = false
    @Volatile internal var lastOrder: Pair<Uri, List<Uri>>? = null
    @Volatile internal var lastPlay: Triple<Uri, Uri?, Long>? = null
    @Volatile internal var lastIndex: Int? = null
    @Volatile internal var lastPlayRefusable = false
    @Volatile internal var pickBeforeAd: SpotifyPlayerPick? = null
    @Volatile internal var pickAfterPause: SpotifyPlayerPick? = null
    @Volatile internal var pickAfterReload: SpotifyPlayerPick? = null
    @Volatile internal var userMoveAt = 0L
    @Volatile internal var lastMedia: SpotifyPlayerMedia? = null
    @Volatile internal var lastMediaAt = 0L
    @Volatile internal var pageReadyAt = 0L
    @Volatile internal var pageResumeAt: Long? = null

    /** Until when a page reporting another repeat mode than wanted counts as having forgotten it. */
    @Volatile internal var repeatRestoreUntil = 0L
    /** Until when the page has not answered our last set of wanted repeat yet. */
    @Volatile internal var repeatHeldUntil = 0L

    internal fun clearRepeatTimersForTest() {
        repeatRestoreUntil = 0L
        repeatHeldUntil = 0L
    }

    /** A state came from the page: the watcher, when it waits long, looks now. */
    internal val watchWake = Channel<Unit>(Channel.CONFLATED)

    // Collaborators are initialized before init{} starts background watchers.
    internal val audioControl = SpotifyPlayerAudio(this)
    internal val flowControl = SpotifyPlayerFlowControl(this)
    internal val stateSync = SpotifyPlayerStateSync(this)
    internal val recovery = SpotifyPlayerRecovery(this)
    internal val commands = SpotifyPlayerCommands(this)
    internal val stallWatch = SpotifyPlayerStallWatch(this)

    init {
        audioControl.startNormalizationWatcher()
        stateSync.startEventCollector()
        stallWatch.start()
        recovery.startWatchers()
    }

    /** True from the pause the refusal made until the user plays. */
    val licencesHeld: Boolean get() = stateSync.licenceRefusedHold

    /** Streaming quality ("auto", "low", "normal", "high", "very_high"), kept for every page load. */
    val audioQuality: String get() = audioControl.audioQuality

    /** The level the page is given: the user's, or the lowest one while it only mirrors. */
    val streamingLevel: String get() = audioControl.streamingLevel

    override val localMute: Boolean get() = audioControl.localMuted

    /** Crossfade length in seconds (0 = off). */
    var crossfadeSeconds: Int
        get() = audioControl.crossfadeSeconds
        set(value) { audioControl.crossfadeSeconds = value }

    /**
     * Another device of the account is Spotify Connect's active one: this page's element stands
     * still while the state is that device's.
     */
    internal val remoteActive: Boolean
        get() = lastMedia?.let { it.paused && (it.remote ?: (it.active == false)) } == true &&
            audio?.takeIf { it.on && !audioControl.mirroring }?.holdsPlayback != true

    /** A listen mirror plays here: the page's own or the native engine's. */
    internal val mirrored: Boolean get() = audioControl.mirroring || audio?.mirrors == true

    /** The native engine plays the account's songs now (not the page's element). */
    internal fun engineHolds(): Boolean =
        _state.value?.item?.uri?.startsWith("spotify:chapter:") != true &&
            audio?.takeIf { it.on && !audioControl.mirroring }?.holdsPlayback == true

    /** [audio] when it plays the account's songs now: turned on, not mirrored, and not controlling a remote Connect device. */
    internal fun outside(): AccountAudio? = audio?.takeIf {
        it.on && !audioControl.mirroring && !remoteControl && !remoteActive &&
            _state.value?.item?.uri?.startsWith("spotify:chapter:") != true
    }

    /** [state] made again from the page's last state and the engine's playback now. */
    @Synchronized internal fun publish() {
        val owner = audio?.takeIf { engineHolds() && !it.mirrors }
        val next = if (playbackReset) null else EngineStates.overlay(_state.value, owner?.now?.value)
        val now = clock()
        if (shownBy === owner && now >= forceClockUntil && EngineStates.redundantClockAnchor(_shown.value, next, now)) return
        shownBy = owner
        _shown.value = next
    }

    /** The page reported (or the player made) [s]: the page's state, and what is shown. */
    internal fun setPageState(s: PlayerState?) {
        _state.value = s
        publish()
    }

    /** The last state with a song: a reloading page reports none for a moment. */
    internal fun lastWithSong(): PlayerState? = lastTrackState?.takeIf { it.item != null } ?: lastSong

    /** The songs after the last real one, as the page listed them (queued first). */
    internal fun upcoming(): List<NowPlaying> =
        _queue.value?.let { it.queued + it.nextUp }.orEmpty().filter { it.kind == ItemKind.TRACK || it.kind == ItemKind.EPISODE }

    fun setVolumeNormalization(level: VolumeLevel?) = audioControl.setVolumeNormalization(level)

    /** Reloads the page and waits until it is ready again; nothing is played. */
    suspend fun reloadPage(): Boolean = recovery.reloadPage()

    fun noteUserAction() = stateSync.noteUserAction()

    /** Forget the old provider's session; late page/engine events stay hidden until a new play. */
    fun resetPlayback() {
        val pausePage = bridge.ready.value && _state.value?.isPaused == false && !remoteControl && !remoteActive
        playbackReset = true
        pausedByUser = true
        lastPlay = null; lastOrder = null; lastIndex = null; lastPlayRefusable = false
        pickBeforeAd = null; pickAfterPause = null; pickAfterReload = null
        flowControl.intent = null; recovery.playingAtLoss = null; lastSong = null; lastTrackState = null
        recovery.authStalePending = false
        lastMedia = null
        audioControl.reset()
        _adPlaying.value = false; _stalled.value = false
        queueRevision.incrementAndGet()
        _state.value = null; _queue.value = null
        publish()
        resetPause?.cancel()
        // Do not call pause(): its AccountAudio route may now belong to the next provider.
        resetPause = if (pausePage) scope.launch {
            runCatching { bridge.call("player.pause", timeoutMs = 3_000) }
        } else null
    }

    override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) =
        commands.play(contextUri, trackUri, index, positionMs, order)

    override suspend fun pause() = audioControl.pauseOver(PAUSE_MS)

    /** A handoff needs local output confirmation, not a Connect pause command's reply alone. */
    suspend fun outputPausedForHandoff(): Boolean = commands.outputPausedForHandoff()

    /** The sleep timer's end: the same pause over [fadeMs], and the level back for the next play. */
    override suspend fun pauseSlowly(fadeMs: Long) = audioControl.pauseOver(fadeMs)

    override suspend fun resume() = commands.resume()

    override suspend fun seek(positionMs: Long) = commands.seek(positionMs)

    override suspend fun next() = commands.next()

    override suspend fun previous() = commands.previous()

    override suspend fun setShuffle(on: Boolean) = commands.setShuffle(on)

    /** The repeat mode chosen in an earlier run of the app: restored on the first song reported here. */
    fun restoreRepeat(mode: Repeat) = flowControl.restoreRepeat(mode)

    override suspend fun setRepeat(mode: Repeat) = flowControl.setRepeat(mode)

    override suspend fun addToQueue(uris: List<Uri>) = commands.addToQueue(uris)

    override suspend fun removeFromQueue(items: List<NowPlaying>) = commands.removeFromQueue(items)

    override suspend fun clearQueue() = commands.clearQueue()

    override suspend fun skipTo(item: NowPlaying) = commands.skipTo(item)

    override suspend fun playNext(uris: List<Uri>) = commands.playNext(uris)

    override suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) = commands.insertInQueue(uris, before)

    override suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean) = commands.moveInQueue(item, target, after)

    override suspend fun setSpeed(speed: Double) = commands.setSpeed(speed)

    override suspend fun volume(): Double = audioControl.volume()

    override suspend fun setVolume(level: Double) = audioControl.setVolume(level)

    override suspend fun setLocalMute(on: Boolean) = audioControl.setLocalMute(on)

    /** Sets the streaming quality now (when the page is up) and on every later page load. */
    suspend fun setAudioQuality(level: String) = audioControl.setAudioQuality(level)

    /** The page only mirrors a song the app plays itself, unheard (the app's Connect mirror). */
    suspend fun setMirroring(on: Boolean) = audioControl.setMirroring(on)

    /** What the page plays now: bitrate (bit/s, 0 = unknown) and codec ("audio/mp4; codecs=..."). */
    suspend fun audioInfo(expectedUri: String? = _shown.value?.item?.uri): Pair<Int, String> = audioControl.audioInfo(expectedUri)

    /** Read only the page queue, without reconciling playback from the page's player state. */
    suspend fun readQueue(): Queue? = commands.readQueue()

    /** Pulls the state once, e.g. right after the bridge is ready. */
    suspend fun refresh() = commands.refresh()

    /** Pulls the state, and the queue only when the song changed. */
    suspend fun refreshState() = commands.refreshState()

    companion object {
        const val AD_FLAG_MAX_MS = 75_000L
        const val RESTORE_WAIT_MS = 6_000L
        const val REQUEUE_WAIT_MS = 2_000L
        const val JOIN_WAIT_MS = 5_000L
        const val DEVICE_LOST_WAIT_MS = 3_000L
        const val UNLOAD_NULL_MS = 5_000L
        const val REFUSED_KINDS_MS = 120_000L
        const val REFUSED_TOLD_GAP_MS = 30_000L
        val TRANSIENT = listOf("No such device", "not ready", "page reloaded", "local player is disabled")
        val RELOADING = listOf("local player is disabled", "not ready", "page reloaded")
        const val INTENT_MAX_MS = 90_000L
        const val INTENT_REPLAY_MS = 4_000L
        const val INTENT_PLAYS = 3
        const val COMMAND_RETRIES = 3
        const val COMMAND_RETRY_MS = 700L
        const val READY_WAIT_MS = 30_000L
        const val RESTORE_ATTEMPTS = 3
        const val RESTORE_CHECK_MS = 5_000L
        const val RESTORE_GAP_MS = 1_500L
        const val MEDIA_TIMEOUT_MS = 3_000L
        const val LEVEL_TIMEOUT_MS = 3_000L
        const val SILENT_MS = 6_000L
        const val STALE_LICENCE_MS = 120_000L
        const val AUTH_RELOAD_GAP_MS = 60_000L
        const val AUTH_RELOAD_MAX_GAP_MS = 10 * 60_000L
        const val UNJOINED_WAIT_MS = 20_000L
        const val UNJOINED_RELOADS = 2
        const val UNJOINED_REPLAY_MS = 10 * 60_000L
        const val SILENT = "silent"
        const val HAVE_FUTURE_DATA = 3
        const val NETWORK_LOADING = 2

        /** True when the media element is actively loading chunks over a slow network rather than stalled silently. */
        internal fun isActivelyBuffering(readyState: Int, networkState: Int, paused: Boolean, error: String?, keyWaits: Int): Boolean =
            !paused && error == null && keyWaits <= 0 && readyState in 0 until HAVE_FUTURE_DATA && networkState == NETWORK_LOADING

        const val PRELOAD_AFTER_MS = 2_000L
        const val PAGE_LICENCES_LOGGED = 3
        const val LICENCE_REFUSALS = 3
        const val LICENCE_REFUSALS_MS = 10_000L
        const val LICENCE_SERVER_ERRORS = 3
        const val LICENCE_SERVER_ERRORS_MS = 45_000L
        val FADE_OUT_STEPS: List<Double> = (1..13).map { Math.pow(10.0, -40.0 * it / 13 / 20) } + 0.002
        const val FADE_OUT_STEP_MS = 16L
        const val SKIP_RISE_MS = 80L
        const val SKIP_HOLD_MS = 120L
        const val QUICK_SKIP_FADE_MS = 120L
        const val QUICK_SKIP_TAIL_MS = 45L
        const val QUICK_SKIP_AWAIT_GRACE_MS = 150L
        const val QUICK_SKIP_RESTORE_MAX_MS = 500L
        const val QUICK_SKIP_RESTORE_DELAY_MS = 40L
        const val SKIP_HOLD_LEVEL = 0.1
        const val LEVEL_HELD_GRACE_MS = 400L
        val FADE_STEPS = FADE_OUT_STEPS
        const val SWITCH_HOLD_MAX_MS = 12_000L
        const val SWITCH_BUFFER_MAX_MS = 8_000L
        const val SWITCH_GRACE_MS = 1_000L
        const val FADE_STEP_MS = 12L
        const val FADE_BACK_MAX_MS = 2_500L
        const val CROSSFADE_MAX_SECONDS = 12
        const val CROSSFADE_FLOOR = 0.02
        const val CROSSFADE_SILENT = 0.001
        const val CROSSFADE_FAILSAFE_MS = 6_000L
        const val CROSSFADE_IN_MS = 600L
        const val PLAY_TIMEOUT_MS = 10_000L
        const val REFUSED_WINDOW_MS = 5_000L
        const val JAM_LIST_PREFIX = "spotify:list:jam-list:"
        const val REPEAT_RESTORE_MS = 20_000L
        const val LATE_REFUSED_WINDOW_MS = 25_000L
        const val PICK_AD_MS = 8_000L
        const val AD_END_SETTLE_MS = 1_200L
        const val PICK_REPLAY_MS = 120_000L
        const val RESUME_PING_MS = 1_500L
        const val RISE_MS = 500L
        const val RISE_WAIT_MS = 4_000L
        const val PAUSE_MS = 160L
        const val NEXT_LOST_MS = 2_500L
        const val SKIP_WATCH_MS = 7_000L
        const val SKIP_REPLAY_MS = 6_000L
        const val SKIP_HELD_MAX_MS = 30_000L
        const val REFUSAL_SETTLE_MS = 600L
        const val FROZEN_RELOAD_GAP_MS = 60_000L
        const val VOLUME_CHECK_TICKS = 3
        const val STUCK_MS = 8_000L
        const val END_STUCK_MS = 1_000L
        const val MIRROR_QUALITY = "low"
        const val BUFFERING_STALL_MS = 25_000L
        const val AD_STATE_RECHECK_MS = 4_000L

        /** What a song or episode stuck at its end moves on to: the next playable item. */
        fun onwardItem(s: PlayerState, nextUp: List<NowPlaying>): NowPlaying? {
            val playable = { k: ItemKind -> k == ItemKind.TRACK || k == ItemKind.EPISODE }
            return s.next?.takeIf { playable(it.kind) } ?: nextUp.firstOrNull { playable(it.kind) }
        }

        fun onwardTarget(s: PlayerState, nextUp: List<NowPlaying>): String? = onwardItem(s, nextUp)?.uri

        internal fun sameQueueAnchor(before: NowPlaying?, after: NowPlaying?): Boolean =
            before?.uri == after?.uri && before?.uid == after?.uid

        /**
         * Why [s] looks stalled at [now], or null. A song is stalled when its clock ran past
         * its end without a new song, when it paused itself at its end with a song after it,
         * or while it buffers too long.
         */
        fun stallOf(s: PlayerState, now: Long, userPaused: Boolean): String? {
            val item = s.item ?: return null
            if (item.kind == ItemKind.AD || item.durationMs <= 0) return null
            if (s.isPaused) {
                val atEnd = s.positionMs >= item.durationMs - 2_000
                return if (atEnd && s.next != null && !userPaused) "paused at the end" else null
            }
            if (s.isBuffering) return if (now - s.timestampMs > BUFFERING_STALL_MS - STUCK_MS) "buffering" else null
            val clock = s.positionMs + ((now - s.timestampMs) * s.speed).toLong()
            return if (clock > item.durationMs + 1_500) "past the end" else null
        }

        /** No stall reason this look, yet the silent stall of [key] keeps its attempt. */
        fun silentKept(key: String?, uri: String?, still: Boolean): Boolean =
            still && uri != null && key == "$uri|$SILENT"

        /** A licence answered 401 [licence401Ago] ms ago, and the element waits for its key ([keyWaits]): the token is stale. */
        fun staleTokenStall(licence401Ago: Long, keyWaits: Int): Boolean =
            keyWaits > 0 && licence401Ago in 0..STALE_LICENCE_MS

        /** The gap before reload number [n] for a stale token: 1 min, doubled each time, at most [AUTH_RELOAD_MAX_GAP_MS]. */
        fun authReloadGap(n: Int): Long =
            (AUTH_RELOAD_GAP_MS shl (n - 1).coerceIn(0, 10)).coerceAtMost(AUTH_RELOAD_MAX_GAP_MS)
    }
}
