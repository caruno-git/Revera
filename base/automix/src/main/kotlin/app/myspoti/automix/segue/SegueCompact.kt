/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import app.myspoti.automix.DurationBounds
import app.myspoti.automix.MixPlanner
import app.myspoti.automix.TrackAnalysis
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToLong

/** How a compact transition sounds: each is lanes in the plan, so the engine has nothing to know of it. */
enum class SegueShape {
    /** Both songs at full level; the incoming song opens down from a high-pass until the middle, the outgoing one thins up from it. */
    THIN_SWAP,
    /** Both at full level; the incoming song opens up from a low-pass until the middle, the outgoing one darkens from it. */
    DARK_SWAP,
    /** Each song alone at its own end of the window, both over its middle fifth, the bass changing hands at the middle. */
    OVERLAP_SWAP,
    /** The incoming song rises until the middle, the outgoing one falls after it, the bass changing hands there. */
    HANDOVER,
    /** An equal-power fade and nothing else, for songs whose pulses do not meet. */
    PLAIN_FADE,
}

/**
 * The planner ([SeguePolicy.decide]). Two songs whose pulses meet are mixed over a few bars
 * close to the end of the outgoing song's music, on a one-bar grid: windows of 2, 4, 8 or 16 bars,
 * each scored from a fixed top less graded costs (its length in seconds, a key clash, the tempo gap,
 * where it sits in each song, voices), quantised so that near-equal candidates are equal; equals go
 * to the longer window, then to the earlier exit, then to the earlier entry. Songs whose pulses do
 * not meet, without half or double time, or whose beat cannot be relied on, get a plain fade over
 * the end of the music instead. Deterministic: the same request gives the same plan.
 */
internal object CompactPolicy {
    val ORIGIN = SeguePlan.Origin("myspoti-adaptive-2", "uncalibrated")

    /** Typical alignment cannot hide a smaller run of badly displaced beats. */
    internal fun phaseAllowed(phase: Pair<Long, Long>?, t: SegueTuning): Boolean =
        phase == null || (phase.first <= t.phaseMedianMaxUs && phase.second <= t.phaseP95MaxUs)

    fun decide(r: SegueRequest): SegueDecision {
        val a = r.a
        val b = r.b
        val t = r.tuning
        if (albumContinuity(r)) {
            return SegueDecision(
                SegueLevel.NORMAL,
                null,
                listOf(SegueLevel.LOCKED_SHORT, SegueLevel.SIMPLE_FADE).map { SegueAttempt(it, SegueCause.ALBUM_CONTINUITY) },
            )
        }
        // Span and anchors use A's timeline; listenerRate applies to both decks at playback.
        val listenerScale = r.listenerRate.toDouble() / SegueFormat.RATE_NOMINAL
        val bounds = r.durationBounds.forPlaybackRate(listenerScale)
        val sa = MixPlanner.summary(a)
        val sb = MixPlanner.summary(b)
        val lanes = CompactLanes(t)
        val attempts = ArrayList<SegueAttempt>()
        val facts = SeguePolicy.facts(a, b)
        val lockedPlanner = CompactLockedPlanner(r, bounds, sa, sb, attempts)

        lockedPlanner.select()?.let { c ->
            val level = when {
                c.bars >= t.compact.longestBars -> SegueLevel.LOCKED_LONG
                c.bars <= t.compact.shortestBars -> SegueLevel.LOCKED_BEAT
                else -> SegueLevel.LOCKED_SHORT
            }
            val shape = lockedPlanner.shapeFor(c)
            val lengthUs = SegueMath.secToUs(c.exit.stretch.lengthSec)
            val balance = LocalLevels.measure(
                a, c.exit.stretch.start, c.exit.stretch.end,
                b, c.entry.stretch.start, c.entry.stretch.end,
            )
            val plan = SeguePlan(
                ORIGIN,
                SeguePlan.Side(a.audioKey, a.beatKey, c.exit.stretch.startUs, SegueFormat.RATE_NOMINAL, r.listenerRate),
                SeguePlan.Side(b.audioKey, b.beatKey, c.entry.stretch.startUs, c.ratePpm, r.listenerRate),
                SeguePlan.Span(lengthUs, c.bars, UnitKind.BAR, Clock.ELAPSED),
                SeguePlan.Pulse(PulseState.LOCKED, (c.exit.stretch.grid.bpm * 1e6).roundToLong(), c.phaseUs),
                LocalLevels.apply(lanes.locked(shape, lengthUs, r.eq), balance),
            )
            val problems = SegueValidator.against(plan, facts.first, facts.second)
            if (problems.isEmpty()) {
                return SegueDecision(
                    level, plan, attempts.toList(), c.score, 0.5,
                    restoreSec(c.ratePpm, 4 * c.entry.stretch.grid.period, t), shape,
                )
            }
            attempts += SegueAttempt(level, SegueCause.INVALID_PLAN, problems.joinToString(","))
        }

        val place = fadePlace(a, b, t, r.earliestExitUs, bounds, listenerScale)
            ?: return SegueDecision(
                SegueLevel.NORMAL,
                null,
                attempts + SegueAttempt(
                    SegueLevel.SIMPLE_FADE,
                    if (r.durationBounds.isUnbounded) SegueCause.NO_CANDIDATE else SegueCause.LENGTH_NOT_ALLOWED,
                ),
            )
        val plan = SeguePlan(
            ORIGIN,
            SeguePlan.Side(a.audioKey, null, place.exitUs, SegueFormat.RATE_NOMINAL, r.listenerRate),
            SeguePlan.Side(b.audioKey, null, place.entryUs, SegueFormat.RATE_NOMINAL, r.listenerRate),
            SeguePlan.Span(place.lengthUs, null, UnitKind.BAR, Clock.ELAPSED),
            SeguePlan.Pulse(PulseState.FREE, null, null),
            LocalLevels.apply(
                lanes.fade(),
                LocalLevels.measure(
                    a, place.exitUs / 1e6, (place.exitUs + place.lengthUs) / 1e6,
                    b, place.entryUs / 1e6, (place.entryUs + place.lengthUs) / 1e6,
                ),
            ),
        )
        val problems = SegueValidator.against(plan, facts.first, facts.second)
        if (problems.isNotEmpty()) {
            return SegueDecision(
                SegueLevel.NORMAL,
                null,
                attempts + SegueAttempt(SegueLevel.SIMPLE_FADE, SegueCause.INVALID_PLAN, problems.joinToString(",")),
            )
        }
        return SegueDecision(SegueLevel.SIMPLE_FADE, plan, attempts.toList(), null, 0.5, 0.0, SegueShape.PLAIN_FADE)
    }

