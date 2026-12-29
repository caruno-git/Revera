/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Plans transitions on checked beat grids, local section boundaries and aligned voice-like activity. */
object MixPlanner {
    class Settings(
        /** Largest tempo change applied to B, as a share (0.08 = 8 %). */
        val maxStretch: Double = 0.08,
        /** Longest mix, seconds, in addition to [maxBars]. */
        val maxSec: Double = 32.0,
        /** Fade length without a beat grid, seconds. */
        val fadeSec: Double = 6.0,
        /** -1 short, 0 balanced, 1 long. */
        val lengthBias: Int = 0,
        /** BLEND chooses a safe beat blend, then a cut or fade; CUT and FADE request those styles. */
        val style: MixPlan.Style = MixPlan.Style.BLEND,
        /** Prefer at least these bars when a musically safe blend of that length fits. */
        val minBars: Int = 2,
        val maxBars: Int = 16,
        /** 0 ignores keys, 2 strongly discourages known harmonic clashes. Unknown is not a clash. */
        val keyWeight: Double = 1.0,
        val smoothSec: Double = 8.0,
        /** Allow a structural exit earlier in the second half, never before A's last loud section. */
        val djMode: Boolean = false,
        /** Filtered fade between tempos too far apart to match, seconds. */
        val filterSec: Double = 10.0,
        /** Limits on A's timeline; apply DurationBounds.forPlaybackRate for a listener speed other than 1. */
        val durationBounds: DurationBounds = DurationBounds(),
    )

    class TempoMatch(val speed: Double, val beatsPerB: Double)

    internal class CoVocal(val run: Double, val total: Double) {
        companion object {
            val NONE = CoVocal(0.0, 0.0)
        }
    }

    /**
     * Cheap per-song quantities, once per immutable analysis: no sorting, powers, whole-song scans
     * or level windows in the candidate loop. Values do not reference the weak map's key.
     */
    internal class Summary(a: TrackAnalysis) {
        val loud = a.barDb.sortedArray().let { if (it.isEmpty()) -20.0 else it[(it.size * 0.7).toInt()].toDouble() }
        private val level = prefix(a.barDb)
        private val low = prefix(a.barLowDb)
        private val high = prefix(a.barHighDb)
        private val loudTail = IntArray(a.bars + 1)
        private val drops = DoubleArray(a.bars)
        val maxVoice = a.barVocalRisk.maxOrNull() ?: 0f
        val noveltyMean = a.barNovelty.average().takeIf { it > 0 } ?: 0.0
        val musicEnd: Double

        /** End of A's final loud section (at least 4 loud bars: its last chorus, or its last verse). */
        val lastLoudEnd: Double

        init {
            var last = -1
            for (i in a.bars - 1 downTo 0) {
                loudTail[i] = loudTail[i + 1] + if (a.barDb[i] > loud - 4) 1 else 0
                if (last < 0 && a.barDb[i] > loud - 15) last = i
            }
            musicEnd = if (last < 0) a.contentEnd else min(a.contentEnd, a.barEnd(last))
            val hot = BooleanArray(a.bars) { a.barDb[it] >= loud - 3 }
            fun isHot(i: Int) = i in 0 until a.bars && (hot[i] || (i > 0 && i + 1 < a.bars && hot[i - 1] && hot[i + 1]))
            var keep = a.contentStart
            for (i in a.bars - 1 downTo 3) {
                if ((i - 3..i).all(::isHot)) {
                    keep = a.barEnd(i)
                    break
                }
            }
            lastLoudEnd = keep
            for (i in 2 until a.bars) {
                val db = levelBars(i, i + 4) - levelBars(i - 4, i)
                val bass = mean(low, i, i + 4) - mean(low, i - 4, i)
                drops[i] = ((max(0.0, db) + 0.5 * max(0.0, bass)) / 4).coerceIn(0.0, 2.0)
            }
        }

        fun levelBars(from: Int, to: Int): Double = mean(level, from, to)

        fun levelAt(a: TrackAnalysis, from: Double, to: Double): Double {
            val i = max(0, a.barAt(from))
            val j = max(i + 1, a.barAt(to))
            return levelBars(i, j) - loud
        }

        fun loudCut(a: TrackAnalysis, end: Double): Int = loudTail[(a.barAt(end) + 1).coerceIn(0, a.bars)]

        fun softTexture(a: TrackAnalysis, from: Double, to: Double): Boolean {
            val lo = max(0, a.barAt(from))
            val hi = max(lo + 1, a.barAt(to)).coerceAtMost(a.bars)
            if (hi <= lo) return false
            val db = levelBars(lo, hi)
            if (mean(low, lo, hi) - db > -15 || mean(high, lo, hi) - db > -12) return false
            var voice = 0.0
            for (i in lo until hi) voice += a.barVocalRisk.getOrElse(i) { 0f }
            return voice / (hi - lo) < 0.35
        }

