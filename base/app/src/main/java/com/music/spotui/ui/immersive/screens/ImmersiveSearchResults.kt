/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/SearchScreen.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.myspoti.api.MediaCard
import app.myspoti.engine.R
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Surface
import com.music.spotui.data.api.Features
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.PodcastModel
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.RecentItem
import com.music.spotui.data.preferences.toSong
import com.music.spotui.extensions.ExtensionBlocks
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveButton
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveListRow
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveMoreButton
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersiveSongListSkeleton
import com.music.spotui.ui.screens.SearchFilter
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** The recent searches: a heading with "Clear", then a row per item opened. */
internal fun LazyListScope.recentSearches(
    recents: List<RecentItem>,
    onOpen: (RecentItem) -> Unit,
    onRemove: (RecentItem) -> Unit,
    onClear: () -> Unit,
) {
    item(key = "recent:header") {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.assisted_curation_search_search_history_title),
                style = Immersive.Title,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.chat_content_picker_clear_recent_searches),
                style = Immersive.Subhead.copy(color = Immersive.Accent, fontWeight = FontWeight.Medium),
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClear)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
    items(recents.size, key = { "recent:${recents[it].type}:${recents[it].key}" }) { i ->
        val item = recents[i]
        val subtitle = when (item.type) {
            "song" -> stringResource(R.string.assisted_curation_search_song) + " • ${item.singer}"
            "artist" -> stringResource(R.string.artist_subtitle)
            "album" -> stringResource(R.string.album) + " • ${item.singer}"
            "show" -> stringResource(R.string.album_type_podcast) + (if (item.singer.isNotBlank()) " • ${item.singer}" else "")
            "playlist" -> stringResource(R.string.assisted_curation_search_playlist) + (if (item.singer.isNotBlank()) " • ${item.singer}" else "")
            else -> ""
        }
        val row: @Composable () -> Unit = {
            ImmersiveListRow(
                title = item.name,
                subtitle = subtitle,
                imageUrl = item.image,
                round = item.type == "artist",
                onClick = { onOpen(item) },
                trailing = {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.aligned_curation_first_save_default_row_remove_action_description),
                        tint = Immersive.TextSecondary,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { onRemove(item) }
                            .padding(6.dp),
                    )
                },
            )
        }
        // A recent song slides into the queue like a result does.
        val song = item.toSong()
        if (song != null) ImmersiveSwipeToQueue(song, row) else row()
    }
}

