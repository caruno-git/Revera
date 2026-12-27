package com.music.spotui.di

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import android.util.Log
import app.myspoti.api.MediaKind
import app.myspoti.api.best
import app.myspoti.api.groupRecents
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Features
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** Builds the Android Auto browse hierarchy, tabs, downloads view, and MediaItem descriptions. */
internal object AutoBrowserTree {
    /**
     * The most one folder lists. A library of thousands of liked songs, each with a cover the car
     * fetches through [ArtworkProvider] (a binder thread held per image), is what froze Android
     * Auto's screen; the car shows no more than a page of a list while driving anyway.
     */
    private const val MAX_ITEMS = 300
    private const val HOME_RECENTS = 8
    private const val HOME_SHELVES = 6
    private const val HOME_PER_SHELF = 10

    private const val STYLE_LIST = 1
    private const val STYLE_GRID = 2
    private const val KEY_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
    private const val KEY_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
    private const val KEY_GROUP = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
    private const val LIKED_COVER_URL = "https://misc.scdn.co/liked-songs/liked-songs-640.png"

    /**
     * Browse for [parentId]. The tabs, the Library list and the Downloads answer at once (no
     * session, no network); every other node needs the session, and waits for it instead of
     * returning an empty list, which Android Auto keeps until it unsubscribes.
     */
    suspend fun children(context: Context, parentId: String): List<MediaItem> {
        when {
            parentId == AutoBrowser.ROOT -> return listOfNotNull(
                tab(context, "home", R.string.aa_home, "aa_ic_home", STYLE_GRID),
                tab(context, "library", R.string.aa_library, "aa_ic_library", STYLE_LIST),
                if (Features.PODCASTS) tab(context, "podcasts", R.string.recents_filter_podcasts, "aa_ic_podcasts", STYLE_LIST) else null,
                tab(context, "downloads", R.string.aa_downloads, "aa_ic_downloads", STYLE_LIST),
            )
            parentId == "library" -> return libraryTab(context)
            parentId == "downloads" -> return downloadsTab(context)
            parentId == "dsongs" -> return downloadedSongs("")
            parentId.startsWith("dl:") -> return downloadedSongs(parentId.removePrefix("dl:"))
        }
        // No connection: a downloaded list opens from its files, the web page is not needed.
        if (!OfflineStore.isOnline(context)) offlineContext(parentId)?.let { return it }
        if (!AutoBrowserPages.awaitPlayer()) throw AudioNotReady("browse $parentId")
        return when {
            parentId == "home" -> homeTab(context)
            parentId == "playlists" || parentId == "albums" -> {
                val wantPlaylists = parentId == "playlists"
                val entries = (AutoBrowserPages.firstResult { Graph.api.getLibrary() } ?: emptyList())
                    .filter { it.isPlaylist == wantPlaylists && it.spotifyId != Api.HomeCache.LIKED_SONGS_ID }
                entries.take(MAX_ITEMS).map { e ->
                    browsable(if (wantPlaylists) "pl:${e.spotifyId}" else "al:${e.spotifyId}", e.name, art(e.coverUri), subtitle = e.subtitle)
                }
            }
            parentId == "artists" -> Graph.api.getFollowedArtists().filter { it.id.isNotBlank() }.take(MAX_ITEMS).map { a ->
                browsable("ar:${a.id}|${a.name}", a.name, art(a.coverUri))
            }
            parentId == "podcasts" -> podcastsTab(context)
            parentId == "newep" -> Graph.api.getNewEpisodes().take(MAX_ITEMS).map { playable("", it) }
            parentId.startsWith("sh:") -> showEpisodes(parentId.removePrefix("sh:"))
            parentId == "liked" || parentId.startsWith("pl:") || parentId.startsWith("al:") ->
                tracksOf(context, AutoBrowserPages.contextPage(parentId))
            parentId.startsWith("ar:") -> artistNode(context, parentId.removePrefix("ar:"))
            else -> emptyList()
        }
    }

