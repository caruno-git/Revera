/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.best
import app.myspoti.pass.PassCookie
import app.myspoti.spotify.AccountPlan
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.gql.ClientTokenStore
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

internal interface DesktopSpotifySession {
    val api: SpotifyApi

    suspend fun applyCookies(cookies: List<PassCookie>)

    suspend fun clearCookies()

    suspend fun exportCookies(): List<PassCookie>

    suspend fun isSignedIn(): Boolean

    suspend fun fetchConnectedProfile(): DesktopAuthState.Connected

    fun close()
}

internal interface DesktopYtmSession {
    val account: YtmAccount

    suspend fun applyCookies(cookies: List<PassCookie>)

    suspend fun exportCookies(): List<PassCookie>

    suspend fun refreshSignIn(): Boolean

    suspend fun clearCookies()

    suspend fun signOut()

    fun close()
}

internal interface DesktopDirectSessionConnector {
    suspend fun connectSpotify(
        cookies: List<PassCookie>,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
        tvAuth: DesktopSpotifyTvAuth? = null,
        initialTvToken: SpotifyTvTokenSet? = null,
        desktopAuth: DesktopSpotifyDesktopAuth? = null,
        initialDesktopToken: SpotifyDesktopTokenSet? = null,
    ): DesktopSpotifySession

    suspend fun connectYouTubeMusic(
        cookies: List<PassCookie>,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
        onClearPersisted: () -> Unit,
    ): DesktopYtmSession
}

internal class DefaultDesktopDirectSessionConnector(
    private val paths: DesktopPaths,
    private val logger: DesktopLogger,
) : DesktopDirectSessionConnector {

    private val tokenStore = DiskClientTokenStore(File(paths.cacheDir, "spotify-tokens"))

    override suspend fun connectSpotify(
        cookies: List<PassCookie>,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
        tvAuth: DesktopSpotifyTvAuth?,
        initialTvToken: SpotifyTvTokenSet?,
        desktopAuth: DesktopSpotifyDesktopAuth?,
        initialDesktopToken: SpotifyDesktopTokenSet?,
    ): DesktopSpotifySession {
        val apiJob = SupervisorJob(parentScope.coroutineContext[Job])
        val apiScope = CoroutineScope(parentScope.coroutineContext + apiJob)
        val tokenProvider = SpotifyDirectTokenProvider(
            httpClient = httpClient,
            cacheFile = File(paths.cacheDir, "spotify-totp-secrets.json"),
            logger = logger,
        )
        val host = DirectSpotifyBridgeHost(
            tokenProvider = tokenProvider,
            logger = logger,
            scope = apiScope,
            initialCookies = cookies,
            tvAuth = tvAuth,
            initialTvToken = initialTvToken,
            desktopAuth = desktopAuth,
            initialDesktopToken = initialDesktopToken,
        )
        val api = SpotifyApi(
            host = host,
            scope = apiScope,
            http = httpClient,
            userAgent = SpotifyDirectTokenProvider.USER_AGENT,
            tokenStore = tokenStore,
        )
        host.attachHttp(api.http)
        api.bridge.logger = { message -> logger.debug("SpotifyBridge", message) }
        api.onPageLoaded()
        withTimeoutOrNull(2_000) { api.bridge.ready.first { it } }
        return RealDirectSpotifySession(host, api, apiJob)
    }

    override suspend fun connectYouTubeMusic(
        cookies: List<PassCookie>,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
        onClearPersisted: () -> Unit,
    ): DesktopYtmSession {
        val apiJob = SupervisorJob(parentScope.coroutineContext[Job])
        val apiScope = CoroutineScope(parentScope.coroutineContext + apiJob)
        val host = DirectYtmHost(
            initialCookies = cookies,
            onClearPersisted = onClearPersisted,
        )
        val account = YtmAccount(host, host, httpClient, apiScope)
        return RealDirectYtmSession(host, account, apiJob)
    }
}

private class RealDirectSpotifySession(
    private val host: DirectSpotifyBridgeHost,
    override val api: SpotifyApi,
    private val apiJob: CompletableJob,
) : DesktopSpotifySession {
    override suspend fun applyCookies(cookies: List<PassCookie>) {
        host.setCookies(cookies)
        api.forgetAccount()
        api.onPageStarting()
        api.onPageLoaded()
        withTimeoutOrNull(2_000) { api.bridge.ready.first { it } }
    }

    override suspend fun clearCookies() {
        host.clearCookies()
        api.forgetAccount()
    }

    override suspend fun exportCookies(): List<PassCookie> = host.exportCookies()

    override suspend fun isSignedIn(): Boolean {
        if (!host.hasSessionCredentials()) return false
        return api.isSignedIn()
    }

    override suspend fun fetchConnectedProfile(): DesktopAuthState.Connected {
        val account = api.users.me()
        AccountPlan.set(account.premium)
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
        host.close()
        apiJob.cancel()
    }

    companion object {
        private const val DEFAULT_SPOTIFY_NAME = "Spotify Account"
        private const val DEFAULT_SPOTIFY_HANDLE = "spotify"
        private const val AVATAR_MIN_PX = 128
    }
}

