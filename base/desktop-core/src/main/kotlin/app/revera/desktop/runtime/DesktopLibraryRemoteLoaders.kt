/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Album
import app.myspoti.api.ArtistPage
import app.myspoti.api.MediaKind
import app.myspoti.api.Page
import app.myspoti.api.SavedTrack
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.api.best
import app.myspoti.api.canonicalUri
import app.myspoti.catalog.ProviderChain
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopLocalTrack
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLibraryMappers.LIKED_SONGS_URI
import app.revera.desktop.runtime.DesktopLibraryMappers.sanitizeReleaseDate
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import app.revera.desktop.runtime.DesktopLibraryMappers.toMediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Remote search, context page loaders (Spotify, YouTube Music, metadata catalog chain),
 * and artist avatar TTL caching used by [DesktopLibraryStoreImpl] and [DesktopLibraryMappers].
 */
internal object DesktopLibraryRemoteLoaders {
    private const val ARTIST_AVATAR_CACHE_MAX = 256
    private const val ARTIST_AVATAR_TTL_MS = 10L * 60_000L
    internal const val SPOTIFY_TRACK_PAGE_SIZE = 100
    internal const val MAX_PAGINATED_TRACKS = 20_000
    internal const val MAX_PAGINATED_LIBRARY_ITEMS = 1_000
    private const val MAX_PAGINATED_EPISODES = 500
    private const val PAGINATION_CONCURRENCY = 3
    private const val BACKFILL_BATCH_PAGES = 5

    private val artistAvatarCache = TimedLruFlightCache<String>(
        maxEntries = ARTIST_AVATAR_CACHE_MAX,
        ttlMs = ARTIST_AVATAR_TTL_MS,
    )
    private val stationSources = DesktopAutoplaySpotifySources()

    fun clearArtistAvatarCache() = artistAvatarCache.clear()

