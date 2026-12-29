/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.MediaKind
import app.myspoti.api.PlaylistAccess
import app.myspoti.api.TimeRange
import app.myspoti.api.Uri
import app.myspoti.api.best
import app.myspoti.api.canonicalUri
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import app.revera.desktop.runtime.DesktopLibraryMappers.toMediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.Locale

/** Builds a user-shareable web URL for a Spotify or YouTube Music URI, or null for local/private collections. */
fun buildDesktopShareUrl(uri: Uri): String? {
    val trimmed = uri.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) return trimmed
    if (trimmed.startsWith("spotify:")) {
        val parts = trimmed.split(':')
        if (parts.size < 3) return null
        val kind = parts[1].lowercase(Locale.ROOT)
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
        val kind = parts[1].lowercase(Locale.ROOT)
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

    suspend fun setCover(spotify: SpotifyApi, key: Uri, jpegBytes: ByteArray?) {
        spotify.playlists.setCover(key, jpegBytes)
        // Give Spotify's playlist metadata endpoint a brief moment to publish the new cover image URL.
        delay(450L)
    }

    suspend fun setPublic(spotify: SpotifyApi, key: Uri, isPublic: Boolean) =
        spotify.playlists.setPublic(key, isPublic)

    suspend fun setPublished(spotify: SpotifyApi, key: Uri, published: Boolean) =
        spotify.playlists.setPublished(key, published)

    suspend fun createInviteLink(spotify: SpotifyApi, key: Uri): String =
        spotify.playlists.collaboratorInvite(key)

    suspend fun loadSpotifyUserProfile(spotify: SpotifyApi, uri: Uri): DesktopContextPage = coroutineScope {
        val meD = async { safeOrNull { spotify.users.me() } }
        val profileD = async { safeOrNull { spotify.users.profile(uri) } }
        val me = meD.await()
        val uriId = uri.substringAfterLast(':')
        val isSelf = me != null && (
            canonicalUri(me.uri) == canonicalUri(uri) ||
                (me.username.isNotBlank() && me.username.equals(uriId, ignoreCase = true))
            )
        val followingD = async {
            if (isSelf) false else safeOrNull { spotify.users.isFollowing(listOf(uri)).firstOrNull() == true } == true
        }
        val topD = if (isSelf) async { safeOrNull { spotify.users.top(TimeRange.SHORT_TERM, limit = 10) } } else null
        val mineD = if (isSelf) async { safeOrNull { spotify.playlists.mine(forceRefresh = false) } } else null
        val profile = profileD.await()
        if (profile == null && !isSelf) {
            return@coroutineScope DesktopContextPage(uri = uri, kind = MediaKind.USER, title = uriId, error = "Profile unavailable")
        }
        val top = topD?.await()
        val playlists = profile?.publicPlaylists.orEmpty()
            .ifEmpty { mineD?.await().orEmpty() }
            .map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) }
        val avatarUrl = profile?.images?.best(480)?.url ?: me?.images?.best(480)?.url
        val headerUrl = profile?.images?.best(640)?.url ?: me?.images?.best(640)?.url
        val displayName = profile?.name?.takeIf { it.isNotBlank() }
            ?: me?.name?.takeIf { it.isNotBlank() }
            ?: me?.username?.takeIf { it.isNotBlank() }
            ?: uriId
        val subtitleParts = buildList {
            if (isSelf && me.username.isNotBlank()) add("@${me.username}")
            profile?.following?.takeIf { it > 0 }?.let { add("${formatCompactListenerCount(it.toLong())} following") }
        }
        DesktopContextPage(
            uri = profile?.uri?.takeIf { it.isNotBlank() } ?: me?.uri?.takeIf { it.isNotBlank() } ?: uri,
            kind = MediaKind.USER,
            title = displayName,
            subtitle = subtitleParts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
            imageUrl = avatarUrl,
            headerImageUrl = headerUrl,
            tracks = top?.tracks.orEmpty().map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
            relatedArtists = top?.artists.orEmpty().map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
            relatedItems = playlists,
            followersCount = profile?.followers?.takeIf { it >= 0 }?.toLong(),
            saved = followingD.await(),
            editable = isSelf,
        )
    }

    private inline fun <T> safeOrNull(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
