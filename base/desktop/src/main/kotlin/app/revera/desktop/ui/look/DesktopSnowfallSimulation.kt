package app.revera.desktop.ui.look

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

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
            rebuild(seedInitial = binCount == 0 || widthChanged)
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
            if (h <= 0.25f) continue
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
                frontHeights[i] = (h - removed).coerceAtLeast(0f)
                displaced += removed
            }
        }
        if (displaced > 0f) {
            relaxLocal(minBin - 4, maxBin + 4)
        }
        return displaced
    }

    fun relaxAll() {
        relaxLocal(0, binCount - 1)
    }

    private fun relaxLocal(startBin: Int, endBin: Int) {
        if (binCount < 3) return
        val lo = startBin.coerceIn(1, binCount - 2)
        val hi = endBin.coerceIn(1, binCount - 2)
        val maxStep = binWidth * 0.42f
        repeat(2) {
            for (i in lo..hi) {
                val leftH = frontHeights[i - 1]
                val curH = frontHeights[i]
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
                val oldIdx = (u * (prevCount - 1)).roundToInt().coerceIn(0, prevCount - 1)
                val cap = maxHeightAtBin(i)
                frontHeights[i] = prevFront[oldIdx].coerceIn(0f, cap)
            }
            relaxAll()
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

class DesktopSnowfallSimulation(
    private val flakeCount: Int = 128,
    seed: Long = 20261227L,
) {
    val flakeX = FloatArray(flakeCount)
    val flakeY = FloatArray(flakeCount)
    val flakeRadius = FloatArray(flakeCount)
    val flakeSpeed = FloatArray(flakeCount)
    val flakeDriftAmp = FloatArray(flakeCount)
    val flakePhase = FloatArray(flakeCount)
    val flakeAlpha = FloatArray(flakeCount)
    val flakeVx = FloatArray(flakeCount)
    val flakeVy = FloatArray(flakeCount)

    private val driftMap = LinkedHashMap<String, SnowDriftField>()
    internal val drifts: Collection<SnowDriftField>
        get() = driftMap.values

    private var width: Float = 0f
    private var height: Float = 0f
    private var elapsedSec: Float = 0f
    private var rngState: Long = seed
    private var initialized: Boolean = false

    fun configureViewport(viewportWidth: Float, viewportHeight: Float) {
        if (viewportWidth <= 0f || viewportHeight <= 0f) return
        val firstInit = !initialized
        val prevW = width
        val prevH = height
        width = viewportWidth
        height = viewportHeight
        if (firstInit) {
            initialized = true
            for (i in 0 until flakeCount) {
                resetFlake(i, randomY = true)
            }
        } else if (prevW > 0f && prevH > 0f && (abs(prevW - viewportWidth) > 1f || abs(prevH - viewportHeight) > 1f)) {
            val sx = viewportWidth / prevW
            val sy = viewportHeight / prevH
            for (i in 0 until flakeCount) {
                flakeX[i] = (flakeX[i] * sx).coerceIn(0f, viewportWidth)
                flakeY[i] = (flakeY[i] * sy).coerceIn(-24f, viewportHeight)
            }
        }
    }

    fun syncLedges(targets: List<SnowLedgeTarget>) {
        val activeIds = HashSet<String>(targets.size)
        for (target in targets) {
            if (target.right - target.left < 24f || target.maxHeight <= 0f) continue
            activeIds.add(target.id)
            val existing = driftMap[target.id]
            if (existing == null) {
                driftMap[target.id] = SnowDriftField(
                    id = target.id,
                    left = target.left,
                    right = target.right,
                    topY = target.topY,
                    maxHeight = target.maxHeight,
                    overhang = target.overhang,
                    bottomDipCenter = target.bottomDipCenter,
                    seedScale = target.seedScale,
                )
            } else {
                existing.updateGeometry(target)
            }
        }
        val iter = driftMap.keys.iterator()
        while (iter.hasNext()) {
            if (iter.next() !in activeIds) iter.remove()
        }
    }

    fun sweepPointer(x: Float, y: Float, vx: Float, vy: Float, radius: Float = 34f) {
        if (!initialized || width <= 0f || height <= 0f) return
        val speed = kotlin.math.sqrt(vx * vx + vy * vy)
        if (speed < 40f) return
        val strength = (speed / 260f).coerceIn(0.6f, 6.5f)
        var kicked = 0f
        for (drift in driftMap.values) {
            kicked += drift.brushAway(x, y, radius, strength)
        }
        if (kicked > 1.5f) {
            val puffs = min(6, max(1, (kicked / 4f).toInt()))
            var spawned = 0
            for (i in 0 until flakeCount) {
                if (spawned >= puffs) break
                if (flakeY[i] < 0f || flakeY[i] > height * 0.92f) {
                    flakeX[i] = (x + (nextFloat() - 0.5f) * radius * 0.9f).coerceIn(0f, width)
                    flakeY[i] = (y - nextFloat() * 14f).coerceIn(0f, height)
                    flakeVx[i] = (vx * 0.22f + (nextFloat() - 0.5f) * 90f).coerceIn(-180f, 180f)
                    flakeVy[i] = (-50f - nextFloat() * 85f + vy * 0.1f).coerceIn(-160f, -20f)
                    spawned++
                }
            }
        }
    }

    fun step(dtSeconds: Float) {
        if (!initialized || width <= 0f || height <= 0f) return
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        elapsedSec += dt
        val globalWind = sin(elapsedSec * 0.35f) * 14f + sin(elapsedSec * 0.92f) * 5f

        for (i in 0 until flakeCount) {
            val prevY = flakeY[i]
            val sway = sin(elapsedSec * 1.15f + flakePhase[i]) * flakeDriftAmp[i]
            flakeVx[i] *= exp(-3.4f * dt)
            flakeVy[i] += (flakeSpeed[i] - flakeVy[i]) * min(1f, dt * 3.2f)

            var nx = flakeX[i] + (globalWind + sway + flakeVx[i]) * dt
            val ny = prevY + flakeVy[i] * dt

            if (nx < -8f) nx += width + 16f
            if (nx > width + 8f) nx -= width + 16f

            flakeX[i] = nx
            flakeY[i] = ny

            var landed = false
            if (flakeVy[i] > 0f) {
                for (drift in driftMap.values) {
                    if (nx < drift.left || nx > drift.right) continue
                    val surfaceY = drift.topY - drift.heightAtX(nx)
                    if (prevY <= surfaceY + 4f && ny >= surfaceY) {
                        val hitChance = if (drift.bottomDipCenter) 0.92f else 0.38f
                        if (nextFloat() <= hitChance) {
                            val depositMass = (0.35f + flakeRadius[i] * 0.42f)
                            drift.deposit(nx, depositMass)
                            landed = true
                            break
                        }
                    }
                }
            }

            if (landed || ny > height + 10f) {
                resetFlake(i, randomY = false)
            }
        }
    }

    fun totalAccumulatedHeight(): Float {
        var sum = 0f
        for (drift in driftMap.values) {
            for (h in drift.frontHeights) sum += h
        }
        return sum
    }

    private fun resetFlake(index: Int, randomY: Boolean) {
        val depth = nextFloat()
        flakeX[index] = nextFloat() * width
        flakeY[index] = if (randomY) nextFloat() * height else -4f - nextFloat() * 48f
        flakeRadius[index] = 0.85f + depth * depth * 1.75f
        flakeSpeed[index] = 28f + depth * 64f
        flakeDriftAmp[index] = 8f + (1f - depth * 0.4f) * 16f
        flakePhase[index] = nextFloat() * (PI.toFloat() * 2f)
        flakeAlpha[index] = 0.34f + depth * 0.56f
        flakeVx[index] = 0f
        flakeVy[index] = flakeSpeed[index]
    }

    private fun nextFloat(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        rngState = x
        return ((x ushr 40).toInt() and 0xFFFFFF) / 16777216f
    }
}
