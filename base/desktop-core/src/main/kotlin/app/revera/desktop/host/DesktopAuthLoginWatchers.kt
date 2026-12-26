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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

private const val WATCHER_TAG = "AuthLoginWatchers"
internal const val DEFAULT_SPOTIFY_SIGN_IN_ATTEMPTS = 8
internal const val DEFAULT_SPOTIFY_SIGN_IN_DELAY_MS = 1_200L

internal suspend fun prepareSpotifySessionBridge(
    session: SpotifyCdpSession,
    pendingCookies: List<PassCookie>,
    onCookiesApplied: () -> Unit,
    initialReadyTimeoutMs: Long,
    bridgeReadyTimeoutMs: Long,
    logger: DesktopLogger? = null,
) {
    if (pendingCookies.isNotEmpty()) {
        val applied = try {
            session.applyCookies(pendingCookies)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.warn(WATCHER_TAG, "Failed to restore saved Spotify cookies (continuing): ${e.message}", e)
            false
        }
        if (applied) {
            onCookiesApplied()
            session.reload()
            withTimeoutOrNull(bridgeReadyTimeoutMs) { session.api.awaitReady() }
            return
        }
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

internal suspend fun awaitSpotifySignedIn(
    session: SpotifyCdpSession,
    logger: DesktopLogger,
    attempts: Int = DEFAULT_SPOTIFY_SIGN_IN_ATTEMPTS,
    delayMs: Long = DEFAULT_SPOTIFY_SIGN_IN_DELAY_MS,
): Boolean {
    val totalAttempts = attempts.coerceAtLeast(1)
    val waitMs = delayMs.coerceAtLeast(0L)
    repeat(totalAttempts) { attempt ->
        if (checkSpotifySignedInSafely(session, logger)) {
            return true
        }
        if (attempt + 1 < totalAttempts && waitMs > 0L) {
            delay(waitMs)
        }
    }
    return false
}

internal suspend fun exportSpotifyCookiesSafely(
    session: SpotifyCdpSession,
    logger: DesktopLogger,
): List<PassCookie> {
    return try {
        session.exportCookies().filter { it.name.isNotBlank() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(WATCHER_TAG, "Failed to export Spotify cookies from CDP: ${e.message}")
        emptyList()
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

internal suspend fun activatePassCookiesOnSession(
    session: SpotifyCdpSession,
    cookies: List<PassCookie>,
    appliedDirectly: Boolean,
    onCookiesApplied: () -> Unit,
    bridgeReadyTimeoutMs: Long,
    signInAttempts: Int,
    signInDelayMs: Long,
    logger: DesktopLogger,
): Boolean {
    return try {
        if (!appliedDirectly) {
            session.applyCookies(cookies)
            onCookiesApplied()
        }
        session.reload()
        withTimeoutOrNull(bridgeReadyTimeoutMs) { session.api.awaitReady() }
        awaitSpotifySignedIn(session, logger, signInAttempts, signInDelayMs)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.error(WATCHER_TAG, "Failed to activate Pass cookies on active Spotify session: ${e.message}", e)
        false
    }
}

internal suspend fun clearSpotifyCookiesSafely(session: SpotifyCdpSession, logger: DesktopLogger) {
    try {
        session.clearCookies()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(WATCHER_TAG, "Spotify clearCookies skipped: ${e.message}")
    }
}

internal suspend fun clearYtmCookiesSafely(session: YtmCdpSession, logger: DesktopLogger) {
    try {
        session.clearCookies()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(WATCHER_TAG, "YouTube Music clearCookies skipped: ${e.message}")
    }
}

internal suspend fun signOutActiveProvidersSafely(
    ytm: YtmCdpSession?,
    spotify: SpotifyCdpSession?,
    logger: DesktopLogger,
) {
    ytm?.let { activeYtm ->
        clearYtmCookiesSafely(activeYtm, logger)
        try {
            activeYtm.signOut()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(WATCHER_TAG, "YouTube Music sign-out warning: ${e.message}", e)
        }
    }
    spotify?.let { activeSpotify ->
        clearSpotifyCookiesSafely(activeSpotify, logger)
        try {
            activeSpotify.api.forgetAccount()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(WATCHER_TAG, "Spotify forgetAccount warning: ${e.message}", e)
        }
    }
}

private val CHROMIUM_SESSION_ARTIFACTS = listOf(
    "Default/Network/Cookies",
    "Default/Network/Cookies-journal",
    "Default/Cookies",
    "Default/Cookies-journal",
    "Default/Local Storage",
    "Default/Session Storage",
    "Default/IndexedDB",
    "Default/Web Data",
    "Default/Web Data-journal",
    "Local State",
)

internal suspend fun deleteBrowserProfiles(rootDir: File, vararg subdirs: String) {
    withContext(Dispatchers.IO) {
        for (subdir in subdirs) {
            val dir = File(rootDir, subdir)
            if (!dir.exists()) continue
            var attempt = 0
            while (dir.exists() && attempt < 8) {
                if (dir.deleteRecursively()) break
                // Explicitly remove Chromium cookie/storage files when another cache file is transiently locked on Windows.
                for (rel in CHROMIUM_SESSION_ARTIFACTS) {
                    val artifact = File(dir, rel)
                    if (artifact.exists()) artifact.deleteRecursively()
                }
                attempt += 1
                if (dir.exists() && attempt < 8) delay(150L)
            }
        }
    }
}

internal const val SPOTIFY_HOME_URL = "https://open.spotify.com/"
internal const val SPOTIFY_BACKGROUND_URL = "https://open.spotify.com/preferences"
internal const val SPOTIFY_LOGIN_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
internal const val SPOTIFY_PROFILE_DIR = "spotify"
internal const val YTM_PROFILE_DIR = "ytmusic"
internal const val DEFAULT_LOGIN_POLL_MS = 1_500L
internal const val DEFAULT_INITIAL_READY_TIMEOUT_MS = 5_000L
internal const val DEFAULT_BRIDGE_READY_TIMEOUT_MS = 20_000L

internal fun noAccountConnectedState(): DesktopAuthState.Connected = DesktopAuthState.Connected(
    mode = DesktopAccountMode.NONE,
    accountName = "Local & Extensions",
    accountHandle = "offline",
    isPremium = false,
)

internal fun ytmConnectedState(): DesktopAuthState.Connected = DesktopAuthState.Connected(
    mode = DesktopAccountMode.YTMUSIC,
    accountName = "YouTube Music",
    accountHandle = "music.youtube.com",
    avatarUrl = null,
    isPremium = false,
)

internal fun noBrowserAuthError(mode: DesktopAccountMode): DesktopAuthState.Error = DesktopAuthState.Error(
    mode = mode,
    message = "No supported Chromium browser found (Chrome, Chromium, Edge, or Brave). " +
        "Install a supported browser or configure a custom browser path in Settings.",
    recoverable = true,
)

internal fun providerConnectError(
    mode: DesktopAccountMode,
    providerLabel: String,
    error: Exception,
): DesktopAuthState.Error = DesktopAuthState.Error(
    mode = mode,
    message = error.message?.takeIf { it.isNotBlank() } ?: "Failed to connect $providerLabel browser session",
    recoverable = true,
)

internal fun headlessHandoffError(detail: String): DesktopAuthState.Error = DesktopAuthState.Error(
    mode = DesktopAccountMode.SPOTIFY,
    message = detail,
    recoverable = true,
)

internal suspend fun persistExportedSpotifyCookies(
    session: SpotifyCdpSession,
    cookieVault: DesktopSessionCookieVault,
    logger: DesktopLogger,
) {
    val exported = exportSpotifyCookiesSafely(session, logger)
    if (exported.isNotEmpty()) {
        withContext(Dispatchers.IO) { cookieVault.saveSpotifyCookies(exported) }
        logger.debug(WATCHER_TAG, "Saved ${exported.size} Spotify session cookie(s) to vault")
    }
}

internal suspend fun applySpotifyLowPowerSafely(
    session: SpotifyCdpSession,
    enabled: Boolean,
    logger: DesktopLogger,
) {
    try {
        session.setLowPowerMode(enabled)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(WATCHER_TAG, "Low-power toggle ($enabled) ignored: ${e.message}")
    }
}

internal suspend fun hideInteractiveBrowserOrNeedHandoff(
    session: SpotifyCdpSession,
    browser: LaunchedBrowser?,
    logger: DesktopLogger,
): Boolean {
    if (browser == null || browser.headless) {
        applySpotifyLowPowerSafely(session, enabled = true, logger = logger)
        return false
    }
    if (browser.hideWindow()) {
        applySpotifyLowPowerSafely(session, enabled = true, logger = logger)
        return false
    }
    return true
}

internal fun resolvePassStatusTransition(
    current: DesktopAuthState,
    previous: DesktopAuthState?,
    passStatus: PassReceiveStatus,
): Pair<DesktopAuthState, Boolean>? {
    if (current !is DesktopAuthState.AwaitingPassQr) return null
    return when (passStatus) {
        is PassReceiveStatus.Failed ->
            DesktopAuthState.Error(DesktopAccountMode.SPOTIFY, passStatus.message, recoverable = true) to false
        is PassReceiveStatus.Completed -> if (passStatus.cookieCount == 0) {
            (previous ?: DesktopAuthState.SignedOut) to true
        } else {
            null
        }
        PassReceiveStatus.Idle, is PassReceiveStatus.Listening, PassReceiveStatus.Cancelled -> null
    }
}

internal fun buildDefaultAuthHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .pingInterval(30, TimeUnit.SECONDS)
    .build()
