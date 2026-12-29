package com.music.spotui.di

import android.os.Handler
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.myspoti.automix.DurationBounds
import app.myspoti.automix.MixPlan
import app.myspoti.automix.segue.LaneCurve
import app.myspoti.automix.segue.LaneSide
import app.myspoti.automix.segue.SegueFormat
import app.myspoti.automix.segue.Target
import com.music.spotui.automix.AutoMix
import com.music.spotui.automix.DeckEq
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.DataSaver
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.CrossfadePref
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

/**
 * Runtime state for a dual-deck AutoMix transition (prepared incoming deck, phase-locked loop
 * metrics, outgoing deck handoff, stall recovery, and tempo restoration).
 */
internal class LocalMixRun(
    var plan: MixPlan,
    val toIndex: Int,
    val toId: String,
    val deck: ExoPlayer,
    var eq: DeckEq?,
    /** Incoming deck start position in ms: entry point minus the muted run-up. */
    var startMs: Long,
    /** True when triggered by Next rather than a natural end-of-track cue. */
    val skip: Boolean = false,
) {
    /** Immutable initial cue and source-timeline bounds; recovery fades consume this same window. */
    val initialExitA: Double = plan.exitA
    val initialDurationBounds: DurationBounds = AutoMix.settings().durationBounds
    val createdAt: Long = SystemClock.uptimeMillis()

    /** Run-up duration in outgoing track ms (bounded by audio available before entryB). */
    val runUpA: Double
        get() = (plan.entryB * 1000 - startMs) / plan.speedB

    var firstLocked = false
    var moves = 0
    var startedAt = 0L
    var lastTickAt = 0L

    /** Cumulative incoming-deck position shift caused by PLL nudges since run-up start (ms of B). */
    var corrected = 0.0
    var state = LocalPlayer.MixState.PREPARING
    var a: ExoPlayer? = null
    var eqA: DeckEq? = null
    var lastSpeed = 0f
    var lastSpeedA = 0f
    val errors = ArrayDeque<Double>()
    var locked = false
    var worstMs = 0.0
    var loggedAt = 0L
    var bufferedHold = false
    var recoveryAbort = false
    var recoveryGainA = 1f
    var recoveryStartedAt = 0L

    /** True once a segue plan's outgoing lanes are armed and deck B's gain is raised. */
    var go = false
    private var incomingLevel: LaneCurve? = null

    /** Incoming track gain for a segue data plan at normalized window progress [x]. */
    fun segueGainB(x: Double): Double {
        val p = plan.segue ?: return 1.0
        val c = incomingLevel ?: p.lanes.firstOrNull {
            it.side == LaneSide.INCOMING && it.target == Target.LEVEL
        }?.let(::LaneCurve)?.also { incomingLevel = it } ?: return 1.0
        val u = x * SegueFormat.T_MAX
        return if (c.isNull(u)) 0.0 else 10.0.pow(c.value(u) / 20.0)
    }

    /** Outgoing track speed factor last applied by glide (1.0 before glide begins). */
    var glide = 1.0

    /** Incoming track speed factor at the moment A ended; restoration interpolates from here to 1.0. */
    var endFactor = 1.0
    var restoreStartedAt = 0L

    /**
     * Outgoing track speed factor at [x]: stays 1.0 until hand-over, then glides toward 1 / speedB
     * so B exits the mix near its natural tempo while A absorbs the tempo change on its way out.
     */
    fun glideA(x: Double): Double {
        val p = plan
        if (!p.synced || p.ramped || abs(p.speedB - 1) < 1e-4) return 1.0
        if (p.style == MixPlan.Style.CUT && p.restoreSec == 0.0) return 1.0
        val from = if (p.style == MixPlan.Style.CUT) 0.0 else p.swapAt.coerceIn(0.0, 0.9)
        val t = ((x - from) / (1 - from)).coerceIn(0.0, 1.0)
        return 1 + (1 / p.speedB - 1) * (t * t * (3 - 2 * t))
    }

    /** Normalized mix progress derived from outgoing player A's position (1.0 once A has ended). */
    fun progress(): Double = a?.let {
        if (it.playbackState == Player.STATE_ENDED || it.playbackState == Player.STATE_IDLE) 1.0
        else plan.progressAt(it.currentPosition / 1000.0)
    } ?: 1.0
}

