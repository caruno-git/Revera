/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.api.best
import app.myspoti.catalog.ProviderChain
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmParse
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object DesktopLibraryMappers {
    fun Track.toAudioTrack(source: DesktopTrackSource): DesktopAudioTrack = DesktopAudioTrack(
        id = uri.substringAfterLast(':'),
        uri = uri,
        title = name,
        artist = artists.joinToString(", ") { it.name },
        artists = artists.map { it.name },
        album = album?.name.orEmpty(),
        durationMs = durationMs,
        coverUrl = album?.images?.best(300)?.url,
        source = source,
    )

    fun Album.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = MediaKind.ALBUM,
        title = name,
        subtitle = artists.joinToString(", ") { it.name },
        imageUrl = images.best(300)?.url,
        source = source,
    )

    fun Artist.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = MediaKind.ARTIST,
        title = name,
        subtitle = "Artist",
        imageUrl = images.best(300)?.url,
        source = source,
    )

    fun Playlist.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = MediaKind.PLAYLIST,
        title = name,
        subtitle = owner,
        imageUrl = images.best(300)?.url,
        source = source,
    )

    fun Playlist.toSummary(pinned: Boolean): DesktopPlaylistSummary = DesktopPlaylistSummary(
        uri = uri,
        name = name,
        description = description,
        owner = owner,
        imageUrl = images.best(300)?.url,
        trackCount = trackCount,
        editable = editable,
        pinned = pinned,
    )

    fun MediaCard.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = kind,
        title = title,
        subtitle = subtitle,
        imageUrl = images.best(300)?.url,
        source = source,
    )

    fun YtmParse.Item.toYtmMediaItem(): DesktopMediaItem = when (this) {
        is YtmParse.Item.Song -> DesktopMediaItem(
            uri = track.uri,
            kind = MediaKind.TRACK,
            title = track.name,
            subtitle = track.artists.joinToString(", ") { it.name },
            imageUrl = track.album?.images?.best(300)?.url,
            durationMs = track.durationMs,
            source = DesktopTrackSource.YTMUSIC,
        )
        is YtmParse.Item.AlbumItem -> album.toMediaItem(DesktopTrackSource.YTMUSIC)
        is YtmParse.Item.ArtistItem -> artist.toMediaItem(DesktopTrackSource.YTMUSIC)
        is YtmParse.Item.PlaylistItem -> playlist.toMediaItem(DesktopTrackSource.YTMUSIC)
    }

    suspend fun loadSpotifyContext(spotify: SpotifyApi, uri: Uri): DesktopContextPage = when (MediaKind.of(uri)) {
        MediaKind.ALBUM -> {
            val album = spotify.catalog.album(uri)
            val tracks = spotify.catalog.albumTracks(uri, 0, 100).items
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.ALBUM,
                title = album.name,
                subtitle = album.artists.joinToString(", ") { it.name },
                description = album.releaseDate,
                imageUrl = album.images.best(480)?.url,
                tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
            )
        }
        MediaKind.PLAYLIST -> {
            val pl = spotify.playlists.playlist(uri)
            val tracks = spotify.playlists.tracks(uri, 0, 100).items
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.PLAYLIST,
                title = pl.name,
                subtitle = pl.owner,
                description = pl.description,
                imageUrl = pl.images.best(480)?.url,
                tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
            )
        }
        MediaKind.ARTIST -> {
            val page = spotify.catalog.artistPage(uri)
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.ARTIST,
                title = page.artist.name,
                subtitle = page.artist.monthlyListeners?.let { "$it monthly listeners" },
                description = page.biography,
                imageUrl = (page.headerImages.ifEmpty { page.artist.images }).best(640)?.url,
                tracks = page.topTracks.map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
                relatedItems = page.popularReleases.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) } +
                    page.related.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
            )
        }
        MediaKind.SHOW -> {
            val show = spotify.podcasts.show(uri)
            val episodes = spotify.podcasts.episodes(uri, 0, 50).items
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.SHOW,
                title = show.name,
                subtitle = show.publisher,
                description = show.description,
                imageUrl = show.images.best(480)?.url,
                tracks = episodes.map { ep ->
                    DesktopAudioTrack(
                        id = ep.uri.substringAfterLast(':'),
                        uri = ep.uri,
                        title = ep.name,
                        artist = show.publisher,
                        album = show.name,
                        durationMs = ep.durationMs,
                        coverUrl = ep.images.best(300)?.url ?: show.images.best(300)?.url,
                        source = DesktopTrackSource.SPOTIFY_WEB,
                        isSpeech = true,
                    )
                },
            )
        }
        else -> DesktopContextPage(uri, MediaKind.of(uri), uri, error = "Unsupported Spotify item")
    }

    suspend fun loadYtmContext(ytm: YtmAccount, uri: Uri): DesktopContextPage = when {
        uri.startsWith("ytmusic:album:") -> {
            val album = ytm.metadata.album(uri)
            val tracks = ytm.metadata.albumTracks(uri, 0, 100).items
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.ALBUM,
                title = album.name,
                subtitle = album.artists.joinToString(", ") { it.name },
                imageUrl = album.images.best(480)?.url,
                tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) },
            )
        }
        uri.startsWith("ytmusic:artist:") -> {
            val page = ytm.metadata.artistPage(uri)
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.ARTIST,
                title = page.artist.name,
                description = page.biography,
                imageUrl = page.artist.images.best(480)?.url,
                tracks = page.topTracks.map { it.track.toAudioTrack(DesktopTrackSource.YTMUSIC) },
                relatedItems = page.popularReleases.map { it.toMediaItem(DesktopTrackSource.YTMUSIC) },
            )
        }
        uri.startsWith("ytmusic:playlist:") -> {
            val tracks = ytm.library.playlistTracks(uri, 0, 100).items
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.PLAYLIST,
                title = "Playlist",
                tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) },
            )
        }
        else -> DesktopContextPage(uri, MediaKind.UNKNOWN, uri, error = "Unsupported YouTube Music item")
    }

    suspend fun loadCatalogContext(catalogChain: ProviderChain, uri: Uri): DesktopContextPage =
        withContext(Dispatchers.IO) {
            when {
                ":album:" in uri -> {
                    val album = catalogChain.album(uri)
                    val tracks = catalogChain.albumTracks(uri, 0, 100).items
                    DesktopContextPage(
                        uri = uri,
                        kind = MediaKind.ALBUM,
                        title = album.name,
                        subtitle = album.artists.joinToString(", ") { it.name },
                        description = album.releaseDate,
                        imageUrl = album.images.best(480)?.url,
                        tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.EXTENSION) },
                    )
                }
                ":artist:" in uri -> {
                    val page = catalogChain.artistPage(uri)
                    DesktopContextPage(
                        uri = uri,
                        kind = MediaKind.ARTIST,
                        title = page.artist.name,
                        imageUrl = page.artist.images.best(480)?.url,
                        tracks = page.topTracks.map { it.track.toAudioTrack(DesktopTrackSource.EXTENSION) },
                        relatedItems = page.popularReleases.map { it.toMediaItem(DesktopTrackSource.EXTENSION) },
                    )
                }
                else -> DesktopContextPage(uri, MediaKind.UNKNOWN, uri, error = "Unsupported catalog URI")
            }
        }
}
