/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import app.revera.desktop.ui.look.DesktopWindowShakeFeed
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopWindowMotionIdleTest {

    @Test
    fun motionTrackerStaysStoppedWhenIdleStartsOnDragAndStopsOnceSettled() {
        var nowNs = 1_000_000_000L
        var timerRunning = false
        var startCount = 0
        var stopCount = 0
        val handle = FakeMotionWindowHandle(x = 120, y = 120)
        val windowState = WindowState(placement = WindowPlacement.Floating)
        val tracker = DesktopWindowMotionTracker(
            window = handle,
            windowState = windowState,
            windowShakeFeed = DesktopWindowShakeFeed(),
            onEnsureTicking = {
                if (!timerRunning) {
                    timerRunning = true
                    startCount++
                }
            },
            onStopTicking = {
                if (timerRunning) {
                    timerRunning = false
                    stopCount++
                }
            },
            clockNanos = { nowNs },
            startupGraceNanos = 0L,
        )

        // Completely stationary on startup -> timer never runs.
        assertFalse(tracker.hasActiveMotion())
        assertFalse(timerRunning)
        assertEquals(0, startCount)

        // Gentle window drag starts the demand-driven timer.
        nowNs += 50_000_000L
        handle.x = 132
        tracker.onComponentMoved()
        assertTrue(timerRunning)
        assertEquals(1, startCount)

        // After release silence passes with low velocity, next tick clears samples and stops timer.
        nowNs += DesktopWindowBouncePhysics.RELEASE_SILENCE_NANOS + 50_000_000L
        tracker.onFrameTick()
        assertFalse(tracker.hasActiveMotion())
        assertFalse(timerRunning)
        assertEquals(1, stopCount)

        // Maximizing/resizing never starts the timer.
        windowState.placement = WindowPlacement.Maximized
        nowNs += 50_000_000L
        handle.x = 0
        tracker.onComponentMoved()
        assertFalse(timerRunning)
        assertEquals(1, startCount)
    }

    private class FakeMotionWindowHandle(
        override var x: Int,
        override var y: Int,
        override val width: Int = 900,
        override val height: Int = 580,
        override val isShowing: Boolean = true,
        override val isDisplayable: Boolean = true,
    ) : MotionWindowHandle {
        override fun usableBounds(): WindowBounceBounds = WindowBounceBounds(0.0, 0.0, 1020.0, 500.0)
        override fun setLocation(x: Int, y: Int) {
            this.x = x
            this.y = y
        }
    }
}
