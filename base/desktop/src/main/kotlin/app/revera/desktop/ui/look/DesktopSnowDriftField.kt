package app.revera.desktop.ui.look

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class WindowShakeImpulse(
    val dvx: Float,
    val dvy: Float,
    val winVx: Float,
    val winVy: Float,
    val shakeEnergy: Float = 0f,
)

class DesktopWindowShakeFeed {
    private val lock = Any()
    private var accDvx = 0f
    private var accDvy = 0f
    private var accEnergy = 0f
    private var lastWinVx = 0f
    private var lastWinVy = 0f
    private var hasPending = false

    fun push(dvx: Float, dvy: Float, winVx: Float, winVy: Float) {
        if (!dvx.isFinite() || !dvy.isFinite() || !winVx.isFinite() || !winVy.isFinite()) return
        val energy = hypot(dvx, dvy)
        synchronized(lock) {
            accDvx = (accDvx + dvx).coerceIn(-6000f, 6000f)
            accDvy = (accDvy + dvy).coerceIn(-6000f, 6000f)
            accEnergy = (accEnergy + energy).coerceAtMost(9000f)
            lastWinVx = winVx.coerceIn(-4000f, 4000f)
            lastWinVy = winVy.coerceIn(-4000f, 4000f)
            hasPending = true
        }
    }

    fun drain(): WindowShakeImpulse? = synchronized(lock) {
        if (!hasPending) return null
        val out = WindowShakeImpulse(accDvx, accDvy, lastWinVx, lastWinVy, accEnergy)
        accDvx = 0f
        accDvy = 0f
        accEnergy = 0f
        hasPending = false
        out
    }
}

data class SnowLedgeTarget(
    val id: String,
    val left: Float,
    val right: Float,
    val topY: Float,
    val maxHeight: Float,
    val overhang: Float,
    val bottomDipCenter: Boolean = false,
    val seedScale: Float = 0.55f,
)

