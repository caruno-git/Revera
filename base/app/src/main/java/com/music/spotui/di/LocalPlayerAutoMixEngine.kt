package com.music.spotui.di

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.automix.MixPlan
import app.myspoti.automix.segue.LaneSide
import app.myspoti.automix.segue.SegueDeck
import com.music.spotui.automix.AutoMix
import com.music.spotui.automix.MixPreparation
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.local.LocalTrack
import java.util.Locale
import kotlin.math.abs

/**
 * Executes dual-deck AutoMix transitions in real time: pre-roll cueing, phase-locked loop (PLL)
 * beat alignment, segue lane arming, gain/EQ curves, buffer-stall recovery, and tempo restoration.
 */
@OptIn(UnstableApi::class)
internal class LocalPlayerAutoMixEngine(
    private val dsp: LocalPlayerDspChain,
    private val decks: LocalPlayerDecks,
    private val planner: LocalPlayerAutoMixPlanner,
    private val trackAt: (Int) -> LocalTrack?,
    private val repeatMode: () -> Int,
) {
    private var startLeadLoaded = false
    private var startLeadValue = DEFAULT_START_LEAD_MS

    /**
     * Learned audio start latency (play -> audible output, ms), refined after each deck start once
     * AudioTrack timestamps stabilize so the next run-up starts earlier by this lead.
     */
    private var startLead: Double
        get() {
            if (!startLeadLoaded) {
                startLeadLoaded = true
                startLeadValue = Graph.app.getSharedPreferences(PREFS_NAME, 0)
                    .getFloat(PREF_START_LEAD, DEFAULT_START_LEAD_MS.toFloat()).toDouble()
            }
            return startLeadValue
        }
        set(value) {
            startLeadLoaded = true
            startLeadValue = value
        }

    /** Executes one AutoMix tick (200 ms cruising, 20 ms around active cue/mix). False stops ticks. */
    fun mixTick(p: ExoPlayer): Boolean = mixStep(p).also { planner.updateCue(decks.exo, decks.mix) }

    private fun mixStep(p: ExoPlayer): Boolean {
        val m = decks.mix
        if (m != null && m.state >= LocalPlayer.MixState.MIXING) return mixing(m)
        if (!p.isPlaying) return false
        val next = p.nextMediaItemIndex
        val canMix = next != C.INDEX_UNSET && !LocalRepeat.loopsSong(repeatMode(), p.mediaItemCount) && p.playWhenReady
        if (!canMix) {
            if (m != null) decks.cancelMix("no next song")
            planner.whyNot(null)
            return true
        }
        val nextId = p.getMediaItemAt(next).mediaId
        if (m != null && (m.toIndex != next || m.toId != nextId)) {
            decks.cancelMix("the next song changed")
        }
        val pos = p.currentPosition
        val run = decks.mix
        if (run != null && !run.skip && run.state < LocalPlayer.MixState.PREROLL && planner.planned?.provisional == true) {
            upgradePreparedFallback(run, p, next, nextId)
        }
        if (run == null) {
            val plan = planner.planFor(p, next, nextId, startLead, activeMixState = null) ?: return true
            val exitMs = (plan.exitA * 1000).toLong()
            if (planner.preparationFailures < 3 &&
                SystemClock.uptimeMillis() >= planner.retryDeckAt &&
                pos >= exitMs - RUN_UP_MS - PREPARE_LEAD_MS &&
                pos < exitMs - MixPreparation.MIN_LEAD_MS
            ) {
                decks.prepareMixDeck(p, next, nextId, plan)
            }
            return true
        }
        val exitMs = (run.plan.exitA * 1000).toLong()
        val startAt = exitMs - run.runUpA - startLead
        when (run.state) {
            LocalPlayer.MixState.PREPARING -> {
                if (run.skip && SystemClock.uptimeMillis() - run.createdAt > SKIP_WAIT_MS) {
                    decks.cancelMix("not ready in time for the skip")
                    p.seekToNextMediaItem()
                } else if (!run.skip && pos > exitMs - MixPreparation.MIN_LEAD_MS) {
                    decks.cancelMix("the next song was not ready in time; replanning")
                }
            }
            LocalPlayer.MixState.READY -> {
                if (run.skip && pos > startAt + 20) {
                    if (++run.moves > 2) {
                        decks.cancelMix("the skip could not start")
                        p.seekToNextMediaItem()
                        return true
                    }
                    val movedPlan = planner.skipPlan(p, next, pos, startLead)
                    if (movedPlan == null) {
                        decks.cancelMix("skip duration bounds leave no mix")
                        p.seekToNextMediaItem()
                        return true
                    }
                    run.plan = movedPlan
                    AutoMix.journal("skip moved: ${run.plan}")
                } else if (!run.skip && pos > exitMs + 250) {
                    decks.cancelMix("cue passed before run-up; replanning")
                } else {
                    segueGo(run, p, pos, exitMs)
                    if (decks.mix === run && pos >= startAt) startRunUp(run)
                }
            }
            LocalPlayer.MixState.PREROLL -> {
                lock(run, p, preroll = true)
                segueGo(run, p, pos, exitMs)
                if (decks.mix !== run) return true
                if (run.plan.segue != null) {
                    if (pos >= exitMs) {
                        if (run.go && run.deck.isPlaying) decks.takeOver(run, p)
                        else if (pos > exitMs + 1_500) decks.cancelMix("deck not playing at the cue; replanning")
                    }
                } else if (pos >= exitMs) {
                    val d = run.deck
                    val remaining = (d.duration.takeIf { it > 0 } ?: Long.MAX_VALUE) - d.currentPosition
                    if (MixPreparation.readyToTakeOver(d.isPlaying, d.totalBufferedDuration, remaining, run.errors.lastOrNull(), run.plan.synced)) {
                        decks.takeOver(run, p)
                    } else if (pos > exitMs + 1_500) {
                        decks.cancelMix("deck not buffered or aligned at the cue; replanning")
                    }
                }
            }
            else -> Unit
        }
        return true
    }

    /** Adaptive polling interval: 20 ms once ready/mixing, 200 ms near cue, 1 s while far away. */
    fun mixTickDelay(p: ExoPlayer): Long {
        decks.mix?.let { return if (it.state >= LocalPlayer.MixState.READY) 20L else 200L }
        val exit = planner.planned?.takeIf { it.fromIndex == p.currentMediaItemIndex }
            ?.let { (it.plan.exitA * 1000).toLong() }
            ?: p.duration.takeIf { it > 0 } ?: return 200L
        return if (exit - p.currentPosition > PREPARE_LEAD_MS + RUN_UP_MS + 3_000L) 1_000L else 200L
    }

    /**
     * Final pre-cue arming check for segue data plans: verifies both chains are placed and buffered
     * before arming outgoing lanes, falling back to a volume fade if the chain misses its lead.
     */
    private fun segueGo(run: LocalMixRun, p: ExoPlayer, pos: Long, exitMs: Long) {
        val plan = run.plan.segue ?: return
        if (run.go) return
        val d = run.deck
        val stageA = dsp.segueStageOf(p)
        val stageB = dsp.segueStageOf(d)
        val lead = if (stageA?.marked == true) {
            MixPreparation.chainLeadMs(plan.outgoing.anchorUs, stageA.positionUs)
        } else {
            exitMs - pos
        }
        if (lead > MixPreparation.SEGUE_ARM_LEAD_MS) return
        val remaining = (d.duration.takeIf { it > 0 } ?: Long.MAX_VALUE) - d.currentPosition
        val ready = stageA != null && stageB != null && stageA.marked && stageB.marked &&
            MixPreparation.segueReady(
                d.playbackState == Player.STATE_READY,
                d.totalBufferedDuration,
                remaining,
                MixPreparation.placed(stageA.positionUs, pos),
                MixPreparation.placed(stageB.positionUs, d.currentPosition),
                if (run.state == LocalPlayer.MixState.PREROLL && run.plan.synced) run.errors.lastOrNull() else null,
            )
        if (ready) {
            stageA.arm(plan, LaneSide.OUTGOING)
            dsp.setMixVolume(d, 1f)
            run.go = true
            AutoMix.journal("segue armed: the chain is $lead ms before the cue and ${stageA.positionUs / 1000 - pos} ms ahead of the player, the cue ${exitMs - pos} ms away")
        } else if (lead < MixPreparation.SEGUE_ARM_MIN_MS) {
            val fade = run.plan.volumeFallback()
            if (fade != null && pos <= exitMs && d.playbackState == Player.STATE_READY) {
                dsp.setMixVolume(d, 0f)
                stageB?.disarm()
                run.plan = fade
                AutoMix.journal("segue chain not ready: keeping the prepared deck for a volume fade at the original cue")
            } else {
                decks.cancelMix("segue not ready $lead ms before the cue (chain ${stageA?.marked}/${stageB?.marked}, buffered ${d.totalBufferedDuration} ms); replanning")
            }
        }
    }

    /** Upgrades a prepared provisional fade deck to a full musical plan once both analyses arrive. */
    private fun upgradePreparedFallback(run: LocalMixRun, p: ExoPlayer, next: Int, nextId: String) {
        if (planner.preparationFailures >= 2) return
        val trackA = trackAt(p.currentMediaItemIndex) ?: return
        val trackB = trackAt(next) ?: return
        val a = AutoMix.analysis(trackA.uri) ?: return
        val b = AutoMix.analysis(trackB.uri) ?: return
        val earliest = (p.currentPosition + RUN_UP_MS + startLead + 500) / 1000.0
        if (!planner.segueDecided(trackA, trackB, a, b, earliest)) return
        planner.planned = LocalPlannedMix(p.currentMediaItemIndex, nextId, run.plan, a, b)
        val plan = planner.choosePlan(a, b, earliest)
        if (plan == null) {
            if (AutoMix.segueActive) {
                planner.markNoMixFor(a, b)
                decks.cancelMix("no mix for this pair", again = true)
            }
            return
        }
        run.plan = plan
        plan.segue?.let { s ->
            run.eq?.neutral()
            dsp.segueStageOf(run.deck)?.arm(s, LaneSide.INCOMING)
        }
        run.startMs = (plan.entryB * 1000 - minOf(plan.entryB * 1000, RUN_UP_MS * plan.speedB)).toLong().coerceAtLeast(0L)
        run.deck.playbackParameters = dsp.mixParameters((plan.speedBStart * dsp.rate()).toFloat())
        run.lastSpeed = run.deck.playbackParameters.speed
        run.deck.seekTo(run.startMs)
        run.state = if (run.deck.playbackState == Player.STATE_READY) LocalPlayer.MixState.READY else LocalPlayer.MixState.PREPARING
        planner.planned = LocalPlannedMix(p.currentMediaItemIndex, nextId, plan, a, b)
        AutoMix.journal("analysis ready: prepared fallback upgraded to $plan")
    }

    /**
     * Triggers an immediate beat-matched skip transition on Next when AutoMix mix-on-next is active.
     * Returns false when a plain skip should run instead.
     */
    fun mixOnSkip(): Boolean {
        val p = decks.exo ?: return false
        if (!AutoMix.on || !AutoMix.mixOnNext || CastPlayback.active || !p.isPlaying || decks.outgoing != null) return false
        decks.mix?.let { if (it.skip || it.state >= LocalPlayer.MixState.PREROLL) return false }
        val next = p.nextMediaItemIndex
        if (next == C.INDEX_UNSET || LocalRepeat.loopsSong(repeatMode(), p.mediaItemCount)) return false
        if (planner.spoken(trackAt(p.currentMediaItemIndex), trackAt(next))) return false
        decks.cancelMix("skip", again = true)
        val plan = planner.skipPlan(p, next, p.currentPosition, startLead) ?: return false
        AutoMix.journal("skip: $plan")
        decks.prepareMixDeck(p, next, p.getMediaItemAt(next).mediaId, plan, skip = true)
        decks.rescheduleTickNow()
        return true
    }

    private fun startRunUp(run: LocalMixRun) {
        run.state = LocalPlayer.MixState.PREROLL
        run.errors.clear()
        run.locked = false
        run.deck.play()
        run.startedAt = SystemClock.uptimeMillis()
        AutoMix.journal(String.format(Locale.ROOT, "run-up started (%.0f ms, start lead %.0f ms)", run.runUpA, startLead))
    }

    /** Nudges deck A's playback speed along its hand-over glide curve, factoring user playback rate. */
    private fun glide(run: LocalMixRun, a: ExoPlayer, x: Double) {
        val g = run.glideA(x)
        run.glide = g
        val speed = (g * dsp.rate()).toFloat()
        if (abs(a.playbackParameters.speed - speed) > 0.0005f) {
            a.playbackParameters = PlaybackParameters(speed, dsp.pitch())
        }
    }

    /**
     * Phase-locked loop aligning deck B's playhead to deck A's target beat position using bounded
     * speed nudges (or a coarse seek during muted pre-roll if far off).
     */
    private fun lock(run: LocalMixRun, a: ExoPlayer, preroll: Boolean, quiet: Boolean = false) {
        val plan = run.plan
        if (!plan.synced && !preroll) return
        if (!preroll && plan.style == MixPlan.Style.CUT && plan.restoreSec == 0.0) return
        val d = run.deck
        if (!d.isPlaying) return
        val aPos = a.currentPosition
        val bPos = d.currentPosition
        val target = plan.targetB(aPos / 1000.0) * 1000
        if (preroll && target < run.startMs - startLead * plan.speedB - 300) {
            d.pause()
            d.seekTo(run.startMs)
            run.state = LocalPlayer.MixState.READY
            run.errors.clear()
            return
        }
        val err = bPos - target
        run.errors.addLast(err)
        while (run.errors.size > 5) run.errors.removeFirst()
        val e = run.errors.sorted()[run.errors.size / 2]
        val base = (if (plan.ramped) plan.speedBAt(aPos / 1000.0) else plan.speedB * (if (preroll) 1.0 else run.glide)) * dsp.rate()
        val sinceStart = SystemClock.uptimeMillis() - run.startedAt
        if (!run.firstLocked && run.startedAt > 0 && sinceStart in 900..1600 && run.errors.size == 3) {
            run.firstLocked = true
            val learned = (startLead - 0.6 * (e - run.corrected) / plan.speedB).coerceIn(0.0, 500.0)
            startLead = learned
            Graph.app.getSharedPreferences(PREFS_NAME, 0).edit().putFloat(PREF_START_LEAD, learned.toFloat()).apply()
        }
        if (preroll && abs(e) > 400 && run.errors.size == 3) {
            d.seekTo((target + 120).toLong().coerceAtLeast(0L))
            run.errors.clear()
            return
        }
        run.locked = abs(e) < 15
        if (!preroll) run.worstMs = maxOf(run.worstMs, abs(e))
        val dead = if (preroll) 2.0 else 12.0
        val horizon = if (preroll) 300.0 else if (quiet) 800.0 else 2000.0
        val limit = if (preroll) 0.08 else if (quiet) 0.015 else 0.008
        val nudge = if (abs(e) <= dead) 0.0 else (-e / horizon).coerceIn(-limit, limit)
        val speed = (base * (1 + nudge)).toFloat()
        if (run.lastTickAt > 0 && run.lastSpeed > 0) {
            run.corrected += (run.lastSpeed / base - 1) * (SystemClock.uptimeMillis() - run.lastTickAt) * plan.speedB
        }
        run.lastTickAt = SystemClock.uptimeMillis()
        if (abs(speed - run.lastSpeed) > 0.0005f) {
            d.playbackParameters = dsp.mixParameters(speed)
            run.lastSpeed = speed
        }
        val now = SystemClock.uptimeMillis()
        if (now - run.loggedAt >= 1000L) {
            run.loggedAt = now
            AutoMix.journal(String.format(Locale.ROOT, "%s: deck %+.0f ms, speed %.4f", if (preroll) "run-up" else "mix", e, speed))
        }
    }

    /** Drives active MIXING (gains, EQ, segue speed ramps, stall recovery) and RESTORING phases. */
    private fun mixing(run: LocalMixRun): Boolean {
        val d = run.deck
        if (decks.exo !== d) {
            decks.endMix()
            return false
        }
        var plan = run.plan
        val a = run.a
        if (run.state == LocalPlayer.MixState.MIXING && a != null) {
            if (d.playWhenReady && MixPreparation.preserveOutgoing(d.isPlaying, a.isPlaying)) {
                if (!run.bufferedHold) AutoMix.journal("incoming deck buffering: keeping the outgoing song")
                run.bufferedHold = true
                dsp.setMixVolume(a, (dsp.mixVolumeOf(a) + 0.04f).coerceAtMost(1f))
                dsp.setMixVolume(d, 0f)
                run.eqA?.neutral()
                dsp.segueStageOf(a)?.release()
                return true
            }
            if (run.bufferedHold && d.isPlaying) {
                run.bufferedHold = false
                val left = (a.duration.takeIf { it > 0 } ?: a.currentPosition) - a.currentPosition
                if (left > 500 && a.isPlaying) {
                    dsp.segueStageOf(a)?.disarm()
                    dsp.segueStageOf(d)?.disarm()
                    if (run.plan.ramped) a.playbackParameters = PlaybackParameters(dsp.rate(), dsp.pitch())
                    val bLeftMs = d.duration.takeIf { it > 0 }?.minus(d.currentPosition)
                    val bAvailable = bLeftMs?.coerceAtLeast(0L)?.div(1000.0) ?: Double.POSITIVE_INFINITY
                    val available = minOf(left / 1000.0, bAvailable)
                    val recoveryLength = MixPreparation.recoveryFadeSeconds(
                        run.initialExitA,
                        a.currentPosition / 1000.0,
                        available,
                        run.initialDurationBounds,
                    )
                    if (recoveryLength == null) {
                        run.recoveryAbort = true
                        val elapsed = (a.currentPosition / 1000.0 - run.initialExitA).coerceAtLeast(0.0)
                        AutoMix.journal(
                            String.format(
                                Locale.ROOT,
                                "incoming deck recovered: no bounded fade fits after %.2fs with %.2fs available; finishing outgoing song",
                                elapsed,
                                available,
                            ),
                        )
                    } else {
                        plan = MixPlan(
                            MixPlan.Style.FADE,
                            a.currentPosition / 1000.0,
                            d.currentPosition / 1000.0,
                            recoveryLength,
                            1.0,
                            0,
                            0.5,
                            0.1,
                            run.plan.matchB,
                            0.0,
                            "fade: incoming buffer recovered",
                        )
                        run.plan = plan
                        run.lastSpeed = 0f
                        run.glide = 1.0
                        run.recoveryGainA = dsp.mixVolumeOf(a)
                        run.recoveryStartedAt = SystemClock.uptimeMillis()
                        d.playbackParameters = PlaybackParameters(dsp.rate(), dsp.pitch())
                        AutoMix.journal("incoming deck recovered: bounded gentle fade ${recoveryLength}s")
                    }
                }
            }
            val x = run.progress()
            val tail = plan.segue?.let { SegueDeck.tailUs(it) / (plan.length * 1e6) } ?: 0.0
            if (run.recoveryAbort || x >= 1.0 + tail || a.playbackState == Player.STATE_ENDED || a.playbackState == Player.STATE_IDLE) {
                if (run.recoveryAbort) AutoMix.journal("mix ended early after incoming buffer recovery")
                else AutoMix.journal(String.format(Locale.ROOT, "mix done, largest gap %.0f ms", run.worstMs))
                decks.finishOutgoingMixDeck(run)
                run.endFactor = if (run.recoveryAbort || plan.ramped) 1.0 else plan.speedB * run.glide
                run.restoreStartedAt = SystemClock.uptimeMillis()
                dsp.segueStageOf(d)?.disarm()
                run.state = LocalPlayer.MixState.RESTORING
            } else if (plan.segue != null) {
                dsp.setMixVolume(a, 1f)
                dsp.setMixVolume(d, 1f)
                if (plan.ramped) {
                    if (a.isPlaying) {
                        val speedA = (plan.speedA(a.currentPosition / 1000.0) * dsp.rate()).toFloat()
                        if (abs(speedA - run.lastSpeedA) > 0.0005f) {
                            a.playbackParameters = PlaybackParameters(speedA, dsp.pitch())
                            run.lastSpeedA = speedA
                        }
                    }
                    if (x >= 1.0) {
                        val own = dsp.rate()
                        if (abs(own - run.lastSpeed) > 0.0005f) {
                            d.playbackParameters = PlaybackParameters(own, dsp.pitch())
                            run.lastSpeed = own
                        }
                    } else if (a.isPlaying) {
                        lock(run, a, preroll = false, quiet = run.segueGainB(x) < 0.35 || plan.style == MixPlan.Style.CUT)
                    }
                } else {
                    glide(run, a, x)
                    if (a.isPlaying) {
                        lock(run, a, preroll = false, quiet = run.segueGainB(x) < 0.35 || plan.style == MixPlan.Style.CUT)
                    }
                }
                return d.playWhenReady
            } else {
                val lv = plan.levels(x)
                val recovery = if (run.recoveryStartedAt == 0L) 1f
                else ((SystemClock.uptimeMillis() - run.recoveryStartedAt) / 400f).coerceIn(0f, 1f)
                dsp.setMixVolume(a, lv.gainA.toFloat() * (run.recoveryGainA + (1f - run.recoveryGainA) * recovery))
                dsp.setMixVolume(d, lv.gainB.toFloat())
                if (AutoMix.djEq) {
                    run.eqA?.set(lv.lowA, lv.highA)
                    run.eq?.set(lv.lowB, lv.highB)
                }
                if (run.recoveryStartedAt == 0L) glide(run, a, x)
                if (a.isPlaying) {
                    lock(run, a, preroll = false, quiet = lv.gainB < 0.35 || plan.style == MixPlan.Style.CUT)
                }
                return d.playWhenReady
            }
        }
        if (run.recoveryAbort) {
            run.eq?.neutral()
            dsp.segueStageOf(d)?.disarm()
            dsp.setMixVolume(d, 1f)
            val ownRate = dsp.rate()
            d.playbackParameters = PlaybackParameters(ownRate, dsp.pitch())
            run.lastSpeed = ownRate
            decks.mix = null
            dsp.tune(d)
            return d.isPlaying
        }
        val tB = d.currentPosition / 1000.0
        run.eq?.set(0.0, 0.0)
        dsp.setMixVolume(d, plan.gainAfter(tB).toFloat())
        val left = run.endFactor - 1
        val restoreMs = if (abs(plan.speedB - 1) < 1e-4) 0.0
        else plan.restoreSec * 1000 * (abs(left) / abs(plan.speedB - 1)).coerceAtMost(1.0)
        val k = if (abs(left) < 0.0005 || restoreMs <= 0) 1.0
        else ((SystemClock.uptimeMillis() - run.restoreStartedAt) / restoreMs).coerceIn(0.0, 1.0)
        val factor = 1 + left * (1 - k * k * (3 - 2 * k))
        val speed = (factor * dsp.rate()).toFloat()
        if (abs(speed - run.lastSpeed) > 0.0005f) {
            d.playbackParameters = dsp.mixParameters(speed)
            run.lastSpeed = speed
        }
        if (k >= 1.0 && plan.gainAfter(tB) >= 0.999) {
            decks.mix = null
            dsp.setMixVolume(d, 1f)
            dsp.tune(d)
            AutoMix.journal("back to the song's own speed")
            return d.isPlaying
        }
        return true
    }

    /** Handles a pause before takeover: rewinds a pre-rolling deck and releases armed segue lanes. */
    fun mixPaused() {
        val run = decks.mix ?: return
        if (run.state == LocalPlayer.MixState.PREROLL) {
            run.deck.pause()
            run.deck.seekTo(run.startMs)
            run.state = LocalPlayer.MixState.READY
        }
        if (run.state < LocalPlayer.MixState.MIXING && run.go) {
            run.go = false
            dsp.setMixVolume(run.deck, 0f)
            run.a?.let { dsp.segueStageOf(it)?.release() }
        }
    }

    /** Drops any pre-mix deck after a user seek so the planner evaluates from the new position. */
    fun mixMoved() {
        planner.resetOnSeek()
        val run = decks.mix ?: return
        if (run.state < LocalPlayer.MixState.MIXING) decks.cancelMix("seek", again = true)
    }

    /** Re-plans the upcoming mix after AutoMix settings change unless a mix is already audible. */
    fun autoMixSettingsChanged() {
        if (decks.mix?.state?.let { it < LocalPlayer.MixState.MIXING } == true) {
            decks.cancelMix("settings changed", again = true)
        }
        if (decks.mix == null) {
            planner.resetOnSettingsChanged()
            planner.updateCue(decks.exo, decks.mix)
            if (decks.exo?.isPlaying == true) decks.rescheduleTickNow()
        }
    }

    fun resetLastSpeed() {
        decks.mix?.lastSpeed = 0f
    }

    /** Diagnostic CLI summary of AutoMix deck state, plan, and position. */
    fun autoMixState(): String {
        val run = decks.mix
        val p = decks.exo
        return "AutoMix ${if (AutoMix.on) "on" else "off"}, " +
            (if (run == null) "no deck" else "deck ${run.state} ${run.plan.style}, progress ${String.format(Locale.ROOT, "%.2f", run.progress())}") +
            (planner.planned?.let { ", plan ${it.plan}" } ?: "") +
            (p?.let { ", at ${it.currentPosition} ms of ${it.duration}" } ?: "")
    }

    companion object {
        const val PREPARE_LEAD_MS = 15_000L
        const val RUN_UP_MS = 2_500L
        const val SKIP_WAIT_MS = 2_500L
        const val SKIP_RUN_UP_MS = 600L
        private const val DEFAULT_START_LEAD_MS = 120.0
        private const val PREFS_NAME = "myspoti_prefs"
        private const val PREF_START_LEAD = "automix_start_lead"
    }
}
