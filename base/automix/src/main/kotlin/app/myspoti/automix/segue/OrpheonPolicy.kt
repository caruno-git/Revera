/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import app.myspoti.automix.DurationBounds
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong

/** A request as the Orpheon planner reads it: nothing here depends on one analyser. */
class OrpheonRequest(
    val earliestExitUs: Long = 0,
    val listenerRate: Long = SegueFormat.RATE_NOMINAL,
    val maxRatePpm: Long? = null,
    val maxBars: Int? = null,
    /**
     * The listener's mix length, in seconds: windows shorter than [fadeSec] are kept only for when no
     * longer one fits (the planner's own taste is short, like the reference it was tuned on), and the
     * plain fade lasts [fadeSec]. [minBars] is kept for the request's shape and is not read any more.
     */
    val minBars: Int? = null,
    val fadeSec: Double? = null,
    val eq: Boolean = true,
    val harmonic: Boolean = true,
    val sameAlbum: Boolean = false,
    val tuning: SegueTuning = SegueTuning(),
    val durationBounds: DurationBounds = DurationBounds(),
)

/** The decision, with what the bench and the tests look at. */
class OrpheonOutcome(val decision: SegueDecision, val family: OrpheonFamily?, val style: OrpheonStyle?, val survivors: Int)

/** A scored candidate window produced by any [OrpheonFamily] planner. */
internal class OrpheonCandidate(
    val style: OrpheonStyle,
    val outSec: Double,
    val inSec: Double,
    /** Seconds of each song the window covers. */
    val spanA: Double,
    val spanB: Double,
    val bars: Int,
    val barsA: Int,
    val score: Double,
    /** Its style's weight in the draw. */
    val share: Double = style.weight,
)

/**
 * The Orpheon planner: pure Kotlin, reading only [SongMap]s. Each family is tried in turn, best
 * first (beat-locked, smooth blend, silence removal, the plain fade); inside the first family that
 * has survivors, one candidate is drawn with a probability proportional to its score by a generator
 * seeded from the pair, so the same pair gets the same transition.
 */
internal object OrpheonPolicy {
    val ORIGIN = SeguePlan.Origin("myspoti-orpheon-1", "uncalibrated")

    /** For the bench: every locked place scored, with what each cost took from it. Null in the app. */
    @Volatile internal var trace: ((String) -> Unit)? = null

    /** How far a family read from a catalogue is trusted (the analyser's own guess is far below). */
    private const val CATALOGUE_GENRE_CONFIDENCE = 0.9

    fun decide(r: SegueRequest): SegueDecision = plan(
        SongMaps.from(r.a, r.tuning, r.genreA, CATALOGUE_GENRE_CONFIDENCE),
        SongMaps.from(r.b, r.tuning, r.genreB, CATALOGUE_GENRE_CONFIDENCE),
        OrpheonRequest(
            r.earliestExitUs, r.listenerRate, r.maxRatePpm, r.maxBars, r.minBars,
            r.fadeSec, r.eq, r.harmonic, r.sameAlbum, r.tuning, r.durationBounds,
        ),
    ).decision

    /** [only] keeps a single style of the catalogue: for listening to one style, and for the tests. */
    fun plan(a: SongMap, b: SongMap, r: OrpheonRequest, only: String? = null): OrpheonOutcome {
        val ctx = OrpheonContext(a, b, r, only)
        if (r.sameAlbum &&
            SegueMath.secToUs(ctx.duration - ctx.musicEndA) <= ctx.all.gaplessMaxSilenceUs &&
            SegueMath.secToUs(ctx.musicStartB) <= ctx.all.gaplessMaxSilenceUs
        ) {
            return OrpheonOutcome(
                SegueDecision(SegueLevel.NORMAL, null, listOf(SegueAttempt(SegueLevel.LOCKED_SHORT, SegueCause.ALBUM_CONTINUITY))),
                null,
                null,
                0,
            )
        }
        val draws = Draws(seed(a.audioKey, b.audioKey))
        for (family in OrpheonFamily.values()) {
            val survivors = when (family) {
                OrpheonFamily.LOCKED -> OrpheonLockedPlanner.candidates(ctx)
                OrpheonFamily.SMOOTH -> OrpheonFallbackPlanners.smooth(ctx)
                OrpheonFamily.SILENCE -> OrpheonFallbackPlanners.silence(ctx)
                OrpheonFamily.FALLBACK -> OrpheonFallbackPlanners.fallback(ctx)
            }.filter { only == null || it.style.id == only }
            pick(ctx, draws, family, survivors)?.let { return it }
        }
        return OrpheonOutcome(SegueDecision(SegueLevel.NORMAL, null, ctx.attempts.toList()), null, null, 0)
    }

    /** FNV-1a, 64 bits: the same pair gives the same seed on every platform. */
    internal fun seed(a: String, b: String): Long = SegueMath.fnv1a64Pair(a, b)

    /** SplitMix64: one fixed generator, so a draw does not depend on the platform's. */
    private class Draws(private var state: Long) {
        fun next(): Double {
            state += -7046029254386353131L
            var z = state
            z = (z xor (z ushr 30)) * -4658895280553007687L
            z = (z xor (z ushr 27)) * -7723592293110705685L
            z = z xor (z ushr 31)
            return (z ushr 11).toDouble() / (1L shl 53).toDouble()
        }
    }

