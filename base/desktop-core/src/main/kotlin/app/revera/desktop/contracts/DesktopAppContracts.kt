/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import app.myspoti.api.Device
import app.myspoti.api.MediaKind
import app.myspoti.api.PlaylistAccess
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class DesktopPlaylistSummary(
    val uri: Uri,
    val name: String,
    val description: String? = null,
    val owner: String? = null,
    val imageUrl: String? = null,
    val trackCount: Int = 0,
    val editable: Boolean = false,
    val pinned: Boolean = false,
)

data class DesktopMediaItem(
    val uri: Uri,
    val kind: MediaKind,
    val title: String,
    val subtitle: String? = null,
    val imageUrl: String? = null,
    val durationMs: Long = 0L,
    val source: DesktopTrackSource = DesktopTrackSource.SPOTIFY_WEB,
    val releaseDate: String? = null,
    val releaseType: String? = null,
    val trackCount: Int = 0,
    val label: String? = null,
)

data class DesktopHomeShelf(
    val id: String,
    val title: String,
    val items: List<DesktopMediaItem>,
    val isShortcutGrid: Boolean = false,
    val isSpeedDial: Boolean = false,
)

data class DesktopSearchSnapshot(
    val query: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val tracks: List<DesktopAudioTrack> = emptyList(),
    val albums: List<DesktopMediaItem> = emptyList(),
    val artists: List<DesktopMediaItem> = emptyList(),
    val playlists: List<DesktopMediaItem> = emptyList(),
    val shows: List<DesktopMediaItem> = emptyList(),
    val episodes: List<DesktopAudioTrack> = emptyList(),
    val localTracks: List<DesktopLocalTrack> = emptyList(),
)

