/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import app.myspoti.api.Device
import app.myspoti.api.MediaKind
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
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
)

data class DesktopHomeShelf(
    val id: String,
    val title: String,
    val items: List<DesktopMediaItem>,
)

data class DesktopSearchSnapshot(
    val query: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val tracks: List<DesktopAudioTrack> = emptyList(),
    val albums: List<DesktopMediaItem> = emptyList(),
    val artists: List<DesktopMediaItem> = emptyList(),
    val playlists: List<DesktopMediaItem> = emptyList(),
    val localTracks: List<DesktopLocalTrack> = emptyList(),
)

data class DesktopContextPage(
    val uri: Uri,
    val kind: MediaKind,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val imageUrl: String? = null,
    val tracks: List<DesktopAudioTrack> = emptyList(),
    val relatedItems: List<DesktopMediaItem> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

interface DesktopLibraryStore {
    val homeShelves: StateFlow<List<DesktopHomeShelf>>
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

    suspend fun refreshHome(force: Boolean = false)

    suspend fun refreshLibrary(force: Boolean = false)

    suspend fun search(query: String)

    suspend fun loadContext(uri: Uri): DesktopContextPage

    suspend fun toggleLike(track: DesktopAudioTrack): Boolean

    suspend fun isLiked(uri: Uri): Boolean

    suspend fun togglePinPlaylist(uri: Uri)

    suspend fun scanLocalFolders()

    suspend fun addLocalFolder(path: String)

    suspend fun removeLocalFolder(path: String)
}

interface DesktopPlaybackController {
    val playback: StateFlow<DesktopPlaybackState>
    val dsp: StateFlow<DesktopDspConfig>
    val lyrics: StateFlow<DesktopLyricsState>
    val devices: StateFlow<List<Device>>

    suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack> = emptyList())

    suspend fun playContext(uri: Uri, startTrackUri: Uri? = null)

    suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?)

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
)
