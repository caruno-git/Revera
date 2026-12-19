package app.myspoti.host.android
import org.junit.Assert.*
import org.junit.Test
class GeckoNavigationFenceTest {
    @Test fun requestedPageRetiresPreviousPort() {
        val f = GeckoNavigationFence(); f.requested(); assertFalse(f.acceptsPort)
        assertFalse(f.started()); val old = f.generation; f.finished(); assertTrue(f.acceptsPort)
        f.requested(); assertFalse(f.matches(old)); assertFalse(f.acceptsPort)
    }
    @Test fun failedPageCannotFinishOrAcceptMessages() {
        val f = GeckoNavigationFence(); f.requested(); f.started(); val old = f.generation
        assertTrue(f.failed()); assertFalse(f.failed()); f.finished()
        assertFalse(f.matches(old)); assertTrue(f.hasFailed); assertFalse(f.acceptsPort)
    }
    @Test fun redirectOrNewDocumentInvalidatesPriorGeneration() {
        val f = GeckoNavigationFence(); f.requested(); f.started(); val old = f.generation
        assertTrue(f.started()); assertFalse(f.matches(old)); assertTrue(f.acceptsPort)
        f.finished(); assertFalse(f.inFlight); assertTrue(f.acceptsPort)
    }
}
