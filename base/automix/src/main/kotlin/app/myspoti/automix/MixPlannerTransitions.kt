/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Transition planning strategies (blend, filtered fade, cut, plain fade) for [MixPlanner]. */
internal object MixPlannerTransitions {
    private class Entry(val cue: MixCue, val end: Double, val score: Double, val relativeLevel: Double)
    private class Choice(val exit: MixCue, val entry: MixCue, val bars: Int, val score: Double)

    private const val MIN_BLEND_SCORE = 0.5

    /** Beyond this stretch a blend is kept to 16 bars, and B's tempo comes back a little faster. */
    private const val WIDE_STRETCH = 0.08
    private val BARS = intArrayOf(32, 24, 16, 12, 8, 6, 4, 2)

    fun planAfter(a: TrackAnalysis, b: TrackAnalysis, earliestExit: Double, s: MixPlanner.Settings): MixPlan? {
        if (!earliestExit.isFinite() || a.contentEnd <= max(a.contentStart, earliestExit) + 0.05 || b.contentEnd <= b.contentStart) return null
        val sa = MixPlanner.summary(a)
        val sb = MixPlanner.summary(b)
        if (s.style == MixPlan.Style.FADE) return fade(a, b, sa, "smooth fade asked", s.smoothSec, earliestExit, s.durationBounds)
        val ga = a.tail
        val gb = b.head
        val match = if (ga != null && gb != null && !a.tailDown.isNaN() && !b.headDown.isNaN()) {
            MixPlanner.tempoMatch(ga.bpm, gb.bpm)
        } else {
            null
        }
        val inRange = match != null && abs(match.speed - 1) <= s.maxStretch
        if (s.style == MixPlan.Style.BLEND && ga != null && gb != null && match != null && inRange) {
            blend(a, b, sa, sb, ga, gb, match, s, earliestExit)?.let { return it }
        }
        // Quiet low/high bands and little voice-like activity can support a longer unsynced handover.
        if (s.style == MixPlan.Style.BLEND && (s.keyWeight == 0.0 || MixPlannerCues.keyDistance(a, b) < 1.5)) {
            val seconds = max(s.fadeSec, s.smoothSec)
            val soft = fade(a, b, sa, "soft passages, tempos untouched", seconds, earliestExit, s.durationBounds)
            if (soft != null &&
                sa.softTexture(a, soft.exitA, soft.endA) &&
                sb.softTexture(b, soft.entryB, soft.entryB + soft.length)
            ) return soft
        }
        // Tempos too far apart to match: a filtered fade rather than a one-second cut at the very end.
        if (s.style == MixPlan.Style.BLEND && !inRange && ga != null && !a.tailDown.isNaN()) {
            filterFade(a, b, sa, sb, ga, gb?.takeIf { !b.headDown.isNaN() }, s, earliestExit)?.let { return it }
        }
        if (ga != null && !a.tailDown.isNaN()) cut(a, b, sa, sb, ga, gb, match, s, earliestExit)?.let { return it }
        return fade(
            a, b, sa,
            if (match == null) "no checked beat pair" else "no safe blend ahead",
            s.fadeSec, earliestExit, s.durationBounds,
        )
    }

    /** Bass changes on a shared downbeat, near a local arrival when one exists, otherwise halfway. */
    fun bassSwapBar(
        b: TrackAnalysis,
        sb: MixPlanner.Summary,
        gb: Grid,
        entry: Double,
        bars: Int,
        barA: Double,
        speed: Double,
        down: Double = b.headDown,
    ): Double {
        var chosen = if (bars >= 4) floor(bars / 2.0) else bars / 2.0
        var score = 0.0
        for (k in max(1, ceil(bars * 0.25).toInt())..floor(bars * 0.75).toInt()) {
            val t = entry + k * barA * speed
            if (abs(MixPlanner.firstDown(gb, down, t - 0.1 * gb.period) - t) > 0.1 * gb.period) continue
            val value = sb.dropAt(b, t) * 1.5 + b.sectionStrength(b.barAt(t + 0.05)) - abs(k.toDouble() / bars - 0.5) * 0.35
            if (value > score) {
                score = value
                chosen = k.toDouble()
            }
        }
        return chosen
    }

