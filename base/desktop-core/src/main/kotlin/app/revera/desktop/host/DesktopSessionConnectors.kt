/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.best
import app.myspoti.host.cdp.CdpAdBlock
import app.myspoti.host.cdp.CdpHost
import app.myspoti.host.cdp.CdpPageHost
import app.myspoti.pass.PassCookie
import app.myspoti.spotify.AccountPlan
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmAdBlock
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

internal interface SpotifyCdpSession {
    val api: SpotifyApi
    val cdpHost: CdpHost?

    suspend fun applyCookies(cookies: List<PassCookie>)

    suspend fun clearCookies() {}

    suspend fun exportCookies(): List<PassCookie>

    suspend fun navigate(url: String)

    suspend fun reload()

    suspend fun awaitLoad()

    suspend fun setLowPowerMode(enabled: Boolean) {}

    suspend fun trimIdleMemory() {}

    suspend fun isSignedIn(): Boolean

    suspend fun fetchConnectedProfile(): DesktopAuthState.Connected

    fun close()
}

internal interface YtmCdpSession {
    val account: YtmAccount
    val loads: Flow<String>

    suspend fun navigate(url: String)

    suspend fun open()

    suspend fun refreshSignIn(): Boolean

    suspend fun clearCookies() {}

    suspend fun signOut()

    fun close()
}

internal interface DesktopCdpConnector {
    suspend fun connectSpotify(
        cdpUrl: String,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
    ): SpotifyCdpSession

    suspend fun connectYouTubeMusic(
        cdpUrl: String,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
    ): YtmCdpSession
}

internal class DefaultDesktopCdpConnector(
    private val logger: DesktopLogger? = null,
    private val adBlockEnabledProvider: () -> Boolean = { true },
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
) : DesktopCdpConnector {
    override suspend fun connectSpotify(
        cdpUrl: String,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
    ): SpotifyCdpSession {
        val apiJob = SupervisorJob(parentScope.coroutineContext[Job])
        val apiScope = CoroutineScope(parentScope.coroutineContext + apiJob)
        AdBlock.setActive(adBlockEnabledProvider() && !AccountPlan.isPremium)
        val host = CdpHost.connect(
            cdpUrl = cdpUrl,
            http = httpClient,
            onAdBlocked = { url ->
                debugMonitor?.recordEvent(
                    kind = DesktopDebugEventKind.ADBLOCK,
                    status = DesktopDebugEventStatus.OK,
                    source = "SpotifyAdBlock",
                    summary = "Blocked ${DesktopDebugMonitorImpl.sanitizeUrl(url)}",
                    detail = "BlockedByClient",
                )
            },
        )
        val api = SpotifyApi(host, apiScope, httpClient)
        logger?.let { log ->
            api.bridge.logger = { message -> log.debug("SpotifyBridge", message) }
        }
        return RealSpotifyCdpSession(host, api, apiJob, adBlockEnabledProvider)
    }

    override suspend fun connectYouTubeMusic(
        cdpUrl: String,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
    ): YtmCdpSession {
        val apiJob = SupervisorJob(parentScope.coroutineContext[Job])
        val apiScope = CoroutineScope(parentScope.coroutineContext + apiJob)
        val adBlockOn = adBlockEnabledProvider()
        val host = CdpPageHost.connect(
            origin = Ytm.ORIGIN,
            startUrl = Ytm.HOME_URL,
            sessionUrls = Ytm.SESSION_URLS,
            cdpUrl = cdpUrl,
            http = httpClient,
            documentStartScript = if (adBlockOn) YtmAdBlock.SCRIPT else null,
            blockedUrlPatterns = if (adBlockOn) CdpAdBlock.YTM_AD_BLOCKED_URLS else emptyList(),
        )
        val account = YtmAccount(host, host, httpClient, apiScope)
        return RealYtmCdpSession(host, account, apiJob)
    }
}

