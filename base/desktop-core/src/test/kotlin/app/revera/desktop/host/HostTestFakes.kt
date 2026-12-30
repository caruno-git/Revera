/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.NowPlaying
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.SyncTrack
import app.myspoti.pass.PassCookie
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.bridge.BridgeHost
import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal class RecordingDesktopLogger : DesktopLogger {
    private val _entries = MutableStateFlow<List<DesktopLogEntry>>(emptyList())
    override val entries: StateFlow<List<DesktopLogEntry>> = _entries.asStateFlow()

    override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) {
        val fullMessage = if (throwable != null) "$message (${throwable.message})" else message
        _entries.value = _entries.value + DesktopLogEntry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = fullMessage,
        )
    }

    override suspend fun exportDiagnostics(destination: File): File {
        destination.parentFile?.mkdirs()
        destination.writeText(_entries.value.joinToString("\n") { "${it.level} ${it.tag}: ${it.message}" })
        return destination
    }
}

internal class InMemorySettingsStore(
    initial: DesktopSettings = DesktopSettings(),
) : DesktopSettingsStore {
    private val _settings = MutableStateFlow(initial)
    override val settings: StateFlow<DesktopSettings> = _settings.asStateFlow()

    override fun current(): DesktopSettings = _settings.value

    override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
        val updated = transform(_settings.value)
        _settings.value = updated
        return updated
    }

    override suspend fun reload(): DesktopSettings = _settings.value

    override suspend fun reset(): DesktopSettings {
        val defaults = DesktopSettings()
        _settings.value = defaults
        return defaults
    }
}

internal class FakeBridgeHost : BridgeHost {
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 32)
    override val messages: Flow<String> = _messages
    val evaluatedScripts = ArrayList<String>()

    override suspend fun evaluate(script: String) {
        evaluatedScripts += script
        _messages.tryEmit("""{"type":"ready"}""")
    }

    fun emitMessage(json: String) {
        _messages.tryEmit(json)
    }
}

internal class FakePageHost(
    initialCookieHeader: String? = null,
) : PageHost, SessionCookies {
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 32)
    private val _loads = MutableSharedFlow<String>(extraBufferCapacity = 16)
    override val messages: Flow<String> = _messages
    override val loads: Flow<String> = _loads

    @Volatile
    var cookieHeader: String? = initialCookieHeader
    val navigatedUrls = ArrayList<String>()
    var cleared = false
        private set

    override suspend fun evaluate(script: String) = Unit

    override suspend fun navigate(url: String) {
        navigatedUrls += url
        _loads.tryEmit(url)
    }

    override suspend fun header(url: String): String? = cookieHeader

    override suspend fun clear() {
        cleared = true
        cookieHeader = null
    }
}

internal class FakeListenSyncHost(
    override var enabled: Boolean = true,
    override var dataSaver: Boolean = false,
) : ListenSyncHost {
    var currentLocal: LocalNow? = null
    override var localActive: Boolean = false
    override var routing: Boolean = false
    override var engineIntended: Boolean = false
    var syncRunningState: Boolean = false
    val loggedLines = ArrayList<String>()

    override fun local(): LocalNow? = currentLocal
    override fun queued(): List<SyncTrack> = emptyList()
    override fun pause() = Unit
    override fun resume() = Unit
    override fun seekTo(ms: Long) = Unit
    override fun next() = Unit
    override fun previous() = Unit
    override fun stop() = Unit
    override fun playRemotePick(item: NowPlaying, contextUri: String?, positionMs: Long) = Unit
    override fun playHereAgain() = Unit
    override fun syncRunning(on: Boolean) { syncRunningState = on }
    override fun log(line: String) { loggedLines += line }
}

internal fun createTestPaths(root: File): DesktopPaths = DesktopPaths(
    configDir = File(root, "config"),
    dataDir = File(root, "data"),
    cacheDir = File(root, "cache"),
    logsDir = File(root, "logs"),
    extensionsDir = File(root, "extensions"),
    downloadsDir = File(root, "downloads"),
    browserProfileDir = File(root, "browser-profile"),
    lyricsCacheDir = File(root, "lyrics-cache"),
    streamCacheDir = File(root, "stream-cache"),
)

