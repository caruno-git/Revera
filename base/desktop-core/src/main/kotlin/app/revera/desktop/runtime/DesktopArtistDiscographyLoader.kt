/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Album
import app.myspoti.api.Releases
import app.myspoti.api.Uri
import app.myspoti.api.best
import app.myspoti.api.canonicalUri
import app.myspoti.catalog.ProviderChain
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopArtistDiscographyPage
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLibraryMappers.toMediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class MergedArtistReleases(
    val newestFirst: List<DesktopMediaItem>,
    val popularOrder: List<DesktopMediaItem>,
)

/**
 * Full artist discography loading and release merging for Spotify, YouTube Music, metadata
 * catalog providers, and local libraries. Keeps full release dates, release types, track counts,
 * and labels intact while preserving both chronological and popularity ordering.
 */
internal object DesktopArtistDiscographyLoader {
    internal const val SPOTIFY_DISCOGRAPHY_PAGE_SIZE = 50
    internal const val MAX_DISCOGRAPHY_RELEASES = 500

    fun mergeArtistReleases(
        popular: List<Album>,
        discography: List<Album>,
        source: DesktopTrackSource,
    ): MergedArtistReleases {
        val mergedNewest = Releases.newestFirst(popular, discography)
        val mergedByUri = mergedNewest.associateBy { canonicalUri(it.uri) }
        val newestItems = mergedNewest.map { it.toMediaItem(source) }
        val popularItems = buildList(mergedNewest.size) {
            val seen = HashSet<String>(popular.size * 2)
            for (item in popular) {
                val key = canonicalUri(item.uri)
                if (!seen.add(key)) continue
                val enriched = mergedByUri[key] ?: item
                add(enriched.toMediaItem(source))
            }
            for (item in mergedNewest) {
                val key = canonicalUri(item.uri)
                if (seen.add(key)) add(item.toMediaItem(source))
            }
        }
        return MergedArtistReleases(newestFirst = newestItems, popularOrder = popularItems)
    }

    fun mergeAppearsOn(
        overviewAppearsOn: List<Album>,
        extraAppearsOn: List<Album>,
        source: DesktopTrackSource,
    ): List<DesktopMediaItem> =
        Releases.newestFirst(overviewAppearsOn, extraAppearsOn).map { it.toMediaItem(source) }

    suspend fun resolveDiscography(
        spotify: SpotifyApi?,
        ytm: YtmAccount?,
        catalogChain: ProviderChain,
        artistUri: Uri,
    ): DesktopArtistDiscographyPage = when {
        spotify != null && artistUri.startsWith("spotify:") -> loadSpotifyDiscography(spotify, artistUri)
        ytm != null && artistUri.startsWith("ytmusic:") -> loadYtmDiscography(ytm, artistUri)
        catalogChain.knows(artistUri) -> loadCatalogDiscography(catalogChain, artistUri)
        else -> DesktopArtistDiscographyPage(artistUri, "", error = "Sign in to load artist discography")
    }

    suspend fun loadSpotifyDiscography(
        spotify: SpotifyApi,
        artistUri: Uri,
    ): DesktopArtistDiscographyPage = coroutineScope {
        val resolvedUri = canonicalUri(artistUri)
        val pageD = async { safeCall(null) { spotify.catalog.artistPage(resolvedUri) } }
        val discographyD = async {
            safeCall(emptyList<Album>() to 0) {
                DesktopLibraryRemoteLoaders.fetchAllIndexedPages(
                    pageSize = SPOTIFY_DISCOGRAPHY_PAGE_SIZE,
                    maxItems = MAX_DISCOGRAPHY_RELEASES,
                ) { offset, limit ->
                    spotify.catalog.discography(resolvedUri, offset, limit)
                }
            }
        }
        val appearsOnD = async { safeCall(emptyList()) { spotify.catalog.appearsOn(resolvedUri) } }

        val page = pageD.await()
        val (allDiscography, reportedTotal) = discographyD.await()
        val extraAppearsOn = appearsOnD.await()

        if (page == null && allDiscography.isEmpty()) {
            return@coroutineScope DesktopArtistDiscographyPage(
                artistUri = resolvedUri,
                artistName = "",
                error = "Could not load artist discography",
            )
        }

        val merged = mergeArtistReleases(
            popular = page?.popularReleases.orEmpty(),
            discography = allDiscography,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )
        val appearsOn = mergeAppearsOn(
            overviewAppearsOn = page?.appearsOn.orEmpty(),
            extraAppearsOn = extraAppearsOn,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )
        DesktopArtistDiscographyPage(
            artistUri = resolvedUri,
            artistName = page?.artist?.name.orEmpty(),
            artistImageUrl = page?.artist?.images?.best(640)?.url ?: page?.headerImages?.best(640)?.url,
            releases = merged.newestFirst,
            popularReleases = merged.popularOrder,
            appearsOn = appearsOn,
            totalCount = maxOf(reportedTotal, merged.newestFirst.size),
        )
    }