    /**
     * Fetches remaining pages of an offset-indexed [Page] endpoint in bounded parallel batches,
     * preserving strict offset order. Stops safely at [maxItems] or when pages stop advancing.
     */
    internal suspend fun <T> fetchAllIndexedPages(
        pageSize: Int = SPOTIFY_TRACK_PAGE_SIZE,
        maxItems: Int = MAX_PAGINATED_TRACKS,
        firstPage: Page<T>? = null,
        onBatch: (suspend (accumulated: List<T>, total: Int) -> Unit)? = null,
        fetch: suspend (offset: Int, limit: Int) -> Page<T>,
    ): Pair<List<T>, Int> = coroutineScope {
        val initial = firstPage ?: fetch(0, pageSize)
        val total = maxOf(initial.total, initial.items.size)
        val cappedTotal = minOf(total, maxItems)
        val all = ArrayList<T>(cappedTotal.coerceAtLeast(initial.items.size))
        all.addAll(initial.items)
        val firstNext = initial.nextOffset
        if (firstNext == null || firstNext <= initial.offset || all.size >= maxItems) {
            return@coroutineScope all to total
        }
        val step = (firstNext - initial.offset).coerceAtLeast(1)
        val offsets = ArrayList<Int>()
        var off = firstNext
        while (off < cappedTotal) {
            offsets += off
            off += step
        }
        if (offsets.isEmpty()) return@coroutineScope all to total

        val gate = Semaphore(PAGINATION_CONCURRENCY)
        for (chunk in offsets.chunked(BACKFILL_BATCH_PAGES)) {
            val pages = chunk.map { pageOffset ->
                async {
                    gate.withPermit {
                        try {
                            fetch(pageOffset, pageSize)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll()
            var appended = false
            for (page in pages) {
                if (page != null && page.items.isNotEmpty()) {
                    val remaining = maxItems - all.size
                    if (remaining <= 0) break
                    all.addAll(if (page.items.size <= remaining) page.items else page.items.take(remaining))
                    appended = true
                }
            }
            if (appended && onBatch != null) {
                onBatch(all.toList(), total)
            }
            if (!appended || all.size >= maxItems) break
        }
        all to maxOf(total, all.size)
    }

    internal suspend fun <T> fetchAllSequentialPages(
        pageSize: Int = SPOTIFY_TRACK_PAGE_SIZE,
        maxItems: Int = MAX_PAGINATED_TRACKS,
        fetch: suspend (offset: Int, limit: Int) -> Page<T>,
    ): Pair<List<T>, Int> {
        val all = ArrayList<T>()
        var offset = 0
        var total = 0
        var pagesRead = 0
        val maxPages = (maxItems / pageSize.coerceAtLeast(1)) + 2
        while (all.size < maxItems && pagesRead++ < maxPages) {
            val page = fetch(offset, pageSize)
            if (page.total > total) total = page.total
            if (page.items.isEmpty()) break
            val remaining = maxItems - all.size
            all.addAll(if (page.items.size <= remaining) page.items else page.items.take(remaining))
            val next = page.nextOffset
            if (next == null || next <= offset) break
            offset = next
        }
        return all to maxOf(total, all.size)
    }

    internal suspend fun fetchRemainingSpotifyLikedTracks(
        spotify: SpotifyApi,
        firstPage: Page<SavedTrack>,
        onBatch: (suspend (accumulated: List<SavedTrack>, total: Int) -> Unit)? = null,
    ): Pair<List<SavedTrack>, Int> = fetchAllIndexedPages(
        pageSize = SPOTIFY_TRACK_PAGE_SIZE,
        maxItems = MAX_PAGINATED_TRACKS,
        firstPage = firstPage,
        onBatch = onBatch,
    ) { offset, limit -> spotify.library.likedTracks(offset, limit) }

    suspend fun resolveSpotifyArtistAvatar(spotify: SpotifyApi, artistUri: Uri): String? {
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
                query = query,
                loading = false,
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
                query = query,
                loading = false,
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
                query = query,
                loading = false,
                tracks = results.tracks.items.map { it.toAudioTrack(DesktopTrackSource.EXTENSION) },
                albums = results.albums.items.map { it.toMediaItem(DesktopTrackSource.EXTENSION) },
                artists = results.artists.items.map { it.toMediaItem(DesktopTrackSource.EXTENSION) },
                localTracks = localMatches,
            )
        }
    }

    suspend fun isSpotifySaved(spotify: SpotifyApi, uri: Uri): Boolean =
        safeCall(false) { spotify.library.contains(listOf(uri)).firstOrNull() == true }

    suspend fun loadSpotifyContext(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: (suspend (Uri) -> Boolean)? = null,
    ): DesktopContextPage {
        val checkSaved: suspend (Uri) -> Boolean = savedChecker ?: { isSpotifySaved(spotify, it) }
        val resolvedUri = canonicalUri(uri)
        if (resolvedUri.startsWith("spotify:station:")) {
            return stationSources.loadStationContext(spotify, resolvedUri)
        }
        if (resolvedUri == LIKED_SONGS_URI ||
            (resolvedUri.startsWith("spotify:user:") && resolvedUri.endsWith(":collection"))
        ) {
            val (likedItems, totalLiked) = fetchAllIndexedPages(
                pageSize = SPOTIFY_TRACK_PAGE_SIZE,
                maxItems = MAX_PAGINATED_TRACKS,
            ) { offset, limit -> spotify.library.likedTracks(offset, limit) }
            val tracks = likedItems.map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB).copy(addedAt = it.addedAt) }
            return DesktopContextPage(
                uri = LIKED_SONGS_URI,
                kind = MediaKind.COLLECTION,
                title = "Liked Songs",
                subtitle = "$totalLiked liked tracks",
                description = "Tracks saved to your Spotify library",
                imageUrl = tracks.firstOrNull()?.coverUrl,
                tracks = tracks,
                trackUids = likedItems.map { it.track.uid },
                saved = true,
            )
        }
        return when (MediaKind.of(resolvedUri)) {
            MediaKind.ALBUM -> coroutineScope {
                val albumD = async { spotify.catalog.album(resolvedUri) }
                val tracksD = async {
                    fetchAllIndexedPages(pageSize = SPOTIFY_TRACK_PAGE_SIZE, maxItems = MAX_PAGINATED_TRACKS) { offset, limit ->
                        spotify.catalog.albumTracks(resolvedUri, offset, limit)
                    }.first
                }
                val savedD = async { checkSaved(resolvedUri) }
                val album = albumD.await()
                val primaryArtistUri = album.artists.firstOrNull()?.uri?.takeIf { it.startsWith("spotify:artist:") }
                val artistAvatarUrl = primaryArtistUri?.let { resolveSpotifyArtistAvatar(spotify, it) }
                albumContextPage(
                    uri = resolvedUri,
                    album = album,
                    tracks = tracksD.await(),
                    source = DesktopTrackSource.SPOTIFY_WEB,
                    saved = savedD.await(),
                    primaryArtistAvatarUrl = artistAvatarUrl,
                )
            }
            MediaKind.PLAYLIST -> loadSpotifyPlaylist(spotify, resolvedUri, checkSaved)
            MediaKind.ARTIST -> coroutineScope {
                val pageD = async { spotify.catalog.artistPage(resolvedUri) }
                val discographyD = async { safeCall(emptyList()) { spotify.catalog.discography(resolvedUri, 0, 50).items } }
                val appearsOnD = async { safeCall(emptyList()) { spotify.catalog.appearsOn(resolvedUri) } }
                val savedD = async { checkSaved(resolvedUri) }
                val page = pageD.await()
                page.artist.images.best(640)?.url?.let { artistAvatarCache.put(resolvedUri, it) }
                artistContextPage(
                    uri = resolvedUri,
                    page = page,
                    source = DesktopTrackSource.SPOTIFY_WEB,
                    extraReleases = discographyD.await(),
                    extraAppearsOn = appearsOnD.await(),
                    saved = savedD.await(),
                )
            }
            MediaKind.SHOW -> loadSpotifyShow(spotify, resolvedUri, checkSaved)
            MediaKind.AUDIOBOOK -> loadSpotifyAudiobook(spotify, resolvedUri, checkSaved)
            MediaKind.TRACK -> coroutineScope {
                val trackD = async { spotify.catalog.track(resolvedUri) }
                val savedD = async { checkSaved(resolvedUri) }
                val track = trackD.await()
                val primaryArtist = track.artists.firstOrNull()
                val artistAvatarUrl = primaryArtist?.uri?.takeIf { it.startsWith("spotify:artist:") }?.let { artistUri ->
                    resolveSpotifyArtistAvatar(spotify, artistUri)
                }
                DesktopContextPage(
                    uri = resolvedUri,
                    kind = MediaKind.TRACK,
                    title = track.name,
                    subtitle = track.artists.joinToString(", ") { it.name },
                    description = track.album?.name,
                    imageUrl = track.album?.images?.best(640)?.url,
                    headerImageUrl = track.album?.images?.best(640)?.url,
                    primaryArtistUri = primaryArtist?.uri?.takeIf { it.isNotBlank() },
                    primaryArtistName = primaryArtist?.name?.takeIf { it.isNotBlank() },
                    primaryArtistAvatarUrl = artistAvatarUrl,
                    tracks = listOf(track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB)),
                    trackUids = listOf(track.uid),
                    saved = savedD.await(),
                )
            }
            MediaKind.EPISODE -> coroutineScope {
                val epD = async { spotify.podcasts.episode(resolvedUri) }
                val savedD = async { checkSaved(resolvedUri) }
                val ep = epD.await()
                DesktopContextPage(
                    uri = resolvedUri,
                    kind = MediaKind.EPISODE,
                    title = ep.name,
                    subtitle = ep.show?.name,
                    description = ep.description,
                    imageUrl = ep.images.best(480)?.url ?: ep.show?.images?.best(480)?.url,
                    headerImageUrl = ep.images.best(640)?.url ?: ep.show?.images?.best(640)?.url,
                    tracks = listOf(ep.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB)),
                    trackUids = listOf(null),
                    saved = savedD.await(),
                )
            }
            MediaKind.USER -> DesktopPlaylistMutations.loadSpotifyUserProfile(spotify, resolvedUri)
            else -> DesktopContextPage(resolvedUri, MediaKind.of(resolvedUri), resolvedUri, error = "Unsupported Spotify item")
        }
    }

    suspend fun loadYtmContext(ytm: YtmAccount, uri: Uri): DesktopContextPage = when {
        uri.startsWith("ytmusic:album:") -> albumContextPage(
            uri,
            ytm.metadata.album(uri),
            fetchAllSequentialPages { offset, limit -> ytm.metadata.albumTracks(uri, offset, limit) }.first,
            DesktopTrackSource.YTMUSIC,
        )
        uri.startsWith("ytmusic:artist:") -> artistContextPage(
            uri,
            ytm.metadata.artistPage(uri),
            DesktopTrackSource.YTMUSIC,
        )
        uri.startsWith("ytmusic:playlist:") -> {
            val tracks = fetchAllSequentialPages { offset, limit -> ytm.library.playlistTracks(uri, offset, limit) }.first
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.PLAYLIST,
                title = "Playlist",
                imageUrl = tracks.firstOrNull()?.album?.images?.best(480)?.url,
                tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) },
                trackUids = tracks.map { it.uid },
            )
        }
        else -> DesktopContextPage(uri, MediaKind.UNKNOWN, uri, error = "Unsupported YouTube Music item")
    }

    suspend fun loadCatalogContext(catalogChain: ProviderChain, uri: Uri): DesktopContextPage =
        withContext(Dispatchers.IO) {
            when {
                ":album:" in uri -> albumContextPage(
                    uri,
                    catalogChain.album(uri),
                    catalogChain.albumTracks(uri, 0, 100).items,
                    DesktopTrackSource.EXTENSION,
                )
                ":artist:" in uri -> artistContextPage(
                    uri,
                    catalogChain.artistPage(uri),
                    DesktopTrackSource.EXTENSION,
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
        val albumCoverUrl = album.images.best(640)?.url
        val cleanDate = sanitizeReleaseDate(album.releaseDate)
        val cleanLabel = album.label?.trim()?.takeIf { it.isNotEmpty() }
        return DesktopContextPage(
            uri = uri,
            kind = MediaKind.ALBUM,
            title = album.name,
            subtitle = album.artists.joinToString(", ") { it.name },
            description = listOfNotNull(cleanDate, cleanLabel).joinToString(" · ").ifBlank { null },
            imageUrl = albumCoverUrl,
            headerImageUrl = albumCoverUrl,
            primaryArtistUri = primaryArtist?.uri?.takeIf { it.isNotBlank() },
            primaryArtistName = primaryArtist?.name?.takeIf { it.isNotBlank() },
            primaryArtistAvatarUrl = primaryArtistAvatarUrl,
            releaseDate = cleanDate,
            label = cleanLabel,
            tracks = tracks.map { it.toAudioTrack(source, fallbackCoverUrl = albumCoverUrl) },
            trackUids = tracks.map { it.uid },
            saved = saved,
        )
    }

    private fun artistContextPage(
        uri: Uri,
        page: ArtistPage,
        source: DesktopTrackSource,
        extraReleases: List<Album> = emptyList(),
        extraAppearsOn: List<Album> = emptyList(),
        saved: Boolean = false,
    ): DesktopContextPage {
        val mergedReleases = DesktopArtistDiscographyLoader.mergeArtistReleases(page.popularReleases, extraReleases, source)
        val relatedArtists = page.related.distinctBy { it.uri }.map { it.toMediaItem(source) }
        val appearsOn = DesktopArtistDiscographyLoader.mergeAppearsOn(page.appearsOn, extraAppearsOn, source)
        return DesktopContextPage(
            uri = uri,
            kind = MediaKind.ARTIST,
            title = page.artist.name,
            subtitle = page.artist.monthlyListeners?.takeIf { it > 0L }?.let { "${formatCompactListenerCount(it)} monthly listeners" },
            description = page.biography,
            imageUrl = page.artist.images.best(640)?.url ?: page.headerImages.best(640)?.url,
            headerImageUrl = page.headerImages.best(960)?.url ?: page.artist.images.best(640)?.url,
            tracks = page.topTracks.map { it.track.toAudioTrack(source) },
            trackUids = page.topTracks.map { it.track.uid },
            relatedItems = (mergedReleases.newestFirst + relatedArtists).distinctBy { it.uri },
            releases = mergedReleases.newestFirst,
            popularReleases = mergedReleases.popularOrder,
            relatedArtists = relatedArtists,
            appearsOn = appearsOn,
            monthlyListeners = page.artist.monthlyListeners,
            followersCount = page.artist.followers,
            saved = saved,
        )
    }

    private suspend fun loadSpotifyPlaylist(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: suspend (Uri) -> Boolean,
    ): DesktopContextPage = coroutineScope {
        val plD = async { spotify.playlists.playlist(uri) }
        val tracksD = async {
            fetchAllIndexedPages(pageSize = SPOTIFY_TRACK_PAGE_SIZE, maxItems = MAX_PAGINATED_TRACKS) { offset, limit ->
                spotify.playlists.tracks(uri, offset, limit)
            }.first
        }
        val savedD = async { savedChecker(uri) }
        val pl = plD.await()
        val tracks = tracksD.await()
        val (access, published) = if (pl.editable) DesktopPlaylistMutations.fetchVisibility(spotify, uri) else (null to null)
        DesktopContextPage(
            uri = uri,
            kind = MediaKind.PLAYLIST,
            title = pl.name,
            subtitle = pl.owner,
            description = pl.description,
            imageUrl = pl.images.best(640)?.url,
            headerImageUrl = pl.images.best(640)?.url,
            primaryArtistUri = pl.ownerUri?.takeIf { it.isNotBlank() },
            primaryArtistName = pl.owner?.takeIf { it.isNotBlank() },
            primaryArtistAvatarUrl = pl.ownerImages.best(300)?.url,
            tracks = tracks.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
            trackUids = tracks.map { it.uid },
            followersCount = pl.followers,
            saved = savedD.await(),
            editable = pl.editable,
            playlistAccess = access,
            playlistPublished = published,
        )
    }

    private suspend fun loadSpotifyShow(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: suspend (Uri) -> Boolean,
    ): DesktopContextPage = coroutineScope {
        val showD = async { spotify.podcasts.show(uri) }
        val episodesD = async {
            fetchAllIndexedPages(pageSize = 50, maxItems = MAX_PAGINATED_EPISODES) { offset, limit ->
                spotify.podcasts.episodes(uri, offset, limit)
            }.first
        }
        val savedD = async { savedChecker(uri) }
        val show = showD.await()
        val episodes = episodesD.await()
        val cover = show.images.best(300)?.url
        DesktopContextPage(
            uri = uri,
            kind = MediaKind.SHOW,
            title = show.name,
            subtitle = show.publisher,
            description = show.description,
            imageUrl = show.images.best(480)?.url,
            headerImageUrl = show.images.best(640)?.url,
            tracks = episodes.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB, show.name, show.publisher, cover) },
            trackUids = List(episodes.size) { null },
            saved = show.saved || savedD.await(),
        )
    }

    private suspend fun loadSpotifyAudiobook(
        spotify: SpotifyApi,
        uri: Uri,
        savedChecker: suspend (Uri) -> Boolean,
    ): DesktopContextPage = coroutineScope {
        val bookD = async { spotify.podcasts.audiobook(uri) }
        val chaptersD = async {
            fetchAllIndexedPages(pageSize = 50, maxItems = MAX_PAGINATED_EPISODES) { offset, limit ->
                spotify.podcasts.chapters(uri, offset, limit)
            }.first
        }
        val savedD = async { savedChecker(uri) }
        val book = bookD.await()
        val chapters = chaptersD.await()
        val authors = book.authors.joinToString(", ")
        val cover = book.images.best(300)?.url
        DesktopContextPage(
            uri = uri,
            kind = MediaKind.AUDIOBOOK,
            title = book.name,
            subtitle = authors.ifBlank { null },
            description = book.description,
            imageUrl = book.images.best(480)?.url,
            headerImageUrl = book.images.best(640)?.url,
            tracks = chapters.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB, book.name, authors, cover) },
            trackUids = List(chapters.size) { null },
            saved = savedD.await(),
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
