/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import app.revera.desktop.ui.look.DesktopWindowShakeFeed
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.Timer
import kotlin.math.abs
import kotlin.math.roundToInt

internal interface MotionWindowHandle {
    val x: Int
    val y: Int
    val width: Int
    val height: Int
    val isShowing: Boolean
    val isDisplayable: Boolean
    fun usableBounds(): WindowBounceBounds
    fun setLocation(x: Int, y: Int)
}

private class AwtMotionWindowHandle(private val window: Window) : MotionWindowHandle {
    override val x: Int get() = window.x
    override val y: Int get() = window.y
    override val width: Int get() = window.width
    override val height: Int get() = window.height
    override val isShowing: Boolean get() = window.isShowing
    override val isDisplayable: Boolean get() = window.isDisplayable
    override fun usableBounds(): WindowBounceBounds = readUsableBounceBounds(window)
    override fun setLocation(x: Int, y: Int) = window.setLocation(x, y)
}

@Composable
internal fun DesktopWindowMotionEffect(
    window: Window,
    windowState: WindowState,
    activelyVisible: Boolean,
    windowShakeFeed: DesktopWindowShakeFeed,
) {
    DisposableEffect(window, activelyVisible) {
        if (!activelyVisible) {
            onDispose {}
        } else {
            var timer: Timer? = null
            val tracker = DesktopWindowMotionTracker(
                window = AwtMotionWindowHandle(window),
                windowState = windowState,
                windowShakeFeed = windowShakeFeed,
                onEnsureTicking = {
                    val activeTimer = timer
                    if (activeTimer != null && !activeTimer.isRunning) {
                        activeTimer.start()
                    }
                },
                onStopTicking = {
                    val activeTimer = timer
                    if (activeTimer != null && activeTimer.isRunning) {
                        activeTimer.stop()
                    }
                },
            )
            // Demand-driven 60 Hz timer: stays stopped when stationary so idle CPU is 0%.
            timer = Timer(16) { tracker.onFrameTick() }.apply {
                isRepeats = true
            }
            val moveListener = object : ComponentAdapter() {
                override fun componentMoved(e: ComponentEvent) = tracker.onComponentMoved()
                override fun componentResized(e: ComponentEvent) = tracker.resetMotion()
            }
            window.addComponentListener(moveListener)
            onDispose {
                timer.stop()
                window.removeComponentListener(moveListener)
            }
        }
    }
}

internal fun readUsableBounceBounds(window: Window): WindowBounceBounds {
    val gc = window.graphicsConfiguration
    val screenRect = gc?.bounds ?: Rectangle(0, 0, 1920, 1080)
    val insets = if (gc != null) {
        runCatching { Toolkit.getDefaultToolkit().getScreenInsets(gc) }.getOrNull()
    } else {
        null
    }
    val minX = (screenRect.x + (insets?.left ?: 0)).toDouble()
    val minY = (screenRect.y + (insets?.top ?: 0)).toDouble()
    val usableW = (screenRect.width - (insets?.left ?: 0) - (insets?.right ?: 0)).coerceAtLeast(1)
    val usableH = (screenRect.height - (insets?.top ?: 0) - (insets?.bottom ?: 0)).coerceAtLeast(1)
    val maxX = (minX + usableW - window.width.coerceAtLeast(1)).coerceAtLeast(minX)
    val maxY = (minY + usableH - window.height.coerceAtLeast(1)).coerceAtLeast(minY)
    return WindowBounceBounds(minX = minX, minY = minY, maxX = maxX, maxY = maxY)
}

