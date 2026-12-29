/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DesktopSlimWidevineAndFirefoxTest {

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

    private fun buildTestCrx3(entries: Map<String, ByteArray>): ByteArray {
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                for ((name, bytes) in entries) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
            baos.toByteArray()
        }
        val fakeHeader = ByteArray(24) { 0x42 }
        return ByteArrayOutputStream().use { out ->
            out.write("Cr24".toByteArray(Charsets.US_ASCII))
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(3).putInt(fakeHeader.size).array())
            out.write(fakeHeader)
            out.write(zipBytes)
            out.toByteArray()
        }
    }

    @Test
    fun discoveryFindsBraveOriginAndFirefoxAndPrefersBundledWidevineBrowsers() {
        val braveOriginWin = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Windows 11",
            env = { key -> if (key == "LOCALAPPDATA") """C:\Users\Test\AppData\Local""" else null },
            isExecutable = { it.endsWith("""BraveSoftware\Brave-Origin\Application\brave.exe""", ignoreCase = true) },
        )
        assertNotNull(braveOriginWin)
        assertEquals(DesktopBrowserKind.BRAVE, braveOriginWin?.kind)

        val chromeBeforeBrave = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Windows 11",
            env = { key -> if (key == "PROGRAMFILES") """C:\Program Files""" else null },
            isExecutable = {
                it.endsWith("""Google\Chrome\Application\chrome.exe""", ignoreCase = true) ||
                    it.endsWith("""BraveSoftware\Brave-Browser\Application\brave.exe""", ignoreCase = true)
            },
        )
        assertEquals(DesktopBrowserKind.CHROME, chromeBeforeBrave?.kind)

        val firefoxWin = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Windows 11",
            env = { key -> if (key == "PROGRAMFILES") """C:\Program Files""" else null },
            isExecutable = { it.endsWith("""Mozilla Firefox\firefox.exe""", ignoreCase = true) },
        )
        assertNotNull(firefoxWin)
        assertEquals(DesktopBrowserKind.FIREFOX, firefoxWin?.kind)

        val firefoxLinux = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            osName = "Linux",
            env = { key -> if (key == "PATH") "/usr/bin" else null },
            isExecutable = { it == "/usr/bin/firefox" || it.endsWith("firefox") },
        )
        assertEquals(DesktopBrowserKind.FIREFOX, firefoxLinux?.kind)

        val zenOverride = DesktopSlimBrowserDiscovery.findPreferredBrowser(
            overridePath = """C:\Program Files\Zen Browser\zen.exe""",
            osName = "Windows 11",
            isExecutable = { it.endsWith("zen.exe", ignoreCase = true) },
        )
        assertEquals(DesktopBrowserKind.FIREFOX, zenOverride?.kind)
    }

    @Test
    fun slimCommandAddsBraveFlagsAndUsesBiDiCommandForFirefox(@TempDir tmpDir: Path) {
        val profile = File(tmpDir.toFile(), "profile")

        val brave = DesktopBrowserInfo(DesktopBrowserKind.EMBEDDED, "Built-in Engine", """C:\Revera\brave.exe""")
        val braveArgs = DesktopSlimChromiumProcess.buildSlimCommand(brave, profile, port = 42001, platform = DesktopPlatform.WINDOWS)
        assertTrue(braveArgs.contains("--disable-brave-extension"))
        assertTrue(braveArgs.contains("--disable-brave-update"))
        assertTrue(braveArgs.contains("--headless=new"))

        val edge = DesktopBrowserInfo(DesktopBrowserKind.EDGE, "Microsoft Edge", """C:\Edge\msedge.exe""")
        val edgeArgs = DesktopSlimChromiumProcess.buildSlimCommand(edge, profile, port = 42001, platform = DesktopPlatform.WINDOWS)
        assertFalse(edgeArgs.contains("--disable-brave-extension"))

        val firefox = DesktopBrowserInfo(DesktopBrowserKind.FIREFOX, "Mozilla Firefox", """C:\Mozilla Firefox\firefox.exe""")
        val ffArgs = DesktopSlimChromiumProcess.buildSlimCommand(firefox, profile, port = 42002, platform = DesktopPlatform.WINDOWS)
        assertEquals(
            listOf(
                firefox.executablePath,
                "--headless",
                "--no-remote",
                "--profile",
                profile.absolutePath,
                "--remote-debugging-port",
                "42002",
                "about:blank",
            ),
            ffArgs,
        )
    }

    @Test
    fun widevineProvisionerDownloadsCrx3StagesForBraveAndFlattensForFirefox(@TempDir tmpDir: Path) = runBlocking {
        val root = tmpDir.toFile()
        val manifestJson = """{"version":"4.10.3112.0","name":"WidevineCdm"}""".toByteArray(Charsets.UTF_8)
        val winCrx = buildTestCrx3(
            mapOf(
                "manifest.json" to manifestJson,
                "LICENSE" to "license".toByteArray(Charsets.UTF_8),
                "_platform_specific/win_x64/widevinecdm.dll" to "fake-dll-binary".toByteArray(Charsets.UTF_8),
                "_platform_specific/win_x64/widevinecdm.dll.sig" to "fake-sig".toByteArray(Charsets.UTF_8),
            ),
        )
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val port = server.address.port
        val baseUrl = loopbackUrl(port, "/dl/")
        server.createContext("/omaha") { ex ->
            val body = (
                ")]}'\n" +
                    """{"response":{"app":[{"updatecheck":{"status":"ok","urls":{"url":[{"codebase":"$baseUrl"}]},"manifest":{"version":"4.10.3112.0","packages":{"package":[{"name":"widevine.crx3"}]}}}}]}}"""
                ).toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/dl/widevine.crx3") { ex ->
            ex.sendResponseHeaders(200, winCrx.size.toLong())
            ex.responseBody.use { it.write(winCrx) }
        }
        server.start()
        try {
            val runtimeRoot = File(root, "runtime")
            val provisioner = DesktopSlimWidevineProvisioner(
                httpClient = createTestHttpClient(),
                runtimeRoot = runtimeRoot,
                logger = RecordingDesktopLogger(),
                omahaApiUrl = loopbackUrl(port, "/omaha"),
                osName = "Windows 11",
                osArch = "amd64",
                env = { null },
                userHome = File(root, "empty-home").path,
            )

            // 1. Brave / Built-in Engine profile gets Local State opt-in + WidevineCdm/<ver>/_platform_specific/...
            val braveProfile = File(root, "brave-profile").apply { mkdirs() }
            File(braveProfile, "Local State").writeText("""{"existing_key":123}""")
            val braveBrowser = DesktopBrowserInfo(DesktopBrowserKind.EMBEDDED, "Built-in Engine", File(root, "engine/brave.exe").path)
            assertTrue(provisioner.ensureWidevineInProfile(braveProfile, braveBrowser))

            val localState = Json.parseToJsonElement(File(braveProfile, "Local State").readText()).jsonObject
            assertEquals("123", localState["existing_key"]?.jsonPrimitive?.content)
            assertEquals(true, localState["brave"]?.jsonObject?.get("widevine_opted_in")?.jsonPrimitive?.booleanOrNull)
            assertTrue(File(braveProfile, "WidevineCdm/4.10.3112.0/_platform_specific/win_x64/widevinecdm.dll").isFile)
            assertTrue(File(braveProfile, "WidevineCdm/4.10.3112.0/manifest.json").isFile)

            // 2. Firefox profile reuses cached CDM and flattens into gmp-widevinecdm/<ver>/ + user.js
            val ffProfile = File(root, "ff-profile").apply { mkdirs() }
            val ffBrowser = DesktopBrowserInfo(DesktopBrowserKind.FIREFOX, "Mozilla Firefox", File(root, "ff/firefox.exe").path)
            assertTrue(provisioner.ensureWidevineInProfile(ffProfile, ffBrowser))

            assertTrue(File(ffProfile, "gmp-widevinecdm/4.10.3112.0/widevinecdm.dll").isFile)
            assertTrue(File(ffProfile, "gmp-widevinecdm/4.10.3112.0/widevinecdm.dll.sig").isFile)
            assertTrue(File(ffProfile, "gmp-widevinecdm/4.10.3112.0/manifest.json").isFile)
            val userJs = File(ffProfile, "user.js").readText()
            assertTrue(userJs.contains("""user_pref("media.eme.enabled", true);"""))
            assertTrue(userJs.contains("""user_pref("media.gmp-widevinecdm.version", "4.10.3112.0");"""))
            assertTrue(userJs.contains("""user_pref("media.gmp-widevinecdm.abi", "x86_64-msvc-x64");"""))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun widevineProvisionerWritesLinuxHintAndRejectsUnsafeCrxPaths(@TempDir tmpDir: Path) {
        val root = tmpDir.toFile()
        val wvRoot = File(root, "WidevineCdm")
        val verDir = File(wvRoot, "4.10.3112.0").apply { mkdirs() }
        DesktopSlimWidevineProvisioner.writeLinuxHintIfNeeded(wvRoot, verDir, DesktopPlatform.LINUX)
        val hintFile = File(wvRoot, "latest-component-updated-widevine-cdm")
        assertTrue(hintFile.isFile)
        val hintJson = Json.parseToJsonElement(hintFile.readText()).jsonObject
        assertEquals(verDir.canonicalPath, hintJson["Path"]?.jsonPrimitive?.content)

        val evilCrx = buildTestCrx3(mapOf("../escape.txt" to "nope".toByteArray()))
        val evilFile = File(root, "evil.crx3").apply { writeBytes(evilCrx) }
        assertThrows(IOException::class.java) {
            DesktopSlimWidevineProvisioner.extractCrxOrZipSafely(evilFile, File(root, "dest"))
        }
        assertNull(DesktopSlimWidevineProvisioner.parseOmahaResponse(""")]}'\n{"response":{"app":[{"updatecheck":{"status":"noupdate"}}]}}"""))
    }

    @Test
    fun startPairingRestartsStoppedWorkerWithoutSelfCancellation(@TempDir tmpDir: Path) = runBlocking {
        val tokenCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/oauth2/device/authorize") { ex ->
            val body = """{"device_code":"dev_pair","user_code":"PAIR99","verification_uri":"https://spotify.com/pair","verification_uri_complete":"https://spotify.com/pair?code=PAIR99","expires_in":120,"interval":1}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/api/token") { ex ->
            val count = tokenCalls.incrementAndGet()
            val body = """{"access_token":"tv_acc_$count","refresh_token":"tv_ref_$count","expires_in":3600}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val port = server.address.port
            val paths = testPaths(tmpDir.toFile())
            val http = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val tvAuth = DesktopSpotifyTvAuth(
                httpClient = http,
                storageFile = File(paths.dataDir, DesktopSpotifyTvAuth.TV_SESSION_FILE_NAME),
                logger = logger,
                deviceAuthorizeUrl = loopbackUrl(port, "/oauth2/device/authorize"),
                tokenUrl = loopbackUrl(port, "/api/token"),
            )
            val finderInvocations = AtomicInteger(0)
            val host = DesktopSlimChromiumAudioHost(
                paths = paths,
                httpClient = OkHttpClient(),
                logger = logger,
                parentScope = scope,
                browserFinder = {
                    finderInvocations.incrementAndGet()
                    null
                },
                runtimeProvisioner = null,
                tvAuth = tvAuth,
            )
            try {
                // Worker is stopped (_tvPlayer == null). Start pairing: after poll approves,
                // startPairing must automatically invoke start() rather than stopping with the
                // stale "toggle audio worker off and back on" error.
                val pending = host.startPairing(openBrowserUrl = { true })
                assertEquals("PAIR99", pending.pairingCode)
                assertTrue(pending.pairingRequired)

                val deadline = System.currentTimeMillis() + 6_000L
                while (System.currentTimeMillis() < deadline && finderInvocations.get() == 0) {
                    delay(50L)
                }
                assertEquals(1, finderInvocations.get(), "startPairing must automatically invoke start() when worker was stopped")
                assertEquals("tv_ref_1", tvAuth.loadRefreshToken())
                // Wait briefly for start() to finish publishing its final status.
                delay(150L)
                val finalStatus = host.status.value
                assertFalse(finalStatus.pairingRequired)
                assertNull(finalStatus.pairingCode)
                assertFalse(finalStatus.lastError.orEmpty().contains("toggle audio worker", ignoreCase = true))
            } finally {
                host.close()
            }
        } finally {
            scope.cancel()
            server.stop(0)
        }
    }
}
