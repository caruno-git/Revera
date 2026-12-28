package com.music.spotui.data.api

import android.util.Log
import app.myspoti.api.HomeFilter
import app.myspoti.api.MediaKind
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.HomeSubChips
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.MobileAutoplay
import com.music.spotui.extensions.ProviderExtensions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Process-level cache of Canvas video URLs per track id (including negative lookups). */
internal object ApiCanvasCache {
    class Entry(val value: String?)
    val map = ConcurrentHashMap<String, Entry>()
}

/**
 * Home feed, browse categories, song radio, Canvas video URLs, and signed-in account reads.
 */
internal class ApiHome(
    private val common: ApiCommon,
) {
    /** What a browse category page lists: the cards a tap can open. */
    private val categoryKinds = setOf(
        MediaKind.PLAYLIST,
        MediaKind.ALBUM,
        MediaKind.SHOW,
        MediaKind.EPISODE,
        MediaKind.AUDIOBOOK,
        MediaKind.CHAPTER,
    )

    private suspend fun diskHome(): HomeFeedModel? =
        withContext(Dispatchers.IO) { ScreenCache.home.read() }?.also { Api.HomeCache.home = it }

    /**
     * New releases for the "New releases" screen: albums from artists the user follows
     * (home shelves), then Spotify's new-release editorial playlists' albums.
     */
    suspend fun newReleases(): List<AlbumsModel> {
        val feed = common.api.home.feed(HomeFilter.MUSIC, itemsPerShelf = 30)
        val albums = feed.shelves.flatMap { it.items }.filter { it.kind == MediaKind.ALBUM }.distinctBy { it.uri }
        return albums.map { c ->
            AlbumsModel(
                spotifyId = c.uri.substringAfterLast(':'),
                id = common.stableId("album:${c.uri}"),
                artists = c.subtitle.orEmpty(),
                coverUri = common.cover(c.images),
                name = c.title,
                time = "",
                type = "ALBUM",
            )
        }
    }

    /** [facet]: "" (all), "music-chip", "podcasts-chip", "audiobooks-chip", or a sub-chip Spotify sent (HomeSubChips). */
    fun getHomeFeed(facet: String = ""): Flow<Response<HomeFeedModel>> = flow {
        ProviderExtensions.active()?.let { info ->
            ProviderExtensions.homeFlow(info, facet).collect { emit(it) }
            return@flow
        }
        if (common.ytmChosen) {
            YtmScreens.home(facet).collect { emit(it) }
            return@flow
        }
        val cached = if (facet.isEmpty()) Api.HomeCache.home ?: diskHome() else Api.HomeCache.facets[facet]
        cached?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (!common.ready()) {
            if (cached == null) emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        // Any facet Spotify offers: a top chip, or one opened beside it (Music > Following).
        apiCatching { NetworkStatus.read { common.api.home.feed(facet, itemsPerShelf = 20) } }.fold(
            onSuccess = { feed ->
                HomeSubChips.learn(feed.chips)
                val sections = feed.shelves.mapNotNull { shelf ->
                    val items = shelf.items.distinctBy { it.uri }.mapNotNull(common::homeItem)
                        .distinctBy { it::class.simpleName + "|" + it.name.lowercase() }
                    if (items.isEmpty()) null else HomeSection(title = shelf.title.orEmpty(), items = items)
                }.distinctBy { it.title.lowercase().ifBlank { it.hashCode().toString() } }
                val model = HomeFeedModel(greeting = feed.greeting, sections = sections)
                if (facet.isEmpty()) {
                    Api.HomeCache.home = model
                    ScreenCache.home.write(model)
                } else {
                    Api.HomeCache.facets[facet] = model
                }
                emit(Response.Success(model))
            },
            onFailure = {
                Log.e("Api", "getHomeFeed failed", it)
                if (cached == null) emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    fun getMoreHome(token: String): Flow<Response<HomeFeedModel>> =
        ProviderExtensions.active()?.let { ProviderExtensions.homeFlow(it, continuation = token) }
            ?: YtmScreens.home(continuation = token)

    /** Multi-source Fusion recommendations after [seedTrackIds], falling back to Spotify's radio playlist. */
    suspend fun getRecommendations(seedTrackIds: List<String>): List<SongsModel> {
        val clean = seedTrackIds.filter { it.isNotBlank() }
        val seed = clean.lastOrNull() ?: return emptyList()
        if (!common.ready()) return emptyList()
        val fused = apiCatching { MobileAutoplay.recommendForSeeds(clean) }.getOrNull().orEmpty()
        if (fused.isNotEmpty()) return fused
        val radio = apiCatching { common.api.extras.radio("spotify:track:$seed") }.getOrNull() ?: return emptyList()
        return apiCatching {
            common.api.playlists.tracks(radio, 0, 50).items.map(common::songOf).filter { it.spotifyTrackId != seed }
        }.getOrDefault(emptyList())
    }

    /** The radio playlist id for a track or artist uri (for "Go to song radio"). */
    suspend fun radioPlaylistId(seedUri: String): String? =
        if (!common.ready()) null else apiCatching { common.api.extras.radio(seedUri) }.getOrNull()?.substringAfterLast(':')

    /**
     * A browse category: Spotify's own category page when [genre] is a page/genre uri or id,
     * else playlists matching the name.
     */
    fun getCategoryPlaylists(genre: String): Flow<Response<List<LibraryEntry>>> = flow {
        emit(Response.Loading())
        if (genre.isBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        if (!common.ready()) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val pageUri = when {
            genre.startsWith("spotify:page:") || genre.startsWith("spotify:genre:") -> genre
            else -> apiCatching { common.api.home.categories() }.getOrNull()
                ?.firstOrNull { it.title.equals(genre, ignoreCase = true) }?.uri
        }
        val entries = apiCatching {
            if (pageUri != null) {
                // Shows, episodes and books too: the Podcasts and Documentaries pages hold little else
                // and showed empty (reported). Each opens by the kind its uri says (categoryEntryRoute).
                common.api.home.category(pageUri).shelves.flatMap { it.items }.distinctBy { it.uri }.mapNotNull { c ->
                    if (c.kind !in categoryKinds) return@mapNotNull null
                    LibraryEntry(
                        spotifyId = c.uri.substringAfterLast(':'),
                        name = c.title,
                        subtitle = c.subtitle.orEmpty(),
                        coverUri = common.cover(c.images),
                        isPlaylist = c.kind == MediaKind.PLAYLIST,
                        uri = c.uri,
                    )
                }
            } else {
                common.api.search.playlists(genre, limit = 24).items.map(common::playlistEntry)
            }
        }
        entries.fold(
            onSuccess = { emit(Response.Success(it)) },
            onFailure = {
                Log.e("Api", "getCategoryPlaylists failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /** The looping Canvas video for a track, cached per track (also when there is none). */
    suspend fun getCanvasUrl(trackId: String): String? {
        if (trackId.isBlank()) return null
        ApiCanvasCache.map[trackId]?.let { return it.value }
        if (!common.ready()) return null
        val url = apiCatching { common.api.extras.canvas("spotify:track:$trackId")?.videoUrl }.getOrNull()
        ApiCanvasCache.map[trackId] = ApiCanvasCache.Entry(url)
        return url
    }

    /** The Canvas already looked up for [trackId]: null when never asked, else its url (or none). */
    fun knownCanvas(trackId: String): Result<String?>? =
        ApiCanvasCache.map[trackId]?.let { Result.success(it.value) }

    /** The signed-in account (name, avatar, plan). Spotify does not give the e-mail to the Web Player. */
    fun getAccount(): Flow<Response<AccountModel>> = flow {
        emit(Response.Loading())
        if (!common.ready()) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        apiCatching { common.api.users.me() }.fold(
            onSuccess = { u ->
                emit(
                    Response.Success(
                        AccountModel(
                            name = u.name,
                            email = "",
                            imageUrl = common.cover(u.images),
                            plan = if (u.premium) "Premium" else "Free",
                        ),
                    ),
                )
            },
            onFailure = {
                Log.e("Api", "getAccount failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }
}