        fun dropAt(a: TrackAnalysis, time: Double): Double {
            val i = MixPlannerCues.nearestBar(a, time)
            if (i < 2) return 0.0
            val bar = if (i + 1 < a.bars) a.barStarts[i + 1] - a.barStarts[i] else 2.0
            return if (abs(a.barStarts[i] - time) > bar / 2) 0.0 else drops[i]
        }

        private fun prefix(x: FloatArray): DoubleArray = DoubleArray(x.size + 1).also { out ->
            for (i in x.indices) out[i + 1] = out[i] + 10.0.pow(x[i] / 10.0)
        }

        private fun mean(p: DoubleArray, from: Int, to: Int): Double {
            val lo = from.coerceIn(0, p.lastIndex)
            val hi = to.coerceIn(lo, p.lastIndex)
            return if (hi == lo) -60.0 else 10 * Math.log10(((p[hi] - p[lo]) / (hi - lo)).coerceAtLeast(1e-12))
        }
    }

    private val summaries = WeakHashMap<TrackAnalysis, Summary>()

    internal fun summary(a: TrackAnalysis): Summary = synchronized(summaries) { summaries.getOrPut(a) { Summary(a) } }

    fun plan(a: TrackAnalysis, b: TrackAnalysis, s: Settings = Settings()): MixPlan {
        require(s.durationBounds.isUnbounded) { "use planBounded for explicit duration constraints; no plan may fit" }
        return planAfter(a, b, a.contentStart, s) ?: MixPlan(
            MixPlan.Style.FADE, a.contentStart, b.contentStart,
            0.05, 1.0, 0, 0.5, 0.1, MixPlannerCues.matchGain(a, b), 0.0, "no remaining audio",
        )
    }

    fun planBounded(a: TrackAnalysis, b: TrackAnalysis, s: Settings = Settings()): MixPlan? =
        planAfter(a, b, a.contentStart, s)

    /**
     * A plan whose exit is at or after [earliestExit] (A seconds). A missed cue is never returned
     * again. The caller includes its preparation/run-up lead; null means A has no useful time left.
     */
    fun planAfter(a: TrackAnalysis, b: TrackAnalysis, earliestExit: Double, s: Settings = Settings()): MixPlan? =
        MixPlannerTransitions.planAfter(a, b, earliestExit, s)

    /** Next: a short mix from the next downbeat; either analysis may be unavailable. */
    fun planSkip(a: TrackAnalysis?, b: TrackAnalysis?, now: Double, lead: Double, s: Settings = Settings()): MixPlan =
        MixPlannerSkip.planSkip(a, b, now, lead, s)

    /** Nullable skip API: candidates are checked before selection, never shortened after locking. */
    fun planSkipBounded(a: TrackAnalysis?, b: TrackAnalysis?, now: Double, lead: Double, s: Settings = Settings()): MixPlan? =
        MixPlannerSkip.planSkipBounded(a, b, now, lead, s)

    /** Real skip mix aligned to downbeats or phrases, or null without both checked grids. */
    fun planSkipFull(a: TrackAnalysis?, b: TrackAnalysis?, now: Double, lead: Double, s: Settings = Settings(), window: Double = 4.0): MixPlan? =
        MixPlannerSkip.planSkipFull(a, b, now, lead, s, window)

    fun tempoMatch(bpmA: Double, bpmB: Double): TempoMatch =
        listOf(0.5, 1.0, 2.0).map { m -> TempoMatch(bpmA / (bpmB * m), m) }.minBy { abs(ln(it.speed)) }

    internal fun bassSwapBar(
        b: TrackAnalysis,
        sb: Summary,
        gb: Grid,
        entry: Double,
        bars: Int,
        barA: Double,
        speed: Double,
        down: Double = b.headDown,
    ): Double = MixPlannerTransitions.bassSwapBar(b, sb, gb, entry, bars, barA, speed, down)

    fun musicEnd(a: TrackAnalysis): Double = summary(a).musicEnd

    /** Where Session DJ may start leaving A at the earliest: its last loud section kept. */
    fun lastLoudEnd(a: TrackAnalysis): Double = summary(a).lastLoudEnd

    fun firstDown(g: Grid, down: Double, from: Double): Double {
        val bar = 4 * g.period
        return down + ceil((from - down) / bar - 1e-6) * bar
    }

    internal fun vocalOverlap(a: TrackAnalysis, a0: Double, a1: Double, b: TrackAnalysis, b0: Double, b1: Double): Double =
        MixPlannerCues.vocalOverlap(a, a0, a1, b, b0, b1)

    internal fun coVocal(a: TrackAnalysis, a0: Double, a1: Double, b: TrackAnalysis, b0: Double, b1: Double): CoVocal =
        MixPlannerCues.coVocal(a, a0, a1, b, b0, b1)

    /** Same/neighbouring Camelot keys: 0; two steps: 1; further: 2. Unknown carries no clash evidence. */
    fun keyDistance(a: TrackAnalysis, b: TrackAnalysis): Double = MixPlannerCues.keyDistance(a, b)

    fun camelot(key: Int): Pair<Int, Boolean> = MixPlannerCues.camelot(key)
}