    private fun blend(
        a: TrackAnalysis,
        b: TrackAnalysis,
        sa: MixPlanner.Summary,
        sb: MixPlanner.Summary,
        ga: Grid,
        gb: Grid,
        m: MixPlanner.TempoMatch,
        s: MixPlanner.Settings,
        earliest: Double,
    ): MixPlan? {
        val barA = 4 * ga.period
        val exits = MixPlannerCues.exitCues(a, sa, ga, s, earliest).filter { s.durationBounds.isUnbounded || it.time >= earliest }
        val entries = MixPlannerCues.entryCues(b, sb, gb)
        if (exits.isEmpty() || entries.isEmpty()) return null
        val keyPenalty = MixPlannerCues.keyDistance(a, b)
        val strong = MixPlannerCues.drops(b, sb, gb)
        var best: Choice? = null
        var preferred: Choice? = null
        val barCandidates = if (s.durationBounds.isUnbounded) BARS else (min(32, max(1, s.maxBars)) downTo 1).toList().toIntArray()
        for (bars in barCandidates) {
            if (bars > max(2, s.maxBars)) continue
            if (abs(m.speed - 1) > WIDE_STRETCH && bars > 16) continue
            if (m.beatsPerB != 1.0 && bars > 8) continue
            val len = bars * barA
            if (!s.durationBounds.isUnbounded && !s.durationBounds.contains(len)) continue
            if (len > s.maxSec + 0.01 && bars > 2) continue
            val spanB = len * m.speed
            val distinctEntries = (entries + MixPlannerCues.dropEntries(b, gb, strong, spanB))
                .groupBy { (it.time * 1000).roundToInt() }.values.map { same -> same.maxBy { it.score } }
            val prepared = distinctEntries.mapNotNull { n ->
                val end = n.time + spanB
                if (end > b.contentEnd - 10 || end > gb.last + gb.period || n.time < gb.first - gb.period) {
                    null
                } else {
                    Entry(
                        n,
                        end,
                        n.score + sb.dropAt(b, end) * 2.5 + MixPlannerCues.changeNear(b, sb, end, 4 * gb.period * m.beatsPerB) * 0.6,
                        sb.levelAt(b, n.time, end),
                    )
                }
            }
            if (prepared.isEmpty()) continue
            val lengthScore = lengthPreference(bars, s.lengthBias)
            val harmonicCost = keyPenalty * s.keyWeight * bars / 8.0
            val stretchCost = abs(m.speed - 1) / max(0.01, s.maxStretch) * bars / 20.0
            for (e in exits) {
                val endA = e.time + len
                if (endA > sa.musicEnd + barA || endA > a.contentEnd + 0.01 || endA > ga.last + ga.period + 0.01) continue
                if (!MixPlannerCues.keepsLastLoud(sa, s, e.time, len, 0.75, barA)) continue
                val lost = sa.loudCut(a, endA) * if (s.djMode) 0.08 else 0.6
                val endBar = a.barAt(endA + 0.05)
                val structure = if (s.djMode) a.sectionStrength(endBar) * 2.0 else 0.0
                val scoreA = e.score + lengthScore - harmonicCost - stretchCost - lost + structure -
                    max(0.0, endA - sa.musicEnd) / barA * 0.5
                val relativeA = sa.levelAt(a, e.time, endA)
                for (n in prepared) {
                    val co = if (sa.maxVoice == 0f || sb.maxVoice == 0f) MixPlanner.CoVocal.NONE
                    else MixPlannerCues.coVocal(a, e.time, endA, b, n.cue.time, n.end)
                    val runBars = co.run / barA
                    if (bars >= 8 && runBars > 4.0) continue
                    val score = scoreA + n.score - co.total / barA * 0.35 -
                        max(0.0, relativeA + n.relativeLevel) * 0.08 * bars / 8.0
                    if (score < MIN_BLEND_SCORE) continue
                    if (best == null || score > best.score) best = Choice(e, n.cue, bars, score)
                    val safeLong = (s.keyWeight == 0.0 || keyPenalty < 1.5) && runBars <= 2.0 &&
                        abs(m.speed - 1) <= max(0.01, s.maxStretch * 0.85)
                    if (bars >= s.minBars && safeLong && (preferred == null || score > preferred.score)) {
                        preferred = Choice(e, n.cue, bars, score)
                    }
                }
            }
        }
        val c = preferred ?: best ?: return null
        val swapBar = bassSwapBar(b, sb, gb, c.entry.time, c.bars, barA, m.speed)
        val keyNote = if (MixPlannerCues.knownKey(a) && MixPlannerCues.knownKey(b)) MixPlannerCues.keyText(keyPenalty) else "unknown (not penalised)"
        return MixPlan(
            MixPlan.Style.BLEND,
            c.exit.time,
            c.entry.time,
            c.bars * barA,
            m.speed,
            c.bars * 4,
            swapBar / c.bars,
            1.0 / (c.bars * 4),
            MixPlannerCues.matchGain(a, b),
            MixPlannerCues.restore(m.speed, gb.period),
            matchA = MixPlannerCues.matchGainA(a, b),
            note = String.format(Locale.ROOT, "%s, %s, %.1f→%.1f BPM, key %s, score %.1f", c.exit.why, c.entry.why, ga.bpm, gb.bpm, keyNote, c.score),
        )
    }

