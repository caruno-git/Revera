package app.myspoti.engine.android

import app.myspoti.engine.VolumeLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeNormalizationTest {
    @Test fun levelsAdjustTheSameTrackInOrder() {
        val gainDb = -6.020599913
        assertEquals(0.5, VolumeLevel.NORMAL.multiplier(gainDb), 0.00001)
        assertTrue(VolumeLevel.QUIET.multiplier(gainDb) < VolumeLevel.NORMAL.multiplier(gainDb))
        assertTrue(VolumeLevel.LOUD.multiplier(gainDb) > VolumeLevel.NORMAL.multiplier(gainDb))
    }

    @Test fun loudNeverBoostsAboveTheOriginalSignal() {
        for (gain in listOf(null, Double.NaN, Double.NEGATIVE_INFINITY, 0.0, 6.0)) {
            assertEquals(1.0, VolumeLevel.LOUD.multiplier(gain), 0.0)
        }
    }
}
