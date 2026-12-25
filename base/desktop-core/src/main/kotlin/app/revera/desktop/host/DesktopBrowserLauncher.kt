/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.os.NativeDesktopWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class BrowserLaunchConfig(
    val browser: DesktopBrowserInfo,
    val profileDir: File,
    val startUrl: String,
    val headless: Boolean,
    val debuggingPort: Int? = null,
    val windowWidth: Int = DEFAULT_WINDOW_WIDTH,
    val windowHeight: Int = DEFAULT_WINDOW_HEIGHT,
    val readyTimeoutMs: Long = DEFAULT_READY_TIMEOUT_MS,
    val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
) {
    companion object {
        const val DEFAULT_WINDOW_WIDTH = 1100
        const val DEFAULT_WINDOW_HEIGHT = 760
        const val DEFAULT_READY_TIMEOUT_MS = 20_000L
        const val DEFAULT_POLL_INTERVAL_MS = 150L
    }
}

interface BrowserProcessHandle {
    val isAlive: Boolean
    val exitCode: Int?
    val pid: Long?
        get() = null

    fun terminate(graceMs: Long = DEFAULT_GRACE_MS)

    companion object {
        const val DEFAULT_GRACE_MS = 2_000L
    }
}

class JvmBrowserProcessHandle(
    private val process: Process,
) : BrowserProcessHandle {
    override val isAlive: Boolean
        get() = process.isAlive

    override val exitCode: Int?
        get() = if (process.isAlive) null else process.exitValue()

    override val pid: Long
        get() = process.pid()

    override fun terminate(graceMs: Long) {
        if (!process.isAlive) return
        process.descendants().forEach { child -> child.destroy() }
        process.destroy()
        val exited = try {
            process.waitFor(graceMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!exited && process.isAlive) {
            process.descendants().forEach { child -> child.destroyForcibly() }
            process.destroyForcibly()
            try {
                process.waitFor(FORCE_WAIT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    companion object {
        private const val FORCE_WAIT_MS = 1_000L
    }
}

class LaunchedBrowser(
    val browser: DesktopBrowserInfo,
    val profileDir: File,
    val debuggingPort: Int,
    val cdpUrl: String,
    val headless: Boolean,
    private val process: BrowserProcessHandle,
    private val logger: DesktopLogger,
    val usesNativeHiddenWindow: Boolean = false,
    private val windowVisibilityController: (Long, Boolean) -> Boolean = NativeDesktopWindow::setProcessWindowsVisible,
) : Closeable {
    private val stopped = AtomicBoolean(false)

    val isAlive: Boolean
        get() = process.isAlive

    val exitCode: Int?
        get() = process.exitCode

    val pid: Long?
        get() = process.pid

    suspend fun hideWindow(): Boolean {
        val processId = process.pid ?: return false
        return withContext(Dispatchers.IO) {
            var hidden = false
            for (attempt in 0 until HIDE_RETRY_ATTEMPTS) {
                if (windowVisibilityController(processId, false)) {
                    hidden = true
                    break
                }
                if (attempt + 1 < HIDE_RETRY_ATTEMPTS) {
                    delay(HIDE_RETRY_DELAY_MS)
                }
            }
            if (hidden) {
                logger.debug(TAG, "Hid ${browser.name} window in place (pid=$processId)")
            }
            hidden
        }
    }

    suspend fun showWindow(): Boolean {
        val processId = process.pid ?: return false
        return withContext(Dispatchers.IO) {
            val shown = windowVisibilityController(processId, true)
            if (shown) {
                logger.debug(TAG, "Showed ${browser.name} window (pid=$processId)")
            }
            shown
        }
    }

    suspend fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        withContext(NonCancellable + Dispatchers.IO) {
            logger.debug(TAG, "Stopping ${browser.name} (port=$debuggingPort)")
            process.terminate()
        }
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        logger.debug(TAG, "Closing ${browser.name} (port=$debuggingPort)")
        process.terminate()
    }

    companion object {
        private const val TAG = "BrowserLauncher"
        private const val HIDE_RETRY_ATTEMPTS = 6
        private const val HIDE_RETRY_DELAY_MS = 100L
    }
}

class DesktopBrowserLauncher(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val portAllocator: () -> Int = ::allocateEphemeralPort,
    private val processStarter: (List<String>) -> BrowserProcessHandle = ::startJvmProcess,
    private val clock: () -> Long = System::currentTimeMillis,
    private val orphanCleaner: (File) -> Unit = ::cleanupOrphanedProfileProcesses,
    private val cachePruner: (File) -> Unit = ::pruneTransientProfileCaches,
    private val profileLockRetryDelayMs: Long = DEFAULT_PROFILE_LOCK_RETRY_DELAY_MS,
    private val nativeWindowHidingSupported: () -> Boolean = { NativeDesktopWindow.supportsNativeWindowHiding },
    private val windowVisibilityController: (Long, Boolean) -> Boolean = NativeDesktopWindow::setProcessWindowsVisible,
    private val childLifecycleBinder: (Long) -> Boolean = NativeDesktopWindow::bindChildProcessToParent,
) {
    fun buildCommand(config: BrowserLaunchConfig, port: Int): List<String> {
        val nativeBackgroundWindow = nativeWindowHidingSupported()
        val args = ArrayList<String>(40)
        args += config.browser.executablePath
        args += "--user-data-dir=${config.profileDir.absolutePath}"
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
        args += "--disable-features=$DISABLED_CHROME_FEATURES"
        args += "--process-per-site"
        args += "--renderer-process-limit=$RENDERER_PROCESS_LIMIT"
        args += "--disk-cache-size=$DISK_CACHE_SIZE_BYTES"
        args += "--media-cache-size=$MEDIA_CACHE_SIZE_BYTES"
        args += "--js-flags=--max-old-space-size=$V8_MAX_OLD_SPACE_MB --optimize-for-size"
        args += "--disable-background-timer-throttling"
        args += "--autoplay-policy=no-user-gesture-required"
        args += "--disable-backgrounding-occluded-windows"
        args += "--disable-renderer-backgrounding"
        args += "--disable-blink-features=AutomationControlled"
        // Never pass --mute-audio=false: Chromium checks HasSwitch("mute-audio") as a boolean
        // flag and mutes all audio output whenever the switch name is present.
        if (config.headless && !nativeBackgroundWindow) {
            args += "--headless=new"
            if (config.startUrl.isNotBlank()) {
                args += config.startUrl
            }
        } else if (config.headless) {
            // App mode removes Chrome's Top-Chrome WebUI omnibox/tabstrip renderer (~75 MB RAM)
            // and a 360x260 offscreen surface keeps compositor/tile buffers minimal while keeping
            // WebContents visible for Widevine MSE audio.
            args += "--window-position=-32000,-32000"
            args += "--window-size=$BACKGROUND_WINDOW_WIDTH,$BACKGROUND_WINDOW_HEIGHT"
            if (config.startUrl.isNotBlank()) {
                args += "--app=${config.startUrl}"
            }
        } else {
            args += "--window-size=${config.windowWidth},${config.windowHeight}"
            if (config.startUrl.isNotBlank()) {
                args += config.startUrl
            }
        }
        return args
    }

    suspend fun launch(config: BrowserLaunchConfig): LaunchedBrowser {
        withContext(Dispatchers.IO) {
            orphanCleaner(config.profileDir)
            cachePruner(config.profileDir)
        }
        if (!config.profileDir.exists() && !config.profileDir.mkdirs()) {
            throw IOException("Failed to create browser profile directory: ${config.profileDir.absolutePath}")
        }

        var attempt = 0
        while (true) {
            val port = if (attempt == 0) config.debuggingPort ?: portAllocator() else portAllocator()
            require(port in 1..65535) { "Invalid CDP debugging port: $port" }
            val command = buildCommand(config, port)
            val cdpBase = cdpBaseUrl(port)
            val versionUrl = cdpVersionUrl(port)

            logger.info(
                TAG,
                "Launching ${config.browser.name} (headless=${config.headless}, port=$port, " +
                    "profile=${config.profileDir.name}${if (attempt > 0) ", retry=$attempt" else ""})",
            )
            val handle = withContext(Dispatchers.IO) {
                val started = processStarter(command)
                started.pid?.let { childPid ->
                    if (childLifecycleBinder(childPid)) {
                        logger.debug(TAG, "Bound ${config.browser.name} (pid=$childPid) to parent lifecycle job")
                    }
                }
                started
            }

            try {
                awaitCdpReady(
                    handle = handle,
                    versionUrl = versionUrl,
                    timeoutMs = config.readyTimeoutMs,
                    pollIntervalMs = config.pollIntervalMs,
                )
                val usesNativeHidden = nativeWindowHidingSupported()
                val launched = LaunchedBrowser(
                    browser = config.browser,
                    profileDir = config.profileDir,
                    debuggingPort = port,
                    cdpUrl = cdpBase,
                    headless = config.headless,
                    process = handle,
                    logger = logger,
                    usesNativeHiddenWindow = usesNativeHidden,
                    windowVisibilityController = windowVisibilityController,
                )
                if (config.headless && usesNativeHidden) {
                    launched.hideWindow()
                }
                return launched
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    handle.terminate()
                }
                throw e
            } catch (e: BrowserExitedBeforeCdpException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    handle.terminate()
                }
                val retryableProfileRace = e.exitCode == CHROME_PROFILE_IN_USE_EXIT_CODE ||
                    e.exitCode == CHROME_HANDOFF_EXIT_CODE
                if (retryableProfileRace && attempt == 0) {
                    logger.warn(
                        TAG,
                        "${config.browser.name} exited with code ${e.exitCode} " +
                            "(profile lock/handoff); cleaning orphaned processes and retrying",
                    )
                    withContext(Dispatchers.IO) {
                        orphanCleaner(config.profileDir)
                        cachePruner(config.profileDir)
                    }
                    if (profileLockRetryDelayMs > 0L) {
                        delay(profileLockRetryDelayMs)
                    }
                    attempt++
                    continue
                }
                throw e
            } catch (e: Exception) {
                withContext(NonCancellable + Dispatchers.IO) {
                    handle.terminate()
                }
                throw e
            }
        }
    }

    private suspend fun awaitCdpReady(
        handle: BrowserProcessHandle,
        versionUrl: String,
        timeoutMs: Long,
        pollIntervalMs: Long,
    ) {
        val deadline = clock() + timeoutMs.coerceAtLeast(1L)
        val stepMs = pollIntervalMs.coerceAtLeast(10L)
        while (true) {
            if (!handle.isAlive) {
                throw BrowserExitedBeforeCdpException(handle.exitCode)
            }
            if (probeVersionEndpoint(versionUrl)) {
                return
            }
            if (clock() >= deadline) {
                throw IllegalStateException("Timed out waiting for CDP endpoint $versionUrl")
            }
            delay(stepMs)
        }
    }

    private suspend fun probeVersionEndpoint(versionUrl: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(versionUrl).get().build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use false
                    val body = response.body.string()
                    val parsed = json.parseToJsonElement(body) as? JsonObject ?: return@use false
                    val wsUrl = (parsed["webSocketDebuggerUrl"] as? JsonPrimitive)?.contentOrNull
                    !wsUrl.isNullOrBlank()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }

    private class BrowserExitedBeforeCdpException(
        val exitCode: Int?,
    ) : IllegalStateException("Browser exited before CDP became ready (exitCode=$exitCode)")

    companion object {
        private const val TAG = "BrowserLauncher"
        private const val LOOPBACK_HOST = "127.0.0.1"
        private const val CHROME_HANDOFF_EXIT_CODE = 0
        private const val CHROME_PROFILE_IN_USE_EXIT_CODE = 21
        private const val DEFAULT_PROFILE_LOCK_RETRY_DELAY_MS = 450L
        private const val ORPHAN_CLEANUP_TIMEOUT_SECONDS = 5L
        private const val WINDOWS_ORPHAN_ENV = "REVERA_ORPHAN_PROFILE_DIR"
        private const val BACKGROUND_WINDOW_WIDTH = 360
        private const val BACKGROUND_WINDOW_HEIGHT = 260
        private const val RENDERER_PROCESS_LIMIT = 1
        private const val DISK_CACHE_SIZE_BYTES = 8_388_608
        private const val MEDIA_CACHE_SIZE_BYTES = 8_388_608
        private const val V8_MAX_OLD_SPACE_MB = 128
        private const val DISABLED_CHROME_FEATURES =
            "SpareRendererForSitePerProcess,BackForwardCache,OptimizationGuideModelDownloading," +
                "OptimizationHintsFetching,MediaRouter,DialMediaRouteProvider,Translate," +
                "InterestFeedContentSuggestions,CalculateNativeWinOcclusion," +
                "HeavyAdIntervention,AutofillServerCommunication," +
                "CertificateTransparencyComponentUpdater,MediaEngagementBypassAutoplayPolicies"
        internal val TRANSIENT_PROFILE_CACHE_DIRS = listOf(
            "Crashpad",
            "BrowserMetrics",
            "GrShaderCache",
            "ShaderCache",
            "GPUCache",
            "Default/GPUCache",
            "Default/Code Cache",
        )
        private val STALE_LOCK_FILES = listOf(
            "SingletonLock",
            "SingletonSocket",
            "SingletonCookie",
            "lockfile",
        )
        private val WINDOWS_ORPHAN_SCRIPT = listOf(
            "\$ProgressPreference = 'SilentlyContinue';",
            "\$target = \$env:$WINDOWS_ORPHAN_ENV;",
            "if ([string]::IsNullOrWhiteSpace(\$target)) { exit 0 };",
            "\$procs = Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object {",
            "  if (\$_.ProcessId -eq \$PID -or -not \$_.CommandLine) { return \$false };",
            "  if (\$_.Name -match '^(powershell|pwsh|cmd|java|javaw|conhost)\\.exe\$') { return \$false };",
            "  if (\$_.CommandLine.IndexOf('--user-data-dir', [System.StringComparison]::OrdinalIgnoreCase) -lt 0) { return \$false };",
            "  \$idx = \$_.CommandLine.IndexOf(\$target, [System.StringComparison]::OrdinalIgnoreCase);",
            "  if (\$idx -lt 0) { return \$false };",
            "  \$end = \$idx + \$target.Length;",
            "  \$end -eq \$_.CommandLine.Length -or \$_.CommandLine[\$end] -in @(' ', [char]34, [char]39, '\\', '/')",
            "};",
            "foreach (\$p in \$procs) { Stop-Process -Id \$p.ProcessId -Force -ErrorAction SilentlyContinue }",
        ).joinToString(" ")
        private val json = Json { ignoreUnknownKeys = true }

        fun loopbackUri(port: Int, path: String? = null): URI =
            URI("http", null, LOOPBACK_HOST, port, path, null, null)

        fun cdpBaseUrl(port: Int): String = loopbackUri(port).toString()

        fun cdpVersionUrl(port: Int): String = loopbackUri(port, "/json/version").toString()

        fun allocateEphemeralPort(): Int {
            return ServerSocket(0, 0, InetAddress.getByName(LOOPBACK_HOST)).use { socket ->
                socket.reuseAddress = true
                socket.localPort
            }
        }

        fun cleanupOrphanedProfileProcesses(profileDir: File) {
            if (!profileDir.exists()) return
            val canonicalPath = try {
                profileDir.canonicalPath
            } catch (_: IOException) {
                profileDir.absolutePath
            }.trimEnd('\\', '/')
            if (canonicalPath.isBlank()) return

            val osName = System.getProperty("os.name", "").lowercase(Locale.ROOT)
            if (osName.contains("win")) {
                terminateWindowsOrphanedProcesses(canonicalPath)
            } else {
                terminatePosixOrphanedProcesses(canonicalPath)
            }
            for (lockName in STALE_LOCK_FILES) {
                deleteStaleLockFile(File(profileDir, lockName))
            }
        }

        /**
         * Prunes disposable Chromium crash/shader/GPU/JS bytecode caches before launch so the
         * isolated profile directory stays lean while preserving cookies, storage, Local State,
         * and WidevineCdm components.
         */
        fun pruneTransientProfileCaches(profileDir: File) {
            if (!profileDir.isDirectory) return
            for (relativePath in TRANSIENT_PROFILE_CACHE_DIRS) {
                val target = File(profileDir, relativePath)
                if (!target.exists()) continue
                try {
                    target.deleteRecursively()
                } catch (_: SecurityException) {
                    // Best-effort cache cleanup; locked or protected files are skipped safely.
                }
            }
        }

        private fun terminateWindowsOrphanedProcesses(canonicalPath: String): Boolean {
            val pb = ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-InputFormat",
                "None",
                "-WindowStyle",
                "Hidden",
                "-Command",
                WINDOWS_ORPHAN_SCRIPT,
            )
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            pb.environment()[WINDOWS_ORPHAN_ENV] = canonicalPath
            return runBoundedProcess(pb)
        }

        private fun terminatePosixOrphanedProcesses(canonicalPath: String): Boolean {
            val pattern = "--user-data-dir=${escapeExtendedRegex(canonicalPath)}( |$)"
            val pb = ProcessBuilder("pkill", "-f", "--", pattern)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            return runBoundedProcess(pb)
        }

        private fun runBoundedProcess(processBuilder: ProcessBuilder): Boolean {
            val process = try {
                processBuilder.start()
            } catch (_: IOException) {
                return false
            } catch (_: SecurityException) {
                return false
            }
            return try {
                val finished = process.waitFor(ORPHAN_CLEANUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                }
                finished
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                process.destroyForcibly()
                false
            }
        }

        private fun deleteStaleLockFile(file: File): Boolean = try {
            Files.deleteIfExists(file.toPath())
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }

        private fun escapeExtendedRegex(raw: String): String {
            val out = StringBuilder(raw.length + 8)
            for (ch in raw) {
                if (ch in "\\.^$*+?()[]{}|") {
                    out.append('\\')
                }
                out.append(ch)
            }
            return out.toString()
        }

        private fun startJvmProcess(command: List<String>): BrowserProcessHandle {
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
            return JvmBrowserProcessHandle(process)
        }
    }
}
