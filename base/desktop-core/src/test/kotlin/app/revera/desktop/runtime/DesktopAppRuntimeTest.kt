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
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopRecapRange
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewFilter
import app.revera.desktop.os.DesktopSettingsStoreImpl
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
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
import kotlin.math.PI
import kotlin.math.sin

class DesktopAppRuntimeTest {

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"),
        dataDir = File(root, "data"),
        cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"),
        extensionsDir = File(root, "extensions"),
        downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"),
        lyricsCacheDir = File(root, "lyrics-cache"),
        streamCacheDir = File(root, "stream-cache"),
    ).also { it.ensureDirectories() }

    @Test
    fun createsRuntimeInitializesSubsystemsScansLocalTrackAndClosesCleanly(@TempDir tempDir: Path) = runBlocking {
        val root = tempDir.toFile()
        val paths = testPaths(root)
        val musicDir = File(root, "music").apply { mkdirs() }
        val albumDir = File(musicDir, "Night Drive").apply { mkdirs() }
        val wavFile = File(albumDir, "Solstice - Midnight Signal.wav")
        wavFile.writeBytes(buildPcmWav(sampleRate = 44_100, durationSeconds = 1))
        File(albumDir, "Solstice - Midnight Signal.lrc").writeText(
            "[00:00.10] First line on desktop\n[00:00.60] Second line on desktop\n",
            Charsets.UTF_8,
        )

        // Disable OS media controls for deterministic headless test execution.
        DesktopSettingsStoreImpl(paths).update {
            it.copy(
                enableOsMediaControls = false,
                closeToTray = false,
                minimizeToTray = false,
                localMusicDirectories = listOf(musicDir.absolutePath),
            )
        }

        val runtime = DesktopAppRuntime.create(pathsOverride = paths)
        try {
            val services = runtime.services
            services.extensions.initialize()
            assertTrue(services.extensions.extensions.value.size >= 9)

            val autoEqProfiles = services.autoEqCatalog()
            assertTrue(autoEqProfiles.size > 100)

            assertFalse(services.radio.isFavorite("station-1"))
            val sampleStation = DesktopRadioStation(
                uuid = "station-1",
                name = "Nightwave FM",
                streamUrl = "https://stream.example.invalid/nightwave.mp3",
                codec = "MP3",
                bitrateKbps = 192,
            )
            assertTrue(services.radio.toggleFavorite(sampleStation))
            assertTrue(services.radio.isFavorite("station-1"))
            assertEquals(1, services.radio.snapshot.value.favorites.size)

            val session = services.auth.useNoAccountMode()
            assertTrue(session is DesktopAuthState.Connected)
            assertEquals(DesktopAccountMode.NONE, (session as DesktopAuthState.Connected).mode)

            services.library.scanLocalFolders()
            val localSnapshot = services.library.localLibrary.value
            assertEquals(1, localSnapshot.tracks.size)
            val scanned = localSnapshot.tracks.first()
            assertEquals("Midnight Signal", scanned.title)
            assertEquals("Solstice", scanned.artist)

            services.library.refreshHome(force = true)
            assertEquals(services.library.homeFeed.value.shelves, services.library.homeShelves.value)

            services.library.search("Midnight")
            val searchResult = services.library.searchState.value
            assertFalse(searchResult.loading)
            assertTrue(searchResult.localTracks.any { it.title == "Midnight Signal" })

            val localTrack = searchResult.localTracks.first { it.title == "Midnight Signal" }
            val audioTrack = localTrack.toAudioTrack().copy(durationMs = 120_000L)
            val lyrics = services.lyrics.resolve(audioTrack)
            assertNotNull(lyrics)
            assertEquals(2, lyrics?.lines?.size)

            val secondTrack = DesktopAudioTrack(
                id = "echo-1",
                uri = "local:track:echo-1",
                title = "Echo Horizon",
                artist = "Vesper",
                album = "Dawn",
                durationMs = 180_000L,
                source = DesktopTrackSource.LOCAL_FILE,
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

            services.playback.updateDsp {
                it.copy(
                    eqEnabled = true,
                    speed = 0.85f,
                    linkPitchToSpeed = true,
                )
            }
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
                HomeChip(
                    id = "music-chip",
                    label = "Music",
                    subChips = listOf(HomeChip("music-following-chip", "Following")),
                ),
                HomeChip(id = "podcasts-chip", label = "Podcasts"),
                HomeChip(id = "audiobooks-chip", label = "Audiobooks"),
            ),
        )
        val settings = DesktopSettings(hidePodcasts = true, hideAudiobooks = true, hideDj = true)
        val snapshot = DesktopLibraryExtras.buildSpotifyHomeFeed(feed, activeFacet = "", settings = settings)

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
        assertEquals(
            "music-following-chip",
            DesktopLibraryExtras.resolveNextHomeFacet("music-chip", "music-following-chip", snapshot.chips),
        )
        assertEquals(
            "music-chip",
            DesktopLibraryExtras.resolveNextHomeFacet("music-following-chip", "music-following-chip", snapshot.chips),
        )
    }

    @Test
    fun mapsWhatsNewSectionsAndUnseenIds() {
        val nowMs = Instant.parse("2026-12-25T12:00:00Z").toEpochMilli()
        val todayIso = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC))
        val items = listOf(
            WhatsNewItem(
                id = "wn-1",
                state = WhatsNewState.NEW,
                album = Album(
                    uri = "spotify:album:new1",
                    name = "Solar Flare",
                    artists = listOf(ArtistRef("spotify:artist:1", "Solstice")),
                    images = emptyList(),
                    type = "SINGLE",
                    releaseDate = todayIso,
                    trackCount = 1,
                ),
            ),
            WhatsNewItem(
                id = "wn-2",
                state = WhatsNewState.SEEN,
                stateAt = "2026-12-20T08:00:00Z",
                album = Album(
                    uri = "spotify:album:old1",
                    name = "Past Echoes",
                    artists = listOf(ArtistRef("spotify:artist:2", "Vesper")),
                    images = emptyList(),
                    type = "ALBUM",
                    releaseDate = "2026-12-18",
                    trackCount = 10,
                ),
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

    private fun buildPcmWav(sampleRate: Int, durationSeconds: Int): ByteArray {
        val channels = 2
        val bitsPerSample = 16
        val totalFrames = sampleRate * durationSeconds
        val dataSize = totalFrames * channels * (bitsPerSample / 8)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(sampleRate * channels * (bitsPerSample / 8))
        header.putShort((channels * (bitsPerSample / 8)).toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)

        val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until totalFrames) {
            val sample = (sin(2.0 * PI * 440.0 * frame / sampleRate) * 12_000.0).toInt().toShort()
            pcm.putShort(sample)
            pcm.putShort(sample)
        }
        return ByteArrayOutputStream(44 + dataSize).apply {
            write(header.array())
            write(pcm.array())
        }.toByteArray()
    }
}
