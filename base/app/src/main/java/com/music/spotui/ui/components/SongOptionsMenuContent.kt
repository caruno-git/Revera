package com.music.spotui.ui.components

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.ThumbDownOffAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Surface
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.PodcastDownloader
import com.music.spotui.data.offline.episodeKeyOf
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.data.preferences.PlayerSourceLinePref
import com.music.spotui.di.Haptics
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.rememberTrackSaved
import com.music.spotui.extensions.ExtensionMenuEntries
import com.music.spotui.extensions.Extensions
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
internal fun SongOptionsMenuSheet(
    song: SongsModel,
    navController: NavController,
    context: Context,
    onDismiss: () -> Unit,
    nowPlaying: Boolean,
    onOpenQueue: (() -> Unit)?,
    onRemoveFromPlaylist: (() -> Unit)?,
    onOpenSubSheet: (SongSubSheet) -> Unit,
) {
    val playerViewModel: PlayerViewModel = viewModel()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val liked = rememberTrackSaved(song.spotifyTrackId)
    val hasId = song.spotifyTrackId.isNotBlank()
    // A Live Radio station playing right now: no queue, album or artist page of its own, but
    // (unlike a track with no Spotify id) a name and homepage worth sharing.
    val isRadio = nowPlaying && RadioPlayer.current() != null
    // An episode is keyed by its url ("episode:<id>") and has no track id: the Download row
    // (and only it) follows that key, everything else in this menu stays on the track id.
    val episodeKey = episodeKeyOf(song)
    val downloadKey = episodeKey ?: song.spotifyTrackId
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ClassicSheetBackground,
    ) {
        Column(modifier = Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 16.dp),
            ) {
                GlideImage(
                    modifier = Modifier.size(48.dp).clip(ClassicCoverShape4),
                    model = song.coverUri,
                    contentScale = ContentScale.Crop,
                    contentDescription = "",
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(song.title, color = AppText, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.singer, color = AppMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(color = ClassicSheetDividerColor, thickness = 0.5.dp)
            Spacer(Modifier.height(8.dp))

            SongMenuRow(
                icon = if (liked) null else Icons.Outlined.AddCircleOutline,
                label = stringResource(if (liked) R.string.collection_liked_songs_title else R.string.aligned_curation_context_menu_item_add_to_liked_songs),
                enabled = hasId,
                leading = if (liked) ({ LikedBadge() }) else null,
            ) {
                SongPlayer.setTrackSaved(song.spotifyTrackId, !liked)
                toast(context.getString(if (liked) R.string.snackbar_removed_from_liked_songs else R.string.snackbar_added_to_liked_songs))
                onDismiss()
            }
            SongMenuRow(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.context_menu_add_to_playlist), enabled = hasId) {
                onOpenSubSheet(SongSubSheet.SAVED_IN)
            }
            // Copy into another playlist: one tap, one target, said out loud by the toast.
            SongMenuRow(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.context_menu_add_to_another_playlist), enabled = hasId) {
                onOpenSubSheet(SongSubSheet.ADD_TO)
            }
            // Only where a playlist is on screen (A11): the row disappears at once, the
            // screen tells the user and offers Undo.
            if (onRemoveFromPlaylist != null) {
                SongMenuRow(Icons.Outlined.Delete, stringResource(R.string.context_menu_remove_from_playlist), enabled = hasId) {
                    onDismiss()
                    onRemoveFromPlaylist()
                }
            }
            if (!nowPlaying) {
                SongMenuRow(Icons.AutoMirrored.Filled.PlaylistPlay, stringResource(R.string.context_menu_play_next), enabled = SongQueue.canQueue(song)) {
                    SongQueue.add(context, song, next = true)
                    onDismiss()
                }
                SongMenuRow(Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.context_menu_add_to_queue), enabled = SongQueue.canQueue(song)) {
                    SongQueue.add(context, song)
                    onDismiss()
                }
            } else if (onOpenQueue != null) {
                SongMenuRow(Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.context_menu_go_to_queue), enabled = !isRadio) {
                    onDismiss()
                    onOpenQueue()
                }
            }
            SongDownloadMenuRow(song, episodeKey, downloadKey, context, ::toast, onDismiss)
            if (episodeKey == null && !isRadio && downloadKey.isNotBlank() &&
                (Extensions.audioChoices().size > 1 || Extensions.hasDownloadSource())
            ) {
                SongMenuRow(Icons.Outlined.Tune, stringResource(R.string.track_sources_title)) {
                    onOpenSubSheet(SongSubSheet.TRACK_SOURCES)
                }
            }
            SongMenuRow(Icons.Outlined.Radio, stringResource(R.string.context_menu_go_to_song_radio), enabled = hasId) {
                onDismiss()
                playerViewModel.goToSongRadio(
                    song.spotifyTrackId,
                    song.title,
                    navigate = { route -> navController.navigate(route) },
                    onFailed = { toast(context.getString(R.string.song_radio_failed)) },
                )
            }
            SongMenuRow(
                Icons.Default.Album,
                stringResource(R.string.context_menu_browse_album),
                enabled = !isRadio && (song.album.isNotBlank() || song.albumId.isNotBlank()),
            ) {
                onDismiss()
                navController.navigate(albumRoute(song.album, song.singer, song.albumId))
            }
            SongMenuRow(
                Icons.Outlined.Person,
                stringResource(R.string.context_menu_browse_artist),
                enabled = !isRadio && song.singer.isNotBlank(),
            ) {
                onDismiss()
                playerViewModel.goToArtist(song.spotifyTrackId, song.singer) { route -> navController.navigate(route) }
            }
            SongMenuRow(Icons.Outlined.Info, stringResource(R.string.track_credits), enabled = hasId) {
                onOpenSubSheet(SongSubSheet.CREDITS)
            }
            SongTasteAndPlaybackRows(
                song = song,
                hasId = hasId,
                isRadio = isRadio,
                episodeKey = episodeKey,
                nowPlaying = nowPlaying,
                navController = navController,
                context = context,
                toast = ::toast,
                onDismiss = onDismiss,
                onOpenSubSheet = onOpenSubSheet,
            )
            // Entries from extensions (menu.items), after the app's own; each names its extension.
            if (hasId) {
                ExtensionMenuEntries(
                    Surface.TRACK_MENU,
                    "spotify:track:${song.spotifyTrackId}",
                    song.title,
                    song.singer,
                    onDone = onDismiss,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SongDownloadMenuRow(
    song: SongsModel,
    episodeKey: String?,
    downloadKey: String,
    context: Context,
    toast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val offline = OfflineStore.playbackStatus(song)
    when {
        offline == OfflineStatus.Done -> SongMenuRow(
            null,
            stringResource(R.string.context_menu_undownload),
            leading = { DownloadBadge(offline, size = 22.dp) },
        ) {
            // An episode is kept by its own key (no list holds it): it goes straight.
            val gone = if (episodeKey != null) {
                PodcastDownloader.remove(downloadKey)
                true
            } else {
                OfflineCollections.removeSong(downloadKey)
            }
            toast(if (gone) context.getString(R.string.toast_undownload) else OfflineCollections.keptMessage(context, downloadKey))
            onDismiss()
        }
        offline == OfflineStatus.Queued || offline is OfflineStatus.Downloading -> SongMenuRow(
            null,
            stringResource(R.string.download_cancel),
            leading = { DownloadBadge(offline, size = 22.dp) },
        ) {
            if (episodeKey != null) PodcastDownloader.cancel(downloadKey)
            else OfflineDownloader.cancel(downloadKey)
            onDismiss()
        }
        // Enabled for episodes too: refused ones keep the error badge, and a tap tries
        // again (the audio URL is resolved at that moment, so a retry can succeed).
        else -> SongMenuRow(
            Icons.Outlined.ArrowCircleDown,
            stringResource(R.string.context_menu_download),
            enabled = downloadKey.isNotBlank(),
            leading = if (offline != null) ({ DownloadBadge(offline, size = 22.dp) }) else null,
        ) {
            if (episodeKey != null) {
                // No quality dialog: it is the publisher's own file, encoded once.
                PodcastDownloader.enqueue(song)
            } else {
                DownloadAsk.startTrack(context, song) { q, src ->
                    OfflineCollections.downloadSong(song, q, sourceId = src)
                    Haptics.confirm()
                    toast(context.getString(R.string.download_notification_downloading))
                }
            }
            onDismiss()
        }
    }
}

@Composable
private fun SongTasteAndPlaybackRows(
    song: SongsModel,
    hasId: Boolean,
    isRadio: Boolean,
    episodeKey: String?,
    nowPlaying: Boolean,
    navController: NavController,
    context: Context,
    toast: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenSubSheet: (SongSubSheet) -> Unit,
) {
    // "Not interested": kept on this phone only; the song leaves the queue and lists skip it.
    if (hasId && episodeKey == null) {
        val hidden = HiddenSongs.isHidden(song.spotifyTrackId)
        SongMenuRow(Icons.Outlined.ThumbDownOffAlt, stringResource(if (hidden) R.string.show_song_again else R.string.hide_song)) {
            if (hidden) HiddenSongs.show(context, song.spotifyTrackId) else SongPlayer.hideSong(song)
            onDismiss()
        }
    }
    // Taste profile: the server says whether the track is excluded (the page's own cache can lag).
    val trackUri = "spotify:track:${song.spotifyTrackId}"
    val excluded by produceState<Boolean?>(null, trackUri) {
        value = if (!hasId) null else try {
            MyspotiRuntime.api.extras.isExcludedFromTaste(listOf(trackUri)).single()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    SongMenuRow(
        Icons.Outlined.Block,
        stringResource(if (excluded == true) R.string.include_taste else R.string.exclude_taste),
        enabled = hasId && excluded != null,
    ) {
        val exclude = excluded != true
        MyspotiRuntime.scope.launch {
            try {
                MyspotiRuntime.api.extras.setExcludedFromTaste(trackUri, exclude)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("song options: taste exclude failed: ${e.message}")
            }
        }
        Haptics.confirm()
        onDismiss()
    }
    // "Don't play this artist": the track's first artist, kept out of radios and mixes.
    val artistBan by produceState<Pair<String, Boolean>?>(null, trackUri) {
        if (!hasId) return@produceState
        val api = MyspotiRuntime.api
        value = try {
            val artist = api.catalog.track(trackUri).artists.first().uri
            artist to api.extras.isArtistBanned(listOf(artist)).single()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    SongMenuRow(
        Icons.Outlined.Block,
        stringResource(if (artistBan?.second == true) R.string.artist_unban else R.string.artist_ban),
        enabled = artistBan != null,
    ) {
        val (artist, banned) = artistBan ?: return@SongMenuRow
        MyspotiRuntime.scope.launch {
            try {
                MyspotiRuntime.api.extras.setArtistBanned(artist, !banned)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("song options: artist ban failed: ${e.message}")
            }
        }
        toast(context.getString(if (banned) R.string.artist_unbanned else R.string.artist_banned, song.singer.substringBefore(",").trim()))
        Haptics.confirm()
        onDismiss()
    }
    // An episode: in or out of Your Episodes.
    if (song.url.startsWith("episode:")) {
        val episodeUri = "spotify:episode:" + song.url.removePrefix("episode:")
        val saved by produceState<Boolean?>(null, episodeUri) {
            value = try {
                MyspotiRuntime.api.library.contains(listOf(episodeUri)).single()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        SongMenuRow(
            Icons.Outlined.Bookmark,
            stringResource(if (saved == true) R.string.episode_unsave else R.string.episode_save),
            enabled = saved != null,
        ) {
            val save = saved != true
            MyspotiRuntime.scope.launch {
                try {
                    MyspotiRuntime.api.podcasts.setEpisodeSaved(episodeUri, save)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.d("song options: episode save failed: ${e.message}")
                }
            }
            Haptics.confirm()
            onDismiss()
        }
    }
    if (nowPlaying && (song.url.startsWith("episode:") || (LocalPlayer.active.value && !CastPlayback.active && !isRadio))) {
        SongMenuRow(Icons.Outlined.Speed, stringResource(R.string.playback_speed)) {
            onOpenSubSheet(SongSubSheet.SPEED)
        }
    }
    // The app's own playback (extensions, downloads, files): its equalizer, speed and silences.
    if (nowPlaying && LocalPlayer.active.value) {
        SongMenuRow(Icons.Outlined.GraphicEq, stringResource(R.string.equalizer_title)) {
            onDismiss()
            navController.navigate(Routes.Equalizer.route)
        }
    }
    SongMenuRow(Icons.Outlined.Share, stringResource(R.string.context_menu_share), enabled = hasId || isRadio) {
        // A station has no Spotify uri: shared as plain text, never through a Spotify Code.
        if (isRadio) RadioPlayer.share(context)
        else SpotifyCode.show(ShareTarget("spotify:track:${song.spotifyTrackId}", song.title, song.singer, song.coverUri))
        onDismiss()
    }
    if (hasId && !isRadio) {
        SongMenuRow(Icons.Outlined.ContentCopy, stringResource(R.string.copy_link)) {
            SpotifyCode.copyLink(context, "spotify:track:${song.spotifyTrackId}")
            onDismiss()
        }
    }
    if (nowPlaying) {
        val active = SongPlayer.sleepEndsAt.value != null
        SongMenuRow(
            Icons.Default.Bedtime,
            stringResource(R.string.context_menu_sleep_timer),
            tint = if (active) AppAccent else AppMuted,
        ) { onOpenSubSheet(SongSubSheet.SLEEP) }
        val ab = SongPlayer.abLoop.value
        SongMenuRow(
            Icons.Outlined.Repeat,
            stringResource(R.string.ab_loop_title),
            tint = if (ab.aMs != null || ab.bMs != null) AppAccent else AppMuted,
        ) { onOpenSubSheet(SongSubSheet.AB_LOOP) }
        // The source line of the player is turned off: its sheet is here instead.
        if (!PlayerSourceLinePref.shown) {
            SongMenuRow(Icons.Outlined.GraphicEq, stringResource(R.string.quality_sheet_title)) {
                onOpenSubSheet(SongSubSheet.QUALITY)
            }
        }
        SongMenuRow(Icons.Outlined.Analytics, stringResource(R.string.nerd_title)) {
            onOpenSubSheet(SongSubSheet.NERD)
        }
    }
}

@Composable
private fun LikedBadge() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(24.dp).clip(CircleShape).background(AppAccent),
    ) {
        Icon(Icons.Default.Check, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun SongMenuRow(
    icon: ImageVector?,
    label: String,
    enabled: Boolean = true,
    tint: Color = AppMuted,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.4f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 16.dp),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when {
                leading != null -> leading()
                icon != null -> Icon(icon, contentDescription = null, tint = tint.copy(alpha = alpha), modifier = Modifier.size(24.dp))
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        Text(label, color = AppText.copy(alpha = alpha), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
