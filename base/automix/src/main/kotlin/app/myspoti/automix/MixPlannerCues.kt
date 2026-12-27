/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Candidate transition cue on either outgoing or incoming song. */
internal class MixCue(
    val time: Double,
    val score: Double,
    val label: String,
    val strongBeat: Double = Double.NaN,
) {
    // Formatting every discarded cue costs more than its score on a cold Android runtime.
    val why: String
        get() = if (strongBeat.isNaN()) String.format(Locale.ROOT, "%s at %.1f", label, time)
        else String.format(Locale.ROOT, "B from %.1f for its strong beat at %.1f", time, strongBeat)
}

/** Cue discovery, harmonic distance, loudness matching, and vocal-overlap analysis for [MixPlanner]. */
internal object MixPlannerCues {
    /** Per-bar voice-like risk from which a bar counts as sung or rapped (see [VocalRisk]). */
    const val VOICE = 0.6f

    /** Grid (and one of its downbeats) holding at A's time [t]. */
    fun gridAt(a: TrackAnalysis, t: Double): Pair<Grid, Double>? {
        val tail = a.tail?.takeIf { !a.tailDown.isNaN() && t >= max(it.first, a.contentEnd - Analyzer.TAIL_SEC) && t < it.last }
        if (tail != null) return tail to a.tailDown
        val head = a.head?.takeIf { !a.headDown.isNaN() && t < it.last && (a.steady || t <= a.contentStart + Analyzer.HEAD_SEC) }
        return head?.let { it to a.headDown }
    }

    fun exitCues(a: TrackAnalysis, sa: MixPlanner.Summary, g: Grid, s: MixPlanner.Settings, earliest: Double): List<MixCue> {
        val end = sa.musicEnd
        // Session DJ: B may come in under A's last loud section, but A is not let go before its end.
        val longest = min(s.maxSec, max(2, s.maxBars) * 4 * g.period)
        val from = maxOf(
            a.contentStart + (end - a.contentStart) * 0.5,
            end - if (s.djMode) 180 else 90,
            g.first,
            earliest,
            if (s.djMode) sa.lastLoudEnd - longest * 0.75 - 8 * 4 * g.period else 0.0,
        )
        val to = min(end, g.last) - 2 * g.period
        val out = ArrayList<MixCue>()
        var t = MixPlanner.firstDown(g, a.tailDown, from)
        while (t <= to) {
            val bar = a.barAt(t + 0.05)
            var score = 0.0
            var label = "A bar"
            if (bar >= 0) {
                val pos = a.phrasePos(bar)
                score += when (pos) {
                    0 -> 1.4
                    4 -> 0.6
                    else -> 0.0
                }
                val section = a.sectionStrength(bar)
                score += section * if (s.djMode) 2.0 else 0.8
                score += a.barNovelty.getOrElse(bar) { 0f }.toDouble().coerceIn(0.0, 3.0) * 0.25
                val before = sa.levelBars(bar - 4, bar)
                val after = sa.levelBars(bar, bar + 4)
                if (before - after > 3) {
                    score += 1.5
                    label = "A outro"
                } else if (section > 0) {
                    label = "A section"
                } else if (pos == 0) {
                    label = "A phrase"
                } else if (pos == 4) {
                    label = "A half phrase"
                }
                if (after < sa.loud - 12) score -= 0.5
            }
            score += (t - from) / max(1.0, to - from) * if (s.djMode) 0.25 else 1.5
            out.add(MixCue(t, score, label))
            t += 4 * g.period
        }
        return out
    }

    fun drops(b: TrackAnalysis, sb: MixPlanner.Summary, g: Grid): List<Double> {
        val out = ArrayList<Double>()
        var t = MixPlanner.firstDown(g, b.headDown, b.contentStart + 4 * g.period)
        while (t < b.contentStart + 96 && t < g.last) {
            if (sb.dropAt(b, t) >= 0.5) out.add(t)
            t += 4 * g.period
        }
        return out
    }

