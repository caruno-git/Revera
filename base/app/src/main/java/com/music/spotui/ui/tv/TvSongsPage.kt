/*
 * Adapted from Apple Music TV (https://github.com/JObersi10/apple-music-tv), GPL-3.0,
 * android/app/src/main/java/com/applemusicktv/ui/screens/PlaylistDetailScreen.kt at 7e5c594.
 * Modified for Myspoti, 2026-11.
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
package com.music.spotui.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.engine.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.delay

/** The cover of a detail page: Jetcaster's thumbnail, a little smaller to fit a 540 dp high TV. */
internal val TvDetailCover = 232.dp

/** A list's page: its cover, name, Play and Shuffle on the left; its songs on the right. */
@Composable
internal fun TvSongs(entry: LibraryEntry, onPlayed: () -> Unit) {
    val vm: PlayerViewModel = viewModel()
    var page by remember(entry) { mutableStateOf<ContextPageModel?>(null) }
    var failed by remember(entry) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(entry, attempt) {
        failed = false
        val id = if (entry.uri.startsWith("ytmusic:")) entry.uri else entry.uri.substringAfterLast(':')
        val flow = when {
            entry.uri == TV_LIKED_URI -> Graph.api.getLikedPage()
            ":album:" in entry.uri -> Graph.api.getAlbumPage(id)
            else -> Graph.api.getPlaylistPage(id)
        }
        // The pages come in as they are read (a big list): each one shown, the last one kept.
        flow.collect { r ->
            when (r) {
                is Response.Success -> page = r.data
                is Response.Loading -> Unit
                else -> if (page == null) failed = true
            }
        }
    }
    val p = page
    when {
        failed && p == null -> TvRetry { attempt++ }
        p == null -> TvShelfSkeleton(rows = 2)
        else -> TvSongsPage(
            entry,
            p,
            onPlay = { p.tracks.firstOrNull()?.let { vm.updateShuffleState(false); tvPlaySong(it, p.uri, p.tracks); onPlayed() } },
            onShuffle = { if (p.tracks.isNotEmpty()) { vm.updateShuffleState(true); tvPlaySong(p.tracks.random(), p.uri, p.tracks); onPlayed() } },
            onSong = { s -> tvPlaySong(s, p.uri, p.tracks); onPlayed() },
        )
    }
}

/**
 * A list's page over its cover (Jetcaster's BackgroundContainer), in Jetcaster's TwoColumn: the
 * cover, name, owner, the number of songs, Play and Shuffle on the left; the songs on the right.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvSongsPage(entry: LibraryEntry, p: ContextPageModel, onPlay: () -> Unit, onShuffle: () -> Unit, onSong: (SongsModel) -> Unit) {
    val cover = p.coverUri.ifBlank { entry.coverUri }
    val name = p.name.ifBlank { entry.name }
    TvBackdrop(cover, name, Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize().padding(start = TvSpace.detailStart, end = TvSpace.start, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(TvSpace.twoColumn)) {
            val playFocus = remember { FocusRequester() }
            Column(Modifier.width(TvDetailCover)) {
                TvCover(cover, Modifier.size(TvDetailCover).shadow(24.dp, RoundedCornerShape(12.dp)), RoundedCornerShape(12.dp), seed = name)
                Text(
                    name,
                    style = TvType.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = TvSpace.default),
                )
                val owner = p.ownerName.ifBlank { entry.subtitle }
                if (owner.isNotBlank()) Text(owner, style = TvType.titleSmall, color = TvAccent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p.tracks.isNotEmpty()) Text(
                    pluralStringResource(R.plurals.liked_songs_header_metadata_text, p.tracks.size, p.tracks.size),
                    style = TvType.bodySmall,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(Modifier.padding(top = TvSpace.default), horizontalArrangement = Arrangement.spacedBy(TvSpace.small + TvSpace.tiny)) {
                    TvPillButton(Icons.Default.PlayArrow, stringResource(R.string.immersive_player_play), filled = true, modifier = Modifier.focusRequester(playFocus), onClick = onPlay)
                    TvPillButton(Icons.Default.Shuffle, stringResource(R.string.immersive_shell_shuffle), filled = false, onClick = onShuffle)
                }
            }
            LazyColumn(Modifier.weight(1f).focusRestorer(), contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                itemsIndexed(p.tracks, key = { i, s -> "$i:${s.url}" }) { i, s -> TvSongRow(s, i + 1) { onSong(s) } }
            }
            LaunchedEffect(p.tracks.isNotEmpty()) { if (p.tracks.isNotEmpty()) runCatching { delay(80); playFocus.requestFocus() } }
        }
    }
}
