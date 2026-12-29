package app.revera.desktop

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sign

data class WindowBounceBounds(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double,
)

data class WindowDragSample(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val timeNanos: Long,
)

data class WindowBounceState(
    val x: Double,
    val y: Double,
    val vx: Double,
    val vy: Double,
    val settled: Boolean = false,
)

object DesktopWindowBouncePhysics {
    const val RELEASE_SILENCE_NANOS = 45_000_000L
    const val SAMPLE_WINDOW_NANOS = 115_000_000L
    const val THROW_MIN_SPEED = 650.0
    const val THROW_MIN_DISTANCE = 40.0
    const val THROW_MIN_SAMPLES = 3
    private const val VELOCITY_MULTIPLIER = 1.18
    private const val MAX_THROW_SPEED = 2800.0
    private const val GRAVITY = 2200.0
    private const val WALL_RESTITUTION = 0.72
    private const val CEILING_RESTITUTION = 0.68
    private const val FLOOR_RESTITUTION = 0.54
    private const val FLOOR_BOUNCE_X_DAMPING = 0.84
    private const val GROUND_FRICTION = 1300.0
    private const val AIR_DRAG = 0.25
    private const val SETTLE_VY = 115.0
    private const val SETTLE_VX = 22.0
    private const val MIN_DT = 0.004
    private const val MAX_DT = 0.04

    fun evaluateThrow(
        samples: List<WindowDragSample>,
        bounds: WindowBounceBounds,
    ): WindowBounceState? {
        if (samples.size < THROW_MIN_SAMPLES) return null
        val last = samples.last()
        val windowStart = last.timeNanos - SAMPLE_WINDOW_NANOS
        val recent = samples.filter { it.timeNanos >= windowStart }
        if (recent.size < THROW_MIN_SAMPLES) return null

        val refWidth = last.width
        val refHeight = last.height
        if (recent.any { it.width != refWidth || it.height != refHeight }) return null

        val first = recent.first()
        val dtSec = (last.timeNanos - first.timeNanos) / 1_000_000_000.0
        if (!dtSec.isFinite() || dtSec < 0.012) return null

        val dx = (last.x - first.x).toDouble()
        val dy = (last.y - first.y).toDouble()
        val distance = hypot(dx, dy)
        if (distance < THROW_MIN_DISTANCE) return null

        var vx = (dx / dtSec) * VELOCITY_MULTIPLIER
        var vy = (dy / dtSec) * VELOCITY_MULTIPLIER
        val speed = hypot(vx, vy)
        if (!speed.isFinite() || speed < THROW_MIN_SPEED) return null

        if (speed > MAX_THROW_SPEED) {
            val scale = MAX_THROW_SPEED / speed
            vx *= scale
            vy *= scale
        }

        val safeMaxX = max(bounds.minX, bounds.maxX)
        val safeMaxY = max(bounds.minY, bounds.maxY)
        return WindowBounceState(
            x = last.x.toDouble().coerceIn(bounds.minX, safeMaxX),
            y = last.y.toDouble().coerceIn(bounds.minY, safeMaxY),
            vx = vx,
            vy = vy,
            settled = false,
        )
    }

    fun step(
        state: WindowBounceState,
        bounds: WindowBounceBounds,
        dtSec: Double,
    ): WindowBounceState {
        if (state.settled) return state
        val safeMaxX = max(bounds.minX, bounds.maxX)
        val safeMaxY = max(bounds.minY, bounds.maxY)
        val dt = if (dtSec.isFinite()) dtSec.coerceIn(MIN_DT, MAX_DT) else 0.016

        var vx = if (state.vx.isFinite()) state.vx else 0.0
        var vy = if (state.vy.isFinite()) state.vy else 0.0
        var x = if (state.x.isFinite()) state.x else bounds.minX
        var y = if (state.y.isFinite()) state.y else bounds.minY

        val onGround = y >= safeMaxY - 0.5 && abs(vy) < 1.0
        if (onGround) {
            y = safeMaxY
            vy = 0.0
            val decel = GROUND_FRICTION * dt
            vx = if (abs(vx) <= decel) 0.0 else vx - sign(vx) * decel
            x += vx * dt
            if (x <= bounds.minX) {
                x = bounds.minX
                vx = abs(vx) * WALL_RESTITUTION
            } else if (x >= safeMaxX) {
                x = safeMaxX
                vx = -abs(vx) * WALL_RESTITUTION
            }
            val nowSettled = abs(vx) < SETTLE_VX
            return WindowBounceState(
                x = x.coerceIn(bounds.minX, safeMaxX),
                y = safeMaxY,
                vx = if (nowSettled) 0.0 else vx,
                vy = 0.0,
                settled = nowSettled,
            )
        }

        val dragFactor = (1.0 - AIR_DRAG * dt).coerceIn(0.8, 1.0)
        vx *= dragFactor
        vy = (vy + GRAVITY * dt) * dragFactor

        x += vx * dt
        y += vy * dt

        if (x <= bounds.minX) {
            x = bounds.minX
            vx = abs(vx) * WALL_RESTITUTION
        } else if (x >= safeMaxX) {
            x = safeMaxX
            vx = -abs(vx) * WALL_RESTITUTION
        }

        if (y <= bounds.minY) {
            y = bounds.minY
            vy = abs(vy) * CEILING_RESTITUTION
        } else if (y >= safeMaxY) {
            y = safeMaxY
            val reboundVy = abs(vy) * FLOOR_RESTITUTION
            vx *= FLOOR_BOUNCE_X_DAMPING
            if (reboundVy < SETTLE_VY) {
                vy = 0.0
                if (abs(vx) < SETTLE_VX) {
                    return WindowBounceState(
                        x = x.coerceIn(bounds.minX, safeMaxX),
                        y = safeMaxY,
                        vx = 0.0,
                        vy = 0.0,
                        settled = true,
                    )
                }
            } else {
                vy = -reboundVy
            }
        }

        return WindowBounceState(
            x = x.coerceIn(bounds.minX, safeMaxX),
            y = y.coerceIn(bounds.minY, safeMaxY),
            vx = vx,
            vy = vy,
            settled = false,
        )
    }
}
