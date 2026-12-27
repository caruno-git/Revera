/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.pass.PassInvite
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopSlimChromiumStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-HTTP authentication and session manager for Spotify and YouTube Music.
 *
 * Connects directly over OkHttp using vaulted session cookies (`sp_dc` / `SAPISID`) — zero
 * Chromium, Chrome, Edge, or CDP subprocesses are ever required or spawned.
 */
class DesktopAuthSessionManager internal constructor(
    private val paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val logger: DesktopLogger,
    scope: CoroutineScope,
    private val httpClient: OkHttpClient,
    private val onPassExtension: suspend (String, ByteArray) -> Unit,
    private val sessionConnector: DesktopDirectSessionConnector,
    private val passHostAddressProvider: () -> String?,
    private val openBrowserUrl: (String) -> Boolean = { url -> DesktopBrowserSessionHelper.openSystemBrowser(url, logger) },
    private val cookieVault: DesktopSessionCookieVault = DesktopSessionCookieVault(paths, logger),
    private val librespotService: DesktopLibrespotService? = null,
    private val slimChromiumHost: DesktopSlimChromiumAudioHost? = null,
) : DesktopAuthSession {

    constructor(
        paths: DesktopPaths,
        settingsStore: DesktopSettingsStore,
        logger: DesktopLogger,
        scope: CoroutineScope,
        httpClient: OkHttpClient = createDefaultHttpClient(),
        onPassExtension: suspend (String, ByteArray) -> Unit = { _, _ -> },
        librespotService: DesktopLibrespotService? = null,
    ) : this(
        paths = paths,
        settingsStore = settingsStore,
        logger = logger,
        scope = scope,
        httpClient = httpClient,
        onPassExtension = onPassExtension,
        sessionConnector = DefaultDesktopDirectSessionConnector(paths, logger),
        passHostAddressProvider = { PassInvite.localAddress() },
        librespotService = librespotService,
        slimChromiumHost = null,
    )

    private val sessionJob = SupervisorJob(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + sessionJob)
    private val sessionLock = Mutex()
    private val closed = AtomicBoolean(false)

    private val _state = MutableStateFlow<DesktopAuthState>(DesktopAuthState.SignedOut)
    override val state: StateFlow<DesktopAuthState> = _state.asStateFlow()

    private val _accountMode = MutableStateFlow(settingsStore.current().accountMode)
    override val accountMode: StateFlow<DesktopAccountMode> = _accountMode.asStateFlow()

    private val _spotifyApi = MutableStateFlow<SpotifyApi?>(null)
    override val spotifyApi: StateFlow<SpotifyApi?> = _spotifyApi.asStateFlow()

    private val _ytmAccount = MutableStateFlow<YtmAccount?>(null)
    override val ytmAccount: StateFlow<YtmAccount?> = _ytmAccount.asStateFlow()

    private val _detectedBrowsers = MutableStateFlow<List<DesktopBrowserInfo>>(emptyList())
    override val detectedBrowsers: StateFlow<List<DesktopBrowserInfo>> = _detectedBrowsers.asStateFlow()

    override val librespotStatus: StateFlow<DesktopLibrespotStatus> =
        librespotService?.status ?: MutableStateFlow(DesktopLibrespotStatus())

    override val slimChromiumStatus: StateFlow<DesktopSlimChromiumStatus> =
        slimChromiumHost?.status ?: MutableStateFlow(DesktopSlimChromiumStatus())

    val listenSyncBridge = DesktopListenSyncBridge(sessionScope, logger)
    override val listenSyncStatus: StateFlow<DesktopListenSyncSnapshot> = listenSyncBridge.status

    @Volatile private var activeSpotify: DesktopSpotifySession? = null
    @Volatile private var activeYtm: DesktopYtmSession? = null
    private var activeSignInJob: Deferred<DesktopAuthState>? = null
    private var stateBeforePassQr: DesktopAuthState? = null

    internal val passReceiver = DesktopPassReceiver(
        logger = logger,
        onCookiesReceived = { cookies -> handleReceivedCookies(DesktopAccountMode.SPOTIFY, cookies) },
        onExtensionZip = { id, zipBytes -> onPassExtension(id, zipBytes) },
        hostAddressProvider = passHostAddressProvider,
    )
    private val spotifyTvAuth = DesktopSpotifyTvAuth(httpClient, paths, logger)
    private val browserLoginServer = DesktopBrowserLoginServer(logger) { mode, cookies ->
        handleReceivedCookies(mode, cookies)
    }

    init {
        listenSyncBridge.setEnabled(settingsStore.current().listenSyncEnabled)
        sessionScope.launch {
            settingsStore.settings.collect { current -> listenSyncBridge.setEnabled(current.listenSyncEnabled) }
        }
        sessionScope.launch {
            passReceiver.status.collect { passStatus -> handlePassStatusChange(passStatus) }
        }
        if (slimChromiumHost != null) {
            launchSlimChromiumLifecycleObserver(sessionScope, settingsStore, _state, cookieVault, slimChromiumHost)
        }
    }

    override suspend fun discoverBrowsers(): List<DesktopBrowserInfo> = withContext(Dispatchers.IO) {
        DesktopSlimBrowserDiscovery.discoverAll().also { _detectedBrowsers.value = it }
    }

    override suspend fun applySpotifyPlaybackRate(speed: Float, preservesPitch: Boolean) {
        slimChromiumHost?.setPlaybackRate(speed, preservesPitch)
    }

    override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean): DesktopAuthState {
        val fresh = interactive && freshLogin
        val savedCookies = if (fresh) {
            withContext(Dispatchers.IO) {
                cookieVault.clearSpotifyCookies()
                spotifyTvAuth.clearRefreshToken()
            }
            librespotService?.disconnect(clearSaved = true)
            slimChromiumHost?.stop(clearProfileCookies = true)
            emptyList()
        } else {
            withContext(Dispatchers.IO) { cookieVault.loadSpotifyCookies() }
        }
        val savedTvRefresh = if (fresh) null else withContext(Dispatchers.IO) { spotifyTvAuth.loadRefreshToken() }

        if (savedCookies.none { it.name == "sp_dc" && it.value.isNotBlank() } && savedTvRefresh.isNullOrBlank()) {
            return awaitBrowserCookieLogin(
                mode = DesktopAccountMode.SPOTIFY,
                interactive = interactive,
                clearActive = fresh,
                fallbackUrl = DesktopBrowserSessionHelper.SPOTIFY_WEB_URL,
            )
        }

        return runDirectConnect(DesktopAccountMode.SPOTIFY, "Spotify") {
            val session = sessionConnector.connectSpotify(
                cookies = savedCookies,
                httpClient = httpClient,
                parentScope = sessionScope,
                tvAuth = spotifyTvAuth,
            )
            activeSpotify = session
            val signedIn = try {
                session.isSignedIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Spotify direct sign-in probe failed: ${e.message}")
                false
            }
            if (signedIn) {
                completeSpotifyConnectedLocked(session)
            } else {
                teardownActiveSessionLocked("Spotify session expired or invalid")
                if (interactive) {
                    val helperUrl = withContext(Dispatchers.IO) { browserLoginServer.start(DesktopAccountMode.SPOTIFY) }
                    openBrowserUrl(helperUrl)
                    DesktopAuthState.AwaitingLogin(DesktopAccountMode.SPOTIFY, DIRECT_HTTP_LABEL, helperUrl).also { _state.value = it }
                } else {
                    DesktopAuthState.AwaitingLogin(
                        DesktopAccountMode.SPOTIFY,
                        DIRECT_HTTP_LABEL,
                        DesktopBrowserSessionHelper.SPOTIFY_WEB_URL,
                    ).also { _state.value = it }
                }
            }
        }
    }

    override suspend fun signInSpotifyTv(freshLogin: Boolean, enableTvPlayback: Boolean): DesktopAuthState {
        passReceiver.cancel()
        browserLoginServer.stop()
        cancelSignIn()
        val job = sessionScope.async {
            sessionLock.withLock {
                if (freshLogin) clearSpotifyCredentialsLocked()
                teardownActiveSessionLocked("starting Spotify TV pairing sign-in")
                settingsStore.update { it.copy(slimChromiumSpotifyAudio = enableTvPlayback) }
                executeSpotifyTvSignInLocked(enableTvPlayback)
            }
        }
        activeSignInJob = job
        return job.await()
    }

    override suspend fun cancelSpotifyTvSignIn() {
        cancelSignIn()
        if (_state.value is DesktopAuthState.AwaitingSpotifyTvPair) _state.value = DesktopAuthState.SignedOut
    }

    private suspend fun clearSpotifyCredentialsLocked() {
        withContext(Dispatchers.IO) {
            cookieVault.clearSpotifyCookies()
            spotifyTvAuth.clearRefreshToken()
        }
        librespotService?.disconnect(clearSaved = true)
        slimChromiumHost?.stop(clearProfileCookies = true)
        pruneSpotifySourceOverrides(settingsStore, includeSpotifyTv = true)
    }

    private suspend fun executeSpotifyTvSignInLocked(enableTvPlayback: Boolean): DesktopAuthState = try {
        val prompt = spotifyTvAuth.requestDeviceAuthorization()
        openBrowserUrl(prompt.verificationUrlComplete)
        _state.value = DesktopAuthState.AwaitingSpotifyTvPair(prompt.userCode, prompt.verificationUrlComplete, enableTvPlayback)
        val tokens = spotifyTvAuth.pollDeviceAuthorization(prompt)
        _state.value = DesktopAuthState.LaunchingBrowser(DesktopAccountMode.SPOTIFY, "Spotify TV", "Connecting Spotify account…")
        val session = sessionConnector.connectSpotify(emptyList(), httpClient, sessionScope, spotifyTvAuth, tokens)
        activeSpotify = session
        val connected = completeSpotifyConnectedLocked(session)
        if (!enableTvPlayback && connected.isPremium && librespotService != null) {
            sessionScope.launch { runCatching { librespotService.connectWithAccessToken(tokens.accessToken) } }
        }
        connected
    } catch (e: CancellationException) {
        if (_state.value is DesktopAuthState.AwaitingSpotifyTvPair) _state.value = DesktopAuthState.SignedOut
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "Spotify TV sign-in failed: ${e.message}", e)
        DesktopAuthState.Error(DesktopAccountMode.SPOTIFY, e.message?.ifBlank { null } ?: "Spotify TV sign-in failed", true)
            .also { _state.value = it }
    }

    override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean): DesktopAuthState {
        val fresh = interactive && freshLogin
        val savedCookies = if (fresh) {
            withContext(Dispatchers.IO) { cookieVault.clearYtmCookies() }
            emptyList()
        } else {
            withContext(Dispatchers.IO) { cookieVault.loadYtmCookies() }
        }

        val hasAuthCookie = savedCookies.any {
            (it.name == "SAPISID" || it.name == "__Secure-3PAPISID") && it.value.isNotBlank()
        }
        if (!hasAuthCookie) {
            return awaitBrowserCookieLogin(
                mode = DesktopAccountMode.YTMUSIC,
                interactive = interactive,
                clearActive = fresh,
                fallbackUrl = DesktopBrowserSessionHelper.YTM_WEB_URL,
            )
        }

        return runDirectConnect(DesktopAccountMode.YTMUSIC, "YouTube Music") {
            val session = sessionConnector.connectYouTubeMusic(
                cookies = savedCookies,
                httpClient = httpClient,
                parentScope = sessionScope,
                onClearPersisted = { cookieVault.clearYtmCookies() },
            )
            activeYtm = session
            val signedIn = try {
                session.refreshSignIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "YouTube Music sign-in probe failed: ${e.message}")
                false
            }
            if (signedIn) {
                completeYtmConnectedLocked(session)
            } else {
                teardownActiveSessionLocked("YouTube Music session expired or invalid")
                if (interactive) {
                    val helperUrl = withContext(Dispatchers.IO) { browserLoginServer.start(DesktopAccountMode.YTMUSIC) }
                    openBrowserUrl(helperUrl)
                    DesktopAuthState.AwaitingLogin(DesktopAccountMode.YTMUSIC, DIRECT_HTTP_LABEL, helperUrl).also { _state.value = it }
                } else {
                    DesktopAuthState.AwaitingLogin(
                        DesktopAccountMode.YTMUSIC,
                        DIRECT_HTTP_LABEL,
                        DesktopBrowserSessionHelper.YTM_WEB_URL,
                    ).also { _state.value = it }
                }
            }
        }
    }

    override suspend fun useNoAccountMode(): DesktopAuthState {
        passReceiver.cancel()
        browserLoginServer.stop()
        cancelSignIn()
        return sessionLock.withLock {
            teardownActiveSessionLocked("switching to no-account mode")
            settingsStore.update { it.copy(accountMode = DesktopAccountMode.NONE) }
            _accountMode.value = DesktopAccountMode.NONE
            noAccountConnectedState().also { _state.value = it }
        }
    }

    override suspend fun startPassQrReceive(deviceName: String): String {
        val listening = withContext(Dispatchers.IO) { passReceiver.start(deviceName) }
        val current = _state.value
        if (current !is DesktopAuthState.AwaitingPassQr) stateBeforePassQr = current
        _state.value = DesktopAuthState.AwaitingPassQr(listening.inviteUri, listening.deviceName, listening.hostAddress)
        return listening.inviteUri
    }

    override suspend fun cancelPassQrReceive() {
        passReceiver.cancel()
        if (_state.value is DesktopAuthState.AwaitingPassQr) _state.value = stateBeforePassQr ?: DesktopAuthState.SignedOut
        stateBeforePassQr = null
    }

    override fun openSystemBrowserSpotifyLogin(): Boolean =
        openBrowserUrl(DesktopBrowserSessionHelper.SPOTIFY_WEB_URL)

    override fun openSystemBrowserYtmLogin(): Boolean =
        openBrowserUrl(DesktopBrowserSessionHelper.YTM_WEB_URL)

    override suspend fun startBrowserSessionHelper(): String =
        startBrowserSessionHelper(DesktopAccountMode.SPOTIFY)

    override suspend fun startBrowserSessionHelper(mode: DesktopAccountMode): String = withContext(Dispatchers.IO) {
        browserLoginServer.start(mode).also { openBrowserUrl(it) }
    }

    override suspend fun stopBrowserSessionHelper() {
        browserLoginServer.stop()
    }

    override suspend fun importSpotifySessionCookies(rawInput: String): DesktopAuthState {
        val cookies = DesktopBrowserSessionHelper.parseSpotifyCookieInput(rawInput)
        if (cookies.isEmpty()) {
            return DesktopAuthState.Error(
                DesktopAccountMode.SPOTIFY,
                "No valid Spotify sp_dc cookie found.",
                recoverable = true,
            ).also { _state.value = it }
        }
        browserLoginServer.stop()
        cancelSignIn()
        withContext(Dispatchers.IO) { cookieVault.mergeAndSaveSpotifyCookies(cookies) }
        return signInSpotify(interactive = false)
    }

    override suspend fun importYouTubeMusicSessionCookies(rawInput: String): DesktopAuthState {
        val cookies = DesktopBrowserSessionHelper.parseYtmCookieInput(rawInput)
        if (cookies.isEmpty()) {
            return DesktopAuthState.Error(
                DesktopAccountMode.YTMUSIC,
                "No valid YouTube Music SAPISID / __Secure-3PAPISID cookies found.",
                recoverable = true,
            ).also { _state.value = it }
        }
        browserLoginServer.stop()
        cancelSignIn()
        withContext(Dispatchers.IO) { cookieVault.mergeAndSaveYtmCookies(cookies) }
        return signInYouTubeMusic(interactive = false)
    }

    override suspend fun authorizeLibrespot(): DesktopLibrespotStatus {
        val service = librespotService ?: return librespotStatus.value
        return service.authorizeInteractive(openBrowserUrl)
    }

    override suspend fun cancelLibrespotAuth() {
        librespotService?.cancelAuth()
    }

    override suspend fun disconnectLibrespot(clearSaved: Boolean) {
        librespotService?.disconnect(clearSaved = clearSaved)
    }

    override suspend fun startSpotifyTvPairing(): DesktopSlimChromiumStatus {
        val host = slimChromiumHost ?: return slimChromiumStatus.value
        return host.startPairing(openBrowserUrl)
    }

    override suspend fun cancelSpotifyTvPairing() {
        slimChromiumHost?.cancelPairing()
    }

    override suspend fun reconnect(): DesktopAuthState = when (settingsStore.current().accountMode) {
        DesktopAccountMode.SPOTIFY -> signInSpotify(interactive = false)
        DesktopAccountMode.YTMUSIC -> signInYouTubeMusic(interactive = false)
        DesktopAccountMode.NONE -> useNoAccountMode()
    }

    override suspend fun signOut() {
        passReceiver.cancel()
        browserLoginServer.stop()
        cancelSignIn()
        sessionLock.withLock {
            withContext(Dispatchers.IO) {
                cookieVault.clearSpotifyCookies()
                cookieVault.clearYtmCookies()
                spotifyTvAuth.clearRefreshToken()
            }
            activeYtm?.let { ytm -> runCatching { ytm.signOut() } }
            activeSpotify?.let { sp -> runCatching { sp.clearCookies() } }
            librespotService?.disconnect(clearSaved = true)
            slimChromiumHost?.stop(clearProfileCookies = true)
            teardownActiveSessionLocked("signed out")
            pruneSpotifySourceOverrides(settingsStore, includeSpotifyTv = true, resetAccountMode = true)
            _accountMode.value = DesktopAccountMode.NONE
            _state.value = DesktopAuthState.SignedOut
            stateBeforePassQr = null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        passReceiver.close()
        browserLoginServer.close()
        cancelSignIn()
        listenSyncBridge.close()
        runCatching { slimChromiumHost?.close() }
        activeSpotify?.close()
        activeSpotify = null
        activeYtm?.close()
        activeYtm = null
        sessionJob.cancel()
    }

    private suspend fun awaitBrowserCookieLogin(
        mode: DesktopAccountMode,
        interactive: Boolean,
        clearActive: Boolean,
        fallbackUrl: String,
    ): DesktopAuthState {
        passReceiver.cancel()
        cancelSignIn()
        return sessionLock.withLock {
            if (clearActive) teardownActiveSessionLocked("starting fresh $mode sign-in")
            val loginUrl = if (interactive) {
                withContext(Dispatchers.IO) { browserLoginServer.start(mode) }.also { openBrowserUrl(it) }
            } else {
                fallbackUrl
            }
            DesktopAuthState.AwaitingLogin(mode, DIRECT_HTTP_LABEL, loginUrl).also { _state.value = it }
        }
    }

    private suspend fun runDirectConnect(
        mode: DesktopAccountMode,
        providerLabel: String,
        connect: suspend () -> DesktopAuthState,
    ): DesktopAuthState {
        passReceiver.cancel()
        cancelSignIn()
        val signIn = sessionScope.async {
            sessionLock.withLock {
                teardownActiveSessionLocked("connecting $providerLabel over HTTPS")
                withContext(Dispatchers.IO) { paths.ensureDirectories() }
                _state.value = DesktopAuthState.LaunchingBrowser(
                    mode = mode,
                    browserName = DIRECT_HTTP_LABEL,
                    message = "Connecting to $providerLabel directly over HTTPS...",
                )
                try {
                    connect()
                } catch (e: CancellationException) {
                    teardownActiveSessionLocked("$providerLabel connect cancelled")
                    throw e
                } catch (e: Exception) {
                    logger.error(TAG, "$providerLabel direct connect failed: ${e.message}", e)
                    teardownActiveSessionLocked("$providerLabel connect failed")
                    DesktopAuthState.Error(
                        mode = mode,
                        message = e.message?.takeIf { it.isNotBlank() } ?: "Failed to connect $providerLabel session",
                        recoverable = true,
                    ).also { _state.value = it }
                }
            }
        }
        activeSignInJob = signIn
        return signIn.await()
    }

    private suspend fun completeSpotifyConnectedLocked(session: DesktopSpotifySession): DesktopAuthState.Connected {
        val connected = try {
            session.fetchConnectedProfile()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Failed to fetch Spotify profile: ${e.message}", e)
            DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Spotify Account",
                accountHandle = "spotify",
                isPremium = false,
            )
        }
        listenSyncBridge.bindSpotify(session.api)
        if (connected.isPremium && librespotService != null) {
            sessionScope.launch { runCatching { librespotService.tryConnectCached() } }
        } else if (!connected.isPremium) {
            pruneSpotifySourceOverrides(settingsStore, includeSpotifyTv = false)
        }
        logger.info(TAG, "Connected Spotify account '${connected.accountName}' directly over HTTPS (premium=${connected.isPremium})")
        return publishConnectedState(DesktopAccountMode.SPOTIFY, connected, spotify = session.api, ytm = null)
    }

    private suspend fun completeYtmConnectedLocked(session: DesktopYtmSession): DesktopAuthState.Connected {
        listenSyncBridge.bindYouTubeMusic(session.account)
        logger.info(TAG, "Connected YouTube Music account directly over HTTPS")
        return publishConnectedState(DesktopAccountMode.YTMUSIC, ytmConnectedState(), spotify = null, ytm = session.account)
    }

    private suspend fun publishConnectedState(
        mode: DesktopAccountMode,
        connected: DesktopAuthState.Connected,
        spotify: SpotifyApi?,
        ytm: YtmAccount?,
    ): DesktopAuthState.Connected {
        settingsStore.update { it.copy(accountMode = mode) }
        _spotifyApi.value = spotify
        _ytmAccount.value = ytm
        _accountMode.value = mode
        stateBeforePassQr = null
        _state.value = connected
        return connected
    }

    private fun handlePassStatusChange(passStatus: PassReceiveStatus) {
        val transition = resolvePassStatusTransition(_state.value, stateBeforePassQr, passStatus) ?: return
        _state.value = transition.first
        if (transition.second) stateBeforePassQr = null
    }

    private fun handleReceivedCookies(mode: DesktopAccountMode, cookies: List<PassCookie>) {
        if (cookies.isEmpty()) return
        sessionScope.launch {
            if (mode == DesktopAccountMode.YTMUSIC) {
                withContext(Dispatchers.IO) { cookieVault.mergeAndSaveYtmCookies(cookies) }
                signInYouTubeMusic(interactive = false)
            } else {
                withContext(Dispatchers.IO) { cookieVault.mergeAndSaveSpotifyCookies(cookies) }
                signInSpotify(interactive = false)
            }
        }
    }

    private fun teardownActiveSessionLocked(reason: String) {
        listenSyncBridge.unbind(reason)
        _spotifyApi.value = null
        _ytmAccount.value = null
        activeSpotify?.close()
        activeSpotify = null
        activeYtm?.close()
        activeYtm = null
    }

    private fun cancelSignIn() {
        activeSignInJob?.cancel()
        activeSignInJob = null
    }

    companion object {
        private const val TAG = "AuthSessionManager"
        internal const val DIRECT_HTTP_LABEL = "Direct HTTPS"
        fun createDefaultHttpClient(): OkHttpClient = buildDefaultAuthHttpClient()
    }
}
