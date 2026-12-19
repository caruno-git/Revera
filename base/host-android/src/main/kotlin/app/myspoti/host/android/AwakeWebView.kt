/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.android

import android.content.Context
import android.view.View
import android.webkit.WebView

/**
 * The engine's WebView, not hidden as far as Chromium knows while it is awake ([setAwake]: the
 * page plays, or a command is on its way). A page Chromium sees hidden has
 * its timers held to one wake-up a second, then to one a minute once it has been hidden five
 * minutes without sound (measured on the test phone, app in the background: eight 38 ms steps
 * took 7.8 s). Everything the page does on a timer waited on that: the fades (a song resumed
 * after a pause stayed nearly silent for seconds), Spotify's own hand-over at the end of a song,
 * and the work behind a command sent after a long pause.
 *
 * Only Chromium is told: the framework still sees the view's real visibility, so a hidden page
 * is never drawn (see [WebPlayerHost.attach]). Chromium reads the view's visibility through
 * [getVisibility], and the window's through [getWindowVisibility] when the view is set up and
 * [onWindowVisibilityChanged] afterwards (the callback alone left the page hidden).
 */
internal class AwakeWebView(context: Context) : WebView(context) {
    init {
        suppressRequestedWithHeader()
    }

    /** Told visible to Chromium; off, Chromium sees the view's and the window's real visibility. */
    private var awake = true
    /** The window's visibility as the framework last said it. */
    private var realWindowVisibility = View.VISIBLE

    override fun getVisibility(): Int = if (awake) View.VISIBLE else super.getVisibility()
    override fun getWindowVisibility(): Int = if (awake) View.VISIBLE else super.getWindowVisibility()
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, if (awake) View.VISIBLE else visibility)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        realWindowVisibility = visibility
        super.onWindowVisibilityChanged(if (awake) View.VISIBLE else visibility)
    }

    /**
     * Idle (nothing played, no command for a while): Chromium is told the truth, so a page nobody
     * uses is throttled as a hidden tab is (timers once a second, then once a minute). Its view and
     * window visibility are both said again, as Chromium reads them only on these calls.
     */
    fun setAwake(on: Boolean) {
        if (on == awake) return
        awake = on
        val window = if (on) View.VISIBLE else if (isAttachedToWindow) realWindowVisibility else View.GONE
        super.onWindowVisibilityChanged(window)
        onVisibilityChanged(this, getVisibility())
    }

    /**
     * Closing the app (swiped from recents, back) destroys the activity and its window, and the
     * view leaves the window with it. Chromium then marks the page's view and window hidden and
     * tears down its compositor: the music stopped for a moment until the player's repair
     * restarted it (reported on build 2022), while the foreground service was still there. The
     * departure is kept from Chromium, as the visibility above is: the page keeps playing as in
     * a window that is on screen, and Chromium is told for real when the view is attached
     * again (the new window needs a fresh attach) or destroyed.
     */
    private var detachHeld = false

    override fun onDetachedFromWindow() {
        detachHeld = true
    }

    override fun onAttachedToWindow() {
        releaseFromWindow()
        super.onAttachedToWindow()
    }

    override fun destroy() {
        releaseFromWindow()
        super.destroy()
    }

    /** Tells Chromium about a detach that was held back; no-op when none is pending. */
    fun releaseFromWindow() {
        if (!detachHeld) return
        detachHeld = false
        super.onDetachedFromWindow()
    }
}