    private fun albumContinuity(r: SegueRequest): Boolean {
        if (!r.sameAlbum) return false
        return SegueMath.secToUs(r.a.duration - r.a.contentEnd) <= r.tuning.gaplessMaxSilenceUs &&
            SegueMath.secToUs(r.b.contentStart) <= r.tuning.gaplessMaxSilenceUs
    }

    /** Same Camelot number, its neighbours and the relative key are free; two or more numbers apart is a clash. */
    internal fun keyClash(a: TrackAnalysis, b: TrackAnalysis): Boolean {
        if (a.key < 0 || b.key < 0 || a.keyStrength < 0.5 || b.keyStrength < 0.5) return false
        return SegueMath.camelotWheelDistance(a.key, b.key) >= 2
    }

    /**
     * Seconds of B over which it returns to its own tempo once A is gone: at least
     * [CompactTuning.restoreMinBars] bars of [barSec], long enough that speed never changes by more
     * than [CompactTuning.restoreMaxPerBar] in a bar. A gap under [CompactTuning.restoreFromGap] returns 0.
     */
    internal fun restoreSec(ratePpm: Long, barSec: Double, t: SegueTuning): Double {
        val gap = abs(ratePpm - SegueFormat.RATE_NOMINAL).toDouble() / SegueFormat.RATE_NOMINAL
        if (gap < t.compact.restoreFromGap || barSec <= 0) return 0.0
        val bars = max(t.compact.restoreMinBars, 1.5 * gap / t.compact.restoreMaxPerBar)
        return ceil(bars * barSec * 10) / 10.0
    }

    /** What a window of [seconds] costs: nothing up to a free length, then growing faster and faster. */
    internal fun lengthCost(seconds: Double, t: SegueTuning): Double {
        val x = max(0.0, seconds - t.compact.lengthFreeSec)
        return t.compact.lengthSlope * x + t.compact.lengthCurve * x * x
    }

    internal fun fadeEnd(a: TrackAnalysis, t: SegueTuning): Double = CompactFadePlacement.fadeEnd(a, t)

    /** Where the plain fade sits in the outgoing song, and where the incoming one starts: microseconds. */
    internal class FadePlace(val exitUs: Long, val lengthUs: Long, val entryUs: Long)

    internal fun fadePlace(
        a: TrackAnalysis,
        b: TrackAnalysis,
        t: SegueTuning,
        earliestUs: Long = 0,
        bounds: DurationBounds = DurationBounds(),
        playbackRate: Double = 1.0,
    ): FadePlace? = CompactFadePlacement.fadePlace(a, b, t, earliestUs, bounds, playbackRate)
}