    private fun level(family: OrpheonFamily, bars: Int): SegueLevel = when {
        family != OrpheonFamily.LOCKED -> SegueLevel.SIMPLE_FADE
        bars >= 16 -> SegueLevel.LOCKED_LONG
        bars <= 2 -> SegueLevel.LOCKED_BEAT
        else -> SegueLevel.LOCKED_SHORT
    }

    private fun pick(
        ctx: OrpheonContext,
        draws: Draws,
        family: OrpheonFamily,
        survivors: List<OrpheonCandidate>,
    ): OrpheonOutcome? {
        var left = survivors.sortedWith(compareBy<OrpheonCandidate>({ it.outSec }, { it.inSec }, { it.bars }, { it.style.id }))
        while (left.isNotEmpty()) {
            val chosen = draw(ctx, draws, left)
            val plan = build(ctx, family, chosen)
            val problems = SegueValidator.against(plan, ctx.facts.first, ctx.facts.second)
            if (problems.isEmpty()) {
                val styleTag = "${family.wire}/${chosen.style.id}" + ctx.ideas.joinToString("") { "+${it.wire}" }
                return OrpheonOutcome(
                    SegueDecision(level(family, chosen.bars), plan, ctx.attempts.toList(), chosen.score, style = styleTag),
                    family,
                    chosen.style,
                    survivors.size,
                )
            }
            ctx.attempts += SegueAttempt(level(family, chosen.bars), SegueCause.INVALID_PLAN, problems.joinToString(","))
            left = left - chosen
        }
        return null
    }

    /**
     * First draws a style weighted by catalogue share * bestScore^drawPower, then draws a placement
     * weighted by score^placePower so a style with many placements has no unfair advantage.
     */
    private fun draw(ctx: OrpheonContext, draws: Draws, list: List<OrpheonCandidate>): OrpheonCandidate {
        val styles = list.groupBy { it.style.id }.toSortedMap().values.toList()
        val style = weighted(draws, styles) { places -> places.first().share * places.maxOf { it.score }.pow(ctx.t.drawPower) }
        return weighted(draws, style) { it.score.pow(ctx.t.placePower) }
    }

    private fun <T> weighted(draws: Draws, list: List<T>, weight: (T) -> Double): T {
        val weights = list.map { max(0.0, weight(it)) }
        var at = draws.next() * weights.sum()
        for (i in list.indices) {
            at -= weights[i]
            if (at < 0) return list[i]
        }
        return list.last()
    }

    private fun build(ctx: OrpheonContext, family: OrpheonFamily, c: OrpheonCandidate): SeguePlan {
        val locked = family == OrpheonFamily.LOCKED
        val lengthSec = if (locked) ctx.lengthOf(c.spanA, c.spanB, c.style.rampEnd) else c.spanA
        val lengthUs = SegueMath.secToUs(lengthSec)
        val nominal = SegueFormat.RATE_NOMINAL
        val ramps = locked && abs(c.spanA / c.spanB - 1) > 1e-4
        val endT = (c.style.rampEnd * SegueFormat.T_MAX).toInt().coerceIn(1, SegueFormat.T_MAX)
        val rampOut = if (ramps) SeguePlan.Ramp(nominal, ((c.spanA / c.spanB) * nominal).roundToLong(), endT) else null
        val rampIn = if (ramps) SeguePlan.Ramp(((c.spanB / c.spanA) * nominal).roundToLong(), nominal, endT) else null
        val rateOut = if (ramps) ((c.spanA / lengthSec) * nominal).roundToLong() else nominal
        val rateIn = if (ramps) ((c.spanB / lengthSec) * nominal).roundToLong() else nominal
        val beats = max(1, c.barsA * ctx.a.beatsPerBar)
        val place = StylePlace(
            lengthSec,
            SegueMath.secToUs(c.outSec),
            SegueMath.secToUs(c.spanA),
            if (locked) c.spanA / beats else ctx.beatNear(c.outSec + c.spanA),
            if (locked) beats else 0,
            ctx.clashAt(c),
        )
        val shape = ctx.lanes.shape(c.style, place, ctx.r.eq)
        return SeguePlan(
            ORIGIN,
            SeguePlan.Side(ctx.a.audioKey, if (locked) ctx.a.gridKey else null, SegueMath.secToUs(c.outSec), rateOut, ctx.r.listenerRate, rampOut),
            SeguePlan.Side(ctx.b.audioKey, if (locked) ctx.b.gridKey else null, SegueMath.secToUs(c.inSec), rateIn, ctx.r.listenerRate, rampIn),
            SeguePlan.Span(lengthUs, c.bars.takeIf { locked }, UnitKind.BAR, Clock.ELAPSED),
            if (locked) SeguePlan.Pulse(PulseState.LOCKED, (60.0 * beats / lengthSec * 1e6).roundToLong(), null)
            else SeguePlan.Pulse(PulseState.FREE, null, null),
            shape.lanes,
            shape.gestures,
            echoUs = shape.echoUs,
        )
    }
}
