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
            val tracker = DesktopWindowMotionTracker(window, windowState, windowShakeFeed)
            val moveListener = object : ComponentAdapter() {
                override fun componentMoved(e: ComponentEvent) = tracker.onComponentMoved()
                override fun componentResized(e: ComponentEvent) = tracker.resetMotion()
            }
            window.addComponentListener(moveListener)
            val timer = Timer(16) { tracker.onFrameTick() }.apply {
                isRepeats = true
                start()
            }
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

private class DesktopWindowMotionTracker(
    private val window: Window,
    private val windowState: WindowState,
    private val windowShakeFeed: DesktopWindowShakeFeed,
) {
    private val dragSamples = ArrayDeque<WindowDragSample>()
    private val recentProgrammatic = ArrayDeque<Triple<Int, Int, Long>>()
    private val ignoreUntilNanos = System.nanoTime() + 450_000_000L

    private var flingState: WindowBounceState? = null
    private var lastTickNanos = System.nanoTime()
    private var lastMotionX = window.x
    private var lastMotionY = window.y
    private var lastMotionNanos = 0L
    private var lastMotionVx = 0f
    private var lastMotionVy = 0f

    fun resetMotion() {
        dragSamples.clear()
        flingState = null
        lastMotionNanos = 0L
        lastMotionVx = 0f
        lastMotionVy = 0f
    }

    fun onComponentMoved() {
        val now = System.nanoTime()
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
    }

    fun onFrameTick() {
        if (!window.isShowing || !window.isDisplayable) return
        if (windowState.placement != WindowPlacement.Floating) {
            resetMotion()
            return
        }
        val now = System.nanoTime()
        val active = flingState
        if (active == null) {
            handleIdleMotion(now)
            return
        }
        val dtSec = (now - lastTickNanos) / 1_000_000_000.0
        lastTickNanos = now
        val bounds = readUsableBounceBounds(window)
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
                bounds = readUsableBounceBounds(window),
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
