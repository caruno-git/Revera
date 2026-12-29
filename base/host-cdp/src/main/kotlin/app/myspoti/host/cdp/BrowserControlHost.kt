/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import app.myspoti.spotify.bridge.BridgeHost

/**
 * Common control interface for headless desktop browser workers (Chromium CDP via [CdpHost] and
 * Mozilla Firefox WebDriver BiDi via [BiDiHost]).
 */
interface BrowserControlHost : BridgeHost {
    suspend fun evaluateAsyncValue(script: String): String?

    suspend fun setCookies(cookies: List<Pair<String, String>>, domain: String)

    suspend fun clearBrowserCookies()

    suspend fun navigate(url: String)

    suspend fun reload()

    suspend fun setLowPowerMode(enabled: Boolean)

    suspend fun setAdBlockEnabled(enabled: Boolean)

    suspend fun setAdMuted(muted: Boolean)

    suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean)

    suspend fun trimIdleMemory()

    fun close()
}
