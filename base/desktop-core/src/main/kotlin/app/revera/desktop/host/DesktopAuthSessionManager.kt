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
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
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
import java.io.File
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
    private val signInCheckAttempts: Int = DEFAULT_SPOTIFY_SIGN_IN_ATTEMPTS,
    private val signInCheckDelayMs: Long = DEFAULT_SPOTIFY_SIGN_IN_DELAY_MS,
    private val cookieVault: DesktopSessionCookieVault = DesktopSessionCookieVault(paths, logger),
) : DesktopAuthSession {

    constructor(
        paths: DesktopPaths,
        settingsStore: DesktopSettingsStore,
        logger: DesktopLogger,
        scope: CoroutineScope,
        httpClient: OkHttpClient = createDefaultHttpClient(),
        browserDiscovery: BrowserDiscovery = BrowserDiscovery(),
        onPassExtension: suspend (String, ByteArray) -> Unit = { _, _ -> },
        debugMonitor: DesktopDebugMonitorImpl? = null,
    ) : this(
        paths = paths, settingsStore = settingsStore, logger = logger, scope = scope,
        httpClient = httpClient, browserDiscovery = browserDiscovery, onPassExtension = onPassExtension,
        browserLauncher = DesktopBrowserLauncher(httpClient, logger),
        cdpConnector = DefaultDesktopCdpConnector(logger, { settingsStore.current().adBlockEnabled }, debugMonitor),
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
    private var idleTrimJob: Job? = null
    private var loginWatchJob: Job? = null
    private var handoffJob: Job? = null
    private var activeSignInJob: Deferred<DesktopAuthState>? = null
    private var stateBeforePassQr: DesktopAuthState? = null
    private val storedSpotifyCookies = ArrayList<PassCookie>()

    internal val passReceiver = DesktopPassReceiver(
        logger = logger,
        cdpHostProvider = { activeSpotify?.cdpHost },
        onCookiesReceived = { cookies, appliedDirectly -> handlePassCookiesReceived(cookies, appliedDirectly) },
        onExtensionZip = { id, zipBytes -> onPassExtension(id, zipBytes) },
        hostAddressProvider = passHostAddressProvider,
    )
    private val browserLoginServer = DesktopBrowserLoginServer(logger) { cookies ->
        handlePassCookiesReceived(cookies, appliedDirectly = false)
    }

    init {
        listenSyncBridge.setEnabled(settingsStore.current().listenSyncEnabled)
        sessionScope.launch {
            settingsStore.settings.collect { current -> listenSyncBridge.setEnabled(current.listenSyncEnabled) }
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
        val browsers = withContext(Dispatchers.IO) { browserDiscovery.discover(overridePath = overridePath) }
        _detectedBrowsers.value = browsers
        return browsers
    }

    override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean): DesktopAuthState {
        val fresh = interactive && freshLogin
        val mergedCookies = if (fresh) {
            synchronized(cookieLock) { storedSpotifyCookies.clear() }
            withContext(Dispatchers.IO) { cookieVault.clearSpotifyCookies() }
            emptyList()
        } else {
            withContext(Dispatchers.IO) { cookieVault.loadMergedSpotifyCookies(pendingSpotifyCookies()) }
        }
        val directLogin = interactive && (fresh || mergedCookies.isEmpty())
        val startUrl = when {
            directLogin -> SPOTIFY_LOGIN_URL
            !interactive -> SPOTIFY_BACKGROUND_URL
            else -> SPOTIFY_HOME_URL
        }
        return runBrowserSignIn(
            mode = DesktopAccountMode.SPOTIFY,
            providerLabel = "Spotify",
            profileSubdir = SPOTIFY_PROFILE_DIR,
            startUrl = startUrl,
            interactive = interactive,
            clearProfileFirst = fresh,
        ) { browser, launched ->
            val session = attachSpotifySessionLocked(launched, mergedCookies, skipInitialBridgeWait = directLogin)
            if (fresh) {
                clearSpotifyCookiesSafely(session, logger)
                runCatching { session.navigate(SPOTIFY_LOGIN_URL) }
            }
            val signedIn = when {
                !interactive -> awaitSpotifySignedIn(session, logger, signInCheckAttempts, signInCheckDelayMs)
                directLogin -> false
                else -> checkSpotifySignedInSafely(session, logger)
            }
            if (signedIn) {
                val connected = completeSpotifyConnectedLocked(session)
                if (hideOrNeedSpotifyHandoff(session, launched)) scheduleSpotifyHeadlessHandoff(session, launched.browser)
                connected
            } else if (!interactive) {
                teardownActiveSessionLocked("Spotify session not signed in")
                publishAwaitingLogin(DesktopAccountMode.SPOTIFY, browser.name, SPOTIFY_LOGIN_URL)
            } else {
                if (!fresh && startUrl != SPOTIFY_LOGIN_URL) {
                    runCatching { session.navigate(SPOTIFY_LOGIN_URL) }.onFailure { err ->
                        if (err is CancellationException) throw err
                        logger.debug(TAG, "Could not navigate existing tab to Spotify login: ${err.message}")
                    }
                }
                publishAwaitingLogin(DesktopAccountMode.SPOTIFY, browser.name, SPOTIFY_LOGIN_URL).also { startSpotifyLoginWatch(session, launched) }
            }
        }
    }

    override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean): DesktopAuthState {
        val fresh = interactive && freshLogin
        return runBrowserSignIn(
            mode = DesktopAccountMode.YTMUSIC,
            providerLabel = "YouTube Music",
            profileSubdir = YTM_PROFILE_DIR,
            startUrl = if (fresh) Ytm.SIGN_IN_URL else Ytm.HOME_URL,
            interactive = interactive,
            clearProfileFirst = fresh,
        ) { browser, launched ->
            val session = cdpConnector.connectYouTubeMusic(launched.cdpUrl, httpClient, sessionScope)
            activeYtm = session
            if (fresh) clearYtmCookiesSafely(session, logger)
            session.open()
            if (!fresh && checkYtmSignedInSafely(session, logger)) {
                val connected = completeYtmConnectedLocked(session)
                if (!launched.headless) launched.hideWindow()
                connected
            } else if (!interactive) {
                teardownActiveSessionLocked("YouTube Music session not signed in")
                publishAwaitingLogin(DesktopAccountMode.YTMUSIC, browser.name, Ytm.SIGN_IN_URL)
            } else {
                session.navigate(Ytm.SIGN_IN_URL)
                publishAwaitingLogin(DesktopAccountMode.YTMUSIC, browser.name, Ytm.SIGN_IN_URL).also { startYtmLoginWatch(session, launched) }
            }
        }
    }

    override suspend fun useNoAccountMode(): DesktopAuthState {
        passReceiver.cancel()
        cancelWatchers(cancelHandoff = true, cancelSignIn = true)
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
        DesktopBrowserSessionHelper.openSystemBrowser(DesktopBrowserSessionHelper.SPOTIFY_WEB_URL, logger)

    override suspend fun startBrowserSessionHelper(): String = withContext(Dispatchers.IO) {
        browserLoginServer.start().also { DesktopBrowserSessionHelper.openSystemBrowser(it, logger) }
    }

    override suspend fun stopBrowserSessionHelper() { browserLoginServer.stop() }

    override suspend fun importSpotifySessionCookies(rawInput: String): DesktopAuthState {
        val cookies = DesktopBrowserSessionHelper.parseSpotifyCookieInput(rawInput)
        if (cookies.isEmpty()) {
            val err = DesktopAuthState.Error(DesktopAccountMode.SPOTIFY, "No valid Spotify sp_dc cookie found.", recoverable = true)
            _state.value = err
            return err
        }
        browserLoginServer.stop()
        cancelWatchers(cancelHandoff = true, cancelSignIn = true)
        synchronized(cookieLock) { storedSpotifyCookies.clear(); storedSpotifyCookies.addAll(cookies) }
        withContext(Dispatchers.IO) { cookieVault.mergeAndSaveSpotifyCookies(cookies) }
        return signInSpotify(interactive = false)
    }

    override suspend fun reconnect(): DesktopAuthState = when (settingsStore.current().accountMode) {
        DesktopAccountMode.SPOTIFY -> signInSpotify(interactive = false)
        DesktopAccountMode.YTMUSIC -> signInYouTubeMusic(interactive = false)
        DesktopAccountMode.NONE -> useNoAccountMode()
    }

    override suspend fun signOut() {
        passReceiver.cancel(); browserLoginServer.stop()
        cancelWatchers(cancelHandoff = true, cancelSignIn = true)
        sessionLock.withLock {
            synchronized(cookieLock) { storedSpotifyCookies.clear() }
            withContext(Dispatchers.IO) { cookieVault.clearSpotifyCookies() }
            signOutActiveProvidersSafely(activeYtm, activeSpotify, logger)
            teardownActiveSessionLocked("signed out")
            deleteBrowserProfiles(paths.browserProfileDir, SPOTIFY_PROFILE_DIR, YTM_PROFILE_DIR)
            settingsStore.update { it.copy(accountMode = DesktopAccountMode.NONE) }
            _accountMode.value = DesktopAccountMode.NONE
            _state.value = DesktopAuthState.SignedOut
            stateBeforePassQr = null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        passReceiver.close(); browserLoginServer.close()
        cancelWatchers(cancelHandoff = true, cancelSignIn = true)
        listenSyncBridge.close()
        activeSpotify?.close(); activeSpotify = null
        activeYtm?.close(); activeYtm = null
        activeBrowser?.close(); activeBrowser = null
        sessionJob.cancel()
    }

    private suspend fun attachSpotifySessionLocked(
        launched: LaunchedBrowser,
        cookies: List<PassCookie>,
        skipInitialBridgeWait: Boolean = false,
    ): SpotifyCdpSession {
        val session = cdpConnector.connectSpotify(launched.cdpUrl, httpClient, sessionScope)
        activeSpotify = session
        if (launched.headless) {
            applySpotifyLowPowerSafely(session, enabled = true, logger = logger)
            startSpotifyIdleTrimmer(session)
        }
        pageLoadJob?.cancel()
        pageLoadJob = launchSpotifyLoadWatcher(sessionScope, session, logger)
        if (!skipInitialBridgeWait) {
            prepareSpotifySessionBridge(
                session = session,
                pendingCookies = cookies,
                onCookiesApplied = { synchronized(cookieLock) { storedSpotifyCookies.clear() } },
                initialReadyTimeoutMs = initialReadyTimeoutMs,
                bridgeReadyTimeoutMs = bridgeReadyTimeoutMs,
                logger = logger,
            )
        }
        return session
    }

    private suspend fun runBrowserSignIn(
        mode: DesktopAccountMode,
        providerLabel: String,
        profileSubdir: String,
        startUrl: String,
        interactive: Boolean,
        clearProfileFirst: Boolean = false,
        connect: suspend (DesktopBrowserInfo, LaunchedBrowser) -> DesktopAuthState,
    ): DesktopAuthState {
        passReceiver.cancel(); cancelWatchers(cancelHandoff = true, cancelSignIn = true)
        val signIn = sessionScope.async {
            sessionLock.withLock {
                if (clearProfileFirst) signOutActiveProvidersSafely(activeYtm, activeSpotify, logger)
                teardownActiveSessionLocked("starting $providerLabel sign-in")
                if (clearProfileFirst) deleteBrowserProfiles(paths.browserProfileDir, profileSubdir)
                withContext(Dispatchers.IO) { paths.ensureDirectories() }

                val browser = discoverBrowsers().firstOrNull() ?: return@withLock noBrowserAuthError(mode).also {
                    _state.value = it
                }
                _state.value = DesktopAuthState.LaunchingBrowser(mode, browser.name, "Launching ${browser.name} for $providerLabel...")

                var launched: LaunchedBrowser? = null
                try {
                    launched = browserLauncher.launch(BrowserLaunchConfig(browser, File(paths.browserProfileDir, profileSubdir), startUrl, !interactive))
                    activeBrowser = launched
                    connect(browser, launched)
                } catch (e: CancellationException) {
                    if (activeBrowser !== launched) launched?.stop(); teardownActiveSessionLocked("$providerLabel sign-in cancelled"); throw e
                } catch (e: Exception) {
                    logger.error(TAG, "$providerLabel sign-in failed: ${e.message}", e)
                    if (activeBrowser !== launched) launched?.stop(); teardownActiveSessionLocked("$providerLabel sign-in failed")
                    providerConnectError(mode, providerLabel, e).also { _state.value = it }
                }
            }
        }
        activeSignInJob = signIn
        return signIn.await()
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
                val shouldHandoff = sessionLock.withLock {
                    if (activeSpotify !== session) {
                        false
                    } else {
                        completeSpotifyConnectedLocked(session)
                        hideOrNeedSpotifyHandoff(session, browser)
                    }
                }
                if (shouldHandoff) scheduleSpotifyHeadlessHandoff(session, browser.browser)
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

    private fun scheduleSpotifyHeadlessHandoff(expectedSession: SpotifyCdpSession, browserInfo: DesktopBrowserInfo) {
        handoffJob?.cancel()
        handoffJob = sessionScope.launch {
            sessionLock.withLock { handoffInteractiveSpotifyToHeadlessLocked(expectedSession, browserInfo) }
            // Login is already saved; quietly retry once instead of surfacing an error to the user.
            if (_state.value is DesktopAuthState.Error && activeSpotify == null) sessionScope.launch { signInSpotify(interactive = false) }
        }
    }

    private suspend fun handoffInteractiveSpotifyToHeadlessLocked(
        expectedSession: SpotifyCdpSession,
        browserInfo: DesktopBrowserInfo,
    ) {
        if (closed.get() || activeSpotify !== expectedSession) return
        val savedCookies = withContext(Dispatchers.IO) { cookieVault.loadSpotifyCookies() }
        teardownActiveSessionLocked("handing off Spotify session to headless host", cancelHandoff = false)

        var headlessBrowser: LaunchedBrowser? = null
        try {
            val profileDir = File(paths.browserProfileDir, SPOTIFY_PROFILE_DIR)
            headlessBrowser = browserLauncher.launch(BrowserLaunchConfig(browserInfo, profileDir, SPOTIFY_BACKGROUND_URL, true))
            activeBrowser = headlessBrowser
            val headlessSession = attachSpotifySessionLocked(headlessBrowser, savedCookies)
            if (awaitSpotifySignedIn(headlessSession, logger, signInCheckAttempts, signInCheckDelayMs)) {
                completeSpotifyConnectedLocked(headlessSession)
                logger.info(TAG, "Switched Spotify session to background headless host")
            } else {
                logger.warn(TAG, "Headless Spotify handoff did not confirm sign-in; saved cookies preserved")
                teardownActiveSessionLocked("headless handoff not confirmed", cancelHandoff = false)
                _state.value = headlessHandoffError("Spotify login was saved, but background reconnect needs a retry.")
            }
        } catch (e: CancellationException) {
            if (activeBrowser !== headlessBrowser) headlessBrowser?.stop()
            teardownActiveSessionLocked("headless handoff cancelled", cancelHandoff = false)
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Headless Spotify handoff failed (saved cookies preserved): ${e.message}", e)
            if (activeBrowser !== headlessBrowser) headlessBrowser?.stop()
            teardownActiveSessionLocked("headless handoff failed", cancelHandoff = false)
            _state.value = headlessHandoffError(
                "Spotify login was saved, but background host failed to start: ${e.message ?: "unknown error"}",
            )
        }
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
                        if (!browser.headless) browser.hideWindow()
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

    private fun publishAwaitingLogin(mode: DesktopAccountMode, browserName: String, loginUrl: String): DesktopAuthState.AwaitingLogin =
        DesktopAuthState.AwaitingLogin(mode, browserName, loginUrl).also { _state.value = it }

    private suspend fun publishConnectedState(
        mode: DesktopAccountMode,
        connected: DesktopAuthState.Connected,
        spotify: SpotifyApi?,
        ytm: YtmAccount?,
    ): DesktopAuthState.Connected {
        settingsStore.update { it.copy(accountMode = mode) }
        _spotifyApi.value = spotify; _ytmAccount.value = ytm; _accountMode.value = mode
        stateBeforePassQr = null; _state.value = connected
        return connected
    }

    private suspend fun completeSpotifyConnectedLocked(session: SpotifyCdpSession): DesktopAuthState.Connected {
        persistExportedSpotifyCookies(session, cookieVault, logger)
        val connected = fetchSpotifyProfileWithFallback(session, logger)
        listenSyncBridge.bindSpotify(session.api)
        logger.info(TAG, "Connected Spotify account '${connected.accountName}' (premium=${connected.isPremium})")
        return publishConnectedState(DesktopAccountMode.SPOTIFY, connected, spotify = session.api, ytm = null)
    }

    private suspend fun completeYtmConnectedLocked(session: YtmCdpSession): DesktopAuthState.Connected {
        listenSyncBridge.bindYouTubeMusic(session.account)
        logger.info(TAG, "Connected YouTube Music account")
        return publishConnectedState(DesktopAccountMode.YTMUSIC, ytmConnectedState(), spotify = null, ytm = session.account)
    }

    private fun handlePassStatusChange(passStatus: PassReceiveStatus) {
        val transition = resolvePassStatusTransition(_state.value, stateBeforePassQr, passStatus) ?: return
        _state.value = transition.first
        if (transition.second) stateBeforePassQr = null
    }

    private fun handlePassCookiesReceived(cookies: List<PassCookie>, appliedDirectly: Boolean) {
        if (cookies.isEmpty()) return
        if (!appliedDirectly) synchronized(cookieLock) { storedSpotifyCookies.clear(); storedSpotifyCookies.addAll(cookies) }
        sessionScope.launch {
            withContext(Dispatchers.IO) { cookieVault.mergeAndSaveSpotifyCookies(cookies) }
            val active = activeSpotify
            val activated = if (active != null) {
                activatePassOnActiveSpotify(active, cookies, appliedDirectly)
            } else {
                false
            }
            if (activated) return@launch
            if (discoverBrowsers().firstOrNull() != null) {
                signInSpotify(interactive = false)
            } else {
                logger.info(TAG, "Stored ${cookies.size} Spotify Pass cookie(s); they will apply when Spotify connects")
                if (_state.value is DesktopAuthState.AwaitingPassQr) {
                    _state.value = stateBeforePassQr ?: DesktopAuthState.SignedOut; stateBeforePassQr = null
                }
            }
        }
    }

    private suspend fun activatePassOnActiveSpotify(
        active: SpotifyCdpSession,
        cookies: List<PassCookie>,
        appliedDirectly: Boolean,
    ): Boolean {
        var connected = false
        val handoffInfo = sessionLock.withLock {
            if (activeSpotify !== active) return@withLock null
            val signedIn = activatePassCookiesOnSession(
                session = active,
                cookies = cookies,
                appliedDirectly = appliedDirectly,
                onCookiesApplied = { synchronized(cookieLock) { storedSpotifyCookies.clear() } },
                bridgeReadyTimeoutMs = bridgeReadyTimeoutMs,
                signInAttempts = signInCheckAttempts,
                signInDelayMs = signInCheckDelayMs,
                logger = logger,
            )
            if (!signedIn) return@withLock null
            connected = true
            completeSpotifyConnectedLocked(active)
            val browser = activeBrowser
            if (hideOrNeedSpotifyHandoff(active, browser)) browser?.browser else null
        }
        if (handoffInfo != null) scheduleSpotifyHeadlessHandoff(active, handoffInfo)
        return connected
    }

    private suspend fun hideOrNeedSpotifyHandoff(session: SpotifyCdpSession, browser: LaunchedBrowser?): Boolean {
        val needHandoff = hideInteractiveBrowserOrNeedHandoff(session, browser, logger)
        if (!needHandoff) startSpotifyIdleTrimmer(session)
        return needHandoff
    }

    private fun startSpotifyIdleTrimmer(session: SpotifyCdpSession) {
        idleTrimJob?.cancel(); idleTrimJob = launchSpotifyIdleMemoryTrimmer(sessionScope, session, logger)
    }

    private suspend fun teardownActiveSessionLocked(reason: String, cancelHandoff: Boolean = true) {
        cancelWatchers(cancelHandoff = cancelHandoff); listenSyncBridge.unbind(reason)
        _spotifyApi.value = null; _ytmAccount.value = null
        activeSpotify?.close(); activeSpotify = null; activeYtm?.close(); activeYtm = null
        val browser = activeBrowser; activeBrowser = null; browser?.stop()
    }

    private fun cancelWatchers(cancelHandoff: Boolean, cancelSignIn: Boolean = false) {
        if (cancelSignIn) { activeSignInJob?.cancel(); activeSignInJob = null }
        loginWatchJob?.cancel(); loginWatchJob = null; pageLoadJob?.cancel(); pageLoadJob = null
        idleTrimJob?.cancel(); idleTrimJob = null
        if (cancelHandoff) { handoffJob?.cancel(); handoffJob = null }
    }

    internal fun activeSpotifyCdpHost(): app.myspoti.host.cdp.CdpHost? = activeSpotify?.cdpHost

    override suspend fun applySpotifyPlaybackRate(speed: Float, preservesPitch: Boolean) {
        activeSpotify?.cdpHost?.setPlaybackRate(speed, preservesPitch)
    }

    companion object {
        private const val TAG = "AuthSessionManager"
        fun createDefaultHttpClient(): OkHttpClient = buildDefaultAuthHttpClient()
    }
}
