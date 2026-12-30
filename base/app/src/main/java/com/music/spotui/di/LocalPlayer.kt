package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.automix.MixPlan
import app.myspoti.host.android.AppLog
import com.music.spotui.automix.AutoMix
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.extensions.Extensions

/**
 * The local player: extension streams, device audio files, and offline downloads routed through
 * the AutoMix and DSP engine. While active, the account player is paused or runs unheard as the
 * listen-sync mirror, and [SongPlayer] routes playback controls here.
 */
object LocalPlayer {
    /** Local playback is the current audio source. */
    val active = mutableStateOf(false)

    /** Where the local queue originates (Local Files, Downloaded, album key, etc.). */
    var localBrowseKey by mutableStateOf<String?>(null)
        private set

    enum class MixState { PREPARING, READY, PREROLL, MIXING, RESTORING }

    /**
     * A planned or running mix as the player screens render it. Times are in ms: outgoing window
     * ([exitMs] to [endMs]) and incoming window ([entryMs] to [resumeMs]).
     */
    @Immutable
    data class MixCue(
        val exitMs: Long,
        val endMs: Long,
        val entryMs: Long,
        val resumeMs: Long,
        val style: MixPlan.Style,
        /** True once the incoming deck has taken over and the mix is audible. */
        val mixing: Boolean,
        /** True when triggered by Next rather than at the track's natural outro. */
        val skip: Boolean,
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private val dsp: LocalPlayerDspChain = LocalPlayerDspChain(
        mainHandler = mainHandler,
        currentTrack = ::current,
        mainPlayer = { decks.exo },
        activePlayers = { decks.activePlayers() },
        onApplyPlayback = ::applyPlayback,
        log = ::log,
    )

    /** Audio renderers with the DSP chain; exposed internally for audio-sink unit tests. */
    @OptIn(UnstableApi::class)
    internal object Renderers : LocalPlayerAudioRenderers(dsp::recordSegueStage)

    @OptIn(UnstableApi::class)
    private val decks: LocalPlayerDecks = LocalPlayerDecks(
        mainHandler = mainHandler,
        dsp = dsp,
        defaultRenderers = { Renderers },
        isActive = { active.value },
        currentTrack = ::current,
        trackAt = { queue.trackAt(it) },
        repeatMode = { repeatPolicy.repeat },
        createMediaSourceFactory = { sourceRouter.createMediaSourceFactory() },
        buildMediaItem = { sourceRouter.buildMediaItem(it) },
        createMainListener = ::listenerFor,
        onMainCreated = { setRepeatMode(SongPlayer.repeatMode.value) },
        onDeckTookOver = { d ->
            if (repeatPolicy.skipHidden(d, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)) return@LocalPlayerDecks
            sourceRouter.prefetchNext(d)
            queue.continueIfLast(d)
            publish()
        },
        onMixTick = { autoMixEngine.mixTick(it) },
        onMixTickDelay = { autoMixEngine.mixTickDelay(it) },
        onClearPlanned = { autoMixPlanner.clearPlanned() },
        onRecordDeckFailure = { autoMixPlanner.recordDeckFailure() },
        onUpdateCue = { autoMixPlanner.updateCue(decks.exo, decks.mix) },
        log = ::log,
    )

    private val autoMixPlanner: LocalPlayerAutoMixPlanner = LocalPlayerAutoMixPlanner(
        mainHandler = mainHandler,
        dsp = dsp,
        isActive = { active.value },
        mainPlayer = { decks.exo },
        trackAt = { queue.trackAt(it) },
        listUri = { queue.listUri },
        albumOrderSource = { queue.albumOrderSource() },
        spotifyIdOf = ::spotifyIdOf,
        onAnalysisArrived = { if (decks.exo?.isPlaying == true) decks.rescheduleTickNow() },
    )

    private val autoMixEngine: LocalPlayerAutoMixEngine = LocalPlayerAutoMixEngine(
        dsp = dsp,
        decks = decks,
        planner = autoMixPlanner,
        trackAt = { queue.trackAt(it) },
        repeatMode = { repeatPolicy.repeat },
    )

    private val sourceRouter: LocalPlayerSourceRouter = LocalPlayerSourceRouter(
        mainHandler = mainHandler,
        isActive = { active.value },
        mainPlayer = { decks.exo },
        hasOutgoing = { decks.outgoing != null },
        currentTrack = ::current,
        trackSnapshot = { queue.snapshot() },
        trackAt = { queue.trackAt(it) },
        repeatMode = { repeatPolicy.repeat },
        durationMs = ::duration,
        positionMs = ::position,
        onEndFade = { decks.endFade() },
        onAutoMixSettingsChanged = ::autoMixSettingsChanged,
        onSwapTrack = { p, i, t -> queue.swap(p, i, t) },
        onDropTrack = { p, i -> queue.dropAt(p, i) },
        onShiftNoFadeFor = { droppedBefore -> if (decks.noFadeFor >= 0) decks.noFadeFor -= droppedBefore },
        onContinueIfLast = { queue.continueIfLast(it) },
        onPublish = ::publish,
        log = ::log,
    )

    private val queue: LocalPlayerQueue = LocalPlayerQueue(
        ioScope = sourceRouter.ioScope,
        isActive = { active.value },
        mainPlayer = { decks.exo },
        repeatMode = { repeatPolicy.repeat },
        buildMediaItem = { sourceRouter.buildMediaItem(it) },
        spotifyIdOf = ::spotifyIdOf,
        onEndFade = { decks.endFade() },
        onCancelOnce = { repeatPolicy.cancelOnce(it) },
        onPrefetchNext = { sourceRouter.prefetchNext(it) },
        onPublish = ::publish,
        log = ::log,
    )

    private val repeatPolicy: LocalPlayerRepeatPolicy = LocalPlayerRepeatPolicy(
        isActive = { active.value },
        mainPlayer = { decks.exo },
        currentTrack = ::current,
        trackAt = { queue.trackAt(it) },
        trackCount = { queue.size },
        spotifyIdOf = ::spotifyIdOf,
        onEndFade = { decks.endFade() },
        onNext = ::next,
        onContinueIfLast = { queue.continueIfLast(it) },
        onPrefetchNext = { sourceRouter.prefetchNext(it) },
        onAtEnd = { queue.atEnd(it) },
        log = ::log,
    )

    /** Display name of the current playback context (list name or active song radio). */
    val contextName: String get() = queue.contextName
    /** Catalog context URI (empty for Local Files, Downloaded, and song radio). */
    val contextUri: String get() = queue.contextUri
    /** True when local playback is active and owns Android audio focus. */
    val holdsFocus: Boolean get() = active.value && dsp.managesAudioFocus
    val shuffled: Boolean get() = queue.shuffled
    /** Planned or running AutoMix cue for UI visuals; null when none applies. */
    val mixCue: State<MixCue?> get() = autoMixPlanner.mixCue

    private var lastNextAtMs = 0L
    private var lastRestartAtMs = 0L

    /** Builds a configured [ExoPlayer] deck; exposed internally for audio-sink unit tests. */
    internal fun build(main: Boolean, deck: Boolean = false): ExoPlayer =
        decks.buildPlayer(main = main, deck = deck)

    // ── DSP, Focus, Rate & Source Policy Facade ──

    fun setMirrorFocus(on: Boolean) = dsp.setMirrorFocus(on)
    internal fun refreshAudioFocus() = dsp.refreshAudioFocus()
    fun refreshVolumeNormalization() = dsp.refreshVolumeNormalization()
    fun applyOffload() = decks.applyOffload()
    fun crossfadeChanged() = decks.crossfadeChanged()
    fun setEpisodeSpeed(value: Float?) = dsp.setEpisodeSpeed(value)
    fun rate(): Float = dsp.rate()
    fun pitch(speed: Float = rate()): Float = dsp.pitch(speed)
    fun prefetchSettingsChanged() = sourceRouter.prefetchSettingsChanged()
    fun networkPolicyChanged() = sourceRouter.networkPolicyChanged()
    fun sourcesChanged() = sourceRouter.sourcesChanged()
    fun reopen(): Boolean = sourceRouter.reopen()
    fun streamingPolicyChanged() = sourceRouter.streamingPolicyChanged()
    fun downloadsDeleted(gone: Map<String, SongsModel>) = sourceRouter.downloadsDeleted(gone)

    /** Reapplies playback speed, pitch, silence skipping, and AutoMix duration bounds. */
    fun applyPlayback() {
        decks.exo?.let { dsp.tune(it) }
        decks.outgoing?.let { dsp.tune(it) }
        autoMixEngine.resetLastSpeed()
        log("speed ${rate()}×, pitch ${pitch()}×, skip silences ${if (EqualizerPref.skipSilence) "on" else "off"}")
        autoMixSettingsChanged()
    }

    // ── Session Lifecycle ──

    /**
     * Starts local playback of [list] at [index]. [startMs] resumes mid-track, [continues] enables
     * song-radio autoplay after the last track, and [paused] loads without starting playback.
     */
    fun play(
        list: List<LocalTrack>,
        index: Int,
        shuffle: Boolean = false,
        context: String? = null,
        contextUri: String = "",
        startMs: Long = 0L,
        continues: Boolean = false,
        paused: Boolean = false,
        keepMixedQueue: Boolean = false,
        browseKey: String? = null,
    ) {
        if (!keepMixedQueue) MixedPlaylistQueue.clear()
        if (list.isEmpty()) return
        val shown = SongPlayer.nowPlaying.value.uri.substringAfterLast(':')
        val picked = list.getOrNull(index.coerceIn(0, list.lastIndex))?.let(::spotifyIdOf).orEmpty()
        if (SongPlayer.repeatMode.value == LocalRepeat.ONCE && (picked.isBlank() || picked != shown)) {
            log("repeat once: cancelled (another song picked), back to off")
            SongPlayer.setRepeatMode(LocalRepeat.OFF)
        }
        SongPlayer.pauseEngineForLocal()
        YtmDownloadRadio.clear()
        sourceRouter.resetRadioRetries()
        decks.noFadeFor = -1
        val prepared = queue.prepareSession(list, index, shuffle, context, contextUri, continues)
        localBrowseKey = browseKey
        active.value = true
        decks.endFade()
        val p = decks.ensureMainPlayer { build(main = true, deck = false) }
        p.shuffleModeEnabled = false
        repeatPolicy.resetForNewSession(p)
        if (paused) p.pause()
        val built = SystemClock.elapsedRealtime()
        p.setMediaItems(prepared.order.map(sourceRouter::buildMediaItem), prepared.startIndex, startMs.coerceAtLeast(0L))
        val took = SystemClock.elapsedRealtime() - built
        if (took >= 50) log("setMediaItems: ${prepared.order.size} songs in $took ms")
        p.prepare()
        if (shuffle && !prepared.shuffledWhole) setShuffle(true)
        if (!paused) p.play()
        queue.continueIfLast(p)
    }

    /** Stops local playback, clears the local queue, and hands back to [SongPlayer]. */
    fun stop() {
        if (!active.value) return
        CastPlayback.stop(back = false)
        decks.endFade()
        LocalQueuePrefetch.reset(clearHeads = true)
        active.value = false
        AutoMix.cancelRequests()
        SongPlayer.unmuteMirror()
        YtmDownloadRadio.clear()
        sourceRouter.clearSessionState()
        decks.stopAndClearMain()
        queue.clearAll()
        SongPlayer.restoreEngineQueue()
    }

    // ── AutoMix & Crossfade Facade ──

    fun autoMixChanged(on: Boolean) = decks.autoMixChanged(on)
    fun autoMixSettingsChanged() = autoMixEngine.autoMixSettingsChanged()
    fun autoMixEqChanged() = decks.autoMixEqChanged()
    fun autoMixState(): String = autoMixEngine.autoMixState()
    fun mixPulse(): Float = autoMixPlanner.mixPulse(decks.exo, decks.mix)
    fun fadeProgress(): Float = decks.fadeProgress()
    fun fadeOutPosition(): Long = decks.fadeOutPosition()

    // ── Transport Controls ──

    /** Resumes playback, re-preparing an idle player that previously stopped on an error. */
    fun resume() {
        if (CastPlayback.active) {
            CastPlayback.play()
            return
        }
        val p = decks.exo ?: return
        if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) {
            log("resume after an error: preparing again")
            p.prepare()
        }
        p.play()
    }

