package app.revera.desktop.ui.look

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class DesktopSnowfallSimulation(
    private val flakeCount: Int = 128,
    private val burstCapacity: Int = 160,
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

    val burstX = FloatArray(burstCapacity)
    val burstY = FloatArray(burstCapacity)
    val burstVx = FloatArray(burstCapacity)
    val burstVy = FloatArray(burstCapacity)
    val burstRadius = FloatArray(burstCapacity)
    val burstAlpha = FloatArray(burstCapacity)
    val burstLife = FloatArray(burstCapacity)
    private var burstCursor: Int = 0
    private var swirlEnergy: Float = 0f
    private var swirlDir: Float = 1f

    private val driftMap = LinkedHashMap<String, SnowDriftField>()
    private val activeDrifts = ArrayList<SnowDriftField>()
    internal val drifts: List<SnowDriftField>
        get() = activeDrifts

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
            for (i in 0 until burstCapacity) {
                if (burstLife[i] > 0f) {
                    burstX[i] = (burstX[i] * sx).coerceIn(0f, viewportWidth)
                    burstY[i] = (burstY[i] * sy).coerceIn(0f, viewportHeight)
                }
            }
        }
    }

    fun applyWindowShake(
        dvx: Float,
        dvy: Float,
        winVx: Float = 0f,
        winVy: Float = 0f,
        shakeEnergy: Float = 0f,
    ) {
        if (!initialized || width <= 0f || height <= 0f) return
        val mag = hypot(dvx, dvy)
        val effectiveMag = max(mag, shakeEnergy * 0.75f)
        val velMag = hypot(winVx, winVy)
        if (effectiveMag < 35f && velMag < 90f) return

        val intensity = ((effectiveMag / 1100f) + (velMag / 2600f)).coerceIn(0f, 1.8f)
        swirlEnergy = (swirlEnergy + intensity * 0.65f).coerceAtMost(2.2f)
        if (abs(dvx) > 40f) {
            swirlDir = if (dvx > 0f) -1f else 1f
        } else if (shakeEnergy > 180f) {
            swirlDir = -swirlDir
        }

        val cx = width * 0.5f
        val cy = height * 0.5f
        for (i in 0 until flakeCount) {
            val depth = ((flakeRadius[i] - 0.8f) / 1.8f).coerceIn(0.25f, 1.15f)
            val rx = (flakeX[i] - cx) / max(1f, width * 0.5f)
            val ry = (flakeY[i] - cy) / max(1f, height * 0.5f)
            val swirlX = -ry * swirlDir * intensity * 140f
            val swirlY = rx * swirlDir * intensity * 95f
            val jitterX = (nextFloat() - 0.5f) * effectiveMag * 0.36f
            val jitterY = (nextFloat() - 0.5f) * effectiveMag * 0.30f - intensity * 70f * nextFloat()
            flakeVx[i] = (flakeVx[i] - dvx * 0.58f * depth - winVx * 0.06f + swirlX + jitterX).coerceIn(-980f, 980f)
            flakeVy[i] = (flakeVy[i] - dvy * 0.52f * depth - winVy * 0.05f + swirlY + jitterY).coerceIn(-920f, 920f)
        }

        for (i in 0 until burstCapacity) {
            if (burstLife[i] <= 0f) continue
            burstVx[i] = (burstVx[i] - dvx * 0.62f + (nextFloat() - 0.5f) * effectiveMag * 0.32f).coerceIn(-1050f, 1050f)
            burstVy[i] = (burstVy[i] - dvy * 0.56f + (nextFloat() - 0.5f) * effectiveMag * 0.28f).coerceIn(-980f, 980f)
        }

        if (effectiveMag >= 140f) {
            val looseFrac = ((effectiveMag - 140f) / 14000f).coerceIn(0.01f, 0.085f)
            val sloshImpulse = if (abs(dvx) >= 120f) dvx else swirlDir * effectiveMag * 0.5f
            for (drift in activeDrifts) {
                drift.slosh(sloshImpulse)
                val detached = drift.shakeLoose(looseFrac)
                if (detached > 1.2f && drift.binCount > 2) {
                    val spawnCount = min(30, max(3, (detached / 8f).roundToInt()))
                    repeat(spawnCount) {
                        val bin = (nextFloat() * (drift.binCount - 1)).roundToInt().coerceIn(0, drift.binCount - 1)
                        val sx = drift.xForBin(bin)
                        val h = drift.frontHeights[bin]
                        val sy = (drift.topY - h - 2f - nextFloat() * 12f).coerceIn(4f, height - 4f)
                        val slot = burstCursor
                        burstCursor = (burstCursor + 1) % burstCapacity
                        burstX[slot] = sx
                        burstY[slot] = sy
                        val upwardPop = 110f + nextFloat() * 260f + intensity * 190f
                        burstVx[slot] = (-dvx * (0.42f + nextFloat() * 0.45f) + (nextFloat() - 0.5f) * 280f).coerceIn(-960f, 960f)
                        burstVy[slot] = (-dvy * 0.42f - upwardPop + (nextFloat() - 0.5f) * 140f).coerceIn(-950f, 260f)
                        burstRadius[slot] = 1.0f + nextFloat() * 2.1f
                        burstAlpha[slot] = 0.55f + nextFloat() * 0.40f
                        burstLife[slot] = 2.6f + nextFloat() * 2.8f
                    }
                }
            }
        }
    }

    fun activeBurstCount(): Int {
        var count = 0
        for (i in 0 until burstCapacity) {
            if (burstLife[i] > 0f) count++
        }
        return count
    }

    fun syncLedges(targets: List<SnowLedgeTarget>) {
        activeDrifts.clear()
        for (target in targets) {
            if (target.right - target.left < 24f || target.maxHeight <= 0f) continue
            val existing = driftMap[target.id]
            val field = if (existing == null) {
                SnowDriftField(
                    id = target.id,
                    left = target.left,
                    right = target.right,
                    topY = target.topY,
                    maxHeight = target.maxHeight,
                    overhang = target.overhang,
                    bottomDipCenter = target.bottomDipCenter,
                    seedScale = target.seedScale,
                ).also { driftMap[target.id] = it }
            } else {
                existing.updateGeometry(target)
                existing
            }
            activeDrifts.add(field)
        }
    }

    fun sweepPointer(x: Float, y: Float, vx: Float, vy: Float, radius: Float = 34f) {
        if (!initialized || width <= 0f || height <= 0f) return
        val speed = kotlin.math.sqrt(vx * vx + vy * vy)
        if (speed < 40f) return
        val strength = (speed / 260f).coerceIn(0.6f, 6.5f)
        var kicked = 0f
        for (drift in activeDrifts) {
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
        swirlEnergy *= exp(-0.95f * dt)
        if (swirlEnergy < 0.005f) swirlEnergy = 0f

        val globalWind = sin(elapsedSec * 0.35f) * 14f + sin(elapsedSec * 0.92f) * 5f
        val cx = width * 0.5f
        val cy = height * 0.5f

        for (i in 0 until flakeCount) {
            val prevY = flakeY[i]
            val sway = sin(elapsedSec * 1.15f + flakePhase[i]) * flakeDriftAmp[i]
            val vortexX: Float
            val vortexY: Float
            if (swirlEnergy > 0.01f) {
                val rx = (flakeX[i] - cx) / max(1f, width * 0.5f)
                val ry = (flakeY[i] - cy) / max(1f, height * 0.5f)
                vortexX = (-ry * swirlDir * 120f + sin(elapsedSec * 4.2f + flakePhase[i]) * 55f) * swirlEnergy
                vortexY = (rx * swirlDir * 75f + cos(elapsedSec * 3.6f + flakePhase[i]) * 40f) * swirlEnergy
            } else {
                vortexX = 0f
                vortexY = 0f
            }

            val drag = exp(-2.2f * dt)
            flakeVx[i] *= drag
            flakeVy[i] += (flakeSpeed[i] - flakeVy[i]) * min(1f, dt * 2.1f)

            var nx = flakeX[i] + (globalWind + sway + flakeVx[i] + vortexX) * dt
            var ny = prevY + (flakeVy[i] + vortexY) * dt

            if (swirlEnergy > 0.25f) {
                if (nx < 2f) {
                    nx = 2f
                    flakeVx[i] = abs(flakeVx[i]) * 0.55f
                } else if (nx > width - 2f) {
                    nx = width - 2f
                    flakeVx[i] = -abs(flakeVx[i]) * 0.55f
                }
                if (ny < 2f && flakeVy[i] < 0f) {
                    ny = 2f
                    flakeVy[i] = abs(flakeVy[i]) * 0.45f
                }
            } else {
                if (nx < -8f) nx += width + 16f
                if (nx > width + 8f) nx -= width + 16f
            }

            flakeX[i] = nx
            flakeY[i] = ny

            var landed = false
            if (flakeVy[i] > 0f && swirlEnergy < 0.85f) {
                for (drift in activeDrifts) {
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

        val burstDrag = exp(-1.85f * dt)
        for (i in 0 until burstCapacity) {
            val life = burstLife[i]
            if (life <= 0f) continue
            val prevY = burstY[i]
            val rx = (burstX[i] - cx) / max(1f, width * 0.5f)
            val ry = (burstY[i] - cy) / max(1f, height * 0.5f)
            val vortexX = if (swirlEnergy > 0.01f) (-ry * swirlDir * 135f * swirlEnergy) else 0f
            val vortexY = if (swirlEnergy > 0.01f) (rx * swirlDir * 85f * swirlEnergy) else 0f

            burstVx[i] = burstVx[i] * burstDrag + (globalWind * 0.4f + vortexX) * dt
            burstVy[i] = (burstVy[i] + 240f * dt) * exp(-1.45f * dt) + vortexY * dt

            var nx = burstX[i] + burstVx[i] * dt
            var ny = prevY + burstVy[i] * dt

            if (nx < 2f) {
                nx = 2f
                burstVx[i] = abs(burstVx[i]) * 0.5f
            } else if (nx > width - 2f) {
                nx = width - 2f
                burstVx[i] = -abs(burstVx[i]) * 0.5f
            }
            if (ny < 2f) {
                ny = 2f
                burstVy[i] = abs(burstVy[i]) * 0.45f
            }

            burstX[i] = nx
            burstY[i] = ny
            burstLife[i] = life - dt

            var settled = false
            if (burstVy[i] > 0f && swirlEnergy < 0.75f) {
                for (drift in activeDrifts) {
                    if (nx < drift.left || nx > drift.right) continue
                    val surfaceY = drift.topY - drift.heightAtX(nx)
                    if (prevY <= surfaceY + 6f && ny >= surfaceY) {
                        drift.deposit(nx, 0.55f + burstRadius[i] * 0.45f)
                        settled = true
                        break
                    }
                }
            }
            if (settled || ny > height + 10f) {
                burstLife[i] = 0f
            }
        }
    }

    fun totalAccumulatedHeight(): Float {
        var sum = 0f
        for (drift in activeDrifts) {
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
