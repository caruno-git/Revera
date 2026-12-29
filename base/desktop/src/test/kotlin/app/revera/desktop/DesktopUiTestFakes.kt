/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import app.myspoti.api.Device
import app.myspoti.api.MediaKind
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAbLoopState
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopBrowserKind
import app.revera.desktop.contracts.DesktopCategoryItem
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopEqPreset
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopFriendActivity
import app.revera.desktop.contracts.DesktopHomeChip
import app.revera.desktop.contracts.DesktopHomeFeedSnapshot
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopJamSnapshot
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopLocalArtist
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalMusicScanner
import app.revera.desktop.contracts.DesktopLocalPlaySummary
import app.revera.desktop.contracts.DesktopLocalTrack
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopRadioService
import app.revera.desktop.contracts.DesktopRadioSnapshot
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopRadioTag
import app.revera.desktop.contracts.DesktopRecapSnapshot
import app.revera.desktop.contracts.DesktopRecentEntry
import app.revera.desktop.contracts.DesktopRecentsSnapshot
import app.revera.desktop.contracts.DesktopReverbPreset
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewItem
import app.revera.desktop.contracts.DesktopWhatsNewSnapshot
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

internal fun createFakeDesktopServices(
    root: File,
    themeMode: DesktopThemeMode = DesktopThemeMode.DARK,
): DesktopAppServices {
    DesktopUiTestArtwork.seedAll()
    val paths = DesktopPaths(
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

    val sampleTracks = listOf(
        DesktopAudioTrack(
            id = "t1",
            uri = "spotify:track:t1",
            title = "Midnight Telemetry",
            artist = "Kino Synth",
            primaryArtistUri = "spotify:artist:1",
            album = "Northern Lights",
            albumUri = "spotify:album:al1",
            durationMs = 234_000L,
            coverUrl = DesktopUiTestArtwork.COVER_NORTHERN,
            source = DesktopTrackSource.LOCAL_FILE,
            codec = "flac",
            sampleRateHz = 96_000,
            bitDepth = 24,
            bitrateKbps = 2810,
        ),
        DesktopAudioTrack(
            id = "t2",
            uri = "spotify:track:t2",
            title = "Signal Cascade",
            artist = "Rust Wave",
            album = "Northern Lights",
            durationMs = 198_000L,
            coverUrl = DesktopUiTestArtwork.COVER_ANALOG,
            source = DesktopTrackSource.DOWNLOAD,
            codec = "flac",
            sampleRateHz = 44_100,
            bitDepth = 16,
            bitrateKbps = 980,
        ),
    )

    val settingsFlow = MutableStateFlow(
        DesktopSettings(
            accountMode = DesktopAccountMode.SPOTIFY,
            themeMode = themeMode,
            onboardingCompleted = true,
            pinnedPlaylistUris = listOf("spotify:playlist:demo1"),
        ),
    )
    val settingsStore = object : DesktopSettingsStore {
        override val settings: StateFlow<DesktopSettings> = settingsFlow
        override fun current(): DesktopSettings = settingsFlow.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings =
            transform(settingsFlow.value).also { settingsFlow.value = it }
        override suspend fun reload(): DesktopSettings = settingsFlow.value
        override suspend fun reset(): DesktopSettings = DesktopSettings().also { settingsFlow.value = it }
    }

    val auth = object : DesktopAuthSession {
        override val state = MutableStateFlow<DesktopAuthState>(
            DesktopAuthState.Connected(DesktopAccountMode.SPOTIFY, "Komarov", "komarov", isPremium = true),
        )
        override val accountMode = MutableStateFlow(DesktopAccountMode.SPOTIFY)
        override val spotifyApi = MutableStateFlow<SpotifyApi?>(null)
        override val ytmAccount = MutableStateFlow<YtmAccount?>(null)
        override val listenSyncStatus = MutableStateFlow(DesktopListenSyncSnapshot(enabled = true, running = true, provider = "spotify"))
        override val detectedBrowsers = MutableStateFlow(emptyList<DesktopBrowserInfo>())
        override suspend fun discoverBrowsers() = detectedBrowsers.value
        override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean) = state.value
        override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean) = state.value
        override suspend fun useNoAccountMode() = state.value
        override suspend fun startPassQrReceive(deviceName: String) = "orpheon://pass?v=1&a=192.168.1.20:41234&k=demo&t=demo&n=Revera"
        override suspend fun cancelPassQrReceive() = Unit
        override suspend fun reconnect() = state.value
        override suspend fun signOut() = Unit
        override fun close() = Unit
    }

    val sampleLyrics = DesktopLyrics(
        trackKey = "t1",
        provider = "BetterLyrics",
        synced = true,
        wordSynced = true,
        lines = listOf(
            DesktopLyricLine(
                startMs = 0L,
                endMs = 4_000L,
                text = "Neon signals crossing the midnight wire",
                words = listOf(
                    DesktopLyricWord(0L, 900L, "Neon "),
                    DesktopLyricWord(900L, 1_900L, "signals "),
                    DesktopLyricWord(1_900L, 2_800L, "crossing "),
                    DesktopLyricWord(2_800L, 4_000L, "the midnight wire"),
                ),
            ),
            DesktopLyricLine(
                startMs = 4_000L,
                endMs = 9_000L,
                text = "Lossless waves through open glass",
                words = listOf(
                    DesktopLyricWord(4_000L, 5_500L, "Lossless "),
                    DesktopLyricWord(5_500L, 7_000L, "waves "),
                    DesktopLyricWord(7_000L, 9_000L, "through open glass"),
                ),
            ),
            DesktopLyricLine(
                startMs = 9_000L,
                endMs = 14_000L,
                text = "City lights hum softly in the rain",
            ),
        ),
    )

    val playback = object : DesktopPlaybackController {
        override val playback = MutableStateFlow(
            DesktopPlaybackState(
                currentTrack = sampleTracks[0],
                isPlaying = true,
                positionMs = 2_400L,
                durationMs = 234_000L,
                queue = sampleTracks,
                queueIndex = 0,
                stats = DesktopAudioStats(
                    sourceLabel = "Local",
                    codec = "FLAC",
                    container = "FLAC",
                    sampleRateHz = 96_000,
                    bitDepth = 24,
                    bitrateKbps = 2810,
                    channels = 2,
                    decoderBackend = "Rust Symphonia",
                    outputDevice = "WASAPI Default",
                    dspBypassActive = false,
                    eqActive = true,
                    reverbActive = true,
                    speedFactor = 1.0f,
                    pitchFactor = 1.0f,
                    bufferFilledMs = 240L,
                    prefetchedCount = 2,
                ),
            ),
        )
        override val dsp = MutableStateFlow(
            DesktopDspConfig(
                eqEnabled = true,
                eqPreset = DesktopEqPreset.ROCK,
                bandGainsDb = DesktopEqPreset.ROCK.gainsDb.toList(),
                preampDb = DesktopEqPreset.ROCK.preampDb,
                reverbEnabled = true,
                reverbPreset = DesktopReverbPreset.ROOM,
                reverbMix = DesktopReverbPreset.ROOM.mix,
            ),
        )
        override val lyrics = MutableStateFlow<DesktopLyricsState>(
            DesktopLyricsState.Loaded(sampleLyrics, listOf("BetterLyrics", "AMLL", "LRCLIB")),
        )
        override val devices = MutableStateFlow(
            listOf(Device("pc", "Revera Desktop", "Computer", active = true, volume = 0.85, local = true)),
        )
        override val sleepTimerRemainingMs = MutableStateFlow<Long?>(900_000L)
        override val sleepTimerEndOfTrack = MutableStateFlow(false)
        override val abLoop = MutableStateFlow(DesktopAbLoopState(12_000L, 45_000L))
        override val jam = MutableStateFlow(DesktopJamSnapshot(available = true, active = false))
        override suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack>) = Unit
        override suspend fun playContext(
            uri: Uri,
            startTrackUri: Uri?,
            order: List<Uri>?,
            preloadedTracks: List<DesktopAudioTrack>,
        ) = Unit
        override suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?) = Unit
        override suspend fun togglePlayPause() = Unit
        override suspend fun pause() = Unit
        override suspend fun resume() = Unit
        override suspend fun seekTo(positionMs: Long) = Unit
        override suspend fun next() = Unit
        override suspend fun previous() = Unit
        override suspend fun setVolume(volume: Float) = Unit
        override suspend fun setMuted(muted: Boolean) = Unit
        override suspend fun setShuffle(enabled: Boolean) = Unit
        override suspend fun setRepeat(mode: Repeat) = Unit
        override suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) = Unit
        override suspend fun skipToQueueIndex(index: Int) = Unit
        override suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun removeQueueItem(index: Int) = Unit
        override suspend fun clearQueue() = Unit
        override suspend fun refreshDevices() = Unit
        override suspend fun transferToDevice(deviceId: String) = Unit
        override suspend fun updateDsp(transform: (DesktopDspConfig) -> DesktopDspConfig) {
            dsp.value = transform(dsp.value)
        }
        override suspend fun refreshLyrics(preferredProvider: String?, force: Boolean) = Unit
    }

    val shortcutShelf = DesktopHomeShelf(
        id = "shortcuts",
        title = "",
        isShortcutGrid = true,
        items = listOf(
            DesktopMediaItem("spotify:collection:tracks", MediaKind.PLAYLIST, "Liked Songs", "128 tracks"),
            DesktopMediaItem("spotify:playlist:demo1", MediaKind.PLAYLIST, "Night Coding", "Komarov", DesktopUiTestArtwork.COVER_NIGHT_CODING),
            DesktopMediaItem("spotify:album:al1", MediaKind.ALBUM, "Northern Lights", "Kino Synth", DesktopUiTestArtwork.COVER_NORTHERN),
            DesktopMediaItem("spotify:artist:ar1", MediaKind.ARTIST, "Husky", "Artist", DesktopUiTestArtwork.COVER_HUSKY),
            DesktopMediaItem("spotify:playlist:demo2", MediaKind.PLAYLIST, "Daily Mix 1", "Spotify", DesktopUiTestArtwork.COVER_DAILY_1),
            DesktopMediaItem("spotify:playlist:demo3", MediaKind.PLAYLIST, "Discover Weekly", "Spotify", DesktopUiTestArtwork.COVER_DISCOVER),
            DesktopMediaItem("spotify:album:al2", MediaKind.ALBUM, "Analog Drift", "Rust Wave", DesktopUiTestArtwork.COVER_ANALOG),
            DesktopMediaItem("spotify:playlist:demo4", MediaKind.PLAYLIST, "Late Night Synth", "Revera", DesktopUiTestArtwork.COVER_RELEASE),
        ),
    )
    val jumpBackShelf = DesktopHomeShelf(
        id = "jump-back",
        title = "Jump back in",
        items = listOf(
            DesktopMediaItem("spotify:album:al1", MediaKind.ALBUM, "Northern Lights", "Kino Synth", DesktopUiTestArtwork.COVER_NORTHERN),
            DesktopMediaItem("spotify:album:al2", MediaKind.ALBUM, "Analog Drift", "Rust Wave", DesktopUiTestArtwork.COVER_ANALOG),
            DesktopMediaItem("spotify:artist:ar1", MediaKind.ARTIST, "Husky", "Artist", DesktopUiTestArtwork.COVER_HUSKY),
            DesktopMediaItem("spotify:playlist:demo1", MediaKind.PLAYLIST, "Night Coding", "Komarov", DesktopUiTestArtwork.COVER_NIGHT_CODING),
            DesktopMediaItem("spotify:album:al3", MediaKind.ALBUM, "Night Bus", "City Pulse", DesktopUiTestArtwork.COVER_NIGHT_BUS),
        ),
    )
    val madeForYouShelf = DesktopHomeShelf(
        id = "made-for-you",
        title = "Made For Komarov",
        items = listOf(
            DesktopMediaItem("spotify:playlist:m1", MediaKind.PLAYLIST, "Daily Mix 1", "Kino Synth, Rust Wave", DesktopUiTestArtwork.COVER_DAILY_1),
            DesktopMediaItem("spotify:playlist:m2", MediaKind.PLAYLIST, "Release Radar", "Fresh drops every Friday", DesktopUiTestArtwork.COVER_RELEASE),
            DesktopMediaItem("spotify:playlist:m3", MediaKind.PLAYLIST, "Discover Weekly", "Your weekly mixtape", DesktopUiTestArtwork.COVER_DISCOVER),
            DesktopMediaItem("spotify:playlist:m4", MediaKind.PLAYLIST, "On Repeat", "Songs you love right now", DesktopUiTestArtwork.COVER_ON_REPEAT),
            DesktopMediaItem("spotify:album:al3b", MediaKind.ALBUM, "Night Bus", "City Pulse", DesktopUiTestArtwork.COVER_NIGHT_BUS),
        ),
    )
    val shelves = listOf(shortcutShelf, jumpBackShelf, madeForYouShelf)

    val localTracks = listOf(
        DesktopLocalTrack(
            id = "t1",
            path = "Z:\\music\\midnight.flac",
            title = "Midnight Telemetry",
            artist = "Kino Synth",
            album = "Northern Lights",
            durationMs = 234_000L,
            codec = "flac",
            sampleRateHz = 96_000,
            bitDepth = 24,
            bitrateKbps = 2810,
        ),
    )
    val localAlbum = DesktopLocalAlbum("al1", "Northern Lights", "Kino Synth", 2026, localTracks, null)
    val localSnap = DesktopLocalLibrarySnapshot(
        tracks = localTracks,
        albums = listOf(localAlbum),
        artists = listOf(DesktopLocalArtist("Kino Synth", listOf(localAlbum), 1)),
        folders = listOf("Z:\\music" to 1),
    )

    val library = object : DesktopLibraryStore {
        override val homeShelves = MutableStateFlow(shelves)
        override val homeFeed = MutableStateFlow(
            DesktopHomeFeedSnapshot(
                greeting = "Good afternoon",
                chips = listOf(
                    DesktopHomeChip("music-chip", "Music", listOf(DesktopHomeChip("music-following", "Following"))),
                    DesktopHomeChip("podcasts-chip", "Podcasts"),
                    DesktopHomeChip("audiobooks-chip", "Audiobooks"),
                ),
                activeFacet = "",
                shelves = shelves,
            ),
        )
        override val homeLoading = MutableStateFlow(false)
        override val homeError = MutableStateFlow<String?>(null)
        override val playlists = MutableStateFlow(
            listOf(
                DesktopPlaylistSummary("spotify:playlist:demo1", "Night Coding", owner = "Komarov", imageUrl = DesktopUiTestArtwork.COVER_NIGHT_CODING, trackCount = 42, editable = true, pinned = true),
                DesktopPlaylistSummary("spotify:playlist:demo2", "Lossless Reference", owner = "Komarov", imageUrl = DesktopUiTestArtwork.COVER_NORTHERN, trackCount = 19, editable = true),
            ),
        )
        override val likedTracks = MutableStateFlow(sampleTracks)
        override val savedAlbums = MutableStateFlow(jumpBackShelf.items)
        override val savedArtists = MutableStateFlow(listOf(DesktopMediaItem("spotify:artist:ar1", MediaKind.ARTIST, "Husky", "Artist")))
        override val savedPodcasts = MutableStateFlow(emptyList<DesktopMediaItem>())
        override val libraryLoading = MutableStateFlow(false)
        override val searchState = MutableStateFlow(DesktopSearchSnapshot())
        override val localLibrary = MutableStateFlow(localSnap)
        override val categories = MutableStateFlow(
            listOf(
                DesktopCategoryItem("spotify:page:pop", "Pop", colorHex = "#148A08"),
                DesktopCategoryItem("spotify:page:electronic", "Electronic", colorHex = "#0D73EC"),
                DesktopCategoryItem("spotify:page:hiphop", "Hip-Hop", colorHex = "#BC5900"),
                DesktopCategoryItem("spotify:page:rock", "Rock", colorHex = "#E91429"),
                DesktopCategoryItem("spotify:page:indie", "Indie", colorHex = "#E1118C"),
                DesktopCategoryItem("spotify:page:chill", "Focus & Chill", colorHex = "#503750"),
            ),
        )
        override val whatsNew = MutableStateFlow(
            DesktopWhatsNewSnapshot(
                newItems = listOf(
                    DesktopWhatsNewItem("wn1", "spotify:album:al1", MediaKind.ALBUM, "Northern Lights (Deluxe)", "Kino Synth", releaseLabel = "Today", unseen = true),
                    DesktopWhatsNewItem("wn2", "spotify:album:al2", MediaKind.ALBUM, "Analog Drift", "Rust Wave", releaseLabel = "Yesterday", unseen = true),
                ),
                unseenCount = 2,
            ),
        )
        override val recents = MutableStateFlow(
            DesktopRecentsSnapshot(
                entries = listOf(
                    DesktopRecentEntry("spotify:track:t1", MediaKind.TRACK, "Midnight Telemetry", "Kino Synth", durationMs = 234_000L, playedAtMs = System.currentTimeMillis()),
                ),
            ),
        )
        override val friendActivity = MutableStateFlow(
            listOf(
                DesktopFriendActivity("spotify:user:alex", "Alex", null, "spotify:track:t2", "Signal Cascade", "Rust Wave", null, "Northern Lights", null, "Night Coding", "spotify:playlist:demo1", System.currentTimeMillis() - 180_000L),
                DesktopFriendActivity("spotify:user:mira", "Mira", null, "spotify:track:t1", "Midnight Telemetry", "Kino Synth", null, "Northern Lights", null, "Daily Mix 1", "spotify:playlist:m1", System.currentTimeMillis() - 1_200_000L),
            ),
        )
        override val recap = MutableStateFlow(
            DesktopRecapSnapshot(
                topTracks = sampleTracks,
                topArtists = savedArtists.value,
                localPlayCount = 48,
                localListeningMinutes = 192L,
                topLocalTracks = listOf(DesktopLocalPlaySummary("Midnight Telemetry", "Kino Synth", 14, 3_276_000L)),
                topLocalArtists = listOf(DesktopLocalPlaySummary("Kino Synth", "24 plays", 24, 5_600_000L)),
            ),
        )
        override suspend fun refreshHome(force: Boolean) = Unit
        override suspend fun refreshLibrary(force: Boolean) = Unit
        override suspend fun search(query: String) = Unit
        override suspend fun loadContext(uri: Uri) = DesktopContextPage(uri, MediaKind.ALBUM, "Northern Lights", "Kino Synth", tracks = sampleTracks)
        override suspend fun toggleLike(track: DesktopAudioTrack) = true
        override suspend fun isLiked(uri: Uri) = true
        override suspend fun togglePinPlaylist(uri: Uri) = Unit
        override suspend fun scanLocalFolders() = Unit
        override suspend fun addLocalFolder(path: String) = Unit
        override suspend fun removeLocalFolder(path: String) = Unit
        override suspend fun loadTrackCredits(trackUri: Uri) = DesktopTrackCredits("Midnight Telemetry", listOf("Performed by" to listOf("Kino Synth"), "Produced by" to listOf("Revera Studio")), "Revera Records")
    }

    val radioStations = listOf(
        DesktopRadioStation("r1", "Nightride FM Synthwave", "https://stream.nightride.fm/nightride.mp3", tags = listOf("synthwave", "retrowave"), country = "Germany", codec = "MP3", bitrateKbps = 320, votes = 1820),
        DesktopRadioStation("r2", "Radio Paradise Main Mix", "https://stream.radioparadise.com/flac", tags = listOf("eclectic", "rock", "flac"), country = "United States", codec = "FLAC", bitrateKbps = 960, votes = 5400),
        DesktopRadioStation("r3", "SomaFM Groove Salad", "https://ice2.somafm.com/groovesalad-256-mp3", tags = listOf("ambient", "downtempo"), country = "United States", codec = "MP3", bitrateKbps = 256, votes = 4100),
    )
    val radio = object : DesktopRadioService {
        override val snapshot = MutableStateFlow(
            DesktopRadioSnapshot(
                stations = radioStations,
                favorites = listOf(radioStations.first()),
                popularTags = listOf(
                    DesktopRadioTag("synthwave", 420),
                    DesktopRadioTag("jazz", 1900),
                    DesktopRadioTag("ambient", 850),
                    DesktopRadioTag("rock", 4200),
                    DesktopRadioTag("lo-fi", 610),
                ),
            ),
        )
        override suspend fun loadInitial() = Unit
        override suspend fun search(query: String, tag: String?) = Unit
        override suspend fun randomStation() = radioStations.first()
        override suspend fun toggleFavorite(station: DesktopRadioStation) = true
        override fun isFavorite(uuid: String) = uuid == "r1"
    }

    val extensions = object : DesktopExtensionHost {
        override val extensions = MutableStateFlow(
            listOf(
                DesktopExtensionRecord("app.revera.builtin.lyrics.amll", "AMLL Lyrics", "1.0.0", 1, "Revera", "Word-synced TTML lyrics", true, true, "abc", listOf("lyrics.provide"), false),
                DesktopExtensionRecord("app.revera.builtin.lyrics.lrclib", "LRCLIB", "1.0.0", 1, "Revera", "Open synced lyrics", true, true, "def", listOf("lyrics.provide"), false),
            ),
        )
        override val logs = MutableStateFlow(emptyList<DesktopExtensionLogEntry>())
        override val ready = MutableStateFlow(true)
        override suspend fun initialize() = Unit
        override suspend fun installZip(zipFile: File, grantAll: Boolean) = extensions.value.first()
        override suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean) = extensions.value.first()
        override suspend fun uninstall(extensionId: String) = Unit
        override suspend fun setEnabled(extensionId: String, enabled: Boolean) = Unit
        override fun getSetting(extensionId: String, key: String): String? = null
        override fun setSetting(extensionId: String, key: String, jsonValue: String) = Unit
        override suspend fun resolveAudio(track: TrackInfo, ahead: Boolean, preferredExtensionId: String?): AudioStream? = null
        override suspend fun resolveDownload(track: TrackInfo, preferredExtensionId: String?) = emptyList<Pair<String, AudioStream>>()
        override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? = null
        override fun audioSourceIds() = listOf("ext.lossless")
        override fun downloadSourceIds() = listOf("ext.lossless")
        override fun lyricsSourceIds() = listOf("amll", "lrclib")
        override fun logsFor(extensionId: String) = emptyList<DesktopExtensionLogEntry>()
        override fun clearLogs(extensionId: String?) = Unit
        override fun close() = Unit
    }

    val downloads = object : DesktopDownloadManager {
        override val items = MutableStateFlow(
            listOf(
                DesktopDownloadItem("t2", "local:track:t2", "Signal Cascade", "Rust Wave", "Northern Lights", durationMs = 198_000L, state = DesktopDownloadState.COMPLETED, progress = 1f, outputPath = "Z:\\downloads\\Rust Wave - Signal Cascade.flac", qualityLabel = "FLAC · 16-bit · 44.1 kHz", sourceName = "Lossless Ext"),
                DesktopDownloadItem("t3", "spotify:track:t3", "Echo Chamber", "Subcarrier", "Static", durationMs = 212_000L, state = DesktopDownloadState.FAILED, failureReason = "Primary Source · Rate limited (HTTP 429)", alternateSourceId = "ext.backup", alternateSourceName = "Backup FLAC"),
            ),
        )
        override suspend fun enqueue(track: DesktopAudioTrack, preferredSourceId: String?) = items.value.first()
        override suspend fun retry(trackId: String, alternateSourceId: String?) = Unit
        override suspend fun retryAllFailed() = 1
        override suspend fun cancel(trackId: String) = Unit
        override suspend fun remove(trackId: String, deleteFile: Boolean) = Unit
        override fun downloadedTrack(trackId: String) = items.value.firstOrNull { it.trackId == trackId && it.state == DesktopDownloadState.COMPLETED }
        override fun close() = Unit
    }

    val lyrics = object : DesktopLyricsResolver {
        override suspend fun resolve(track: DesktopAudioTrack, preferredProvider: String?, forceRefresh: Boolean) = sampleLyrics
        override fun cached(trackKey: String) = sampleLyrics
        override fun availableProviders() = listOf("BetterLyrics", "AMLL", "LRCLIB")
        override suspend fun clearCache() = Unit
    }

    val localMusic = object : DesktopLocalMusicScanner {
        override val snapshot = MutableStateFlow(localSnap)
        override suspend fun scan(directories: List<String>, excludedFolders: Set<String>) = localSnap
        override fun readCoverArt(trackPath: String): ByteArray? = null
    }

    val os = object : DesktopOsIntegration {
        override val platform = DesktopPlatform.WINDOWS
        override val paths = paths
        override val commands: SharedFlow<DesktopMediaCommand> = MutableSharedFlow()
        override val seekCommands: SharedFlow<Long> = MutableSharedFlow()
        override val traySupported = true
        override val mediaControlsSupported = true
        override fun start(onShowWindow: () -> Unit, onQuit: () -> Unit) = Unit
        override fun updateMediaState(metadata: DesktopMediaMetadata) = Unit
        override fun showNotification(title: String, message: String) = Unit
        override fun pickDirectory(title: String, initialDir: File?): File? = null
        override fun pickFile(title: String, extensions: List<String>, initialDir: File?): File? = null
        override fun revealInFileManager(path: File) = true
        override fun close() = Unit
    }

    val logger = object : DesktopLogger {
        override val entries = MutableStateFlow(
            listOf(DesktopLogEntry(System.currentTimeMillis(), DesktopLogLevel.INFO, "Revera", "Desktop runtime initialized")),
        )
        override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) = Unit
        override suspend fun exportDiagnostics(destination: File) = destination
    }

    return DesktopAppServices(
        settings = settingsStore,
        auth = auth,
        playback = playback,
        library = library,
        extensions = extensions,
        downloads = downloads,
        lyrics = lyrics,
        localMusic = localMusic,
        os = os,
        logger = logger,
        autoEqCatalog = {
            listOf(
                DesktopAutoEqProfile("Sennheiser HD 650", "oratory1990", List(10) { 0f }, -4.2f),
                DesktopAutoEqProfile("Sony WH-1000XM5", "AutoEQ", List(10) { 0f }, -3.5f),
            )
        },
        radio = radio,
    )
}