    /** Applies sleep-timer attenuation while no crossfade or AutoMix owns output gain. */
    fun setGain(gain: Float) = decks.setGain(gain)

    fun pause() {
        if (CastPlayback.active) CastPlayback.pause() else decks.exo?.pause()
    }

    fun next() {
        val now = SystemClock.elapsedRealtime()
        val rapid = now - lastNextAtMs < 1_500L
        lastNextAtMs = now
        if (decks.outgoing != null && fadeProgress() < 0.5f) {
            Extensions.skipAsked("forward")
            log("skip during the crossfade: the song coming in plays")
            decks.endFade()
            return
        }
        if (!rapid && autoMixEngine.mixOnSkip()) {
            repeatPolicy.cancelOnce("next")
            Extensions.skipAsked("forward")
            return
        }
        decks.endFade()
        repeatPolicy.cancelOnce("next")
        decks.exo?.let {
            when {
                it.hasNextMediaItem() -> {
                    lastRestartAtMs = 0L
                    Extensions.skipAsked("forward")
                    it.seekToNextMediaItem()
                }
                repeatPolicy.repeat == LocalRepeat.ALL -> {
                    lastRestartAtMs = 0L
                    Extensions.skipAsked("forward")
                    it.seekTo(0, 0L)
                }
                queue.atEnd(it) -> {
                    lastRestartAtMs = 0L
                    Extensions.skipAsked("forward")
                }
            }
        }
    }

