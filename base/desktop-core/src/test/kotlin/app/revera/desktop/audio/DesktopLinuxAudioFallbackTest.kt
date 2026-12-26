/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.TrackInfo
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.createTestHttpClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.sound.sampled.Mixer

class DesktopLinuxAudioFallbackTest {

    @Test
    fun `SoundCloud discovers client_id from homepage bundle caches it and resolves progressive MP3`() = runBlocking {
        val homeHits = AtomicInteger(0)
        val bundleHits = AtomicInteger(0)
        val seenAuthQuery = AtomicReference("")
        lateinit var baseUrl: String

        val server = LocalStubHttpServer { path ->
            when {
                path == "/" -> {
                    homeHits.incrementAndGet()
                    HttpReply(
                        contentType = "text/html",
                        body = """
                            <html><head>
                            <script crossorigin src="$baseUrl/assets/01-vendor.js"></script>
                            <script crossorigin src="$baseUrl/assets/55-app.js"></script>
                            </head></html>
                        """.trimIndent(),
                    )
                }
                path == "/assets/01-vendor.js" -> {
                    bundleHits.incrementAndGet()
                    HttpReply(contentType = "application/javascript", body = "console.log('vendor');")
                }
                path == "/assets/55-app.js" -> {
                    bundleHits.incrementAndGet()
                    HttpReply(
                        contentType = "application/javascript",
                        body = """var cfg={api:"v2",client_id:"wWpjnJprPZHR7iMxKjkXiVEcOEGPrC6t"};""",
                    )
                }
                path.startsWith("/api/search/tracks") -> {
                    assertTrue(path.contains("client_id=wWpjnJprPZHR7iMxKjkXiVEcOEGPrC6t"))
                    HttpReply(
                        body = """
                            {
                              "collection": [
                                {
                                  "id": 1,
                                  "title": "Fade",
                                  "duration": 30000,
                                  "full_duration": 264000,
                                  "policy": "SNIP",
                                  "user": {"username": "Alan Walker"},
                                  "media": {"transcodings": [{"url": "$baseUrl/media/snip", "snipped": true, "preset": "mp3_0_1", "format": {"protocol": "progressive", "mime_type": "audio/mpeg"}}]}
                                },
                                {
                                  "id": 2,
                                  "title": "Alan Walker - Fade (Slowed + Reverb Nightcore)",
                                  "duration": 290000,
                                  "full_duration": 290000,
                                  "policy": "ALLOW",
                                  "user": {"username": "RemixBot"},
                                  "media": {"transcodings": [{"url": "$baseUrl/media/remix", "snipped": false, "preset": "mp3_0_0", "format": {"protocol": "progressive", "mime_type": "audio/mpeg"}}]}
                                },
                                {
                                  "id": 3,
                                  "title": "Alan Walker - Fade",
                                  "duration": 264092,
                                  "full_duration": 264092,
                                  "policy": "ALLOW",
                                  "track_authorization": "tok_abc123",
                                  "user": {"username": "NoCopyrightSounds"},
                                  "media": {
                                    "transcodings": [
                                      {"url": "$baseUrl/media/3/hls-aac", "snipped": false, "preset": "aac_160k", "format": {"protocol": "hls", "mime_type": "audio/mp4; codecs=\"mp4a.40.2\""}},
                                      {"url": "$baseUrl/media/3/progressive-mp3", "snipped": false, "preset": "mp3_0_0", "format": {"protocol": "progressive", "mime_type": "audio/mpeg"}}
                                    ]
                                  }
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                }
                path.startsWith("/media/3/progressive-mp3") -> {
                    seenAuthQuery.set(path)
                    HttpReply(body = """{"url":"https://cf-media.sndcdn.example/fade.128.mp3"}""")
                }
                else -> HttpReply(status = 404, body = "{}")
            }
        }

        server.use { srv ->
            baseUrl = "http://127.0.0.1:${srv.port}"
            val fallback = DesktopSoundCloudAudioFallback(
                httpClient = createTestHttpClient(),
                logger = RecordingDesktopLogger(),
                homeUrl = "$baseUrl/",
                apiBaseUrl = "$baseUrl/api",
            )
            val track = TrackInfo(
                id = "fade-1",
                uri = "spotify:track:fade1",
                title = "Fade",
                artist = "Alan Walker",
                artists = listOf("Alan Walker"),
                album = "NCS",
                durationMs = 264_000L,
            )

            val first = fallback.resolve(track)
            assertNotNull(first)
            assertEquals("https://cf-media.sndcdn.example/fade.128.mp3", first?.url)
            assertEquals("audio/mpeg", first?.mimeType)
            assertEquals("mp3", first?.codec)
            assertEquals(DesktopSoundCloudAudioFallback.PROVIDER_ID, first?.providerId)
            assertTrue(seenAuthQuery.get().contains("client_id=wWpjnJprPZHR7iMxKjkXiVEcOEGPrC6t"))
            assertTrue(seenAuthQuery.get().contains("track_authorization=tok_abc123"))
            assertEquals(1, homeHits.get())
            assertEquals(1, bundleHits.get(), "Reverse scan should hit 55-app.js first and stop")

            val second = fallback.resolve(track)
            assertEquals(first?.url, second?.url)
            assertEquals(1, homeHits.get(), "client_id and stream must remain cached")
        }
    }

    @Test
    fun `SoundCloud falls back to HLS AAC transcoding and honors compact bitrate preference`() = runBlocking {
        lateinit var baseUrl: String
        val server = LocalStubHttpServer { path ->
            when {
                path.startsWith("/api/search/tracks") -> HttpReply(
                    body = """
                        {
                          "collection": [
                            {
                              "id": 77,
                              "title": "Get Lucky",
                              "duration": 248000,
                              "full_duration": 248000,
                              "policy": "ALLOW",
                              "user": {"username": "Daft Punk"},
                              "media": {
                                "transcodings": [
                                  {"url": "$baseUrl/media/77/aac96", "snipped": false, "preset": "aac_96k", "format": {"protocol": "hls", "mime_type": "audio/mp4; codecs=\"mp4a.40.2\""}},
                                  {"url": "$baseUrl/media/77/aac160", "snipped": false, "preset": "aac_160k", "format": {"protocol": "hls", "mime_type": "audio/mp4; codecs=\"mp4a.40.2\""}}
                                ]
                              }
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                path.startsWith("/media/77/aac160") ->
                    HttpReply(body = """{"url":"https://playback.soundcloud.example/77/aac_160k/playlist.m3u8"}""")
                path.startsWith("/media/77/aac96") ->
                    HttpReply(body = """{"url":"https://playback.soundcloud.example/77/aac_96k/playlist.m3u8"}""")
                else -> HttpReply(status = 404, body = "{}")
            }
        }

        server.use { srv ->
            baseUrl = "http://127.0.0.1:${srv.port}"
            val fallback = DesktopSoundCloudAudioFallback(
                httpClient = createTestHttpClient(),
                logger = RecordingDesktopLogger(),
                clientIdOverride = "overrideClientId12345678",
                apiBaseUrl = "$baseUrl/api",
            )
            val track = TrackInfo(
                id = "lucky",
                uri = "spotify:track:lucky",
                title = "Get Lucky",
                artist = "Daft Punk",
                artists = listOf("Daft Punk"),
                album = "RAM",
                durationMs = 248_000L,
            )

            val hq = fallback.resolve(track, preferCompact = false)
            assertNotNull(hq)
            assertEquals("https://playback.soundcloud.example/77/aac_160k/playlist.m3u8", hq?.url)
            assertEquals(DesktopHlsAudioFetcher.HLS_MIME_TYPE, hq?.mimeType)
            assertEquals("aac", hq?.codec)
            assertTrue(HlsLiveDecoder.isHlsUrl(hq?.url.orEmpty(), hq?.mimeType))

            val compact = fallback.resolve(track, preferCompact = true)
            assertEquals("https://playback.soundcloud.example/77/aac_96k/playlist.m3u8", compact?.url)
        }
    }

    @Test
    fun `SoundCloud filters short preview tracks and rejects snipped transcodings`() {
        val track = TrackInfo(
            id = "t-long",
            uri = "spotify:track:tlong",
            title = "Blinding Lights",
            artist = "The Weeknd",
            artists = listOf("The Weeknd"),
            album = "After Hours",
            durationMs = 200_000L,
        )
        val previewShort = DesktopSoundCloudAudioFallback.SearchTrack(
            id = 1L,
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationMs = 30_000L,
            fullDurationMs = 200_000L,
            policy = "ALLOW",
            trackAuthorization = null,
            transcodings = listOf(
                DesktopSoundCloudAudioFallback.Transcoding(
                    url = "https://api-v2.soundcloud.com/media/1",
                    protocol = "progressive",
                    mimeType = "audio/mpeg",
                    snipped = false,
                    preset = "mp3_0_0",
                ),
            ),
        )
        val snippedOnly = previewShort.copy(
            id = 2L,
            durationMs = 200_000L,
            transcodings = listOf(previewShort.transcodings.first().copy(snipped = true)),
        )
        val coverCandidate = previewShort.copy(
            id = 3L,
            title = "Blinding Lights (Acoustic Cover)",
            artist = "RandomCovers",
            durationMs = 210_000L,
        )
        val fullMatch = previewShort.copy(
            id = 4L,
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationMs = 201_000L,
        )

        val ranked = DesktopSoundCloudAudioFallback.filterAndRankTracks(
            track = track,
            candidates = listOf(previewShort, snippedOnly, coverCandidate, fullMatch),
        )
        assertEquals(listOf(4L, 3L), ranked.map { it.id })
    }

    @Test
    fun `DesktopHlsAudioFetcher picks audio rendition or lowest-bandwidth variant and parses media segments`() {
        val masterWithAudio = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="233",NAME="English, Low",DEFAULT=YES,AUTOSELECT=YES,URI="audio/233/media.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="English, Original",DEFAULT=YES,AUTOSELECT=YES,URI="../hq/234/media.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="English Descriptive",CHARACTERISTICS="public.accessibility.describes-video",URI="audio/desc/media.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,AUDIO="234",RESOLUTION=1920x1080
            video/1080p.m3u8
        """.trimIndent()

        val hqUrl = DesktopHlsAudioFetcher.pickBestAudioPlaylistUrl(
            masterM3u8 = masterWithAudio,
            baseUrl = "https://manifest.example.invalid/hls/v1/master.m3u8",
            preferCompact = false,
        )
        assertEquals("https://manifest.example.invalid/hls/hq/234/media.m3u8", hqUrl)

        val compactUrl = DesktopHlsAudioFetcher.pickBestAudioPlaylistUrl(
            masterM3u8 = masterWithAudio,
            baseUrl = "https://manifest.example.invalid/hls/v1/master.m3u8",
            preferCompact = true,
        )
        assertEquals("https://manifest.example.invalid/hls/v1/audio/233/media.m3u8", compactUrl)

        val muxedOnlyMaster = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2"
            variants/1080p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=240000,RESOLUTION=426x240,CODECS="avc1.4d4015,mp4a.40.2"
            variants/240p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=854x480,CODECS="avc1.4d401e,mp4a.40.2"
            variants/480p.m3u8
        """.trimIndent()
        val lowestVariant = DesktopHlsAudioFetcher.pickBestAudioPlaylistUrl(
            masterM3u8 = muxedOnlyMaster,
            baseUrl = "https://manifest.example.invalid/live/master.m3u8",
        )
        assertEquals("https://manifest.example.invalid/live/variants/240p.m3u8", lowestVariant)

        val mediaM3u8 = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:9.5,
            segs/chunk000.m4s
            #EXTINF:10.5,
            https://cdn.example.invalid/chunk001.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = DesktopHlsAudioFetcher.parseMediaPlaylist(
            mediaM3u8 = mediaM3u8,
            baseUrl = "https://manifest.example.invalid/audio/playlist.m3u8",
        )
        assertTrue(parsed.isEndList)
        assertEquals(10.0, parsed.targetDurationSec)
        assertEquals("https://manifest.example.invalid/audio/init.mp4", parsed.initSegmentUrl)
        assertEquals(2, parsed.segments.size)
        assertEquals("https://manifest.example.invalid/audio/segs/chunk000.m4s", parsed.segments[0].uri)
        assertEquals("https://cdn.example.invalid/chunk001.m4s", parsed.segments[1].uri)
        assertEquals(20_000L, parsed.totalDurationMs)
    }

    @Test
    fun `DesktopHlsAudioFetcher extractStreamFromMaster fetches playlist and returns HlsLiveDecoder compatible AudioStream`() = runBlocking {
        val server = LocalStubHttpServer { path ->
            when (path) {
                "/hls/master.m3u8" -> HttpReply(
                    contentType = "application/vnd.apple.mpegurl",
                    body = """
                        #EXTM3U
                        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Default",DEFAULT=YES,URI="audio/index.m3u8"
                        #EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO="audio",RESOLUTION=1280x720
                        video/720p.m3u8
                    """.trimIndent(),
                )
                else -> HttpReply(status = 404, body = "")
            }
        }
        server.use { srv ->
            val baseUrl = "http://127.0.0.1:${srv.port}"
            val headers = mapOf("User-Agent" to "ReveraTest/1.0")
            val stream = DesktopHlsAudioFetcher.extractStreamFromMaster(
                httpClient = createTestHttpClient(),
                masterUrl = "$baseUrl/hls/master.m3u8",
                headers = headers,
            )
            assertNotNull(stream)
            assertEquals("$baseUrl/hls/audio/index.m3u8", stream?.url)
            assertEquals(headers, stream?.headers)
            assertEquals(DesktopHlsAudioFetcher.HLS_MIME_TYPE, stream?.mimeType)
            assertEquals("aac", stream?.codec)
            assertEquals(DesktopBuiltinAudioResolver.PROVIDER_ID, stream?.providerId)
            assertTrue(HlsLiveDecoder.isHlsUrl(stream?.url.orEmpty(), stream?.mimeType))
        }
    }

    @Test
    fun `SoundCloud refreshes expired client_id on 401 and retries search`() = runBlocking {
        val homeFetches = AtomicInteger(0)
        lateinit var baseUrl: String
        val server = LocalStubHttpServer { path ->
            when {
                path == "/" -> {
                    val n = homeFetches.incrementAndGet()
                    HttpReply(
                        contentType = "text/html",
                        body = """<script src="$baseUrl/assets/app-$n.js"></script>""",
                    )
                }
                path == "/assets/app-1.js" -> HttpReply(
                    contentType = "application/javascript",
                    body = """client_id:"expiredClientId00000000000000001"""",
                )
                path == "/assets/app-2.js" -> HttpReply(
                    contentType = "application/javascript",
                    body = """client_id:"freshClientId0000000000000000002"""",
                )
                path.startsWith("/api/search/tracks") -> {
                    if (path.contains("expiredClientId00000000000000001")) {
                        HttpReply(status = 401, body = "{}")
                    } else {
                        HttpReply(
                            body = """{"collection":[{"id":5,"title":"Numb","duration":185000,"full_duration":185000,"policy":"ALLOW","user":{"username":"Linkin Park"},"media":{"transcodings":[{"url":"$baseUrl/media/5/mp3","snipped":false,"preset":"mp3_0_0","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}]}}]}""",
                        )
                    }
                }
                path.startsWith("/media/5/mp3") -> HttpReply(
                    body = """{"url":"https://cf-media.sndcdn.example/numb.128.mp3"}""",
                )
                else -> HttpReply(status = 404, body = "{}")
            }
        }
        server.use { srv ->
            baseUrl = "http://127.0.0.1:${srv.port}"
            val fallback = DesktopSoundCloudAudioFallback(
                httpClient = createTestHttpClient(),
                logger = RecordingDesktopLogger(),
                homeUrl = "$baseUrl/",
                apiBaseUrl = "$baseUrl/api",
            )
            val track = TrackInfo(
                id = "numb",
                uri = "spotify:track:numb",
                title = "Numb",
                artist = "Linkin Park",
                artists = listOf("Linkin Park"),
                album = "Meteora",
                durationMs = 185_000L,
            )

            val stream = fallback.resolve(track)
            assertNotNull(stream)
            assertEquals("https://cf-media.sndcdn.example/numb.128.mp3", stream?.url)
            assertEquals(2, homeFetches.get(), "401 must trigger client_id rediscovery")
        }
    }

    @Test
    fun `JavaSoundAudioSink ranks PipeWire PulseAudio and ALSA default ahead of raw hardware mixers on Linux`() {
        assertTrue(JavaSoundAudioSink.isLinuxOs("Linux"))
        assertFalse(JavaSoundAudioSink.isLinuxOs("Windows 11"))
        assertFalse(JavaSoundAudioSink.isLinuxOs("Mac OS X"))

        val rawAlsa = FakeMixerInfo("PCH [plughw:0,0]", "Direct Audio Device: HDA Intel PCH, ALC1220 Analog")
        val rawHw = FakeMixerInfo("HDA Intel [hw:0,0]", "Direct Audio Device: HDA Intel, Analog")
        val portMixer = FakeMixerInfo("Port PCH [hw:0]", "HDA Intel PCH, ALSA Mixer")
        val defaultAlsa = FakeMixerInfo("default [default]", "Direct Audio Device: default, default, default")
        val pulseMixer = FakeMixerInfo("PulseAudio Mixer", "Playback/recording through the PulseAudio sound server")
        val pipewireMixer = FakeMixerInfo("PipeWire Sound Server", "Direct Audio Device: pipewire")

        val ranked = JavaSoundAudioSink.rankLinuxMixers(
            listOf(rawAlsa, portMixer, rawHw, defaultAlsa, pulseMixer, pipewireMixer),
        )
        val names = ranked.map { it.name }
        assertEquals(
            listOf(
                "PipeWire Sound Server",
                "PulseAudio Mixer",
                "default [default]",
            ),
            names.take(3),
        )
        assertTrue(
            JavaSoundAudioSink.scoreLinuxMixerName(defaultAlsa.name, defaultAlsa.description) >
                JavaSoundAudioSink.scoreLinuxMixerName(rawAlsa.name, rawAlsa.description),
        )
        assertEquals("Port PCH [hw:0]", names.last())
    }

    private class FakeMixerInfo(
        name: String,
        description: String,
    ) : Mixer.Info(name, "Linux", description, "1.0")

    private data class HttpReply(
        val status: Int = 200,
        val contentType: String = "application/json",
        val body: String,
    )

    private class LocalStubHttpServer(
        private val handler: (path: String) -> HttpReply,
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
                        if (headerBuf.length >= 4 && headerBuf.endsWith("\r\n\r\n")) break
                    }
                    val path = headerBuf.toString().substringBefore("\r\n").split(' ').getOrNull(1).orEmpty()
                    val reply = handler(path)
                    val bytes = reply.body.toByteArray(Charsets.UTF_8)
                    val reason = if (reply.status == 200) "OK" else "Error"
                    val out = conn.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 ${reply.status} $reason\r\n" +
                                "Content-Type: ${reply.contentType}\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8),
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }, "linux-audio-stub-server").apply {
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
