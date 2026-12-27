/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import app.myspoti.automix.MixPlanner
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/** Shared pure-math helpers for segue planning and deck DSP. */
internal object SegueMath {
    private const val FNV_OFFSET_BASIS = -3750763034362895579L
    private const val FNV_PRIME = 1099511628211L

    fun secToUs(seconds: Double): Long = (seconds * 1e6).roundToLong()

    fun dbToGain(db: Double): Double = 10.0.pow(db / 20.0)

    fun dbToPower(db: Double): Double = 10.0.pow(db / 10.0)

    fun smoothstep(t: Double): Double = t * t * (3.0 - 2.0 * t)

    /** FNV-1a 64-bit hash of an ordered track pair: identical across platforms. */
    fun fnv1a64Pair(a: String, b: String): Long {
        var h = FNV_OFFSET_BASIS
        for (c in a) h = (h xor c.code.toLong()) * FNV_PRIME
        h = (h xor '|'.code.toLong()) * FNV_PRIME
        for (c in b) h = (h xor c.code.toLong()) * FNV_PRIME
        return h
    }

    /** First index in sorted [x] whose element is >= [value], or `x.size`. */
    fun lowerBound(x: DoubleArray, value: Double): Int {
        var lo = 0
        var hi = x.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (x[m] < value) lo = m + 1 else hi = m
        }
        return lo
    }

    /** Shortest distance on the 12-step Camelot wheel between two valid key codes (0..23). */
    fun camelotWheelDistance(keyA: Int, keyB: Int): Int {
        val na = MixPlanner.camelot(keyA).first
        val nb = MixPlanner.camelot(keyB).first
        return min(Math.floorMod(na - nb, 12), Math.floorMod(nb - na, 12))
    }
}