    private fun lengthPreference(bars: Int, bias: Int): Double {
        val base = when (bars) {
            32 -> 2.2
            24 -> 2.0
            16 -> 1.8
            12 -> 1.4
            8 -> 1.2
            6 -> 0.6
            4 -> 0.4
            else -> 0.0
        }
        return base + bias * ((min(bars, 16) - 8) / 8.0 + max(0, bars - 16) / 16.0) * 1.6
    }

    private fun cut(
        a: TrackAnalysis,
        b: TrackAnalysis,
        sa: MixPlanner.Summary,
        sb: MixPlanner.Summary,
        ga: Grid,
        gb: Grid?,
        m: MixPlanner.TempoMatch?,
        s: MixPlanner.Settings,
        earliest: Double,
    ): MixPlan? {
        val matched = if (m != null && gb != null && abs(m.speed - 1) <= s.maxStretch) m to gb else null
        val speed = matched?.first?.speed ?: 1.0
        val restoreSec = matched?.let { MixPlannerCues.restore(it.first.speed, it.second.period) } ?: 0.0
        if (!s.durationBounds.isUnbounded) {
            val entries = if (gb != null && !b.headDown.isNaN()) MixPlannerCues.entryCues(b, sb, gb) else listOf(MixCue(b.contentStart, 0.0, "B start"))
            for (beats in intArrayOf(2, 1)) {
                val len = beats * ga.period
                if (!s.durationBounds.contains(len)) continue
                val n = entries.filter { it.time >= b.contentStart - 0.08 && it.time + len * speed <= b.contentEnd }
                    .maxByOrNull { it.score } ?: continue
                val e = MixPlannerCues.exitCues(a, sa, ga, s, earliest).filter { it.time >= earliest && it.time + len <= a.contentEnd }
                    .maxByOrNull { it.score - sa.loudCut(a, it.time + len) * if (s.djMode) 0.08 else 0.6 } ?: continue
                return MixPlan(
                    MixPlan.Style.CUT, e.time, n.time, len, speed, beats, 0.0, 1.0 / beats,
                    MixPlannerCues.matchGain(a, b), restoreSec, "cut on ${e.why}", matchA = MixPlannerCues.matchGainA(a, b),
                )
            }
            return null
        }
        val exits = MixPlannerCues.exitCues(a, sa, ga, s, earliest).filter { it.time + 2 * ga.period <= a.contentEnd + 0.01 }
            .let { all -> all.filter { MixPlannerCues.keepsLastLoud(sa, s, it.time, 0.0, 0.0, 4 * ga.period, 2) }.ifEmpty { all } }
        if (exits.isEmpty()) return null
        val entry = if (gb != null && !b.headDown.isNaN()) MixPlannerCues.entryCues(b, sb, gb).maxBy { it.score }.time else b.contentStart
        val e = exits.maxBy { it.score - sa.loudCut(a, it.time + 2 * ga.period) * if (s.djMode) 0.08 else 0.6 }
        return MixPlan(
            MixPlan.Style.CUT, e.time, entry, 2 * ga.period, speed, 2, 0.0, 0.5,
            MixPlannerCues.matchGain(a, b), restoreSec,
            "cut on ${e.why}" + if (matched != null) "" else ", no common tempo",
        )
    }

