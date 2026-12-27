/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.host.cdp.CdpHost
import app.myspoti.pass.PassCookie
import app.myspoti.spotify.AccountPlan
import app.myspoti.spotify.bridge.AdBlock
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.TimeUnit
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
        DesktopSlimBrowserDiscovery.findPreferredBrowser(overridePath = override)
    },
    private val nativeWindowHidingSupported: () -> Boolean = { NativeDesktopWindow.supportsNativeWindowHiding },
    private val windowVisibilityController: (Long, Boolean) -> Boolean = NativeDesktopWindow::setProcessWindowsVisible,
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

    private var activeProcess: Process? = null
    private var activeCdpHost: CdpHost? = null
    private var activeWorkerJob: Job? = null
    private var activePairingJob: Job? = null
    private var activeBrowserName: String = ""
    @Volatile private var latestCookies: List<PassCookie> = emptyList()

    private val profileDir: File = File(paths.browserProfileDir, "slim-spotify-tv")

    suspend fun start(
        cookies: List<PassCookie>,
        browserOverride: String?,
        adBlockEnabled: Boolean,
        isPremiumAccount: Boolean = false,
    ): Boolean = lock.withLock {
        if (closed.get()) return@withLock false
        latestCookies = DesktopSessionCookieVault.sanitizeCookies(cookies)
        if (_tvPlayer.value?.ready?.value == true && activeProcess?.isAlive == true) {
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

        val browser = withContext(Dispatchers.IO) { browserFinder(browserOverride) }
        if (browser == null) {
            _status.value = DesktopSlimChromiumStatus(
                enabled = true,
                lastError = "No Chromium browser (Chrome, Edge, Brave, or Chromium) found on this machine.",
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
            val port = withContext(Dispatchers.IO) {
                prepareProfileDirectory(profileDir)
                allocateLoopbackPort()
            }
            val args = buildSlimCommand(
                browser = browser,
                profileDir = profileDir,
                port = port,
                useHiddenAppWindow = nativeWindowHidingSupported(),
            )
            val proc = withContext(Dispatchers.IO) {
                ProcessBuilder(args)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
            }
            activeProcess = proc
            runCatching { childLifecycleBinder(proc.pid()) }

            if (nativeWindowHidingSupported()) {
                hostScope.launch(Dispatchers.IO) { hideBrowserWindow(proc.pid()) }
            }

            val cdpUrl = loopbackUri(port).toString()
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
        terminateProcess(activeProcess)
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
        val proc = activeProcess
        activeProcess = null
        if (proc != null) {
            withContext(Dispatchers.IO) { terminateProcess(proc) }
        }
        if (clearProfileCookies) {
            withContext(Dispatchers.IO) { runCatching { profileDir.deleteRecursively() } }
        }
    }

    private suspend fun waitForCdpEndpoint(port: Int, proc: Process): Boolean {
        val deadline = System.currentTimeMillis() + CDP_READY_TIMEOUT_MS
        val url = loopbackUri(port, "/json/version").toString()
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            val ok = withContext(Dispatchers.IO) {
                try {
                    httpClient.newCall(Request.Builder().url(url).get().build()).execute().use { it.isSuccessful }
                } catch (_: Exception) {
                    false
                }
            }
            if (ok) return true
            delay(CDP_POLL_INTERVAL_MS)
        }
        return false
    }

    private suspend fun hideBrowserWindow(pid: Long) {
        for (attempt in 0 until HIDE_ATTEMPTS) {
            if (windowVisibilityController(pid, false)) return
            delay(HIDE_DELAY_MS)
        }
    }

    companion object {
        private const val TAG = "SpotifyTvChromiumAudio"
        private const val SPOTIFY_COOKIE_DOMAIN = ".spotify.com"
        private const val CDP_READY_TIMEOUT_MS = 18_000L
        private const val TV_BOOT_TIMEOUT_MS = 18_000L
        private const val HARMONY_READY_TIMEOUT_MS = 15_000L
        private const val CDP_POLL_INTERVAL_MS = 150L
        private const val HIDE_ATTEMPTS = 8
        private const val HIDE_DELAY_MS = 120L
        private const val PROCESS_GRACE_MS = 1_500L
        private const val DISK_CACHE_BYTES = 8_388_608
        private const val MEDIA_CACHE_BYTES = 16_777_216
        private const val V8_MAX_OLD_SPACE_MB = 96

        private const val DISABLED_FEATURES =
            "SpareRendererForSitePerProcess,BackForwardCache,OptimizationGuideModelDownloading," +
                "OptimizationHintsFetching,MediaRouter,DialMediaRouteProvider,Translate," +
                "InterestFeedContentSuggestions,CalculateNativeWinOcclusion," +
                "HeavyAdIntervention,AutofillServerCommunication," +
                "CertificateTransparencyComponentUpdater,HardwareMediaKeyHandling"

        private val TRANSIENT_CACHE_DIRS = listOf(
            "Crashpad", "BrowserMetrics", "GrShaderCache", "ShaderCache",
            "GPUCache", "Default/GPUCache", "Default/Code Cache",
        )
        private val LOCK_FILES = listOf("SingletonLock", "SingletonSocket", "SingletonCookie", "lockfile")

        internal fun buildSlimCommand(
            browser: DesktopBrowserInfo,
            profileDir: File,
            port: Int,
            useHiddenAppWindow: Boolean,
        ): List<String> {
            val args = ArrayList<String>(36)
            args += browser.executablePath
            args += "--user-data-dir=${profileDir.absolutePath}"
            args += "--remote-debugging-port=$port"
            args += "--no-first-run"
            args += "--no-default-browser-check"
            args += "--disable-gpu"
            args += "--disable-gpu-shader-disk-cache"
            args += "--aggressive-cache-discard"
            args += "--wm-window-animations-disabled"
            args += "--animation-duration-scale=0"
            args += "--disable-extensions"
            args += "--disable-component-extensions-with-background-pages"
            args += "--disable-default-apps"
            args += "--disable-sync"
            args += "--disable-background-networking"
            args += "--disable-domain-reliability"
            args += "--disable-client-side-phishing-detection"
            args += "--disable-breakpad"
            args += "--disable-crash-reporter"
            args += "--no-pings"
            args += "--disable-notifications"
            args += "--disable-speech-api"
            args += "--disable-plugins-discovery"
            args += "--disable-features=$DISABLED_FEATURES"
            args += "--renderer-process-limit=1"
            args += "--disk-cache-size=$DISK_CACHE_BYTES"
            args += "--media-cache-size=$MEDIA_CACHE_BYTES"
            args += "--js-flags=--max-old-space-size=$V8_MAX_OLD_SPACE_MB"
            args += "--blink-settings=imagesEnabled=false"
            args += "--disable-background-timer-throttling"
            args += "--autoplay-policy=no-user-gesture-required"
            args += "--disable-backgrounding-occluded-windows"
            args += "--disable-renderer-backgrounding"
            args += "--disable-blink-features=AutomationControlled"
            // Never pass --mute-audio=false; Chromium treats presence of mute-audio as muted.
            if (useHiddenAppWindow) {
                args += "--window-position=-32000,-32000"
                args += "--window-size=320,180"
                args += "--app=about:blank"
            } else {
                args += "--headless=new"
                args += "about:blank"
            }
            return args
        }

        private fun prepareProfileDirectory(dir: File) {
            if (!dir.exists()) dir.mkdirs()
            for (rel in TRANSIENT_CACHE_DIRS) {
                val target = File(dir, rel)
                if (target.exists()) runCatching { target.deleteRecursively() }
            }
            for (lock in LOCK_FILES) {
                runCatching { Files.deleteIfExists(File(dir, lock).toPath()) }
            }
        }

        private fun allocateLoopbackPort(): Int =
            ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { sock ->
                sock.reuseAddress = true
                sock.localPort
            }

        private fun loopbackUri(port: Int, path: String? = null): URI =
            URI("http", null, InetAddress.getLoopbackAddress().hostAddress, port, path, null, null)

        private fun terminateProcess(proc: Process?) {
            if (proc == null || !proc.isAlive) return
            runCatching { proc.descendants().forEach { it.destroy() } }
            runCatching { proc.destroy() }
            val exited = try {
                proc.waitFor(PROCESS_GRACE_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            if (!exited && proc.isAlive) {
                runCatching { proc.descendants().forEach { it.destroyForcibly() } }
                runCatching { proc.destroyForcibly() }
            }
        }
    }
}