internal class FakeDirectSpotifySession(
    scope: CoroutineScope,
    initialCookies: List<PassCookie>,
    private val connectedProfile: DesktopAuthState.Connected,
    private val validTokenPredicate: (List<PassCookie>) -> Boolean = { list ->
        list.any { it.name == "sp_dc" && it.value.isNotBlank() }
    },
) : DesktopSpotifySession {
    private val bridgeHost = FakeBridgeHost()
    override val api = SpotifyApi(bridgeHost, scope, OkHttpClient())
    val clearCookiesCount = AtomicInteger(0)
    val closedCount = AtomicInteger(0)
    private val currentCookies = CopyOnWriteArrayList<PassCookie>(initialCookies)

    override suspend fun applyCookies(cookies: List<PassCookie>) {
        currentCookies.clear()
        currentCookies.addAll(cookies)
    }

    override suspend fun clearCookies() {
        clearCookiesCount.incrementAndGet()
        currentCookies.clear()
    }

    override suspend fun exportCookies(): List<PassCookie> = currentCookies.toList()

    override suspend fun isSignedIn(): Boolean = validTokenPredicate(currentCookies)

    override suspend fun fetchConnectedProfile(): DesktopAuthState.Connected = connectedProfile

    override fun close() {
        closedCount.incrementAndGet()
    }
}

internal class FakeDirectYtmSession(
    initialCookies: List<PassCookie>,
    httpClient: OkHttpClient,
    scope: CoroutineScope,
    onClearPersisted: () -> Unit = {},
) : DesktopYtmSession {
    private val host = DirectYtmHost(initialCookies, onClearPersisted)
    override val account = YtmAccount(host, host, httpClient, scope)
    val clearedCount = AtomicInteger(0)
    val closedCount = AtomicInteger(0)

    override suspend fun applyCookies(cookies: List<PassCookie>) {
        host.setCookies(cookies)
        account.api.invalidateCookies()
    }

    override suspend fun exportCookies(): List<PassCookie> = host.exportCookies()

    override suspend fun refreshSignIn(): Boolean = account.refreshSignIn()

    override suspend fun clearCookies() {
        clearedCount.incrementAndGet()
        host.clear()
    }

    override suspend fun signOut() {
        clearedCount.incrementAndGet()
        account.signOut()
    }

    override fun close() {
        closedCount.incrementAndGet()
        host.close()
    }
}

internal class FakeDirectSessionConnector(
    private val spotifyFactory: (List<PassCookie>) -> DesktopSpotifySession = {
        throw IllegalStateException("Spotify connector was not expected in this test")
    },
    private val ytmFactory: (List<PassCookie>, () -> Unit) -> DesktopYtmSession = { _, _ ->
        throw IllegalStateException("YouTube Music connector was not expected in this test")
    },
) : DesktopDirectSessionConnector {
    val spotifyConnectCalls = CopyOnWriteArrayList<List<PassCookie>>()
    val ytmConnectCalls = CopyOnWriteArrayList<List<PassCookie>>()

    override suspend fun connectSpotify(
        cookies: List<PassCookie>,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
        tvAuth: DesktopSpotifyTvAuth?,
        initialTvToken: SpotifyTvTokenSet?,
        desktopAuth: DesktopSpotifyDesktopAuth?,
        initialDesktopToken: SpotifyDesktopTokenSet?,
    ): DesktopSpotifySession {
        spotifyConnectCalls += cookies
        return spotifyFactory(cookies)
    }

    override suspend fun connectYouTubeMusic(
        cookies: List<PassCookie>,
        httpClient: OkHttpClient,
        parentScope: CoroutineScope,
        onClearPersisted: () -> Unit,
    ): DesktopYtmSession {
        ytmConnectCalls += cookies
        return ytmFactory(cookies, onClearPersisted)
    }
}

internal fun createTestHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(2, TimeUnit.SECONDS)
    .readTimeout(2, TimeUnit.SECONDS)
    .build()

internal fun createTestSessionManager(
    paths: DesktopPaths,
    settingsStore: DesktopSettingsStore,
    logger: DesktopLogger,
    scope: CoroutineScope,
    httpClient: OkHttpClient,
    sessionConnector: DesktopDirectSessionConnector,
    onPassExtension: suspend (String, ByteArray) -> Unit = { _, _ -> },
    openedUrls: MutableList<String> = CopyOnWriteArrayList(),
    cookieVault: DesktopSessionCookieVault = DesktopSessionCookieVault(paths, logger),
): DesktopAuthSessionManager = DesktopAuthSessionManager(
    paths = paths,
    settingsStore = settingsStore,
    logger = logger,
    scope = scope,
    httpClient = httpClient,
    onPassExtension = onPassExtension,
    sessionConnector = sessionConnector,
    passHostAddressProvider = { "127.0.0.1" },
    openBrowserUrl = { url -> openedUrls += url; true },
    cookieVault = cookieVault,
)
