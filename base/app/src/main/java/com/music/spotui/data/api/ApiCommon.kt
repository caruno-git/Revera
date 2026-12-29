package com.music.spotui.data.api

import android.content.Context
import androidx.core.text.HtmlCompat
import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.Episode
import app.myspoti.api.Image
import app.myspoti.api.LibraryItem
import app.myspoti.api.LocalFile
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.MyspotiApi
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.web.ThumbnailUrls
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.NoInternetConnection
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalFileMatch
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Songs per playlist page, pages asked for at once, and the most often a growing list is shown again. */
internal const val API_PLAYLIST_PAGE = 100
internal const val API_PLAYLIST_PARALLEL = 4
internal const val API_PLAYLIST_EMIT_MS = 350L

/** A Liked Songs list read in full is trusted this long: only its newest page is read again. */
internal const val API_LIKED_FULL_MS = 24 * 3_600_000L

/** Album pages kept on storage. */
internal const val API_ALBUM_PAGES_KEPT = 30

/**
 * Runs [block] capturing recoverable [Exception]s while always letting coroutine
 * [CancellationException]s propagate intact.
 */
internal inline fun <T> apiCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}

/**
 * Reads up to [maxBytes] from this stream. When [throwOnLimit] is true, exceeding [maxBytes]
 * throws [IOException]; otherwise reading stops cleanly at the cap.
 */