    /**
     * Between tempos too far apart to match: B enters without bass and with its top end held back,
     * unsynced; bass hands over on a downbeat of B near 60 % while A's top end closes.
     */
    private fun filterFade(
        a: TrackAnalysis,
        b: TrackAnalysis,
        sa: MixPlanner.Summary,
        sb: MixPlanner.Summary,
        ga: Grid,
        gb: Grid?,
        s: MixPlanner.Settings,
        earliest: Double,
    ): MixPlan? {
        val barA = 4 * ga.period
        val exits = MixPlannerCues.exitCues(a, sa, ga, s, earliest).filter { s.durationBounds.isUnbounded || it.time >= earliest }
        val entries = if (gb != null) MixPlannerCues.entryCues(b, sb, gb) else listOf(MixCue(b.contentStart, 1.0, "B start"))
        if (exits.isEmpty()) return null
        val wanted = s.filterSec.coerceAtLeast(2.0)
        var best: Pair<Double, MixPlan>? = null
        val lengths = if (s.durationBounds.isUnbounded) {
            doubleArrayOf(wanted, max(4.0, wanted * 0.6))
        } else {
            doubleArrayOf(wanted, max(4.0, wanted * 0.6), wanted.coerceIn(s.durationBounds.minSeconds, s.durationBounds.maxSeconds))
                .distinct().filter { it >= 2.0 && s.durationBounds.contains(it) }.toDoubleArray()
        }
        for (len in lengths) {
            for (e in exits) {
                val endA = e.time + len
                if (endA > a.contentEnd + 0.01 || endA > sa.musicEnd + barA) continue
                if (!MixPlannerCues.keepsLastLoud(sa, s, e.time, len, 0.8, barA)) continue
                val scoreA = e.score - sa.loudCut(a, endA) * (if (s.djMode) 0.08 else 0.6) - (if (len < wanted) 0.6 else 0.0)
                for (n in entries) {
                    val endB = n.time + len
                    if (endB > b.contentEnd - 10) continue
                    val co = if (sa.maxVoice == 0f || sb.maxVoice == 0f) MixPlanner.CoVocal.NONE
                    else MixPlannerCues.coVocal(a, e.time, endA, b, n.time, endB)
                    if (co.run > len * 0.5) continue
                    val score = scoreA + n.score - co.total / len * 3.0
                    if (best != null && score <= best.first) continue
                    val swapT = if (gb != null) MixPlanner.firstDown(gb, b.headDown, n.time + len * 0.6 - 2 * gb.period) else n.time + len * 0.6
                    val swap = ((swapT - n.time) / len).coerceIn(0.4, 0.8)
                    best = score to MixPlan(
                        MixPlan.Style.FADE, e.time, n.time, len, 1.0, 0, swap, (0.4 / len).coerceAtMost(0.1),
                        MixPlannerCues.matchGain(a, b), 0.0,
                        String.format(Locale.ROOT, "filtered fade: %s, %s, %.1f→%.1f BPM, score %.1f", e.why, n.why, ga.bpm, gb?.bpm ?: b.bpm, score),
                        matchA = MixPlannerCues.matchGainA(a, b),
                        filtered = true,
                    )
                }
            }
            if (best != null) break
        }
        return best?.second
    }

    private fun fade(
        a: TrackAnalysis,
        b: TrackAnalysis,
        sa: MixPlanner.Summary,
        why: String,
        seconds: Double,
        earliest: Double,
        bounds: DurationBounds = DurationBounds(),
    ): MixPlan? {
        if (!bounds.isUnbounded) {
            val minExit = max(a.contentStart, earliest)
            val gb = b.head?.takeIf { !b.headDown.isNaN() }
            val first = if (gb != null) MixPlanner.firstDown(gb, b.headDown, b.contentStart - 0.08) else b.contentStart
            val wanted = minOf(seconds.coerceIn(bounds.minSeconds, bounds.maxSeconds), a.contentEnd - a.contentStart)
            if (wanted <= 0.05 || !bounds.contains(wanted)) return null
            for (entry in listOf(first, b.contentStart).distinct()) {
                val len = minOf(wanted, a.contentEnd - minExit, b.contentEnd - entry)
                if (len <= 0.05 || !bounds.contains(len)) continue
                val target = max(minExit, min(sa.musicEnd - len, a.contentEnd - len))
                val exit = a.barStarts.lastOrNull { it <= target && it >= max(minExit, target - 6) } ?: target
                if (exit + len > a.contentEnd) continue
                return MixPlan(
                    MixPlan.Style.FADE, exit, entry, len, 1.0, 0, 0.5, 0.1,
                    MixPlannerCues.matchGain(a, b), 0.0, "fade: $why", matchA = MixPlannerCues.matchGainA(a, b),
                )
            }
            return null
        }
        val minExit = max(a.contentStart, earliest)
        val wanted = min(seconds, (a.contentEnd - a.contentStart) / 4).coerceAtLeast(0.05)
        val target = max(minExit, sa.musicEnd - wanted)
        val exit = a.barStarts.lastOrNull { it <= target && it >= max(minExit, target - 6) } ?: target
        val gb = b.head?.takeIf { !b.headDown.isNaN() }
        val entry = if (gb != null) MixPlanner.firstDown(gb, b.headDown, b.contentStart - 0.08) else b.contentStart
        val len = minOf(wanted, a.contentEnd - exit, b.contentEnd - entry)
        if (len <= 0.05) return null
        return MixPlan(
            MixPlan.Style.FADE, exit, entry, len, 1.0, 0, 0.5, 0.1,
            MixPlannerCues.matchGain(a, b), 0.0, "fade: $why", matchA = MixPlannerCues.matchGainA(a, b),
        )
    }
}
