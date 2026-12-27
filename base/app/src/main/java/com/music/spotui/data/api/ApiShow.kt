package com.music.spotui.data.api

import android.util.Log
import app.myspoti.api.Audiobook
import app.myspoti.api.LibraryFilter
import app.myspoti.api.LibraryItem
import app.myspoti.api.MediaKind
import app.myspoti.api.Show
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.spotify.stripHtml
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.PodcastModel
import com.music.spotui.data.entity.ShowPage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.showContextUri
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Podcast shows, audiobooks, episodes, followed shows, new episodes, and played-status sync.
 */
internal class ApiShow(
    private val common: ApiCommon,
) {
    /** Episodes asked for each followed show by the new episodes list, and the most it keeps. */
    private val newPerShow = 3
    private val newEpisodesMax = 60

    /** The new episodes list is asked for again only after this long (the shows are many queries). */
    private val newEpisodesTtlMs = 30 * 60_000L

    /** The page's collection set behind its "Mark as finished" menu. */
    private val markedFinished = "markedasfinished"

    /**
     * Every show the user follows (library "Podcasts" filter), as library rows. The list is read
     * page after page to its end: the Home podcasts shelf holds only the first 20. Empty when it
     * could not be read; [followedShows] tells that apart from no show followed.
     */
    suspend fun getFollowedShows(): List<LibraryEntry> = followedShows().getOrDefault(emptyList())

    /**
     * [getFollowedShows], failing when Spotify did not answer its first page (no session, an error):
     * the Podcasts chip said "nothing followed" for an error and logged nothing (#136). A later
     * page that fails ends the list with the shows already read.
     *
     * The "Podcasts" filter id was never captured (only Playlists, Artists and Albums were), and an
     * id Spotify does not know answers an empty list, which the chip showed as "nothing followed"
     * for accounts that follow shows (#136). So when the filter finds no show, the whole library
     * is read and its shows kept: the unfiltered list carries them whatever the filters are called.
     */
    suspend fun followedShows(): Result<List<LibraryEntry>> {
        if (common.ytmChosen) return Result.success(emptyList())
        if (!common.ready()) return Result.failure(IllegalStateException(common.notSignedIn()))
        val filtered = readShows(LibraryFilter.PODCASTS)
        val shows = if (filtered.getOrNull().isNullOrEmpty()) {
            readShows(LibraryFilter.ALL).takeIf { it.isSuccess || filtered.isFailure } ?: filtered
        } else {
            filtered
        }
        val books = readShows(LibraryFilter.AUDIOBOOKS).getOrDefault(emptyList())
        val entries = shows.getOrElse { if (books.isEmpty()) return Result.failure(it) else emptyList() }
            .plus(books).distinctBy { it.uri }
        val out = entries.map {
            LibraryEntry(
                spotifyId = Api.SHOW_PREFIX + it.uri.substringAfterLast(':'),
                name = it.name,
                subtitle = (
                    if (it.uri.startsWith("spotify:audiobook:")) {
                        common.context.getString(R.string.audiobooks_title)
                    } else {
                        common.context.getString(R.string.album_type_podcast)
                    }
                    ) + (it.subtitle?.let { s -> " • $s" } ?: ""),
                coverUri = common.cover(it.images),
                isPlaylist = false,
                uri = it.uri,
            )
        }
        if (out.isEmpty()) return Result.success(out)
        val news = LibraryEntry(
            spotifyId = Api.NEW_EPISODES_ID,
            name = common.context.getString(R.string.new_episodes_title),
            subtitle = common.context.getString(R.string.new_episodes_subtitle),
            coverUri = out.first().coverUri,
            isPlaylist = true,
        )
        return Result.success(listOf(news) + out)
    }

    /**
     * The shows of the library list read with [filter], page after page, and of the folders in it
     * (a show filed in a folder is only listed inside it), three levels down at most; failing on
     * a first page that fails.
     */
    private suspend fun readShows(
        filter: LibraryFilter,
        folderUri: String? = null,
        depth: Int = 0,
    ): Result<List<LibraryItem>> {
        val out = ArrayList<LibraryItem>()
        val folders = ArrayList<String>()
        var offset = 0
        while (true) {
            val page = apiCatching {
                common.api.library.items(filter = filter, folderUri = folderUri, offset = offset, limit = 50)
            }.getOrElse {
                Log.e("Api", "getFollowedShows ($filter${folderUri?.let { f -> " in $f" }.orEmpty()}) failed at $offset", it)
                if (offset == 0) return Result.failure(it)
                null
            } ?: break
            out += page.items.filter { it.kind == MediaKind.SHOW }
            folders += page.items.filter { it.kind == MediaKind.FOLDER }.map { it.uri }
            offset = page.nextOffset ?: break
        }
        if (depth < 3) {
            folders.distinct().forEach { f -> readShows(filter, f, depth + 1).getOrNull()?.let { out += it } }
        }
        return Result.success(out.distinctBy { it.uri })
    }

    /**
     * The episodes not played yet of the shows the user follows, newest first: the show page's own
     * episodes query, asked for the latest few of each show, four shows at a time. Kept for half
     * an hour, so opening the screen again asks nothing.
     */
    suspend fun getNewEpisodes(): List<SongsModel> {
        if (!common.ready()) return emptyList()
        Api.HomeCache.newEpisodes?.let { (at, list) ->
            if (System.currentTimeMillis() - at < newEpisodesTtlMs) return list
        }
        val shows = getFollowedShows()
            .filter { it.spotifyId.startsWith(Api.SHOW_PREFIX) }
            .map { it.spotifyId.removePrefix(Api.SHOW_PREFIX) }
        val gate = Semaphore(API_PLAYLIST_PARALLEL)
        val found = coroutineScope {
            shows.map { id ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        apiCatching {
                            common.api.podcasts.episodes("spotify:show:$id", 0, newPerShow).items
                        }.getOrDefault(emptyList())
                    }
                }
            }.map { it.await() }.flatten()
        }
        val list = found.map(common::episodeSong)
            .filter { !it.played && it.releaseDate.isNotBlank() }
            .sortedByDescending { it.releaseDate }
            .take(newEpisodesMax)
        if (list.isNotEmpty()) Api.HomeCache.newEpisodes = System.currentTimeMillis() to list
        return list
    }

    /** A podcast's episodes, newest first, as playable songs (url = "episode:<id>"). */
    fun getShowEpisodes(showId: String): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (!common.ready()) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val uri = "spotify:show:$showId"
        val episodes = apiCatching {
            val out = ArrayList<SongsModel>()
            var offset = 0
            var pageIndex = 0
            while (pageIndex < Api.MAX_EPISODE_PAGES) {
                pageIndex++
                val page = common.api.podcasts.episodes(uri, offset, 50)
                out += page.items.map(common::episodeSong)
                emit(Response.Success(out.toList()))
                offset = page.nextOffset ?: break
            }
            out
        }
        episodes.fold(
            onSuccess = { songs ->
                SongPlayer.registerContext(songs.map { it.url }, uri)
                emit(Response.Success(songs))
            },
            onFailure = {
                Log.e("Api", "getShowEpisodes failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /**
     * The show page: header and rows in one flow, so the screen has a single loading state.
     *
     * A podcast answers [app.myspoti.api.Podcasts.episodes]; a book answers nothing there and
     * only has chapters, which is why its page used to show a cover and a title and nothing
     * else (B13).
     */
    fun getShowPage(showId: String): Flow<Response<ShowPage>> = flow {
        emit(Response.Loading())
        if (!common.ready()) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val rawId = showId.substringAfterLast(':')
        val uri = if (showId.startsWith("spotify:")) showId else "spotify:show:$rawId"
        val bookUri = "spotify:audiobook:$rawId"
        val head = if (uri.startsWith("spotify:show:")) apiCatching { common.api.podcasts.show(uri) }.getOrNull() else null
        val rows = ArrayList<SongsModel>()
        var failure: Exception? = null
        var audiobook = false
        var book: Audiobook? = null

        if (!uri.startsWith("spotify:audiobook:")) {
            try {
                var offset = 0
                var page = 0
                while (page < Api.MAX_EPISODE_PAGES) {
                    page++
                    val p = common.api.podcasts.episodes(uri, offset, 50)
                    if (p.items.isEmpty()) break
                    rows += p.items.map(common::episodeSong)
                    emit(Response.Success(pageOf(rawId, head, book, rows, audiobook = false)))
                    offset = p.nextOffset ?: break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
        }

        if (rows.isEmpty()) {
            // A book: its chapters come from queryBookChapters, not from the episodes query.
            audiobook = true
            book = apiCatching { common.api.podcasts.audiobook(bookUri) }.getOrNull()
            try {
                var offset = 0
                var page = 0
                while (page < Api.MAX_EPISODE_PAGES) {
                    page++
                    val p = common.api.podcasts.chapters(bookUri, offset, 50)
                    if (p.items.isEmpty()) break
                    rows += p.items.map(common::episodeSong)
                    emit(Response.Success(pageOf(rawId, head, book, rows, audiobook = true)))
                    offset = p.nextOffset ?: break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (rows.isEmpty()) failure = e
            }
        }

        if (rows.isEmpty() && failure != null) {
            Log.e("Api", "getShowPage failed", failure)
            emit(Response.Error(failure.message ?: "error"))
            return@flow
        }
        SongPlayer.registerContext(rows.map { it.url }, showContextUri(rawId, book?.uri, audiobook))
        emit(Response.Success(pageOf(rawId, head, book, rows, audiobook)))
    }

    private fun pageOf(
        showId: String,
        head: Show?,
        book: Audiobook?,
        rows: List<SongsModel>,
        audiobook: Boolean,
    ): ShowPage {
        val cover = head?.let { common.big(it.images) }.orEmpty()
            .ifBlank { book?.images?.let(common::big).orEmpty() }
            .ifBlank { rows.firstOrNull()?.coverUri.orEmpty() }
        val model = PodcastModel(
            id = showId,
            name = head?.name ?: book?.name ?: rows.firstOrNull()?.album.orEmpty(),
            publisher = head?.publisher?.takeIf { it.isNotBlank() }
                ?: book?.authors?.joinToString(", ").orEmpty(),
            coverUri = cover,
            description = head?.description ?: book?.description?.let { stripHtml(it) }.orEmpty(),
            rating = head?.rating ?: 0.0,
            saved = head?.saved == true,
            authors = book?.authors.orEmpty(),
            narrators = book?.narrators.orEmpty(),
            audiobook = audiobook,
        )
        return ShowPage(model, rows, audiobook, cover, showContextUri(showId, book?.uri, audiobook))
    }

    /** One episode (or chapter) by raw Spotify id, for the episode page. */
    suspend fun getEpisode(episodeId: String): SongsModel? {
        if (!common.ready()) return null
        val uri = when {
            episodeId.startsWith("spotify:") -> episodeId
            episodeId.startsWith("chapter:") || episodeId.startsWith("episode:") -> "spotify:$episodeId"
            else -> "spotify:episode:$episodeId"
        }
        return apiCatching { common.episodeSong(common.api.podcasts.episode(uri)) }.getOrNull()
    }

    /**
     * Marks an episode finished, or not started. The page keeps this in its own
     * "markedasfinished" collection — the set behind its "Mark as finished" menu — so the
     * change follows the account like Spotify's own menu does.
     */
    suspend fun setEpisodePlayed(episodeUri: String, played: Boolean) {
        if (episodeUri.isBlank()) return
        MyspotiRuntime.spotify.raw.service(
            "CollectionPlatformAPI",
            if (played) "add" else "remove",
            JsonPrimitive(markedFinished),
            JsonArray(listOf(JsonPrimitive(episodeUri))),
        )
    }

    /** Raw uris the page has in its "markedasfinished" set (empty when it refuses). */
    suspend fun finishedEpisodes(): Set<String> {
        if (!common.ready()) return emptySet()
        // The page's get() throws on an empty set: that simply means nothing is marked.
        val raw = apiCatching {
            MyspotiRuntime.spotify.raw.service(
                "CollectionPlatformAPI",
                "get",
                JsonPrimitive(markedFinished),
            )
        }.getOrNull()
        return (raw as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .toSet()
    }

    /** "Your Episodes": saved podcast episodes. */
    suspend fun getSavedEpisodes(): List<SongsModel> {
        if (!common.ready()) return emptyList()
        return apiCatching {
            common.api.podcasts.savedEpisodes(limit = 100).items.map(common::episodeSong)
        }.getOrDefault(emptyList())
    }

    /** Release date of a show's newest episode (one episode asked for), "" when unknown. */
    suspend fun latestEpisodeDate(showId: String): String {
        if (!common.ready()) return ""
        return apiCatching {
            common.api.podcasts.episodes("spotify:show:$showId", 0, 1).items.firstOrNull()?.releaseDate.orEmpty()
        }.getOrDefault("")
    }
}
