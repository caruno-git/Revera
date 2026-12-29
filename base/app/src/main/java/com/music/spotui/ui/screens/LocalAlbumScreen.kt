package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalMusicCollection
import com.music.spotui.data.local.LocalMusicCollections
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveButton
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.formatDuration
import com.music.spotui.ui.immersive.screens.ContextLoading
import com.music.spotui.ui.immersive.screens.albumSleeve
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveChromeScroll
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText

@Composable
internal fun LocalAlbumScreen(navController: NavController, albumKey: String, immersive: Boolean) {
    val context = LocalContext.current
    val unknownAlbum = stringResource(R.string.local_files_unknown_album)
    var granted by remember { mutableStateOf(LocalMusic.hasPermission(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = LocalMusic.hasPermission(context) }
    var loading by remember(albumKey, unknownAlbum, granted) { mutableStateOf(granted) }
    var album by remember(albumKey, unknownAlbum, granted) { mutableStateOf<LocalMusicCollection?>(null) }
    LaunchedEffect(albumKey, unknownAlbum, granted) {
        if (granted) {
            album = LocalMusicCollections.album(LocalMusic.tracks(context), albumKey, unknownAlbum)
            loading = false
        }
    }
    val back: () -> Unit = { navController.navigateUp() }
    val background = if (immersive) Immersive.Page else AppBackground
    BoxWithConstraints(Modifier.fillMaxSize().background(background)) {
        val sleeve = albumSleeve(maxWidth, maxHeight, windowSize().large)
        val currentAlbum = album
        when {
            currentAlbum != null -> LocalAlbumContent(currentAlbum, sleeve, immersive, back)
            loading && immersive -> ContextLoading(navController, sleeve)
            else -> {
                if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center), color = AppAccent)
                else ImmersiveMessageState(
                    stringResource(if (granted) R.string.album_not_found else R.string.local_files_empty_section_title),
                    modifier = Modifier.align(Alignment.Center),
                )
                if (immersive) ImmersiveTopBar(title = "", collapse = { 0f }, onBack = back)
                else ClassicAlbumBack(back)
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun LocalAlbumContent(album: LocalMusicCollection, sleeve: androidx.compose.ui.unit.Dp, immersive: Boolean, back: () -> Unit) {
    val context = LocalContext.current
    val tracks = album.tracks
    val cover = tracks.first().artUri.toString()
    val listState = rememberLazyListState()
    var tint by remember(cover) { mutableStateOf(Palette.cachedSecond(cover) ?: Palette.NEUTRAL) }
    LaunchedEffect(cover) { Palette().extractSecondColorFromCoverUrl(context, cover) { tint = it } }
    var adding by remember { mutableStateOf<LocalTrack?>(null) }
    adding?.let { track -> AddLocalToPlaylistSheet(track, onDismiss = { adding = null }) }
    val np by SongPlayer.nowPlaying
    val local = LocalPlayer.active.value
    val playingHere = local && LocalPlayer.localBrowseKey == album.key
    val playback = Graph.currentSongState
    val playing = playingHere && playback.playingState.value
    fun play(index: Int, shuffle: Boolean = false) {
        LocalPlayer.play(tracks, index, shuffle, context = album.name, browseKey = album.key)
    }

    val background = if (immersive) Immersive.Page else AppBackground
    val accent = if (immersive) Immersive.Accent else AppAccent
    val titleStyle = if (immersive) Immersive.LargeTitle.copy(fontSize = 28.sp, lineHeight = 34.sp)
        else MaterialTheme.typography.headlineMedium.copy(color = AppText, fontWeight = FontWeight.Bold)
    val topPadding = if (immersive) immersiveTopContentPadding() else 56.dp
    val bottomPadding = if (immersive) Immersive.BottomChrome else bottomBarsSpace()
    val contentModifier = if (immersive) Modifier.immersiveHazeSource().immersiveChromeScroll() else Modifier
    val shape = RoundedCornerShape(if (immersive) 12.dp else 6.dp)
    val year = remember(tracks) { tracks.mapNotNull { it.year }.distinct().singleOrNull() }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().then(contentModifier),
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        item(key = "header") {
            Column(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(lerp(tint, Color.Black, 0.3f), background)))
                    .then(if (immersive) Modifier else Modifier.statusBarsPadding())
                    .padding(top = topPadding, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GlideImage(
                    model = cover, contentDescription = null, contentScale = ContentScale.Crop,
                    loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.local_files_cover),
                    modifier = Modifier.size(sleeve).shadow(12.dp, shape).clip(shape),
                )
                Text(album.name, style = titleStyle, textAlign = TextAlign.Center, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp).padding(top = 20.dp))
                if (album.artistLabel.isNotBlank()) Text(album.artistLabel, color = accent, fontSize = 19.sp,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp))
                val count = pluralStringResource(R.plurals.local_files_count, tracks.size, tracks.size)
                Text(year?.let { "$it · $count" } ?: count, color = if (immersive) Immersive.TextSecondary else AppMuted,
                    fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                ) {
                    val playLabel = stringResource(if (playing) R.string.immersive_detail_pause else R.string.immersive_shell_play)
                    val playIcon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow
                    val shuffleLabel = stringResource(R.string.immersive_shell_shuffle)
                    val onPlay: () -> Unit = {
                        when {
                            playing -> SongPlayer.pause()
                            playingHere -> SongPlayer.play()
                            else -> play(0)
                        }
                    }
                    val onShuffle = { play(tracks.indices.random(), shuffle = true) }
                    val button = Modifier.weight(1f, fill = false).widthIn(max = 240.dp).fillMaxWidth()
                    if (immersive) {
                        ImmersiveButton(playLabel, onClick = onPlay, modifier = button, icon = playIcon)
                        ImmersiveButton(shuffleLabel, onClick = onShuffle, modifier = button, icon = Icons.Rounded.Shuffle,
                            filled = playingHere && SongPlayer.isShuffleOn())
                    } else {
                        Button(onClick = onPlay, modifier = button) { Icon(playIcon, null); Spacer(Modifier.width(8.dp)); Text(playLabel) }
                        OutlinedButton(onClick = onShuffle, modifier = button) {
                            Icon(Icons.Rounded.Shuffle, null); Spacer(Modifier.width(8.dp)); Text(shuffleLabel)
                        }
                    }
                }
            }
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            val current = local && np.uri == "local:${track.id}"
            val trackNumber = (track.trackNo % 1000).takeIf { it > 0 } ?: index + 1
            if (immersive) {
                ImmersiveSongRow(
                    song = remember(track) { SongPlayer.localSong(track) }, current = current,
                    playing = current && playback.playingState.value, onClick = { play(index) },
                    onMore = { adding = track }, trackNumber = trackNumber, showDuration = true,
                )
            } else {
                ListItem(
                    headlineContent = { Text(track.title, color = if (current) AppAccent else AppText, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = track.artist.takeIf { it.isNotBlank() }?.let { artist ->
                        { Text(artist, color = AppMuted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    },
                    leadingContent = { Text(trackNumber.toString(), color = AppMuted, modifier = Modifier.width(24.dp)) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (track.durationMs > 0) Text(formatDuration(track.durationMs.toInt()), color = AppMuted)
                            IconButton(onClick = { adding = track }) {
                                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_add),
                                    stringResource(R.string.context_menu_add_to_playlist), tint = AppText)
                            }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { play(index) },
                )
            }
        }
    }
    if (immersive) ImmersiveTopBar(title = album.name, listState = listState, onBack = back)
    else ClassicAlbumBack(back)
}

@Composable
private fun ClassicAlbumBack(back: () -> Unit) {
    IconButton(
        onClick = back, modifier = Modifier.statusBarsPadding().padding(8.dp)
            .background(AppBackground.copy(alpha = 0.6f), RoundedCornerShape(50)),
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.accessibility_navigate_back), tint = AppText)
    }
}
