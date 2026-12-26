/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.PlaylistAccess
import app.myspoti.api.Uri
import app.myspoti.spotify.SpotifyApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Builds a user-shareable web URL for a Spotify or YouTube Music URI, or null for local/private collections. */
fun buildDesktopShareUrl(uri: Uri): String? {
    val trimmed = uri.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) return trimmed
    if (trimmed.startsWith("spotify:")) {
        val parts = trimmed.split(':')
        if (parts.size < 3) return null
        val kind = parts[1].lowercase()
        val id = parts.last().takeIf { it.isNotBlank() } ?: return null
        return when (kind) {
            "playlist", "track", "album", "artist", "show", "episode", "user" ->
                "https://open.spotify.com/$kind/$id"
            else -> null
        }
    }
    if (trimmed.startsWith("ytmusic:")) {
        val parts = trimmed.split(':')
        if (parts.size < 3) return null
        val kind = parts[1].lowercase()
        val id = parts.last().takeIf { it.isNotBlank() } ?: return null
        return when (kind) {
            "track" -> "https://music.youtube.com/watch?v=$id"
            "playlist" -> "https://music.youtube.com/playlist?list=$id"
            "album", "artist" -> "https://music.youtube.com/browse/$id"
            else -> null
        }
    }
    return null
}

internal object DesktopPlaylistMutations {
    suspend fun fetchVisibility(spotify: SpotifyApi, uri: Uri): Pair<PlaylistAccess?, Boolean?> = coroutineScope {
        val accessD = async { safeOrNull { spotify.playlists.access(uri) } }
        val publishedD = async { safeOrNull { spotify.playlists.published(uri) } }
        accessD.await() to publishedD.await()
    }

    suspend fun updateDetails(spotify: SpotifyApi, key: Uri, name: String, description: String) {
        val cleanName = name.trim()
        if (cleanName.isNotEmpty()) spotify.playlists.rename(key, cleanName)
        spotify.playlists.setDescription(key, description.trim())
    }

    suspend fun setPublic(spotify: SpotifyApi, key: Uri, isPublic: Boolean) {
        spotify.playlists.setPublic(key, isPublic)
    }

    suspend fun setPublished(spotify: SpotifyApi, key: Uri, published: Boolean) {
        spotify.playlists.setPublished(key, published)
    }

    suspend fun createInviteLink(spotify: SpotifyApi, key: Uri): String =
        spotify.playlists.collaboratorInvite(key)

    private inline fun <T> safeOrNull(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
