/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Uri
import app.myspoti.api.canonicalUri
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.runtime.DesktopLibraryMappers.toSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates playlist list state, pinning, and Spotify playlist CRUD mutations with
 * immediate local cache invalidation for [DesktopLibraryStoreImpl].
 */
internal class DesktopLibraryPlaylistController(
    private val settingsStore: DesktopSettingsStore,
    private val logger: DesktopLogger,
    private val contextCache: TimedLruFlightCache<DesktopContextPage>,
    private val likedCache: TimedLruFlightCache<Boolean>,
    private val ensureSessionCoherence: () -> Unit,
    private val readySpotify: () -> SpotifyApi?,
    private val normalizeContextUri: (Uri) -> Uri,
) {
    private val _playlists = MutableStateFlow<List<DesktopPlaylistSummary>>(emptyList())
    val playlists: StateFlow<List<DesktopPlaylistSummary>> = _playlists.asStateFlow()

    fun setPlaylists(items: List<DesktopPlaylistSummary>) {
        _playlists.value = items
    }

    suspend fun togglePinPlaylist(uri: Uri) {
        val updated = settingsStore.update { cur ->
            val next = if (uri in cur.pinnedPlaylistUris) {
                cur.pinnedPlaylistUris.filterNot { it == uri }
            } else {
                cur.pinnedPlaylistUris + uri
            }
            cur.copy(pinnedPlaylistUris = next)
        }
        val pinnedSet = updated.pinnedPlaylistUris.toSet()
        _playlists.value = _playlists.value.map { it.copy(pinned = it.uri in pinnedSet) }
    }

    suspend fun createPlaylist(name: String): Uri? {
        ensureSessionCoherence()
        val trimmed = name.trim()
        val spotify = readySpotify() ?: return null
        if (trimmed.isEmpty()) return null
        return guarded("createPlaylist", null) {
            val uri = spotify.playlists.create(trimmed)
            val createdKey = normalizeContextUri(uri)
            likedCache.put(createdKey, true)
            contextCache.invalidate(createdKey)
            refreshMyPlaylists(spotify)
            uri
        }
    }

    suspend fun renamePlaylist(uri: Uri, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        mutateSpotifyPlaylist("renamePlaylist", uri) { sp, key ->
            sp.playlists.rename(key, trimmed)
            updateCachedPlaylist(uri, key) { it.copy(name = trimmed) }
        }
    }

    suspend fun updatePlaylistDetails(uri: Uri, name: String, description: String) {
        val cleanName = name.trim()
        val cleanDesc = description.trim()
        mutateSpotifyPlaylist("updatePlaylistDetails", uri) { sp, key ->
            DesktopPlaylistMutations.updateDetails(sp, key, cleanName, cleanDesc)
            updateCachedPlaylist(uri, key) {
                it.copy(
                    name = cleanName.ifEmpty { it.name },
                    description = cleanDesc.ifBlank { null },
                )
            }
        }
    }

    suspend fun setPlaylistCover(uri: Uri, jpegBytes: ByteArray?) =
        mutateSpotifyPlaylist("setPlaylistCover", uri) { sp, key ->
            DesktopPlaylistMutations.setCover(sp, key, jpegBytes)
            refreshMyPlaylists(sp)
        }

    suspend fun setPlaylistPublic(uri: Uri, isPublic: Boolean) =
        mutateSpotifyPlaylist("setPlaylistPublic", uri) { sp, key ->
            DesktopPlaylistMutations.setPublic(sp, key, isPublic)
        }

    suspend fun setPlaylistPublished(uri: Uri, published: Boolean) =
        mutateSpotifyPlaylist("setPlaylistPublished", uri) { sp, key ->
            DesktopPlaylistMutations.setPublished(sp, key, published)
        }

    suspend fun createPlaylistInviteLink(uri: Uri): String? {
        ensureSessionCoherence()
        val sp = readySpotify() ?: return null
        if (!uri.startsWith("spotify:")) return null
        return guarded("createPlaylistInviteLink", null) {
            DesktopPlaylistMutations.createInviteLink(sp, normalizeContextUri(uri))
        }
    }

    suspend fun deletePlaylist(uri: Uri) = mutateSpotifyPlaylist("deletePlaylist", uri) { sp, key ->
        sp.playlists.delete(key)
        _playlists.value = _playlists.value.filterNot { matchesPlaylist(it.uri, uri, key) }
        if (settingsStore.current().pinnedPlaylistUris.any { matchesPlaylist(it, uri, key) }) {
            settingsStore.update { cur ->
                cur.copy(pinnedPlaylistUris = cur.pinnedPlaylistUris.filterNot { matchesPlaylist(it, uri, key) })
            }
        }
        likedCache.invalidate(key)
    }

    suspend fun addTrackToPlaylist(playlistUri: Uri, trackUri: Uri) {
        if (trackUri.isBlank()) return
        mutateSpotifyPlaylist("addTrackToPlaylist", playlistUri) { sp, key ->
            sp.playlists.addTracks(key, listOf(trackUri))
            updateCachedPlaylist(playlistUri, key) { it.copy(trackCount = it.trackCount + 1) }
        }
    }

    suspend fun removeTrackFromPlaylist(playlistUri: Uri, trackUid: String) {
        if (trackUid.isBlank()) return
        mutateSpotifyPlaylist("removeTrackFromPlaylist", playlistUri) { sp, key ->
            sp.playlists.removeTracks(key, listOf(trackUid))
            updateCachedPlaylist(playlistUri, key) { it.copy(trackCount = (it.trackCount - 1).coerceAtLeast(0)) }
        }
    }

    suspend fun refreshMyPlaylists(spotify: SpotifyApi) {
        val pinned = settingsStore.current().pinnedPlaylistUris.toSet()
        guarded("Refresh playlists", null) { spotify.playlists.mine(forceRefresh = true) }?.let { mine ->
            _playlists.value = mine.map { it.toSummary(it.uri in pinned) }
        }
    }

    private suspend fun mutateSpotifyPlaylist(op: String, uri: Uri, block: suspend (SpotifyApi, Uri) -> Unit) {
        ensureSessionCoherence()
        val sp = readySpotify() ?: return
        if (!uri.startsWith("spotify:")) return
        val key = normalizeContextUri(uri)
        try {
            block(sp, key)
            contextCache.invalidate(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "$op failed: ${e.message}", e)
        }
    }

    private fun updateCachedPlaylist(
        uri: Uri,
        key: Uri,
        transform: (DesktopPlaylistSummary) -> DesktopPlaylistSummary,
    ) {
        _playlists.value = _playlists.value.map {
            if (matchesPlaylist(it.uri, uri, key)) transform(it) else it
        }
    }

    private fun matchesPlaylist(candidate: Uri, raw: Uri, canonical: Uri): Boolean =
        candidate == raw || canonicalUri(candidate) == canonical

    private inline fun <T> guarded(op: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "$op failed: ${e.message}", e)
        fallback
    }

    companion object {
        private const val TAG = "DesktopLibraryStore"
    }
}
