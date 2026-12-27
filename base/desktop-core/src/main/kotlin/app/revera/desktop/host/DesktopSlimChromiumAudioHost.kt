/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.host.cdp.CdpBrowser
import app.myspoti.host.cdp.CdpHost
import app.myspoti.pass.PassCookie
import app.myspoti.spotify.AccountPlan
import app.myspoti.spotify.bridge.AdBlock
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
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
import kotlinx.coroutines.delay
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
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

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
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
    private val browserFinder: (String?) -> DesktopBrowserInfo? = { override ->
        DesktopSlimBrowserDiscovery.findPreferredBrowser(
            overridePath = override,
            managedRuntimeRoot = File(paths.dataDir, "runtime"),
        )
    },
    private val runtimeProvisioner: DesktopSlimRuntimeProvisioner? = DesktopSlimRuntimeProvisioner(
        httpClient = httpClient,
        runtimeRoot = File(paths.dataDir, "runtime"),
        logger = logger,
    ),
    private val childLifecycleBinder: (Long) -> Boolean = NativeDesktopWindow::bindChildProcessToParent,
    private val tvAuth: DesktopSpotifyTvAuth = DesktopSpotifyTvAuth(httpClient, paths, logger),
    private val directTokenProvider: SpotifyDirectTokenProvider = SpotifyDirectTokenProvider(
        httpClient = httpClient,
        cacheFile = File(paths.cacheDir, "spotify-totp-secrets.json"),
        logger = logger,
    ),
) : Closeable {

    private val lock = Mutex()
    private val closed = AtomicBoolean(false)
    private val hostJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val hostScope = CoroutineScope(parentScope.coroutineContext + hostJob)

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
    private var activeCdpHost: CdpHost? = null
    private var activeWorkerJob: Job? = null
    private var activePairingJob: Job? = null
    private var activeBrowserName: String = ""
    @Volatile private var latestCookies: List<PassCookie> = emptyList()

    private var activeProfileDir: File = File(paths.browserProfileDir, "slim-spotify-tv")

    suspend fun start(
        cookies: List<PassCookie>,
        browserOverride: String?,
        adBlockEnabled: Boolean,
        isPremiumAccount: Boolean = false,
    ): Boolean = lock.withLock {
        if (closed.get()) return@withLock false
        latestCookies = DesktopSessionCookieVault.sanitizeCookies(cookies)
        if (_tvPlayer.value?.ready?.value == true &&
            activeCdpHost != null &&
            (activeProcess?.isAlive == true || isCdpEndpointAlive(activeCdpUrl))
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

        var browser = withContext(Dispatchers.IO) { browserFinder(browserOverride) }
        if (browser == null && runtimeProvisioner != null) {
            _status.value = DesktopSlimChromiumStatus(
                enabled = true,
                running = false,
                starting = true,
                browserName = "Built-in Engine",
                downloadingRuntime = true,
                downloadProgressPercent = 0,
            )
            browser = runtimeProvisioner.ensureInstalled { pct ->
                val cur = _status.value
                if (cur.downloadingRuntime) {
                    _status.value = cur.copy(downloadProgressPercent = pct.coerceIn(0, 100))
                }
            }
        }
        if (browser == null) {
            _status.value = DesktopSlimChromiumStatus(
                enabled = true,
                lastError = "Spotify TV audio engine could not be initialized. Check internet connection or install Microsoft Edge / Chromium.",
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
            val targetProfileDir = File(
                paths.browserProfileDir,
                "slim-spotify-tv-${browser.kind.name.lowercase(Locale.ROOT)}",
            )
            activeProfileDir = targetProfileDir
            val port = withContext(Dispatchers.IO) {
                DesktopSlimChromiumProcess.prepareProfileDirectory(targetProfileDir)
                DesktopSlimChromiumProcess.allocateLoopbackPort()
            }
            val args = DesktopSlimChromiumProcess.buildSlimCommand(
                browser = browser,
                profileDir = targetProfileDir,
                port = port,
            )
            val cdpUrl = DesktopSlimChromiumProcess.loopbackUri(port).toString()
            val proc = withContext(Dispatchers.IO) {
                ProcessBuilder(args)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
            }
            activeProcess = proc
            activeCdpUrl = cdpUrl
            runCatching { childLifecycleBinder(proc.pid()) }

            if (!waitForCdpEndpoint(port, proc)) {
                throw IOException("${browser.name} did not expose CDP debugging port within ${CDP_READY_TIMEOUT_MS / 1000}s")
            }

            AccountPlan.set(isPremiumAccount)
            val blockAds = adBlockEnabled && !isPremiumAccount
            AdBlock.setActive(blockAds)

            val cdpHost = CdpHost.connect(
                cdpUrl = cdpUrl,
                http = httpClient,
                onAdBlocked = { url ->
                    debugMonitor?.recordEvent(
                        kind = DesktopDebugEventKind.ADBLOCK,
                        status = DesktopDebugEventStatus.OK,
                        source = "SpotifyTvAdBlock",
                        summary = "Blocked ${DesktopDebugMonitorImpl.sanitizeUrl(url)}",
                        detail = "BlockedByClient",
                    )
                },
                initialUrl = DesktopSpotifyTvBridgeScript.SPOTIFY_TV_URL,
                additionalDocumentStartScript = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT,
            )
            activeCdpHost = cdpHost
            cdpHost.setLowPowerMode(true)
            cdpHost.setAdBlockEnabled(blockAds)
            if (latestCookies.isNotEmpty()) {
                runCatching {
                    cdpHost.setCookies(latestCookies.map { it.name to it.value }, SPOTIFY_COOKIE_DOMAIN)
                }
            }

            val workerJob = SupervisorJob(hostJob)
            val workerScope = CoroutineScope(hostScope.coroutineContext + workerJob)
            val player = DesktopSpotifyTvPlayer(
                cdpHost = cdpHost,
                scope = workerScope,
                logger = logger,
                tokenProvider = { provideFreshAccessToken() },
            )
            activeWorkerJob = workerJob
            _tvPlayer.value = player

            val booted = withTimeoutOrNull(TV_BOOT_TIMEOUT_MS) {
                player.awaitBooted()
                true
            } == true
            if (!booted) {
                throw IOException("Spotify TV app (${browser.name}) did not finish booting in time")
            }

            val loggedIn = tryAuthenticateTvPlayerLocked(player, savedTvRefresh)
            if (loggedIn) {
                val readyOk = withTimeoutOrNull(HARMONY_READY_TIMEOUT_MS) {
                    player.awaitPlayerReady()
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
                    logger.info(TAG, "Spotify TV audio worker ready (${browser.name}, port=$port)")
                    return@withLock true
                }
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

    suspend fun startPairing(openBrowserUrl: (String) -> Boolean): DesktopSlimChromiumStatus {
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

        activePairingJob?.cancel()
        activePairingJob = hostScope.launch {
            try {
                val tokens = tvAuth.pollDeviceAuthorization(prompt)
                val targetPlayer = _tvPlayer.value ?: currentPlayer
                if (targetPlayer != null) {
                    targetPlayer.loginWithTokens(tokens.accessToken, tokens.expiresInSec, tokens.refreshToken)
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
                _status.value = _status.value.copy(
                    pairingRequired = false,
                    pairingCode = null,
                    pairingUrl = null,
                    lastError = "Spotify TV paired; toggle audio worker off and back on if playback does not start.",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Spotify TV pairing failed: ${e.message}")
                _status.value = _status.value.copy(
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
        stopLocked(clearProfileCookies)
        _status.value = DesktopSlimChromiumStatus(enabled = false)
    }

    suspend fun setAdBlockEnabled(enabled: Boolean) {
        AdBlock.setActive(enabled)
        setAdBlockEnabledInternal(enabled)
    }

    suspend fun setAdMuted(muted: Boolean) {
        val host = activeCdpHost ?: return
        runCatching { host.setAdMuted(muted) }
    }

    suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) {
        val host = activeCdpHost ?: return
        runCatching { host.setPlaybackRate(speed, preservesPitch) }
    }

    suspend fun trimIdleMemory() {
        val host = activeCdpHost ?: return
        runCatching { host.trimIdleMemory() }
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
        DesktopSlimChromiumProcess.closeBrowserBlocking(cdpUrl, httpClient)
        DesktopSlimChromiumProcess.terminateProcess(activeProcess)
        activeProcess = null
        hostJob.cancel()
        _status.value = DesktopSlimChromiumStatus()
    }

    private suspend fun tryAuthenticateTvPlayerLocked(
        player: DesktopSpotifyTvPlayer,
        savedTvRefresh: String?,
    ): Boolean {
        if (!savedTvRefresh.isNullOrBlank()) {
            val refreshed = runCatching { tvAuth.refreshAccessToken(savedTvRefresh) }.getOrNull()
            if (refreshed != null) {
                val ok = runCatching {
                    player.loginWithTokens(refreshed.accessToken, refreshed.expiresInSec, refreshed.refreshToken)
                    true
                }.getOrDefault(false)
                if (ok) return true
            }
        }
        if (latestCookies.any { it.name == "sp_dc" && it.value.isNotBlank() }) {
            val direct = runCatching { directTokenProvider.fetchToken(latestCookies) }.getOrNull()
            if (direct != null && !direct.isAnonymous && direct.accessToken.isNotBlank()) {
                val expiresIn = ((direct.expiresAtMs - System.currentTimeMillis()) / 1_000L).toInt().coerceAtLeast(300)
                val ok = runCatching {
                    player.loginWithTokens(direct.accessToken, expiresIn, null)
                    true
                }.onFailure { err ->
                    logger.debug(TAG, "Direct sp_dc token login into Spotify TV rejected: ${err.message}")
                }.getOrDefault(false)
                if (ok) return true
            }
        }
        return false
    }

    private suspend fun provideFreshAccessToken(): Pair<String, Long> {
        val savedRefresh = withContext(Dispatchers.IO) { tvAuth.loadRefreshToken() }
        if (!savedRefresh.isNullOrBlank()) {
            val refreshed = runCatching { tvAuth.refreshAccessToken(savedRefresh) }.getOrNull()
            if (refreshed != null) {
                return refreshed.accessToken to (System.currentTimeMillis() + refreshed.expiresInSec * 1_000L)
            }
        }
        val direct = directTokenProvider.fetchToken(latestCookies)
        return direct.accessToken to direct.expiresAtMs
    }

    private suspend fun setAdBlockEnabledInternal(enabled: Boolean) {
        val host = activeCdpHost ?: return
        runCatching { host.setAdBlockEnabled(enabled) }
    }

    private suspend fun stopLocked(clearProfileCookies: Boolean) {
        activePairingJob?.cancel()
        activePairingJob = null
        val host = activeCdpHost
        if (clearProfileCookies && host != null) {
            runCatching { host.clearBrowserCookies() }
        }
        if (clearProfileCookies) {
            withContext(Dispatchers.IO) { tvAuth.clearRefreshToken() }
        }
        activeWorkerJob?.cancel()
        activeWorkerJob = null
        _tvPlayer.value = null
        runCatching { host?.close() }
        activeCdpHost = null
        val cdpUrl = activeCdpUrl
        activeCdpUrl = null
        if (!cdpUrl.isNullOrBlank()) {
            runCatching { CdpBrowser.closeBrowser(cdpUrl) }
        }
        val proc = activeProcess
        activeProcess = null
        if (proc != null) {
            withContext(Dispatchers.IO) { DesktopSlimChromiumProcess.terminateProcess(proc) }
        }
        if (clearProfileCookies) {
            withContext(Dispatchers.IO) {
                runCatching { activeProfileDir.deleteRecursively() }
                runCatching { File(paths.browserProfileDir, "slim-spotify-tv").deleteRecursively() }
            }
        }
    }

    private suspend fun isCdpEndpointAlive(cdpUrl: String?): Boolean {
        if (cdpUrl.isNullOrBlank()) return false
        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(Request.Builder().url("$cdpUrl/json/version").get().build()).execute().use {
                    it.isSuccessful
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private suspend fun waitForCdpEndpoint(port: Int, proc: Process): Boolean {
        val url = DesktopSlimChromiumProcess.loopbackUri(port, "/json/version").toString()
        return awaitCdpEndpoint(
            probe = {
                withContext(Dispatchers.IO) {
                    try {
                        httpClient.newCall(Request.Builder().url(url).get().build()).execute().use { it.isSuccessful }
                    } catch (_: Exception) {
                        false
                    }
                }
            },
            isLauncherAlive = { proc.isAlive },
            launcherExitCode = { runCatching { proc.exitValue() }.getOrNull() },
            timeoutMs = CDP_READY_TIMEOUT_MS,
        )
    }

    companion object {
        const val PROVIDER_ID: String = "revera.builtin.spotify.tv"
        private const val TAG = "SpotifyTvChromiumAudio"
        private const val SPOTIFY_COOKIE_DOMAIN = ".spotify.com"
        private const val CDP_READY_TIMEOUT_MS = 18_000L
        private const val TV_BOOT_TIMEOUT_MS = 18_000L
        private const val HARMONY_READY_TIMEOUT_MS = 15_000L
        private const val CDP_POLL_INTERVAL_MS = 150L
        private const val LAUNCHER_HANDOFF_GRACE_MS = 10_000L
        private const val NONZERO_EXIT_GRACE_MS = 2_500L

        /**
         * Polls CDP readiness while tolerating clean Windows launcher/de-elevation handoffs where
         * the initial `msedge.exe`/`chrome.exe` stub exits with code 0 after spawning the real
         * headless browser process on the same `--remote-debugging-port`.
         */
        internal suspend fun awaitCdpEndpoint(
            probe: suspend () -> Boolean,
            isLauncherAlive: () -> Boolean,
            launcherExitCode: () -> Int?,
            timeoutMs: Long = CDP_READY_TIMEOUT_MS,
            pollIntervalMs: Long = CDP_POLL_INTERVAL_MS,
            handoffGraceMs: Long = LAUNCHER_HANDOFF_GRACE_MS,
            nonZeroExitGraceMs: Long = NONZERO_EXIT_GRACE_MS,
            clockMs: () -> Long = System::currentTimeMillis,
        ): Boolean {
            val deadline = clockMs() + timeoutMs
            var exitedAtMs = 0L
            while (clockMs() < deadline) {
                if (probe()) return true
                if (!isLauncherAlive()) {
                    val now = clockMs()
                    if (exitedAtMs == 0L) exitedAtMs = now
                    val grace = if (launcherExitCode() == 0) handoffGraceMs else nonZeroExitGraceMs
                    if (now - exitedAtMs >= grace) return false
                }
                delay(pollIntervalMs)
            }
            return probe()
        }

        internal fun buildSlimCommand(
            browser: DesktopBrowserInfo,
            profileDir: File,
            port: Int,
            platform: DesktopPlatform = DesktopSlimBrowserDiscovery.detectPlatform(),
        ): List<String> = DesktopSlimChromiumProcess.buildSlimCommand(browser, profileDir, port, platform)
    }
}
