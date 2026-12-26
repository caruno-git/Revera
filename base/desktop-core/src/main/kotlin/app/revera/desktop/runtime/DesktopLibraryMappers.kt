/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistPage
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
import app.myspoti.api.canonicalUri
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.Locale

internal object DesktopLibraryMappers {
    const val LIKED_SONGS_URI = "spotify:collection:tracks"
    private const val SPOTIFY_DJ_PLAYLIST_ID = "37i9dQZF1EYkqdzj48dyYq"
    private const val ARTIST_AVATAR_CACHE_MAX = 256
    private const val ARTIST_AVATAR_TTL_MS = 10L * 60_000L
    private val DJ_WORD_REGEX = Regex("""(?i)\bdj\b""")
    private val artistAvatarCache = TimedLruFlightCache<String>(
        maxEntries = ARTIST_AVATAR_CACHE_MAX,
        ttlMs = ARTIST_AVATAR_TTL_MS,
    )

    internal fun clearArtistAvatarCache() = artistAvatarCache.clear()

    internal suspend fun resolveSpotifyArtistAvatar(spotify: SpotifyApi, artistUri: Uri): String? {
        val key = canonicalUri(artistUri)
        val cachedOrLoaded = artistAvatarCache.getOrLoadWithPolicy(key) {
            try {
                val url = spotify.catalog.artist(key).images.best(640)?.url.orEmpty()
                url to true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "" to false
            }
        }
        return cachedOrLoaded.ifEmpty { null }
    }

    fun Track.toAudioTrack(source: DesktopTrackSource): DesktopAudioTrack = DesktopAudioTrack(
        id = uri.substringAfterLast(':'), uri = uri, title = name,
        artist = artists.joinToString(", ") { it.name }, artists = artists.map { it.name },
        primaryArtistUri = artists.firstOrNull()?.uri?.takeIf { it.isNotBlank() },
        album = album?.name.orEmpty(), albumUri = album?.uri?.takeIf { it.isNotBlank() },
        durationMs = durationMs, coverUrl = album?.images?.best(640)?.url, source = source, addedAt = addedAt,
    )

    fun Episode.toAudioTrack(
        source: DesktopTrackSource,
        fallbackShowName: String = "",
        fallbackPublisher: String = "",
        fallbackCoverUrl: String? = null,
    ): DesktopAudioTrack = DesktopAudioTrack(
        id = uri.substringAfterLast(':'), uri = uri, title = name,
        artist = fallbackPublisher.ifBlank { show?.name.orEmpty().ifBlank { "Podcast" } },
        album = fallbackShowName.ifBlank { show?.name.orEmpty() }, durationMs = durationMs,
        coverUrl = images.best(640)?.url ?: show?.images?.best(640)?.url ?: fallbackCoverUrl,
        source = source, isSpeech = true,
    )

