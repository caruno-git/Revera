package com.music.spotui.data.api

import app.myspoti.api.Album
import app.myspoti.api.Track
import app.myspoti.engine.R
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.ProviderExtensions
import com.music.spotui.ui.components.mosaicCoverFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The songs of playlists read in full lately, by playlist uri (a few, small ones: a long list
 * stays on the network). Dropped by an edit made from the app, see [Api.invalidatePlaylist].
 */
internal object ApiPlaylistFresh {
    const val FRESH_MS = 5 * 60_000L
    const val MAX_TRACKS = 1_000
    private const val KEEP = 6
    private val map = object : LinkedHashMap<String, Pair<Long, List<SongsModel>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<SongsModel>>>) =
            size > KEEP
    }

    @Synchronized
    fun get(uri: String): List<SongsModel>? =
        map[uri]?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }?.second

    @Synchronized
    fun put(uri: String, songs: List<SongsModel>) {
        if (songs.isEmpty() || songs.size > MAX_TRACKS) map.remove(uri)
        else map[uri] = System.currentTimeMillis() to songs
    }

    @Synchronized
    fun drop(uri: String?) {
        if (uri == null) map.clear() else map.remove(uri)
    }
}

/**
 * Album pages and playlist pages, including parallel track paging, local file matching,
 * and fresh-playlist caching.
 */
