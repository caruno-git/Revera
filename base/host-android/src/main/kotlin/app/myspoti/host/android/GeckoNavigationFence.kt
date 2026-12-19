package app.myspoti.host.android

/** Main-thread state for one navigation, never used to infer playback permission. */
internal class GeckoNavigationFence {
    var generation = 0L
        private set
    private enum class Phase { IDLE, REQUESTED, STARTED, FINISHED, FAILED }
    private var phase = Phase.IDLE
    val hasStarted get() = phase == Phase.STARTED
    val inFlight get() = phase == Phase.REQUESTED || phase == Phase.STARTED
    val acceptsPort get() = phase == Phase.STARTED || phase == Phase.FINISHED
    val hasFailed get() = phase == Phase.FAILED
    fun matches(epoch: Long) = epoch == generation
    fun requested() { generation++; phase = Phase.REQUESTED }
    /** Return true if the bridge has not yet been notified for this navigation. */
    fun started(): Boolean {
        val announce = phase != Phase.REQUESTED
        if (announce) generation++
        phase = Phase.STARTED
        return announce
    }
    fun finished() { if (phase == Phase.STARTED) phase = Phase.FINISHED }
    fun failed(): Boolean {
        if (!inFlight) return false
        generation++
        phase = Phase.FAILED
        return true
    }
}