    fun dropEntries(b: TrackAnalysis, g: Grid, drops: List<Double>, lengthB: Double): List<MixCue> =
        drops.mapNotNull { d ->
            val n = d - lengthB
            if (n < b.contentStart - 0.1) return@mapNotNull null
            val down = MixPlanner.firstDown(g, b.headDown, n - 2 * g.period)
            if (abs(down - n) > 0.1 * g.period) null
            else MixCue(down, 1.5 - (down - b.contentStart) / 25.0, "B from", d)
        }

    fun entryCues(b: TrackAnalysis, sb: MixPlanner.Summary, g: Grid): List<MixCue> {
        val first = MixPlanner.firstDown(g, b.headDown, b.contentStart - 0.08)
        val out = arrayListOf(MixCue(first, 1.0, "B first downbeat"))
        var t = first + 4 * g.period
        while (t < b.contentStart + 40 && t < b.contentEnd / 3 && t < g.last - 8 * g.period) {
            val bar = b.barAt(t + 0.05)
            if (bar >= 0 && (b.phrasePos(bar) == 0 || b.sectionStrength(bar) > 0)) {
                val quiet = sb.levelBars(0, bar) < sb.loud - 9
                out.add(
                    MixCue(
                        t,
                        1.5 + b.sectionStrength(bar) * 0.5 - (t - b.contentStart) / (if (quiet) 30.0 else 12.0),
                        "B phrase",
                    ),
                )
            }
            t += 4 * g.period
        }
        return out
    }

    /**
     * Session DJ leaves A early only after its last loud section: A is still clearly heard ([release],
     * share of the mix where its fade is well under way) until at most [bars] bars before that section ends.
     */
    fun keepsLastLoud(
        sa: MixPlanner.Summary,
        s: MixPlanner.Settings,
        exit: Double,
        len: Double,
        release: Double,
        bar: Double,
        bars: Int = 8,
    ): Boolean = !s.djMode || exit + len * release >= sa.lastLoudEnd - bars * bar

    fun nearestBar(a: TrackAnalysis, t: Double): Int {
        val i = a.barAt(t)
        if (i < 0) return if (a.bars == 0) -1 else 0
        return if (i + 1 < a.bars && t - a.barStarts[i] > a.barStarts[i + 1] - t) i + 1 else i
    }

    fun changeNear(b: TrackAnalysis, sb: MixPlanner.Summary, t: Double, bar: Double): Double {
        val i = b.barAt(t + 0.05)
        if (i < 0 || sb.noveltyMean <= 0) return 0.0
        var top = 0.0
        for (j in max(0, i - 1)..min(b.bars - 1, i + 1)) {
            if (abs(b.barStarts[j] - t) <= bar * 1.01) top = max(top, b.barNovelty[j] / sb.noveltyMean)
        }
        return (top - 1).coerceIn(0.0, 2.0)
    }

    /**
     * Voice-like activity at the same audible moments, after B's time mapping. Integrates over bar
     * boundaries, with less weight at the very quiet ends of the blend.
     */
    fun vocalOverlap(a: TrackAnalysis, a0: Double, a1: Double, b: TrackAnalysis, b0: Double, b1: Double): Double {
        if (a1 <= a0 || b1 <= b0 || a.bars == 0 || b.bars == 0) return 0.0
        val speed = (b1 - b0) / (a1 - a0)
        val invSpan = 1.0 / (a1 - a0)
        var t = a0
        var ia = a.barAt(t + 1e-6)
        var ib = b.barAt(b0 + 1e-6)
        var overlap = 0.0
        var weight = 0.0
        while (t < a1 - 1e-6) {
            if (ia < 0 || ib < 0) return 0.0
            val to = minOf(a1, a.barEnd(ia), a0 + (b.barEnd(ib) - b0) / speed)
            if (to <= t + 1e-7) break
            val x = ((t + to) * 0.5 - a0) * invSpan
            val audible = 4 * x * (1 - x)
            val w = (to - t) * audible
            val va = a.riskAt(ia).toDouble().coerceIn(0.0, 1.0)
            val vb = b.riskAt(ib).toDouble().coerceIn(0.0, 1.0)
            overlap += va * vb * w
            weight += w
            t = to
            ia = a.barFrom(ia, t + 1e-6)
            ib = b.barFrom(ib, b0 + (t - a0) * speed + 1e-6)
        }
        return if (weight > 0) overlap / weight else 0.0
    }

