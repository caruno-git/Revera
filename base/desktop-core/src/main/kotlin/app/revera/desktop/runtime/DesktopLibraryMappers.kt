/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.Episode
import app.myspoti.api.HomeChip
import app.myspoti.api.Image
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
import app.revera.desktop.contracts.DesktopCategoryItem
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopHomeChip
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalTrack
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import java.util.Locale

internal object DesktopLibraryMappers {
    const val LIKED_SONGS_URI = "spotify:collection:tracks"
    private const val SPOTIFY_DJ_PLAYLIST_ID = "37i9dQZF1EYkqdzj48dyYq"
    private val DJ_WORD_REGEX = Regex("""(?i)\bdj\b""")

    fun clearArtistAvatarCache() = DesktopLibraryRemoteLoaders.clearArtistAvatarCache()

    suspend fun resolveSpotifyArtistAvatar(spotify: SpotifyApi, artistUri: Uri): String? =
        DesktopLibraryRemoteLoaders.resolveSpotifyArtistAvatar(spotify, artistUri)

    fun Track.toAudioTrack(
        source: DesktopTrackSource,
        fallbackCoverUrl: String? = null,
    ): DesktopAudioTrack = DesktopAudioTrack(
        id = uri.substringAfterLast(':'),
        uri = uri,
        title = name,
        artist = artists.joinToString(", ") { it.name },
        artists = artists.map { it.name },
        primaryArtistUri = artists.firstOrNull()?.uri?.takeIf { it.isNotBlank() },
        album = album?.name.orEmpty(),
        albumUri = album?.uri?.takeIf { it.isNotBlank() },
        durationMs = durationMs,
        coverUrl = album?.images?.best(640)?.url ?: fallbackCoverUrl,
        source = source,
        addedAt = addedAt,
    )

    fun Episode.toAudioTrack(
        source: DesktopTrackSource,
        fallbackShowName: String = "",
        fallbackPublisher: String = "",
        fallbackCoverUrl: String? = null,
    ): DesktopAudioTrack = DesktopAudioTrack(
        id = uri.substringAfterLast(':'),
        uri = uri,
        title = name,
        artist = fallbackPublisher.ifBlank { show?.name.orEmpty().ifBlank { "Podcast" } },
        album = fallbackShowName.ifBlank { show?.name.orEmpty() },
        durationMs = durationMs,
        coverUrl = images.best(640)?.url ?: show?.images?.best(640)?.url ?: fallbackCoverUrl,
        source = source,
        isSpeech = true,
    )