    fun Album.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri, kind = MediaKind.ALBUM, title = name,
        subtitle = artists.joinToString(", ") { it.name }, imageUrl = images.best(640)?.url, source = source,
    )

    fun Artist.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri, kind = MediaKind.ARTIST, title = name,
        subtitle = "Artist", imageUrl = images.best(640)?.url, source = source,
    )

    fun Playlist.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri, kind = MediaKind.PLAYLIST, title = name,
        subtitle = owner, imageUrl = images.best(640)?.url, source = source,
    )

    fun Playlist.toSummary(pinned: Boolean): DesktopPlaylistSummary = DesktopPlaylistSummary(
        uri = uri, name = name, description = description, owner = owner,
        imageUrl = images.best(640)?.url, trackCount = trackCount, editable = editable, pinned = pinned,
    )

    fun MediaCard.toMediaItem(source: DesktopTrackSource): DesktopMediaItem = DesktopMediaItem(
        uri = uri, kind = kind, title = title, subtitle = subtitle, imageUrl = images.best(640)?.url, source = source,
    )

    fun HomeChip.toDesktopHomeChip(): DesktopHomeChip =
        DesktopHomeChip(id = id, label = label, subChips = subChips.map { it.toDesktopHomeChip() })

    fun Category.toDesktopCategoryItem(): DesktopCategoryItem =
        DesktopCategoryItem(uri = uri, title = title, imageUrl = images.best(640)?.url, colorHex = color)

    fun YtmParse.Item.toYtmMediaItem(artworkFallback: Map<String, List<Image>> = emptyMap()): DesktopMediaItem =
        when (this) {
            is YtmParse.Item.Song -> DesktopMediaItem(
                uri = track.uri, kind = MediaKind.TRACK, title = track.name,
                subtitle = track.artists.joinToString(", ") { it.name },
                imageUrl = track.album?.images?.best(300)?.url ?: artworkFallback[track.uri]?.best(300)?.url,
                durationMs = track.durationMs, source = DesktopTrackSource.YTMUSIC,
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
                    id = "local-albums", title = "Local Albums",
                    items = albums.map { al ->
                        DesktopMediaItem(
                            uri = "local:album:${al.id}", kind = MediaKind.ALBUM, title = al.name,
                            subtitle = al.artist, imageUrl = al.coverTrackPath, source = DesktopTrackSource.LOCAL_FILE,
                        )
                    },
                ),
            )
        }
        val completed = downloads.filter { it.state == DesktopDownloadState.COMPLETED && !it.outputPath.isNullOrBlank() }.take(12)
        if (completed.isNotEmpty()) {
            add(
                DesktopHomeShelf(
                    id = "offline-downloads", title = "Downloaded Tracks",
                    items = completed.map { item ->
                        DesktopMediaItem(
                            uri = item.uri, kind = MediaKind.TRACK, title = item.title, subtitle = item.artist,
                            imageUrl = item.coverUrl, durationMs = item.durationMs, source = DesktopTrackSource.DOWNLOAD,
                        )
                    },
                ),
            )
        }
    }

    fun mapOfflineLibrary(localLibrary: DesktopLocalLibrarySnapshot): Pair<List<DesktopMediaItem>, List<DesktopMediaItem>> {
        val albums = localLibrary.albums.map { album ->
            DesktopMediaItem(
                uri = "local:album:${album.id}", kind = MediaKind.ALBUM, title = album.name,
                subtitle = album.artist, imageUrl = album.coverTrackPath, source = DesktopTrackSource.LOCAL_FILE,
            )
        }
        val artists = localLibrary.artists.map { artist ->
            DesktopMediaItem(
                uri = "local:artist:${artist.name}", kind = MediaKind.ARTIST, title = artist.name,
                subtitle = "${artist.trackCount} tracks", source = DesktopTrackSource.LOCAL_FILE,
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
            uri = page.uri, kind = MediaKind.PLAYLIST, title = page.title.ifBlank { fallbackTitle },
            subtitle = subtitle, imageUrl = items.firstOrNull()?.imageUrl, relatedItems = items,
        )
    }

    suspend fun searchRemote(
        spotify: SpotifyApi?,
        ytm: YtmAccount?,
        catalogChain: ProviderChain,
        query: String,
        hidePodcasts: Boolean,
        localMatches: List<DesktopLocalTrack>,
    ): DesktopSearchSnapshot = when {
        spotify != null -> coroutineScope {
            val allD = async { spotify.search.all(query, limit = 20) }
            val showsD = if (hidePodcasts) null else async { safeCall(emptyList()) { spotify.search.shows(query, limit = 12).items } }
            val episodesD = if (hidePodcasts) null else async { safeCall(emptyList()) { spotify.search.episodes(query, limit = 12).items } }
            val results = allD.await()
            DesktopSearchSnapshot(
                query = query, loading = false,
                tracks = results.tracks.items.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
                albums = results.albums.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
                artists = results.artists.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
                playlists = results.playlists.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
                shows = showsD?.await().orEmpty().map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
                episodes = episodesD?.await().orEmpty().map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
                localTracks = localMatches,
            )
        }
        ytm != null -> {
            val results = ytm.metadata.all(query, limit = 20)
            DesktopSearchSnapshot(
                query = query, loading = false,
                tracks = results.tracks.items.map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) },
                albums = results.albums.items.map { it.toMediaItem(DesktopTrackSource.YTMUSIC) },
                artists = results.artists.items.map { it.toMediaItem(DesktopTrackSource.YTMUSIC) },
                playlists = results.playlists.items.map { it.toMediaItem(DesktopTrackSource.YTMUSIC) },
                localTracks = localMatches,
            )
        }
        else -> {
            val results = withContext(Dispatchers.IO) { catalogChain.all(query, limit = 20) }
            DesktopSearchSnapshot(
                query = query, loading = false,
                tracks = results.tracks.items.map { it.toAudioTrack(DesktopTrackSource.EXTENSION) },
                albums = results.albums.items.map { it.toMediaItem(DesktopTrackSource.EXTENSION) },
                artists = results.artists.items.map { it.toMediaItem(DesktopTrackSource.EXTENSION) },
                localTracks = localMatches,
            )
        }
    }

    fun loadLocalContext(localLibrary: DesktopLocalLibrarySnapshot, uri: Uri): DesktopContextPage? {
        if (uri.startsWith("local:album:")) {
            val albumId = uri.removePrefix("local:album:")
            val album = localLibrary.albums.firstOrNull { it.id == albumId }
                ?: return DesktopContextPage(uri, MediaKind.ALBUM, "Album", error = "Local album not found")
            return DesktopContextPage(
                uri = uri, kind = MediaKind.ALBUM, title = album.name, subtitle = album.artist,
                imageUrl = album.coverTrackPath,
                primaryArtistUri = album.artist.takeIf { it.isNotBlank() }?.let { "local:artist:$it" },
                primaryArtistName = album.artist.takeIf { it.isNotBlank() },
                releaseDate = album.year?.toString(), tracks = album.tracks.map { it.toAudioTrack() },
            )
        }
        if (uri.startsWith("local:artist:")) {
            val artistName = uri.removePrefix("local:artist:")
            val artist = localLibrary.artists.firstOrNull { it.name == artistName }
                ?: return DesktopContextPage(uri, MediaKind.ARTIST, artistName, error = "Local artist not found")
            val albums = artist.albums.map { al ->
                DesktopMediaItem(
                    uri = "local:album:${al.id}", kind = MediaKind.ALBUM, title = al.name,
                    subtitle = al.year?.toString() ?: al.artist, imageUrl = al.coverTrackPath,
                    source = DesktopTrackSource.LOCAL_FILE,
                )
            }
            return DesktopContextPage(
                uri = uri, kind = MediaKind.ARTIST, title = artist.name,
                subtitle = "${artist.albums.size} albums, ${artist.trackCount} tracks",
                tracks = artist.albums.flatMap { it.tracks }.map { it.toAudioTrack() },
                relatedItems = albums, releases = albums,
            )
        }
        return null
    }

    suspend fun isSpotifySaved(spotify: SpotifyApi, uri: Uri): Boolean =
        safeCall(false) { spotify.library.contains(listOf(uri)).firstOrNull() == true }

    suspend fun loadSpotifyContext(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: suspend (Uri) -> Boolean = { isSpotifySaved(spotify, it) },
    ): DesktopContextPage {
        val resolvedUri = canonicalUri(uri)
        if (resolvedUri == LIKED_SONGS_URI ||
            (resolvedUri.startsWith("spotify:user:") && resolvedUri.endsWith(":collection"))
        ) {
            val liked = spotify.library.likedTracks(0, 100)
            val tracks = liked.items.map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB).copy(addedAt = it.addedAt) }
            return DesktopContextPage(
                uri = LIKED_SONGS_URI, kind = MediaKind.COLLECTION, title = "Liked Songs",
                subtitle = "${liked.total} liked tracks", description = "Tracks saved to your Spotify library",
                imageUrl = tracks.firstOrNull()?.coverUrl, tracks = tracks,
                trackUids = liked.items.map { it.track.uid }, saved = true,
            )
        }
        return when (MediaKind.of(resolvedUri)) {
            MediaKind.ALBUM -> coroutineScope {
                val albumD = async { spotify.catalog.album(resolvedUri) }
                val tracksD = async { spotify.catalog.albumTracks(resolvedUri, 0, 100).items }
                val savedD = async { savedChecker(resolvedUri) }
                val album = albumD.await()
                val primaryArtistUri = album.artists.firstOrNull()?.uri?.takeIf { it.startsWith("spotify:artist:") }
                val artistAvatarUrl = primaryArtistUri?.let { resolveSpotifyArtistAvatar(spotify, it) }
                albumContextPage(
                    uri = resolvedUri, album = album, tracks = tracksD.await(),
                    source = DesktopTrackSource.SPOTIFY_WEB, saved = savedD.await(),
                    primaryArtistAvatarUrl = artistAvatarUrl,
                )
            }
            MediaKind.PLAYLIST -> loadSpotifyPlaylist(spotify, resolvedUri, savedChecker)
            MediaKind.ARTIST -> coroutineScope {
                val pageD = async { spotify.catalog.artistPage(resolvedUri) }
                val discographyD = async { safeCall(emptyList()) { spotify.catalog.discography(resolvedUri, 0, 40).items } }
                val appearsOnD = async { safeCall(emptyList()) { spotify.catalog.appearsOn(resolvedUri) } }
                val savedD = async { savedChecker(resolvedUri) }
                val page = pageD.await()
                page.artist.images.best(640)?.url?.let { artistAvatarCache.put(resolvedUri, it) }
                artistContextPage(
                    uri = resolvedUri, page = page, source = DesktopTrackSource.SPOTIFY_WEB,
                    extraReleases = discographyD.await(), extraAppearsOn = appearsOnD.await(), saved = savedD.await(),
                )
            }
            MediaKind.SHOW -> loadSpotifyShow(spotify, resolvedUri, savedChecker)
            MediaKind.AUDIOBOOK -> loadSpotifyAudiobook(spotify, resolvedUri, savedChecker)
            MediaKind.TRACK -> coroutineScope {
                val trackD = async { spotify.catalog.track(resolvedUri) }
                val savedD = async { savedChecker(resolvedUri) }
                val track = trackD.await()
                val primaryArtist = track.artists.firstOrNull()
                val artistAvatarUrl = primaryArtist?.uri?.takeIf { it.startsWith("spotify:artist:") }?.let { artistUri ->
                    resolveSpotifyArtistAvatar(spotify, artistUri)
                }
                DesktopContextPage(
                    uri = resolvedUri, kind = MediaKind.TRACK, title = track.name,
                    subtitle = track.artists.joinToString(", ") { it.name }, description = track.album?.name,
                    imageUrl = track.album?.images?.best(640)?.url, headerImageUrl = track.album?.images?.best(640)?.url,
                    primaryArtistUri = primaryArtist?.uri?.takeIf { it.isNotBlank() },
                    primaryArtistName = primaryArtist?.name?.takeIf { it.isNotBlank() },
                    primaryArtistAvatarUrl = artistAvatarUrl,
                    tracks = listOf(track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB)),
                    trackUids = listOf(track.uid), saved = savedD.await(),
                )
            }
            MediaKind.EPISODE -> coroutineScope {
                val epD = async { spotify.podcasts.episode(resolvedUri) }
                val savedD = async { savedChecker(resolvedUri) }
                val ep = epD.await()
                DesktopContextPage(
                    uri = resolvedUri, kind = MediaKind.EPISODE, title = ep.name, subtitle = ep.show?.name,
                    description = ep.description,
                    imageUrl = ep.images.best(480)?.url ?: ep.show?.images?.best(480)?.url,
                    headerImageUrl = ep.images.best(640)?.url ?: ep.show?.images?.best(640)?.url,
                    tracks = listOf(ep.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB)),
                    trackUids = listOf(null), saved = savedD.await(),
                )
            }
            MediaKind.USER -> loadSpotifyUser(spotify, resolvedUri)
            else -> DesktopContextPage(resolvedUri, MediaKind.of(resolvedUri), resolvedUri, error = "Unsupported Spotify item")
        }
    }

    suspend fun loadYtmContext(ytm: YtmAccount, uri: Uri): DesktopContextPage = when {
        uri.startsWith("ytmusic:album:") -> albumContextPage(
            uri, ytm.metadata.album(uri), ytm.metadata.albumTracks(uri, 0, 100).items, DesktopTrackSource.YTMUSIC,
        )
        uri.startsWith("ytmusic:artist:") -> artistContextPage(
            uri, ytm.metadata.artistPage(uri), DesktopTrackSource.YTMUSIC,
        )
        uri.startsWith("ytmusic:playlist:") -> {
            val tracks = ytm.library.playlistTracks(uri, 0, 100).items
            DesktopContextPage(
                uri = uri, kind = MediaKind.PLAYLIST, title = "Playlist",
                imageUrl = tracks.firstOrNull()?.album?.images?.best(480)?.url,
                tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) }, trackUids = tracks.map { it.uid },
            )
        }
        else -> DesktopContextPage(uri, MediaKind.UNKNOWN, uri, error = "Unsupported YouTube Music item")
    }

    suspend fun loadCatalogContext(catalogChain: ProviderChain, uri: Uri): DesktopContextPage =
        withContext(Dispatchers.IO) {
            when {
                ":album:" in uri -> albumContextPage(
                    uri, catalogChain.album(uri), catalogChain.albumTracks(uri, 0, 100).items, DesktopTrackSource.EXTENSION,
                )
                ":artist:" in uri -> artistContextPage(
                    uri, catalogChain.artistPage(uri), DesktopTrackSource.EXTENSION,
                )
                else -> DesktopContextPage(uri, MediaKind.UNKNOWN, uri, error = "Unsupported catalog URI")
            }
        }

    private fun albumContextPage(
        uri: Uri,
        album: Album,
        tracks: List<Track>,
        source: DesktopTrackSource,
        saved: Boolean = false,
        primaryArtistAvatarUrl: String? = null,
    ): DesktopContextPage {
        val primaryArtist = album.artists.firstOrNull()
        val cleanDate = sanitizeReleaseDate(album.releaseDate)
        val cleanLabel = album.label?.trim()?.takeIf { it.isNotEmpty() }
        return DesktopContextPage(
            uri = uri, kind = MediaKind.ALBUM, title = album.name,
            subtitle = album.artists.joinToString(", ") { it.name },
            description = listOfNotNull(cleanDate, cleanLabel).joinToString(" · ").ifBlank { null },
            imageUrl = album.images.best(640)?.url, headerImageUrl = album.images.best(640)?.url,
            primaryArtistUri = primaryArtist?.uri?.takeIf { it.isNotBlank() },
            primaryArtistName = primaryArtist?.name?.takeIf { it.isNotBlank() },
            primaryArtistAvatarUrl = primaryArtistAvatarUrl,
            releaseDate = cleanDate, label = cleanLabel,
            tracks = tracks.map { it.toAudioTrack(source) }, trackUids = tracks.map { it.uid }, saved = saved,
        )
    }

    internal fun sanitizeReleaseDate(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val tIndex = trimmed.indexOf('T')
        return if (tIndex >= 4) trimmed.substring(0, tIndex) else trimmed
    }

    private fun artistContextPage(
        uri: Uri,
        page: ArtistPage,
        source: DesktopTrackSource,
        extraReleases: List<Album> = emptyList(),
        extraAppearsOn: List<Album> = emptyList(),
        saved: Boolean = false,
    ): DesktopContextPage {
        val releases = (page.popularReleases + extraReleases).distinctBy { it.uri }.map { it.toMediaItem(source) }
        val relatedArtists = page.related.distinctBy { it.uri }.map { it.toMediaItem(source) }
        val appearsOn = (page.appearsOn + extraAppearsOn).distinctBy { it.uri }.map { it.toMediaItem(source) }
        return DesktopContextPage(
            uri = uri, kind = MediaKind.ARTIST, title = page.artist.name,
            subtitle = page.artist.monthlyListeners?.takeIf { it > 0L }?.let { "${formatCompactListenerCount(it)} monthly listeners" },
            description = page.biography,
            imageUrl = page.artist.images.best(640)?.url ?: page.headerImages.best(640)?.url,
            headerImageUrl = page.headerImages.best(960)?.url ?: page.artist.images.best(640)?.url,
            tracks = page.topTracks.map { it.track.toAudioTrack(source) },
            trackUids = page.topTracks.map { it.track.uid },
            relatedItems = (releases + relatedArtists).distinctBy { it.uri },
            releases = releases, relatedArtists = relatedArtists, appearsOn = appearsOn,
            monthlyListeners = page.artist.monthlyListeners, followersCount = page.artist.followers, saved = saved,
        )
    }

    private suspend fun loadSpotifyPlaylist(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: suspend (Uri) -> Boolean,
    ): DesktopContextPage = coroutineScope {
        val plD = async { spotify.playlists.playlist(uri) }
        val tracksD = async { spotify.playlists.tracks(uri, 0, 100).items }
        val savedD = async { savedChecker(uri) }
        val pl = plD.await()
        val tracks = tracksD.await()
        val (access, published) = if (pl.editable) DesktopPlaylistMutations.fetchVisibility(spotify, uri) else (null to null)
        DesktopContextPage(
            uri = uri, kind = MediaKind.PLAYLIST, title = pl.name, subtitle = pl.owner,
            description = pl.description, imageUrl = pl.images.best(640)?.url, headerImageUrl = pl.images.best(640)?.url,
            primaryArtistUri = pl.ownerUri?.takeIf { it.isNotBlank() },
            primaryArtistName = pl.owner?.takeIf { it.isNotBlank() },
            primaryArtistAvatarUrl = pl.ownerImages.best(300)?.url,
            tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
            trackUids = tracks.map { it.uid }, followersCount = pl.followers,
            saved = savedD.await(), editable = pl.editable,
            playlistAccess = access, playlistPublished = published,
        )
    }

    private suspend fun loadSpotifyShow(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: suspend (Uri) -> Boolean,
    ): DesktopContextPage = coroutineScope {
        val showD = async { spotify.podcasts.show(uri) }
        val episodesD = async { spotify.podcasts.episodes(uri, 0, 50).items }
        val savedD = async { savedChecker(uri) }
        val show = showD.await()
        val episodes = episodesD.await()
        val cover = show.images.best(300)?.url
        DesktopContextPage(
            uri = uri, kind = MediaKind.SHOW, title = show.name, subtitle = show.publisher,
            description = show.description, imageUrl = show.images.best(480)?.url, headerImageUrl = show.images.best(640)?.url,
            tracks = episodes.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB, show.name, show.publisher, cover) },
            trackUids = List(episodes.size) { null }, saved = show.saved || savedD.await(),
        )
    }

    private suspend fun loadSpotifyAudiobook(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: suspend (Uri) -> Boolean,
    ): DesktopContextPage = coroutineScope {
        val bookD = async { spotify.podcasts.audiobook(uri) }
        val chaptersD = async { spotify.podcasts.chapters(uri, 0, 50).items }
        val savedD = async { savedChecker(uri) }
        val book = bookD.await()
        val chapters = chaptersD.await()
        val authors = book.authors.joinToString(", ")
        val cover = book.images.best(300)?.url
        DesktopContextPage(
            uri = uri, kind = MediaKind.AUDIOBOOK, title = book.name, subtitle = authors.ifBlank { null },
            description = book.description, imageUrl = book.images.best(480)?.url, headerImageUrl = book.images.best(640)?.url,
            tracks = chapters.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB, book.name, authors, cover) },
            trackUids = List(chapters.size) { null }, saved = savedD.await(),
        )
    }

    private suspend fun loadSpotifyUser(spotify: SpotifyApi, uri: Uri): DesktopContextPage = coroutineScope {
        val profileD = async { spotify.users.profile(uri) }
        val followingD = async { safeCall(false) { spotify.users.isFollowing(listOf(uri)).firstOrNull() == true } }
        val profile = profileD.await()
        DesktopContextPage(
            uri = uri, kind = MediaKind.USER, title = profile.name,
            subtitle = profile.followers?.takeIf { it >= 0 }?.let { "${formatCompactListenerCount(it.toLong())} followers" },
            imageUrl = profile.images.best(480)?.url, headerImageUrl = profile.images.best(640)?.url,
            relatedItems = profile.publicPlaylists.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
            followersCount = profile.followers?.toLong(), saved = followingD.await(),
        )
    }

    private inline fun <T> safeCall(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }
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