    /**
     * Simultaneous voice-like activity in the audible middle (15-85 %) of a mix, returning longest
     * contiguous run and total seconds in A's timeline.
     */
    fun coVocal(a: TrackAnalysis, a0: Double, a1: Double, b: TrackAnalysis, b0: Double, b1: Double): MixPlanner.CoVocal {
        if (a1 <= a0 || b1 <= b0 || a.bars == 0 || b.bars == 0) return MixPlanner.CoVocal.NONE
        val speed = (b1 - b0) / (a1 - a0)
        val lo = a0 + (a1 - a0) * 0.15
        val hi = a0 + (a1 - a0) * 0.85
        var t = lo
        var run = 0.0
        var top = 0.0
        var total = 0.0
        var ia = a.barAt(t + 1e-6)
        var ib = b.barAt(b0 + (t - a0) * speed + 1e-6)
        while (t < hi - 1e-6) {
            if (ia < 0 || ib < 0) break
            val to = minOf(hi, a.barEnd(ia), a0 + (b.barEnd(ib) - b0) / speed)
            if (to <= t + 1e-7) break
            if (a.riskAt(ia) >= VOICE && b.riskAt(ib) >= VOICE) {
                run += to - t
                total += to - t
                top = max(top, run)
            } else {
                run = 0.0
            }
            t = to
            ia = a.barFrom(ia, t + 1e-6)
            ib = b.barFrom(ib, b0 + (t - a0) * speed + 1e-6)
        }
        return MixPlanner.CoVocal(top, total)
    }

    fun knownKey(a: TrackAnalysis): Boolean = a.key >= 0 && a.keyStrength >= 0.5

    /** Same/neighbouring Camelot keys: 0; two steps: 1; further: 2. Unknown carries no clash evidence. */
    fun keyDistance(a: TrackAnalysis, b: TrackAnalysis): Double {
        if (!knownKey(a) || !knownKey(b)) return 0.0
        val (na, la) = camelot(a.key)
        val (nb, lb) = camelot(b.key)
        val d = min(Math.floorMod(na - nb, 12), Math.floorMod(nb - na, 12)) + if (la != lb) 1 else 0
        return when {
            d <= 1 -> 0.0
            d == 2 -> 1.0
            else -> 2.0
        }
    }

    fun camelot(key: Int): Pair<Int, Boolean> {
        val major = key < 12
        val tonic = if (major) key else Math.floorMod(key - 12 + 3, 12)
        return (Math.floorMod(tonic * 7 + 7, 12) + 1) to major
    }

    fun keyText(d: Double): String = when (d) {
        0.0 -> "compatible"
        1.0 -> "near"
        else -> "clash"
    }

    fun matchGain(a: TrackAnalysis, b: TrackAnalysis): Double {
        val d = a.loudnessDb - b.loudnessDb
        return if (d < -1.5) 10.0.pow(max(d, -6.0) / 20.0) else 1.0
    }

    fun matchGainA(a: TrackAnalysis, b: TrackAnalysis): Double {
        val d = a.loudnessDb - b.loudnessDb
        return if (d > 1.5) 10.0.pow(-min(d, 6.0) / 20.0) else 1.0
    }

    fun restore(speed: Double, period: Double): Double {
        // About 0.1 % a beat, 16 beats at least, so tempo returns smoothly without a sudden drop.
        val beats = max(16.0, abs(speed - 1) / 0.001)
        return if (abs(speed - 1) < 1e-4) 0.0 else (beats * period).let { (it * 10).roundToInt() / 10.0 }
    }

    private fun TrackAnalysis.barFrom(i: Int, t: Double): Int {
        var j = i
        while (j + 1 < bars && barStarts[j + 1] <= t) j++
        return j
    }

    private fun TrackAnalysis.riskAt(i: Int): Float = if (i < barVocalRisk.size) barVocalRisk[i] else 0f
}
