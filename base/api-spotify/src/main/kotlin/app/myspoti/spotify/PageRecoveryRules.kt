package app.myspoti.spotify

import app.myspoti.api.NowPlaying
import app.myspoti.api.Queue
import app.myspoti.api.Uri

/**
 * What [SpotifyPlayer] plays on a new page and around an ad, without the page.
 *
 * While the page only mirrors a song the app plays itself ([SpotifyPlayer.setMirroring]: the
 * local player is heard, the page plays the same song unheard so Spotify counts it), the app's
 * mirror alone says what the page plays. Reported (2.1.0, log seen): an ad on the mirror, the
 * user's next, a reload; then the song the mirror had sent before the ad ("picked before the
 * ad") and an even older one ("page back after a reload: … goes on") were both played on the new
 * page, next to the mirror's own song, and the ad's unmute made the page heard over the local player.
 */
object PageRecoveryRules {
    /**
     * Whether a song played just before an ad (the ad came in its place) is kept to be played
     * again after the break. Not the mirror's: it sends the local player's song itself, which may
     * be another one by then.
     */
    fun keepsPickBeforeAd(mirrored: Boolean): Boolean = !mirrored

    /** What a page that is ready again plays. */
    enum class PageBack {
        /** Nothing (our own reload says itself what plays, or nothing played). */
        NOTHING,
        /** The song picked before an ad, held over the reload. */
        PICK,
        /** What played when the page went away, where it was. */
        RESUME,
        /** The song the user asked for during the reload. */
        INTENT,
        /** Nothing from here: the mirror plays the local player's song again. */
        MIRROR,
    }

    /**
     * [ownReload]: the page came back from a reload of ours, read when "ready" came (not after a
     * call that waits for the page, by which time our reload may be over). [pickHeld]: a song
     * picked before an ad waits for the new page; [lost]: something played when the page went;
     * [intent]: the user asked for a song meanwhile.
     */
    fun pageBack(ownReload: Boolean, mirrored: Boolean, pickHeld: Boolean, lost: Boolean, intent: Boolean): PageBack = when {
        mirrored -> PageBack.MIRROR
        ownReload -> PageBack.NOTHING
        pickHeld -> PageBack.PICK
        lost -> PageBack.RESUME
        intent -> PageBack.INTENT
        else -> PageBack.NOTHING
    }

    /** After our own reload: whether the player plays a song there itself (else the mirror does). */
    fun playsAfterOwnReload(mirrored: Boolean): Boolean = !mirrored

    /**
     * The songs of the user's queue [queued] (before our reload) to add again to the new page's:
     * all in their order, but for the one now [playing] (played on from the queue) and those the
     * page lists already ([has]). Reported: the queue was gone after an ad got past by a reload (#144).
     */
    fun requeued(queued: List<Uri>, playing: Uri?, has: Collection<Uri>): List<Uri> {
        // Played on from the queue: that song and the ones before it in the queue are done.
        val from = queued.indexOf(playing).let { if (it >= 0) it + 1 else 0 }
        // One restored occurrence accounts for one queued occurrence, not every copy of its URI.
        val counts = has.groupingBy { it }.eachCount().toMutableMap()
        return queued.drop(from).filter { uri ->
            val count = counts[uri] ?: 0
            if (count == 0) true else { counts[uri] = count - 1; false }
        }
    }

    /**
     * [q] is the queue nothing was played on yet: a page just loaded by us reports it before its
     * first play. Publishing it would wipe the queue on screen to zero while our reload plays on
     * and adds the user's queue again.
     */
    fun isBlankQueue(q: Queue): Boolean = q.current == null && q.queued.isEmpty() && q.nextUp.isEmpty()

    /**
     * Whether the song a reload plays on to ([onward]) is one of the user's [queued] songs: it is
     * played from the queue restored on the new page, not as a track of the list it was queued in
     * (a play of the list with that track resets the page's queue, and the songs queued after it
     * then do not follow). Not when repeat-one or a pick made during the ad decides what plays.
     */
    fun playsQueuedOnward(queued: List<Uri>, onward: Uri?, repeatTrack: Boolean, pickHeld: Boolean): Boolean = onward != null && onward in queued && !repeatTrack && !pickHeld

    /**
     * The item songs restored at the head of the queue play after: the first queued one, or (none
     * queued) the first of the list's own. Inserting before it (not adding at the queue's tail,
     * which plays only once the whole list is done) is what makes restored songs follow the
     * current one.
     */
    fun queueHead(queued: List<NowPlaying>, nextUp: List<NowPlaying>): NowPlaying? = queued.firstOrNull() ?: nextUp.firstOrNull()
}