    fun previous() {
        decks.endFade()
        repeatPolicy.cancelOnce("previous")
        decks.exo?.let {
            val now = SystemClock.elapsedRealtime()
            val canStepBack = it.hasPreviousMediaItem()
            val recentRestart = now - lastRestartAtMs <= 3_000L
            if (canStepBack && (position() <= 3_000L || recentRestart)) {
                lastRestartAtMs = 0L
                Extensions.skipAsked("backward")
                it.seekToPreviousMediaItem()
            } else {
                lastRestartAtMs = now
                seekTo(0L)
            }
        }
    }

    /** Moves directly to the previous item regardless of current playback position. */
    fun previousItem() {
        decks.endFade()
        repeatPolicy.cancelOnce("previous")
        decks.exo?.let {
            if (it.hasPreviousMediaItem()) {
                Extensions.skipAsked("backward")
                it.seekToPreviousMediaItem()
            }
        }
    }

    fun seekTo(ms: Long) {
        decks.endFade()
        decks.exo?.let { p ->
            if (CrossfadeRamp.shouldStart(CrossfadePref.seconds, duration(), ms)) {
                decks.noFadeFor = p.currentMediaItemIndex
            }
            if (CastPlayback.active) {
                CastPlayback.seek(ms)
                p.seekTo(ms)
                return
            }
            val known = knownLength()
            if (LocalRepeat.seekEnds(ms, known) && repeatPolicy.playAgain(p, seekAt = ms)) return
            val to = LocalRepeat.seekTarget(ms, known)
            if (to != ms) log("seek to $ms ms kept within the audio's $known ms")
            p.seekTo(to)
            if (p.isPlaying) decks.rescheduleTickNow()
        }
    }

