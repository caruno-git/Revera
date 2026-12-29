/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.runtime.DesktopPlaybackAdapters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class DesktopLibrespotServiceTest {
    private val noopLogger = RecordingDesktopLogger()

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

    private class FakeLibrespotBackend(
        override val isAvailable: Boolean = true,
        var premium: Boolean = true,
        var username: String = "tester",
        var openError: String = "",
    ) : DesktopLibrespotBackend {
        var connected = false
        var saved = false
        var lastAccessToken: String? = null
        var lastOpenedUri: String? = null
        var lastOpenedBitrate: Int = 0

        override fun connectCached(cacheDir: String): String {
            if (saved) connected = true
            return status(cacheDir)
        }

        override fun connectAccessToken(cacheDir: String, accessToken: String): String {
            lastAccessToken = accessToken
            connected = true
            saved = true
            return status(cacheDir)
        }

        override fun status(cacheDir: String): String =
            """{"connected":$connected,"premium":${connected && premium},"username":"${if (connected) username else ""}","hasSavedCredentials":$saved,"error":"$openError"}"""

        override fun disconnect(cacheDir: String, clearSaved: Boolean) {
            connected = false
            if (clearSaved) saved = false
        }

        override fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder? {
            lastOpenedUri = trackUri
            lastOpenedBitrate = preferredBitrateKbps
            if (openError.isNotEmpty()) return null
            return FakePcmDecoder()
        }

        override fun lastError(): String = openError
    }

    private class FakePcmDecoder : PcmAudioDecoder {
        override val info = AudioStreamInfo(
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = 16,
            durationMs = 120_000L,
            bitrateKbps = 320,
            codec = "vorbis",
            container = "ogg",
            decoderBackend = "Spotify Native (librespot)",
        )

        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int = 0
        override fun seekMs(positionMs: Long): Boolean = true
        override fun close() = Unit
    }

    @Test
    fun oauthPkceFlowExchangesCodeAndConnectsPremiumSession(@TempDir tmpDir: Path) = runBlocking {
        val tokenServer = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val tokenPort = tokenServer.localPort
        val callbackPort = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val capturedTokenBody = AtomicReference("")

        val tokenJob = async(Dispatchers.IO) {
            tokenServer.use { srv ->
                srv.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                    var contentLen = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    val buf = CharArray(contentLen)
                    var read = 0
                    while (read < contentLen) {
                        val n = reader.read(buf, read, contentLen - read)
                        if (n <= 0) break
                        read += n
                    }
                    capturedTokenBody.set(String(buf, 0, read))
                    val json = """{"access_token":"tok-streaming-320","token_type":"Bearer","expires_in":3600}"""
                    val bytes = json.toByteArray(StandardCharsets.UTF_8)
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII),
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }

        val backend = FakeLibrespotBackend(premium = true, username = "komarov")
        val http = OkHttpClient()
        val service = DesktopLibrespotService(
            paths = testPaths(File(tmpDir.toFile(), "oauth")),
            httpClient = http,
            logger = noopLogger,
            backend = backend,
            tokenUrl = "http://127.0.0.1:$tokenPort/api/token",
            callbackPort = callbackPort,
        )

        val capturedAuthUrl = AtomicReference("")
        val authJob = async(Dispatchers.IO) {
            service.authorizeInteractive { url ->
                capturedAuthUrl.set(url)
                true
            }
        }

        while (capturedAuthUrl.get().isEmpty()) delay(20)
        assertTrue(capturedAuthUrl.get().contains("scope=streaming"))
        assertTrue(capturedAuthUrl.get().contains("code_challenge_method=S256"))

        http.newCall(Request.Builder().url("http://127.0.0.1:$callbackPort/login?code=test-pkce-code").get().build())
            .execute()
            .use { resp -> assertEquals(200, resp.code) }

        val status = authJob.await()
        tokenJob.await()

        assertTrue(status.isPremiumReady)
        assertEquals("komarov", status.username)
        assertEquals("tok-streaming-320", backend.lastAccessToken)
        assertTrue(capturedTokenBody.get().contains("code=test-pkce-code"))
        assertTrue(capturedTokenBody.get().contains("code_verifier="))

        val decoder = service.openTrackDecoder("spotify:track:6yZzK6O3NRSv5TxcQMFmX3", DesktopAudioQuality.HIGH, dataSaver = false)
        assertEquals("vorbis", decoder.info.codec)
        assertEquals(320, backend.lastOpenedBitrate)
        decoder.close()
        service.close()
    }

    @Test
    fun premiumRoutesToLibrespotWhileFreeSkipsToFallback(@TempDir tmpDir: Path) = runBlocking {
        val paths = testPaths(File(tmpDir.toFile(), "routing"))
        val premiumBackend = FakeLibrespotBackend(premium = true).apply {
            connectAccessToken(paths.dataDir.absolutePath, "tok-prem")
        }
        val premiumService = DesktopLibrespotService(
            paths = paths,
            httpClient = OkHttpClient(),
            logger = noopLogger,
            backend = premiumBackend,
        )
        assertTrue(premiumService.isPremiumReady)

        val settingsStore = object : DesktopSettingsStore {
            private val flow = MutableStateFlow(DesktopSettings())
            override val settings: StateFlow<DesktopSettings> = flow
            override fun current(): DesktopSettings = flow.value
            override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
                val next = transform(flow.value)
                flow.value = next
                return next
            }
            override suspend fun reset(): DesktopSettings = update { DesktopSettings() }
            override suspend fun reload(): DesktopSettings = flow.value
        }
        val emptyDownloads = object : DesktopDownloadManager {
            override val items = MutableStateFlow<List<DesktopDownloadItem>>(emptyList())
            override suspend fun enqueue(track: DesktopAudioTrack, preferredSourceId: String?): DesktopDownloadItem =
                error("unused")
            override suspend fun retry(trackId: String, alternateSourceId: String?) = Unit
            override suspend fun retryAllFailed(): Int = 0
            override suspend fun cancel(trackId: String) = Unit
            override suspend fun remove(trackId: String, deleteFile: Boolean) = Unit
            override fun downloadedTrack(trackId: String): DesktopDownloadItem? = null
            override fun close() = Unit
        }
        val fallbackExt = object : DesktopExtensionHost {
            override val extensions = MutableStateFlow<List<DesktopExtensionRecord>>(emptyList())
            override val logs = MutableStateFlow<List<DesktopExtensionLogEntry>>(emptyList())
            override val ready = MutableStateFlow(true)
            override suspend fun initialize() = Unit
            override suspend fun installZip(zipFile: File, grantAll: Boolean): DesktopExtensionRecord = error("unused")
            override suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean): DesktopExtensionRecord =
                error("unused")
            override suspend fun uninstall(extensionId: String) = Unit
            override suspend fun setEnabled(extensionId: String, enabled: Boolean) = Unit
            override fun getSetting(extensionId: String, key: String): String? = null
            override fun setSetting(extensionId: String, key: String, jsonValue: String) = Unit
            override suspend fun resolveAudio(
                track: TrackInfo,
                ahead: Boolean,
                preferredExtensionId: String?,
            ): AudioStream = AudioStream(
                url = "https://fallback.example/audio.m4a",
                headers = emptyMap(),
                mimeType = "audio/mp4",
                durationMs = 90_000L,
                providerId = "fallback.ext",
                codec = "aac",
            )
            override suspend fun resolveDownload(
                track: TrackInfo,
                preferredExtensionId: String?,
            ): List<Pair<String, AudioStream>> = emptyList()
            override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? = null
            override fun audioSourceIds(): List<String> = listOf("fallback.ext")
            override fun downloadSourceIds(): List<String> = emptyList()
            override fun lyricsSourceIds(): List<String> = emptyList()
            override fun logsFor(extensionId: String): List<DesktopExtensionLogEntry> = emptyList()
            override fun clearLogs(extensionId: String?) = Unit
            override fun close() = Unit
        }

        val track = DesktopAudioTrack(
            id = "6yZzK6O3NRSv5TxcQMFmX3",
            uri = "spotify:track:6yZzK6O3NRSv5TxcQMFmX3",
            title = "they'll post it online",
            artist = "overtonight",
            source = DesktopTrackSource.SPOTIFY_WEB,
        )

        val resolvedPremium = DesktopPlaybackAdapters.resolveStreamForEngine(
            track = track,
            ahead = false,
            downloads = emptyDownloads,
            settingsStore = settingsStore,
            extensions = fallbackExt,
            routingToExtension = AtomicBoolean(false),
            librespotService = premiumService,
        )
        assertEquals("librespot://spotify:track:6yZzK6O3NRSv5TxcQMFmX3", resolvedPremium.streamUrl)
        assertEquals(DesktopLibrespotService.PROVIDER_ID, resolvedPremium.sourceExtensionId)
        assertEquals(320, resolvedPremium.bitrateKbps)

        val freeBackend = FakeLibrespotBackend(premium = false).apply {
            connectAccessToken(paths.dataDir.absolutePath, "tok-free")
        }
        val freeService = DesktopLibrespotService(
            paths = paths,
            httpClient = OkHttpClient(),
            logger = noopLogger,
            backend = freeBackend,
        )
        assertFalse(freeService.isPremiumReady)

        val resolvedFree = DesktopPlaybackAdapters.resolveStreamForEngine(
            track = track,
            ahead = false,
            downloads = emptyDownloads,
            settingsStore = settingsStore,
            extensions = fallbackExt,
            routingToExtension = AtomicBoolean(false),
            librespotService = freeService,
        )
        assertEquals("https://fallback.example/audio.m4a", resolvedFree.streamUrl)
        assertNotNull(resolvedFree.sourceExtensionId)

        premiumService.close()
        freeService.close()
    }

    @Test
    fun oauthCallbackReportsRealFailureInsteadOfFalseConnectedPage(@TempDir tmpDir: Path) = runBlocking {
        val tokenServer = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val tokenPort = tokenServer.localPort
        val callbackPort = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        val tokenJob = async(Dispatchers.IO) {
            tokenServer.use { srv ->
                srv.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                    var contentLen = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLen > 0) reader.read(CharArray(contentLen))
                    val json = """{"access_token":"tok-bad","token_type":"Bearer","expires_in":3600}"""
                    val bytes = json.toByteArray(StandardCharsets.UTF_8)
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII),
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }

        val failingBackend = object : DesktopLibrespotBackend {
            override val isAvailable: Boolean = true
            override fun connectCached(cacheDir: String): String = status(cacheDir)
            override fun connectAccessToken(cacheDir: String, accessToken: String): String =
                """{"connected":false,"premium":false,"username":"","hasSavedCredentials":false,"error":"Spotify AP rejected token"}"""
            override fun status(cacheDir: String): String =
                """{"connected":false,"premium":false,"username":"","hasSavedCredentials":false,"error":"Spotify AP rejected token"}"""
            override fun disconnect(cacheDir: String, clearSaved: Boolean) = Unit
            override fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder? = null
            override fun lastError(): String = "Spotify AP rejected token"
        }

        val http = OkHttpClient()
        val service = DesktopLibrespotService(
            paths = testPaths(File(tmpDir.toFile(), "oauth-fail")),
            httpClient = http,
            logger = noopLogger,
            backend = failingBackend,
            tokenUrl = "http://127.0.0.1:$tokenPort/api/token",
            callbackPort = callbackPort,
        )

        val launched = AtomicBoolean(false)
        val authJob = async(Dispatchers.IO) {
            service.authorizeInteractive {
                launched.set(true)
                true
            }
        }
        while (!launched.get()) delay(20)

        var callbackBody = ""
        http.newCall(Request.Builder().url("http://127.0.0.1:$callbackPort/login?code=fail-code").get().build())
            .execute()
            .use { resp ->
                assertEquals(200, resp.code)
                callbackBody = resp.body.string()
            }

        val status = authJob.await()
        tokenJob.await()

        assertFalse(status.connected)
        assertTrue(status.lastError.orEmpty().contains("Spotify AP rejected token"))
        assertTrue(callbackBody.contains("Authorization Failed"))
        assertTrue(callbackBody.contains("Spotify AP rejected token"))
        assertFalse(callbackBody.contains("Revera Connected"))
        service.close()
    }
}