internal class SnowDriftField(
    val id: String,
    var left: Float,
    var right: Float,
    var topY: Float,
    var maxHeight: Float,
    var overhang: Float,
    var bottomDipCenter: Boolean,
    var seedScale: Float,
    val binWidth: Float = 8f,
) {
    var binCount: Int = 0
        private set
    var frontHeights: FloatArray = FloatArray(0)
        private set
    var lipOffsets: FloatArray = FloatArray(0)
        private set

    init {
        rebuild(seedInitial = true)
    }

    fun updateGeometry(target: SnowLedgeTarget) {
        val widthChanged = abs((target.right - target.left) - (right - left)) > 10f
        val movedFar = abs(target.left - left) > 24f || abs(target.topY - topY) > 24f
        left = target.left
        right = target.right
        topY = target.topY
        maxHeight = target.maxHeight
        overhang = target.overhang
        bottomDipCenter = target.bottomDipCenter
        seedScale = target.seedScale
        if (widthChanged || movedFar || binCount == 0) {
            rebuild(seedInitial = binCount == 0)
        }
    }

    fun maxHeightAtBin(bin: Int): Float {
        if (binCount <= 1) return maxHeight
        val u = bin.toFloat() / (binCount - 1).toFloat()
        val edgeTaper = if (bottomDipCenter) {
            val distFromCenter = abs(u - 0.5f) * 2f
            val cornerCurve = distFromCenter * distFromCenter * distFromCenter
            0.16f + 0.84f * cornerCurve
        } else {
            val edgeDist = min(u, 1f - u)
            (edgeDist / 0.045f).coerceIn(0.14f, 1f)
        }
        return maxHeight * edgeTaper
    }

    fun xForBin(bin: Int): Float {
        if (binCount <= 1) return left
        val u = bin.toFloat() / (binCount - 1).toFloat()
        return left + u * (right - left)
    }

    fun binForX(x: Float): Int {
        val width = (right - left).coerceAtLeast(1f)
        val u = ((x - left) / width).coerceIn(0f, 1f)
        return (u * (binCount - 1)).roundToInt().coerceIn(0, (binCount - 1).coerceAtLeast(0))
    }

    fun heightAtX(x: Float): Float {
        if (binCount == 0) return 0f
        val width = (right - left).coerceAtLeast(1f)
        val pos = ((x - left) / width).coerceIn(0f, 1f) * (binCount - 1)
        val i0 = floor(pos).toInt().coerceIn(0, binCount - 1)
        val i1 = (i0 + 1).coerceAtMost(binCount - 1)
        val frac = pos - i0
        return frontHeights[i0] * (1f - frac) + frontHeights[i1] * frac
    }

    fun deposit(x: Float, amount: Float) {
        if (binCount == 0 || amount <= 0f) return
        val center = binForX(x)
        val spread = 3
        for (offset in -spread..spread) {
            val idx = center + offset
            if (idx !in 0 until binCount) continue
            val weight = exp(-(offset * offset) / 3.4f)
            val cap = maxHeightAtBin(idx)
            frontHeights[idx] = (frontHeights[idx] + amount * weight).coerceAtMost(cap)
        }
        relaxLocal(center - 6, center + 6)
    }

    fun brushAway(x: Float, y: Float, radius: Float, strength: Float): Float {
        if (binCount == 0 || x < left - radius || x > right + radius) return 0f
        var displaced = 0f
        val minBin = binForX(x - radius)
        val maxBin = binForX(x + radius)
        for (i in minBin..maxBin) {
            val bx = xForBin(i)
            val dx = bx - x
            val h = frontHeights[i]
            if (h <= 0f) continue
            val crestY = topY - h
            val bottomY = topY + overhang
            val dy = when {
                y < crestY -> crestY - y
                y > bottomY -> y - bottomY
                else -> 0f
            }
            val distSq = dx * dx + dy * dy
            if (distSq >= radius * radius) continue
            val falloff = 1f - kotlin.math.sqrt(distSq) / radius
            val removed = min(h, strength * falloff)
            if (removed > 0f) {
                val remaining = (h - removed).coerceAtLeast(0f)
                frontHeights[i] = if (remaining < 0.2f) 0f else remaining
                displaced += removed
            }
        }
        if (displaced > 0.05f) {
            relaxLocal(minBin - 4, maxBin + 4)
        }
        return displaced
    }

    fun relaxAll() {
        relaxLocal(0, binCount - 1)
    }

    fun slosh(lateralImpulse: Float) {
        if (binCount < 4 || abs(lateralImpulse) < 120f) return
        val dir = if (lateralImpulse > 0f) -1 else 1
        val shiftFrac = (abs(lateralImpulse) / 4200f).coerceIn(0.03f, 0.28f)
        val next = frontHeights.copyOf()
        for (i in 1 until binCount - 1) {
            val src = i - dir
            if (src in 0 until binCount) {
                val moved = frontHeights[src] * shiftFrac
                next[src] = (next[src] - moved).coerceAtLeast(0f)
                next[i] = (next[i] + moved).coerceAtMost(maxHeightAtBin(i))
            }
        }
        System.arraycopy(next, 0, frontHeights, 0, binCount)
        relaxAll()
    }

    fun shakeLoose(fraction: Float): Float {
        if (binCount == 0 || fraction <= 0f) return 0f
        val clamped = fraction.coerceIn(0f, 0.42f)
        var detached = 0f
        for (i in 0 until binCount) {
            val h = frontHeights[i]
            if (h <= 0.5f) continue
            val loss = h * clamped
            frontHeights[i] = (h - loss).coerceAtLeast(0f)
            detached += loss
        }
        if (detached > 0f) relaxAll()
        return detached
    }

    private fun relaxLocal(startBin: Int, endBin: Int) {
        if (binCount < 3) return
        val lo = startBin.coerceIn(1, binCount - 2)
        val hi = endBin.coerceIn(1, binCount - 2)
        val maxStep = binWidth * 0.42f
        repeat(2) {
            for (i in lo..hi) {
                val curH = frontHeights[i]
                if (curH <= 0.01f) continue
                val leftH = frontHeights[i - 1]
                val rightH = frontHeights[i + 1]
                val avg = (leftH + curH * 2f + rightH) * 0.25f
                var next = curH + (avg - curH) * 0.32f
                if (next - leftH > maxStep) next = leftH + maxStep
                if (next - rightH > maxStep) next = rightH + maxStep
                frontHeights[i] = next.coerceIn(0f, maxHeightAtBin(i))
            }
        }
    }

    private fun rebuild(seedInitial: Boolean) {
        val width = (right - left).coerceAtLeast(16f)
        val nextBins = ((width / binWidth).roundToInt() + 1).coerceIn(12, 240)
        val prevFront = frontHeights
        val prevCount = binCount

        binCount = nextBins
        frontHeights = FloatArray(nextBins)
        lipOffsets = FloatArray(nextBins)

        val hashSeed = id.hashCode().toLong() and 0xFFFFFFFFL
        val phase1 = ((hashSeed % 628L) / 100f)
        val phase2 = (((hashSeed / 17L) % 628L) / 100f)

        for (i in 0 until nextBins) {
            val u = i.toFloat() / (nextBins - 1).toFloat()
            val lipWave = 0.5f + 0.5f * sin(u * PI.toFloat() * 5.5f + phase1) *
                cos(u * PI.toFloat() * 2.3f + phase2)
            lipOffsets[i] = overhang * (0.35f + 0.65f * lipWave)
        }

        if (!seedInitial && prevCount > 1) {
            for (i in 0 until nextBins) {
                val u = i.toFloat() / (nextBins - 1).toFloat()
                val pos = u * (prevCount - 1)
                val i0 = floor(pos).toInt().coerceIn(0, prevCount - 1)
                val i1 = (i0 + 1).coerceAtMost(prevCount - 1)
                val frac = pos - i0
                val sampled = prevFront[i0] * (1f - frac) + prevFront[i1] * frac
                val cap = maxHeightAtBin(i)
                frontHeights[i] = sampled.coerceIn(0f, cap)
            }
            return
        }

        for (i in 0 until nextBins) {
            val u = i.toFloat() / (nextBins - 1).toFloat()
            val cap = maxHeightAtBin(i)
            val frontShape = if (bottomDipCenter) {
                val leftCorner = exp(-((u - 0.02f) * (u - 0.02f)) / 0.008f) * 0.96f
                val rightCorner = exp(-((u - 0.97f) * (u - 0.97f)) / 0.011f) * 1.0f
                val rightShoulder = exp(-((u - 0.82f) * (u - 0.82f)) / 0.009f) * 0.72f
                val leftShoulder = exp(-((u - 0.16f) * (u - 0.16f)) / 0.007f) * 0.42f
                (0.14f + leftCorner + rightCorner + rightShoulder + leftShoulder).coerceIn(0f, 1.05f)
            } else {
                val bumpLeft = exp(-((u - 0.06f) * (u - 0.06f)) / 0.0022f) * 0.42f
                val hill1 = exp(-((u - 0.21f) * (u - 0.21f)) / 0.012f) * 0.88f
                val hill2 = exp(-((u - 0.54f) * (u - 0.54f)) / 0.010f) * 0.72f
                val hill3 = exp(-((u - 0.83f) * (u - 0.83f)) / 0.014f) * 0.96f
                val ripple = 0.06f * (0.5f + 0.5f * sin(u * PI.toFloat() * 5.0f + phase1))
                (0.12f + bumpLeft + hill1 + hill2 + hill3 + ripple).coerceIn(0f, 1.06f)
            }
            frontHeights[i] = (cap * seedScale * frontShape).coerceIn(0f, cap)
        }
        relaxAll()
    }
}
