/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/** Immediate "Next / skip" transition planning for [MixPlanner]. */
internal object MixPlannerSkip {
    /** The longest a skip's cut waits for A's phrase. */
    private const val CUT_WAIT_SEC = 2.0

    fun planSkip(a: TrackAnalysis?, b: TrackAnalysis?, now: Double, lead: Double, s: MixPlanner.Settings): MixPlan {
        require(s.durationBounds.isUnbounded) { "use planSkipBounded for explicit duration constraints; no plan may fit" }
        val from = now + lead
        val ga = a?.let { MixPlannerCues.gridAt(it, from) }
        val gb = b?.head?.takeIf { !b.headDown.isNaN() }
        val entry = if (b != null && gb != null) MixPlanner.firstDown(gb, b.headDown, b.contentStart - 0.08) else b?.contentStart ?: 0.0
        val gain = if (a != null && b != null) MixPlannerCues.matchGain(a, b) else 1.0
        if (a != null && ga != null && s.style != MixPlan.Style.FADE) {
            val exit = MixPlanner.firstDown(ga.first, ga.second, from)
            val barA = 4 * ga.first.period
            val m = gb?.let { MixPlanner.tempoMatch(ga.first.bpm, it.bpm) }
            if (gb != null && s.style == MixPlan.Style.BLEND && m != null && abs(m.speed - 1) <= s.maxStretch) {
                val bars = if (2 * barA <= 5.5) 2 else 1
                return MixPlan(
                    MixPlan.Style.BLEND, exit, entry, bars * barA, m.speed, bars * 4, 0.5, 1.0 / (bars * 4), gain,
                    MixPlannerCues.restore(m.speed, gb.period),
                    String.format(Locale.ROOT, "skip: %d bar(s) from A's downbeat at %.1f, %.1f→%.1f BPM", bars, exit, ga.first.bpm, gb.bpm),
                )
            }
            return MixPlan(
                MixPlan.Style.CUT, exit, entry, 2 * ga.first.period, 1.0, 2, 0.0, 0.5, gain, 0.0,
                String.format(Locale.ROOT, "skip: cut on A's downbeat at %.1f", exit),
            )
        }
        return MixPlan(
            MixPlan.Style.FADE, from, entry, 2.5, 1.0, 0, 0.5, 0.1, gain, 0.0,
            if (s.style == MixPlan.Style.FADE) "skip: fade" else "skip: fade (no beat grid here)",
        )
    }

    fun planSkipBounded(a: TrackAnalysis?, b: TrackAnalysis?, now: Double, lead: Double, s: MixPlanner.Settings): MixPlan? =
        if (s.durationBounds.isUnbounded) planSkip(a, b, now, lead, s)
        else boundedSkip(a, b, now, lead, s, full = false, window = 4.0)

    fun planSkipFull(a: TrackAnalysis?, b: TrackAnalysis?, now: Double, lead: Double, s: MixPlanner.Settings, window: Double): MixPlan? {
        if (!s.durationBounds.isUnbounded) return boundedSkip(a, b, now, lead, s, full = true, window = window)
        if (a == null || b == null || s.style == MixPlan.Style.FADE) return null
        val from = now + lead
        val (ga, downA) = MixPlannerCues.gridAt(a, from) ?: return null
        val gb = b.head?.takeIf { !b.headDown.isNaN() } ?: return null
        val barA = 4 * ga.period
        var exit = MixPlanner.firstDown(ga, downA, from)
        var why = "A's next downbeat"
        var t = exit
        while (t <= from + window && t < ga.last - 2 * ga.period) {
            val bar = a.barAt(t + 0.05)
            if (bar >= 0 && a.phrasePos(bar) == 0) {
                exit = t
                why = "A's phrase"
                break
            }
            t += barA
        }
        val entries = MixPlannerCues.entryCues(b, MixPlanner.summary(b), gb)
        val m = MixPlanner.tempoMatch(ga.bpm, gb.bpm)
        val synced = abs(m.speed - 1) <= s.maxStretch
        if (s.style == MixPlan.Style.BLEND && synced) {
            val bars = if (4 * barA <= 9.0) 4 else 2
            val len = bars * barA
            if (exit + len <= a.contentEnd) {
                val n = entries.filter { it.time + len * m.speed < b.contentEnd - 10 }
                    .maxByOrNull { it.score - MixPlannerCues.vocalOverlap(a, exit, exit + len, b, it.time, it.time + len * m.speed) * bars / 8.0 }
                if (n != null) {
                    return MixPlan(
                        MixPlan.Style.BLEND, exit, n.time, len, m.speed, bars * 4, 0.5, 1.0 / (bars * 4),
                        MixPlannerCues.matchGain(a, b), MixPlannerCues.restore(m.speed, gb.period),
                        matchA = MixPlannerCues.matchGainA(a, b),
                        note = String.format(Locale.ROOT, "skip (real mix): %d bars from %s at %.1f, %s, %.1f→%.1f BPM", bars, why, exit, n.why, ga.bpm, gb.bpm),
                    )
                }
            }
        }
        val entry = entries.maxBy { it.score }
        val speed = if (synced) m.speed else 1.0
        // A cut is over at once: a phrase is worth a short wait only, after that A's next downbeat.
        if (exit > from + CUT_WAIT_SEC) {
            exit = MixPlanner.firstDown(ga, downA, from)
            why = "A's next downbeat"
        }
        return MixPlan(
            MixPlan.Style.CUT, exit, entry.time, 2 * ga.period, speed, 2, 0.0, 0.5,
            MixPlannerCues.matchGain(a, b),
            if (synced) MixPlannerCues.restore(speed, gb.period) else 0.0,
            String.format(Locale.ROOT, "skip (real mix): cut on %s at %.1f onto %s", why, exit, entry.why),
        )
    }

