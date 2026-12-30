package com.music.spotui.di

import app.myspoti.engine.NativeEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NativeRecoveryTest {
    private fun now(playing: Boolean, buffering: Boolean = false, positionMs: Long = 60_000, atMs: Long = 1_000_000, uri: String = "spotify:track:a") =
        NativeEngine.Now(uri, "a", "b", "c", null, durationMs = 200_000, playing = playing, positionMs = positionMs, atMs = atMs,
            contextUri = "spotify:playlist:p", buffering = buffering)

    @Test fun aPlayingSongGoesOnWhereItWas() {
        assertEquals(ResumeTarget("spotify:track:a", "spotify:playlist:p", 75_000), resumeTarget(now(true), null, 0, 1_015_000))
        assertEquals("not past its end", 200_000L, resumeTarget(now(true), null, 0, 9_000_000)?.positionMs)
    }

    @Test fun aSongWaitingForItsDataGoesOnToo() {
        assertEquals("the wait is not counted", 60_000L, resumeTarget(now(false, buffering = true), null, 0, 1_040_000)?.positionMs)
    }

    @Test fun aPausedSongStaysPaused() {
        assertNull(resumeTarget(now(false), null, 0, 1_001_000))
        assertNull("a jump in a paused song", resumeTarget(now(false, buffering = true), "spotify:track:a", 0, 1_001_000))
        assertNull("paused by the user since", resumeTarget(now(true), null, 1_000_500, 1_001_000))
        assertNull("nothing played", resumeTarget(null, null, 0, 1_001_000))
        assertEquals("another song after a paused one", "spotify:track:a", resumeTarget(now(false, buffering = true), "spotify:track:b", 0, 1_001_000)?.uri)
    }

    @Test fun onlyMissingDataIsAConnectionLost() {
        assertTrue(lostItsData("player: ERROR_CODE_IO_NETWORK_CONNECTION_FAILED: Unable to connect at 3 ms"))
        assertFalse(lostItsData("player: ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED: licence at 0 ms"))
        assertFalse(lostItsData("player: ERROR_CODE_DECODING_FAILED: x at 0 ms"))
    }

    @Test fun recoveryIsTriedUntilItWorks() = runTest {
        val failures = ArrayList<Exception>()
        assertTrue(recoverRetrying(listOf(1_000, 2_000, 5_000, 10_000), MutableStateFlow(true), { true }, { failures += it }) { n ->
            if (n < 3) throw java.io.IOException("no network")
            true
        })
        assertEquals(2, failures.size)
        assertEquals(8_000L, currentTime)
    }

    @Test fun theNetworkComingBackEndsTheWait() = runTest {
        val online = MutableStateFlow<Boolean?>(true)
        launch { delay(3_000); online.value = false; delay(4_000); online.value = null; delay(1_000); online.value = true }
        waitOrOnline(60_000, online)
        assertEquals(8_500L, currentTime)
        waitOrOnline(10_000, online) // It stays: the whole wait.
        assertEquals(18_500L, currentTime)
    }

    @Test fun recoveryEndsWhenTheUserAsksForSomethingElse() = runTest {
        var tries = 0
        assertFalse(recoverRetrying(listOf(1_000, 2_000, 5_000), MutableStateFlow(true), { tries < 1 }, {}) { tries++; false })
        assertEquals(1, tries)
    }
}
