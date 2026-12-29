/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.host.cdp.BiDiHost
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopPlatform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Process command-line construction, ephemeral profile hygiene, loopback port allocation, and
 * clean teardown for the headless Spotify TV (`vidaa`) audio engine.
 */
internal object DesktopSlimChromiumProcess {
    private const val PROCESS_GRACE_MS = 1_500L
    private const val DISK_CACHE_BYTES = 8_388_608
    private const val MEDIA_CACHE_BYTES = 16_777_216
    private const val V8_MAX_OLD_SPACE_MB = 160

    private const val DISABLED_FEATURES =
        "SpareRendererForSitePerProcess,BackForwardCache,OptimizationGuideModelDownloading," +
            "OptimizationHintsFetching,MediaRouter,DialMediaRouteProvider,Translate," +
            "InterestFeedContentSuggestions,CalculateNativeWinOcclusion," +
            "HeavyAdIntervention,AutofillServerCommunication," +
            "CertificateTransparencyComponentUpdater,HardwareMediaKeyHandling," +
            "msEdgeSidebarV2,msImplicitSignIn,msUndersideButton"

    private val TRANSIENT_CACHE_DIRS = listOf(
        "Crashpad", "BrowserMetrics", "GrShaderCache", "ShaderCache",
        "GPUCache", "Default/GPUCache", "Default/Code Cache",
    )
    private val LOCK_FILES = listOf("SingletonLock", "SingletonSocket", "SingletonCookie", "lockfile")
    private val FIREFOX_LOCK_FILES = listOf("parent.lock", ".parentlock", "lock")
    private val FIREFOX_TRANSIENT_DIRS = listOf("cache2", "startupCache", "shader-cache", "crashes")
    private val json = Json { ignoreUnknownKeys = true }

    fun defaultUserAgent(platform: DesktopPlatform = DesktopSlimBrowserDiscovery.detectPlatform()): String =
        when (platform) {
            DesktopPlatform.WINDOWS ->
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
            DesktopPlatform.MACOS ->
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
            else ->
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        }

    fun buildSlimCommand(
        browser: DesktopBrowserInfo,
        profileDir: File,
        port: Int,
        platform: DesktopPlatform = DesktopSlimBrowserDiscovery.detectPlatform(),
    ): List<String> {
        if (browser.kind == DesktopBrowserKind.FIREFOX) {
            return buildFirefoxCommand(browser, profileDir, port)
        }
        val args = ArrayList<String>(38)
        args += browser.executablePath
        args += "--user-data-dir=${profileDir.absolutePath}"
        args += "--remote-debugging-port=$port"
        // Always run truly headless (--headless=new): zero visible window, zero taskbar icon,
        // full Widevine + AAC MSE playback across Windows, Linux, and macOS.
        args += "--headless=new"
        args += "--user-agent=${defaultUserAgent(platform)}"
        args += "--no-first-run"
        args += "--no-default-browser-check"
        args += "--disable-gpu"
        args += "--disable-gpu-shader-disk-cache"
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
        if (DesktopSlimWidevineProvisioner.isBraveBased(browser)) {
            args += "--disable-brave-extension"
            args += "--disable-brave-update"
        }
        // Never pass --mute-audio=false; Chromium treats presence of mute-audio as muted.
        args += "about:blank"
        return args
    }

    fun buildFirefoxCommand(
        browser: DesktopBrowserInfo,
        profileDir: File,
        port: Int,
    ): List<String> = listOf(
        browser.executablePath,
        "--headless",
        "--no-remote",
        "--profile",
        profileDir.absolutePath,
        "--remote-debugging-port",
        port.toString(),
        "about:blank",
    )

    fun prepareProfileDirectory(dir: File, isFirefox: Boolean = false) {
        if (!dir.exists()) dir.mkdirs()
        val caches = if (isFirefox) FIREFOX_TRANSIENT_DIRS else TRANSIENT_CACHE_DIRS
        for (rel in caches) {
            val target = File(dir, rel)
            if (target.exists()) runCatching { target.deleteRecursively() }
        }
        val locks = if (isFirefox) FIREFOX_LOCK_FILES else LOCK_FILES
        for (lock in locks) {
            runCatching { Files.deleteIfExists(File(dir, lock).toPath()) }
        }
    }

    fun allocateLoopbackPort(): Int =
        ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { sock ->
            sock.reuseAddress = true
            sock.localPort
        }

    fun loopbackUri(port: Int, path: String? = null): URI =
        URI("http", null, InetAddress.getLoopbackAddress().hostAddress, port, path, null, null)

    fun terminateProcess(proc: Process?) {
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

    /**
     * Synchronous best-effort `Browser.close` over CDP for [java.io.Closeable.close], ensuring
     * de-elevated / relaunched Edge or Chrome workers exit cleanly when Revera quits.
     */
    fun closeBrowserBlocking(cdpUrl: String?, httpClient: OkHttpClient, isFirefox: Boolean = false) {
        if (cdpUrl.isNullOrBlank()) return
        if (isFirefox) {
            BiDiHost.closeBrowserBlocking(cdpUrl, httpClient)
            return
        }
        runCatching {
            val verText = httpClient.newCall(Request.Builder().url("$cdpUrl/json/version").get().build()).execute().use {
                if (!it.isSuccessful) return@runCatching
                it.body.string()
            }
            val wsUrl = json.parseToJsonElement(verText).jsonObject["webSocketDebuggerUrl"]?.jsonPrimitive?.contentOrNull
                ?: return@runCatching
            val latch = CountDownLatch(1)
            val ws = httpClient.newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"id":1,"method":"Browser.close"}""")
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.startsWith("{\"id\":1")) latch.countDown()
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = latch.countDown()
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = latch.countDown()
            })
            try {
                latch.await(1_500L, TimeUnit.MILLISECONDS)
            } finally {
                ws.close(1000, null)
            }
        }
    }
}