    private fun boundedSkip(
        a: TrackAnalysis?,
        b: TrackAnalysis?,
        now: Double,
        lead: Double,
        s: MixPlanner.Settings,
        full: Boolean,
        window: Double,
    ): MixPlan? {
        val from = now + lead
        if (!from.isFinite() || !lead.isFinite() || lead < 0 || !window.isFinite() || window < 0) return null
        if (a != null && from >= a.contentEnd) return null
        val ga = a?.let { MixPlannerCues.gridAt(it, from) }
        val gb = b?.head?.takeIf { !b.headDown.isNaN() }
        if (full && (a == null || b == null || ga == null || gb == null || s.style == MixPlan.Style.FADE)) return null
        val entries = if (b != null && gb != null) {
            MixPlannerCues.entryCues(b, MixPlanner.summary(b), gb).sortedByDescending { it.score }.map { it.time }
        } else {
            listOf(b?.contentStart ?: 0.0)
        }
        val gain = if (a != null && b != null) MixPlannerCues.matchGain(a, b) else 1.0
        fun fits(exit: Double, entry: Double, len: Double, speed: Double): Boolean =
            s.durationBounds.contains(len) && exit >= from &&
                (a == null || (exit >= a.contentStart && exit + len <= a.contentEnd)) &&
                (b == null || (entry >= b.contentStart - 0.08 && entry + len * speed <= b.contentEnd))
        if (a != null && ga != null && s.style != MixPlan.Style.FADE) {
            val (grid, down) = ga
            val first = MixPlanner.firstDown(grid, down, from)
            val exits = generateSequence(first) { it + 4 * grid.period }
                .takeWhile { it <= from + window && it < grid.last }.toList()
                .sortedByDescending { if (full && a.phrasePos(a.barAt(it + 0.05)) == 0) 1 else 0 }
            val m = gb?.let { MixPlanner.tempoMatch(grid.bpm, it.bpm) }
            if (gb != null && s.style == MixPlan.Style.BLEND && m != null && abs(m.speed - 1) <= s.maxStretch) {
                val preferredBars = if (full) listOf(4, 2, 1) else listOf(2, 1)
                val bars = (preferredBars + (1..min(32, s.maxBars))).distinct()
                for (n in bars) for (exit in exits) for (entry in entries) {
                    val len = n * 4 * grid.period
                    if (n > s.maxBars || len > s.maxSec || !fits(exit, entry, len, m.speed) || exit + len > grid.last + grid.period) continue
                    return MixPlan(
                        MixPlan.Style.BLEND, exit, entry, len, m.speed, n * 4, 0.5, 1.0 / (n * 4), gain,
                        MixPlannerCues.restore(m.speed, gb.period), "skip: bounded $n bar(s)",
                    )
                }
            }
            for (beats in intArrayOf(2, 1)) for (exit in exits) for (entry in entries) {
                val len = beats * grid.period
                if (exit > from + CUT_WAIT_SEC || !fits(exit, entry, len, 1.0)) continue
                return MixPlan(MixPlan.Style.CUT, exit, entry, len, 1.0, beats, 0.0, 1.0 / beats, gain, 0.0, "skip: bounded cut")
            }
        }
        if (full) return null
        val wanted = 2.5.coerceIn(s.durationBounds.minSeconds, s.durationBounds.maxSeconds)
        for (entry in entries) {
            val len = minOf(wanted, a?.let { it.contentEnd - from } ?: wanted, b?.let { it.contentEnd - entry } ?: wanted)
            if (fits(from, entry, len, 1.0)) {
                return MixPlan(MixPlan.Style.FADE, from, entry, len, 1.0, 0, 0.5, 0.1, gain, 0.0, "skip: bounded fade")
            }
        }
        return null
    }
}