private class RealDirectYtmSession(
    private val host: DirectYtmHost,
    override val account: YtmAccount,
    private val apiJob: CompletableJob,
) : DesktopYtmSession {
    override suspend fun applyCookies(cookies: List<PassCookie>) {
        host.setCookies(cookies)
        account.api.invalidateCookies()
    }

    override suspend fun exportCookies(): List<PassCookie> = host.exportCookies()

    override suspend fun refreshSignIn(): Boolean = account.refreshSignIn()

    override suspend fun clearCookies() {
        host.clear()
        account.api.invalidateCookies()
    }

    override suspend fun signOut() {
        account.signOut()
    }

    override fun close() {
        host.close()
        apiJob.cancel()
    }
}

private class DiskClientTokenStore(private val dir: File) : ClientTokenStore {
    override fun load(deviceId: String): String? {
        val target = File(dir, "${sanitizeKey(deviceId)}.json")
        return runCatching { AtomicFileStore.readTextOrNull(target) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    override fun save(deviceId: String, text: String) {
        val target = File(dir, "${sanitizeKey(deviceId)}.json")
        runCatching {
            if (text.isBlank()) target.delete()
            else AtomicFileStore.writeTextAtomically(target, text)
        }
    }

    private fun sanitizeKey(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "default" }
}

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
    .readTimeout(30, TimeUnit.SECONDS)
    .pingInterval(30, TimeUnit.SECONDS)
    .build()

internal suspend fun pruneSpotifySourceOverrides(
    settingsStore: DesktopSettingsStore,
    includeSpotifyTv: Boolean,
    resetAccountMode: Boolean = false,
) {
    settingsStore.update { current ->
        val cleaned = current.perTrackSourceOverrides.filterValues { id ->
            id != DesktopLibrespotService.PROVIDER_ID &&
                (!includeSpotifyTv || id != DesktopSlimChromiumAudioHost.PROVIDER_ID)
        }
        val nextMode = if (resetAccountMode) DesktopAccountMode.NONE else current.accountMode
        if (cleaned.size == current.perTrackSourceOverrides.size && nextMode == current.accountMode) {
            current
        } else {
            current.copy(accountMode = nextMode, perTrackSourceOverrides = cleaned)
        }
    }
}

private data class SlimChromiumObserverConfig(
    val slimAudioEnabled: Boolean,
    val listenSyncEnabled: Boolean,
    val adBlockEnabled: Boolean,
    val browserOverride: String?,
)

internal fun launchSlimChromiumLifecycleObserver(
    scope: CoroutineScope,
    settingsStore: DesktopSettingsStore,
    authStateFlow: StateFlow<DesktopAuthState>,
    cookieVault: DesktopSessionCookieVault,
    host: DesktopSlimChromiumAudioHost,
) {
    scope.launch {
        combine(
            settingsStore.settings.map {
                SlimChromiumObserverConfig(
                    slimAudioEnabled = it.slimChromiumSpotifyAudio,
                    listenSyncEnabled = it.listenSyncEnabled,
                    adBlockEnabled = it.adBlockEnabled,
                    browserOverride = it.browserExecutableOverride,
                )
            }.distinctUntilChanged(),
            authStateFlow,
        ) { cfg, authState ->
            Pair(cfg, authState)
        }.collectLatest { (cfg, authState) ->
            val connectedSpotify = authState as? DesktopAuthState.Connected
            val needsWorker = cfg.slimAudioEnabled || cfg.listenSyncEnabled
            if (needsWorker && connectedSpotify != null && connectedSpotify.mode == DesktopAccountMode.SPOTIFY) {
                val cookies = withContext(Dispatchers.IO) { cookieVault.loadSpotifyCookies() }
                host.start(
                    cookies = cookies,
                    browserOverride = cfg.browserOverride,
                    adBlockEnabled = cfg.adBlockEnabled,
                    isPremiumAccount = connectedSpotify.isPremium,
                )
            } else {
                host.stop(clearProfileCookies = false)
            }
        }
    }
}