    private suspend fun artistNode(context: Context, payload: String): List<MediaItem> {
        val (id, name) = payload.split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val overview = AutoBrowserPages.firstResult { Graph.api.getArtistOverview(name, id) } ?: return emptyList()
        val songs = context.getString(R.string.aa_songs)
        val albums = context.getString(R.string.aa_albums)
        return listOf(radioItem(context, "spotify:artist:$id", "", name)) +
            overview.topTracks.map { playable("spotify:artist:$id", it.song, songs) } +
            overview.popularReleases.filter { it.spotifyId.isNotBlank() }.take(12).map {
                browsable("al:${it.spotifyId}", it.name, art(it.coverUri), subtitle = it.year, group = albums)
            }
    }

    private fun tab(context: Context, id: String, title: Int, icon: String, style: Int): MediaItem {
        val d = MediaDescriptionCompat.Builder().setMediaId(id).setTitle(context.getString(title))
            .setIconUri(resource(context, icon))
            .setExtras(hints(style, null)).build()
        return MediaItem(d, MediaItem.FLAG_BROWSABLE)
    }

    private fun libraryTab(context: Context): List<MediaItem> = listOf(
        browsable("liked", context.getString(R.string.collection_liked_songs_title), resource(context, "aa_ic_liked"), grid = false),
        browsable("playlists", context.getString(R.string.aa_playlists), resource(context, "aa_ic_playlists"), grid = false),
        browsable("albums", context.getString(R.string.aa_albums), resource(context, "aa_ic_albums"), grid = false),
        browsable("artists", context.getString(R.string.aa_artists), resource(context, "aa_ic_artists"), grid = false),
    )

    private suspend fun podcastsTab(context: Context): List<MediaItem> {
        val entries = Graph.api.followedShows().getOrElse { throw AudioNotReady("podcasts: ${it.message}") }
        val shows = context.getString(R.string.recents_filter_podcasts)
        val showPrefix = Api.SHOW_PREFIX
        return entries.take(MAX_ITEMS).mapNotNull { e ->
            when {
                e.spotifyId == Api.NEW_EPISODES_ID ->
                    browsable("newep", e.name, art(e.coverUri), subtitle = e.subtitle, grid = false)
                e.spotifyId.startsWith(showPrefix) ->
                    browsable("sh:" + e.spotifyId.removePrefix(showPrefix), e.name, art(e.coverUri), subtitle = e.subtitle, grid = false, group = shows)
                else -> null
            }
        }
    }

    private suspend fun showEpisodes(showId: String): List<MediaItem> {
        val episodes = AutoBrowserPages.firstResult { Graph.api.getShowEpisodes(showId) }.orEmpty()
        if (episodes.isEmpty()) return emptyList()
        val page = ContextPageModel(
            uri = "spotify:show:$showId",
            type = AutoBrowserPages.SHOW,
            name = episodes.first().album,
            coverUri = episodes.first().coverUri,
            tracks = episodes.take(MAX_ITEMS),
        )
        AutoBrowserPages.put(page)
        return page.tracks.map { playable(page.uri, it) }
    }