data class DesktopContextPage(
    val uri: Uri,
    val kind: MediaKind,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val imageUrl: String? = null,
    val headerImageUrl: String? = null,
    val primaryArtistUri: Uri? = null,
    val primaryArtistName: String? = null,
    val primaryArtistAvatarUrl: String? = null,
    val releaseDate: String? = null,
    val label: String? = null,
    val tracks: List<DesktopAudioTrack> = emptyList(),
    val trackUids: List<String?> = emptyList(),
    val relatedItems: List<DesktopMediaItem> = emptyList(),
    val releases: List<DesktopMediaItem> = emptyList(),
    val popularReleases: List<DesktopMediaItem> = emptyList(),
    val relatedArtists: List<DesktopMediaItem> = emptyList(),
    val appearsOn: List<DesktopMediaItem> = emptyList(),
    val monthlyListeners: Long? = null,
    val followersCount: Long? = null,
    val saved: Boolean = false,
    val editable: Boolean = false,
    val playlistAccess: PlaylistAccess? = null,
    val playlistPublished: Boolean? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

data class DesktopArtistDiscographyPage(
    val artistUri: Uri,
    val artistName: String,
    val artistImageUrl: String? = null,
    val releases: List<DesktopMediaItem> = emptyList(),
    val popularReleases: List<DesktopMediaItem> = emptyList(),
    val appearsOn: List<DesktopMediaItem> = emptyList(),
    val totalCount: Int = releases.size,
    val error: String? = null,
)

interface DesktopLibraryStore {
    val homeShelves: StateFlow<List<DesktopHomeShelf>>
    val homeFeed: StateFlow<DesktopHomeFeedSnapshot>
        get() = MutableStateFlow(DesktopHomeFeedSnapshot(shelves = homeShelves.value))
    val homeLoading: StateFlow<Boolean>
    val homeError: StateFlow<String?>
    val playlists: StateFlow<List<DesktopPlaylistSummary>>
    val likedTracks: StateFlow<List<DesktopAudioTrack>>
    val savedAlbums: StateFlow<List<DesktopMediaItem>>
    val savedArtists: StateFlow<List<DesktopMediaItem>>
    val savedPodcasts: StateFlow<List<DesktopMediaItem>>
    val libraryLoading: StateFlow<Boolean>
    val searchState: StateFlow<DesktopSearchSnapshot>
    val localLibrary: StateFlow<DesktopLocalLibrarySnapshot>
    val recentSearchItems: StateFlow<List<DesktopMediaItem>>
        get() = MutableStateFlow(emptyList())
    val categories: StateFlow<List<DesktopCategoryItem>>
        get() = MutableStateFlow(emptyList())
    val whatsNew: StateFlow<DesktopWhatsNewSnapshot>
        get() = MutableStateFlow(DesktopWhatsNewSnapshot())
    val recents: StateFlow<DesktopRecentsSnapshot>
        get() = MutableStateFlow(DesktopRecentsSnapshot())
    val friendActivity: StateFlow<List<DesktopFriendActivity>>
        get() = MutableStateFlow(emptyList())
    val recap: StateFlow<DesktopRecapSnapshot>
        get() = MutableStateFlow(DesktopRecapSnapshot())

    suspend fun refreshHome(force: Boolean = false)

    suspend fun selectHomeFacet(facet: String) = refreshHome(force = true)

    suspend fun refreshLibrary(force: Boolean = false)

    suspend fun search(query: String)

    suspend fun refreshRecentSearches() = Unit

    suspend fun clearRecentSearches() = Unit

    suspend fun loadContext(uri: Uri): DesktopContextPage

    suspend fun loadArtistDiscography(artistUri: Uri): DesktopArtistDiscographyPage {
        val page = loadContext(artistUri)
        return DesktopArtistDiscographyPage(
            artistUri = page.uri,
            artistName = page.title,
            artistImageUrl = page.imageUrl,
            releases = page.releases,
            popularReleases = page.popularReleases.ifEmpty { page.releases },
            appearsOn = page.appearsOn,
            totalCount = page.releases.size,
            error = page.error,
        )
    }

    suspend fun toggleLike(track: DesktopAudioTrack): Boolean

    suspend fun isLiked(uri: Uri): Boolean

    suspend fun togglePinPlaylist(uri: Uri)

    suspend fun scanLocalFolders()

    suspend fun addLocalFolder(path: String)

    suspend fun removeLocalFolder(path: String)

    suspend fun refreshCategories() = Unit

    suspend fun loadCategory(uri: Uri, title: String = "Category"): DesktopContextPage =
        DesktopContextPage(uri = uri, kind = MediaKind.PLAYLIST, title = title)

    suspend fun refreshWhatsNew(filter: DesktopWhatsNewFilter = DesktopWhatsNewFilter.ALL) = Unit

    suspend fun refreshRecents() = Unit

    suspend fun refreshFriendActivity() = Unit

    suspend fun refreshRecap(range: DesktopRecapRange = DesktopRecapRange.SHORT_TERM) = Unit

    suspend fun createPlaylist(name: String): Uri? = null

    suspend fun renamePlaylist(uri: Uri, name: String) = Unit

    suspend fun updatePlaylistDetails(uri: Uri, name: String, description: String) = renamePlaylist(uri, name)

    suspend fun setPlaylistCover(uri: Uri, jpegBytes: ByteArray?) = Unit

    suspend fun setPlaylistPublic(uri: Uri, isPublic: Boolean) = Unit

    suspend fun setPlaylistPublished(uri: Uri, published: Boolean) = Unit

    suspend fun createPlaylistInviteLink(uri: Uri): String? = null

    suspend fun deletePlaylist(uri: Uri) = Unit

    suspend fun addTrackToPlaylist(playlistUri: Uri, trackUri: Uri) = Unit

    suspend fun removeTrackFromPlaylist(playlistUri: Uri, trackUid: String) = Unit

    suspend fun toggleFollowContext(uri: Uri, kind: MediaKind): Boolean = false

    suspend fun startRadioFrom(seedUri: Uri): DesktopContextPage? = null

    suspend fun loadTrackCredits(trackUri: Uri): DesktopTrackCredits? = null

    suspend fun recordLocalPlay(track: DesktopAudioTrack) = Unit
}

interface DesktopPlaybackController {
    val playback: StateFlow<DesktopPlaybackState>
    val dsp: StateFlow<DesktopDspConfig>
    val lyrics: StateFlow<DesktopLyricsState>
    val devices: StateFlow<List<Device>>
    val sleepTimerRemainingMs: StateFlow<Long?>
        get() = MutableStateFlow(null)
    val sleepTimerEndOfTrack: StateFlow<Boolean>
        get() = MutableStateFlow(false)
    val abLoop: StateFlow<DesktopAbLoopState>
        get() = MutableStateFlow(DesktopAbLoopState())
    val jam: StateFlow<DesktopJamSnapshot>
        get() = MutableStateFlow(DesktopJamSnapshot())

    suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack> = emptyList())

    suspend fun playContext(
        uri: Uri,
        startTrackUri: Uri? = null,
        order: List<Uri>? = null,
        preloadedTracks: List<DesktopAudioTrack> = emptyList(),
    )

    suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?)

    suspend fun playRadioStation(station: DesktopRadioStation) = play(station.toAudioTrack())

    suspend fun togglePlayPause()

    suspend fun pause()

    suspend fun resume()

    suspend fun seekTo(positionMs: Long)

    suspend fun next()

    suspend fun previous()

    suspend fun setVolume(volume: Float)

    suspend fun setMuted(muted: Boolean)

    suspend fun setShuffle(enabled: Boolean)

    suspend fun setRepeat(mode: Repeat)

    suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean = false)

    suspend fun skipToQueueIndex(index: Int)

    suspend fun moveQueueItem(fromIndex: Int, toIndex: Int)

    suspend fun removeQueueItem(index: Int)

    suspend fun clearQueue()

    suspend fun refreshDevices()

    suspend fun transferToDevice(deviceId: String)

    suspend fun updateDsp(transform: (DesktopDspConfig) -> DesktopDspConfig)

    suspend fun refreshLyrics(preferredProvider: String? = null, force: Boolean = false)

    suspend fun setSleepTimerMinutes(minutes: Int?) = Unit

    suspend fun setSleepTimerEndOfTrack(enabled: Boolean) = Unit

    fun setAbLoopPointA() = Unit

    fun setAbLoopPointB() = Unit

    fun clearAbLoop() = Unit

    suspend fun refreshJam() = Unit

    suspend fun startJam() = Unit

    suspend fun joinJam(token: String) = Unit

    suspend fun leaveJam() = Unit

    suspend fun endJam() = Unit

    fun startReveraRoom(allowGuestControl: Boolean = true, relayUrl: String? = null) = Unit

    fun setJamMirrorEnabled(enabled: Boolean) = Unit

    fun setJamGuestControl(allow: Boolean) = Unit
}

data class DesktopAppServices(
    val settings: DesktopSettingsStore,
    val auth: DesktopAuthSession,
    val playback: DesktopPlaybackController,
    val library: DesktopLibraryStore,
    val extensions: DesktopExtensionHost,
    val downloads: DesktopDownloadManager,
    val lyrics: DesktopLyricsResolver,
    val localMusic: DesktopLocalMusicScanner,
    val os: DesktopOsIntegration,
    val logger: DesktopLogger,
    val autoEqCatalog: suspend () -> List<DesktopAutoEqProfile>,
    val radio: DesktopRadioService,
    val debug: DesktopDebugMonitor = NoopDesktopDebugMonitor,
    val accessKey: DesktopAccessKeyService = DisabledDesktopAccessKeyService,
    val canvas: DesktopCanvasService = NoopDesktopCanvasService,
    val extensionCatalog: DesktopExtensionCatalogService = NoopDesktopExtensionCatalogService,
)