    // ── Queue & Repeat Facade ──

    fun neighbourIds(): Pair<String, String> = queue.neighbourIds()
    fun setShuffle(on: Boolean) = queue.setShuffle(on)
    fun upcoming(): List<Pair<Int, LocalTrack>> = queue.upcoming()
    fun queuedCount(): Int = queue.queuedCount()
    fun queuedTracks(): List<LocalTrack> = queue.queuedTracks()
    fun fromQueue(): Boolean = queue.fromQueue()
    fun skipTo(index: Int) = queue.skipTo(index)
    fun moveBeside(from: Int, target: Int, after: Boolean) = queue.moveBeside(from, target, after)
    fun moveIntoQueue(from: Int, target: Int?, after: Boolean) = queue.moveIntoQueue(from, target, after)
    fun enqueue(t: LocalTrack, next: Boolean) = queue.enqueue(t, next)
    fun enqueueAll(list: List<LocalTrack>, next: Boolean) = queue.enqueueAll(list, next)
    fun clearQueued() = queue.clearQueued()
    fun remove(index: Int) = queue.remove(index)
    fun listGrew(uri: String, songs: List<LocalTrack>) = queue.listGrew(uri, songs)
    fun setRepeatMode(mode: Int) = repeatPolicy.setRepeatMode(mode)
    fun repeatsCurrent(): Boolean = repeatPolicy.repeatsCurrent()
    fun spotifyIdOf(t: LocalTrack): String = sourceRouter.spotifyIdOf(t)

