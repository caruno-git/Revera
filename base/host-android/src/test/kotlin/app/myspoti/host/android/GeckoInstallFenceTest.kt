package app.myspoti.host.android

import org.junit.Assert.*
import org.junit.Test

class GeckoInstallFenceTest {
    @Test fun acceptsExactlyOneAttemptUntilItSettles() {
        val f = GeckoInstallFence()
        val a = f.begin()!!
        assertNull(f.begin())
        assertTrue(f.accepts(a))
        assertTrue(f.succeeded(a))
        assertTrue(f.ready)
        assertFalse(f.failed(a))
        assertNull(f.begin())
    }
    @Test fun rejectsObsoleteResultsAfterTimeoutOrReplacement() {
        val f = GeckoInstallFence()
        repeat(1000) {
            val a = f.begin()!!
            f.cancel()
            val b = f.begin()!!
            assertNotEquals(a, b)
            assertFalse(f.succeeded(a))
            assertFalse(f.failed(a))
            assertTrue(f.accepts(b))
            assertTrue(f.failed(b))
            assertFalse(f.ready)
        }
        val a = f.begin()!!
        f.reset()
        val b = f.begin()!!
        assertFalse(f.succeeded(a))
        assertTrue(f.succeeded(b))
        f.reset()
        assertFalse(f.ready)
    }
}
