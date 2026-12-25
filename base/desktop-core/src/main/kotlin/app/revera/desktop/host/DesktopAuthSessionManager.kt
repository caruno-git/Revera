/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.pass.PassInvite
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DesktopAuthSessionManager internal constructor(
    private val paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val logger: DesktopLogger,
    scope: CoroutineScope,
    private val httpClient: OkHttpClient,
    private val browserDiscovery: BrowserDiscovery,
    private val onPassExtension: suspend (String, ByteArray) -> Unit,
    private val browserLauncher: DesktopBrowserLauncher,
    private val cdpConnector: DesktopCdpConnector,
    private val passHostAddressProvider: () -> String?,
    private val loginPollIntervalMs: Long = DEFAULT_LOGIN_POLL_MS,
    private val initialReadyTimeoutMs: Long = DEFAULT_INITIAL_READY_TIMEOUT_MS,
    private val bridgeReadyTimeoutMs: Long = DEFAULT_BRIDGE_READY_TIMEOUT_MS,
) : DesktopAuthSession {

    constructor(
        paths: DesktopPaths,
        settingsStore: DesktopSettingsStore,
        logger: DesktopLogger,
        scope: CoroutineScope,
        httpClient: OkHttpClient = createDefaultHttpClient(),
        browserDiscovery: BrowserDiscovery = BrowserDiscovery(),
        onPassExtension: suspend (String, ByteArray) -> Unit = { _, _ -> },
    ) : this(
        paths = paths,
        settingsStore = settingsStore,
        logger = logger,
        scope = scope,
        httpClient = httpClient,
        browserDiscovery = browserDiscovery,
        onPassExtension = onPassExtension,
        browserLauncher = DesktopBrowserLauncher(httpClient, logger),
        cdpConnector = DefaultDesktopCdpConnector(),
        passHostAddressProvider = { PassInvite.localAddress() },
    )

    private val sessionJob = SupervisorJob(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + sessionJob)
    private val sessionLock = Mutex()
    private val cookieLock = Any()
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

    val listenSyncBridge = DesktopListenSyncBridge(sessionScope, logger)
    override val listenSyncStatus: StateFlow<DesktopListenSyncSnapshot> = listenSyncBridge.status

    @Volatile
    private var activeBrowser: LaunchedBrowser? = null
    @Volatile
    private var activeSpotify: SpotifyCdpSession? = null
    @Volatile
    private var activeYtm: YtmCdpSession? = null
    private var pageLoadJob: Job? = null
    private var loginWatchJob: Job? = null
    private var stateBeforePassQr: DesktopAuthState? = null
    private val storedSpotifyCookies = ArrayList<PassCookie>()

    internal val passReceiver = DesktopPassReceiver(
        logger = logger,
        cdpHostProvider = { activeSpotify?.cdpHost },
        onCookiesReceived = { cookies, appliedDirectly ->
            handlePassCookiesReceived(cookies, appliedDirectly)
        },
        onExtensionZip = { id, zipBytes -> onPassExtension(id, zipBytes) },
        hostAddressProvider = passHostAddressProvider,
    )

    init {
        listenSyncBridge.setEnabled(settingsStore.current().listenSyncEnabled)
        sessionScope.launch {
            settingsStore.settings.collect { current ->
                listenSyncBridge.setEnabled(current.listenSyncEnabled)
            }
        }
        sessionScope.launch {
            passReceiver.status.collect { passStatus -> handlePassStatusChange(passStatus) }
        }
    }

    internal fun pendingSpotifyCookies(): List<PassCookie> = synchronized(cookieLock) {
        storedSpotifyCookies.toList()
    }

    override suspend fun discoverBrowsers(): List<DesktopBrowserInfo> {
        val overridePath = settingsStore.current().browserExecutableOverride
        val browsers = withContext(Dispatchers.IO) {
            browserDiscovery.discover(overridePath = overridePath)
        }
        _detectedBrowsers.value = browsers
        return browsers
    }

    override suspend fun signInSpotify(interactive: Boolean): DesktopAuthState {
        return runBrowserSignIn(
            mode = DesktopAccountMode.SPOTIFY,
            providerLabel = "Spotify",
            profileSubdir = SPOTIFY_PROFILE_DIR,
            startUrl = SPOTIFY_HOME_URL,
            interactive = interactive,
        ) { browser, launched ->
            val session = cdpConnector.connectSpotify(launched.cdpUrl, httpClient, sessionScope)
            activeSpotify = session
            pageLoadJob?.cancel()
            pageLoadJob = launchSpotifyLoadWatcher(sessionScope, session, logger)

            prepareSpotifySessionBridge(
                session = session,
                pendingCookies = pendingSpotifyCookies(),
                onCookiesApplied = { synchronized(cookieLock) { storedSpotifyCookies.clear() } },
                initialReadyTimeoutMs = initialReadyTimeoutMs,
                bridgeReadyTimeoutMs = bridgeReadyTimeoutMs,
            )

            if (checkSpotifySignedInSafely(session, logger)) {
                completeSpotifyConnectedLocked(session)
            } else if (!interactive) {
                teardownActiveSessionLocked("Spotify session not signed in")
                publishAwaitingLogin(DesktopAccountMode.SPOTIFY, browser.name, SPOTIFY_LOGIN_URL)
            } else {
                val awaiting = publishAwaitingLogin(DesktopAccountMode.SPOTIFY, browser.name, SPOTIFY_LOGIN_URL)
                startSpotifyLoginWatch(session, launched)
                awaiting
            }
        }
    }

    override suspend fun signInYouTubeMusic(interactive: Boolean): DesktopAuthState {
        return runBrowserSignIn(
            mode = DesktopAccountMode.YTMUSIC,
            providerLabel = "YouTube Music",
            profileSubdir = YTM_PROFILE_DIR,
            startUrl = Ytm.HOME_URL,
            interactive = interactive,
        ) { browser, launched ->
            val session = cdpConnector.connectYouTubeMusic(launched.cdpUrl, httpClient, sessionScope)
            activeYtm = session
            session.open()

            if (checkYtmSignedInSafely(session, logger)) {
                completeYtmConnectedLocked(session)
            } else if (!interactive) {
                teardownActiveSessionLocked("YouTube Music session not signed in")
                publishAwaitingLogin(DesktopAccountMode.YTMUSIC, browser.name, Ytm.SIGN_IN_URL)
            } else {
                session.navigate(Ytm.SIGN_IN_URL)
                val awaiting = publishAwaitingLogin(DesktopAccountMode.YTMUSIC, browser.name, Ytm.SIGN_IN_URL)
                startYtmLoginWatch(session, launched)
                awaiting
            }
        }
    }

    override suspend fun useNoAccountMode(): DesktopAuthState {
        passReceiver.cancel()
        cancelWatchers()
        return sessionLock.withLock {
            teardownActiveSessionLocked("switching to no-account mode")
            settingsStore.update { it.copy(accountMode = DesktopAccountMode.NONE) }
            _accountMode.value = DesktopAccountMode.NONE
            val connected = DesktopAuthState.Connected(
                mode = DesktopAccountMode.NONE,
                accountName = NO_ACCOUNT_NAME,
                accountHandle = NO_ACCOUNT_HANDLE,
                isPremium = false,
            )
            _state.value = connected
            connected
        }
    }

    override suspend fun startPassQrReceive(deviceName: String): String {
        val listening = withContext(Dispatchers.IO) { passReceiver.start(deviceName) }
        val current = _state.value
        if (current !is DesktopAuthState.AwaitingPassQr) {
            stateBeforePassQr = current
        }
        _state.value = DesktopAuthState.AwaitingPassQr(
            inviteUri = listening.inviteUri,
            deviceName = listening.deviceName,
            hostAddress = listening.hostAddress,
        )
        return listening.inviteUri
    }

    override suspend fun cancelPassQrReceive() {
        passReceiver.cancel()
        if (_state.value is DesktopAuthState.AwaitingPassQr) {
            _state.value = stateBeforePassQr ?: DesktopAuthState.SignedOut
        }
        stateBeforePassQr = null
    }

    override suspend fun reconnect(): DesktopAuthState {
        return when (settingsStore.current().accountMode) {
            DesktopAccountMode.SPOTIFY -> signInSpotify(interactive = false)
            DesktopAccountMode.YTMUSIC -> signInYouTubeMusic(interactive = false)
            DesktopAccountMode.NONE -> useNoAccountMode()
        }
    }

    override suspend fun signOut() {
        passReceiver.cancel()
        cancelWatchers()
        sessionLock.withLock {
            synchronized(cookieLock) { storedSpotifyCookies.clear() }
            activeYtm?.let { ytm ->
                try {
                    ytm.signOut()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "YouTube Music sign-out warning: ${e.message}", e)
                }
            }
            activeSpotify?.let { spotify ->
                try {
                    spotify.api.forgetAccount()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "Spotify forgetAccount warning: ${e.message}", e)
                }
            }
            teardownActiveSessionLocked("signed out")
            withContext(Dispatchers.IO) {
                File(paths.browserProfileDir, SPOTIFY_PROFILE_DIR).deleteRecursively()
                File(paths.browserProfileDir, YTM_PROFILE_DIR).deleteRecursively()
            }
            settingsStore.update { it.copy(accountMode = DesktopAccountMode.NONE) }
            _accountMode.value = DesktopAccountMode.NONE
            _state.value = DesktopAuthState.SignedOut
            stateBeforePassQr = null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        passReceiver.close()
        cancelWatchers()
        listenSyncBridge.close()
        activeSpotify?.close()
        activeSpotify = null
        activeYtm?.close()
        activeYtm = null
        activeBrowser?.close()
        activeBrowser = null
        sessionJob.cancel()
    }

    private suspend fun runBrowserSignIn(
        mode: DesktopAccountMode,
        providerLabel: String,
        profileSubdir: String,
        startUrl: String,
        interactive: Boolean,
        connect: suspend (DesktopBrowserInfo, LaunchedBrowser) -> DesktopAuthState,
    ): DesktopAuthState {
        passReceiver.cancel()
        cancelWatchers()
        return sessionLock.withLock {
            teardownActiveSessionLocked("starting $providerLabel sign-in")
            withContext(Dispatchers.IO) { paths.ensureDirectories() }

            val browser = discoverBrowsers().firstOrNull()
            if (browser == null) {
                val err = noBrowserError(mode)
                _state.value = err
                return@withLock err
            }

            _state.value = DesktopAuthState.LaunchingBrowser(
                mode = mode,
                browserName = browser.name,
                message = "Launching ${browser.name} for $providerLabel...",
            )

            var launched: LaunchedBrowser? = null
            try {
                launched = browserLauncher.launch(
                    BrowserLaunchConfig(
                        browser = browser,
                        profileDir = File(paths.browserProfileDir, profileSubdir),
                        startUrl = startUrl,
                        headless = !interactive,
                    ),
                )
                activeBrowser = launched
                connect(browser, launched)
            } catch (e: CancellationException) {
                if (activeBrowser !== launched) launched?.stop()
                teardownActiveSessionLocked("$providerLabel sign-in cancelled")
                throw e
            } catch (e: Exception) {
                logger.error(TAG, "$providerLabel sign-in failed: ${e.message}", e)
                if (activeBrowser !== launched) launched?.stop()
                teardownActiveSessionLocked("$providerLabel sign-in failed")
                val err = DesktopAuthState.Error(
                    mode = mode,
                    message = e.message?.takeIf { it.isNotBlank() } ?: "Failed to connect $providerLabel browser session",
                    recoverable = true,
                )
                _state.value = err
                err
            }
        }
    }

    private fun startSpotifyLoginWatch(session: SpotifyCdpSession, browser: LaunchedBrowser) {
        loginWatchJob?.cancel()
        loginWatchJob = launchSpotifyLoginWatcher(
            scope = sessionScope,
            session = session,
            browser = browser,
            pollIntervalMs = loginPollIntervalMs,
            logger = logger,
            onSignedIn = {
                sessionLock.withLock {
                    if (activeSpotify === session) completeSpotifyConnectedLocked(session)
                }
            },
            onBrowserClosed = {
                sessionLock.withLock {
                    if (activeSpotify === session) {
                        teardownActiveSessionLocked("login window closed")
                        _state.value = DesktopAuthState.SignedOut
                    }
                }
            },
        )
    }

    private fun startYtmLoginWatch(session: YtmCdpSession, browser: LaunchedBrowser) {
        loginWatchJob?.cancel()
        loginWatchJob = launchYtmLoginWatcher(
            scope = sessionScope,
            session = session,
            browser = browser,
            pollIntervalMs = loginPollIntervalMs,
            logger = logger,
            isAlreadyConnected = { _state.value is DesktopAuthState.Connected && activeYtm === session },
            onSignedIn = {
                sessionLock.withLock {
                    if (activeYtm === session && _state.value !is DesktopAuthState.Connected) {
                        completeYtmConnectedLocked(session)
                    }
                }
            },
            onBrowserClosed = {
                sessionLock.withLock {
                    if (activeYtm === session) {
                        teardownActiveSessionLocked("login window closed")
                        _state.value = DesktopAuthState.SignedOut
                    }
                }
            },
        )
    }

    private fun publishAwaitingLogin(
        mode: DesktopAccountMode,
        browserName: String,
        loginUrl: String,
    ): DesktopAuthState.AwaitingLogin {
        val awaiting = DesktopAuthState.AwaitingLogin(mode, browserName, loginUrl)
        _state.value = awaiting
        return awaiting
    }

    private suspend fun completeSpotifyConnectedLocked(session: SpotifyCdpSession): DesktopAuthState.Connected {
        val connected = fetchSpotifyProfileWithFallback(session, logger)
        _spotifyApi.value = session.api
        _ytmAccount.value = null
        _accountMode.value = DesktopAccountMode.SPOTIFY
        _state.value = connected
        stateBeforePassQr = null
        listenSyncBridge.bindSpotify(session.api)
        settingsStore.update { it.copy(accountMode = DesktopAccountMode.SPOTIFY) }
        logger.info(TAG, "Connected Spotify account '${connected.accountName}' (premium=${connected.isPremium})")
        return connected
    }

    private suspend fun completeYtmConnectedLocked(session: YtmCdpSession): DesktopAuthState.Connected {
        val connected = DesktopAuthState.Connected(
            mode = DesktopAccountMode.YTMUSIC,
            accountName = YTM_DISPLAY_NAME,
            accountHandle = YTM_HANDLE,
            avatarUrl = null,
            isPremium = false,
        )
        _ytmAccount.value = session.account
        _spotifyApi.value = null
        _accountMode.value = DesktopAccountMode.YTMUSIC
        _state.value = connected
        stateBeforePassQr = null
        listenSyncBridge.bindYouTubeMusic(session.account)
        settingsStore.update { it.copy(accountMode = DesktopAccountMode.YTMUSIC) }
        logger.info(TAG, "Connected YouTube Music account")
        return connected
    }

    private fun handlePassStatusChange(passStatus: PassReceiveStatus) {
        when (passStatus) {
            is PassReceiveStatus.Failed -> {
                if (_state.value is DesktopAuthState.AwaitingPassQr) {
                    _state.value = DesktopAuthState.Error(
                        mode = DesktopAccountMode.SPOTIFY,
                        message = passStatus.message,
                        recoverable = true,
                    )
                }
            }
            is PassReceiveStatus.Completed -> {
                if (passStatus.cookieCount == 0 && _state.value is DesktopAuthState.AwaitingPassQr) {
                    _state.value = stateBeforePassQr ?: DesktopAuthState.SignedOut
                    stateBeforePassQr = null
                }
            }
            PassReceiveStatus.Idle,
            is PassReceiveStatus.Listening,
            PassReceiveStatus.Cancelled,
            -> Unit
        }
    }

    private fun handlePassCookiesReceived(cookies: List<PassCookie>, appliedDirectly: Boolean) {
        if (cookies.isEmpty()) return
        if (!appliedDirectly) {
            synchronized(cookieLock) {
                storedSpotifyCookies.clear()
                storedSpotifyCookies.addAll(cookies)
            }
        }
        sessionScope.launch {
            val active = activeSpotify
            if (active != null) {
                sessionLock.withLock {
                    if (activeSpotify === active) {
                        try {
                            if (!appliedDirectly) {
                                active.applyCookies(cookies)
                                synchronized(cookieLock) { storedSpotifyCookies.clear() }
                            }
                            active.reload()
                            withTimeoutOrNull(bridgeReadyTimeoutMs) { active.api.awaitReady() }
                            if (checkSpotifySignedInSafely(active, logger)) {
                                completeSpotifyConnectedLocked(active)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.error(TAG, "Failed to activate Pass cookies on active Spotify session: ${e.message}", e)
                        }
                    }
                }
            } else {
                val browser = discoverBrowsers().firstOrNull()
                if (browser != null) {
                    signInSpotify(interactive = false)
                } else {
                    logger.info(
                        TAG,
                        "Stored ${cookies.size} Spotify Pass cookie(s); they will apply when Spotify connects",
                    )
                    if (_state.value is DesktopAuthState.AwaitingPassQr) {
                        _state.value = stateBeforePassQr ?: DesktopAuthState.SignedOut
                        stateBeforePassQr = null
                    }
                }
            }
        }
    }

    private suspend fun teardownActiveSessionLocked(reason: String) {
        cancelWatchers()
        listenSyncBridge.unbind(reason)
        _spotifyApi.value = null
        _ytmAccount.value = null
        activeSpotify?.close()
        activeSpotify = null
        activeYtm?.close()
        activeYtm = null
        val browser = activeBrowser
        activeBrowser = null
        browser?.stop()
    }

    private fun cancelWatchers() {
        loginWatchJob?.cancel()
        loginWatchJob = null
        pageLoadJob?.cancel()
        pageLoadJob = null
    }

    private fun noBrowserError(mode: DesktopAccountMode): DesktopAuthState.Error =
        DesktopAuthState.Error(
            mode = mode,
            message = "No supported Chromium browser found (Chrome, Chromium, Edge, or Brave). " +
                "Install a supported browser or configure a custom browser path in Settings.",
            recoverable = true,
        )

    companion object {
        private const val TAG = "AuthSessionManager"
        private const val SPOTIFY_HOME_URL = "https://open.spotify.com/"
        private const val SPOTIFY_LOGIN_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        private const val SPOTIFY_PROFILE_DIR = "spotify"
        private const val YTM_PROFILE_DIR = "ytmusic"
        private const val NO_ACCOUNT_NAME = "Local & Extensions"
        private const val NO_ACCOUNT_HANDLE = "offline"
        private const val YTM_DISPLAY_NAME = "YouTube Music"
        private const val YTM_HANDLE = "music.youtube.com"
        private const val DEFAULT_LOGIN_POLL_MS = 1_500L
        private const val DEFAULT_INITIAL_READY_TIMEOUT_MS = 5_000L
        private const val DEFAULT_BRIDGE_READY_TIMEOUT_MS = 20_000L

        fun createDefaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(30, TimeUnit.SECONDS)
                .build()
    }
}