    // ── Playback State & Diagnostics ──

    fun isPlaying(): Boolean = if (CastPlayback.active) CastPlayback.isPlaying() else decks.exo?.isPlaying == true
    fun isBuffering(): Boolean = if (CastPlayback.active) CastPlayback.isBuffering() else decks.exo?.playbackState == Player.STATE_BUFFERING
    fun playWhenReady(): Boolean = if (CastPlayback.active) CastPlayback.playWhenReady() else decks.exo?.playWhenReady == true
    fun playbackState(): String = if (CastPlayback.active) CastPlayback.state() else decks.exo?.let { stateName(it.playbackState) } ?: "none"
    fun position(): Long = if (CastPlayback.active) CastPlayback.position() else decks.exo?.currentPosition ?: 0L
    fun duration(): Long = decks.exo?.duration?.takeIf { it > 0 } ?: current()?.durationMs ?: 0L
    @OptIn(UnstableApi::class)
    fun audioFormat(): Format? = if (CastPlayback.active) null else decks.exo?.audioFormat
    fun knownLength(): Long? = if (CastPlayback.active) null else decks.exo?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }
    fun bufferedAheadMs(): Long? = if (CastPlayback.active) null else decks.exo?.let { (it.bufferedPosition - it.currentPosition).coerceAtLeast(0L) }
    fun currentTracks(): Tracks? = if (CastPlayback.active) null else decks.exo?.currentTracks
    @OptIn(UnstableApi::class)
    fun currentManifest(): Any? = if (CastPlayback.active) null else decks.exo?.currentManifest
    fun bufferedPositionMs(): Long? = if (CastPlayback.active) null else decks.exo?.bufferedPosition
    fun current(): LocalTrack? = queue.current()
    fun describe(): String = sourceRouter.describe(current(), decks.exo, playbackState())

    fun streamTitle(): String? {
        val player = decks.exo?.takeIf { !CastPlayback.active } ?: return null
        val announced = player.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
        val own = player.currentMediaItem?.mediaMetadata?.title?.toString()
        return announced?.takeIf { it != own }
    }

    // ── Cast Coordination ──

    internal fun castStarted() {
        val p = decks.exo ?: return
        decks.endFade()
        LocalQueuePrefetch.cancel()
        val at = p.currentPosition
        val playing = p.playWhenReady
        p.pause()
        p.stop()
        log("casting from ${at / 1000} s")
        CastPlayback.follow(current(), at, playing)
        publish()
    }

    internal fun castEnded(atMs: Long, playing: Boolean) {
        val p = decks.exo ?: return
        if (!active.value || p.mediaItemCount == 0) return
        log("back from casting at ${atMs / 1000} s")
        p.seekTo(atMs.coerceAtLeast(0))
        p.prepare()
        p.playWhenReady = playing
        publish()
    }

    internal fun castFinished() = repeatPolicy.castFinished()
    internal fun castChanged() = publish()

    // ── Main ExoPlayer Listener & State Publishing ──

    private fun listenerFor(p: ExoPlayer): Player.Listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val spd = rate()
            if (decks.exo === p && decks.mix == null && (p.playbackParameters.speed != spd || p.playbackParameters.pitch != pitch(spd))) {
                dsp.tune(p)
            }
            publish()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) =
            decks.onMainAudioSessionIdChanged(p, audioSessionId)

        override fun onPlaybackStateChanged(state: Int) {
            log("state ${stateName(state)} at ${p.currentPosition} ms, item ${p.currentMediaItemIndex + 1}/${p.mediaItemCount}")
            if (CastPlayback.active && state != Player.STATE_IDLE) {
                p.stop()
                return
            }
            if (state == Player.STATE_BUFFERING) LocalQueuePrefetch.cancel()
            if (state == Player.STATE_READY) {
                sourceRouter.checkLength(p, current())
                if (p.isPlaying) sourceRouter.prefetchNext(p)
            }
            val station = current()?.takeIf { it.isRadio }
            if (state == Player.STATE_ENDED && station != null) {
                sourceRouter.reconnectRadio(p, station)
                return
            }
            if (state == Player.STATE_ENDED && !repeatPolicy.playAgain(p)) queue.atEnd(p)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            log("playWhenReady $playWhenReady (${PLAY_WHEN_READY_REASONS.getOrElse(reason - 1) { "reason $reason" }})")
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && repeatPolicy.playAgain(p)) return
            decks.outgoing?.playWhenReady = playWhenReady
            if (!playWhenReady) {
                if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) YtmDownloadRadio.pause()
                autoMixEngine.mixPaused()
                if (decks.exo === p) dsp.offload(p)
            }
            if (playWhenReady && CastPlayback.active) {
                p.pause()
                CastPlayback.play()
            }
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                autoMixEngine.mixMoved()
                return
            }
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
            log("moved by the player from ${old.positionMs} to ${new.positionMs} ms (reason $reason), item ${new.mediaItemIndex + 1}")
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = repeatPolicy.applyRepeat(p)

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            log("isPlaying $isPlaying at ${p.currentPosition} ms")
            if (isPlaying) {
                sourceRouter.notePlayed()
                decks.runTick()
                sourceRouter.prefetchNext(p)
            }
            sourceRouter.onPlayingChanged(isPlaying, current()?.isRadio == true)
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) =
            log("suppressed: ${if (reason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) "no" else "reason $reason"}")

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!decks.startingFade) decks.endFade()
            if (decks.exo === p && mediaItem != null) dsp.offload(p, trackBoundary = true)
            autoMixPlanner.resetForTransition()
            repeatPolicy.applyRepeat(p)
            if (p.currentMediaItemIndex != decks.noFadeFor) decks.noFadeFor = -1
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && repeatPolicy.wentPastRepeat(p, p.previousMediaItemIndex)) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                repeatPolicy.startsAtZero(p)
            }
            if (repeatPolicy.skipHidden(p, reason)) return
            sourceRouter.prefetchNext(p)
            queue.continueIfLast(p)
        }

        override fun onPlayerError(error: PlaybackException) = sourceRouter.onPlayerError(p, error)
    }

    private fun publish() {
        if (!active.value || queue.arranging) return
        val t = current() ?: return
        queue.markDequeued(t, decks.exo?.currentMediaItemIndex)
        if (CastPlayback.active) CastPlayback.follow(t, decks.exo?.currentPosition ?: 0L)
        SongPlayer.onLocalState(t, playWhenReady(), position(), duration())
        SongPlayer.onLocalQueue(t, upcoming(), queuedCount())
        AccountSync.localQueueChanged()
        autoMixPlanner.updateCue(decks.exo, decks.mix)
    }

    private fun log(line: String) {
        AppLog.d("local: $line")
    }

    private fun stateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "idle"
        Player.STATE_BUFFERING -> "buffering"
        Player.STATE_READY -> "ready"
        Player.STATE_ENDED -> "ended"
        else -> "state $state"
    }

    /** Labels for [Player.PLAY_WHEN_READY_CHANGE_REASON_*] starting at 1. */
    private val PLAY_WHEN_READY_REASONS = listOf(
        "asked",
        "audio focus lost",
        "audio becoming noisy",
        "remote",
        "end of item",
        "suppressed too long",
    )
}
