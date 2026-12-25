/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.ytmusic.Ytm
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val WATCHER_TAG = "AuthLoginWatchers"

internal suspend fun prepareSpotifySessionBridge(
    session: SpotifyCdpSession,
    pendingCookies: List<PassCookie>,
    onCookiesApplied: () -> Unit,
    initialReadyTimeoutMs: Long,
    bridgeReadyTimeoutMs: Long,
) {
    if (pendingCookies.isNotEmpty()) {
        session.applyCookies(pendingCookies)
        onCookiesApplied()
        session.reload()
        withTimeoutOrNull(bridgeReadyTimeoutMs) { session.api.awaitReady() }
        return
    }
    session.api.onPageLoaded()
    val ready = withTimeoutOrNull(initialReadyTimeoutMs) {
        session.api.awaitReady()
        true
    }
    if (ready != true) {
        session.reload()
        withTimeoutOrNull(bridgeReadyTimeoutMs) { session.api.awaitReady() }
    }
}

internal fun launchSpotifyLoadWatcher(
    scope: CoroutineScope,
    session: SpotifyCdpSession,
    logger: DesktopLogger,
): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
    try {
        while (isActive) {
            session.awaitLoad()
            session.api.onPageStarting()
            session.api.onPageLoaded()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(WATCHER_TAG, "Spotify page load watcher stopped: ${e.message}")
    }
}

internal fun launchSpotifyLoginWatcher(
    scope: CoroutineScope,
    session: SpotifyCdpSession,
    browser: LaunchedBrowser,
    pollIntervalMs: Long,
    logger: DesktopLogger,
    onSignedIn: suspend () -> Unit,
    onBrowserClosed: suspend () -> Unit,
): Job = scope.launch {
    try {
        while (isActive) {
            delay(pollIntervalMs)
            if (!browser.isAlive) {
                onBrowserClosed()
                return@launch
            }
            if (!session.api.ready.value) continue
            if (checkSpotifySignedInSafely(session, logger)) {
                onSignedIn()
                return@launch
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(WATCHER_TAG, "Spotify login watcher stopped: ${e.message}", e)
    }
}

internal fun launchYtmLoginWatcher(
    scope: CoroutineScope,
    session: YtmCdpSession,
    browser: LaunchedBrowser,
    pollIntervalMs: Long,
    logger: DesktopLogger,
    isAlreadyConnected: () -> Boolean,
    onSignedIn: suspend () -> Unit,
    onBrowserClosed: suspend () -> Unit,
): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
    val loadTrigger = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            session.loads.collect { loadedUrl ->
                if (!isAlreadyConnected() && Ytm.signInDone(loadedUrl) && checkYtmSignedInSafely(session, logger)) {
                    onSignedIn()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(WATCHER_TAG, "YouTube Music load watcher stopped: ${e.message}")
        }
    }
    try {
        while (isActive) {
            delay(pollIntervalMs)
            if (!browser.isAlive) {
                onBrowserClosed()
                return@launch
            }
            if (isAlreadyConnected()) return@launch
            if (checkYtmSignedInSafely(session, logger)) {
                onSignedIn()
                return@launch
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(WATCHER_TAG, "YouTube Music login watcher stopped: ${e.message}", e)
    } finally {
        loadTrigger.cancel()
    }
}

internal suspend fun checkSpotifySignedInSafely(
    session: SpotifyCdpSession,
    logger: DesktopLogger,
): Boolean {
    return try {
        session.isSignedIn()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(WATCHER_TAG, "Spotify sign-in probe returned error: ${e.message}")
        false
    }
}

internal suspend fun checkYtmSignedInSafely(
    session: YtmCdpSession,
    logger: DesktopLogger,
): Boolean {
    return try {
        session.refreshSignIn()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(WATCHER_TAG, "YouTube Music sign-in probe returned error: ${e.message}")
        false
    }
}

internal suspend fun fetchSpotifyProfileWithFallback(
    session: SpotifyCdpSession,
    logger: DesktopLogger,
): DesktopAuthState.Connected {
    return try {
        session.fetchConnectedProfile()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(WATCHER_TAG, "Failed to fetch Spotify user profile: ${e.message}", e)
        DesktopAuthState.Connected(
            mode = DesktopAccountMode.SPOTIFY,
            accountName = "Spotify Account",
            accountHandle = "spotify",
            isPremium = false,
        )
    }
}
