package app.myspoti.extensions

/** Thread-safe sliding-window rate limiter shared by extension runtime bridges. */
internal class ExtSlidingWindowLimiter(
    private val max: Int,
    private val windowMs: Long = 60_000L,
) {
    private val times = ArrayDeque<Long>()

    /** Records one call if fewer than [max] occurred within [windowMs]; returns false otherwise. */
    fun tryAcquire(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > windowMs) {
                times.removeFirst()
            }
            if (times.size >= max) return false
            times.addLast(now)
            return true
        }
    }

    /** Records one call or throws via [wrapError] when the per-minute limit is exceeded. */
    fun acquireOrThrow(what: String, wrapError: (String) -> RuntimeException) {
        if (!tryAcquire()) throw wrapError("more than $max $what in a minute")
    }
}