    private suspend fun homeTab(context: Context): List<MediaItem> = coroutineScope {
        val recents = async {
            try {
                recentItems(context)
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                Log.w("Myspoti", "auto home recents failed: ${ex.javaClass.simpleName}")
                emptyList()
            }
        }
        val feed = async {
            try {
                AutoBrowserPages.firstResult { Graph.api.getHomeFeed() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                Log.w("Myspoti", "auto home feed failed: ${ex.javaClass.simpleName}")
                null
            }
        }
        val out = ArrayList<MediaItem>(recents.await())
        feed.await()?.sections?.take(HOME_SHELVES)?.forEach { section ->
            val title = section.title.ifBlank { context.getString(R.string.aa_home) }
            section.items.mapNotNull { homeItem(it, title) }.take(HOME_PER_SHELF).let(out::addAll)
        }
        out
    }

    private fun homeItem(item: HomeItem, group: String): MediaItem? = when (item) {
        is HomeItem.Playlist -> {
            val isLiked = item.id == Api.HomeCache.LIKED_SONGS_ID
            val icon = if (isLiked) likedIcon(item.imageUrl) else art(item.imageUrl)
            browsable(if (isLiked) "liked" else "pl:${item.id}", item.name, icon, group = group)
                .takeIf { item.id.isNotBlank() }
        }
        is HomeItem.Album ->
            browsable("al:${item.id}", item.name, art(item.imageUrl), subtitle = item.artists, group = group)
                .takeIf { item.id.isNotBlank() }
        is HomeItem.Artist ->
            browsable("ar:${item.id}|${item.name}", item.name, art(item.imageUrl), group = group)
                .takeIf { item.id.isNotBlank() }
        else -> null
    }

    private suspend fun recentItems(context: Context): List<MediaItem> {
        val entries = withTimeoutOrNull(AutoBrowserPages.TIMEOUT_MS) {
            MyspotiRuntime.api.recents.recentEntries(0, 50).items
        } ?: return emptyList()
        val title = context.getString(R.string.aa_recent)
        val seen = HashSet<String>()
        return groupRecents(entries).flatMap { it.groups }.filter { it.music }.mapNotNull { g ->
            val c = g.context
            val id = c.uri.substringAfterLast(':')
            val mediaId = when {
                c.kind == MediaKind.PLAYLIST -> "pl:$id"
                c.kind == MediaKind.ALBUM -> "al:$id"
                c.kind == MediaKind.ARTIST -> "ar:$id|${c.title}"
                c.kind == MediaKind.COLLECTION && c.uri == AutoBrowserPages.LIKED_URI -> "liked"
                else -> return@mapNotNull null
            }
            if (id.isBlank() || !seen.add(mediaId)) return@mapNotNull null
            val icon = if (mediaId == "liked") likedIcon(c.images.best(300)?.url, context) else art(c.images.best(300)?.url)
            browsable(mediaId, c.title, icon, subtitle = c.subtitle.orEmpty(), group = title)
        }.take(HOME_RECENTS)
    }

    private fun downloadsTab(context: Context): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val songs = OfflineStore.list()
        if (songs.isNotEmpty()) {
            out += browsable(
                "dsongs",
                context.getString(R.string.aa_downloaded_songs),
                ArtworkProvider.uriForDownloaded(songs.first()),
                subtitle = songs.size.toString(),
                grid = false,
            )
        }
        val lists = context.getString(R.string.aa_downloaded_lists)
        OfflineCollections.collections.values.sortedBy { it.name.lowercase() }.take(MAX_ITEMS).forEach { c ->
            val first = c.trackIds.firstNotNullOfOrNull { OfflineStore.tracks[it] }
            out += browsable("dl:${c.uri}", c.name, first?.let(ArtworkProvider::uriForDownloaded), group = lists)
        }
        return out
    }

    private fun downloadedSongs(listUri: String): List<MediaItem> =
        downloadedIds(listUri).take(MAX_ITEMS).mapNotNull { OfflineStore.tracks[it] }.map { t ->
            val d = MediaDescriptionCompat.Builder().setMediaId("d|$listUri|${t.trackId}")
                .setTitle(t.title).setSubtitle(t.artist).setIconUri(ArtworkProvider.uriForDownloaded(t))
                .setExtras(hints(STYLE_LIST, null)).build()
            MediaItem(d, MediaItem.FLAG_PLAYABLE)
        }

    /** Track ids of the downloaded songs of a list in its order, or of every download (newest first). */
    fun downloadedIds(listUri: String): List<String> {
        if (listUri.isBlank()) return OfflineStore.list().map { it.trackId }
        val c = OfflineCollections.collections[listUri] ?: return emptyList()
        val ordered = OfflineCollections.offlinePage(listUri)?.tracks
            ?.map { it.spotifyTrackId.ifBlank { it.url } }.orEmpty()
        return (ordered + c.trackIds).distinct().filter(OfflineStore::isDownloaded)
    }

