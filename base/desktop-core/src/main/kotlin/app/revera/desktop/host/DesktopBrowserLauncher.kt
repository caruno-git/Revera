/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopLogger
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
) : Closeable {
    private val stopped = AtomicBoolean(false)

    val isAlive: Boolean
        get() = process.isAlive

    val exitCode: Int?
        get() = process.exitCode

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
    }
}

class DesktopBrowserLauncher(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val portAllocator: () -> Int = ::allocateEphemeralPort,
    private val processStarter: (List<String>) -> BrowserProcessHandle = ::startJvmProcess,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun buildCommand(config: BrowserLaunchConfig, port: Int): List<String> {
        val args = ArrayList<String>(14)
        args += config.browser.executablePath
        args += "--user-data-dir=${config.profileDir.absolutePath}"
        args += "--remote-debugging-port=$port"
        args += "--no-first-run"
        args += "--no-default-browser-check"
        args += "--disable-background-timer-throttling"
        args += "--autoplay-policy=no-user-gesture-required"
        args += "--disable-backgrounding-occluded-windows"
        args += "--disable-renderer-backgrounding"
        if (config.headless) {
            args += "--headless=new"
            args += "--mute-audio=false"
            if (config.startUrl.isNotBlank()) {
                args += config.startUrl
            }
        } else {
            args += "--app=${config.startUrl}"
            args += "--window-size=${config.windowWidth},${config.windowHeight}"
        }
        return args
    }

    suspend fun launch(config: BrowserLaunchConfig): LaunchedBrowser {
        if (!config.profileDir.exists() && !config.profileDir.mkdirs()) {
            throw IOException("Failed to create browser profile directory: ${config.profileDir.absolutePath}")
        }
        val port = config.debuggingPort ?: portAllocator()
        require(port in 1..65535) { "Invalid CDP debugging port: $port" }
        val command = buildCommand(config, port)
        val cdpBase = cdpBaseUrl(port)
        val versionUrl = cdpVersionUrl(port)

        logger.info(
            TAG,
            "Launching ${config.browser.name} (headless=${config.headless}, port=$port, profile=${config.profileDir.name})",
        )
        val handle = withContext(Dispatchers.IO) {
            processStarter(command)
        }

        try {
            awaitCdpReady(
                handle = handle,
                versionUrl = versionUrl,
                timeoutMs = config.readyTimeoutMs,
                pollIntervalMs = config.pollIntervalMs,
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                handle.terminate()
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) {
                handle.terminate()
            }
            throw e
        }

        return LaunchedBrowser(
            browser = config.browser,
            profileDir = config.profileDir,
            debuggingPort = port,
            cdpUrl = cdpBase,
            headless = config.headless,
            process = handle,
            logger = logger,
        )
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
                throw IllegalStateException(
                    "Browser exited before CDP became ready (exitCode=${handle.exitCode})",
                )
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

    companion object {
        private const val TAG = "BrowserLauncher"
        private const val LOOPBACK_HOST = "127.0.0.1"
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

        private fun startJvmProcess(command: List<String>): BrowserProcessHandle {
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
            return JvmBrowserProcessHandle(process)
        }
    }
}
