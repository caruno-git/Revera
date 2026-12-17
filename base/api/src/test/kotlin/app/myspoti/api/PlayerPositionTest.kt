package app.myspoti.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlayerPositionTest {
    private fun state(position: Long, paused: Boolean = false, buffering: Boolean = false, duration: Long = 213712L) =
        PlayerState(NowPlaying(ItemKind.TRACK, "spotify:track:test", null, "Test", emptyList(), null, null, duration),
            null, isPaused = paused, isBuffering = buffering, positionMs = position, timestampMs = 1000L,
            speed = 1.0, shuffle = false, repeat = Repeat.OFF, restrictions = PlayerRestrictions())
    @Test fun bufferingDoesNotAdvance() { assertEquals(157097L, state(157097L, buffering = true).positionAt(5000L)) }
    @Test fun pausedPositionIsBounded() { assertEquals(213712L, state(541555L, paused = true).positionAt(5000L)) }
    @Test fun futureTimestampDoesNotRewind() { assertEquals(100L, state(100L).positionAt(0L)) }
    @Test fun unknownDurationDoesNotResetClock() { assertEquals(1100L, state(100L, duration = 0L).positionAt(2000L)) }
}
