/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Records the first loop slice of the outgoing song and replays it (or shorter sub-slices of it)
 * in place with click-free edge ramps.
 */
internal class SegueLoopPlayer(
    private val loops: List<SeguePlan.Gesture>,
    private val sampleRate: Int,
    private val channels: Int,
) {
    private val loopSlice = FloatArray(
        if (loops.isEmpty()) 0 else frames(loops.maxOf { it.units.toLong() }) * channels,
    )
    private val loopEdge = max(1, frames(LOOP_EDGE_US))

    val active: Boolean get() = loops.isNotEmpty()

    private fun frames(us: Long): Int = max(1, (us * sampleRate / 1_000_000).toInt())

    /** Replaces [from]..[from]+[n] frames starting at [atUs] with the active loop slice. */
    fun apply(x: FloatArray, from: Int, n: Int, atUs: Double) {
        if (loops.isEmpty()) return
        val first = loops.first()
        val loopCount = loops.size
        for (i in 0 until n) {
            val posUs = atUs + i * 1e6 / sampleRate
            if (posUs < first.atUs) continue
            var idx = loopCount - 1
            while (idx > 0 && loops[idx].atUs > posUs) idx--
            val activeLoop = loops[idx]
            val off = Math.round((posUs - activeLoop.atUs) * sampleRate / 1e6)
            val length = frames(activeLoop.units.toLong())
            val k = (from + i) * channels
            if (activeLoop === first && off < length) {
                for (c in 0 until channels) loopSlice[off.toInt() * channels + c] = x[k + c]
                continue
            }
            val phase = (off % length).toInt()
            // The edges of each pass closed for an instant: the slice's two ends do not meet.
            val edge = min(1f, min((phase + 1f) / loopEdge, (length - phase).toFloat() / loopEdge))
            for (c in 0 until channels) x[k + c] = loopSlice[phase * channels + c] * edge
        }
    }

    companion object {
        /** How long a loop's seam is closed, so its two ends do not click. */
        private const val LOOP_EDGE_US = 3_000L
    }
}

/**
 * Per-deck lookahead headroom limiter: allocates each deck its fader share of the combined ceiling
 * so two independent players summing together never clip.
 */
internal class SegueHeadroomLimiter(
    private val side: LaneSide,
    private val sampleRate: Int,
    private val channels: Int,
    private val tuning: SegueTuning,
    private val level: LaneCurve?,
    private val otherLevel: LaneCurve?,
    private val usesSends: Boolean,
    private val otherSends: Boolean,
    private val tailEnd: Double,
) {
    private var limitGain = 1.0
    private var need = DoubleArray(0)
    private val attackStep = 1.0 / max(1.0, tuning.headroom.attackUs * sampleRate / 1e6)
    private val releaseStep = 1.0 / max(1.0, tuning.headroom.releaseUs * sampleRate / 1e6)

    private fun curveGain(curve: LaneCurve, u: Double): Double =
        if (curve.isNull(u)) 0.0 else SegueMath.dbToGain(curve.value(u))

    /**
     * Peak this side may reach at [u]: unbounded outside the window, without both level lanes, or
     * while the two faders sum to <= 1; otherwise its proportional share of the ceiling.
     */
    private fun ceiling(u: Double): Double {
        // A plan that does not say how both faders move leaves the levels to the players.
        val other = otherLevel ?: return Double.POSITIVE_INFINITY
        val mineCurve = level ?: return Double.POSITIVE_INFINITY
        if (u > SegueFormat.T_MAX && u <= tailEnd) {
            return if (side == LaneSide.OUTGOING) tuning.headroom.tailPeak
            else tuning.headroom.ceiling - tuning.headroom.tailPeak
        }
        if (u < 0 || u > SegueFormat.T_MAX) return Double.POSITIVE_INFINITY
        // A side with a send still sounds when its fader is down: its tail keeps a share of the peak.
        val mine = max(curveGain(mineCurve, u), if (usesSends) tuning.headroom.sendPeak else 0.0)
        val theirs = max(curveGain(other, u), if (otherSends) tuning.headroom.sendPeak else 0.0)
        val sum = mine + theirs
        return if (sum <= 1.0) Double.POSITIVE_INFINITY else tuning.headroom.ceiling * mine / sum
    }

    /**
     * Buffer-scoped lookahead limiter: gain starts reducing before a peak arrives and releases
     * gradually afterward.
     */
    fun limit(x: FloatArray, frames: Int, sourceUs: Long, toU: (Double) -> Double) {
        if (frames <= 0) return
        if (need.size < frames) need = DoubleArray(frames)
        val block = max(1, tuning.blockFrames)
        var any = false
        var done = 0
        while (done < frames) {
            val n = min(block, frames - done)
            val atUs = sourceUs + done * 1e6 / sampleRate
            val c = min(ceiling(toU(atUs)), ceiling(toU(atUs + n * 1e6 / sampleRate)))
            for (i in done until done + n) {
                if (c == Double.POSITIVE_INFINITY) {
                    need[i] = 1.0
                    continue
                }
                var p = 0.0
                for (ch in 0 until channels) p = max(p, abs(x[i * channels + ch].toDouble()))
                need[i] = if (p > c) c / p else 1.0
                if (need[i] < 1.0) any = true
            }
            done += n
        }
        if (!any && limitGain >= 1.0) return
        for (i in frames - 2 downTo 0) need[i] = min(need[i], need[i + 1] + attackStep)
        var g = limitGain
        for (i in 0 until frames) {
            g = min(need[i], g + releaseStep)
            if (g < 1.0) {
                for (ch in 0 until channels) {
                    val k = i * channels + ch
                    x[k] = (x[k] * g).toFloat()
                }
            }
        }
        limitGain = min(1.0, g)
    }
}
