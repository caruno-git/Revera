/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.ItemKind
import app.myspoti.api.Repeat
import app.myspoti.host.cdp.CdpHost
import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DesktopSlimChromiumAudioTest {

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config").apply { mkdirs() },
        dataDir = File(root, "data").apply { mkdirs() },
        cacheDir = File(root, "cache").apply { mkdirs() },
        logsDir = File(root, "logs").apply { mkdirs() },
        extensionsDir = File(root, "ext").apply { mkdirs() },
        downloadsDir = File(root, "dl").apply { mkdirs() },
        browserProfileDir = File(root, "bp").apply { mkdirs() },
        lyricsCacheDir = File(root, "ly").apply { mkdirs() },
        streamCacheDir = File(root, "st").apply { mkdirs() },
    )

    private fun loopbackUrl(port: Int, path: String): String {
        val builder = HttpUrl.Builder()
            .scheme("http")
            .host(InetAddress.getLoopbackAddress().hostAddress)
            .port(port)
        path.trimStart('/').split('/').filter { it.isNotEmpty() }.forEach { builder.addPathSegment(it) }
        return builder.build().toString()
    }

    @Test
    fun discoveryPrefersEdgeOnWindowsOverChromeAndHonorsOverride() {
        val winEdgeOverChrome = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Windows 11",
            env = { key -> if (key == "PROGRAMFILES" || key == "PROGRAMFILES(X86)") """C:\Program Files""" else null },
            isExecutable = { it.endsWith("msedge.exe", ignoreCase = true) || it.endsWith("chrome.exe", ignoreCase = true) },
        )
        assertNotNull(winEdgeOverChrome)
        assertEquals(DesktopBrowserKind.EDGE, winEdgeOverChrome?.kind)

        val linuxFound = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Linux",
            env = { key -> if (key == "PATH") "/usr/bin" else null },
            isExecutable = { it == "/usr/bin/brave-browser" || it.endsWith("brave-browser") },
        )
        assertNotNull(linuxFound)
        assertEquals(DesktopBrowserKind.BRAVE, linuxFound?.kind)

        val custom = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            overridePath = "/opt/custom/chromium",
            osName = "Linux",
            isExecutable = { it == "/opt/custom/chromium" },
        )
        assertNotNull(custom)
        assertEquals(DesktopBrowserKind.CHROMIUM, custom?.kind)
    }

    @Test
    fun slimCommandAlwaysRunsHeadlessNeverShowsWindowAndStripsHeadlessUa(@TempDir tmpDir: Path) {
        val browser = DesktopBrowserInfo(DesktopBrowserKind.EDGE, "Microsoft Edge", "/usr/bin/msedge")
        val profile = File(tmpDir.toFile(), "profile")

        val winArgs = DesktopSlimChromiumAudioHost.buildSlimCommand(browser, profile, port = 41234, platform = DesktopPlatform.WINDOWS)
        assertTrue(winArgs.contains("--headless=new"))
        assertFalse(winArgs.any { it.startsWith("--app=") })
        assertTrue(winArgs.any { it.startsWith("--user-agent=") && !it.contains("HeadlessChrome") })
        assertTrue(winArgs.contains("--disable-gpu"))
        assertTrue(winArgs.contains("--disable-extensions"))
        assertTrue(winArgs.contains("--blink-settings=imagesEnabled=false"))
        assertTrue(winArgs.contains("--renderer-process-limit=1"))
        assertTrue(winArgs.contains("--autoplay-policy=no-user-gesture-required"))
        assertFalse(winArgs.any { it.contains("mute-audio", ignoreCase = true) })

        val linuxArgs = DesktopSlimChromiumAudioHost.buildSlimCommand(browser, profile, port = 41234, platform = DesktopPlatform.LINUX)
        assertTrue(linuxArgs.contains("--headless=new"))
        assertTrue(linuxArgs.contains("about:blank"))
        assertTrue(linuxArgs.any { it.startsWith("--user-agent=") && it.contains("X11; Linux") })
        assertFalse(linuxArgs.any { it.contains("mute-audio", ignoreCase = true) })
    }

    @Test
    fun runtimeProvisionerDownloadsExtractsAndDiscoversEmbeddedEngine(@TempDir tmpDir: Path) = runBlocking {
        val isWin = DesktopSlimBrowserDiscovery.detectPlatform() == DesktopPlatform.WINDOWS
        val exeName = if (isWin) "brave.exe" else "brave"
        val suffix = DesktopSlimRuntimeProvisioner.selectAssetSuffix(
            DesktopSlimBrowserDiscovery.detectPlatform(),
            System.getProperty("os.arch").orEmpty(),
        )
        assertNotNull(suffix)

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("brave-portable/$exeName"))
                zos.write("dummy-engine-binary".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val port = server.address.port
        val dlUrl = loopbackUrl(port, "/download/brave-v1.0.0-$suffix")
        server.createContext("/releases/latest") { ex ->
            val body = """{"tag_name":"v1.0.0","assets":[{"name":"brave-v1.0.0-$suffix","browser_download_url":"$dlUrl"}]}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/download/brave-v1.0.0-$suffix") { ex ->
            ex.sendResponseHeaders(200, zipBytes.size.toLong())
            ex.responseBody.use { it.write(zipBytes) }
        }
        server.start()
        try {
            val runtimeRoot = File(tmpDir.toFile(), "runtime")
            val provisioner = DesktopSlimRuntimeProvisioner(
                httpClient = createTestHttpClient(),
                runtimeRoot = runtimeRoot,
                logger = RecordingDesktopLogger(),
                releaseApiUrl = loopbackUrl(port, "/releases/latest"),
            )
            assertNull(provisioner.findInstalled())
            val progressSeen = ArrayList<Int>()
            val installed = provisioner.ensureInstalled { progressSeen += it }
            assertNotNull(installed)
            assertEquals(DesktopBrowserKind.EMBEDDED, installed?.kind)
            assertTrue(File(installed?.executablePath.orEmpty()).isFile)
            assertTrue(progressSeen.contains(100))

            val discovered = DesktopSlimBrowserDiscovery.findPreferredBrowser(
                managedRuntimeRoot = runtimeRoot,
                isExecutable = { File(it).isFile },
            )
            assertNotNull(discovered)
            assertEquals(DesktopBrowserKind.EMBEDDED, discovered?.kind)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cdpTargetSelectionPrefersSpotifyTvAppUrl() {
        assertEquals("https://api-partner.spotify.com/tvapp?platform=vidaa", DesktopSpotifyTvBridgeScript.SPOTIFY_TV_URL)
        val targets = listOf(
            buildJsonObject { put("type", "page"); put("url", "about:blank"); put("id", "blank") },
            buildJsonObject { put("type", "page"); put("url", "https://open.spotify.com/"); put("id", "web") },
            buildJsonObject {
                put("type", "page")
                put("url", DesktopSpotifyTvBridgeScript.SPOTIFY_TV_URL)
                put("id", "tv")
            },
        )
        val selected = CdpHost.selectTargetPage(targets)
        assertNotNull(selected)
        assertEquals("tv", selected?.get("id")?.toString()?.trim('"'))
    }

    @Test
    fun spotifyTvAuthDeviceCodeFlowPollsPersistsAndRefreshesToken(@TempDir tmpDir: Path) = runBlocking {
        val tokenCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/oauth2/device/authorize") { ex ->
            val body = """{"device_code":"dev_123","user_code":"ABC123","verification_uri":"https://spotify.com/pair","verification_uri_complete":"https://spotify.com/pair?code=ABC123","expires_in":120,"interval":2}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/api/token") { ex ->
            val req = ex.requestBody.readBytes().decodeToString()
            val (code, body) = when {
                req.contains("grant_type=refresh_token") ->
                    200 to """{"access_token":"tv_access_2","refresh_token":"tv_refresh_2","expires_in":3600}"""
                tokenCalls.incrementAndGet() == 1 ->
                    400 to """{"error":"authorization_pending"}"""
                else ->
                    200 to """{"access_token":"tv_access_1","refresh_token":"tv_refresh_1","expires_in":3600}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val storage = File(tmpDir.toFile(), "tv-session.json")
            val auth = DesktopSpotifyTvAuth(
                httpClient = createTestHttpClient(),
                storageFile = storage,
                logger = RecordingDesktopLogger(),
                deviceAuthorizeUrl = loopbackUrl(port, "/oauth2/device/authorize"),
                tokenUrl = loopbackUrl(port, "/api/token"),
            )
            val prompt = auth.requestDeviceAuthorization()
            assertEquals("ABC123", prompt.userCode)
            assertEquals("https://spotify.com/pair?code=ABC123", prompt.verificationUrlComplete)

            val tokens = auth.pollDeviceAuthorization(prompt.copy(pollIntervalSec = 1))
            assertEquals("tv_access_1", tokens.accessToken)
            assertEquals("tv_refresh_1", tokens.refreshToken)
            assertEquals("tv_refresh_1", auth.loadRefreshToken())

            val refreshed = auth.refreshAccessToken("tv_refresh_1")
            assertEquals("tv_access_2", refreshed.accessToken)
            assertEquals("tv_refresh_2", refreshed.refreshToken)
            assertEquals("tv_refresh_2", auth.loadRefreshToken())

            // Verify DirectSpotifyBridgeHost authenticates directly from saved TV OAuth without sp_dc.
            val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val directHost = DirectSpotifyBridgeHost(
                tokenProvider = SpotifyDirectTokenProvider(createTestHttpClient(), null, RecordingDesktopLogger()),
                logger = RecordingDesktopLogger(),
                scope = bridgeScope,
                initialCookies = emptyList(),
                tvAuth = auth,
                initialTvToken = refreshed,
            )
            try {
                assertFalse(directHost.hasSessionCookie())
                assertTrue(directHost.hasSessionCredentials())
            } finally {
                directHost.close()
                bridgeScope.cancel()
            }

            auth.clearRefreshToken()
            assertNull(auth.loadRefreshToken())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun harmonyStateParserMapsTracksAdsRepeatAndRestrictions() {
        val raw = """
            {
              "item": {
                "kind": "TRACK",
                "uri": "spotify:track:abc123",
                "uid": "u1",
                "name": "we were in the bar",
                "artists": [{"uri": "spotify:artist:ov1", "name": "overtonight"}],
                "album": {"uri": "spotify:album:al1", "name": "we were in the bar", "images": [{"url": "https://i.scdn.co/image/test", "width": 640, "height": 640}]},
                "imageUrl": "https://i.scdn.co/image/test",
                "durationMs": 138000,
                "explicit": true,
                "mediaType": "audio"
              },
              "contextUri": "spotify:playlist:peak123",
              "contextName": "peak",
              "next": {"kind": "TRACK", "uri": "spotify:track:next1", "name": "Queen St", "artists": [{"uri": "spotify:artist:t1", "name": "twentythree"}], "durationMs": 128000},
              "isPaused": false,
              "isBuffering": false,
              "positionMs": 42000,
              "timestampMs": 1700000000000,
              "speed": 1.0,
              "shuffle": true,
              "repeat": "CONTEXT",
              "restrictions": {"canPause": true, "canResume": true, "canSeek": true, "canSkipNext": true, "canSkipPrevious": false}
            }
        """.trimIndent()
        val parsed = DesktopSpotifyTvPlayer.parseHarmonyPlayerState(Json.parseToJsonElement(raw) as JsonObject)
        assertNotNull(parsed)
        assertEquals("spotify:track:abc123", parsed?.item?.uri)
        assertEquals(ItemKind.TRACK, parsed?.item?.kind)
        assertEquals("overtonight", parsed?.item?.artists?.firstOrNull()?.name)
        assertEquals(Repeat.CONTEXT, parsed?.repeat)
        assertTrue(parsed?.shuffle == true)
        assertFalse(parsed?.restrictions?.canSkipPrevious == true)
        assertEquals("spotify:track:next1", parsed?.next?.uri)

        val adRaw = """{"item":{"kind":"AD","uri":"spotify:ad:ad99","name":"Sponsor","durationMs":30000},"isPaused":false,"isBuffering":false,"positionMs":1000,"timestampMs":1700000000000,"speed":1.0,"shuffle":false,"repeat":"OFF"}"""
        val adParsed = DesktopSpotifyTvPlayer.parseHarmonyPlayerState(Json.parseToJsonElement(adRaw) as JsonObject)
        assertEquals(ItemKind.AD, adParsed?.item?.kind)
    }

    @Test
    fun hostReportsClearErrorWhenCookiesOrBrowserAreMissingWithoutSpawningProcess(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = DesktopSlimChromiumAudioHost(
            paths = testPaths(tmpDir.toFile()),
            httpClient = OkHttpClient(),
            logger = RecordingDesktopLogger(),
            parentScope = scope,
            browserFinder = { null },
            runtimeProvisioner = null,
        )
        try {
            assertFalse(host.start(emptyList(), null, adBlockEnabled = true))
            assertTrue(host.status.value.lastError.orEmpty().contains("Spotify", ignoreCase = true))
            assertFalse(host.status.value.running)

            assertFalse(host.start(listOf(PassCookie("sp_dc", "test-cookie")), null, adBlockEnabled = true))
            assertTrue(host.status.value.lastError.orEmpty().contains("Spotify TV", ignoreCase = true))
            assertFalse(host.status.value.running)

            host.stop()
            assertFalse(host.status.value.enabled)
        } finally {
            host.close()
            scope.cancel()
        }
    }

    @Test
    fun awaitCdpEndpointSurvivesCleanLauncherHandoffAndFailsFastOnCrash() = runBlocking {
        // Case 1: Windows Edge/Chrome de-elevation launcher exits with code 0 before sibling binds CDP.
        val probeAttempts = AtomicInteger(0)
        val handoffOk = DesktopSlimChromiumAudioHost.awaitCdpEndpoint(
            probe = { probeAttempts.incrementAndGet() >= 4 },
            isLauncherAlive = { false },
            launcherExitCode = { 0 },
            timeoutMs = 5_000L,
            pollIntervalMs = 10L,
            handoffGraceMs = 1_000L,
        )
        assertTrue(handoffOk)
        assertEquals(4, probeAttempts.get())

        // Case 2: Process crashes with non-zero exit code and CDP never comes up -> returns false promptly.
        val crashOk = DesktopSlimChromiumAudioHost.awaitCdpEndpoint(
            probe = { false },
            isLauncherAlive = { false },
            launcherExitCode = { 13 },
            timeoutMs = 5_000L,
            pollIntervalMs = 10L,
            nonZeroExitGraceMs = 40L,
        )
        assertFalse(crashOk)
    }
}
