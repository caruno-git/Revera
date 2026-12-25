/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopLogLevel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DesktopBrowserLauncherTest {

    private val testBrowser = DesktopBrowserInfo(
        kind = DesktopBrowserKind.CHROME,
        name = "Google Chrome",
        executablePath = "/usr/bin/google-chrome",
    )

    @Test
    fun `builds headless Chromium launch arguments on non-native platforms with isolated profile`(
        @TempDir tempDir: File,
    ) {
        val profileDir = File(tempDir, "spotify")
        val launcher = DesktopBrowserLauncher(
            httpClient = OkHttpClient(),
            logger = RecordingDesktopLogger(),
            nativeWindowHidingSupported = { false },
        )
        val config = BrowserLaunchConfig(
            browser = testBrowser,
            profileDir = profileDir,
            startUrl = "https://open.spotify.com/",
            headless = true,
        )

        val cmd = launcher.buildCommand(config, port = 43210)

        assertEquals("/usr/bin/google-chrome", cmd.first())
        assertTrue("--user-data-dir=${profileDir.absolutePath}" in cmd)
        assertTrue("--remote-debugging-port=43210" in cmd)
        assertTrue("--no-first-run" in cmd)
        assertTrue("--no-default-browser-check" in cmd)
        assertTrue("--disable-background-timer-throttling" in cmd)
        assertTrue("--autoplay-policy=no-user-gesture-required" in cmd)
        assertTrue("--disable-backgrounding-occluded-windows" in cmd)
        assertTrue("--disable-renderer-backgrounding" in cmd)
        assertTrue("--disable-blink-features=AutomationControlled" in cmd)
        assertTrue("--headless=new" in cmd)
        assertFalse(cmd.any { it.startsWith("--mute-audio") })
        assertTrue("https://open.spotify.com/" in cmd)
        assertFalse(cmd.any { it.startsWith("--app=") })
    }

    @Test
    fun `builds native hidden background Chrome command without headless flag when native hiding is available`(
        @TempDir tempDir: File,
    ) {
        val profileDir = File(tempDir, "spotify-win")
        val launcher = DesktopBrowserLauncher(
            httpClient = OkHttpClient(),
            logger = RecordingDesktopLogger(),
            nativeWindowHidingSupported = { true },
        )
        val config = BrowserLaunchConfig(
            browser = testBrowser,
            profileDir = profileDir,
            startUrl = "https://open.spotify.com/preferences",
            headless = true,
        )

        val cmd = launcher.buildCommand(config, port = 43211)

        assertFalse("--headless=new" in cmd)
        assertTrue("--disable-gpu" in cmd)
        assertTrue("--disable-gpu-shader-disk-cache" in cmd)
        assertTrue("--aggressive-cache-discard" in cmd)
        assertTrue("--wm-window-animations-disabled" in cmd)
        assertTrue("--animation-duration-scale=0" in cmd)
        assertTrue("--disable-extensions" in cmd)
        assertTrue("--process-per-site" in cmd)
        assertTrue("--renderer-process-limit=1" in cmd)
        assertTrue("--disk-cache-size=8388608" in cmd)
        assertTrue("--media-cache-size=8388608" in cmd)
        assertTrue("--js-flags=--max-old-space-size=128 --optimize-for-size" in cmd)
        assertTrue("--window-position=-32000,-32000" in cmd)
        assertTrue("--window-size=360,260" in cmd)
        assertTrue("--app=https://open.spotify.com/preferences" in cmd)
        assertFalse(cmd.any { it.startsWith("--mute-audio") })
        val disabledFeatures = cmd.first { it.startsWith("--disable-features=") }
        assertTrue(disabledFeatures.contains("HeavyAdIntervention"))
        assertTrue(disabledFeatures.contains("AutofillServerCommunication"))
        assertTrue(disabledFeatures.contains("CertificateTransparencyComponentUpdater"))
        assertTrue(disabledFeatures.contains("MediaEngagementBypassAutoplayPolicies"))
        assertFalse(disabledFeatures.contains("AudioService"))
        assertFalse(disabledFeatures.contains("Widevine"))
    }

    @Test
    fun `builds interactive Chromium launch arguments as a full browser window instead of stripped app mode`(
        @TempDir tempDir: File,
    ) {
        val profileDir = File(tempDir, "ytmusic")
        val launcher = DesktopBrowserLauncher(
            httpClient = OkHttpClient(),
            logger = RecordingDesktopLogger(),
            nativeWindowHidingSupported = { true },
        )
        val config = BrowserLaunchConfig(
            browser = testBrowser,
            profileDir = profileDir,
            startUrl = "https://music.youtube.com/",
            headless = false,
        )

        val cmd = launcher.buildCommand(config, port = 51234)

        assertFalse(cmd.any { it.startsWith("--app=") })
        assertTrue("https://music.youtube.com/" in cmd)
        assertTrue("--window-size=1100,760" in cmd)
        assertFalse("--headless=new" in cmd)
    }

    @Test
    fun `builds loopback CDP URLs via java net URI`() {
        val base = DesktopBrowserLauncher.cdpBaseUrl(9333)
        val version = DesktopBrowserLauncher.cdpVersionUrl(9333)
        val expectedBase = URI("http", null, "127.0.0.1", 9333, null, null, null).toString()
        val expectedVersion = URI("http", null, "127.0.0.1", 9333, "/json/version", null, null).toString()

        assertEquals(expectedBase, base)
        assertEquals(expectedVersion, version)
    }

    @Test
    fun `polls json version endpoint until CDP responds and terminates cleanly on stop`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        val processHandle = FakeBrowserProcessHandle(aliveInitially = true)
        var capturedCommand: List<String> = emptyList()

        LoopbackCdpVersionServer(failFirstRequests = 2).use { server ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = RecordingDesktopLogger(),
                portAllocator = { server.port },
                processStarter = { cmd ->
                    capturedCommand = cmd
                    processHandle
                },
                orphanCleaner = {},
            )
            val profileDir = File(tempDir, "spotify-profile")
            val launched = launcher.launch(
                BrowserLaunchConfig(
                    browser = testBrowser,
                    profileDir = profileDir,
                    startUrl = "https://open.spotify.com/",
                    headless = true,
                    readyTimeoutMs = 5_000L,
                    pollIntervalMs = 25L,
                ),
            )

            assertTrue(profileDir.isDirectory)
            assertEquals(server.port, launched.debuggingPort)
            assertEquals(DesktopBrowserLauncher.cdpBaseUrl(server.port), launched.cdpUrl)
            assertTrue(launched.isAlive)
            assertTrue(server.requestCount.get() >= 3)
            assertTrue("--remote-debugging-port=${server.port}" in capturedCommand)

            launched.stop()
            assertFalse(launched.isAlive)
            assertEquals(1, processHandle.terminateCalls.get())

            // Repeated stop is idempotent.
            launched.stop()
            assertEquals(1, processHandle.terminateCalls.get())
        }
    }

    @Test
    fun `fails fast when browser process exits before CDP responds`(@TempDir tempDir: File) {
        val processHandle = FakeBrowserProcessHandle(aliveInitially = false, exitCodeWhenDead = 13)
        val launcher = DesktopBrowserLauncher(
            httpClient = OkHttpClient(),
            logger = RecordingDesktopLogger(),
            portAllocator = { 49152 },
            processStarter = { processHandle },
            orphanCleaner = {},
        )

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                launcher.launch(
                    BrowserLaunchConfig(
                        browser = testBrowser,
                        profileDir = File(tempDir, "exited"),
                        startUrl = "https://open.spotify.com/",
                        headless = true,
                        readyTimeoutMs = 1_000L,
                        pollIntervalMs = 20L,
                    ),
                )
            }
        }
        assertTrue(thrown.message.orEmpty().contains("13"))
        assertEquals(1, processHandle.terminateCalls.get())
    }

    @Test
    fun `terminates spawned browser when CDP readiness times out`(@TempDir tempDir: File) {
        val processHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(200, TimeUnit.MILLISECONDS)
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .build()

        LoopbackCdpVersionServer(failFirstRequests = 100).use { server ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = RecordingDesktopLogger(),
                portAllocator = { server.port },
                processStarter = { processHandle },
                orphanCleaner = {},
            )

            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    launcher.launch(
                        BrowserLaunchConfig(
                            browser = testBrowser,
                            profileDir = File(tempDir, "timeout"),
                            startUrl = "https://open.spotify.com/",
                            headless = true,
                            readyTimeoutMs = 120L,
                            pollIntervalMs = 20L,
                        ),
                    )
                }
            }
            assertFalse(processHandle.isAlive)
            assertEquals(1, processHandle.terminateCalls.get())
        }
    }

    @Test
    fun `cleans orphaned profile processes and retries once when browser exits with code 21`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val logger = RecordingDesktopLogger()
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        val firstHandle = FakeBrowserProcessHandle(aliveInitially = false, exitCodeWhenDead = 21)
        val secondHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val startCount = AtomicInteger(0)
        val cleanupCount = AtomicInteger(0)
        val portAllocationCount = AtomicInteger(0)
        val cleanedDirs = ArrayList<File>()
        val capturedCommands = ArrayList<List<String>>()

        LoopbackCdpVersionServer(failFirstRequests = 0).use { server ->
            val firstPort = if (server.port == 49152) 49153 else 49152
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = logger,
                portAllocator = {
                    if (portAllocationCount.incrementAndGet() == 1) firstPort else server.port
                },
                processStarter = { cmd ->
                    capturedCommands += cmd
                    if (startCount.incrementAndGet() == 1) firstHandle else secondHandle
                },
                orphanCleaner = { dir ->
                    cleanupCount.incrementAndGet()
                    cleanedDirs += dir
                },
                profileLockRetryDelayMs = 15L,
            )

            val profileDir = File(tempDir, "spotify-locked")
            val launched = launcher.launch(
                BrowserLaunchConfig(
                    browser = testBrowser,
                    profileDir = profileDir,
                    startUrl = "https://open.spotify.com/",
                    headless = true,
                    readyTimeoutMs = 5_000L,
                    pollIntervalMs = 20L,
                ),
            )

            assertEquals(2, startCount.get())
            assertEquals(2, cleanupCount.get())
            assertEquals(listOf(profileDir, profileDir), cleanedDirs)
            assertEquals(2, portAllocationCount.get())
            assertEquals(1, firstHandle.terminateCalls.get())
            assertEquals(server.port, launched.debuggingPort)
            assertTrue(launched.isAlive)
            assertTrue("--remote-debugging-port=$firstPort" in capturedCommands[0])
            assertTrue("--remote-debugging-port=${server.port}" in capturedCommands[1])
            assertTrue(
                logger.entries.value.any { entry ->
                    entry.level == DesktopLogLevel.WARN && entry.message.contains("21")
                },
            )

            launched.stop()
            assertFalse(launched.isAlive)
            assertEquals(1, secondHandle.terminateCalls.get())
        }
    }

    @Test
    fun `cleans orphaned profile processes and retries once when browser exits early with code 0`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        val firstHandle = FakeBrowserProcessHandle(aliveInitially = false, exitCodeWhenDead = 0)
        val secondHandle = FakeBrowserProcessHandle(aliveInitially = true)
        val startCount = AtomicInteger(0)
        val cleanupCount = AtomicInteger(0)

        LoopbackCdpVersionServer(failFirstRequests = 0).use { server ->
            val launcher = DesktopBrowserLauncher(
                httpClient = httpClient,
                logger = RecordingDesktopLogger(),
                portAllocator = { server.port },
                processStarter = { if (startCount.incrementAndGet() == 1) firstHandle else secondHandle },
                orphanCleaner = { cleanupCount.incrementAndGet() },
                profileLockRetryDelayMs = 15L,
            )
            val launched = launcher.launch(
                BrowserLaunchConfig(
                    browser = testBrowser,
                    profileDir = File(tempDir, "spotify-handoff"),
                    startUrl = "https://open.spotify.com/preferences",
                    headless = true,
                    readyTimeoutMs = 5_000L,
                    pollIntervalMs = 20L,
                ),
            )

            assertEquals(2, startCount.get())
            assertEquals(2, cleanupCount.get())
            assertTrue(launched.isAlive)
            launched.stop()
        }
    }

    @Test
    fun `prunes transient Chromium shader GPU code and crash caches while preserving cookies storage and WidevineCdm`(
        @TempDir tempDir: File,
    ) {
        val profileDir = File(tempDir, "spotify-cache-prune")
        val disposableFiles = listOf(
            "Crashpad/reports/minidump.dmp",
            "BrowserMetrics/BrowserMetrics-65A1.pma",
            "GrShaderCache/GPUCache/data_0",
            "ShaderCache/data_1",
            "GPUCache/index",
            "Default/GPUCache/data_2",
            "Default/Code Cache/js/index",
        )
        val preservedFiles = listOf(
            "Local State",
            "WidevineCdm/4.10.2830.0/_platform_specific/win_x64/widevinecdm.dll",
            "Default/Cookies",
            "Default/Network/Cookies",
            "Default/Local Storage/leveldb/000003.log",
            "Default/IndexedDB/https_open.spotify.com_0.indexeddb.leveldb/CURRENT",
            "Default/Session Storage/000001.db",
        )

        for (rel in disposableFiles + preservedFiles) {
            val file = File(profileDir, rel)
            file.parentFile.mkdirs()
            file.writeText("payload:$rel")
        }

        DesktopBrowserLauncher.pruneTransientProfileCaches(profileDir)

        for (dirRel in DesktopBrowserLauncher.TRANSIENT_PROFILE_CACHE_DIRS) {
            assertFalse(File(profileDir, dirRel).exists(), "Expected transient cache dir '$dirRel' to be pruned")
        }
        for (rel in preservedFiles) {
            val file = File(profileDir, rel)
            assertTrue(file.isFile, "Expected critical session/DRM file '$rel' to be preserved")
            assertEquals("payload:$rel", file.readText())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `idle memory trimmer fires after 60s continuous pause and throttles repeats to 180s`() = runTest {
        val trimCount = AtomicInteger(0)
        val delegate = FakeSpotifyCdpSession(
            scope = backgroundScope,
            connectedProfile = DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Test",
                accountHandle = "test",
                isPremium = true,
            ),
        )
        val session = object : SpotifyCdpSession by delegate {
            override suspend fun trimIdleMemory() {
                trimCount.incrementAndGet()
            }
        }

        val job = launchSpotifyIdleMemoryTrimmer(scope = this, session = session)
        advanceTimeBy(59_999L)
        runCurrent()
        assertEquals(0, trimCount.get())

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, trimCount.get())

        advanceTimeBy(179_999L)
        runCurrent()
        assertEquals(1, trimCount.get())

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, trimCount.get())
        job.cancel()
    }

    private class LoopbackCdpVersionServer(
        private val failFirstRequests: Int,
    ) : Closeable {
        private val running = AtomicBoolean(true)
        val requestCount = AtomicInteger(0)
        private val serverSocket = ServerSocket().apply {
            reuseAddress = true
            soTimeout = 200
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        val port: Int = serverSocket.localPort

        private val thread = Thread({
            while (running.get()) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    continue
                }
                client.use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                    val requestLine = reader.readLine().orEmpty()
                    while (true) {
                        val header = reader.readLine()
                        if (header.isNullOrEmpty()) break
                    }
                    val attempt = requestCount.incrementAndGet()
                    val isVersionPath = requestLine.startsWith("GET /json/version ")
                    val responseBody: String
                    val statusLine: String
                    if (isVersionPath && attempt > failFirstRequests) {
                        statusLine = "HTTP/1.1 200 OK"
                        responseBody = """{"Browser":"Chrome/132.0","webSocketDebuggerUrl":"ws://127.0.0.1:$port/devtools/browser/test"}"""
                    } else {
                        statusLine = "HTTP/1.1 503 Service Unavailable"
                        responseBody = """{"error":"starting"}"""
                    }
                    val bytes = responseBody.toByteArray(Charsets.UTF_8)
                    val out = socket.getOutputStream()
                    out.write(
                        (
                            "$statusLine\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8),
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }, "cdp-version-test-server").apply {
            isDaemon = true
            start()
        }

        override fun close() {
            running.set(false)
            try {
                serverSocket.close()
            } catch (_: Exception) {
                // Socket already closed during shutdown.
            }
            thread.join(1_000L)
        }
    }
}
