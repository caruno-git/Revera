/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.createTestHttpClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DesktopBuiltinAudioResolverTest {

    @Test
    fun `extractDirectVideoId recognizes ytmusic URIs and YouTube watch links`() {
        val ytmTrack = TrackInfo(
            id = "CHIWNDAwTqQ",
            uri = "ytmusic:track:CHIWNDAwTqQ",
            title = "Enter Sandman",
            artist = "Metallica",
            artists = listOf("Metallica"),
            album = "Metallica",
            durationMs = 331_000L,
        )
        assertEquals("CHIWNDAwTqQ", DesktopBuiltinAudioResolver.extractDirectVideoId(ytmTrack))

        val spotifyTrack = TrackInfo(
            id = "5sICkBXVmaCQk5aISGR3x1",
            uri = "spotify:track:5sICkBXVmaCQk5aISGR3x1",
            title = "Enter Sandman",
            artist = "Metallica",
            artists = listOf("Metallica"),
            album = "Metallica",
            durationMs = 331_000L,
        )
        assertNull(DesktopBuiltinAudioResolver.extractDirectVideoId(spotifyTrack))
    }

    @Test
    fun `rankCandidates prefers exact studio match over slowed remix and mismatched duration`() {
        val track = TrackInfo(
            id = "t1",
            uri = "spotify:track:t1",
            title = "Enter Sandman",
            artist = "Metallica",
            artists = listOf("Metallica"),
            album = "Metallica",
            durationMs = 331_000L,
        )
        val candidates = listOf(
            DesktopBuiltinAudioResolver.SearchCandidate("aaaaaaaaaaa", "Enter Sandman (Slowed + Reverb)", "RemixChannel · 4:10", 250_000L),
            DesktopBuiltinAudioResolver.SearchCandidate("bbbbbbbbbbb", "Enter Sandman (Live Cover)", "Someone · 6:45", 405_000L),
            DesktopBuiltinAudioResolver.SearchCandidate("CHIWNDAwTqQ", "Enter Sandman", "Metallica · Metallica · 5:31", 331_000L),
        )
        val ranked = DesktopBuiltinAudioResolver.rankCandidates(track, candidates)
        assertEquals("CHIWNDAwTqQ", ranked.first().videoId)
    }

    @Test
    fun `selectSymphoniaCompatibleFormat strictly prefers MP4 AAC over Opus and honors compact mode`() {
        val formats = listOf(
            DesktopBuiltinAudioResolver.AudioFormatCandidate(251, "https://example.invalid/opus", """audio/webm; codecs="opus"""", 143_000, 48_000, 200_000L),
            DesktopBuiltinAudioResolver.AudioFormatCandidate(139, "https://example.invalid/aac48", """audio/mp4; codecs="mp4a.40.5"""", 50_000, 22_050, 200_000L),
            DesktopBuiltinAudioResolver.AudioFormatCandidate(140, "https://example.invalid/aac128", """audio/mp4; codecs="mp4a.40.2"""", 131_000, 44_100, 200_000L),
        )
        val standard = DesktopBuiltinAudioResolver.selectSymphoniaCompatibleFormat(formats, preferCompact = false)
        assertEquals(140, standard?.itag)

        val compact = DesktopBuiltinAudioResolver.selectSymphoniaCompatibleFormat(formats, preferCompact = true)
        assertEquals(139, compact?.itag)

        val opusOnly = listOf(formats.first())
        assertNull(DesktopBuiltinAudioResolver.selectSymphoniaCompatibleFormat(opusOnly, preferCompact = false))
    }

    @Test
    fun `resolve searches InnerTube selects MP4 AAC stream and caches subsequent lookups`() = runBlocking {
        val searchCalls = AtomicInteger(0)
        val playerCalls = AtomicInteger(0)
        val server = StubInnerTubeServer { path ->
            when {
                path.startsWith("/search") -> {
                    searchCalls.incrementAndGet()
                    StubResponse(body = SEARCH_ENTER_SANDMAN_JSON)
                }
                path.startsWith("/player") -> {
                    playerCalls.incrementAndGet()
                    StubResponse(
                        body = """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":251,"url":"https://cdn.example.invalid/opus","mimeType":"audio/webm; codecs=\"opus\"","bitrate":145000,"audioSampleRate":"48000","approxDurationMs":"331000"},{"itag":140,"url":"https://cdn.example.invalid/aac140","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":131000,"audioSampleRate":"44100","approxDurationMs":"331000"}]}}""",
                    )
                }
                else -> StubResponse(body = "{}")
            }
        }
        server.use { srv ->
            val base = "http://127.0.0.1:${srv.port}"
            val httpClient = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = httpClient,
                logger = logger,
                searchEndpointUrl = "$base/search",
                playerEndpointUrl = "$base/player",
                losslessResolver = null,
                soundCloudFallback = DesktopSoundCloudAudioFallback(
                    httpClient = httpClient,
                    logger = logger,
                    clientIdOverride = "stubClientId1234567890",
                    homeUrl = "$base/sc-empty",
                    apiBaseUrl = "$base/sc-empty",
                ),
            )
            val track = TrackInfo(
                id = "5sICkBXVmaCQk5aISGR3x1",
                uri = "spotify:track:5sICkBXVmaCQk5aISGR3x1",
                title = "Enter Sandman",
                artist = "Metallica",
                artists = listOf("Metallica"),
                album = "Metallica",
                durationMs = 331_000L,
            )

            val first = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertNotNull(first)
            assertEquals("https://cdn.example.invalid/aac140", first?.url)
            assertEquals("audio/mp4", first?.mimeType)
            assertEquals("aac", first?.codec)
            assertEquals(44_100, first?.sampleRate)
            assertEquals(DesktopBuiltinAudioResolver.PROVIDER_ID, first?.providerId)
            assertTrue(first?.headers?.containsKey("User-Agent") == true)

            val second = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertEquals(first?.url, second?.url)
            assertEquals(1, searchCalls.get(), "Video ID lookup must be cached")
            assertEquals(1, playerCalls.get(), "Resolved stream URL must be cached")
        }
    }

    @Test
    fun `invalidateStream evicts cached stream URL so retry fetches fresh player URL`() = runBlocking {
        val searchCalls = AtomicInteger(0)
        val playerCalls = AtomicInteger(0)
        val server = StubInnerTubeServer { path ->
            when {
                path.startsWith("/search") -> {
                    searchCalls.incrementAndGet()
                    StubResponse(body = SEARCH_ENTER_SANDMAN_JSON)
                }
                path.startsWith("/player") -> {
                    val callNo = playerCalls.incrementAndGet()
                    StubResponse(
                        body = """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":140,"url":"https://cdn.example.invalid/aac-$callNo","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":131000,"audioSampleRate":"44100","approxDurationMs":"331000"}]}}""",
                    )
                }
                else -> StubResponse(status = 404, body = "{}")
            }
        }
        server.use { srv ->
            val base = "http://127.0.0.1:${srv.port}"
            val httpClient = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = httpClient,
                logger = logger,
                searchEndpointUrl = "$base/search",
                playerEndpointUrl = "$base/player",
                losslessResolver = null,
                soundCloudFallback = DesktopSoundCloudAudioFallback(
                    httpClient = httpClient,
                    logger = logger,
                    clientIdOverride = "stubClientId1234567890",
                    homeUrl = "$base/sc-empty",
                    apiBaseUrl = "$base/sc-empty",
                ),
            )
            val track = TrackInfo(
                id = "5sICkBXVmaCQk5aISGR3x1",
                uri = "spotify:track:5sICkBXVmaCQk5aISGR3x1",
                title = "Enter Sandman",
                artist = "Metallica",
                artists = listOf("Metallica"),
                album = "Metallica",
                durationMs = 331_000L,
            )

            val first = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertEquals("https://cdn.example.invalid/aac-1", first?.url)

            resolver.invalidateStream(track)

            val refreshed = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertEquals("https://cdn.example.invalid/aac-2", refreshed?.url)
            assertEquals(1, searchCalls.get(), "Video ID cache should be reused after stream invalidation")
            assertEquals(2, playerCalls.get(), "Invalidated stream must re-query player endpoint")
        }
    }

    @Test
    fun `resolve falls back to HLS audio variant when player returns hlsManifestUrl without direct AAC`() = runBlocking {
        lateinit var baseUrl: String
        val server = StubInnerTubeServer { path ->
            when {
                path.startsWith("/search") -> StubResponse(body = SEARCH_ENTER_SANDMAN_JSON)
                path.startsWith("/player") -> StubResponse(
                    body = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"lengthSeconds":"331"},"streamingData":{"adaptiveFormats":[{"itag":251,"url":"https://cdn.example.invalid/opus","mimeType":"audio/webm; codecs=\"opus\"","bitrate":145000}],"hlsManifestUrl":"$baseUrl/hls/master.m3u8"}}""",
                )
                path == "/hls/master.m3u8" -> StubResponse(
                    contentType = "application/vnd.apple.mpegurl",
                    body = """
                        #EXTM3U
                        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="English",DEFAULT=YES,AUTOSELECT=YES,URI="audio/itag/234/index.m3u8"
                        #EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO="234",RESOLUTION=1280x720
                        video/720p.m3u8
                    """.trimIndent(),
                )
                else -> StubResponse(status = 404, body = "{}")
            }
        }
        server.use { srv ->
            baseUrl = "http://127.0.0.1:${srv.port}"
            val httpClient = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = httpClient,
                logger = logger,
                searchEndpointUrl = "$baseUrl/search",
                playerEndpointUrl = "$baseUrl/player",
                losslessResolver = null,
                soundCloudFallback = DesktopSoundCloudAudioFallback(
                    httpClient = httpClient,
                    logger = logger,
                    clientIdOverride = "stubClientId1234567890",
                    homeUrl = "$baseUrl/sc-empty",
                    apiBaseUrl = "$baseUrl/sc-empty",
                ),
            )
            val track = TrackInfo(
                id = "5sICkBXVmaCQk5aISGR3x1",
                uri = "spotify:track:5sICkBXVmaCQk5aISGR3x1",
                title = "Enter Sandman",
                artist = "Metallica",
                artists = listOf("Metallica"),
                album = "Metallica",
                durationMs = 331_000L,
            )

            val stream = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertNotNull(stream)
            assertEquals("$baseUrl/hls/audio/itag/234/index.m3u8", stream?.url)
            assertEquals(DesktopHlsAudioFetcher.HLS_MIME_TYPE, stream?.mimeType)
            assertEquals("aac", stream?.codec)
            assertEquals(331_000L, stream?.durationMs)
            assertEquals(DesktopBuiltinAudioResolver.PROVIDER_ID, stream?.providerId)
            assertTrue(HlsLiveDecoder.isHlsUrl(stream?.url.orEmpty(), stream?.mimeType))
        }
    }

    @Test
    fun `resolve falls back to SoundCloud when InnerTube returns 403 or empty results`() = runBlocking {
        lateinit var baseUrl: String
        val server = StubInnerTubeServer { path ->
            when {
                path.startsWith("/search") -> StubResponse(status = 403, body = """{"error":"forbidden"}""")
                path.startsWith("/player") -> StubResponse(status = 403, body = """{"error":"forbidden"}""")
                path.startsWith("/sc-api/search/tracks") -> StubResponse(
                    body = """{"collection":[{"id":101,"title":"Enter Sandman","duration":331000,"full_duration":331000,"policy":"ALLOW","user":{"username":"Metallica"},"media":{"transcodings":[{"url":"$baseUrl/sc-media/101/mp3","snipped":false,"preset":"mp3_0_0","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}]}}]}""",
                )
                path.startsWith("/sc-media/101/mp3") -> StubResponse(
                    body = """{"url":"https://cf-media.sndcdn.example/sandman.128.mp3"}""",
                )
                else -> StubResponse(status = 404, body = "{}")
            }
        }
        server.use { srv ->
            baseUrl = "http://127.0.0.1:${srv.port}"
            val httpClient = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val scFallback = DesktopSoundCloudAudioFallback(
                httpClient = httpClient,
                logger = logger,
                clientIdOverride = "testClientId1234567890",
                homeUrl = "$baseUrl/sc-home",
                apiBaseUrl = "$baseUrl/sc-api",
            )
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = httpClient,
                logger = logger,
                searchEndpointUrl = "$baseUrl/search",
                playerEndpointUrl = "$baseUrl/player",
                losslessResolver = null,
                soundCloudFallback = scFallback,
            )
            val track = TrackInfo(
                id = "5sICkBXVmaCQk5aISGR3x1",
                uri = "spotify:track:5sICkBXVmaCQk5aISGR3x1",
                title = "Enter Sandman",
                artist = "Metallica",
                artists = listOf("Metallica"),
                album = "Metallica",
                durationMs = 331_000L,
            )

            val stream = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertNotNull(stream)
            assertEquals("https://cf-media.sndcdn.example/sandman.128.mp3", stream?.url)
            assertEquals("audio/mpeg", stream?.mimeType)
            assertEquals("mp3", stream?.codec)
            assertEquals(DesktopSoundCloudAudioFallback.PROVIDER_ID, stream?.providerId)
        }
    }

    private data class StubResponse(
        val status: Int = 200,
        val contentType: String = "application/json",
        val body: String,
    )

    private class StubInnerTubeServer(
        private val handler: (path: String) -> StubResponse,
    ) : Closeable {
        private val running = AtomicBoolean(true)
        private val socket = ServerSocket().apply {
            reuseAddress = true
            soTimeout = 200
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        val port: Int = socket.localPort
        private val thread = Thread({
            while (running.get()) {
                val client = try { socket.accept() } catch (_: Exception) { continue }
                client.use { conn ->
                    val input = conn.getInputStream()
                    val headerBuf = StringBuilder()
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBuf.append(b.toChar())
                        val len = headerBuf.length
                        if (len >= 4 && headerBuf.endsWith("\r\n\r\n")) break
                    }
                    val lines = headerBuf.toString().split("\r\n")
                    val path = lines.firstOrNull().orEmpty().split(' ').getOrNull(1).orEmpty()
                    val cl = lines.drop(1).firstOrNull { it.startsWith("Content-Length:", true) }
                        ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                    if (cl > 0) {
                        val sink = ByteArray(cl)
                        var r = 0
                        while (r < cl) {
                            val n = input.read(sink, r, cl - r)
                            if (n <= 0) break
                            r += n
                        }
                    }
                    val resp = handler(path)
                    val bytes = resp.body.toByteArray(Charsets.UTF_8)
                    val statusText = if (resp.status == 200) "OK" else "Error"
                    val out = conn.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 ${resp.status} $statusText\r\n" +
                                "Content-Type: ${resp.contentType}\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8),
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }, "innertube-stub-server").apply {
            isDaemon = true
            start()
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            thread.join(1_000L)
        }
    }

    companion object {
        private const val SEARCH_ENTER_SANDMAN_JSON =
            """{"contents":{"sectionListRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"CHIWNDAwTqQ"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Enter Sandman"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Metallica · 5:31"}]}}}]}}]}}}"""
    }
}
