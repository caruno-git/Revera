package app.myspoti.host.android

/** Main-thread identity of one built-in extension installation. A retired callback has no effect. */
internal class GeckoInstallFence {
    private var sequence = 0L
    private var pending: Long? = null
    var ready = false
        private set

    fun begin(): Long? {
        if (ready || pending != null) return null
        return (++sequence).also { pending = it }
    }
    fun accepts(attempt: Long): Boolean = pending == attempt && !ready
    fun succeeded(attempt: Long): Boolean {
        if (!accepts(attempt)) return false
        pending = null
        ready = true
        return true
    }
    fun failed(attempt: Long): Boolean {
        if (!accepts(attempt)) return false
        pending = null
        return true
    }
    fun cancel() { pending = null; sequence++ }
    fun reset() { cancel(); ready = false }
}