    suspend fun loadYtmDiscography(
        ytm: YtmAccount,
        artistUri: Uri,
    ): DesktopArtistDiscographyPage = coroutineScope {
        val pageD = async { safeCall(null) { ytm.metadata.artistPage(artistUri) } }
        val discographyD = async {
            safeCall(emptyList<Album>() to 0) {
                DesktopLibraryRemoteLoaders.fetchAllSequentialPages(
                    pageSize = SPOTIFY_DISCOGRAPHY_PAGE_SIZE,
                    maxItems = MAX_DISCOGRAPHY_RELEASES,
                ) { offset, limit ->
                    ytm.metadata.discography(artistUri, offset, limit)
                }
            }
        }
        val page = pageD.await()
        val (allDiscography, reportedTotal) = discographyD.await()
        if (page == null && allDiscography.isEmpty()) {
            return@coroutineScope DesktopArtistDiscographyPage(
                artistUri = artistUri,
                artistName = "",
                error = "Could not load artist discography",
            )
        }
        val merged = mergeArtistReleases(
            popular = page?.popularReleases.orEmpty(),
            discography = allDiscography,
            source = DesktopTrackSource.YTMUSIC,
        )
        val appearsOn = mergeAppearsOn(page?.appearsOn.orEmpty(), emptyList(), DesktopTrackSource.YTMUSIC)
        DesktopArtistDiscographyPage(
            artistUri = artistUri,
            artistName = page?.artist?.name.orEmpty(),
            artistImageUrl = page?.artist?.images?.best(640)?.url ?: page?.headerImages?.best(640)?.url,
            releases = merged.newestFirst,
            popularReleases = merged.popularOrder,
            appearsOn = appearsOn,
            totalCount = maxOf(reportedTotal, merged.newestFirst.size),
        )
    }

    suspend fun loadCatalogDiscography(
        catalogChain: ProviderChain,
        artistUri: Uri,
    ): DesktopArtistDiscographyPage = withContext(Dispatchers.IO) {
        val page = safeCall(null) { catalogChain.artistPage(artistUri) }
        val discography = safeCall(emptyList()) { catalogChain.discography(artistUri, 0, 100).items }
        if (page == null && discography.isEmpty()) {
            return@withContext DesktopArtistDiscographyPage(
                artistUri = artistUri,
                artistName = "",
                error = "Could not load artist discography",
            )
        }
        val merged = mergeArtistReleases(
            popular = page?.popularReleases.orEmpty(),
            discography = discography,
            source = DesktopTrackSource.EXTENSION,
        )
        val appearsOn = mergeAppearsOn(page?.appearsOn.orEmpty(), emptyList(), DesktopTrackSource.EXTENSION)
        DesktopArtistDiscographyPage(
            artistUri = artistUri,
            artistName = page?.artist?.name.orEmpty(),
            artistImageUrl = page?.artist?.images?.best(640)?.url,
            releases = merged.newestFirst,
            popularReleases = merged.popularOrder,
            appearsOn = appearsOn,
            totalCount = merged.newestFirst.size,
        )
    }

    fun loadLocalDiscography(
        localLibrary: DesktopLocalLibrarySnapshot,
        artistUri: Uri,
    ): DesktopArtistDiscographyPage? {
        if (!artistUri.startsWith("local:artist:")) return null
        val artistName = artistUri.removePrefix("local:artist:")
        val artist = localLibrary.artists.firstOrNull { it.name == artistName }
            ?: return DesktopArtistDiscographyPage(
                artistUri = artistUri,
                artistName = artistName,
                error = "Local artist not found",
            )
        val releases = artist.albums
            .sortedWith(compareByDescending<app.revera.desktop.contracts.DesktopLocalAlbum> { it.year ?: 0 }.thenBy { it.name.lowercase(Locale.ROOT) })
            .map { album ->
                DesktopMediaItem(
                    uri = "local:album:${album.id}",
                    kind = app.myspoti.api.MediaKind.ALBUM,
                    title = album.name,
                    subtitle = album.artist.ifBlank { artist.name },
                    imageUrl = album.coverTrackPath,
                    source = DesktopTrackSource.LOCAL_FILE,
                    releaseDate = album.year?.toString(),
                    releaseType = "ALBUM",
                    trackCount = album.tracks.size,
                )
            }
        return DesktopArtistDiscographyPage(
            artistUri = artistUri,
            artistName = artist.name,
            artistImageUrl = releases.firstOrNull()?.imageUrl,
            releases = releases,
            popularReleases = releases,
            totalCount = releases.size,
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