internal class ApiPlaylist(
    private val common: ApiCommon,
) {
    /** The release date in full, then the label when no copyright line names it, then the copyright lines. */
    private fun albumFooter(album: Album): List<String> {
        val date = album.releaseDate?.takeIf { it.length >= 10 }?.let { iso ->
            runCatching {
                LocalDate.parse(iso.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
            }.getOrNull()
        }
        val label = album.label?.trim()?.takeIf { l ->
            l.isNotEmpty() && album.copyrights.none { it.contains(l, ignoreCase = true) }
        }
        return listOfNotNull(date, label?.let { common.context.getString(R.string.album_label, it) }) + album.copyrights
    }

    /**
     * An album as a page: the copy on storage (opened before) at once, then the album and its
     * songs from Spotify, and the artist's avatar a moment after in a second emit. Without
     * [stored] the copy on storage is left out (a sync that must see the album as it is now).
     */
    fun getAlbumPage(asked: String, stored: Boolean = true): Flow<Response<ContextPageModel>> = flow {
        emit(Response.Loading())
        // An album of another provider (a whole uri): its Spotify copy when Spotify has it, else its own page,
        // read from that provider and not kept on storage.
        val other = asked.contains(':')
        if (other && !common.catalogReady(asked)) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val albumId = if (asked.startsWith("ytmusic:")) {
            asked
        } else if (other) {
            apiCatching { CatalogRuntime.spotifyAlbumFor(asked) }.getOrNull() ?: asked
        } else {
            asked
        }
        val onSpotify = !albumId.contains(':')
        val uri = if (onSpotify) "spotify:album:$albumId" else albumId
        val catalog = if (uri.startsWith("ytmusic:")) YtmRuntime.account.metadata else common.api.catalog
        val saved = if (stored && onSpotify) {
            withContext(Dispatchers.IO) { ScreenCache.albumPage(albumId).read() }
        } else {
            null
        }
        if (saved != null) {
            SongPlayer.registerContext(saved.tracks.map { it.url }, uri)
            emit(Response.Success(saved))
        }
        if (!common.catalogReady(uri)) {
            if (saved == null) emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val (album, tracks) = apiCatching {
            coroutineScope {
                val a = async { catalog.album(uri) }
                val t = async {
                    val out = ArrayList<Track>()
                    var offset = 0
                    while (true) {
                        val p = catalog.albumTracks(uri, offset, 50)
                        out += p.items
                        offset = p.nextOffset ?: break
                    }
                    out
                }
                a.await() to t.await()
            }
        }.getOrElse {
            if (saved == null) emit(Response.Error(common.context.getString(R.string.album_not_found)))
            return@flow
        }
        val songs = tracks.map {
            common.songOf(it).copy(album = album.name, coverUri = common.cover(album.images), albumId = albumId)
        }
        SongPlayer.registerContext(songs.map { it.url }, uri)
        val type = common.context.getString(
            when (album.type) {
                "SINGLE" -> R.string.album_type_single
                "EP" -> R.string.album_type_ep
                "COMPILATION" -> R.string.album_type_compilation
                else -> R.string.album_type_album
            },
        )
        val firstArtist = album.artists.firstOrNull()
        val page = ContextPageModel(
            uri = uri,
            type = "album",
            name = album.name,
            coverUri = common.big(album.images),
            ownerName = album.artists.joinToString(", ") { it.name },
            // The avatar of the copy on storage (same artist) until the new one is known.
            ownerAvatar = saved?.takeIf { it.ownerUri == firstArtist?.uri.orEmpty() }?.ownerAvatar.orEmpty(),
            ownerUri = firstArtist?.uri.orEmpty(),
            metaLine = listOf(type, common.dateLabel(album.releaseDate)).filter { it.isNotBlank() }.joinToString(" • "),
            explicit = songs.any { it.explicit },
            tracks = songs,
            footer = albumFooter(album),
        )
        // Written before the first emit: a collector that only wants the first page stops the flow there.
        if (onSpotify) {
            ScreenCache.albumPage(albumId).write(page)
            ScreenCache.pruneAlbumPages(API_ALBUM_PAGES_KEPT)
        }
        emit(Response.Success(page))
        val avatar = firstArtist?.let { apiCatching { catalog.artist(it.uri) }.getOrNull() }
            ?.images?.let(common::cover).orEmpty()
        if (avatar.isNotBlank() && avatar != page.ownerAvatar) {
            val withAvatar = page.copy(ownerAvatar = avatar)
            if (onSpotify) ScreenCache.albumPage(albumId).write(withAvatar)
            emit(Response.Success(withAvatar))
        }
    }

    /**
     * A playlist as a page. Its details are always asked for; its songs are kept in memory for
     * [ApiPlaylistFresh.FRESH_MS] after a full read and reused when the playlist still has as many
     * songs, so reopening it does not read every page again. An edit made here drops them
     * ([Api.invalidatePlaylist]); [force] (a reload) reads everything.
     */
    fun getPlaylistPage(playlistId: String, force: Boolean = false): Flow<Response<ContextPageModel>> = flow {
        ProviderExtensions.byUri(playlistId)?.let { info ->
            ProviderExtensions.contextFlow(info, "playlist", playlistId, "playlist").collect { emit(it) }
            return@flow
        }
        if (playlistId.startsWith("ytmusic:playlist:")) {
            YtmScreens.playlist(playlistId).collect { emit(it) }
            return@flow
        }
        emit(Response.Loading())
        if (!common.ready()) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val uri = "spotify:playlist:$playlistId"
        val fresh = if (force) null else ApiPlaylistFresh.get(uri)
        // The first songs are asked for together with the playlist's details, not after them.
        val flowScope = CoroutineScope(currentCoroutineContext())
        fun startFirstPage() = flowScope.async(Dispatchers.IO) {
            apiCatching { common.api.playlists.tracks(uri, 0, API_PLAYLIST_PAGE) }
        }
        var firstPage = if (fresh == null) startFirstPage() else null
        val pl = try {
            common.api.playlists.playlist(uri)
        } catch (e: CancellationException) {
            firstPage?.cancel()
            throw e
        } catch (_: Exception) {
            firstPage?.cancel()
            emit(Response.Error(common.context.getString(R.string.playlist_not_found)))
            return@flow
        }
        if (fresh != null && fresh.size != pl.trackCount) firstPage = startFirstPage()
        val saves = pl.followers?.takeIf { it > 0 }?.let {
            common.context.resources.getQuantityString(
                R.plurals.profile_list_item_saves_count,
                it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                it,
            )
        }.orEmpty()
        val header = ContextPageModel(
            uri = uri,
            type = "playlist",
            name = pl.name,
            coverUri = common.big(pl.images),
            description = common.stripHtml(pl.description),
            ownerName = pl.owner.orEmpty(),
            ownerAvatar = common.cover(pl.ownerImages),
            ownerUri = pl.ownerUri.orEmpty(),
            metaLine = saves,
            isBlend = pl.isBlend,
            canLeave = pl.canLeave,
        )
        // The first page gives the total: the rest is asked for API_PLAYLIST_PARALLEL pages at a time
        // and shown in order as it lands, at most every API_PLAYLIST_EMIT_MS. One page after the
        // other, each followed by the whole list shown and registered again, a 6000-song
        // playlist took about two minutes (tester report).
        val songs = ArrayList<SongsModel>()
        var failed = false
        fun publish(done: Boolean): Response<ContextPageModel> {
            SongPlayer.registerContext(songs.map { it.url }, uri)
            // Kept before the emit: a collector that stops at the complete page ends the flow there.
            if (done && !failed) ApiPlaylistFresh.put(uri, songs.toList())
            val total = songs.sumOf { it.durationMs.toLong() }
            // The song count rides along with the duration ("1 h 2 min / 12 songs") so the two
            // numbers that grow together as pages arrive stay next to each other.
            val durationAndCount = if (songs.isNotEmpty()) {
                val count = common.context.resources.getQuantityString(
                    R.plurals.liked_songs_header_metadata_text,
                    songs.size,
                    songs.size,
                )
                if (total > 0) "${common.durationLabel(total)} / $count" else count
            } else {
                ""
            }
            val meta = listOf(saves, durationAndCount).filter { it.isNotBlank() }.joinToString(" • ")
            // A playlist without a cover of its own shows the mosaic of its songs' albums, as in the official app.
            val cover = header.coverUri.ifBlank { mosaicCoverFor(songs.take(200).map { it.coverUri }) }
            return Response.Success(
                header.copy(coverUri = cover, metaLine = meta, tracks = songs.toList(), complete = done),
            )
        }
        val pendingFirstPage = firstPage
        if (pendingFirstPage == null) {
            if (fresh != null) {
                songs += fresh
                emit(publish(done = true))
            }
            return@flow
        }
        val first = pendingFirstPage.await().getOrElse { failed = true; null }
        if (first != null) {
            songs += common.withDeviceFiles(first.items.map(common::songOf))
            val offsets = generateSequence(first.nextOffset) {
                (it + API_PLAYLIST_PAGE).takeIf { n -> n < first.total }
            }.toList()
            emit(publish(done = offsets.isEmpty()))
            if (offsets.isNotEmpty()) {
                val gate = Semaphore(API_PLAYLIST_PARALLEL)
                coroutineScope {
                    val jobs = offsets.map { o ->
                        async(Dispatchers.IO) {
                            gate.withPermit {
                                apiCatching { common.api.playlists.tracks(uri, o, API_PLAYLIST_PAGE) }.getOrNull()
                            }
                        }
                    }
                    var lastEmit = System.currentTimeMillis()
                    for ((i, job) in jobs.withIndex()) {
                        val page = job.await()
                        if (page == null) {
                            failed = true
                            jobs.drop(i + 1).forEach { it.cancel() }
                            break
                        }
                        songs += common.withDeviceFiles(page.items.map(common::songOf))
                        val last = i == jobs.lastIndex
                        if (last || System.currentTimeMillis() - lastEmit >= API_PLAYLIST_EMIT_MS) {
                            emit(publish(done = last))
                            lastEmit = System.currentTimeMillis()
                        }
                    }
                }
                // A page that failed: what came before it stays, marked complete so nothing waits.
                if (failed && songs.isNotEmpty()) emit(publish(done = true))
            }
        }
        if (failed && songs.isEmpty()) {
            emit(Response.Error(common.context.getString(R.string.couldnt_load, pl.name)))
        }
    }
}
