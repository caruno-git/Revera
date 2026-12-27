/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

/** Player-response filtering runs before the site's own scripts, independently of the player bridge. */
object YtmAdBlock {
    val SCRIPT: String by lazy { loadYtmResource("/ytmusic/ytm-adblock.js") }
}