    private fun offlineContext(parentId: String): List<MediaItem>? {
        val uri = when {
            parentId == "liked" -> AutoBrowserPages.LIKED_URI
            parentId.startsWith("pl:") -> "spotify:playlist:${parentId.removePrefix("pl:")}"
            parentId.startsWith("al:") -> "spotify:album:${parentId.removePrefix("al:")}"
            else -> return null
        }
        if (!OfflineCollections.isDownloaded(uri)) return null
        return downloadedSongs(uri)
    }

    private fun shuffleItem(context: Context, page: ContextPageModel): MediaItem {
        val icon = if (context.resources.getIdentifier("msp_ic_shuffle", "drawable", context.packageName) != 0) {
            "msp_ic_shuffle"
        } else {
            "aa_ic_playlists"
        }
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId("shuf|" + page.uri + "|" + page.tracks.first().url)
            .setTitle("Shuffle")
            .setSubtitle(page.name)
            .setIconUri(resource(context, icon))
            .build()
        return MediaItem(desc, MediaItem.FLAG_PLAYABLE)
    }

    private fun tracksOf(context: Context, page: ContextPageModel?): List<MediaItem> {
        page ?: return emptyList()
        AutoBrowserPages.put(page)
        val first = page.tracks.firstOrNull()
        val songs = context.getString(R.string.aa_songs)
        val shuf = if (first != null && page.tracks.size > 1) listOf(shuffleItem(context, page)) else emptyList()
        val radio = if (first == null) {
            emptyList()
        } else {
            listOf(radioItem(context, page.uri.takeIf { page.type != "liked" } ?: first.url, first.url, page.name))
        }
        return shuf + radio + page.tracks.take(MAX_ITEMS).map { playable(page.uri, it, songs) }
    }

    fun likedIcon(url: String?, context: Context = Graph.app): Uri? =
        art(url?.takeIf { it.isNotBlank() } ?: LIKED_COVER_URL) ?: resource(context, "aa_ic_liked")

    fun art(url: String?): Uri? = ArtworkProvider.uriFor(url)

    fun resource(context: Context, name: String): Uri =
        Uri.parse("android.resource://${context.packageName}/drawable/$name")

    fun hints(style: Int, group: String?): Bundle = Bundle().apply {
        putInt(KEY_BROWSABLE, style)
        putInt(KEY_PLAYABLE, STYLE_LIST)
        if (group != null) putString(KEY_GROUP, group)
    }

    fun browsable(
        id: String,
        title: String,
        icon: Uri?,
        subtitle: String = "",
        grid: Boolean = true,
        group: String? = null,
    ): MediaItem {
        val d = MediaDescriptionCompat.Builder().setMediaId(id).setTitle(title).setSubtitle(subtitle)
            .setIconUri(icon).setExtras(hints(if (grid) STYLE_GRID else STYLE_LIST, group)).build()
        return MediaItem(d, MediaItem.FLAG_BROWSABLE)
    }

    fun playable(contextUri: String, s: SongsModel, group: String? = null): MediaItem {
        val d = MediaDescriptionCompat.Builder().setMediaId("t|$contextUri|${s.url}")
            .setTitle(s.title).setSubtitle(s.singer).setIconUri(art(s.coverUri))
            .setExtras(hints(STYLE_LIST, group)).build()
        return MediaItem(d, MediaItem.FLAG_PLAYABLE)
    }

    fun radioItem(context: Context, seed: String, fallbackSong: String, name: String): MediaItem {
        val d = MediaDescriptionCompat.Builder().setMediaId("radio|$seed|$fallbackSong")
            .setTitle(context.getString(R.string.aa_start_radio)).setSubtitle(name)
            .setIconUri(resource(context, "aa_ic_radio")).setExtras(hints(STYLE_LIST, null)).build()
        return MediaItem(d, MediaItem.FLAG_PLAYABLE)
    }
}
