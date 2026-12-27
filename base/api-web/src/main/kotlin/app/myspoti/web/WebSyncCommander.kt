/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.web

import app.myspoti.api.sync.ListenSyncRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serialized command executor for [WebListenSync]: holds commands behind a [Mutex], guards against
 * stale commands across stop/restart ([generation]), tracks command echo windows, and marks when
 * a command is actively mutating the page ([commanding]).
 */
internal class WebSyncCommander(
    private val page: SyncPagePlayer,
    private val scope: CoroutineScope,
    clock: () -> Long,
    private val log: (String) -> Unit,
) {
    private val echo = ListenSyncRules.Echo(clock)
    private val lock = Mutex()
    private var generation = 0
    private var ending: Job? = null

    /** A command runs now: the page reloading under a play is not "the page is back". */
    @Volatile
    var commanding = false
        private set

    fun isUsable(): Boolean = page.ready.value && !page.adPlaying.value

    fun isQuiet(): Boolean = echo.quiet()

    fun echoRemainingMs(): Long = echo.remainingMs()

    fun markEcho(windowMs: Long) {
        echo.sent(windowMs)
    }

    /** Sends [block] after earlier commands; its answers are its echo for [echoMs]. Held while the page is unusable. */
    fun send(echoMs: Long, block: suspend (live: () -> Boolean) -> Unit) {
        echo.sent(echoMs)
        val gen = generation
        val live = { gen == generation }
        scope.launch {
            lock.withLock {
                if (!live()) return@withLock
                if (!isUsable()) {
                    log("held: the page is in an ad, loading or signed out")
                    return@withLock
                }
                commanding = true
                try {
                    block(live)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("command failed: ${e.message}")
                } finally {
                    commanding = false
                }
                if (live()) echo.sent(echoMs)
            }
        }
    }

    suspend fun reloadPage() {
        lock.withLock {
            try {
                page.reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("reload failed: ${e.message}")
            }
        }
    }

    /** Invalidates in-flight commands and releases the page so it does not keep playing unheard. */
    fun stopAndRelease() {
        generation++
        echo.clear()
        ending = scope.launch {
            lock.withLock {
                try {
                    page.release()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("ending: pause failed: ${e.message}")
                }
            }
        }
    }

    suspend fun awaitEnded() {
        ending?.join()
    }
}