internal fun InputStream.readBoundedBytes(
    maxBytes: Int,
    throwOnLimit: Boolean = true,
    limitMessage: String = "Response exceeded $maxBytes bytes",
): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    var total = 0
    while (true) {
        val toRead = if (throwOnLimit) buf.size else minOf(buf.size, maxBytes - total)
        if (toRead <= 0) break
        val n = read(buf, 0, toRead)
        if (n < 0) break
        total += n
        if (throwOnLimit && total > maxBytes) throw IOException(limitMessage)
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/**
 * Shared readiness checks, ID helpers, and API-to-UI model mappers used across the
 * domain delegates behind [Api].
 */
internal class ApiCommon(
    val context: Context,
) {
    val api: MyspotiApi get() = MyspotiRuntime.api
    val ytmChosen: Boolean get() = YtmRuntime.chosen

    suspend fun catalogReady(uri: String): Boolean = NetworkStatus.awaitOnline() &&
        (if (uri.startsWith("ytmusic:")) YtmRuntime.account.refreshSignIn() else ready())

    fun stableId(key: String): Int = key.hashCode() and 0x7fffffff

    /** True once the Web Player is signed in and ready (waits up to 30 s at startup). */
    suspend fun ready(): Boolean =
        try {
            if (!NetworkStatus.awaitOnline()) false else
                NetworkStatus.read { withTimeoutOrNull(30_000) { api.ready.first { it } } != null }
        } catch (_: NoInternetConnection) {
            false
        }

    /**
     * For reads that go straight to Spotify over HTTP (search): ready as soon as a token is in hand,
     * the one kept from the last launch included, without waiting for the page to load.
     */
    suspend fun readyToRead(): Boolean =
        NetworkStatus.awaitOnline() && (api.ready.value || apiCatching { MyspotiRuntime.spotify.http.hasToken() }.getOrDefault(false) || ready())

    fun notSignedIn(): String = context.getString(
        when {
            !NetworkStatus.isOnline(context) -> R.string.no_internet_connection
            CatalogRuntime.signedIn() -> R.string.spotify_temporarily_unavailable
            else -> R.string.not_signed_in
        },
    )

    fun cover(images: List<Image>): String = images.best(300)?.url.orEmpty()
    fun big(images: List<Image>): String = images.best(640)?.url.orEmpty()

    /** The id the UI keys an item by: Spotify's bare id, or the whole uri of an item of another provider. */
    fun idOf(uri: String): String = if (uri.startsWith("spotify:")) uri.substringAfterLast(':') else uri

    fun songOf(t: Track): SongsModel {
        val id = t.uri.substringAfterLast(':')
        val singer = t.artists.joinToString(", ") { it.name }
        if (t.uri.startsWith("spotify:episode:") || t.uri.startsWith("spotify:chapter:")) {
            return SongsModel(
                id = stableId(t.uri.removePrefix("spotify:")),
                title = t.name.take(128),
                album = t.album?.name.orEmpty(),
                singer = singer,
                coverUri = cover(t.album?.images.orEmpty()),
                url = t.uri.removePrefix("spotify:"),
                explicit = t.explicit,
                durationMs = t.durationMs.toInt(),
                addedAt = t.addedAt.orEmpty(),
                playable = t.playable,
                rowUid = t.uid.orEmpty(),
            )
        }
        // A local file of the user's computer: the uri holds its tags, nothing else. Greyed out
        // until [LocalFileMatch] finds the same song on this device.
        if (LocalFile.isLocal(t.uri)) {
            return SongsModel(
                id = stableId("local:${t.uri}"),
                title = t.name.take(128),
                album = t.album?.name.orEmpty(),
                singer = singer,
                coverUri = "",
                url = t.uri,
                durationMs = t.durationMs.toInt(),
                addedAt = t.addedAt.orEmpty(),
                playable = false,
                rowUid = t.uid.orEmpty(),
            )
        }
        // A song of another provider (a search's, an album's of that provider): no Spotify id, so the actions that
        // need one are off; it plays once found on Spotify (SongPlayer.playSong).
        if (CatalogRuntime.isCatalogUri(t.uri)) {
            return SongsModel(
                id = stableId("catalog:${t.uri}"),
                title = t.name.take(128),
                album = t.album?.name.orEmpty(),
                singer = singer,
                coverUri = if (t.uri.startsWith("ytmusic:")) ThumbnailUrls.google(cover(t.album?.images.orEmpty()), 640) else cover(t.album?.images.orEmpty()),
                url = CatalogRuntime.PLAY_PREFIX + t.uri,
                explicit = t.explicit,
                durationMs = t.durationMs.toInt(),
                albumId = t.album?.uri.orEmpty(),
                artistIds = t.artists.map { it.uri },
                rowUid = t.uid.orEmpty(),
            )
        }
        return SongsModel(
            id = stableId("track:$id"),
            title = t.name.take(128),
            album = t.album?.name.orEmpty(),
            singer = singer,
            coverUri = cover(t.album?.images.orEmpty()),
            url = SongPlayer.buildSpotifyPlayQuery(id, t.name, singer),
            spotifyTrackId = id,
            explicit = t.explicit,
            durationMs = t.durationMs.toInt(),
            albumId = t.album?.uri?.substringAfterLast(':').orEmpty(),
            addedAt = t.addedAt.orEmpty(),
            playable = t.playable,
            artistIds = t.artists.map { it.uri.substringAfterLast(':') },
            rowUid = t.uid.orEmpty(),
        )
    }

    /** [songs] with the playlist's local files played from this device's own copy, when there is one. */
    suspend fun withDeviceFiles(songs: List<SongsModel>): List<SongsModel> {
        if (songs.none { it.url.startsWith(LocalFileMatch.SPOTIFY_PREFIX) }) return songs
        return LocalFileMatch.resolve(songs, LocalMusic.tracks(context))
    }

    fun episodeSong(e: Episode): SongsModel {
        val id = e.uri.substringAfterLast(':')
        val key = if (e.uri.startsWith("spotify:chapter:")) "chapter:$id" else "episode:$id"
        val show = e.show?.name ?: "Podcast"
        return SongsModel(
            id = stableId(key),
            title = e.name,
            album = show,
            singer = show,
            coverUri = cover(e.images).ifBlank { cover(e.show?.images.orEmpty()) },
            url = key,
            durationMs = e.durationMs.toInt(),
            // No spotifyTrackId on purpose: an episode is keyed by its "episode:<id>" url
            // everywhere (download, playback). "playable" is what the downloader refuses on.
            playable = e.playable,
            description = e.description.orEmpty(),
            releaseDate = e.releaseDate.orEmpty(),
            played = e.played,
            playedPositionMs = e.playedPositionMs,
            showId = e.show?.uri?.substringAfterLast(':').orEmpty(),
        )
    }

    fun albumOf(a: Album): AlbumsModel = AlbumsModel(
        spotifyId = idOf(a.uri),
        id = stableId("album:${a.uri}"),
        artists = a.artists.joinToString(", ") { it.name },
        coverUri = cover(a.images),
        name = a.name,
        time = a.releaseDate?.take(10).orEmpty(),
        type = a.type,
    )

    fun artistOf(a: Artist): ArtistsModel =
        ArtistsModel(name = a.name, coverUri = cover(a.images), id = idOf(a.uri))

    fun playlistEntry(p: Playlist): LibraryEntry = LibraryEntry(
        spotifyId = p.uri.substringAfterLast(':'),
        name = p.name,
        subtitle = context.getString(R.string.assisted_curation_search_playlist) + (p.owner?.let { " • $it" } ?: ""),
        coverUri = cover(p.images),
        isPlaylist = true,
    )

    fun homeItem(c: MediaCard): HomeItem? {
        val id = c.uri.substringAfterLast(':')
        val image = cover(c.images)
        return when (c.kind) {
            MediaKind.ALBUM -> HomeItem.Album(
                id = id,
                name = c.title,
                imageUrl = image,
                subtitle = c.subtitle ?: context.getString(R.string.album_type_album),
                artists = c.subtitle.orEmpty(),
            )
            MediaKind.ARTIST -> HomeItem.Artist(name = c.title, imageUrl = image, id = id)
            MediaKind.PLAYLIST -> HomeItem.Playlist(
                name = c.title,
                imageUrl = image,
                subtitle = c.subtitle?.let { context.getString(R.string.assisted_curation_search_playlist) + " • $it" }
                    ?: context.getString(R.string.assisted_curation_search_playlist),
                id = id,
            )
            MediaKind.SHOW, MediaKind.AUDIOBOOK -> HomeItem.Show(
                id = id,
                name = c.title,
                imageUrl = image,
                subtitle = c.subtitle.orEmpty(),
                isEpisode = false,
                uri = c.uri,
            )
            MediaKind.EPISODE, MediaKind.CHAPTER -> HomeItem.Show(
                id = id,
                name = c.title,
                imageUrl = image,
                subtitle = c.subtitle.orEmpty(),
                isEpisode = true,
                uri = c.uri,
            )
            MediaKind.COLLECTION -> HomeItem.Playlist(
                name = c.title,
                imageUrl = image.ifBlank { Api.LIKED_COVER },
                subtitle = context.getString(R.string.assisted_curation_search_playlist),
                id = Api.LIKED_SONGS_ID,
            )
            else -> null
        }
    }

    fun likedEntry(): LibraryEntry = LibraryEntry(
        spotifyId = Api.LIKED_SONGS_ID,
        name = context.getString(R.string.collection_liked_songs_title),
        subtitle = context.getString(R.string.assisted_curation_search_playlist),
        coverUri = Api.LIKED_COVER,
        isPlaylist = true,
    )

    fun entryOf(item: LibraryItem): LibraryEntry? = when (item.kind) {
        MediaKind.FOLDER -> LibraryEntry(
            spotifyId = item.uri,
            name = item.name,
            subtitle = context.getString(R.string.create_menu_item_folder_title) + " • " +
                context.resources.getQuantityString(
                    R.plurals.add_to_playlist_folder_subtitle_playlists_count,
                    item.count ?: 0,
                    (item.count ?: 0).toString(),
                ),
            coverUri = "",
            isPlaylist = false,
            folderUri = item.uri,
            childCount = item.count ?: 0,
            uri = item.uri,
            pinned = item.pinned,
            addedAt = item.addedAt.orEmpty(),
        )
        MediaKind.PLAYLIST -> LibraryEntry(
            spotifyId = item.uri.substringAfterLast(':'),
            name = item.name,
            subtitle = context.getString(R.string.assisted_curation_search_playlist) + (item.subtitle?.let { " • $it" } ?: ""),
            coverUri = cover(item.images),
            isPlaylist = true,
            uri = item.uri,
            pinned = item.pinned,
            addedAt = item.addedAt.orEmpty(),
            ownerUri = item.ownerUri.orEmpty(),
        )
        MediaKind.ALBUM -> LibraryEntry(
            spotifyId = item.uri.substringAfterLast(':'),
            name = item.name,
            subtitle = context.getString(R.string.album_type_album) + (item.subtitle?.let { " • $it" } ?: ""),
            coverUri = cover(item.images),
            isPlaylist = false,
            artists = item.subtitle.orEmpty(),
            uri = item.uri,
            pinned = item.pinned,
            addedAt = item.addedAt.orEmpty(),
        )
        MediaKind.COLLECTION -> if (item.uri == "spotify:collection:tracks") null
        else LibraryEntry(Api.EPISODES_ID, item.name, "Podcast", cover(item.images), isPlaylist = true)
        else -> null
    }

    fun dateLabel(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        return runCatching {
            val d = LocalDate.parse(iso.take(10))
            d.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))
        }.getOrDefault(iso.take(4))
    }

    fun durationLabel(totalMs: Long): String {
        val min = totalMs / 60000
        return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
    }

    /** Playlist descriptions come as HTML: keep the text and link labels. */
    fun stripHtml(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
    }
}
