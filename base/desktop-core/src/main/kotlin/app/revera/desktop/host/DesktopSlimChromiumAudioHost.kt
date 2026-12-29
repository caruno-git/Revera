/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.host.cdp.BrowserControlHost
import app.myspoti.pass.PassCookie
import app.myspoti.spotify.bridge.AdBlock
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopSlimChromiumStatus
import app.revera.desktop.os.NativeDesktopWindow
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Opt-in ultra-slim hidden Chromium worker running Spotify TV (`api-partner.spotify.com/tvapp?platform=vidaa`)
 * for native 128 kbps AAC Spotify Free audio.
 *
 * Uses zero RAM and spawns zero processes while disabled. When enabled, boots the lightweight TV
 * app (images, fonts, canvases, GPU, extensions, and ad hosts stripped/blocked), injects Spotify
 * credentials (saved TV refresh token, vaulted `sp_dc` token, or 1-click `spotify.com/pair`
 * device code), and exposes [DesktopSpotifyTvPlayer] backed by Harmony.
 */
class DesktopSlimChromiumAudioHost internal constructor(
    private val paths: DesktopPaths,
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    parentScope: CoroutineScope,
    debugMonitor: DesktopDebugMonitorImpl? = null,
    browserFinder: (String?) -> DesktopBrowserInfo? = { override ->
        DesktopSlimBrowserDiscovery.findPreferredBrowser(
            overridePath = override,
            managedRuntimeRoot = File(paths.dataDir, "runtime"),
        )
    },
    runtimeProvisioner: DesktopSlimRuntimeProvisioner? = DesktopSlimRuntimeProvisioner(
        httpClient = httpClient,
        runtimeRoot = File(paths.dataDir, "runtime"),
        logger = logger,
    ),
    childLifecycleBinder: (Long) -> Boolean = NativeDesktopWindow::bindChildProcessToParent,
    private val tvAuth: DesktopSpotifyTvAuth = DesktopSpotifyTvAuth(httpClient, paths, logger),
    directTokenProvider: SpotifyDirectTokenProvider = SpotifyDirectTokenProvider(
        httpClient = httpClient,
        cacheFile = File(paths.cacheDir, "spotify-totp-secrets.json"),
        logger = logger,
    ),
) : Closeable {

    private val lock = Mutex()
    private val closed = AtomicBoolean(false)
    private val stopEpoch = AtomicLong(0L)
    private val hostJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val hostScope = CoroutineScope(parentScope.coroutineContext + hostJob)
    private val launcher = DesktopSlimChromiumLauncher(
        paths = paths,
        httpClient = httpClient,
        logger = logger,
        debugMonitor = debugMonitor,
        browserFinder = browserFinder,
        runtimeProvisioner = runtimeProvisioner,
        childLifecycleBinder = childLifecycleBinder,
        tvAuth = tvAuth,
        directTokenProvider = directTokenProvider,
    )

    private val _status = MutableStateFlow(DesktopSlimChromiumStatus())
    val status: StateFlow<DesktopSlimChromiumStatus> = _status.asStateFlow()

    private val _tvPlayer = MutableStateFlow<DesktopSpotifyTvPlayer?>(null)
    val tvPlayer: StateFlow<DesktopSpotifyTvPlayer?> = _tvPlayer.asStateFlow()

    val isReady: Boolean
        get() = _tvPlayer.value?.ready?.value == true

    suspend fun awaitReady(timeoutMs: Long = 15_000L): Boolean {
        if (isReady) return true
        val cur = _status.value
        if (!cur.starting && !cur.downloadingRuntime) return isReady
        withTimeoutOrNull(timeoutMs) {
            _status.first { it.ready || (!it.starting && !it.downloadingRuntime) }
        }
        return isReady
    }

    private var activeProcess: Process? = null
    private var activeCdpUrl: String? = null
    private var activeCdpHost: BrowserControlHost? = null
    private var activeIsFirefox: Boolean = false
    private var activeWorkerJob: Job? = null
    private var activePairingJob: Job? = null
    private var activeBrowserName: String = ""
    @Volatile private var latestCookies: List<PassCookie> = emptyList()
    @Volatile private var lastBrowserOverride: String? = null
    @Volatile private var lastAdBlockEnabled: Boolean = true
    @Volatile private var lastIsPremiumAccount: Boolean = false
    private var activeProfileDir: File = File(paths.browserProfileDir, "slim-spotify-tv")

    suspend fun start(
        cookies: List<PassCookie>,
        browserOverride: String?,
        adBlockEnabled: Boolean,
        isPremiumAccount: Boolean = false,
    ): Boolean = lock.withLock {
        if (closed.get()) return@withLock false
        latestCookies = DesktopSessionCookieVault.sanitizeCookies(cookies)
        lastBrowserOverride = browserOverride
        lastAdBlockEnabled = adBlockEnabled
        lastIsPremiumAccount = isPremiumAccount
        if (_tvPlayer.value?.ready?.value == true &&
            activeCdpHost != null &&
            (activeProcess?.isAlive == true || launcher.isCdpEndpointAlive(activeCdpUrl, activeIsFirefox))
        ) {
            setAdBlockEnabledInternal(adBlockEnabled && !isPremiumAccount)
            return@withLock true
        }
        stopLocked(clearProfileCookies = false)

        val savedTvRefresh = withContext(Dispatchers.IO) { tvAuth.loadRefreshToken() }
        val hasSpDc = latestCookies.any { it.name == "sp_dc" && it.value.isNotBlank() }
        if (savedTvRefresh.isNullOrBlank() && !hasSpDc) {
            _status.value = DesktopSlimChromiumStatus(
                enabled = true,
                lastError = "Sign in to Spotify or pair Spotify TV first.",
            )
            return@withLock false
        }

        val browser = launcher.resolveOrProvisionBrowser(
            browserOverride = browserOverride,
            onDownloadingStart = {
                _status.value = DesktopSlimChromiumStatus(
                    enabled = true,
                    running = false,
                    starting = true,
                    browserName = "Built-in Engine",
                    downloadingRuntime = true,
                    downloadProgressPercent = 0,
                )
            },
            onDownloadProgress = { pct ->
                val cur = _status.value
                if (cur.downloadingRuntime) {
                    _status.value = cur.copy(downloadProgressPercent = pct.coerceIn(0, 100))
                }
            },
        )
        if (browser == null) {
            _status.value = DesktopSlimChromiumStatus(
                enabled = true,
                lastError = "Spotify TV audio engine could not be initialized. Check internet connection or install Microsoft Edge / Chrome / Firefox.",
            )
            return@withLock false
        }

        activeBrowserName = browser.name
        _status.value = DesktopSlimChromiumStatus(
            enabled = true,
            running = true,
            starting = true,
            browserName = browser.name,
        )

        try {
            val worker = launcher.launchWorker(
                browser = browser,
                cookies = latestCookies,
                adBlockEnabled = adBlockEnabled,
                isPremiumAccount = isPremiumAccount,
                hostScope = hostScope,
                hostJob = hostJob,
                tokenProvider = { forceRefresh ->
                    launcher.provideFreshAccessToken(latestCookies, forceRefresh = forceRefresh)
                },
            )
            activeProfileDir = worker.profileDir
            activeProcess = worker.process
            activeCdpUrl = worker.cdpUrl
            activeCdpHost = worker.cdpHost
            activeIsFirefox = worker.isFirefox
            activeWorkerJob = worker.workerJob
            _tvPlayer.value = worker.player

            when (val authResult = launcher.tryAuthenticateTvPlayer(worker.player, latestCookies)) {
                TvAuthAttemptResult.Authenticated -> {
                    val readyOk = withTimeoutOrNull(HARMONY_READY_TIMEOUT_MS) {
                        worker.player.awaitPlayerReady()
                        true
                    } == true
                    if (readyOk) {
                        _status.value = DesktopSlimChromiumStatus(
                            enabled = true,
                            running = true,
                            ready = true,
                            starting = false,
                            browserName = browser.name,
                        )
                        logger.info(TAG, "Spotify TV audio worker ready (${browser.name}, port=${worker.port})")
                        return@withLock true
                    }
                    val hasSavedTv = !withContext(Dispatchers.IO) { tvAuth.loadRefreshToken() }.isNullOrBlank()
                    if (hasSavedTv) {
                        val diag = runCatching { worker.player.collectReadyDiagnostics() }
                            .getOrElse { "diag_err=${it.message}" }
                        stopLocked(clearProfileCookies = false)
                        val widevineFailed = diag.contains("widevine=err:", ignoreCase = true)
                        val userError = if (widevineFailed) {
                            "Widevine DRM is unavailable in ${browser.name}. Retry or install Microsoft Edge / Chrome."
                        } else {
                            "Spotify TV player did not become ready in time. Try again."
                        }
                        _status.value = DesktopSlimChromiumStatus(
                            enabled = true,
                            running = false,
                            ready = false,
                            starting = false,
                            browserName = browser.name,
                            pairingRequired = false,
                            lastError = userError,
                        )
                        logger.warn(TAG, "Spotify TV worker authenticated (${browser.name}) but Harmony did not become ready in time [$diag]")
                        return@withLock false
                    }
                }
                is TvAuthAttemptResult.TransientFailure -> {
                    stopLocked(clearProfileCookies = false)
                    _status.value = DesktopSlimChromiumStatus(
                        enabled = true,
                        running = false,
                        ready = false,
                        starting = false,
                        browserName = browser.name,
                        pairingRequired = false,
                        lastError = authResult.message,
                    )
                    logger.warn(TAG, "Spotify TV auth failed transiently (${browser.name}): ${authResult.message}")
                    return@withLock false
                }
                TvAuthAttemptResult.PairingRequired -> Unit
            }

            _status.value = DesktopSlimChromiumStatus(
                enabled = true,
                running = true,
                ready = false,
                starting = false,
                browserName = browser.name,
                pairingRequired = true,
                lastError = "One-time Spotify TV pairing is required for 128 kbps Free audio.",
            )
            logger.info(TAG, "Spotify TV worker booted (${browser.name}); awaiting 1-click TV pairing")
            false
        } catch (e: CancellationException) {
            stopLocked(clearProfileCookies = false)
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Failed to start Spotify TV audio worker: ${e.message}", e)
            stopLocked(clearProfileCookies = false)
            _status.value = DesktopSlimChromiumStatus(
                enabled = true,
                running = false,
                ready = false,
                starting = false,
                browserName = browser.name,
                lastError = e.message?.takeIf { it.isNotBlank() } ?: "Spotify TV worker failed to start",
            )
            false
        }
    }

    suspend fun startPairing(
        openBrowserUrl: (String) -> Boolean,
        cookies: List<PassCookie>? = null,
        browserOverride: String? = null,
        adBlockEnabled: Boolean? = null,
        isPremiumAccount: Boolean? = null,
    ): DesktopSlimChromiumStatus {
        if (cookies != null) latestCookies = DesktopSessionCookieVault.sanitizeCookies(cookies)
        if (browserOverride != null) lastBrowserOverride = browserOverride
        if (adBlockEnabled != null) lastAdBlockEnabled = adBlockEnabled
        if (isPremiumAccount != null) lastIsPremiumAccount = isPremiumAccount
        val currentPlayer = _tvPlayer.value
        val prompt = try {
            tvAuth.requestDeviceAuthorization()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = _status.value.copy(
                enabled = true,
                pairingRequired = true,
                lastError = e.message ?: "Failed to start Spotify TV pairing",
            )
            _status.value = failed
            return failed
        }

        openBrowserUrl(prompt.verificationUrlComplete)
        val pendingStatus = _status.value.copy(
            enabled = true,
            starting = false,
            pairingRequired = true,
            pairingCode = prompt.userCode,
            pairingUrl = prompt.verificationUrlComplete,
            lastError = null,
        )
        _status.value = pendingStatus

        val pairingEpoch = stopEpoch.get()
        activePairingJob?.cancel()
        activePairingJob = hostScope.launch {
            try {
                val tokens = tvAuth.pollDeviceAuthorization(prompt)
                _status.value = _status.value.copy(
                    enabled = true,
                    starting = true,
                    pairingRequired = false,
                    pairingCode = null,
                    pairingUrl = null,
                    lastError = null,
                )
                val targetPlayer = _tvPlayer.value ?: currentPlayer
                val workerAlive = targetPlayer != null &&
                    activeCdpHost != null &&
                    (activeProcess?.isAlive == true || launcher.isCdpEndpointAlive(activeCdpUrl, activeIsFirefox))
                if (targetPlayer != null && workerAlive) {
                    // Keep refresh_token exclusively on the Java host so Chromium always refreshes
                    // through requestHostToken without rotating/invalidating spotify-tv-session.json.
                    val loginOk = try {
                        targetPlayer.loginWithTokens(tokens.accessToken, tokens.expiresInSec, null)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.warn(TAG, "Injecting paired Spotify TV token into running worker failed: ${e.message}")
                        false
                    }
                    if (loginOk) {
                        val readyOk = withTimeoutOrNull(HARMONY_READY_TIMEOUT_MS) {
                            targetPlayer.awaitPlayerReady()
                            true
                        } == true
                        if (readyOk) {
                            _status.value = DesktopSlimChromiumStatus(
                                enabled = true,
                                running = true,
                                ready = true,
                                starting = false,
                                browserName = activeBrowserName,
                            )
                            logger.info(TAG, "Spotify TV paired and ready ($activeBrowserName)")
                            return@launch
                        }
                    }
                }
                // Worker was stopped, crashed, or stale after a previous failure: start a fresh
                // worker using the newly persisted TV refresh token unless stop() was called meanwhile.
                activePairingJob = null
                if (!closed.get() && stopEpoch.get() == pairingEpoch) {
                    start(
                        cookies = latestCookies,
                        browserOverride = lastBrowserOverride,
                        adBlockEnabled = lastAdBlockEnabled,
                        isPremiumAccount = lastIsPremiumAccount,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Spotify TV pairing failed: ${e.message}")
                _status.value = _status.value.copy(
                    starting = false,
                    pairingRequired = true,
                    pairingCode = null,
                    pairingUrl = null,
                    lastError = e.message ?: "Spotify TV pairing failed",
                )
            }
        }
        return pendingStatus
    }

    suspend fun cancelPairing() {
        activePairingJob?.cancel()
        activePairingJob = null
        val cur = _status.value
        if (cur.pairingCode != null || cur.pairingUrl != null) {
            _status.value = cur.copy(pairingCode = null, pairingUrl = null)
        }
    }

    suspend fun stop(clearProfileCookies: Boolean = false) = lock.withLock {
        stopEpoch.incrementAndGet()
        stopLocked(clearProfileCookies)
        _status.value = DesktopSlimChromiumStatus(enabled = false)
    }

    suspend fun setAdBlockEnabled(enabled: Boolean) {
        AdBlock.setActive(enabled)
        setAdBlockEnabledInternal(enabled)
    }

    suspend fun setAdMuted(muted: Boolean) {
        invokeHostBestEffort { it.setAdMuted(muted) }
    }

    suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) {
        invokeHostBestEffort { it.setPlaybackRate(speed, preservesPitch) }
    }

    suspend fun trimIdleMemory() {
        invokeHostBestEffort { it.trimIdleMemory() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        activePairingJob?.cancel()
        activePairingJob = null
        activeWorkerJob?.cancel()
        activeWorkerJob = null
        _tvPlayer.value = null
        runCatching { activeCdpHost?.close() }
        activeCdpHost = null
        val cdpUrl = activeCdpUrl
        activeCdpUrl = null
        val isFirefox = activeIsFirefox
        activeIsFirefox = false
        DesktopSlimChromiumProcess.closeBrowserBlocking(cdpUrl, httpClient, isFirefox = isFirefox)
        DesktopSlimChromiumProcess.terminateProcess(activeProcess)
        activeProcess = null
        hostJob.cancel()
        _status.value = DesktopSlimChromiumStatus()
    }

    private suspend fun setAdBlockEnabledInternal(enabled: Boolean) {
        invokeHostBestEffort { it.setAdBlockEnabled(enabled) }
    }

    private suspend fun invokeHostBestEffort(action: suspend (BrowserControlHost) -> Unit) {
        val host = activeCdpHost ?: return
        try {
            action(host)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Worker tab may be navigating or closing.
        }
    }

    private suspend fun stopLocked(clearProfileCookies: Boolean) {
        val currentJob = currentCoroutineContext()[Job]
        val pairingJob = activePairingJob
        if (pairingJob != null && pairingJob !== currentJob) {
            pairingJob.cancel()
        }
        if (pairingJob !== currentJob) {
            activePairingJob = null
        }
        val host = activeCdpHost
        activeCdpHost = null
        val workerJob = activeWorkerJob
        activeWorkerJob = null
        _tvPlayer.value = null
        val cdpUrl = activeCdpUrl
        activeCdpUrl = null
        val proc = activeProcess
        activeProcess = null
        val isFirefox = activeIsFirefox
        activeIsFirefox = false
        launcher.teardownResources(
            cdpHost = host,
            workerJob = workerJob,
            cdpUrl = cdpUrl,
            process = proc,
            profileDir = activeProfileDir,
            clearProfileCookies = clearProfileCookies,
            isFirefox = isFirefox,
        )
    }

    companion object {
        const val PROVIDER_ID: String = "revera.builtin.spotify.tv"
        private const val TAG = "SpotifyTvChromiumAudio"
        private const val HARMONY_READY_TIMEOUT_MS = 20_000L

        internal suspend fun awaitCdpEndpoint(
            probe: suspend () -> Boolean,
            isLauncherAlive: () -> Boolean,
            launcherExitCode: () -> Int?,
            timeoutMs: Long = DesktopSlimChromiumLauncher.CDP_READY_TIMEOUT_MS,
            pollIntervalMs: Long = DesktopSlimChromiumLauncher.CDP_POLL_INTERVAL_MS,
            handoffGraceMs: Long = DesktopSlimChromiumLauncher.LAUNCHER_HANDOFF_GRACE_MS,
            nonZeroExitGraceMs: Long = DesktopSlimChromiumLauncher.NONZERO_EXIT_GRACE_MS,
            clockMs: () -> Long = System::currentTimeMillis,
        ): Boolean = DesktopSlimChromiumLauncher.awaitCdpEndpoint(
            probe = probe,
            isLauncherAlive = isLauncherAlive,
            launcherExitCode = launcherExitCode,
            timeoutMs = timeoutMs,
            pollIntervalMs = pollIntervalMs,
            handoffGraceMs = handoffGraceMs,
            nonZeroExitGraceMs = nonZeroExitGraceMs,
            clockMs = clockMs,
        )

        internal fun buildSlimCommand(
            browser: DesktopBrowserInfo,
            profileDir: File,
            port: Int,
            platform: DesktopPlatform = DesktopSlimBrowserDiscovery.detectPlatform(),
        ): List<String> = DesktopSlimChromiumProcess.buildSlimCommand(browser, profileDir, port, platform)
    }
}
