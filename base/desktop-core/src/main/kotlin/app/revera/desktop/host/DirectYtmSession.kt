/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.io.Closeable

/**
 * Pure-JVM [PageHost] + [SessionCookies] implementation for [app.myspoti.ytmusic.YtmAccount].
 *
 * `InnerTube` executes all YouTube Music browse, search, library, and rating calls directly over
 * OkHttp using the persisted `Cookie` header (`SAPISID` / `__Secure-3PAPISID`), requiring zero
 * browser processes or CDP sessions.
 */
internal class DirectYtmHost(
    initialCookies: List<PassCookie>,
    private val onClearPersisted: () -> Unit = {},
) : PageHost, SessionCookies, Closeable {
    private val lock = Any()
    private var cookies: List<PassCookie> = DesktopSessionCookieVault.sanitizeCookies(initialCookies)

    override val messages: Flow<String> = emptyFlow()
    override val loads: Flow<String> = emptyFlow()

    fun setCookies(newCookies: List<PassCookie>) {
        synchronized(lock) {
            cookies = DesktopSessionCookieVault.sanitizeCookies(newCookies)
        }
    }

    fun exportCookies(): List<PassCookie> = synchronized(lock) { cookies.toList() }

    override suspend fun evaluate(script: String) = Unit

    override suspend fun navigate(url: String) = Unit

    override suspend fun header(url: String): String? = synchronized(lock) {
        cookies.asSequence()
            .filter { it.name.isNotBlank() && it.value.isNotBlank() }
            .joinToString("; ") { "${it.name.trim()}=${it.value.trim()}" }
            .takeIf { it.isNotEmpty() }
    }

    override suspend fun clear() {
        synchronized(lock) { cookies = emptyList() }
        onClearPersisted()
    }

    override fun close() = Unit
}
