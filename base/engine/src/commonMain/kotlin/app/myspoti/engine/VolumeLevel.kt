package app.myspoti.engine

import kotlin.math.pow

enum class VolumeLevel(private val offsetDb: Double) {
    QUIET(-5.0),
    NORMAL(0.0),
    LOUD(3.0);

    /** The manifest does not give a peak level, so never boost above the original signal. */
    fun multiplier(gainDb: Double?): Double {
        if (gainDb == null || !gainDb.isFinite()) return 1.0
        return 10.0.pow((gainDb + offsetDb).coerceIn(-60.0, 0.0) / 20.0)
    }
}
