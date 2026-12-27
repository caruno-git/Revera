/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/** Shelves and a bell on one state-variable filter: stable while they move, and identity at 0 dB. */
internal class DeckShapeFilter {
    private var a1 = 1.0
    private var a2 = 0.0
    private var a3 = 0.0
    private var m0 = 1.0
    private var m1 = 0.0
    private var m2 = 0.0
    private var ic1 = 0.0
    private var ic2 = 0.0
    private var lastDb = Double.NaN

    private fun prepare(g: Double, k: Double) {
        a1 = 1.0 / (1.0 + g * (g + k))
        a2 = g * a1
        a3 = g * a2
    }

    private fun warp(hz: Double, rate: Int): Double = tan(PI * min(hz, rate * 0.45) / rate)

    fun lowShelf(hz: Double, db: Double, q: Double, rate: Int) {
        if (db == lastDb) return
        lastDb = db
        val a = 10.0.pow(db / 40.0)
        val k = 1.0 / q
        prepare(warp(hz, rate) / sqrt(a), k)
        m0 = 1.0
        m1 = k * (a - 1.0)
        m2 = a * a - 1.0
    }

    fun highShelf(hz: Double, db: Double, q: Double, rate: Int) {
        if (db == lastDb) return
        lastDb = db
        val a = 10.0.pow(db / 40.0)
        val k = 1.0 / q
        prepare(warp(hz, rate) * sqrt(a), k)
        m0 = a * a
        m1 = k * (1.0 - a) * a
        m2 = 1.0 - a * a
    }

    fun bell(hz: Double, db: Double, q: Double, rate: Int) {
        if (db == lastDb) return
        lastDb = db
        val a = 10.0.pow(db / 40.0)
        val k = 1.0 / (q * a)
        prepare(warp(hz, rate), k)
        m0 = 1.0
        m1 = k * (a * a - 1.0)
        m2 = 0.0
    }

    fun run(x: Double): Double {
        val v3 = x - ic2
        val v1 = a1 * ic1 + a2 * v3
        val v2 = ic2 + a2 * ic1 + a3 * v3
        ic1 = 2.0 * v1 - ic1
        ic2 = 2.0 * v2 - ic2
        return m0 * x + m1 * v1 + m2 * v2
    }
}

/** A low-pass that stays stable while its cutoff moves; the same pass's high-pass is in [high]. */
internal class DeckSvf {
    var high = 0.0
        private set
    private var g = 1.0
    private var r = 1.414
    private var h = 0.0
    private var s1 = 0.0
    private var s2 = 0.0

    fun tune(hz: Double, q: Double, rate: Int) {
        g = tan(PI * min(hz, rate * 0.45) / rate)
        r = 1.0 / max(0.1, q)
        h = 1.0 / (1.0 + r * g + g * g)
    }

    fun run(x: Double): Double {
        val hp = (x - (r + g) * s1 - s2) * h
        high = hp
        val bp = g * hp + s1
        s1 = g * hp + bp
        val lp = g * bp + s2
        s2 = g * bp + lp
        return lp
    }
}

/** One-pole high-pass: keeps a send's bass from building up. */
internal class DeckLowCut(hz: Double, rate: Int) {
    private val k = exp(-2.0 * PI * hz / rate)
    private var low = 0.0

    fun run(x: Double): Double {
        low = x + (low - x) * k
        return x - low
    }
}

/** Fixed-length circular feedback delay line. */
internal class DeckDelayLine(size: Int) {
    private val line = DoubleArray(size)
    private var i = 0

    fun run(x: Double, feedback: Double): Double {
        val out = line[i]
        line[i] = x + out * feedback
        val next = i + 1
        i = if (next == line.size) 0 else next
        return out
    }
}

/** Small Schroeder reverb (parallel combs followed by series all-pass filters). */
internal class DeckRoomReverb(t: SegueTuning, rate: Int) {
    private val combs = Array(t.roomCombUs.size) {
        DeckDelayLine(max(1, (t.roomCombUs[it] * rate / 1_000_000).toInt()))
    }
    private val passes = Array(t.roomAllPassUs.size) {
        DoubleArray(max(1, (t.roomAllPassUs[it] * rate / 1_000_000).toInt()))
    }
    private val at = IntArray(passes.size)
    private val feedback = t.roomCombFeedback
    private val pass = t.roomAllPassGain
    private val scale = 1.0 / max(1, combs.size)

    fun run(x: Double): Double {
        var sum = 0.0
        for (j in combs.indices) sum += combs[j].run(x, feedback)
        var y = sum * scale
        for (j in passes.indices) {
            val line = passes[j]
            val idx = at[j]
            val d = line[idx]
            val out = d - pass * y
            line[idx] = y + pass * out
            val next = idx + 1
            at[j] = if (next == line.size) 0 else next
            y = out
        }
        return y
    }
}
