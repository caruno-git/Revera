/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.spotify.gql.HttpException
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.Locale

internal data class PreparedSpotifyCredentials(
    val cookies: List<PassCookie>,
    val desktopRefreshToken: String?,
    val tvRefreshToken: String?,
) {
    val hasCredentials: Boolean
        get() = cookies.any { it.name == "sp_dc" && it.value.isNotBlank() } ||
            !desktopRefreshToken.isNullOrBlank() ||
            !tvRefreshToken.isNullOrBlank()
}

/**
 * Provider-specific credential preparation, direct-HTTP session connect/probe, Spotify TV
 * device-code pairing, and expired-session fallback flows used by [DesktopAuthSessionManager].
 */
internal class DesktopAuthProviderFlows(
    private val settingsStore: DesktopSettingsStore,
    private val logger: DesktopLogger,
    private val sessionScope: CoroutineScope,
    private val httpClient: OkHttpClient,
    private val sessionConnector: DesktopDirectSessionConnector,
    private val openBrowserUrl: (String) -> Boolean,
    private val cookieVault: DesktopSessionCookieVault,
    private val spotifyTvAuth: DesktopSpotifyTvAuth,
    private val spotifyDesktopAuth: DesktopSpotifyDesktopAuth? = null,
    private val browserLoginServer: DesktopBrowserLoginServer,
    private val listenSyncBridge: DesktopListenSyncBridge,
    private val librespotService: DesktopLibrespotService?,
    private val slimChromiumHost: DesktopSlimChromiumAudioHost?,
    private val transientRetryDelayMs: Long = DEFAULT_TRANSIENT_RETRY_DELAY_MS,
) {
    suspend fun prepareSpotifyCredentials(fresh: Boolean): PreparedSpotifyCredentials {
        if (fresh) {
            clearSpotifyCredentials(pruneOverrides = false)
            return PreparedSpotifyCredentials(emptyList(), null, null)
        }
        val savedCookies = withContext(Dispatchers.IO) { cookieVault.loadSpotifyCookies() }
        val savedDesktopRefresh = withContext(Dispatchers.IO) { spotifyDesktopAuth?.loadRefreshToken() }
        val savedTvRefresh = withContext(Dispatchers.IO) { spotifyTvAuth.loadRefreshToken() }
        return PreparedSpotifyCredentials(savedCookies, savedDesktopRefresh, savedTvRefresh)
    }

    suspend fun prepareYtmCredentials(fresh: Boolean): List<PassCookie> {
        if (fresh) {
            withContext(Dispatchers.IO) { cookieVault.clearYtmCookies() }
            return emptyList()
        }
        return withContext(Dispatchers.IO) { cookieVault.loadYtmCookies() }
    }

    fun hasYtmAuthCookie(cookies: List<PassCookie>): Boolean = cookies.any {
        (it.name == "SAPISID" || it.name == "__Secure-3PAPISID") && it.value.isNotBlank()
    }

    suspend fun clearSpotifyCredentials(pruneOverrides: Boolean) {
        withContext(Dispatchers.IO) {
            cookieVault.clearSpotifyCookies()
            spotifyDesktopAuth?.clearRefreshToken()
            spotifyTvAuth.clearRefreshToken()
        }
        librespotService?.disconnect(clearSaved = true)
        slimChromiumHost?.stop(clearProfileCookies = true)
        if (pruneOverrides) {
            pruneSpotifySourceOverrides(settingsStore, includeSpotifyTv = true)
        }
    }

    suspend fun clearAllCredentialsAndSignOutSessions(
        activeYtm: DesktopYtmSession?,
        activeSpotify: DesktopSpotifySession?,
    ) {
        withContext(Dispatchers.IO) {
            cookieVault.clearSpotifyCookies()
            cookieVault.clearYtmCookies()
            spotifyDesktopAuth?.clearRefreshToken()
            spotifyTvAuth.clearRefreshToken()
        }
        if (activeYtm != null) {
            try {
                activeYtm.signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort remote YTM sign-out.
            }
        }
        if (activeSpotify != null) {
            try {
                activeSpotify.clearCookies()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort Spotify session cookie clear.
            }
        }
        librespotService?.disconnect(clearSaved = true)
        slimChromiumHost?.stop(clearProfileCookies = true)
    }

    suspend fun connectAndProbeSpotify(
        cookies: List<PassCookie>,
        interactive: Boolean,
        onSessionCreated: (DesktopSpotifySession) -> Unit,
        onCompleteConnected: suspend (DesktopSpotifySession) -> DesktopAuthState.Connected,
        onExpiredTeardown: (String) -> Unit,
        onState: (DesktopAuthState) -> Unit,
    ): DesktopAuthState {
        val hasSpDc = hasSpDcCookie(cookies)
        val hasDesktopRefresh = !withContext(Dispatchers.IO) { spotifyDesktopAuth?.loadRefreshToken() }.isNullOrBlank()
        val hasTvRefresh = !withContext(Dispatchers.IO) { spotifyTvAuth.loadRefreshToken() }.isNullOrBlank()

        var attempt = runSpotifyConnectAttempt(
            cookies = cookies,
            hasSpDc = hasSpDc,
            hasDesktopRefresh = hasDesktopRefresh,
            hasTvRefresh = hasTvRefresh,
            onSessionCreated = onSessionCreated,
            onExpiredTeardown = onExpiredTeardown,
        )
        if (attempt is SpotifyConnectAttempt.Connected) {
            return onCompleteConnected(attempt.session)
        }

        if (attempt is SpotifyConnectAttempt.TransientFailure) {
            logger.warn(TAG, "Transient Spotify connect failure (${attempt.reason}); retrying once")
            onExpiredTeardown("Retrying Spotify connect after transient error")
            if (transientRetryDelayMs > 0L) delay(transientRetryDelayMs)
            val retryHasDesktop = !withContext(Dispatchers.IO) { spotifyDesktopAuth?.loadRefreshToken() }.isNullOrBlank()
            val retryHasTv = !withContext(Dispatchers.IO) { spotifyTvAuth.loadRefreshToken() }.isNullOrBlank()
            attempt = runSpotifyConnectAttempt(
                cookies = cookies,
                hasSpDc = hasSpDc,
                hasDesktopRefresh = retryHasDesktop,
                hasTvRefresh = retryHasTv,
                onSessionCreated = onSessionCreated,
                onExpiredTeardown = onExpiredTeardown,
            )
        }

        return when (val finalAttempt = attempt) {
            is SpotifyConnectAttempt.Connected -> onCompleteConnected(finalAttempt.session)
            is SpotifyConnectAttempt.TransientFailure -> {
                onExpiredTeardown("Spotify temporarily unreachable: ${finalAttempt.reason}")
                DesktopAuthState.Error(
                    mode = DesktopAccountMode.SPOTIFY,
                    message = "Unable to reach Spotify right now (${finalAttempt.reason}). Your saved sign-in was preserved.",
                    recoverable = true,
                ).also(onState)
            }
            is SpotifyConnectAttempt.AuthRejected -> {
                onExpiredTeardown("Spotify session expired or invalid")
                awaitExpiredSessionFallback(
                    mode = DesktopAccountMode.SPOTIFY,
                    interactive = interactive,
                    fallbackUrl = DesktopBrowserSessionHelper.SPOTIFY_WEB_URL,
                ).also(onState)
            }
        }
    }

    suspend fun connectAndProbeYtm(
        cookies: List<PassCookie>,
        interactive: Boolean,
        onSessionCreated: (DesktopYtmSession) -> Unit,
        onCompleteConnected: suspend (DesktopYtmSession) -> DesktopAuthState.Connected,
        onExpiredTeardown: (String) -> Unit,
        onState: (DesktopAuthState) -> Unit,
    ): DesktopAuthState {
        val session = sessionConnector.connectYouTubeMusic(
            cookies = cookies,
            httpClient = httpClient,
            parentScope = sessionScope,
            onClearPersisted = { cookieVault.clearYtmCookies() },
        )
        onSessionCreated(session)
        return if (probeYtmSignedIn(session)) {
            onCompleteConnected(session)
        } else {
            onExpiredTeardown("YouTube Music session expired or invalid")
            awaitExpiredSessionFallback(
                mode = DesktopAccountMode.YTMUSIC,
                interactive = interactive,
                fallbackUrl = DesktopBrowserSessionHelper.YTM_WEB_URL,
            ).also(onState)
        }
    }

    suspend fun fetchSpotifyConnectedProfile(session: DesktopSpotifySession): DesktopAuthState.Connected {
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
            sessionScope.launch {
                try {
                    librespotService.tryConnectCached()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Cached Librespot reconnect is best-effort.
                }
            }
        } else if (!connected.isPremium) {
            pruneSpotifySourceOverrides(settingsStore, includeSpotifyTv = false)
        }
        logger.info(TAG, "Connected Spotify account '${connected.accountName}' directly over HTTPS (premium=${connected.isPremium})")
        return connected
    }

    fun bindYtmConnected(session: DesktopYtmSession): DesktopAuthState.Connected {
        listenSyncBridge.bindYouTubeMusic(session.account)
        logger.info(TAG, "Connected YouTube Music account directly over HTTPS")
        return ytmConnectedState()
    }

    suspend fun executeSpotifyTvSignIn(
        enableTvPlayback: Boolean,
        currentState: () -> DesktopAuthState,
        onState: (DesktopAuthState) -> Unit,
        onSessionCreated: (DesktopSpotifySession) -> Unit,
        onCompleteConnected: suspend (DesktopSpotifySession) -> DesktopAuthState.Connected,
    ): DesktopAuthState = try {
        val prompt = spotifyTvAuth.requestDeviceAuthorization()
        openBrowserUrl(prompt.verificationUrlComplete)
        onState(DesktopAuthState.AwaitingSpotifyTvPair(prompt.userCode, prompt.verificationUrlComplete, enableTvPlayback))
        val tokens = spotifyTvAuth.pollDeviceAuthorization(prompt)
        onState(DesktopAuthState.LaunchingBrowser(DesktopAccountMode.SPOTIFY, "Spotify TV", "Connecting Spotify account\u2026"))
        val session = sessionConnector.connectSpotify(emptyList(), httpClient, sessionScope, spotifyTvAuth, tokens)
        onSessionCreated(session)
        val connected = onCompleteConnected(session)
        if (!enableTvPlayback && connected.isPremium && librespotService != null) {
            sessionScope.launch {
                try {
                    librespotService.connectWithAccessToken(tokens.accessToken)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort Librespot token handoff after TV OAuth pairing.
                }
            }
        }
        connected
    } catch (e: CancellationException) {
        if (currentState() is DesktopAuthState.AwaitingSpotifyTvPair) {
            onState(DesktopAuthState.SignedOut)
        }
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "Spotify TV sign-in failed: ${e.message}", e)
        DesktopAuthState.Error(
            DesktopAccountMode.SPOTIFY,
            e.message?.ifBlank { null } ?: "Spotify TV sign-in failed",
            true,
        ).also(onState)
    }

    suspend fun executeSpotifyDesktopSignIn(
        currentState: () -> DesktopAuthState,
        onState: (DesktopAuthState) -> Unit,
        onSessionCreated: (DesktopSpotifySession) -> Unit,
        onCompleteConnected: suspend (DesktopSpotifySession) -> DesktopAuthState.Connected,
    ): DesktopAuthState = try {
        val desktopAuth = spotifyDesktopAuth ?: throw IllegalStateException("Spotify Desktop OAuth unavailable")
        val tokens = desktopAuth.authorizeInteractive { authUrl ->
            openBrowserUrl(authUrl)
            onState(DesktopAuthState.AwaitingSpotifyDesktopAuth(authUrl))
        }
        onState(DesktopAuthState.LaunchingBrowser(DesktopAccountMode.SPOTIFY, "Spotify Desktop", "Connecting Spotify account\u2026"))
        val session = sessionConnector.connectSpotify(
            cookies = emptyList(),
            httpClient = httpClient,
            parentScope = sessionScope,
            tvAuth = spotifyTvAuth,
            desktopAuth = desktopAuth,
            initialDesktopToken = tokens,
        )
        onSessionCreated(session)
        val connected = onCompleteConnected(session)
        if (connected.isPremium && librespotService != null) {
            sessionScope.launch {
                try {
                    librespotService.connectWithAccessToken(tokens.accessToken)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort Librespot handoff after Spotify Desktop OAuth sign-in.
                }
            }
        }
        connected
    } catch (e: CancellationException) {
        if (currentState() is DesktopAuthState.AwaitingSpotifyDesktopAuth) {
            onState(DesktopAuthState.SignedOut)
        }
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "Spotify Desktop sign-in failed: ${e.message}", e)
        DesktopAuthState.Error(
            DesktopAccountMode.SPOTIFY,
            e.message?.ifBlank { null } ?: "Spotify Desktop sign-in failed",
            true,
        ).also(onState)
    }

    private suspend fun runSpotifyConnectAttempt(
        cookies: List<PassCookie>,
        hasSpDc: Boolean,
        hasDesktopRefresh: Boolean,
        hasTvRefresh: Boolean,
        onSessionCreated: (DesktopSpotifySession) -> Unit,
        onExpiredTeardown: (String) -> Unit,
    ): SpotifyConnectAttempt {
        var lastTransient: SpotifyConnectAttempt.TransientFailure? = null
        var lastRejection: SpotifyConnectAttempt.AuthRejected? = null
        if (hasSpDc) {
            when (val cookieAttempt = attemptSpotifyCookieConnect(cookies, onSessionCreated)) {
                is SpotifyConnectAttempt.Connected -> return cookieAttempt
                is SpotifyConnectAttempt.TransientFailure -> lastTransient = cookieAttempt
                is SpotifyConnectAttempt.AuthRejected -> lastRejection = cookieAttempt
            }
            if (hasDesktopRefresh || hasTvRefresh) {
                onExpiredTeardown("Spotify sp_dc failed; falling back to saved OAuth credentials")
            }
        }
        if (hasDesktopRefresh) {
            when (val desktopAttempt = attemptSpotifyDesktopConnect(onSessionCreated)) {
                is SpotifyConnectAttempt.Connected -> return desktopAttempt
                is SpotifyConnectAttempt.TransientFailure -> lastTransient = lastTransient ?: desktopAttempt
                is SpotifyConnectAttempt.AuthRejected -> lastRejection = desktopAttempt
            }
            if (hasTvRefresh) {
                onExpiredTeardown("Spotify Desktop OAuth failed; falling back to saved Spotify TV credentials")
            }
        }
        if (hasTvRefresh) {
            when (val tvAttempt = attemptSpotifyTvConnect(onSessionCreated)) {
                is SpotifyConnectAttempt.Connected -> return tvAttempt
                is SpotifyConnectAttempt.TransientFailure -> lastTransient = lastTransient ?: tvAttempt
                is SpotifyConnectAttempt.AuthRejected -> lastRejection = tvAttempt
            }
        }
        return lastTransient ?: lastRejection ?: attemptSpotifyCookieConnect(cookies, onSessionCreated)
    }

    private suspend fun attemptSpotifyDesktopConnect(
        onSessionCreated: (DesktopSpotifySession) -> Unit,
    ): SpotifyConnectAttempt {
        val desktopAuth = spotifyDesktopAuth ?: return SpotifyConnectAttempt.AuthRejected("Spotify Desktop OAuth unavailable")
        val desktopToken = try {
            desktopAuth.getValidTokenSet(forceRefresh = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Spotify Desktop token lookup failed during connect: ${e.message}")
            return classifySpotifyConnectError(e, "Spotify Desktop token refresh failed")
        } ?: return SpotifyConnectAttempt.AuthRejected("No saved Spotify Desktop session")

        val session = try {
            sessionConnector.connectSpotify(
                cookies = emptyList(),
                httpClient = httpClient,
                parentScope = sessionScope,
                tvAuth = spotifyTvAuth,
                desktopAuth = desktopAuth,
                initialDesktopToken = desktopToken,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Spotify Desktop session connect failed: ${e.message}")
            return classifySpotifyConnectError(e, "Spotify Desktop session connect failed")
        }
        onSessionCreated(session)
        return probeSpotifySession(session)
    }

    private suspend fun attemptSpotifyCookieConnect(
        cookies: List<PassCookie>,
        onSessionCreated: (DesktopSpotifySession) -> Unit,
    ): SpotifyConnectAttempt {
        val session = try {
            sessionConnector.connectSpotify(
                cookies = cookies,
                httpClient = httpClient,
                parentScope = sessionScope,
                tvAuth = spotifyTvAuth,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Spotify cookie connect failed: ${e.message}")
            return classifySpotifyConnectError(e, "Spotify cookie connect failed")
        }
        onSessionCreated(session)
        return probeSpotifySession(session)
    }

    private suspend fun attemptSpotifyTvConnect(
        onSessionCreated: (DesktopSpotifySession) -> Unit,
    ): SpotifyConnectAttempt {
        val tvToken = try {
            spotifyTvAuth.getValidTokenSet(forceRefresh = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Spotify TV token lookup failed during connect: ${e.message}")
            return classifySpotifyConnectError(e, "Spotify TV token refresh failed")
        } ?: return SpotifyConnectAttempt.AuthRejected("No saved Spotify TV session")

        val session = try {
            sessionConnector.connectSpotify(
                cookies = emptyList(),
                httpClient = httpClient,
                parentScope = sessionScope,
                tvAuth = spotifyTvAuth,
                initialTvToken = tvToken,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Spotify TV session connect failed: ${e.message}")
            return classifySpotifyConnectError(e, "Spotify TV session connect failed")
        }
        onSessionCreated(session)
        return probeSpotifySession(session)
    }

    private suspend fun probeSpotifySession(session: DesktopSpotifySession): SpotifyConnectAttempt = try {
        if (session.isSignedIn()) {
            SpotifyConnectAttempt.Connected(session)
        } else {
            SpotifyConnectAttempt.AuthRejected("Spotify session expired or invalid")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "Spotify direct sign-in probe failed: ${e.message}")
        classifySpotifyConnectError(e, "Spotify sign-in probe failed")
    }

    private fun classifySpotifyConnectError(
        error: Exception,
        fallbackMessage: String,
    ): SpotifyConnectAttempt {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage
        return if (isDefinitiveSpotifyAuthRejection(error)) {
            SpotifyConnectAttempt.AuthRejected(detail)
        } else {
            SpotifyConnectAttempt.TransientFailure(detail)
        }
    }

    private fun hasSpDcCookie(cookies: List<PassCookie>): Boolean =
        cookies.any { it.name == "sp_dc" && it.value.isNotBlank() }

    private sealed interface SpotifyConnectAttempt {
        data class Connected(val session: DesktopSpotifySession) : SpotifyConnectAttempt
        data class AuthRejected(val reason: String) : SpotifyConnectAttempt
        data class TransientFailure(val reason: String) : SpotifyConnectAttempt
    }

    private suspend fun probeYtmSignedIn(session: DesktopYtmSession): Boolean = try {
        session.refreshSignIn()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "YouTube Music sign-in probe failed: ${e.message}")
        false
    }

    private suspend fun awaitExpiredSessionFallback(
        mode: DesktopAccountMode,
        interactive: Boolean,
        fallbackUrl: String,
    ): DesktopAuthState.AwaitingLogin {
        val loginUrl = if (interactive) {
            val helperUrl = withContext(Dispatchers.IO) { browserLoginServer.start(mode) }
            openBrowserUrl(helperUrl)
            helperUrl
        } else {
            fallbackUrl
        }
        return DesktopAuthState.AwaitingLogin(mode, DesktopAuthSessionManager.DIRECT_HTTP_LABEL, loginUrl)
    }

    companion object {
        private const val TAG = "AuthSessionManager"
        private const val DEFAULT_TRANSIENT_RETRY_DELAY_MS = 1_000L
        private val AUTH_HTTP_REJECT_REGEX = Regex("""\bhttp\s+(401|403)\b""")

        internal fun isDefinitiveSpotifyAuthRejection(error: Throwable): Boolean {
            var cur: Throwable? = error
            val visited = HashSet<Throwable>()
            while (cur != null && visited.add(cur)) {
                if (cur is SpotifyTvAuthException) {
                    return cur.isInvalidGrant
                }
                if (cur is SpotifyDesktopAuthException) {
                    return cur.isInvalidGrant
                }
                if (cur is HttpException) {
                    return cur.code == 401 || cur.code == 403
                }
                val msg = cur.message.orEmpty().lowercase(Locale.ROOT)
                if (msg.contains("invalid_grant") || msg.contains("invalid_token")) {
                    return true
                }
                if (AUTH_HTTP_REJECT_REGEX.containsMatchIn(msg)) {
                    return true
                }
                cur = cur.cause
            }
            return false
        }
    }
}
