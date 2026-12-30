package com.music.spotui.data

/**
 * Which tap on an item is its newest one, and what becomes of a write that failed. A change Spotify
 * did not answer is kept for later ([keep]) instead of undone, and as long as one waits ([kept]) the
 * next taps on that item wait behind it, so an older change never lands on top of a newer one.
 */
class LibraryTaps(private val kept: (uri: String) -> Boolean?, private val keep: (uri: String, saved: Boolean) -> Unit) {
    enum class Failed {
        /** It waits in the outbox and stays on screen. */
        KEPT,
        /** Spotify refused it: the screen goes back. */
        UNDO,
        /** A newer tap on the item decides. */
        REPLACED,
    }

    private val newest = HashMap<String, Long>()
    private var count = 0L

    /** The number of this tap, to be written now; null when it was kept for later. */
    @Synchronized fun tapped(uri: String, saved: Boolean, online: Boolean): Long? {
        if (!online || kept(uri) != null) {
            newest.remove(uri)
            keep(uri, saved)
            return null
        }
        return (++count).also { newest[uri] = it }
    }

    @Synchronized fun sent(uri: String, tap: Long) { if (newest[uri] == tap) newest.remove(uri) }

    @Synchronized fun failed(uri: String, tap: Long, saved: Boolean, error: Throwable): Failed {
        if (newest[uri] != tap) return Failed.REPLACED
        newest.remove(uri)
        if (LibraryOutbox.failureOf(error) != LibraryOutbox.Failure.NETWORK) return Failed.UNDO
        keep(uri, saved)
        return Failed.KEPT
    }
}