/**
 * Owns dual-deck [ExoPlayer] lifecycle (main deck, outgoing crossfade/AutoMix deck, preloading
 * decks), deck switching/focus handoff, crossfade execution, and the main-thread tick loop.
 */
@OptIn(UnstableApi::class)
internal class LocalPlayerDecks(
    private val mainHandler: Handler,
    private val dsp: LocalPlayerDspChain,
    private val defaultRenderers: () -> DefaultRenderersFactory,
    private val isActive: () -> Boolean,
    private val currentTrack: () -> LocalTrack?,
    private val trackAt: (Int) -> LocalTrack?,
    private val repeatMode: () -> Int,
    private val createMediaSourceFactory: () -> DefaultMediaSourceFactory,
    private val buildMediaItem: (LocalTrack) -> MediaItem,
    private val createMainListener: (ExoPlayer) -> Player.Listener,
    private val onMainCreated: (ExoPlayer) -> Unit,
    private val onDeckTookOver: (ExoPlayer) -> Unit,
    private val onMixTick: (ExoPlayer) -> Boolean,
    private val onMixTickDelay: (ExoPlayer) -> Long,
    private val onClearPlanned: () -> Unit,
    private val onRecordDeckFailure: () -> Unit,
    private val onUpdateCue: () -> Unit,
    private val log: (String) -> Unit,
) {
    var exo: ExoPlayer? = null
        private set

    var outgoing: ExoPlayer? = null
        private set

    /** The main player's listener; transfers to the incoming deck during AutoMix [takeOver]. */
    private var mainListener: Player.Listener? = null

    /** The main player's DynamicsProcessing EQ (swapped with the incoming deck on [takeOver]). */
    var deckEq: DeckEq? = null
        private set

    var mix: LocalMixRun? = null

    private var fadeMs = 0L
    var startingFade: Boolean = false
        private set
    private var preparingFade = false
    private var pendingFade: ExoPlayer? = null
    private var pendingFadeTimeout: Runnable? = null

    /** Queue index whose end must not crossfade (user sought into tail or second stream failed). */
    var noFadeFor: Int = -1

    private val tick: Runnable = object : Runnable {
        override fun run() {
            mainHandler.removeCallbacks(this)
            val p = exo ?: return
            if (outgoing != null && mix == null) {
                val t = CrossfadeRamp.progress(p.currentPosition, fadeMs)
                dsp.setMixVolume(p, CrossfadeRamp.incomingGain(t))
                outgoing?.let { dsp.setMixVolume(it, CrossfadeRamp.outgoingGain(t)) }
                if (t >= 1f) endFade() else mainHandler.postDelayed(this, 40L)
                return
            }
            if (mix != null || (AutoMix.on && !CastPlayback.active)) {
                if (onMixTick(p)) mainHandler.postDelayed(this, onMixTickDelay(p))
                return
            }
            if (!p.isPlaying) return
            val length = p.duration.takeIf { it > 0 } ?: 0L
            if (!preparingFade && p.currentMediaItemIndex != noFadeFor && canFade(p) &&
                CrossfadeRamp.shouldStart(CrossfadePref.seconds, length, p.currentPosition)
            ) {
                beginFade(p)
            }
            CrossfadeRamp.nextLookMs(CrossfadePref.seconds, length, p.currentPosition, p.playbackParameters.speed)
                ?.let { mainHandler.postDelayed(this, it) }
        }
    }

    fun buildPlayer(main: Boolean, deck: Boolean = false): ExoPlayer {
        val renderers = if (deck || AutoMix.on) dsp.deckRenderers else defaultRenderers()
        dsp.clearPendingSegueStage()
        return ExoPlayer.Builder(Graph.app, renderers)
            // Secondary crossfade/AutoMix decks do not own audio focus or becoming-noisy handling.
            .setAudioAttributes(dsp.audioAttributes, main && dsp.managesAudioFocus)
            .setHandleAudioBecomingNoisy(main)
            .setMediaSourceFactory(createMediaSourceFactory())
            .build()
            .also { p -> dsp.attachVolumeState(p) }
            .also { p -> dsp.tune(p, currentTrack()) }
            .also { p -> dsp.bindLastSegueStage(p) }
    }

    fun ensureMainPlayer(createPlayer: () -> ExoPlayer = { buildPlayer(main = true, deck = false) }): ExoPlayer =
        exo ?: createPlayer().also { p ->
            mainListener = createMainListener(p).also(p::addListener)
            exo = p
            deckEq = if (AutoMix.on && AutoMix.djEq) DeckEq.attach(p.audioSessionId) else null
            onMainCreated(p)
        }

    fun activePlayers(): List<ExoPlayer> = listOfNotNull(exo, outgoing, mix?.deck).distinct()

    fun stopAndClearMain() {
        exo?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    fun runTick() {
        tick.run()
    }

    fun rescheduleTickNow() {
        mainHandler.removeCallbacks(tick)
        mainHandler.post(tick)
    }

    fun applyOffload() {
        mainHandler.post {
            exo?.let { dsp.offload(it) }
            outgoing?.let { dsp.offload(it) }
        }
    }

    fun crossfadeChanged() {
        applyOffload()
        mainHandler.post {
            if (exo?.isPlaying == true) rescheduleTickNow()
        }
    }

    fun setGain(gain: Float) {
        if (outgoing == null && mix == null) {
            exo?.let { dsp.setMixVolume(it, gain) }
        }
    }

    fun onMainAudioSessionIdChanged(player: ExoPlayer, audioSessionId: Int) {
        if (exo !== player || !AutoMix.on || !AutoMix.djEq) return
        deckEq?.release()
        deckEq = DeckEq.attach(audioSessionId)
        mix?.takeIf { it.deck === player }?.eq = deckEq
    }

    /** Prepares an incoming AutoMix deck at its pre-roll start point and attaches readiness listeners. */
    fun prepareMixDeck(
        p: ExoPlayer,
        next: Int,
        nextId: String,
        plan: MixPlan,
        skip: Boolean = false,
    ) {
        val t = trackAt(next) ?: return
        val deck = buildPlayer(main = false, deck = true)
        dsp.setMixVolume(deck, 0f)
        deck.skipSilenceEnabled = false
        deck.playbackParameters = dsp.mixParameters((plan.speedBStart * dsp.rate()).toFloat())
        val runUpMs = if (skip) LocalPlayerAutoMixEngine.SKIP_RUN_UP_MS else LocalPlayerAutoMixEngine.RUN_UP_MS
        val runUpB = minOf(plan.entryB * 1000, runUpMs * plan.speedB)
        val start = (plan.entryB * 1000 - runUpB).toLong().coerceAtLeast(0L)
        // Segue data plans automate inside the audio processor chain, without session-level DeckEq.
        val eq = if (plan.segue == null && AutoMix.djEq) DeckEq.attach(deck.audioSessionId) else null
        val run = LocalMixRun(plan, next, nextId, deck, eq, start, skip)
        plan.segue?.let { dsp.segueStageOf(deck)?.arm(it, LaneSide.INCOMING) }
        run.eq?.set(MixPlan.KILL, 0.0)
        run.lastSpeed = deck.playbackParameters.speed
        run.a = p
        run.eqA = deckEq
        mix = run
        deck.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (mix !== run || run.state >= LocalPlayer.MixState.MIXING || !AutoMix.djEq || run.plan.segue != null) return
                run.eq?.release()
                run.eq = DeckEq.attach(audioSessionId)
                run.eq?.set(MixPlan.KILL, 0.0)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (mix === run && state == Player.STATE_READY && run.state == LocalPlayer.MixState.PREPARING) {
                    run.state = LocalPlayer.MixState.READY
                    AutoMix.journal("deck ready on ${t.title} at $start ms")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (mix === run && run.state < LocalPlayer.MixState.MIXING) {
                    cancelMix("deck error ${error.errorCodeName}")
                }
            }
        })
        deck.setMediaItem(buildMediaItem(t), start)
        deck.prepare()
        AutoMix.journal("deck preparing ${t.title} from $start ms")
    }

    /**
     * Promotes the prepared AutoMix deck to main player (copying surrounding queue items, moving
     * the main listener and audio focus) while demoting the previous main player to outgoing.
     */
    fun takeOver(run: LocalMixRun, a: ExoPlayer) {
        val d = run.deck
        if (!d.isPlaying || d.playbackState != Player.STATE_READY) return
        if (run.toIndex !in 0 until a.mediaItemCount || a.getMediaItemAt(run.toIndex).mediaId != run.toId) {
            cancelMix("the queue moved")
            return
        }
        val err = run.errors.lastOrNull() ?: 0.0
        val items = (0 until a.mediaItemCount).map(a::getMediaItemAt)
        if (run.toIndex > 0) d.addMediaItems(0, items.subList(0, run.toIndex))
        if (run.toIndex + 1 < items.size) d.addMediaItems(items.subList(run.toIndex + 1, items.size))
        d.repeatMode = a.repeatMode
        d.shuffleModeEnabled = false
        mainListener?.let(a::removeListener)
        // Strip the outgoing player down to its single track so it stops cleanly at its own end.
        val own = a.currentMediaItemIndex
        if (own + 1 < a.mediaItemCount) a.removeMediaItems(own + 1, a.mediaItemCount)
        if (own > 0) a.removeMediaItems(0, own)
        a.repeatMode = Player.REPEAT_MODE_OFF
        // Relinquish focus on A before claiming it on D so A does not pause during the swap.
        a.setAudioAttributes(dsp.audioAttributes, false)
        a.setHandleAudioBecomingNoisy(false)
        d.setAudioAttributes(dsp.audioAttributes, dsp.managesAudioFocus)
        d.setHandleAudioBecomingNoisy(true)
        mainListener = createMainListener(d).also(d::addListener)
        exo = d
        outgoing = a
        run.eqA = deckEq
        deckEq = run.eq ?: if (run.plan.segue != null && AutoMix.djEq) DeckEq.attach(d.audioSessionId) else null
        run.state = LocalPlayer.MixState.MIXING
        val startSpeed = (run.plan.speedBAt(a.currentPosition / 1000.0) * dsp.rate()).toFloat()
        d.playbackParameters = dsp.mixParameters(startSpeed)
        run.lastSpeed = startSpeed
        SongPlayer.onLocalFade(true, trackAt(own))
        AutoMix.journal(
            String.format(
                Locale.ROOT,
                "mix started (%s), deck %+.0f ms from its place%s",
                run.plan.style,
                err,
                if (run.locked) ", locked" else "",
            ),
        )
        onDeckTookOver(d)
    }

    /** Releases the outgoing deck once an AutoMix blend finishes and enters the tempo-restore phase. */
    fun finishOutgoingMixDeck(run: LocalMixRun) {
        mainHandler.removeCallbacks(tick)
        outgoing?.let {
            it.stop()
            it.release()
        }
        outgoing = null
        SongPlayer.onLocalFade(false)
        run.eqA?.release()
        run.eqA = null
        run.a = null
    }

    fun cancelMix(why: String, again: Boolean = false) {
        val run = mix ?: return
        if (run.state >= LocalPlayer.MixState.MIXING) return
        mix = null
        onClearPlanned()
        if (!again) onRecordDeckFailure()
        if (run.go) run.a?.let { dsp.segueStageOf(it)?.release() }
        run.eq?.release()
        run.deck.release()
        AutoMix.journal("deck dropped: $why")
    }

    fun endMix() {
        val run = mix ?: return
        if (run.state < LocalPlayer.MixState.MIXING) {
            cancelMix("stopped", again = true)
            return
        }
        mix = null
        run.eqA?.release()
        run.eq?.neutral()
        dsp.segueStageOf(run.deck)?.release()
        if (run.plan.segue != null) dsp.setMixVolume(run.deck, 1f)
        if (exo === run.deck) dsp.tune(run.deck)
        AutoMix.journal("mix ended early")
    }

    fun autoMixChanged(on: Boolean) {
        val p = exo ?: return
        if (!isActive()) {
            deckEq?.release()
            deckEq = null
            p.release()
            exo = null
            return
        }
        if (on && deckEq == null && AutoMix.djEq) {
            deckEq = DeckEq.attach(p.audioSessionId)
        }
        if (!on) {
            cancelMix("AutoMix off")
            onClearPlanned()
            onUpdateCue()
        }
        dsp.offload(p)
        if (p.isPlaying) rescheduleTickNow()
    }

    fun autoMixEqChanged() {
        if (!AutoMix.djEq) {
            deckEq?.neutral()
            mix?.eqA?.neutral()
            mix?.eq?.neutral()
        } else {
            exo?.let { if (deckEq == null) deckEq = DeckEq.attach(it.audioSessionId) }
            mix?.let { run ->
                if (run.deck === exo) run.eq = deckEq
                else if (run.eq == null) run.eq = DeckEq.attach(run.deck.audioSessionId)
                if (run.a !== exo && run.eqA == null) {
                    run.a?.let { run.eqA = DeckEq.attach(it.audioSessionId) }
                }
            }
        }
    }

    // ── Crossfade ──

    private fun canFade(p: ExoPlayer): Boolean =
        CrossfadePref.seconds > 0 &&
            !LocalRepeat.loopsSong(repeatMode(), p.mediaItemCount) &&
            p.nextMediaItemIndex != C.INDEX_UNSET &&
            p.currentMediaItem != null &&
            p.playWhenReady &&
            !CastPlayback.active

    private fun beginFade(p: ExoPlayer) {
        val item = p.currentMediaItem ?: return
        val index = p.currentMediaItemIndex
        val remaining = (p.duration - p.currentPosition).coerceAtLeast(0)
        val fade = minOf(CrossfadeRamp.fadeMs(CrossfadePref.seconds, p.duration), remaining)
        if (fade < 500) return
        preparingFade = true
        val out = buildPlayer(main = false, deck = false)
        pendingFade = out
        dsp.setMixVolume(out, 1f)
        out.setMediaItem(item, p.currentPosition + 300)
        val readyTimeoutMs = if (DataSaver.metered) FADE_READY_METERED_MS else FADE_READY_MS
        val timeout = Runnable {
            if (preparingFade && pendingFade === out && outgoing == null) {
                log("crossfade: the song's second stream not ready in $readyTimeoutMs ms, no fade")
                preparingFade = false
                pendingFade = null
                pendingFadeTimeout = null
                noFadeFor = index
                out.release()
            }
        }
        pendingFadeTimeout = timeout
        out.addListener(object : Player.Listener {
            private var aligned = false

            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_READY || pendingFade !== out || exo == null) return
                val main = exo ?: return
                if (!aligned && main.currentMediaItemIndex == index && main.currentPosition + 50 > out.currentPosition) {
                    aligned = true
                    out.seekTo(main.currentPosition + 100)
                    return
                }
                out.removeListener(this)
                mainHandler.removeCallbacks(timeout)
                pendingFadeTimeout = null
                pendingFade = null
                preparingFade = false
                if (!isActive() || main.currentMediaItemIndex != index || !main.playWhenReady || !canFade(main)) {
                    out.release()
                    return
                }
                val length = minOf(fade, (main.duration - main.currentPosition).coerceAtLeast(0))
                if (length < 500) {
                    noFadeFor = index
                    out.release()
                    return
                }
                outgoing = out
                fadeMs = length
                out.play()
                startingFade = true
                dsp.setMixVolume(main, 0f)
                main.seekToNextMediaItem()
                startingFade = false
                SongPlayer.onLocalFade(true, trackAt(index))
                log("crossfade $length ms")
                tick.run()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (pendingFade !== out) return
                mainHandler.removeCallbacks(timeout)
                pendingFadeTimeout = null
                pendingFade = null
                preparingFade = false
                noFadeFor = index
                out.release()
            }
        })
        out.prepare()
        mainHandler.postDelayed(timeout, readyTimeoutMs)
    }

    /** Ends any active or preparing crossfade/AutoMix, releasing secondary decks and restoring full gain. */
    fun endFade() {
        mainHandler.removeCallbacks(tick)
        pendingFadeTimeout?.let(mainHandler::removeCallbacks)
        pendingFadeTimeout = null
        pendingFade?.let {
            it.stop()
            it.release()
        }
        pendingFade = null
        preparingFade = false
        outgoing?.let {
            it.stop()
            it.release()
        }
        if (outgoing != null) SongPlayer.onLocalFade(false)
        outgoing = null
        endMix()
        exo?.let {
            dsp.setMixVolume(it, 1f)
            if (it.isPlaying) mainHandler.postDelayed(tick, 200L)
        }
    }

    fun fadeProgress(): Float {
        val p = exo ?: return 1f
        mix?.takeIf { it.state == LocalPlayer.MixState.MIXING }?.let { m ->
            return m.progress().toFloat().coerceIn(0f, 1f)
        }
        return if (outgoing == null) 1f else CrossfadeRamp.progress(p.currentPosition, fadeMs)
    }

    fun fadeOutPosition(): Long = outgoing?.currentPosition ?: 0L

    private companion object {
        const val FADE_READY_MS = 1_500L
        const val FADE_READY_METERED_MS = 4_000L
    }
}
