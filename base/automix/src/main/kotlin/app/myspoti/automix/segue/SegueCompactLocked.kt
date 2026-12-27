/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import app.myspoti.automix.DurationBounds
import app.myspoti.automix.Grid
import app.myspoti.automix.MixPlanner
import app.myspoti.automix.TrackAnalysis
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** One side's stretch and what its place costs in [CompactLockedPlanner]. */
internal class CompactPlaced(val stretch: Stretch, val index: Int, val cost: Double, val levelDb: Double?)

/** A beat-locked transition candidate chosen by [CompactLockedPlanner]. */
internal class CompactCandidate(
    val exit: CompactPlaced,
    val entry: CompactPlaced,
    val bars: Int,
    val ratePpm: Long,
    val phaseUs: Long?,
    val score: Double,
)

/** Beat-locked candidate enumeration, scoring, and shape selection for [CompactPolicy]. */
internal class CompactLockedPlanner(
    private val r: SegueRequest,
    private val bounds: DurationBounds,
    private val sa: MixPlanner.Summary,
    private val sb: MixPlanner.Summary,
    private val attempts: MutableList<SegueAttempt>,
) {
    private val a = r.a
    private val b = r.b
    private val t = r.tuning
    private val voices = sa.maxVoice != 0f && sb.maxVoice != 0f
    private val doubledA by lazy { Stretches.doubled(a.modelBeats) }
    private val doubledB by lazy { Stretches.doubled(b.modelBeats) }
    private val exitCache = HashMap<Long, Stretch?>()
    private val entryCache = HashMap<Long, Stretch?>()

    /** Where the outgoing song's music ends for placing an exit ([CompactTuning.exitLandmark]). */
    private val exitEnd: Double = when (t.compact.exitLandmark) {
        1 -> a.duration
        2 -> sa.musicEnd
        else -> a.contentEnd
    }

    private fun fail(cause: SegueCause, detail: String = ""): CompactCandidate? {
        attempts += SegueAttempt(SegueLevel.LOCKED_SHORT, cause, detail)
        return null
    }

    /**
     * A song's beat can be relied on: with the beat model's own beats, each stretch is judged on
     * them when it is measured; without them, the grid of the song's end or start must hold as a whole.
     */
    private fun reliable(g: Grid, s: TrackAnalysis): Boolean =
        s.modelBeats.isNotEmpty() || (g.count >= t.gridMinBeats && g.steadiness >= t.gridMinSteadiness && g.driftMs <= t.gridMaxDriftMs)

    /**
     * How many of this song's measured bars make one bar at the tempo window's metrical level:
     * a beat tracked at half or double the usual level for its music is folded into the window
     * ([CompactTuning.foldFromBpm], off at 0).
     */
    private fun ourBarsPerBar(g: Grid): Double {
        val from = t.compact.foldFromBpm
        if (from <= 0) return 1.0
        var bpm = g.bpm
        var m = 1.0
        while (bpm < from && m > 0.5) {
            bpm *= 2
            m /= 2
        }
        while (bpm >= 2 * from && m < 2) {
            bpm /= 2
            m *= 2
        }
        return m
    }

    /**
     * Two beats a metrical level apart, as a tracker often places them on music a listener hears
     * at one tempo: the slower song counts each of its bars as two when the faster tempo is in
     * [CompactTuning.pairFoldMinBpm, CompactTuning.pairFoldMaxBpm] (off at 0).
     */
    private fun pairLevel(bpmA: Double, bpmB: Double, limit: Double): Pair<Double, Double>? {
        if (t.compact.pairFoldMaxBpm <= 0) return null
        val ratio = bpmB / bpmA
        val fast = max(bpmA, bpmB)
        if (fast < t.compact.pairFoldMinBpm || fast > t.compact.pairFoldMaxBpm) return null
        return when {
            abs(ratio / 2 - 1) <= limit -> 0.5 to 1.0
            abs(ratio * 2 - 1) <= limit -> 1.0 to 0.5
            else -> null
        }
    }

    fun select(): CompactCandidate? {
        val ga = a.tail
        val gb = b.head
        // A song whose beat cannot be relied on is never locked, whatever its partner.
        if (ga == null || !reliable(ga, a)) return fail(SegueCause.NO_GRID, "outgoing")
        if (gb == null || !reliable(gb, b)) return fail(SegueCause.NO_GRID, "incoming")
        val limit = min(t.compact.lockMaxTempo, (r.maxRatePpm ?: Long.MAX_VALUE) / SegueFormat.RATE_NOMINAL.toDouble())
        val lengths = generateSequence(t.compact.shortestBars) { it * 2 }
            .takeWhile { it <= t.compact.longestBars }
            .filter { it <= (r.maxBars ?: Int.MAX_VALUE) }
            .toList()
        if (lengths.isEmpty() || t.compact.shortestBars <= 0) return fail(SegueCause.LENGTH_NOT_ALLOWED)
        val key = if (r.harmonic && CompactPolicy.keyClash(a, b)) t.compact.keyCost else 0.0
        var ma = ourBarsPerBar(ga)
        var mb = ourBarsPerBar(gb)
        pairLevel(ga.bpm / ma, gb.bpm / mb, limit)?.let { (fa, fb) ->
            ma *= fa
            mb *= fb
        }
        var best: CompactCandidate? = null
        var exitsSeen = false
        var entriesSeen = false
        var rateOk = false
        var closest = Double.MAX_VALUE
        for (bars in lengths) {
            val barsA = bars * ma
            val barsB = bars * mb
            if (barsA < 1 || barsB < 1 || barsA % 1.0 != 0.0 || barsB % 1.0 != 0.0) continue
            val outs = exits(barsA.toInt(), bars).filter { bounds.containsUs(SegueMath.secToUs(it.stretch.lengthSec)) }
            val ins = entries(barsB.toInt(), mb)
            exitsSeen = exitsSeen || outs.isNotEmpty()
            entriesSeen = entriesSeen || ins.isNotEmpty()
            for (e in outs) for (n in ins) {
                val rate = n.stretch.lengthSec / e.stretch.lengthSec
                // The bars as they are: a song in half or double time against the other is not locked.
                val dev = abs(rate - 1)
                closest = min(closest, dev)
                if (dev > limit) continue
                rateOk = true
                val phase = Stretches.phase(e.stretch, n.stretch, rate)
                if (!CompactPolicy.phaseAllowed(phase, t)) continue
                val raw = 4.0 - CompactPolicy.lengthCost(e.stretch.lengthSec, t) - key - tempoCost(dev) - e.cost - n.cost -
                    clash(e.stretch, n.stretch) - LocalLevels.placementCost(e.levelDb, n.levelDb, t.compact.step)
                val score = Math.round(raw / t.compact.step) * t.compact.step
                val candidate = CompactCandidate(e, n, bars, (rate * SegueFormat.RATE_NOMINAL).roundToLong(), phase?.first, score)
                if (best == null || better(candidate, best)) best = candidate
            }
        }
        if (best != null) return best
        return when {
            !exitsSeen -> fail(
                if (r.durationBounds.isUnbounded) SegueCause.NO_GRID else SegueCause.LENGTH_NOT_ALLOWED,
                if (r.durationBounds.isUnbounded) "no outgoing stretch" else "no outgoing stretch within duration bounds",
            )
            !entriesSeen -> fail(SegueCause.NO_GRID, "no incoming stretch")
            !rateOk -> fail(SegueCause.TEMPO_OUT_OF_REACH, String.format(Locale.ROOT, "%.1f %%", closest * 100))
            else -> fail(SegueCause.GUARDS, "phase")
        }
    }

    /** A higher score; at equal scores the longer window, then the earlier exit, then the earlier entry. */
    private fun better(c: CompactCandidate, o: CompactCandidate): Boolean {
        val eps = t.compact.step * 1e-3
        if (c.score > o.score + eps) return true
        if (c.score < o.score - eps) return false
        if (c.bars != o.bars) return c.bars > o.bars
        if (c.exit.stretch.startUs != o.exit.stretch.startUs) return c.exit.stretch.startUs < o.exit.stretch.startUs
        return c.entry.stretch.startUs < o.entry.stretch.startUs
    }

    private fun tempoCost(dev: Double): Double =
        if (dev <= t.compact.lockFreeTempo) 0.0
        else t.compact.tempoCost * ((dev - t.compact.lockFreeTempo) / max(1e-6, t.compact.lockMaxTempo - t.compact.lockFreeTempo)).coerceIn(0.0, 1.0)

    /** Two voices heard together inside the window, up to the full cost from two seconds of it. */
    private fun clash(e: Stretch, n: Stretch): Double {
        if (!voices) return 0.0
        val co = MixPlanner.coVocal(a, e.start, e.end, b, n.start, n.end)
        return t.compact.clashCost * (co.total / 2.0).coerceIn(0.0, 1.0)
    }

    private fun sung(s: TrackAnalysis, from: Int, to: Int): Int {
        var n = 0
        for (i in max(0, from) until min(s.bars, to)) if (s.barVocalRisk.getOrElse(i) { 0f } >= t.voiceBarRisk) n++
        return n
    }

    /** Bars too weak to carry their own beat: quiet against the song, or with too few model beats. */
    private fun weak(s: TrackAnalysis, sum: MixPlanner.Summary, bar: Int, bars: Int): Boolean {
        if (sum.levelBars(bar, bar + bars) <= sum.loud - t.compact.extendQuietDb) return true
        if (s.modelBeats.isEmpty() || bar >= s.bars) return false
        val from = s.barStarts[bar]
        val to = if (bar + bars < s.bars) s.barStarts[bar + bars] else s.contentEnd
        val n = s.modelBeats.count { it >= from - 0.05 && it < to - 0.05 }
        return n < t.stretchMinBeatShare * 4 * bars
    }

    private fun stretch(s: TrackAnalysis, sum: MixPlanner.Summary, bar: Int, bars: Int, metre: Double, fromAfter: Boolean): Stretch? =
        Stretches.measure(s, bar, bars, metre, t)
            ?: halfModel(s, bar, bars, metre)
            ?: if (t.compact.extendGapBars >= 0 && bars <= t.compact.extendMaxBars && weak(s, sum, bar, bars)) {
                Stretches.extended(s, bar, bars, metre, t, fromAfter, t.compact.extendGapBars)
            } else {
                null
            }

    private fun halfModel(s: TrackAnalysis, bar: Int, bars: Int, metre: Double): Stretch? {
        if (!t.compact.halfModelBeats || s.modelBeats.isEmpty()) return null
        val n = Stretches.count(s, s.modelBeats, bar, bars)
        if (abs(n - 2 * bars) <= 1) return Stretches.measure(s, bar, bars, metre, t, if (s === a) doubledA else doubledB)
        if (abs(n - 8 * bars) <= 2) return Stretches.measure(s, bar, bars, metre, t, Stretches.halved(s, s.modelBeats, bar, bars))
        return null
    }

    private fun exits(ourBars: Int, bars: Int): List<CompactPlaced> {
        val floorUs = max(r.earliestExitUs, SegueMath.secToUs(a.duration * t.compact.exitMinShare))
        val durationUs = SegueMath.secToUs(a.duration)
        val out = ArrayList<CompactPlaced>()
        for (i in 0 until a.bars) {
            if (SegueMath.secToUs(a.barStarts[i]) < floorUs - 50_000) continue
            val s = exitCache.getOrPut(i.toLong() * 1000 + ourBars) {
                stretch(a, sa, i, ourBars, a.tailMetre.toDouble(), fromAfter = false)
            } ?: continue
            if (s.startUs < floorUs || SegueMath.secToUs(s.end) > durationUs) continue
            val barSec = s.lengthSec / bars
            val gap = (exitEnd - s.end) / barSec
            if (gap < -t.compact.exitPastBars || gap > t.compact.exitFarBars) continue
            val place = when {
                gap < t.compact.exitBestFrom -> 1.0
                gap <= t.compact.exitBestTo -> 0.0
                gap <= t.compact.exitNearBars -> ceil((gap - t.compact.exitBestTo) / ((t.compact.exitNearBars - t.compact.exitBestTo) / 2))
                else -> 6.0
            }
            val endBar = i + ourBars
            val rest = min(4, sung(a, endBar, a.bars)) +
                (if (a.bars - endBar >= 2 && sa.levelBars(endBar, a.bars) >= sa.loud - t.compact.restLoudDb) 1 else 0)
            out += CompactPlaced(
                s, i,
                (place + rest + (if (s.carried) t.compact.extendSteps else 0)) * t.compact.step,
                LocalLevels.level(a, s.start, s.end),
            )
        }
        return out
    }

    /** Bar where B arrives after a long quiet opening; null for a short or loud opening. */
    private fun arrival(first: Int, perBar: Double): Int? {
        val minBars = (t.compact.introMinBars * perBar).toInt()
        for (i in first + minBars until b.bars) {
            if (b.barStarts[i] > b.duration * t.compact.entryMaxShare) return null
            val opening = sb.levelBars(first, i)
            val next = sb.levelBars(i, i + 1)
            if (next >= sb.loud - t.compact.introLoudDb || next >= opening + t.compact.introQuietDb) {
                return i.takeIf { opening <= sb.loud - t.compact.introQuietDb }
            }
            if (opening > sb.loud - t.compact.introQuietDb) return null
        }
        return null
    }

    private fun entries(ourBars: Int, perBar: Double): List<CompactPlaced> {
        val first = (0 until b.bars).firstOrNull { b.barStarts[it] >= b.contentStart - 0.08 } ?: return emptyList()
        val out = ArrayList<CompactPlaced>()
        val arrives = arrival(first, perBar)
        if (arrives != null) {
            for (i in arrives - (2 * perBar).toInt()..arrives) {
                if (i <= first || i + ourBars >= b.bars) continue
                val s = entryCache.getOrPut(i.toLong() * 1000 + ourBars) {
                    stretch(b, sb, i, ourBars, b.headMetre.toDouble(), fromAfter = true)
                } ?: continue
                val off = if (i == arrives) 0 else 1
                out += CompactPlaced(
                    s, i,
                    (off + 2 * min(2, sung(b, first, i)) + (if (s.carried) t.compact.extendSteps else 0)) * t.compact.step,
                    LocalLevels.level(b, s.start, s.end),
                )
            }
        }
        val inside = if (arrives != null) t.compact.introSteps else 0
        for (j in 0..(t.compact.entryLastBar * perBar).toInt()) {
            val i = first + j
            if (i >= b.bars || b.barStarts[i] > b.duration * t.compact.entryMaxShare) break
            if (arrives != null && i >= arrives - (2 * perBar).toInt()) break
            val k = (j / perBar).toInt()
            val s = entryCache.getOrPut(i.toLong() * 1000 + ourBars) {
                stretch(b, sb, i, ourBars, b.headMetre.toDouble(), fromAfter = true)
            } ?: continue
            val place = when {
                k in t.compact.entryBestFrom..t.compact.entryBestTo -> 0
                k == t.compact.entryBestFrom - 1 || k == t.compact.entryBestTo + 1 -> 1
                k < t.compact.entryBestFrom || k <= t.compact.entryBestTo + 4 -> 2
                else -> 3
            }
            val quiet = j > 0 && sb.levelBars(first, i) <= sb.levelBars(i, i + ourBars) - t.compact.quietIntroDb
            out += CompactPlaced(
                s, i,
                (place + inside + 2 * min(2, sung(b, first, i)) - (if (quiet) t.compact.quietSteps else 0) + (if (s.carried) t.compact.extendSteps else 0)) * t.compact.step,
                LocalLevels.level(b, s.start, s.end),
            )
        }
        return out
    }

    /** Shape follows the actual selected passages; identity only breaks ties for sparse textures. */
    fun shapeFor(c: CompactCandidate): SegueShape {
        val e = c.exit.stretch
        val n = c.entry.stretch
        if (voices && MixPlanner.coVocal(a, e.start, e.end, b, n.start, n.end).total >= 0.5) {
            return SegueShape.OVERLAP_SWAP
        }
        if (LocalLevels.measure(a, e.start, e.end, b, n.start, n.end).gradualHandover) {
            return SegueShape.HANDOVER
        }
        if (r.eq) {
            val bass = min(prominence(a, a.barBassDb, c.exit.index, e.bars), prominence(b, b.barBassDb, c.entry.index, n.bars))
            val high = min(prominence(a, a.barHighDb, c.exit.index, e.bars), prominence(b, b.barHighDb, c.entry.index, n.bars))
            if (bass >= -6.0) return SegueShape.THIN_SWAP
            if (high >= -8.0) return SegueShape.DARK_SWAP
        }
        val h = SegueMath.fnv1a64Pair(a.audioKey, b.audioKey)
        val options = if (r.eq) SHAPES else SHAPES.filter { it.first == SegueShape.OVERLAP_SWAP || it.first == SegueShape.HANDOVER }
        var pick = Math.floorMod(h, options.sumOf { it.second }.toLong()).toInt()
        for ((shape, weight) in options) {
            if (pick < weight) return shape
            pick -= weight
        }
        return options.last().first
    }

    private fun prominence(s: TrackAnalysis, band: FloatArray, from: Int, count: Int): Double {
        var sum = 0.0
        var size = 0
        for (i in from until min(s.bars, from + count)) {
            val db = band.getOrElse(i) { Float.NEGATIVE_INFINITY }
            val level = s.barDb.getOrElse(i) { Float.NEGATIVE_INFINITY }
            if (db.isFinite() && level.isFinite()) {
                sum += db - level
                size++
            }
        }
        return if (size > 0) sum / size else Double.NEGATIVE_INFINITY
    }

    companion object {
        /** The locked shapes and how often each is drawn [M]: filtered hand-overs, overlap, bass hand-over. */
        private val SHAPES = listOf(
            SegueShape.THIN_SWAP to 42,
            SegueShape.DARK_SWAP to 27,
            SegueShape.OVERLAP_SWAP to 19,
            SegueShape.HANDOVER to 12,
        )
    }
}