/** What the engine would complete the half-typed query to: tap to search it. */
@Composable
internal fun SuggestionRow(term: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = Immersive.TextSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(text = term, style = Immersive.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The results for the typed query: with Top, the top result then a section per kind; with one
 * kind picked, that kind's rows alone. Loading, nothing found and a failure each say what they
 * are (never an empty page).
 */
internal fun LazyListScope.searchResults(
    data: SearchResults,
    filter: SearchFilter,
    profiles: List<MediaCard>,
    text: String,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    currentSongId: Int,
    playing: Boolean,
    onSong: (SongsModel) -> Unit,
    onSongMore: (SongsModel) -> Unit,
    onArtist: (ArtistsModel) -> Unit,
    onAlbum: (AlbumsModel) -> Unit,
    onPlaylist: (LibraryEntry) -> Unit,
    onShow: (PodcastModel) -> Unit,
    onProfile: (MediaCard) -> Unit,
) {
    val top = filter == SearchFilter.Top
    val songs = if (top || filter == SearchFilter.Songs) data.songs else emptyList()
    val artists = if (top || filter == SearchFilter.Artists) data.artists else emptyList()
    val albums = if (top || filter == SearchFilter.Albums) data.albums else emptyList()
    val playlists = if (top || filter == SearchFilter.Playlists) data.playlists else emptyList()
    val podcasts = Features.PODCASTS && (top || filter == SearchFilter.Podcasts)
    val shows = if (podcasts) data.shows else emptyList()
    val episodes = if (podcasts) data.episodes else emptyList()
    val sectioned = top

    if (filter != SearchFilter.Profiles &&
        songs.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty() && shows.isEmpty() && episodes.isEmpty()
    ) {
        when {
            loading -> immersiveSongListSkeleton(keyPrefix = "skeleton:search")
            failed -> item(key = "search:failed") {
                ImmersiveMessageState(
                    message = stringResource(R.string.search_failed),
                    actionLabel = stringResource(R.string.home_retry),
                    onAction = onRetry,
                )
            }
            else -> item(key = "search:empty") {
                ImmersiveMessageState(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, text.trim()))
            }
        }
        return
    }

    if (filter == SearchFilter.Profiles) {
        items(profiles.size, key = { "profile:${profiles[it].uri}" }) { i ->
            val card = profiles[i]
            ImmersiveListRow(
                title = card.title,
                subtitle = stringResource(R.string.recently_played_user_profile),
                imageUrl = card.images.firstOrNull()?.url,
                round = true,
                onClick = { onProfile(card) },
            )
        }
        return
    }

    // The All response carries its best song as a promoted card.
    if (top && songs.isNotEmpty()) {
        item(key = "search:top-result") {
            TopResultCard(
                song = songs.first(),
                onPlay = { onSong(songs.first()) },
                onMore = { onSongMore(songs.first()) },
            )
        }
    }
    fun title(res: Int): @Composable () -> String = { stringResource(res) }
    section("songs", sectioned, title(R.string.assisted_curation_search_filter_songs), songs.size) { range ->
        items(range.count(), key = { "song:${songs[range.first + it].id}:${range.first + it}" }) { n ->
            val song = songs[range.first + n]
            SongResultRow(song, currentSongId, playing, onClick = { onSong(song) }, onMore = { onSongMore(song) })
            if (n < range.count() - 1) ImmersiveRowDivider(ImmersiveRowDividerInset)
        }
    }
    section("artists", sectioned, title(R.string.assisted_curation_search_filter_artists), artists.size) { range ->
        items(range.count(), key = { "artist:${artists[range.first + it].id}:${range.first + it}" }) { n ->
            val artist = artists[range.first + n]
            ImmersiveListRow(
                title = artist.name,
                subtitle = stringResource(R.string.artist_subtitle),
                imageUrl = artist.coverUri,
                round = true,
                onClick = { onArtist(artist) },
            )
            if (n < range.count() - 1) ImmersiveRowDivider(ImmersiveRowDividerInset)
        }
    }
    section("albums", sectioned, title(R.string.assisted_curation_search_filter_albums), albums.size) { range ->
        items(range.count(), key = { "album:${albums[range.first + it].spotifyId}:${range.first + it}" }) { n ->
            val album = albums[range.first + n]
            ImmersiveListRow(
                title = album.name,
                subtitle = stringResource(R.string.album) + " • ${album.artists}",
                imageUrl = album.coverUri,
                round = false,
                onClick = { onAlbum(album) },
            )
            if (n < range.count() - 1) ImmersiveRowDivider(ImmersiveRowDividerInset)
        }
    }
    section("playlists", sectioned, title(R.string.assisted_curation_search_filter_playlists), playlists.size) { range ->
        items(range.count(), key = { "playlist:${playlists[range.first + it].spotifyId}:${range.first + it}" }) { n ->
            val playlist = playlists[range.first + n]
            ImmersiveListRow(
                title = playlist.name,
                subtitle = stringResource(R.string.assisted_curation_search_playlist) +
                    (if (playlist.subtitle.isNotBlank()) " • ${playlist.subtitle}" else ""),
                imageUrl = playlist.coverUri,
                round = false,
                onClick = { onPlaylist(playlist) },
            )
            if (n < range.count() - 1) ImmersiveRowDivider(ImmersiveRowDividerInset)
        }
    }
    // Podcasts: shows (open their page) then individual episodes (play).
    section("shows", sectioned, title(R.string.assisted_curation_search_filter_podcasts), shows.size) { range ->
        items(range.count(), key = { "show:${shows[range.first + it].id}:${range.first + it}" }) { n ->
            val show = shows[range.first + n]
            ImmersiveListRow(
                title = show.name,
                subtitle = stringResource(R.string.album_type_podcast) + (if (show.publisher.isNotBlank()) " • ${show.publisher}" else ""),
                imageUrl = show.coverUri,
                round = false,
                onClick = { onShow(show) },
            )
            if (n < range.count() - 1) ImmersiveRowDivider(ImmersiveRowDividerInset)
        }
    }
    section("episodes", sectioned, title(R.string.assisted_curation_search_filter_episodes), episodes.size) { range ->
        items(range.count(), key = { "episode:${episodes[range.first + it].id}:${range.first + it}" }) { n ->
            val ep = episodes[range.first + n]
            SongResultRow(ep, currentSongId, playing, onClick = { onSong(ep) }, onMore = { onSongMore(ep) })
            if (n < range.count() - 1) ImmersiveRowDivider(ImmersiveRowDividerInset)
        }
    }
    // What extensions add for this search (search.provide), under Spotify's results.
    if (filter != SearchFilter.Profiles && text.isNotBlank()) item(key = "search:extensions") {
        ExtensionBlocks(
            Hook.SEARCH,
            Surface.SEARCH,
            buildJsonObject { put("query", JsonPrimitive(text.trim())) }.toString(),
            delayMs = 400,
        )
    }
}

/** A section's heading (when the page is sectioned) and its rows; nothing when it has none. */
private fun LazyListScope.section(
    id: String,
    titled: Boolean,
    title: @Composable () -> String,
    count: Int,
    rows: LazyListScope.(IntRange) -> Unit,
) {
    if (count == 0) return
    if (titled) item(key = "section:$id") { SectionHeader(title()) }
    rows(0 until count)
}

/** A song hit: the shared song row, swipe-to-queue as in the Classic list. */
@Composable
private fun SongResultRow(
    song: SongsModel,
    currentSongId: Int,
    playing: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit,
) {
    val current = song.id == currentSongId
    ImmersiveSwipeToQueue(song) {
        ImmersiveSongRow(
            song = song,
            playing = current && playing,
            current = current,
            onClick = onClick,
            onMore = onMore,
            modifier = Modifier.background(Immersive.Page),
            showAlbum = true,
        )
    }
}

/** The best song for the query, promoted: a big cover, the title, and Play / more. */
@Composable
private fun TopResultCard(song: SongsModel, onPlay: () -> Unit, onMore: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter)
            .padding(top = 18.dp, bottom = 8.dp),
    ) {
        Text(text = stringResource(R.string.immersive_screens_top_result), style = Immersive.Title)
        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.immersiveClickable(onClick = onPlay, onLongClick = onMore),
        ) {
            ImmersiveCover(song.coverUri, Modifier.size(72.dp), Immersive.CoverMedium)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(text = song.title, style = Immersive.Headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(text = song.singer, style = Immersive.Subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ImmersiveMoreButton(onClick = onMore, tint = Immersive.Text, iconSize = 24.dp)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ImmersiveButton(
                text = stringResource(R.string.immersive_shell_play),
                onClick = onPlay,
                icon = Icons.Rounded.PlayArrow,
            )
        }
    }
}
