package com.music.spotui.data

import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InternetReachabilityTest {
    @Test fun failedProbeCannotLeaveAvailabilityUnknown() = runTest {
        val state = InternetReachability(backgroundScope, { throw java.io.IOException("unreachable") })
        state.update("wifi", true, false, false)
        runCurrent()
        assertEquals(false, state.available.value)
    }

    @Test fun anOfflineReadDoesNotWaitForTheWebPlayerOrStartARequest() = runTest {
        val state = InternetReachability(backgroundScope, { false })
        state.update(null, false, false, false)
        var requested = false
        val result = runCatching { state.read { requested = true; awaitCancellation() } }
        assertTrue(result.exceptionOrNull() is NoInternetConnection)
        assertFalse(requested)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun losingTheNetworkEndsAnInFlightRead() = runTest {
        val state = InternetReachability(backgroundScope, { false })
        state.update("wifi", true, true, false)
        var cancelled = false
        val request = async { runCatching { state.read { try { awaitCancellation() } finally { cancelled = true } } } }
        runCurrent()
        state.update(null, false, false, false)
        runCurrent()
        assertTrue(request.await().exceptionOrNull() is NoInternetConnection)
        assertTrue(cancelled)
    }

    @Test fun noDefaultNetworkIsOfflineImmediatelyWithoutProbing() = runTest {
        var calls = 0
        val state = InternetReachability(backgroundScope, { calls++; true })
        state.update(null, false, false, false)
        assertEquals(false, state.available.value)
        runCurrent()
        assertEquals(0, calls)
    }

    @Test fun unvalidatedWifiHasABoundedCheckAndRecoversWithoutChangingNetworks() = runTest {
        var works = false
        val state = InternetReachability(backgroundScope, { works })
        state.update("wifi", true, false, false)
        assertNull(state.available.value)
        runCurrent()
        assertEquals(false, state.available.value)
        works = true
        advanceTimeBy(15_000); runCurrent()
        assertEquals(true, state.available.value)
    }

    @Test fun aVpnThatBlocksAndroidValidationCanStillBeOnline() = runTest {
        val state = InternetReachability(backgroundScope, { true })
        state.update("vpn", true, false, false)
        runCurrent()
        assertEquals(true, state.available.value)
    }

    @Test fun stalledProbeCannotLeaveLoadingUnbounded() = runTest {
        val state = InternetReachability(backgroundScope, { awaitCancellation() })
        state.update("wifi", true, false, false)
        runCurrent(); advanceTimeBy(3_001); runCurrent()
        assertEquals(false, state.available.value)
    }

    @Test fun oldProbeCannotOverrideANewNetworkOrNetworkLoss() = runTest {
        val answer = CompletableDeferred<Boolean>()
        val state = InternetReachability(backgroundScope, { answer.await() })
        state.update("wifi", true, false, false); runCurrent()
        state.update("mobile", true, true, false)
        answer.complete(false); runCurrent()
        assertEquals(true, state.available.value)
        state.update(null, false, false, false)
        assertEquals(false, state.available.value)
    }

    @Test fun captivePortalIsNotInternetEvenWhenItHasInternetCapability() = runTest {
        val state = InternetReachability(backgroundScope, { error("must not probe a portal") })
        state.update("wifi", true, false, true)
        assertEquals(false, state.available.value)
    }
}