    fun Album.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = MediaKind.ALBUM,
        title = name,
        subtitle = artists.joinToString(", ") { it.name }.ifBlank { null },
        imageUrl = images.best(640)?.url,
        source = source,
        releaseDate = sanitizeReleaseDate(releaseDate),
        releaseType = type.trim().uppercase(Locale.ROOT).takeIf { it.isNotEmpty() },
        trackCount = trackCount.coerceAtLeast(0),
        label = label?.trim()?.takeIf { it.isNotEmpty() },
    )

    fun Artist.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = MediaKind.ARTIST,
        title = name,
        subtitle = "Artist",
        imageUrl = images.best(640)?.url,
        source = source,
    )

    fun Playlist.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = MediaKind.PLAYLIST,
        title = name,
        subtitle = owner,
        imageUrl = images.best(640)?.url,
        source = source,
    )

    fun Playlist.toSummary(pinned: Boolean): DesktopPlaylistSummary = DesktopPlaylistSummary(
        uri = uri,
        name = name,
        description = description,
        owner = owner,
        imageUrl = images.best(640)?.url,
        trackCount = trackCount,
        editable = editable,
        pinned = pinned,
    )

    fun MediaCard.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri,
        kind = kind,
        title = title,
        subtitle = subtitle,
        imageUrl = images.best(640)?.url,
        source = source,
    )

    fun HomeChip.toDesktopHomeChip(): DesktopHomeChip =
        DesktopHomeChip(id = id, label = label, subChips = subChips.map { it.toDesktopHomeChip() })

    fun Category.toDesktopCategoryItem(): DesktopCategoryItem =
        DesktopCategoryItem(uri = uri, title = title, imageUrl = images.best(640)?.url, colorHex = color)

    fun YtmParse.Item.toYtmMediaItem(artworkFallback: Map<String, List<Image>> = emptyMap()): DesktopMediaItem =
        when (this) {
            is YtmParse.Item.Song -> DesktopMediaItem(
                uri = track.uri,
                kind = MediaKind.TRACK,
                title = track.name,
                subtitle = track.artists.joinToString(", ") { it.name },
                imageUrl = track.album?.images?.best(300)?.url ?: artworkFallback[track.uri]?.best(300)?.url,
                durationMs = track.durationMs,
                source = DesktopTrackSource.YTMUSIC,
            )
            is YtmParse.Item.AlbumItem -> album.toMediaItem(DesktopTrackSource.YTMUSIC).let { item ->
                if (item.imageUrl != null) item else item.copy(imageUrl = artworkFallback[album.uri]?.best(300)?.url)
            }
            is YtmParse.Item.ArtistItem -> artist.toMediaItem(DesktopTrackSource.YTMUSIC).let { item ->
                if (item.imageUrl != null) item else item.copy(imageUrl = artworkFallback[artist.uri]?.best(300)?.url)
            }
            is YtmParse.Item.PlaylistItem -> playlist.toMediaItem(DesktopTrackSource.YTMUSIC).let { item ->
                if (item.imageUrl != null) item else item.copy(imageUrl = artworkFallback[playlist.uri]?.best(300)?.url)
            }
        }

    fun isVisibleHomeItem(item: DesktopMediaItem, settings: DesktopSettings): Boolean {
        if (settings.hidePodcasts && (item.kind == MediaKind.SHOW || item.kind == MediaKind.EPISODE ||
                item.uri.startsWith("spotify:show:") || item.uri.startsWith("spotify:episode:"))
        ) return false
        if (settings.hideAudiobooks && (item.kind == MediaKind.AUDIOBOOK || item.kind == MediaKind.CHAPTER ||
                item.uri.startsWith("spotify:audiobook:") || item.uri.startsWith("spotify:chapter:"))
        ) return false
        return !(settings.hideDj && isSpotifyDjItem(item))
    }

    private fun isSpotifyDjItem(item: DesktopMediaItem): Boolean {
        if (item.uri.contains(SPOTIFY_DJ_PLAYLIST_ID, ignoreCase = true)) return true
        val playlistLike = item.kind == MediaKind.PLAYLIST || item.kind == MediaKind.COLLECTION || item.kind == MediaKind.UNKNOWN
        if (!playlistLike) return false
        val title = item.title.trim()
        return title.equals("DJ", ignoreCase = true) || DJ_WORD_REGEX.containsMatchIn(title) || item.uri.contains(":dj", ignoreCase = true)
    }

    fun buildOfflineHomeShelves(
        localLibrary: DesktopLocalLibrarySnapshot,
        downloads: List<DesktopDownloadItem>,
    ): List<DesktopHomeShelf> = buildList {
        val albums = localLibrary.albums.take(12)
        if (albums.isNotEmpty()) {
            add(
                DesktopHomeShelf(
                    id = "local-albums",
                    title = "Local Albums",
                    items = albums.map { al ->
                        DesktopMediaItem(
                            uri = "local:album:${al.id}",
                            kind = MediaKind.ALBUM,
                            title = al.name,
                            subtitle = al.artist,
                            imageUrl = al.coverTrackPath,
                            source = DesktopTrackSource.LOCAL_FILE,
                        )
                    },
                ),
            )
        }
        val completed = downloads.filter { it.state == DesktopDownloadState.COMPLETED && !it.outputPath.isNullOrBlank() }.take(12)
        if (completed.isNotEmpty()) {
            add(
                DesktopHomeShelf(
                    id = "offline-downloads",
                    title = "Downloaded Tracks",
                    items = completed.map { item ->
                        DesktopMediaItem(
                            uri = item.uri,
                            kind = MediaKind.TRACK,
                            title = item.title,
                            subtitle = item.artist,
                            imageUrl = item.coverUrl,
                            durationMs = item.durationMs,
                            source = DesktopTrackSource.DOWNLOAD,
                        )
                    },
                ),
            )
        }
    }

    fun mapOfflineLibrary(localLibrary: DesktopLocalLibrarySnapshot): Pair<List<DesktopMediaItem>, List<DesktopMediaItem>> {
        val albums = localLibrary.albums.map { album ->
            DesktopMediaItem(
                uri = "local:album:${album.id}",
                kind = MediaKind.ALBUM,
                title = album.name,
                subtitle = album.artist,
                imageUrl = album.coverTrackPath,
                source = DesktopTrackSource.LOCAL_FILE,
            )
        }
        val artists = localLibrary.artists.map { artist ->
            DesktopMediaItem(
                uri = "local:artist:${artist.name}",
                kind = MediaKind.ARTIST,
                title = artist.name,
                subtitle = "${artist.trackCount} tracks",
                source = DesktopTrackSource.LOCAL_FILE,
            )
        }
        return albums to artists
    }

    fun filterLocalTracks(localLibrary: DesktopLocalLibrarySnapshot, query: String): List<DesktopLocalTrack> {
        val q = query.lowercase(Locale.ROOT)
        return localLibrary.tracks.filter { track ->
            track.title.lowercase(Locale.ROOT).contains(q) ||
                track.artist.lowercase(Locale.ROOT).contains(q) ||
                track.album.lowercase(Locale.ROOT).contains(q)
        }
    }

    fun mapCategoryPage(page: BrowsePage, fallbackTitle: String, settings: DesktopSettings): DesktopContextPage {
        val items = page.shelves.flatMap { it.items }
            .map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) }
            .filter { isVisibleHomeItem(it, settings) }
            .distinctBy { it.uri }
        val subtitle = page.shelves.mapNotNull { it.title?.trim()?.takeIf(String::isNotEmpty) }
            .take(3).joinToString(" · ").ifBlank { "${items.size} items" }
        return DesktopContextPage(
            uri = page.uri,
            kind = MediaKind.PLAYLIST,
            title = page.title.ifBlank { fallbackTitle },
            subtitle = subtitle,
            imageUrl = items.firstOrNull()?.imageUrl,
            relatedItems = items,
        )
    }

    fun loadLocalContext(localLibrary: DesktopLocalLibrarySnapshot, uri: Uri): DesktopContextPage? {
        if (uri.startsWith("local:album:")) {
            val albumId = uri.removePrefix("local:album:")
            val album = localLibrary.albums.firstOrNull { it.id == albumId }
                ?: return DesktopContextPage(uri, MediaKind.ALBUM, "Album", error = "Local album not found")
            return DesktopContextPage(
                uri = uri,
                kind = MediaKind.ALBUM,
                title = album.name,
                subtitle = album.artist,
                imageUrl = album.coverTrackPath,
                primaryArtistUri = album.artist.takeIf { it.isNotBlank() }?.let { "local:artist:$it" },
                primaryArtistName = album.artist.takeIf { it.isNotBlank() },
                releaseDate = album.year?.toString(),
                tracks = album.tracks.map { it.toAudioTrack() },
            )
        }
        if (uri.startsWith("local:artist:")) {
            val artistName = uri.removePrefix("local:artist:")
            val artist = localLibrary.artists.firstOrNull { it.name == artistName }
                ?: return DesktopContextPage(uri, MediaKind.ARTIST, artistName, error = "Local artist not found")
            val albums = artist.albums
                .sortedWith(compareByDescending<app.revera.desktop.contracts.DesktopLocalAlbum> { it.year ?: 0 }.thenBy { it.name.lowercase(Locale.ROOT) })
                .map { al ->
                    DesktopMediaItem(
                        uri = "local:album:${al.id}",
                        kind = MediaKind.ALBUM,
                        title = al.name,
                        subtitle = al.artist.ifBlank { artist.name },
                        imageUrl = al.coverTrackPath,
                        source = DesktopTrackSource.LOCAL_FILE,
                        releaseDate = al.year?.toString(),
                        releaseType = "ALBUM",
                        trackCount = al.tracks.size,
                    )
                }
            return DesktopContextPage(
                uri = uri,
                kind = MediaKind.ARTIST,
                title = artist.name,
                subtitle = "${artist.albums.size} albums, ${artist.trackCount} tracks",
                tracks = artist.albums.flatMap { it.tracks }.map { it.toAudioTrack() },
                relatedItems = albums,
                releases = albums,
                popularReleases = albums,
            )
        }
        return null
    }

    fun sanitizeReleaseDate(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val tIndex = trimmed.indexOf('T')
        return if (tIndex >= 4) trimmed.substring(0, tIndex) else trimmed
    }

    suspend fun searchRemote(
        spotify: SpotifyApi?,
        ytm: YtmAccount?,
        catalogChain: ProviderChain,
        query: String,
        hidePodcasts: Boolean,
        localMatches: List<DesktopLocalTrack>,
    ): DesktopSearchSnapshot = DesktopLibraryRemoteLoaders.searchRemote(
        spotify, ytm, catalogChain, query, hidePodcasts, localMatches,
    )

    suspend fun isSpotifySaved(spotify: SpotifyApi, uri: Uri): Boolean =
        DesktopLibraryRemoteLoaders.isSpotifySaved(spotify, uri)

    suspend fun loadSpotifyContext(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: (suspend (Uri) -> Boolean)? = null,
    ): DesktopContextPage = DesktopLibraryRemoteLoaders.loadSpotifyContext(spotify, uri, savedChecker)

    suspend fun loadYtmContext(ytm: YtmAccount, uri: Uri): DesktopContextPage =
        DesktopLibraryRemoteLoaders.loadYtmContext(ytm, uri)

    suspend fun loadCatalogContext(catalogChain: ProviderChain, uri: Uri): DesktopContextPage =
        DesktopLibraryRemoteLoaders.loadCatalogContext(catalogChain, uri)
}

internal fun formatCompactListenerCount(count: Long): String {
    val safe = count.coerceAtLeast(0L)
    return when {
        safe >= 1_000_000_000L -> formatScaledCount(safe / 1_000_000_000.0, "%.2f", "B")
        safe >= 1_000_000L -> {
            val formatted = formatScaledCount(safe / 1_000_000.0, "%.2f", "M")
            if (formatted == "1000M") "1B" else formatted
        }
        safe >= 1_000L -> {
            val formatted = formatScaledCount(safe / 1_000.0, "%.1f", "K")
            if (formatted == "1000K") "1M" else formatted
        }
        else -> safe.toString()
    }
}

private fun formatScaledCount(value: Double, pattern: String, suffix: String): String =
    String.format(Locale.ROOT, pattern, value).trimEnd('0').trimEnd('.') + suffix
