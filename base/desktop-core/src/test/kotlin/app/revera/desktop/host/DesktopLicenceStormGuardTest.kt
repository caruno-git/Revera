/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.spotify.SpotifyApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopLicenceStormGuardTest {

    @Test
    fun `escalates exponential backoff ladder 15s, 30s, 60s, 120s and activates storm after two failures within 90s`() {
        var now = 1_000L
        val guard = DesktopLicenceStormGuard(clock = { now })

        val first = guard.recordHttpStatus(429)
        assertNotNull(first)
        assertEquals(15_000L, first?.delayMs)
        assertFalse(first?.stormActive ?: true)
        assertEquals(1, first?.failureCount)
        assertEquals(15_000L, guard.holdRemainingMs())
        assertEquals(0L, guard.stormHoldRemainingMs())

        now += 20_000L
        val second = guard.recordHttpStatus(503)
        assertNotNull(second)
        assertEquals(30_000L, second?.delayMs)
        assertTrue(second?.stormActive ?: false)
        assertEquals(2, second?.failureCount)
        assertEquals(30_000L, guard.stormHoldRemainingMs())

        now += 35_000L
        val third = guard.recordHttpStatus(500)
        assertEquals(60_000L, third?.delayMs)
        assertTrue(third?.stormActive ?: false)
        assertEquals(3, third?.failureCount)

        now += 65_000L
        val fourth = guard.recordHttpStatus(429)
        assertEquals(120_000L, fourth?.delayMs)
        assertTrue(fourth?.stormActive ?: false)
        assertEquals(4, fourth?.failureCount)

        now += 80_000L
        val fifth = guard.recordHttpStatus(502)
        assertEquals(120_000L, fifth?.delayMs)
        assertEquals(5, fifth?.failureCount)

        val snap = guard.snapshot()
        assertTrue(snap.stormActive)
        assertEquals(120_000L, snap.holdRemainingMs)
        assertEquals(5, snap.failureCount)
        assertTrue(snap.lastFailureReason.orEmpty().contains("502"))
    }

    @Test
    fun `does not escalate into storm when failures are spaced past 90s storm window`() {
        var now = 10_000L
        val guard = DesktopLicenceStormGuard(clock = { now })

        val first = guard.recordHttpStatus(429)
        assertEquals(15_000L, first?.delayMs)
        assertFalse(guard.isStormActive())

        now += 100_000L
        val second = guard.recordHttpStatus(429)
        assertEquals(15_000L, second?.delayMs)
        assertEquals(1, second?.failureCount)
        assertFalse(guard.isStormActive())
    }

    @Test
    fun `resets backoff ladder and storm state after 5 minute quiet period`() {
        var now = 5_000L
        val guard = DesktopLicenceStormGuard(clock = { now })

        guard.recordHttpStatus(429)
        now += 10_000L
        guard.recordHttpStatus(500)
        assertTrue(guard.isStormActive())
        assertEquals(2, guard.snapshot().failureCount)

        now += DesktopLicenceStormGuard.QUIET_RESET_MS
        val quietSnap = guard.snapshot()
        assertFalse(quietSnap.stormActive)
        assertEquals(0L, quietSnap.holdRemainingMs)
        assertEquals(0, quietSnap.failureCount)
        assertNull(quietSnap.lastFailureReason)

        now += 1_000L
        val fresh = guard.recordHttpStatus(429)
        assertEquals(15_000L, fresh?.delayMs)
        assertEquals(1, fresh?.failureCount)
        assertFalse(fresh?.stormActive ?: true)
    }

    @Test
    fun `distinguishes retryable 429 and 5xx from other HTTP statuses and supports healthy playback reset`() {
        var now = 1_000L
        val guard = DesktopLicenceStormGuard(clock = { now })

        assertNull(guard.recordHttpStatus(200))
        assertFalse(guard.licenceRefusedWithin(15_000L))

        assertNull(guard.recordHttpStatus(402, "HTTP 402 payment required"))
        assertTrue(guard.licenceRefusedWithin(15_000L))
        assertEquals(0, guard.snapshot().failureCount)
        assertFalse(guard.isLicenceLimited())

        now += 2_000L
        val backoff = guard.recordHttpStatus(429)
        assertNotNull(backoff)
        assertTrue(guard.isLicenceLimited())

        // Hold has not expired yet, so healthy playback callback must not clear it prematurely.
        now += 5_000L
        guard.onHealthyPlayback()
        assertTrue(guard.isLicenceLimited())

        // Once hold expires and stable window elapses without new failures, guard resets cleanly.
        now += 15_000L
        guard.onHealthyPlayback()
        val snap = guard.snapshot()
        assertFalse(snap.stormActive)
        assertEquals(0, snap.failureCount)
        assertEquals(0L, snap.holdRemainingMs)
    }

    @Test
    fun `listen sync bridge tracks Spotify licence events and publishes storm snapshot`() = runBlocking {
        var now = 50_000L
        val parentScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val guard = DesktopLicenceStormGuard(clock = { now })
        val bridge = DesktopListenSyncBridge(
            scope = parentScope,
            logger = RecordingDesktopLogger(),
            licenceGuard = guard,
            clock = { now },
        )
        try {
            val fakeHost = FakeBridgeHost()
            val api = SpotifyApi(fakeHost, parentScope, OkHttpClient())
            val syncHost = FakeListenSyncHost(enabled = true)

            bridge.attachHost(syncHost)
            bridge.bindSpotify(api)
            assertEquals("spotify", bridge.status.value.provider)
            assertTrue(bridge.status.value.enabled)

            fakeHost.emitMessage("""{"type":"net","url":"https://gue1-spclient.spotify.com/widevine-license/v1/audio/license","status":429}""")
            val deadline = System.currentTimeMillis() + 3_000L
            while (bridge.status.value.licenceGuard.failureCount < 1 && System.currentTimeMillis() < deadline) {
                delay(20L)
            }
            assertEquals(1, bridge.status.value.licenceGuard.failureCount)
            assertFalse(bridge.status.value.licenceGuard.stormActive)

            now += 15_000L
            bridge.recordLicenceFailure(503)
            val stormSnap = bridge.status.value
            assertTrue(stormSnap.licenceGuard.stormActive)
            assertEquals(2, stormSnap.licenceGuard.failureCount)
            assertEquals(30_000L, stormSnap.licenceGuard.holdRemainingMs)
            assertTrue(stormSnap.note.orEmpty().contains("Licence backoff active"))

            bridge.setEnabled(false)
            val disabledDeadline = System.currentTimeMillis() + 2_000L
            while (bridge.status.value.enabled && System.currentTimeMillis() < disabledDeadline) {
                delay(20L)
            }
            assertFalse(bridge.status.value.enabled)
        } finally {
            bridge.close()
            parentScope.cancel()
        }
    }
}
