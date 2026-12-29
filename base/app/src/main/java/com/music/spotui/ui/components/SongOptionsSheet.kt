package com.music.spotui.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel

/**
 * The track menu, one for the whole app (long press on a track, overflow in the player),
 * with the official app's wording and order: like, add to a playlist, play next,
 * add to queue, album, artist, share; plus queue and sleep timer for the track
 * that is playing.
 */
@Composable
fun SongOptionsSheet(
    song: SongsModel,
    navController: NavController,
    context: Context,
    onDismiss: () -> Unit,
    nowPlaying: Boolean = false,
    onOpenQueue: (() -> Unit)? = null,
    // Removing a track only makes sense where it is listed in a playlist: the screen that
    // owns that playlist passes this, and handles the write plus its undo (it has the list).
    onRemoveFromPlaylist: (() -> Unit)? = null,
    // The playlist the track is shown in, so the "Add to another playlist" picker can hide it.
    currentPlaylistId: String? = null,
) {
    if (isYtmTrackUrl(song.url)) {
        YtmSongMenu(song, navController, onDismiss, nowPlaying, onOpenQueue, currentPlaylistId)
        return
    }
    var activeSubSheet by remember { mutableStateOf<SongSubSheet?>(null) }
    val subSheet = activeSubSheet
    if (subSheet != null) {
        SongOptionsSubSheetHost(
            active = subSheet,
            song = song,
            context = context,
            nowPlaying = nowPlaying,
            currentPlaylistId = currentPlaylistId,
            onDone = {
                activeSubSheet = null
                onDismiss()
            },
        )
        return
    }
    SongOptionsMenuSheet(
        song = song,
        navController = navController,
        context = context,
        onDismiss = onDismiss,
        nowPlaying = nowPlaying,
        onOpenQueue = onOpenQueue,
        onRemoveFromPlaylist = onRemoveFromPlaylist,
        onOpenSubSheet = { activeSubSheet = it },
    )
}

/** The track's credits (performers, writers, producers), as Spotify lists them. */
@Composable
internal fun CreditsSheet(song: SongsModel, onDismiss: () -> Unit) = CreditsSheetContent(song, onDismiss)

@Composable
internal fun SpeedSheet(episode: Boolean, onDismiss: () -> Unit) = SpeedSheetContent(episode, onDismiss)
