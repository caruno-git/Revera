/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/** The compact planner's lanes: linear amplitudes, a bass hand-over at the middle, filters closing towards one end. */
internal class CompactLanes(private val t: SegueTuning) {
    internal fun knot(x: Double, value: Double?, form: KnotForm = KnotForm.Ramp) = SeguePlan.Knot(
        (x * SegueFormat.T_MAX).roundToInt().coerceIn(0, SegueFormat.T_MAX),
        value?.let { (it * SegueFormat.VALUE_SCALE).roundToLong() },
        form,
    )

    /** Sorted, one knot per position (the last written), the first a step. */
    internal fun lane(side: LaneSide, target: Target, knots: List<SeguePlan.Knot>): SeguePlan.Lane {
        val one = knots.groupBy { it.t }.toSortedMap().values.map { it.last() }
        return SeguePlan.Lane(side, target, target.unit, listOf(one.first().copy(form = KnotForm.Step)) + one.drop(1))
    }

    private fun db(gain: Double): Double? = if (gain <= 1e-4) null else 20.0 * log10(gain)

    /** A level lane following [gain] in linear amplitude: knots close enough that the dB ramps between them do not show. */
    internal fun level(side: LaneSide, xs: List<Double>, gain: (Double) -> Double): SeguePlan.Lane =
        lane(side, Target.LEVEL, xs.distinct().sorted().map { knot(it, db(gain(it))) })

    internal fun grid(from: Double, to: Double, n: Int = 16) = List(n + 1) { from + (to - from) * it / n }

    /** The bass changes hands at [at] on the isolator: the outgoing song's band goes just before it as the incoming one's comes in. */
    private fun bassSwap(at: Double, jump: Double): List<SeguePlan.Lane> {
        val kill = t.compact.bassKillDb
        return listOf(
            lane(LaneSide.OUTGOING, Target.BASS_BAND, listOf(knot(0.0, 0.0), knot(at - jump, 0.0), knot(at, kill), knot(1.0, kill))),
            lane(LaneSide.INCOMING, Target.BASS_BAND, listOf(knot(0.0, kill), knot(at - jump, kill), knot(at, 0.0), knot(1.0, 0.0))),
        )
    }

    /** Both songs at full level over the window: the outgoing one stops at its end, the incoming one is there from its start. */
    private fun fullOverlap(jump: Double): List<SeguePlan.Lane> = listOf(
        lane(LaneSide.OUTGOING, Target.LEVEL, listOf(knot(0.0, 0.0), knot(1.0 - jump, 0.0), knot(1.0, null))),
        lane(LaneSide.INCOMING, Target.LEVEL, listOf(knot(0.0, null), knot(jump, 0.0), knot(1.0, 0.0))),
    )

    fun locked(shape: SegueShape, lengthUs: Long, eq: Boolean): List<SeguePlan.Lane> {
        val j = (t.compact.jumpUs.toDouble() / max(1L, lengthUs)).coerceIn(1e-4, 0.05)
        val mid = 0.5
        val out = ArrayList<SeguePlan.Lane>()
        when (shape) {
            SegueShape.OVERLAP_SWAP -> {
                out += lane(LaneSide.OUTGOING, Target.LEVEL, listOf(knot(0.0, 0.0), knot(0.6, 0.0), knot(0.6 + j, null), knot(1.0, null)))
                out += lane(LaneSide.INCOMING, Target.LEVEL, listOf(knot(0.0, null), knot(0.4 - j, null), knot(0.4, 0.0), knot(1.0, 0.0)))
            }
            SegueShape.HANDOVER -> {
                out += level(LaneSide.OUTGOING, listOf(0.0) + grid(mid, 1.0)) { x -> if (x <= mid) 1.0 else (1.0 - x) / (1.0 - mid) }
                out += level(LaneSide.INCOMING, grid(0.0, mid) + 1.0) { x -> if (x >= mid) 1.0 else x / mid }
            }
            SegueShape.THIN_SWAP -> {
                out += fullOverlap(j)
                if (eq) {
                    out += lane(
                        LaneSide.OUTGOING,
                        Target.RISE_HZ,
                        listOf(knot(0.0, SegueFormat.RISE_OPEN_HZ), knot(mid, SegueFormat.RISE_OPEN_HZ), knot(1.0, t.compact.highPassHz, KnotForm.Octave)),
                    )
                    out += lane(
                        LaneSide.INCOMING,
                        Target.RISE_HZ,
                        listOf(knot(0.0, t.compact.highPassHz), knot(mid, SegueFormat.RISE_OPEN_HZ, KnotForm.Octave), knot(1.0, SegueFormat.RISE_OPEN_HZ)),
                    )
                }
            }
            SegueShape.DARK_SWAP -> {
                out += fullOverlap(j)
                if (eq) {
                    out += lane(
                        LaneSide.OUTGOING,
                        Target.SWEEP_HZ,
                        listOf(knot(0.0, SegueFormat.SWEEP_OPEN_HZ), knot(mid, SegueFormat.SWEEP_OPEN_HZ), knot(1.0, t.compact.lowPassHz, KnotForm.Octave)),
                    )
                    out += lane(
                        LaneSide.INCOMING,
                        Target.SWEEP_HZ,
                        listOf(knot(0.0, t.compact.lowPassHz), knot(mid, SegueFormat.SWEEP_OPEN_HZ, KnotForm.Octave), knot(1.0, SegueFormat.SWEEP_OPEN_HZ)),
                    )
                }
            }
            else -> return fade()
        }
        if (eq) out += bassSwap(mid, j)
        return out
    }

    /** A plain equal-power fade: nothing but the two levels. */
    fun fade(): List<SeguePlan.Lane> {
        val xs = grid(0.0, 1.0)
        return listOf(
            level(LaneSide.OUTGOING, xs) { cos(PI / 2 * it) },
            level(LaneSide.INCOMING, xs) { sin(PI / 2 * it) },
        )
    }
}
