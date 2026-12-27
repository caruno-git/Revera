/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.createTestHttpClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DesktopSmartCascadeTest {

    private fun baseUrl(port: Int, path: String = ""): String {
        val builder = HttpUrl.Builder()
            .scheme("http")
            .host(InetAddress.getLoopbackAddress().hostAddress)
            .port(port)
        path.trimStart('/').split('/').filter { it.isNotEmpty() }.forEach { seg ->
            builder.addPathSegment(seg)
        }
        return builder.build().toString().trimEnd('/')
    }

    @Test
    fun `smart cascade resolves mainstream ISRC via Lossless FLAC without touching SoundCloud or YouTube`() = runBlocking {
        val scHits = AtomicInteger(0)
        val ytmHits = AtomicInteger(0)
        val requestedFormats = CopyOnWriteArrayList<String>()

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/qobuz/search/tracks") { ex ->
            val q = ex.requestURI.rawQuery.orEmpty()
            val body = if (q.contains("USUG11904206")) {
                """{"tracks":{"items":[{"id":90957991,"title":"Blinding Lights","isrc":"USUG11904206","duration":200,"maximum_bit_depth":24,"maximum_sampling_rate":44.1,"performer":{"name":"The Weeknd"}}]}}"""
            } else {
                """{"tracks":{"items":[]}}"""
            }.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/qobuz/tracks/90957991/file-url") { ex ->
            val q = ex.requestURI.rawQuery.orEmpty()
            requestedFormats += q
            val isMp3 = q.contains("format_id=5")
            val isHiRes = q.contains("format_id=27")
            val body = if (isMp3) {
                """{"url":"https://qobuz.cdn.invalid/blinding.320.mp3","mime_type":"audio/mpeg","bit_depth":16,"sample_rate":44.1,"duration":200}"""
            } else {
                val depth = if (isHiRes) 24 else 16
                """{"url":"https://qobuz.cdn.invalid/blinding.$depth.flac","mime_type":"audio/flac","bit_depth":$depth,"sample_rate":44.1,"duration":200}"""
            }.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/sc") { ex ->
            scHits.incrementAndGet()
            val body = """{"collection":[]}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/ytm") { ex ->
            ytmHits.incrementAndGet()
            val body = "{}".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val port = server.address.port
            val http = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = http,
                logger = logger,
                searchEndpointUrl = baseUrl(port, "/ytm/search"),
                playerEndpointUrl = baseUrl(port, "/ytm/player"),
                losslessResolver = DesktopLosslessAudioResolver(
                    httpClient = http,
                    logger = logger,
                    apiBaseUrls = listOf(baseUrl(port)),
                ),
                soundCloudFallback = DesktopSoundCloudAudioFallback(
                    httpClient = http,
                    logger = logger,
                    clientIdOverride = "testClientId1234567890",
                    apiBaseUrl = baseUrl(port, "/sc"),
                ),
            )
            val track = TrackInfo(
                id = "0VjIjW4GlUZAMYd2vXMi3b",
                uri = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b",
                title = "Blinding Lights",
                artist = "The Weeknd",
                artists = listOf("The Weeknd"),
                album = "After Hours",
                durationMs = 200_040L,
                isrc = "USUG11904206",
            )

            val autoStream = resolver.resolve(track, DesktopAudioQuality.AUTO, dataSaver = false)
            assertNotNull(autoStream)
            assertEquals(DesktopLosslessAudioResolver.PROVIDER_ID, autoStream?.providerId)
            assertEquals("flac", autoStream?.codec)
            assertEquals(16, autoStream?.bitDepth)
            assertEquals(44_100, autoStream?.sampleRate)
            assertEquals("https://qobuz.cdn.invalid/blinding.16.flac", autoStream?.url)
            assertEquals(0, scHits.get(), "SoundCloud must not be queried when Lossless succeeds")
            assertEquals(0, ytmHits.get(), "YouTube Music must not be queried when Lossless succeeds")

            val hiRes = resolver.resolve(track, DesktopAudioQuality.LOSSLESS, dataSaver = false)
            assertEquals(24, hiRes?.bitDepth)
            assertEquals("https://qobuz.cdn.invalid/blinding.24.flac", hiRes?.url)

            val compact = resolver.resolve(track, DesktopAudioQuality.AUTO, dataSaver = true)
            assertEquals("mp3", compact?.codec)
            assertEquals("https://qobuz.cdn.invalid/blinding.320.mp3", compact?.url)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `smart cascade drops to SoundCloud v2 before YouTube when underground track is absent from Qobuz`() = runBlocking {
        val ytmHits = AtomicInteger(0)
        lateinit var rootBase: String

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/qobuz/search/tracks") { ex ->
            // Qobuz only returns an unrelated track by the same artist -> must be rejected by strict matching.
            val body = """{"tracks":{"items":[{"id":332349374,"title":"Spent My Wish","isrc":"QZNWS2523508","duration":160,"maximum_bit_depth":16,"maximum_sampling_rate":44.1,"performer":{"name":"16:9 krollo ✥"}}]}}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/sc/search/tracks") { ex ->
            val body = """{"collection":[{"id":777,"title":"16:9 krollo ✥ - Lethal Swag [ft. 2gloktayoh]","duration":132693,"full_duration":132676,"policy":"MONETIZE","user":{"username":"mika*mioda"},"media":{"transcodings":[{"url":"$rootBase/sc-media/777/hls","snipped":false,"preset":"aac_160k","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}}]}}]}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/sc-media/777/hls") { ex ->
            val body = """{"url":"https://sc.cdn.invalid/lethal-swag/playlist.m3u8"}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/ytm") { ex ->
            ytmHits.incrementAndGet()
            val body = "{}".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val port = server.address.port
            rootBase = baseUrl(port)
            val http = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = http,
                logger = logger,
                searchEndpointUrl = "$rootBase/ytm/search",
                playerEndpointUrl = "$rootBase/ytm/player",
                losslessResolver = DesktopLosslessAudioResolver(
                    httpClient = http,
                    logger = logger,
                    apiBaseUrls = listOf(rootBase),
                ),
                soundCloudFallback = DesktopSoundCloudAudioFallback(
                    httpClient = http,
                    logger = logger,
                    clientIdOverride = "testClientId1234567890",
                    apiBaseUrl = "$rootBase/sc",
                ),
            )
            val track = TrackInfo(
                id = "krollo-1",
                uri = "spotify:track:krollo1",
                title = "Lethal Swag",
                artist = "16:9 krollo ✥, 2gloktayoh",
                artists = listOf("16:9 krollo ✥", "2gloktayoh"),
                album = "16:9 mixtapes",
                durationMs = 132_000L,
            )

            val stream = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertNotNull(stream)
            assertEquals(DesktopSoundCloudAudioFallback.PROVIDER_ID, stream?.providerId)
            assertEquals("https://sc.cdn.invalid/lethal-swag/playlist.m3u8", stream?.url)
            assertEquals(0, ytmHits.get(), "YouTube Music must stay last resort when SoundCloud matches")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `smart cascade rejects SoundCloud variants and uses strictly Songs-only YouTube Music with tight duration`() = runBlocking {
        val searchBodies = CopyOnWriteArrayList<String>()
        lateinit var rootBase: String

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/qobuz/search/tracks") { ex ->
            val body = """{"tracks":{"items":[]}}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/sc/search/tracks") { ex ->
            // Only junk slowed/trimmed variants available on SoundCloud -> must all be rejected.
            val body = """{"collection":[{"id":1,"title":"Queen St (slowed)","duration":151530,"full_duration":151530,"policy":"ALLOW","user":{"username":"rixa"},"media":{"transcodings":[{"url":"$rootBase/sc-media/1","snipped":false,"preset":"mp3_0_0","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}]}},{"id":2,"title":"Queen St (trimmed snippet)","duration":87000,"full_duration":87000,"policy":"ALLOW","user":{"username":"sanileg"},"media":{"transcodings":[{"url":"$rootBase/sc-media/2","snipped":false,"preset":"mp3_0_0","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}]}}]}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/ytm/search") { ex ->
            searchBodies += ex.requestBody.readBytes().decodeToString()
            val body = """{"contents":{"sectionListRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"badvideo111"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Queen St (Official Music Video)"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"twentythree · 3:15"}]}}}]}},{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"arttrack222"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Queen St"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"twentythree · Queen St · 2:08"}]}}}]}}]}}}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/ytm/player") { ex ->
            val reqBody = ex.requestBody.readBytes().decodeToString()
            val url = if (reqBody.contains("arttrack222")) {
                "https://ytm.cdn.invalid/arttrack222.m4a"
            } else {
                "https://ytm.cdn.invalid/wrong.m4a"
            }
            val body = """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":140,"url":"$url","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":131000,"audioSampleRate":"44100","approxDurationMs":"128000"}]}}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val port = server.address.port
            rootBase = baseUrl(port)
            val http = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = http,
                logger = logger,
                searchEndpointUrl = "$rootBase/ytm/search",
                playerEndpointUrl = "$rootBase/ytm/player",
                losslessResolver = DesktopLosslessAudioResolver(
                    httpClient = http,
                    logger = logger,
                    apiBaseUrls = listOf(rootBase),
                ),
                soundCloudFallback = DesktopSoundCloudAudioFallback(
                    httpClient = http,
                    logger = logger,
                    clientIdOverride = "testClientId1234567890",
                    apiBaseUrl = "$rootBase/sc",
                ),
            )
            val track = TrackInfo(
                id = "queen-st",
                uri = "spotify:track:queenst",
                title = "Queen St",
                artist = "twentythree",
                artists = listOf("twentythree"),
                album = "Queen St",
                durationMs = 128_000L,
            )

            val stream = resolver.resolve(track, DesktopAudioQuality.AUTO)
            assertNotNull(stream)
            assertEquals(DesktopBuiltinAudioResolver.PROVIDER_ID, stream?.providerId)
            assertEquals("https://ytm.cdn.invalid/arttrack222.m4a", stream?.url)
            assertEquals(1, searchBodies.size, "Must only query Songs-only search, never fall back to video search")
            assertTrue(
                searchBodies.first().contains("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"),
                "YTM search must include strict Songs filter params",
            )

            // Off-duration candidate alone must be rejected instead of playing wrong video.
            val mismatched = DesktopBuiltinAudioResolver.rankCandidates(
                track = track,
                candidates = listOf(
                    DesktopBuiltinAudioResolver.SearchCandidate(
                        videoId = "wronglen999",
                        title = "Queen St",
                        subtitle = "twentythree · 3:30",
                        durationMs = 210_000L,
                    ),
                ),
            )
            assertTrue(mismatched.isEmpty())

            // Explicit Lossless override must not fall back to YTM when Qobuz misses.
            assertNull(
                resolver.resolve(
                    track = track,
                    quality = DesktopAudioQuality.AUTO,
                    preferredProviderId = DesktopLosslessAudioResolver.PROVIDER_ID,
                ),
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `unicode Japanese Vocaloid titles match cleanly and YTM falls back to general search when Songs tab misses`() = runBlocking {
        val searchCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/qobuz/search/tracks") { ex ->
            val body = """{"tracks":{"items":[]}}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/sc/search/tracks") { ex ->
            val body = """{"collection":[]}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/ytm/search") { ex ->
            val call = searchCalls.incrementAndGet()
            val req = ex.requestBody.readBytes().decodeToString()
            val body = if (req.contains("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D")) {
                // Simulate Songs tab miss so relaxed general search fallback runs.
                "{}"
            } else {
                """{"contents":{"sectionListRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"mesmerizer1"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"メズマライザー (feat. 初音ミク&重音テト)"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"32ki · 2:36"}]}}}]}}]}}}"""
            }.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/ytm/player") { ex ->
            val body = """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":140,"url":"https://ytm.cdn.invalid/mesmerizer.m4a","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":131000,"audioSampleRate":"44100","approxDurationMs":"156000"}]}}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val rootBase = baseUrl(port)
            val http = createTestHttpClient()
            val logger = RecordingDesktopLogger()
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = http,
                logger = logger,
                searchEndpointUrl = "$rootBase/ytm/search",
                playerEndpointUrl = "$rootBase/ytm/player",
                losslessResolver = DesktopLosslessAudioResolver(http, logger, apiBaseUrls = listOf(rootBase)),
                soundCloudFallback = DesktopSoundCloudAudioFallback(http, logger, clientIdOverride = "testClientId1234567890", apiBaseUrl = "$rootBase/sc"),
            )
            val jpTrack = TrackInfo(
                id = "jp1",
                uri = "spotify:track:jp1",
                title = "メズマライザー (feat. 初音ミク&重音テト)",
                artist = "32ki, Hatsune Miku, 重音テト",
                artists = listOf("32ki", "Hatsune Miku", "重音テト"),
                album = "",
                durationMs = 156_000L,
            )
            assertEquals("メズマライザー", TrackMatchScoring.normalizeText(jpTrack.title))
            val stream = resolver.resolve(jpTrack, DesktopAudioQuality.AUTO)
            assertNotNull(stream)
            assertEquals("https://ytm.cdn.invalid/mesmerizer.m4a", stream?.url)
            assertEquals(2, searchCalls.get(), "Expected Songs search followed by general YTM fallback")
        } finally {
            server.stop(0)
        }
    }
}