private class RealSpotifyCdpSession(
    override val cdpHost: CdpHost,
    override val api: SpotifyApi,
    private val apiJob: CompletableJob,
    private val adBlockEnabledProvider: () -> Boolean,
) : SpotifyCdpSession {
    init {
        api.player.reloadHost = { cdpHost.reload() }
    }

    override suspend fun applyCookies(cookies: List<PassCookie>) {
        DesktopPassReceiver.applyCookies(cdpHost, cookies)
    }

    override suspend fun clearCookies() {
        cdpHost.clearBrowserCookies()
    }

    override suspend fun exportCookies(): List<PassCookie> =
        cdpHost.getCookies().map { (name, value) -> PassCookie(name = name, value = value) }

    override suspend fun navigate(url: String) {
        cdpHost.navigate(url)
    }

    override suspend fun reload() {
        cdpHost.reload()
    }

    override suspend fun awaitLoad() {
        cdpHost.awaitLoad()
    }

    override suspend fun setLowPowerMode(enabled: Boolean) {
        cdpHost.setLowPowerMode(enabled)
    }

    override suspend fun trimIdleMemory() {
        cdpHost.trimIdleMemory()
    }

    override suspend fun isSignedIn(): Boolean = api.isSignedIn()

    override suspend fun fetchConnectedProfile(): DesktopAuthState.Connected {
        val account = api.users.me()
        AccountPlan.set(account.premium)
        val shouldBlock = adBlockEnabledProvider() && !account.premium
        AdBlock.setActive(shouldBlock)
        runCatching { cdpHost.setAdBlockEnabled(shouldBlock) }
        val displayName = account.name.trim()
            .ifEmpty { account.username.trim() }
            .ifEmpty { DEFAULT_SPOTIFY_NAME }
        val handle = account.username.trim().ifEmpty { account.uri.ifBlank { DEFAULT_SPOTIFY_HANDLE } }
        val userUri = account.uri.trim().ifEmpty {
            account.username.trim().takeIf { it.isNotEmpty() }?.let { "spotify:user:$it" }
        }
        val avatarUrl = account.images.best(AVATAR_MIN_PX)?.url
        return DesktopAuthState.Connected(
            mode = DesktopAccountMode.SPOTIFY,
            accountName = displayName,
            accountHandle = handle,
            avatarUrl = avatarUrl,
            isPremium = account.premium,
            accountUri = userUri,
        )
    }

    override fun close() {
        cdpHost.close()
        apiJob.cancel()
    }

    companion object {
        private const val DEFAULT_SPOTIFY_NAME = "Spotify Account"
        private const val DEFAULT_SPOTIFY_HANDLE = "spotify"
        private const val AVATAR_MIN_PX = 128
    }
}

private class RealYtmCdpSession(
    private val pageHost: CdpPageHost,
    override val account: YtmAccount,
    private val apiJob: CompletableJob,
) : YtmCdpSession {
    override val loads: Flow<String>
        get() = pageHost.loads

    override suspend fun navigate(url: String) {
        pageHost.navigate(url)
    }

    override suspend fun open() {
        account.open()
    }

    override suspend fun refreshSignIn(): Boolean = account.refreshSignIn()

    override suspend fun clearCookies() {
        pageHost.clearBrowserCookies()
    }

    override suspend fun signOut() {
        account.signOut()
    }

    override fun close() {
        pageHost.close()
        apiJob.cancel()
    }
}

internal const val SPOTIFY_IDLE_TRIM_THRESHOLD_MS: Long = 60_000L
internal const val SPOTIFY_IDLE_TRIM_REPEAT_MS: Long = 180_000L
private const val IDLE_TRIM_TAG = "SpotifyIdleTrimmer"

/**
 * Periodically trims V8 heap and PerformanceResourceTiming buffers on background/headless Spotify
 * sessions once playback has remained paused or idle continuously for [idleThresholdMs], repeating
 * every [repeatIntervalMs] while paused and resetting immediately on playback resume.
 */
internal fun launchSpotifyIdleMemoryTrimmer(
    scope: CoroutineScope,
    session: SpotifyCdpSession,
    logger: DesktopLogger? = null,
    idleThresholdMs: Long = SPOTIFY_IDLE_TRIM_THRESHOLD_MS,
    repeatIntervalMs: Long = SPOTIFY_IDLE_TRIM_REPEAT_MS,
): Job = scope.launch {
    val firstDelayMs = idleThresholdMs.coerceAtLeast(1L)
    val nextDelayMs = repeatIntervalMs.coerceAtLeast(1L)
    session.api.player.state
        .map { state -> state?.isPaused != false }
        .distinctUntilChanged()
        .collectLatest { isIdle ->
            if (!isIdle) return@collectLatest
            delay(firstDelayMs)
            while (isActive) {
                try {
                    session.trimIdleMemory()
                    logger?.debug(IDLE_TRIM_TAG, "Trimmed idle Chromium memory after background pause")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger?.debug(IDLE_TRIM_TAG, "Idle Chromium memory trim skipped: ${e.message}")
                }
                delay(nextDelayMs)
            }
        }
}
