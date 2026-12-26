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
                    """{"contents":{"sectionListRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"CHIWNDAwTqQ"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Enter Sandman"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Metallica · 5:31"}]}}}]}}]}}}"""
                }
                path.startsWith("/player") -> {
                    playerCalls.incrementAndGet()
                    """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":251,"url":"https://cdn.example.invalid/opus","mimeType":"audio/webm; codecs=\"opus\"","bitrate":145000,"audioSampleRate":"48000","approxDurationMs":"331000"},{"itag":140,"url":"https://cdn.example.invalid/aac140","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":131000,"audioSampleRate":"44100","approxDurationMs":"331000"}]}}"""
                }
                else -> "{}"
            }
        }
        server.use { srv ->
            val base = "http://127.0.0.1:${srv.port}"
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = createTestHttpClient(),
                logger = RecordingDesktopLogger(),
                searchEndpointUrl = "$base/search",
                playerEndpointUrl = "$base/player",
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

    private class StubInnerTubeServer(
        private val handler: (path: String) -> String,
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
                    val bytes = handler(path).toByteArray(Charsets.UTF_8)
                    val out = conn.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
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
}
