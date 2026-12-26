/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Album
import app.myspoti.api.ArtistRef
import app.myspoti.api.HomeChip
import app.myspoti.api.HomeFeed
import app.myspoti.api.HomeFilter
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Shelf
import app.myspoti.api.WhatsNewItem
import app.myspoti.api.WhatsNewState
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalMusicScanner
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopRecapRange
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewFilter
import app.revera.desktop.os.DesktopSettingsStoreImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.sin

class DesktopAppRuntimeTest {

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"), dataDir = File(root, "data"), cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"), extensionsDir = File(root, "extensions"), downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"), lyricsCacheDir = File(root, "lyrics-cache"), streamCacheDir = File(root, "stream-cache"),
    ).also { it.ensureDirectories() }

    @Test
    fun createsRuntimeInitializesSubsystemsScansLocalTrackAndClosesCleanly(@TempDir tempDir: Path) = runBlocking {
        val root = tempDir.toFile()
        val paths = testPaths(root)
        val musicDir = File(root, "music").apply { mkdirs() }
        val albumDir = File(musicDir, "Night Drive").apply { mkdirs() }
        File(albumDir, "Solstice - Midnight Signal.wav").writeBytes(buildPcmWav(sampleRate = 44_100, durationSeconds = 1))
        File(albumDir, "Solstice - Midnight Signal.lrc").writeText(
            "[00:00.10] First line on desktop\n[00:00.60] Second line on desktop\n", Charsets.UTF_8,
        )

        DesktopSettingsStoreImpl(paths).update {
            it.copy(enableOsMediaControls = false, closeToTray = false, minimizeToTray = false, localMusicDirectories = listOf(musicDir.absolutePath))
        }

        val runtime = DesktopAppRuntime.create(pathsOverride = paths)
        try {
            val services = runtime.services
            services.extensions.initialize()
            assertTrue(services.extensions.extensions.value.size >= 9)
            assertTrue(services.autoEqCatalog().size > 100)

            assertFalse(services.radio.isFavorite("station-1"))
            val sampleStation = DesktopRadioStation("station-1", "Nightwave FM", "https://stream.example.invalid/nightwave.mp3", codec = "MP3", bitrateKbps = 192)
            assertTrue(services.radio.toggleFavorite(sampleStation))
            assertTrue(services.radio.isFavorite("station-1"))
            assertEquals(1, services.radio.snapshot.value.favorites.size)

            val session = services.auth.useNoAccountMode()
            assertTrue(session is DesktopAuthState.Connected)
            assertEquals(DesktopAccountMode.NONE, (session as DesktopAuthState.Connected).mode)

            services.library.scanLocalFolders()
            val localSnapshot = services.library.localLibrary.value
            assertEquals(1, localSnapshot.tracks.size)
            assertEquals("Midnight Signal", localSnapshot.tracks.first().title)
            assertEquals("Solstice", localSnapshot.tracks.first().artist)

            services.library.refreshHome(force = true)
            assertEquals(services.library.homeFeed.value.shelves, services.library.homeShelves.value)

            services.library.search("Midnight")
            val searchResult = services.library.searchState.value
            assertFalse(searchResult.loading)
            assertTrue(searchResult.localTracks.any { it.title == "Midnight Signal" })

            val audioTrack = searchResult.localTracks.first { it.title == "Midnight Signal" }.toAudioTrack().copy(durationMs = 120_000L)
            val lyrics = services.lyrics.resolve(audioTrack)
            assertNotNull(lyrics)
            assertEquals(2, lyrics?.lines?.size)

            val secondTrack = DesktopAudioTrack(
                id = "echo-1", uri = "local:track:echo-1", title = "Echo Horizon",
                artist = "Vesper", album = "Dawn", durationMs = 180_000L, source = DesktopTrackSource.LOCAL_FILE,
            )
            services.library.recordLocalPlay(audioTrack)
            services.library.recordLocalPlay(audioTrack)
            services.library.recordLocalPlay(secondTrack)
            assertTrue(File(paths.dataDir, "play-history.json").isFile)

            services.library.refreshRecents()
            val recents = services.library.recents.value
            assertFalse(recents.loading)
            assertEquals(3, recents.entries.size)
            assertEquals("Echo Horizon", recents.entries.first().title)

            services.library.refreshRecap(DesktopRecapRange.SHORT_TERM)
            val recap = services.library.recap.value
            assertFalse(recap.loading)
            assertEquals(3, recap.localPlayCount)
            assertEquals(7L, recap.localListeningMinutes)
            assertEquals("Midnight Signal", recap.topLocalTracks.first().name)
            assertEquals(2, recap.topLocalTracks.first().playCount)
            assertEquals("Solstice", recap.topLocalArtists.first().name)

            services.playback.updateDsp { it.copy(eqEnabled = true, speed = 0.85f, linkPitchToSpeed = true) }
            assertTrue(services.settings.current().dsp.eqEnabled)
            assertEquals(0.85f, services.settings.current().dsp.speed)
            assertTrue(services.settings.current().dsp.linkPitchToSpeed)
        } finally {
            runtime.close()
        }

        val reloadedRuntime = DesktopAppRuntime.create(pathsOverride = paths)
        try {
            reloadedRuntime.services.library.refreshRecents()
            reloadedRuntime.services.library.refreshRecap(DesktopRecapRange.LONG_TERM)
            assertEquals(3, reloadedRuntime.services.library.recents.value.entries.size)
            assertEquals(3, reloadedRuntime.services.library.recap.value.localPlayCount)
            assertTrue(reloadedRuntime.services.radio.isFavorite("station-1"))
        } finally {
            reloadedRuntime.close()
        }
    }

    @Test
    fun buildsSpotifyHomeFeedWithShortcutGridChipsAndFilters() {
        val shortcutCards = (1..9).map { idx ->
            MediaCard("spotify:playlist:p$idx", MediaKind.PLAYLIST, "Mix $idx", "Spotify", emptyList())
        } + listOf(
            MediaCard("spotify:playlist:37i9dQZF1EYkqdzj48dyYq", MediaKind.PLAYLIST, "DJ", "Spotify", emptyList()),
            MediaCard("spotify:show:s1", MediaKind.SHOW, "Daily Show", "Host", emptyList()),
            MediaCard("spotify:audiobook:b1", MediaKind.AUDIOBOOK, "Space Book", "Author", emptyList()),
        )
        val titledCards = listOf(
            MediaCard("spotify:album:a1", MediaKind.ALBUM, "Horizon", "Solstice", emptyList()),
            MediaCard("spotify:album:a1", MediaKind.ALBUM, "Horizon", "Solstice", emptyList()),
            MediaCard("spotify:episode:e1", MediaKind.EPISODE, "Episode 1", "Show", emptyList()),
        )
        val feed = HomeFeed(
            greeting = "Good evening",
            filters = listOf(HomeFilter.ALL, HomeFilter.MUSIC),
            shelves = listOf(
                Shelf(uri = "spotify:section:shortcuts", title = null, items = shortcutCards, total = shortcutCards.size),
                Shelf(uri = "spotify:section:jump", title = "Jump back in", items = titledCards, total = titledCards.size),
            ),
            chips = listOf(
                HomeChip("music-chip", "Music", listOf(HomeChip("music-following-chip", "Following"))),
                HomeChip(id = "podcasts-chip", label = "Podcasts"),
                HomeChip(id = "audiobooks-chip", label = "Audiobooks"),
            ),
        )
        val snapshot = DesktopLibraryExtras.buildSpotifyHomeFeed(
            feed, activeFacet = "", settings = DesktopSettings(hidePodcasts = true, hideAudiobooks = true, hideDj = true),
        )

        assertEquals("Good evening", snapshot.greeting)
        assertEquals(listOf("music-chip"), snapshot.chips.map { it.id })
        assertEquals(listOf("music-following-chip"), snapshot.chips.first().subChips.map { it.id })
        assertEquals(2, snapshot.shelves.size)

        val shortcutShelf = snapshot.shelves.first()
        assertTrue(shortcutShelf.isShortcutGrid)
        assertEquals("", shortcutShelf.title)
        assertEquals(8, shortcutShelf.items.size)
        assertEquals("spotify:collection:tracks", shortcutShelf.items.first().uri)
        assertEquals("Liked Songs", shortcutShelf.items.first().title)
        assertFalse(shortcutShelf.items.any { it.uri.contains("37i9dQZF1EYkqdzj48dyYq") })
        assertFalse(shortcutShelf.items.any { it.kind == MediaKind.SHOW || it.kind == MediaKind.AUDIOBOOK })

        val jumpShelf = snapshot.shelves[1]
        assertFalse(jumpShelf.isShortcutGrid)
        assertEquals("Jump back in", jumpShelf.title)
        assertEquals(1, jumpShelf.items.size)
        assertEquals("spotify:album:a1", jumpShelf.items.first().uri)

        assertEquals("music-chip", DesktopLibraryExtras.resolveNextHomeFacet("", "music-chip", snapshot.chips))
        assertEquals("", DesktopLibraryExtras.resolveNextHomeFacet("music-chip", "music-chip", snapshot.chips))
        assertEquals("music-following-chip", DesktopLibraryExtras.resolveNextHomeFacet("music-chip", "music-following-chip", snapshot.chips))
        assertEquals("music-chip", DesktopLibraryExtras.resolveNextHomeFacet("music-following-chip", "music-following-chip", snapshot.chips))
    }

    @Test
    fun mapsWhatsNewSectionsAndUnseenIds() {
        val nowMs = Instant.parse("2026-12-25T12:00:00Z").toEpochMilli()
        val todayIso = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC))
        val items = listOf(
            WhatsNewItem(
                id = "wn-1", state = WhatsNewState.NEW,
                album = Album("spotify:album:new1", "Solar Flare", listOf(ArtistRef("spotify:artist:1", "Solstice")), emptyList(), "SINGLE", todayIso, 1),
            ),
            WhatsNewItem(
                id = "wn-2", state = WhatsNewState.SEEN, stateAt = "2026-12-20T08:00:00Z",
                album = Album("spotify:album:old1", "Past Echoes", listOf(ArtistRef("spotify:artist:2", "Vesper")), emptyList(), "ALBUM", "2026-12-18", 10),
            ),
        )
        val (snapshot, unseenIds) = DesktopLibraryExtras.mapWhatsNewSnapshot(items, DesktopWhatsNewFilter.MUSIC, nowMs)
        assertEquals(DesktopWhatsNewFilter.MUSIC, snapshot.filter)
        assertEquals(1, snapshot.newItems.size)
        assertEquals(1, snapshot.earlierItems.size)
        assertEquals(1, snapshot.unseenCount)
        assertEquals(listOf("wn-1"), unseenIds)
        assertEquals("Single · Solstice", snapshot.newItems.first().subtitle)
        assertTrue(snapshot.newItems.first().unseen)
        assertFalse(snapshot.earlierItems.first().unseen)
    }

    @Test
    fun formatsCompactListenerCountsConsistently() {
        assertEquals("2.67M", formatCompactListenerCount(2_671_546L))
        assertEquals("12.4M", formatCompactListenerCount(12_400_000L))
        assertEquals("410.6K", formatCompactListenerCount(410_600L))
        assertEquals("1M", formatCompactListenerCount(1_000_000L))
        assertEquals("1.5B", formatCompactListenerCount(1_500_000_000L))
        assertEquals("950", formatCompactListenerCount(950L))
    }

    @Test
    fun deduplicatesInFlightContextAndLikeLoadsHonors90sTtlAndCachesArtistAvatars(@TempDir tempDir: Path) = runBlocking {
        DesktopLibraryMappers.clearArtistAvatarCache()
        val harness = FakeSpotifyHarness(testPaths(tempDir.toFile()))
        try {
            harness.bootReady()

            val containsEntered = CompletableDeferred<Unit>()
            val containsRelease = CompletableDeferred<Unit>()
            harness.host.containsGate.set(containsEntered to containsRelease)

            val likeCallers = (0 until 12).map {
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { harness.store.isLiked("spotify:track:t1") }
            }
            containsEntered.await()
            likeCallers[0].cancelAndJoin()
            containsRelease.complete(Unit)

            assertTrue(likeCallers.drop(1).awaitAll().all { it })
            assertEquals(1, harness.host.containsCalls.get(), "Expected 12 concurrent isLiked calls to share 1 query")

            harness.clockMs.addAndGet(60_000L)
            assertTrue(harness.store.isLiked("spotify:track:t1"))
            assertEquals(1, harness.host.containsCalls.get())

            harness.clockMs.addAndGet(31_000L)
            assertTrue(harness.store.isLiked("spotify:track:t1"))
            assertEquals(2, harness.host.containsCalls.get())

            val plEntered = CompletableDeferred<Unit>()
            val plRelease = CompletableDeferred<Unit>()
            harness.host.playlistGate.set(plEntered to plRelease)

            val ctxCallers = (0 until 10).map {
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { harness.store.loadContext("spotify:playlist:p1") }
            }
            plEntered.await()
            ctxCallers[0].cancelAndJoin()
            plRelease.complete(Unit)

            val pages = ctxCallers.drop(1).awaitAll()
            assertEquals(9, pages.size)
            pages.forEach { page ->
                assertNull(page.error); assertEquals("Night Drive", page.title); assertEquals(1, page.tracks.size)
            }
            assertEquals(1, harness.host.playlistFetchCalls.get())

            harness.clockMs.addAndGet(45_000L)
            assertEquals("Night Drive", harness.store.loadContext("spotify:playlist:p1").title)
            assertEquals(1, harness.host.playlistFetchCalls.get(), "Expected loadContext TTL cache hit within 90s")

            harness.host.failAlbumFetch.set(true)
            assertNotNull(harness.store.loadContext("spotify:album:err1").error)
            harness.host.failAlbumFetch.set(false)
            val recoveredAlbum = harness.store.loadContext("spotify:album:err1")
            assertNull(recoveredAlbum.error, "Error page must not poison context TTL cache")
            assertEquals("Album err1", recoveredAlbum.title)

            harness.host.artistFetchCalls.set(0)
            DesktopLibraryMappers.clearArtistAvatarCache()
            val album1 = harness.store.loadContext("spotify:album:a1")
            val album2 = harness.store.loadContext("spotify:album:a2")
            assertEquals("https://i.scdn.co/image/ar1-avatar", album1.primaryArtistAvatarUrl)
            assertEquals("https://i.scdn.co/image/ar1-avatar", album2.primaryArtistAvatarUrl)
            assertEquals(1, harness.host.artistFetchCalls.get(), "Expected second album to hit artist avatar LRU cache")
        } finally {
            harness.close()
        }
    }

    @Test
    fun invalidatesContextAndLikeCachesImmediatelyOnToggleLikeAndPlaylistMutations(@TempDir tempDir: Path) = runBlocking {
        val harness = FakeSpotifyHarness(testPaths(tempDir.toFile()))
        try {
            harness.bootReady()
            val trackT1 = DesktopAudioTrack(
                id = "t1", uri = "spotify:track:t1", title = "Song t1",
                artist = "Solstice", album = "Horizon", durationMs = 180_000L, source = DesktopTrackSource.SPOTIFY_WEB,
            )

            assertTrue(harness.store.isLiked("spotify:track:t1"))
            assertEquals(1, harness.store.loadContext("spotify:collection:tracks").tracks.size)
            val containsBeforeToggle = harness.host.containsCalls.get()

            assertFalse(harness.store.toggleLike(trackT1))
            assertFalse(harness.store.isLiked("spotify:track:t1"))
            assertEquals(containsBeforeToggle, harness.host.containsCalls.get())
            assertTrue(harness.store.likedTracks.value.none { it.uri == "spotify:track:t1" })
            assertEquals(0, harness.store.loadContext("spotify:collection:tracks").tracks.size)

            assertTrue(harness.store.toggleLike(trackT1))
            assertTrue(harness.store.isLiked("spotify:track:t1"))
            assertTrue(harness.store.likedTracks.value.any { it.uri == "spotify:track:t1" })
            assertEquals(1, harness.store.loadContext("spotify:collection:tracks").tracks.size)

            val warmPl = harness.store.loadContext("spotify:playlist:p1")
            assertEquals("Night Drive", warmPl.title)
            assertEquals(1, warmPl.tracks.size)
            val fetchesAfterWarm = harness.host.playlistFetchCalls.get()

            harness.store.renamePlaylist("spotify:playlist:p1", "Synth Dawn")
            assertEquals("Synth Dawn", harness.store.loadContext("spotify:playlist:p1").title)
            assertEquals(fetchesAfterWarm + 1, harness.host.playlistFetchCalls.get())

            harness.store.addTrackToPlaylist("spotify:playlist:p1", "spotify:track:t2")
            assertEquals(2, harness.store.loadContext("spotify:playlist:p1").tracks.size)
            assertEquals(fetchesAfterWarm + 2, harness.host.playlistFetchCalls.get())

            harness.store.removeTrackFromPlaylist("spotify:playlist:p1", "u2")
            assertEquals(1, harness.store.loadContext("spotify:playlist:p1").tracks.size)
            assertEquals(fetchesAfterWarm + 3, harness.host.playlistFetchCalls.get())

            harness.store.deletePlaylist("spotify:playlist:p1")
            harness.store.loadContext("spotify:playlist:p1")
            assertEquals(fetchesAfterWarm + 4, harness.host.playlistFetchCalls.get())

            harness.store.refreshLibrary(force = true)
            assertEquals(1, harness.store.playlists.value.size)
            assertEquals(1, harness.store.likedTracks.value.size)
        } finally {
            harness.close()
        }
    }

    private class FakeSpotifyBridgeHost : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 128)
        val savedUris: MutableSet<String> = Collections.synchronizedSet(mutableSetOf("spotify:track:t1", "spotify:playlist:p1"))
        val playlistTracks: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf("u1" to "spotify:track:t1"))
        @Volatile var playlistName: String = "Night Drive"
        val containsCalls = AtomicInteger(0)
        val playlistFetchCalls = AtomicInteger(0)
        val artistFetchCalls = AtomicInteger(0)
        val failAlbumFetch = AtomicBoolean(false)
        val containsGate = AtomicReference<Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>?>(null)
        val playlistGate = AtomicReference<Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>?>(null)
        private val uidSeq = AtomicInteger(1)

        override suspend fun evaluate(script: String) {
            val match = CALL_REGEX.find(script) ?: return
            val id = match.groupValues[1].toInt()
            val method = match.groupValues[2]
            val args = Bridge.json.parseToJsonElement(match.groupValues[3]).jsonObject
            try {
                val reply = handleCall(method, args)
                messages.emit("""{"type":"result","id":$id,"ok":true,"value":$reply}""")
            } catch (e: Exception) {
                messages.emit("""{"type":"result","id":$id,"ok":false,"error":"${(e.message ?: "failed").replace('"', '\'')}"}""")
            }
        }

        private suspend fun handleCall(method: String, args: JsonObject): JsonElement = when (method) {
            "library.contains" -> {
                containsCalls.incrementAndGet()
                containsGate.getAndSet(null)?.let { (entered, release) -> entered.complete(Unit); release.await() }
                val uris = args["uris"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                JsonArray(uris.map { JsonPrimitive(it in savedUris) })
            }
            "library.add" -> { args["uris"]?.jsonArray?.forEach { savedUris += it.jsonPrimitive.content }; JsonNull }
            "library.remove" -> { args["uris"]?.jsonArray?.forEach { savedUris -= it.jsonPrimitive.content }; JsonNull }
            "service.call" -> handleService(
                args["service"]?.jsonPrimitive?.content.orEmpty(),
                args["method"]?.jsonPrimitive?.content.orEmpty(),
                args["args"]?.jsonArray.orEmpty(),
            )
            "gql.query" -> handleGql(
                args["name"]?.jsonPrimitive?.content.orEmpty(),
                args["variables"]?.jsonObject ?: JsonObject(emptyMap()),
            )
            else -> JsonNull
        }

        private fun handleService(service: String, fn: String, fnArgs: List<JsonElement>): JsonElement = when {
            service == "RootlistAPI" && fn == "contains" -> {
                val uris = fnArgs.firstOrNull()?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                JsonArray(uris.map { JsonPrimitive(it in savedUris) })
            }
            service == "RootlistAPI" && fn == "getContents" -> Bridge.json.parseToJsonElement(
                """{"items":[{"type":"playlist","uri":"spotify:playlist:p1","name":"$playlistName","totalLength":${playlistTracks.size},"isOwnedBySelf":true}]}""",
            )
            service == "RootlistAPI" && fn == "remove" -> { savedUris -= "spotify:playlist:p1"; JsonNull }
            service == "PlaylistAPI" && fn == "updateDetails" -> {
                fnArgs.getOrNull(1)?.jsonObject?.get("name")?.jsonPrimitive?.content?.let { playlistName = it }; JsonNull
            }
            service == "PlaylistAPI" && fn == "getMetadata" -> Bridge.json.parseToJsonElement("""{"name":"$playlistName"}""")
            else -> JsonNull
        }

        private suspend fun handleGql(op: String, vars: JsonObject): JsonElement = when (op) {
            "fetchPlaylist" -> {
                playlistFetchCalls.incrementAndGet()
                playlistGate.getAndSet(null)?.let { (entered, release) -> entered.complete(Unit); release.await() }
                val uri = vars["uri"]?.jsonPrimitive?.content ?: "spotify:playlist:p1"
                Bridge.json.parseToJsonElement(
                    """{"data":{"playlistV2":{"__typename":"Playlist","uri":"$uri","name":"$playlistName","ownerV2":{"data":{"name":"Revera","uri":"spotify:user:rev"}},"currentUserCapabilities":{"canEditItems":true},"content":{"totalCount":${playlistTracks.size}}}}}""",
                )
            }
            "fetchPlaylistContents" -> {
                val rows = synchronized(playlistTracks) { playlistTracks.toList() }.joinToString(",") { (uid, tUri) ->
                    """{"uid":"$uid","addedAt":{"isoString":"2026-01-01T00:00:00Z"},"itemV2":{"__typename":"TrackResponseWrapper","data":${trackJson(tUri)}}}"""
                }
                Bridge.json.parseToJsonElement("""{"data":{"playlistV2":{"__typename":"Playlist","content":{"totalCount":${playlistTracks.size},"items":[$rows]}}}}""")
            }
            "addToPlaylist" -> {
                vars["playlistItemUris"]?.jsonArray?.forEach { playlistTracks += ("u${uidSeq.incrementAndGet()}" to it.jsonPrimitive.content) }
                Bridge.json.parseToJsonElement("""{"data":{"addItemsToPlaylist":{"__typename":"Payload"}}}""")
            }
            "removeFromPlaylist" -> {
                val removeUids = vars["uids"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty().toSet()
                synchronized(playlistTracks) { playlistTracks.removeAll { it.first in removeUids } }
                Bridge.json.parseToJsonElement("""{"data":{"removeFromPlaylist":{"__typename":"Payload"}}}""")
            }
            "fetchLibraryTracks" -> {
                val liked = synchronized(savedUris) { savedUris.filter { it.startsWith("spotify:track:") } }
                val rows = liked.joinToString(",") { tUri ->
                    """{"addedAt":{"isoString":"2026-01-01T00:00:00Z"},"track":{"_uri":"$tUri","data":${trackJson(tUri)}}}"""
                }
                Bridge.json.parseToJsonElement("""{"data":{"me":{"library":{"tracks":{"totalCount":${liked.size},"items":[$rows]}}}}}""")
            }
            "getAlbum" -> {
                if (failAlbumFetch.get()) throw IllegalStateException("Simulated album fetch error")
                val uri = vars["uri"]?.jsonPrimitive?.content ?: "spotify:album:a1"
                Bridge.json.parseToJsonElement(
                    """{"data":{"albumUnion":{"__typename":"Album","uri":"$uri","name":"Album ${uri.substringAfterLast(':')}","artists":{"items":[{"uri":"spotify:artist:ar1","profile":{"name":"Solstice"}}]},"coverArt":{"sources":[{"url":"https://i.scdn.co/image/al","width":640,"height":640}]},"date":{"isoString":"2026-12-01T00:00:00Z"},"label":"Revera","tracksV2":{"totalCount":1,"items":[{"uid":"au1","track":${trackJson("spotify:track:t1")}}]}}}}""",
                )
            }
            "queryArtistOverview" -> {
                artistFetchCalls.incrementAndGet()
                val uri = vars["uri"]?.jsonPrimitive?.content ?: "spotify:artist:ar1"
                Bridge.json.parseToJsonElement(
                    """{"data":{"artistUnion":{"__typename":"Artist","uri":"$uri","profile":{"name":"Solstice","verified":true},"visuals":{"avatarImage":{"sources":[{"url":"https://i.scdn.co/image/ar1-avatar","width":640,"height":640}]}},"stats":{"followers":12000,"monthlyListeners":250000}}}}""",
                )
            }
            "libraryV3" -> Bridge.json.parseToJsonElement(
                """{"data":{"me":{"libraryV3":{"__typename":"LibraryPage","availableFilters":[{"id":"Playlists","name":"Playlists"},{"id":"Podcasts","name":"Podcasts"}],"items":[],"totalCount":0}}}}""",
            )
            else -> Bridge.json.parseToJsonElement("""{"data":{}}""")
        }

        private fun trackJson(tUri: String): String =
            """{"__typename":"Track","uri":"$tUri","name":"Song ${tUri.substringAfterLast(':')}","duration":{"totalMilliseconds":180000},"artists":{"items":[{"uri":"spotify:artist:ar1","profile":{"name":"Solstice"}}]},"albumOfTrack":{"uri":"spotify:album:a1","name":"Horizon"}}"""

        companion object {
            private val CALL_REGEX = Regex("""Myspoti\.call\((\d+), "([^"]+)", (.*)\)\.catch""")
        }
    }

    private class FakeSpotifyHarness(paths: DesktopPaths) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val clockMs = AtomicLong(1_000_000L)
        val host = FakeSpotifyBridgeHost()
        private val offlineHttp = OkHttpClient.Builder().addInterceptor { throw IllegalStateException("offline-bridge") }.build()
        val spotify = SpotifyApi(host = host, scope = scope, http = offlineHttp)
        val auth = object : DesktopAuthSession {
            override val state = MutableStateFlow<DesktopAuthState>(DesktopAuthState.Connected(DesktopAccountMode.SPOTIFY, "Revera", "revera", isPremium = true))
            override val accountMode = MutableStateFlow(DesktopAccountMode.SPOTIFY)
            override val spotifyApi = MutableStateFlow<SpotifyApi?>(spotify)
            override val ytmAccount = MutableStateFlow<YtmAccount?>(null)
            override val listenSyncStatus = MutableStateFlow(DesktopListenSyncSnapshot())
            override val detectedBrowsers = MutableStateFlow<List<DesktopBrowserInfo>>(emptyList())
            override suspend fun discoverBrowsers() = emptyList<DesktopBrowserInfo>()
            override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean) = state.value
            override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean) = state.value
            override suspend fun useNoAccountMode() = state.value
            override suspend fun startPassQrReceive(deviceName: String) = ""
            override suspend fun cancelPassQrReceive() = Unit
            override suspend fun reconnect() = state.value
            override suspend fun signOut() = Unit
            override fun close() = Unit
        }
        private val logger = object : DesktopLogger {
            override val entries = MutableStateFlow<List<DesktopLogEntry>>(emptyList())
            override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) = Unit
            override suspend fun exportDiagnostics(destination: File) = destination
        }
        private val localScanner = object : DesktopLocalMusicScanner {
            override val snapshot = MutableStateFlow(DesktopLocalLibrarySnapshot())
            override suspend fun scan(directories: List<String>, excludedFolders: Set<String>) = snapshot.value
            override fun readCoverArt(trackPath: String): ByteArray? = null
        }
        private val downloads = object : DesktopDownloadManager {
            override val items = MutableStateFlow<List<DesktopDownloadItem>>(emptyList())
            override suspend fun enqueue(track: DesktopAudioTrack, preferredSourceId: String?) = throw UnsupportedOperationException()
            override suspend fun retry(trackId: String, alternateSourceId: String?) = Unit
            override suspend fun retryAllFailed() = 0
            override suspend fun cancel(trackId: String) = Unit
            override suspend fun remove(trackId: String, deleteFile: Boolean) = Unit
            override fun downloadedTrack(trackId: String): DesktopDownloadItem? = null
            override fun close() = Unit
        }
        val store = DesktopLibraryStoreImpl(
            paths = paths, settingsStore = DesktopSettingsStoreImpl(paths, logger), auth = auth,
            localMusic = localScanner, downloads = downloads, logger = logger, httpClient = offlineHttp, clockMs = clockMs::get,
        )

        suspend fun bootReady() { host.messages.emit("""{"type":"ready"}"""); spotify.awaitReady() }
        fun close() = scope.cancel()
    }

    private fun buildPcmWav(sampleRate: Int, durationSeconds: Int): ByteArray {
        val channels = 2
        val bitsPerSample = 16
        val totalFrames = sampleRate * durationSeconds
        val dataSize = totalFrames * channels * (bitsPerSample / 8)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII)); put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16); putShort(1); putShort(channels.toShort()); putInt(sampleRate)
            putInt(sampleRate * channels * (bitsPerSample / 8))
            putShort((channels * (bitsPerSample / 8)).toShort()); putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII)); putInt(dataSize)
        }
        val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until totalFrames) {
            val sample = (sin(2.0 * PI * 440.0 * frame / sampleRate) * 12_000.0).toInt().toShort()
            pcm.putShort(sample); pcm.putShort(sample)
        }
        return ByteArrayOutputStream(44 + dataSize).apply { write(header.array()); write(pcm.array()) }.toByteArray()
    }
}
