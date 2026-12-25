/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.NowPlaying
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.SyncTrack
import app.myspoti.spotify.bridge.BridgeHost
import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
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

internal class FakeBrowserEnvironment(
    override val osName: String,
    override val pathSeparator: String = if (osName.lowercase().contains("win")) ";" else ":",
    private val envVars: Map<String, String> = emptyMap(),
    private val homeDir: String? = null,
    private val executablePaths: Set<String> = emptySet(),
    private val canonicalAliases: Map<String, String> = emptyMap(),
    private val versions: Map<String, String> = emptyMap(),
) : BrowserEnvironment {
    private val isWindows = osName.lowercase().contains("win")

    override fun env(name: String): String? {
        if (!isWindows) return envVars[name]
        return envVars.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    override fun userHome(): String? = homeDir

    override fun isExecutableFile(path: String): Boolean {
        if (!isWindows) return path in executablePaths
        return executablePaths.any { it.equals(path, ignoreCase = true) }
    }

    override fun canonicalPath(path: String): String {
        if (!isWindows) return canonicalAliases[path] ?: path
        return canonicalAliases.entries.firstOrNull { it.key.equals(path, ignoreCase = true) }?.value ?: path
    }

    override fun probeVersion(executablePath: String): String? = versions[executablePath]
}

internal class FakeBrowserProcessHandle(
    aliveInitially: Boolean = true,
    private val exitCodeWhenDead: Int = 0,
) : BrowserProcessHandle {
    private val alive = AtomicBoolean(aliveInitially)
    val terminateCalls = AtomicInteger(0)

    override val isAlive: Boolean
        get() = alive.get()

    override val exitCode: Int?
        get() = if (alive.get()) null else exitCodeWhenDead

    fun crash() {
        alive.set(false)
    }

    override fun terminate(graceMs: Long) {
        terminateCalls.incrementAndGet()
        alive.set(false)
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

    override suspend fun evaluate(script: String) {
        // Script evaluation recorded only when needed by tests.
    }

    override suspend fun navigate(url: String) {
        navigatedUrls += url
        _loads.tryEmit(url)
    }

    fun emitLoad(url: String) {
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

    override fun syncRunning(on: Boolean) {
        syncRunningState = on
    }

    override fun log(line: String) {
        loggedLines += line
    }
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