internal class DesktopWindowMotionTracker(
    private val window: MotionWindowHandle,
    private val windowState: WindowState,
    private val windowShakeFeed: DesktopWindowShakeFeed,
    private val onEnsureTicking: () -> Unit = {},
    private val onStopTicking: () -> Unit = {},
    private val clockNanos: () -> Long = System::nanoTime,
    startupGraceNanos: Long = 450_000_000L,
) {
    private val dragSamples = ArrayDeque<WindowDragSample>()
    private val recentProgrammatic = ArrayDeque<Triple<Int, Int, Long>>()
    private val ignoreUntilNanos = clockNanos() + startupGraceNanos

    private var flingState: WindowBounceState? = null
    private var lastTickNanos = clockNanos()
    private var lastMotionX = window.x
    private var lastMotionY = window.y
    private var lastMotionNanos = 0L
    private var lastMotionVx = 0f
    private var lastMotionVy = 0f

    internal fun hasActiveMotion(): Boolean =
        flingState != null ||
            dragSamples.isNotEmpty() ||
            abs(lastMotionVx) > 40f ||
            abs(lastMotionVy) > 40f

    fun resetMotion() {
        dragSamples.clear()
        flingState = null
        lastMotionNanos = 0L
        lastMotionVx = 0f
        lastMotionVy = 0f
        onStopTicking()
    }

    fun onComponentMoved() {
        val now = clockNanos()
        if (now < ignoreUntilNanos) return
        if (windowState.placement != WindowPlacement.Floating) {
            resetMotion()
            return
        }
        val x = window.x
        val y = window.y
        val cutoff = now - 180_000_000L
        while (recentProgrammatic.isNotEmpty() && recentProgrammatic.first().third < cutoff) {
            recentProgrammatic.removeFirst()
        }
        val isOwnEcho = recentProgrammatic.any { abs(it.first - x) <= 5 && abs(it.second - y) <= 5 }
        if (isOwnEcho) return

        flingState = null
        recordWindowMotion(x, y, now)
        dragSamples.addLast(WindowDragSample(x, y, window.width, window.height, now))
        while (dragSamples.size > 24) {
            dragSamples.removeFirst()
        }
        onEnsureTicking()
    }

    fun onFrameTick() {
        if (!window.isShowing || !window.isDisplayable) {
            onStopTicking()
            return
        }
        if (windowState.placement != WindowPlacement.Floating) {
            resetMotion()
            return
        }
        val now = clockNanos()
        val active = flingState
        if (active == null) {
            handleIdleMotion(now)
            if (!hasActiveMotion()) onStopTicking()
            return
        }
        val dtSec = (now - lastTickNanos) / 1_000_000_000.0
        lastTickNanos = now
        val bounds = window.usableBounds()
        val next = DesktopWindowBouncePhysics.step(active, bounds, dtSec)
        val dvx = (next.vx - active.vx).toFloat()
        val dvy = (next.vy - active.vy).toFloat()
        windowShakeFeed.push(dvx, dvy, next.vx.toFloat(), next.vy.toFloat())
        val nx = next.x.roundToInt()
        val ny = next.y.roundToInt()
        lastMotionX = nx
        lastMotionY = ny
        lastMotionNanos = now
        lastMotionVx = next.vx.toFloat()
        lastMotionVy = next.vy.toFloat()
        recentProgrammatic.addLast(Triple(nx, ny, now))
        while (recentProgrammatic.size > 16) {
            recentProgrammatic.removeFirst()
        }
        window.setLocation(nx, ny)
        flingState = if (next.settled) null else next
        if (next.settled && !hasActiveMotion()) {
            onStopTicking()
        }
    }

    private fun handleIdleMotion(now: Long) {
        if (lastMotionNanos > 0L && now - lastMotionNanos >= 36_000_000L &&
            (abs(lastMotionVx) > 40f || abs(lastMotionVy) > 40f)
        ) {
            windowShakeFeed.push(-lastMotionVx, -lastMotionVy, 0f, 0f)
            lastMotionVx = 0f
            lastMotionVy = 0f
            lastMotionX = window.x
            lastMotionY = window.y
            lastMotionNanos = now
        }
        if (dragSamples.isNotEmpty() &&
            now - dragSamples.last().timeNanos >= DesktopWindowBouncePhysics.RELEASE_SILENCE_NANOS
        ) {
            val candidate = DesktopWindowBouncePhysics.evaluateThrow(
                samples = dragSamples.toList(),
                bounds = window.usableBounds(),
            )
            dragSamples.clear()
            if (candidate != null) {
                flingState = candidate
                lastTickNanos = now
            }
        }
    }

    private fun recordWindowMotion(x: Int, y: Int, now: Long) {
        if (lastMotionNanos == 0L) {
            lastMotionX = x
            lastMotionY = y
            lastMotionNanos = now
            return
        }
        val dtSec = ((now - lastMotionNanos).coerceIn(4_000_000L, 120_000_000L)) / 1_000_000_000f
        val vx = ((x - lastMotionX) / dtSec).coerceIn(-4000f, 4000f)
        val vy = ((y - lastMotionY) / dtSec).coerceIn(-4000f, 4000f)
        windowShakeFeed.push(vx - lastMotionVx, vy - lastMotionVy, vx, vy)
        lastMotionX = x
        lastMotionY = y
        lastMotionNanos = now
        lastMotionVx = vx
        lastMotionVy = vy
    }
}
