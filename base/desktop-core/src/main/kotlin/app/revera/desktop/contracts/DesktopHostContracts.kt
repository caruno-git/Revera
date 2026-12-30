/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

enum class DesktopBrowserKind(val displayName: String) {
    EMBEDDED("Built-in Engine"),
    EDGE("Microsoft Edge"),
    BRAVE("Brave"),
    CHROME("Google Chrome"),
    CHROMIUM("Chromium"),
    FIREFOX("Mozilla Firefox"),
    CUSTOM("Custom Browser"),
}

data class DesktopBrowserInfo(
    val kind: DesktopBrowserKind,
    val name: String,
    val executablePath: String,
    val version: String? = null,
)

sealed interface DesktopAuthState {
    data object SignedOut : DesktopAuthState

    data class LaunchingBrowser(
        val mode: DesktopAccountMode,
        val browserName: String,
        val message: String,
    ) : DesktopAuthState

    data class AwaitingLogin(
        val mode: DesktopAccountMode,
        val browserName: String,
        val loginUrl: String,
    ) : DesktopAuthState

    data class AwaitingPassQr(
        val inviteUri: String,
        val deviceName: String,
        val hostAddress: String,
    ) : DesktopAuthState

    data class AwaitingSpotifyTvPair(
        val userCode: String,
        val verificationUrl: String,
        val forFreeTvPlayback: Boolean = true,
    ) : DesktopAuthState

    data class AwaitingSpotifyDesktopAuth(
        val authUrl: String,
    ) : DesktopAuthState

    data class Connected(
        val mode: DesktopAccountMode,
        val accountName: String,
        val accountHandle: String,
        val avatarUrl: String? = null,
        val isPremium: Boolean = false,
        val accountUri: String? = null,
    ) : DesktopAuthState {
        fun resolvedUserUri(): String? {
            val direct = accountUri?.trim().orEmpty()
            if (direct.isNotEmpty()) return direct
            if (mode != DesktopAccountMode.SPOTIFY) return null
            val handle = accountHandle.trim()
            if (handle.isEmpty() || handle.equals("spotify", ignoreCase = true)) return null
            return if (handle.startsWith("spotify:user:")) handle else "spotify:user:$handle"
        }
    }

    data class Error(
        val mode: DesktopAccountMode,
        val message: String,
        val recoverable: Boolean = true,
    ) : DesktopAuthState
}

data class DesktopLicenceGuardSnapshot(
    val stormActive: Boolean = false,
    val holdRemainingMs: Long = 0L,
    val failureCount: Int = 0,
    val lastFailureReason: String? = null,
)

data class DesktopListenSyncSnapshot(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val provider: String = "",
    val activeUri: String? = null,
    val note: String? = null,
    val licenceGuard: DesktopLicenceGuardSnapshot = DesktopLicenceGuardSnapshot(),
)

data class DesktopLibrespotStatus(
    val nativeAvailable: Boolean = false,
    val connected: Boolean = false,
    val premium: Boolean = false,
    val username: String = "",
    val hasSavedCredentials: Boolean = false,
    val authorizing: Boolean = false,
    val lastError: String? = null,
) {
    val isPremiumReady: Boolean
        get() = nativeAvailable && connected && premium
}

data class DesktopSlimChromiumStatus(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val ready: Boolean = false,
    val starting: Boolean = false,
    val browserName: String = "",
    val pairingRequired: Boolean = false,
    val pairingCode: String? = null,
    val pairingUrl: String? = null,
    val lastError: String? = null,
    val downloadingRuntime: Boolean = false,
    val downloadProgressPercent: Int = 0,
)

interface DesktopAuthSession : Closeable {
    val state: StateFlow<DesktopAuthState>
    val accountMode: StateFlow<DesktopAccountMode>
    val spotifyApi: StateFlow<SpotifyApi?>
    val ytmAccount: StateFlow<YtmAccount?>
    val listenSyncStatus: StateFlow<DesktopListenSyncSnapshot>
    val detectedBrowsers: StateFlow<List<DesktopBrowserInfo>>
    val librespotStatus: StateFlow<DesktopLibrespotStatus>
        get() = MutableStateFlow(DesktopLibrespotStatus())
    val slimChromiumStatus: StateFlow<DesktopSlimChromiumStatus>
        get() = MutableStateFlow(DesktopSlimChromiumStatus())

    suspend fun discoverBrowsers(): List<DesktopBrowserInfo>

    suspend fun signInSpotify(interactive: Boolean = true, freshLogin: Boolean = false): DesktopAuthState

    suspend fun signInSpotifyTv(freshLogin: Boolean = false, enableTvPlayback: Boolean = true): DesktopAuthState =
        signInSpotify(interactive = true, freshLogin = freshLogin)

    suspend fun cancelSpotifyTvSignIn() {}

    suspend fun signInSpotifyDesktop(freshLogin: Boolean = false): DesktopAuthState =
        signInSpotify(interactive = true, freshLogin = freshLogin)

    suspend fun cancelSpotifyDesktopSignIn() {}

    suspend fun signInYouTubeMusic(interactive: Boolean = true, freshLogin: Boolean = false): DesktopAuthState

    suspend fun useNoAccountMode(): DesktopAuthState

    suspend fun startPassQrReceive(deviceName: String): String

    suspend fun cancelPassQrReceive()

    fun openSystemBrowserSpotifyLogin(): Boolean = false

    fun openSystemBrowserYtmLogin(): Boolean = false

    suspend fun startBrowserSessionHelper(): String = ""

    suspend fun startBrowserSessionHelper(mode: DesktopAccountMode): String = startBrowserSessionHelper()

    suspend fun stopBrowserSessionHelper() {}

    suspend fun importSpotifySessionCookies(rawInput: String): DesktopAuthState = state.value

    suspend fun importYouTubeMusicSessionCookies(rawInput: String): DesktopAuthState = state.value

    suspend fun applySpotifyPlaybackRate(speed: Float, preservesPitch: Boolean) {}

    suspend fun authorizeLibrespot(): DesktopLibrespotStatus = librespotStatus.value

    suspend fun cancelLibrespotAuth() {}

    suspend fun disconnectLibrespot(clearSaved: Boolean = true) {}

    suspend fun startSpotifyTvPairing(): DesktopSlimChromiumStatus = slimChromiumStatus.value

    suspend fun retrySpotifyTvAudio(): DesktopSlimChromiumStatus = slimChromiumStatus.value

    suspend fun cancelSpotifyTvPairing() {}

    suspend fun reconnect(): DesktopAuthState

    suspend fun signOut()
}
