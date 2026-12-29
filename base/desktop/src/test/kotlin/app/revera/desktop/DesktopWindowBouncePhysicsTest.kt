package app.revera.desktop

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopWindowBouncePhysicsTest {

    private val bounds = WindowBounceBounds(minX = 0.0, minY = 0.0, maxX = 1000.0, maxY = 500.0)

    @Test
    fun gentleDragStaysHangingInPlaceWithoutLaunching() {
        val t0 = 1_000_000_000L
        val slowSamples = listOf(
            WindowDragSample(100, 100, 900, 580, t0),
            WindowDragSample(110, 104, 900, 580, t0 + 35_000_000L),
            WindowDragSample(120, 108, 900, 580, t0 + 70_000_000L),
            WindowDragSample(128, 112, 900, 580, t0 + 105_000_000L),
        )
        assertNull(DesktopWindowBouncePhysics.evaluateThrow(slowSamples, bounds))
    }

    @Test
    fun resizeEventsNeverTriggerThrow() {
        val t0 = 1_000_000_000L
        val resizeSamples = listOf(
            WindowDragSample(100, 100, 900, 580, t0),
            WindowDragSample(160, 100, 960, 580, t0 + 20_000_000L),
            WindowDragSample(220, 100, 1020, 580, t0 + 40_000_000L),
        )
        assertNull(DesktopWindowBouncePhysics.evaluateThrow(resizeSamples, bounds))
    }

    @Test
    fun fastThrowLaunchesBouncesOffWallsAndSettlesAtBottom() {
        val t0 = 1_000_000_000L
        val fastSamples = listOf(
            WindowDragSample(200, 220, 900, 580, t0),
            WindowDragSample(255, 200, 900, 580, t0 + 25_000_000L),
            WindowDragSample(320, 175, 900, 580, t0 + 50_000_000L),
            WindowDragSample(390, 150, 900, 580, t0 + 75_000_000L),
        )
        val launched = DesktopWindowBouncePhysics.evaluateThrow(fastSamples, bounds)
        assertNotNull(launched)

        var state = launched!!
        var hitRightWall = false
        var bouncedFloor = false
        var steps = 0

        while (!state.settled && steps < 1000) {
            val prevVy = state.vy
            state = DesktopWindowBouncePhysics.step(state, bounds, 0.016)
            assertTrue(state.x.isFinite() && state.y.isFinite())
            assertTrue(state.x >= bounds.minX && state.x <= bounds.maxX)
            assertTrue(state.y >= bounds.minY && state.y <= bounds.maxY)
            if (state.x >= bounds.maxX - 0.5) hitRightWall = true
            if (prevVy > 150.0 && state.vy < 0.0) bouncedFloor = true
            steps += 1
        }

        assertTrue(hitRightWall, "Fast rightward throw should bounce off the right screen edge")
        assertTrue(bouncedFloor, "Thrown window should bounce on the bottom edge before settling")
        assertTrue(state.settled, "Window should eventually come to rest at the bottom")
        assertEquals(bounds.maxY, state.y, 0.001)
        assertEquals(0.0, state.vx, 0.001)
        assertEquals(0.0, state.vy, 0.001)
    }
}
