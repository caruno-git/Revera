/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.host.cdp.BiDiHost
import app.myspoti.host.cdp.BrowserControlHost
import app.myspoti.host.cdp.CdpBrowser
import app.myspoti.host.cdp.CdpHost
import app.myspoti.pass.PassCookie
import app.myspoti.spotify.AccountPlan
import app.myspoti.spotify.bridge.AdBlock
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.Locale

internal data class LaunchedTvWorker(
    val browser: DesktopBrowserInfo,
    val profileDir: File,
    val port: Int,
    val process: Process,
    val cdpUrl: String,
    val cdpHost: BrowserControlHost,
    val workerJob: CompletableJob,
    val player: DesktopSpotifyTvPlayer,
    val isFirefox: Boolean = false,
)

internal sealed interface TvAuthAttemptResult {
    data object Authenticated : TvAuthAttemptResult
    data object PairingRequired : TvAuthAttemptResult
    data class TransientFailure(val message: String) : TvAuthAttemptResult
}

/**
 * Handles process spawning, CDP readiness probing, TV app bootstrap, credential injection, and
 * teardown for [DesktopSlimChromiumAudioHost].
 */
internal class DesktopSlimChromiumLauncher(
    private val paths: DesktopPaths,
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val debugMonitor: DesktopDebugMonitorImpl?,
    private val browserFinder: (String?) -> DesktopBrowserInfo?,
    private val runtimeProvisioner: DesktopSlimRuntimeProvisioner?,
    private val widevineProvisioner: DesktopSlimWidevineProvisioner = DesktopSlimWidevineProvisioner(
        httpClient = httpClient,
        runtimeRoot = File(paths.dataDir, "runtime"),
        logger = logger,
    ),
    private val childLifecycleBinder: (Long) -> Boolean,
    private val tvAuth: DesktopSpotifyTvAuth,
    private val directTokenProvider: SpotifyDirectTokenProvider,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    suspend fun resolveOrProvisionBrowser(
        browserOverride: String?,
        onDownloadingStart: () -> Unit,
        onDownloadProgress: (Int) -> Unit,
    ): DesktopBrowserInfo? {
        val discovered = withContext(Dispatchers.IO) { browserFinder(browserOverride) }
        if (discovered != null || runtimeProvisioner == null) return discovered
        onDownloadingStart()
        return runtimeProvisioner.ensureInstalled(onDownloadProgress)
    }

    suspend fun launchWorker(
        browser: DesktopBrowserInfo,
        cookies: List<PassCookie>,
        adBlockEnabled: Boolean,
        isPremiumAccount: Boolean,
        hostScope: CoroutineScope,
        hostJob: Job,
        tokenProvider: suspend (forceRefresh: Boolean) -> Pair<String, Long>,
    ): LaunchedTvWorker {
        val isFirefox = browser.kind == DesktopBrowserKind.FIREFOX
        val targetProfileDir = File(
            paths.browserProfileDir,
            "slim-spotify-tv-${browser.kind.name.lowercase(Locale.ROOT)}",
        )
        val port = withContext(Dispatchers.IO) {
            DesktopSlimChromiumProcess.prepareProfileDirectory(targetProfileDir, isFirefox = isFirefox)
            DesktopSlimChromiumProcess.allocateLoopbackPort()
        }
        val widevineStaged = widevineProvisioner.ensureWidevineInProfile(targetProfileDir, browser)
        if (!widevineStaged) {
            logger.warn(TAG, "Widevine CDM could not be pre-staged for ${browser.name}; Harmony DRM may fail")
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
        runCatching { childLifecycleBinder(proc.pid()) }

        var cdpHost: BrowserControlHost? = null
        var workerJob: CompletableJob? = null
        try {
            if (!waitForDebugEndpoint(port, proc, isFirefox)) {
                val protoName = if (isFirefox) "WebDriver BiDi" else "CDP"
                throw IOException("${browser.name} did not expose $protoName debugging port within ${CDP_READY_TIMEOUT_MS / 1000}s")
            }

            AccountPlan.set(isPremiumAccount)
            val blockAds = adBlockEnabled && !isPremiumAccount
            AdBlock.setActive(blockAds)

            var playerRef: DesktopSpotifyTvPlayer? = null
            val adBlockedCb: (String) -> Unit = { url ->
                debugMonitor?.recordEvent(
                    kind = DesktopDebugEventKind.ADBLOCK,
                    status = DesktopDebugEventStatus.OK,
                    source = "SpotifyTvAdBlock",
                    summary = "Blocked ${DesktopDebugMonitorImpl.sanitizeUrl(url)}",
                    detail = "BlockedByClient",
                )
            }
            val netRespCb: (String, Int) -> Unit = { url, status ->
                playerRef?.onNetworkResponse(url, status)
            }
            val connectedHost: BrowserControlHost = if (isFirefox) {
                BiDiHost.connect(
                    bidiBaseUrl = cdpUrl,
                    http = httpClient,
                    onAdBlocked = adBlockedCb,
                    initialUrl = DesktopSpotifyTvBridgeScript.SPOTIFY_TV_URL,
                    additionalDocumentStartScript = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT,
                    onNetworkResponse = netRespCb,
                )
            } else {
                CdpHost.connect(
                    cdpUrl = cdpUrl,
                    http = httpClient,
                    onAdBlocked = adBlockedCb,
                    initialUrl = DesktopSpotifyTvBridgeScript.SPOTIFY_TV_URL,
                    additionalDocumentStartScript = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT,
                    onNetworkResponse = netRespCb,
                )
            }
            cdpHost = connectedHost
            connectedHost.setLowPowerMode(true)
            connectedHost.setAdBlockEnabled(blockAds)
            if (cookies.isNotEmpty()) {
                try {
                    connectedHost.setCookies(cookies.map { it.name to it.value }, SPOTIFY_COOKIE_DOMAIN)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Cookies are best-effort; TV OAuth token injection still succeeds independently.
                }
            }

            val job = SupervisorJob(hostJob)
            workerJob = job
            val workerScope = CoroutineScope(hostScope.coroutineContext + job)
            val player = DesktopSpotifyTvPlayer(
                cdpHost = connectedHost,
                scope = workerScope,
                logger = logger,
                tokenProvider = tokenProvider,
            )
            playerRef = player
            val booted = withTimeoutOrNull(TV_BOOT_TIMEOUT_MS) {
                player.awaitBooted()
                true
            } == true
            if (!booted) {
                throw IOException("Spotify TV app (${browser.name}) did not finish booting in time")
            }
            if (DesktopSlimWidevineProvisioner.needsComponentWidevine(browser)) {
                ensureComponentWidevineReady(player, browser)
            }
            return LaunchedTvWorker(
                browser = browser,
                profileDir = targetProfileDir,
                port = port,
                process = proc,
                cdpUrl = cdpUrl,
                cdpHost = connectedHost,
                workerJob = job,
                player = player,
                isFirefox = isFirefox,
            )
        } catch (e: CancellationException) {
            teardownResources(
                cdpHost = cdpHost,
                workerJob = workerJob,
                cdpUrl = cdpUrl,
                process = proc,
                profileDir = targetProfileDir,
                clearProfileCookies = false,
                isFirefox = isFirefox,
            )
            throw e
        } catch (e: Exception) {
            teardownResources(
                cdpHost = cdpHost,
                workerJob = workerJob,
                cdpUrl = cdpUrl,
                process = proc,
                profileDir = targetProfileDir,
                clearProfileCookies = false,
                isFirefox = isFirefox,
            )
            throw e
        }
    }

    suspend fun tryAuthenticateTvPlayer(
        player: DesktopSpotifyTvPlayer,
        cookies: List<PassCookie>,
    ): TvAuthAttemptResult = tryAuthenticateTvPlayer(
        cookies = cookies,
        loginWithTokens = player::loginWithTokens,
    )

    internal suspend fun tryAuthenticateTvPlayer(
        cookies: List<PassCookie>,
        loginWithTokens: suspend (accessToken: String, expiresInSec: Int, refreshToken: String?) -> String,
    ): TvAuthAttemptResult {
        var tvTransientError: String? = null
        val tvTokens = try {
            tvAuth.getValidTokenSet(forceRefresh = false, minValidityMs = INITIAL_HANDOFF_MIN_VALIDITY_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SpotifyTvAuthException) {
            if (!e.isInvalidGrant) {
                tvTransientError = e.message ?: "Spotify TV token refresh temporarily unavailable"
            }
            logger.warn(TAG, "Spotify TV token lookup failed during worker auth: ${e.message}")
            null
        } catch (e: Exception) {
            tvTransientError = e.message ?: "Spotify TV token lookup temporarily unavailable"
            logger.warn(TAG, "Spotify TV token lookup failed during worker auth: ${e.message}")
            null
        }
        if (tvTokens != null) {
            if (loginTvWithProvider(tvTokens, loginWithTokens)) {
                return TvAuthAttemptResult.Authenticated
            }
            val forced = try {
                tvAuth.getValidTokenSet(forceRefresh = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpotifyTvAuthException) {
                if (!e.isInvalidGrant) {
                    tvTransientError = e.message ?: "Spotify TV token refresh temporarily unavailable"
                }
                null
            } catch (e: Exception) {
                tvTransientError = e.message ?: "Spotify TV token refresh temporarily unavailable"
                null
            }
            if (forced != null && loginTvWithProvider(forced, loginWithTokens)) {
                return TvAuthAttemptResult.Authenticated
            }
        }
        if (cookies.any { it.name == "sp_dc" && it.value.isNotBlank() }) {
            val direct = try {
                directTokenProvider.fetchToken(cookies)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Direct sp_dc token fetch for Spotify TV failed: ${e.message}")
                null
            }
            if (direct != null && !direct.isAnonymous && direct.accessToken.isNotBlank()) {
                val expiresIn = ((direct.expiresAtMs - clockMs()) / 1_000L).toInt().coerceAtLeast(300)
                val ok = try {
                    loginWithTokens(direct.accessToken, expiresIn, null)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (err: Exception) {
                    logger.debug(TAG, "Direct sp_dc token login into Spotify TV rejected: ${err.message}")
                    false
                }
                if (ok) return TvAuthAttemptResult.Authenticated
            }
        }
        val hasSavedRefresh = !withContext(Dispatchers.IO) { tvAuth.loadRefreshToken() }.isNullOrBlank()
        val transientMsg = tvTransientError
        if (transientMsg != null && hasSavedRefresh) {
            return TvAuthAttemptResult.TransientFailure(transientMsg)
        }
        return TvAuthAttemptResult.PairingRequired
    }

    suspend fun provideFreshAccessToken(
        cookies: List<PassCookie>,
        forceRefresh: Boolean = false,
    ): Pair<String, Long> {
        var tvError: Exception? = null
        val tvToken = try {
            tvAuth.getValidAccessToken(
                forceRefresh = forceRefresh,
                minValidityMs = PROVIDER_MIN_VALIDITY_MS,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            tvError = e
            logger.debug(TAG, "Spotify TV host token provider failed (forceRefresh=$forceRefresh): ${e.message}")
            null
        }
        if (tvToken != null) {
            return tvToken
        }
        if (cookies.any { it.name == "sp_dc" && it.value.isNotBlank() }) {
            val direct = directTokenProvider.fetchToken(cookies)
            if (!direct.isAnonymous && direct.accessToken.isNotBlank()) {
                return direct.accessToken to direct.expiresAtMs
            }
        }
        if (tvError != null) throw tvError
        throw IOException("No valid Spotify credentials available for Spotify TV token request")
    }

    private suspend fun loginTvWithProvider(
        tokens: SpotifyTvTokenSet,
        loginWithTokens: suspend (accessToken: String, expiresInSec: Int, refreshToken: String?) -> String,
    ): Boolean = try {
        // Never hand refresh_token into Chromium: Java exclusively owns spotify-tv-session.json
        // so the TV app refreshes through requestHostToken instead of rotating tokens on its own.
        loginWithTokens(tokens.accessToken, tokens.expiresInSec, null)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "Spotify TV player token login failed: ${e.message}")
        false
    }

    suspend fun teardownResources(
        cdpHost: BrowserControlHost?,
        workerJob: Job?,
        cdpUrl: String?,
        process: Process?,
        profileDir: File,
        clearProfileCookies: Boolean,
        isFirefox: Boolean = false,
    ) {
        if (clearProfileCookies && cdpHost != null) {
            try {
                cdpHost.clearBrowserCookies()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort browser cookie wipe before shutdown.
            }
        }
        if (clearProfileCookies) {
            withContext(Dispatchers.IO) { tvAuth.clearRefreshToken() }
        }
        workerJob?.cancel()
        runCatching { cdpHost?.close() }
        if (!cdpUrl.isNullOrBlank()) {
            try {
                if (isFirefox) {
                    withContext(Dispatchers.IO) { BiDiHost.closeBrowserBlocking(cdpUrl, httpClient) }
                } else {
                    CdpBrowser.closeBrowser(cdpUrl)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Browser process may have already exited.
            }
        }
        if (process != null) {
            withContext(Dispatchers.IO) { DesktopSlimChromiumProcess.terminateProcess(process) }
        }
        if (clearProfileCookies) {
            withContext(Dispatchers.IO) {
                runCatching { profileDir.deleteRecursively() }
                runCatching { File(paths.browserProfileDir, "slim-spotify-tv").deleteRecursively() }
            }
        }
    }

    suspend fun isCdpEndpointAlive(cdpUrl: String?, isFirefox: Boolean = false): Boolean {
        if (cdpUrl.isNullOrBlank()) return false
        val probeUrl = if (isFirefox) "$cdpUrl/" else "$cdpUrl/json/version"
        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(Request.Builder().url(probeUrl).get().build()).execute().use {
                    if (isFirefox) it.code in 100..599 else it.isSuccessful
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private suspend fun ensureComponentWidevineReady(
        player: DesktopSpotifyTvPlayer,
        browser: DesktopBrowserInfo,
    ) {
        val firstProbe = player.probeWidevineStatus()
        if (firstProbe == "ok") return
        val deadline = clockMs() + WIDEVINE_REGISTER_WAIT_MS
        var lastProbe = firstProbe
        while (clockMs() < deadline) {
            delay(WIDEVINE_POLL_INTERVAL_MS)
            lastProbe = player.probeWidevineStatus()
            if (lastProbe == "ok") {
                logger.info(TAG, "Widevine CDM registered after initial boot in ${browser.name}; reloading Spotify TV")
                val rebooted = withTimeoutOrNull(TV_BOOT_TIMEOUT_MS) {
                    player.reloadAndAwaitBooted()
                    true
                } == true
                if (!rebooted) {
                    logger.warn(TAG, "Spotify TV reload after Widevine registration timed out (${browser.name})")
                }
                return
            }
        }
        logger.warn(TAG, "Widevine EME still unavailable in ${browser.name} after waiting: $lastProbe")
    }

    private suspend fun waitForDebugEndpoint(port: Int, proc: Process, isFirefox: Boolean): Boolean {
        val path = if (isFirefox) "/" else "/json/version"
        val url = DesktopSlimChromiumProcess.loopbackUri(port, path).toString()
        return awaitCdpEndpoint(
            probe = {
                withContext(Dispatchers.IO) {
                    try {
                        httpClient.newCall(Request.Builder().url(url).get().build()).execute().use {
                            if (isFirefox) it.code in 100..599 else it.isSuccessful
                        }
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
        private const val TAG = "SpotifyTvChromiumAudio"
        private const val SPOTIFY_COOKIE_DOMAIN = ".spotify.com"
        private const val INITIAL_HANDOFF_MIN_VALIDITY_MS = 180_000L
        private const val PROVIDER_MIN_VALIDITY_MS = 300_000L
        internal const val CDP_READY_TIMEOUT_MS = 18_000L
        private const val TV_BOOT_TIMEOUT_MS = 18_000L
        private const val WIDEVINE_REGISTER_WAIT_MS = 3_500L
        private const val WIDEVINE_POLL_INTERVAL_MS = 200L
        internal const val CDP_POLL_INTERVAL_MS = 150L
        internal const val LAUNCHER_HANDOFF_GRACE_MS = 10_000L
        internal const val NONZERO_EXIT_GRACE_MS = 2_500L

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
    }
}
