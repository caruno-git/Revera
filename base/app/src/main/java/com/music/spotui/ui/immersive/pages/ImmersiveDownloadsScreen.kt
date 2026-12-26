package com.music.spotui.ui.immersive.pages

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Haptics
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.ui.components.FailedDownloadActionChips
import com.music.spotui.ui.components.FastScrollbar
import com.music.spotui.ui.components.failureReasonText
import com.music.spotui.ui.immersive.sheets.ImmersiveSongOptionsSheet
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveListRow
import com.music.spotui.ui.immersive.components.ImmersivePlayShuffleButtons
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.screens.ImmersiveRowDivider
import com.music.spotui.ui.immersive.shell.ImmersiveLargeTitle
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.navigation.Routes

/**
 * "Downloaded" of the Immersive look, replacing the Classic `DownloadsScreen`: a large title with
 * the count and size, Play / Shuffle pills, the notice cards (SpotiFLAC verification, stop all),
 * the songs still on their way and the downloaded songs, played from the phone by [LocalPlayer].
 * A downloaded row swipes away to un-download it; its menu is the song sheet.
 */
@Composable
fun ImmersiveDownloadsScreen(navController: NavController) {
    val context = LocalContext.current
    val title = stringResource(R.string.collection_downloaded)
    // Snapshot reads: the list follows downloads as they finish. Derived, so a progress tick (which
    // changes no list) leaves the sorted lists alone instead of rebuilding them.
    val tracks by remember { derivedStateOf { OfflineStore.tracks.values.sortedByDescending { it.addedAt } } }
    val imported by remember { derivedStateOf { OfflineStore.importedTracks() } }
    val trackCount = tracks.size + imported.size
    val waiting by remember { derivedStateOf { OfflineDownloader.requests.values.filter { !OfflineStore.isDownloaded(it.trackId) } } }
    // Only queued or running songs can be stopped; a failed one has nothing left to cancel.
    val stoppable = waiting.count {
        val s = OfflineStore.status[it.trackId]
        s == OfflineStatus.Queued || s is OfflineStatus.Downloading
    }
    val failedCount = waiting.count {
        val s = OfflineStore.status[it.trackId]
        s is OfflineStatus.Failed || s is OfflineStatus.Unavailable
    }
    val np by SongPlayer.nowPlaying
    val playingHere = LocalPlayer.active.value && LocalPlayer.contextName == title
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    // Reported: the search of the Immersive look found songs in the whole catalogue, not here.
    // The page's own find field, as Local Files has.
    var find by remember { mutableStateOf("") }
    val shown by remember {
        derivedStateOf {
            if (find.isBlank()) tracks
            else tracks.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.artist, it.album) }
        }
    }
    val shownImported by remember {
        derivedStateOf {
            if (find.isBlank()) imported
            else imported.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.artist, it.album) }
        }
    }
    menuSong?.let { sel ->
        ImmersiveSongOptionsSheet(song = sel, navController = navController, context = context, onDismiss = { menuSong = null })
    }
    fun play(index: Int, shuffle: Boolean = false) {
        if (trackCount == 0) return
        LocalPlayer.play(tracks.map(OfflineStore::toLocalTrack) + imported, index, shuffle = shuffle, context = title)
    }

    val listState = rememberLazyListState()
    ImmersivePageFrame {
        if (trackCount == 0 && waiting.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
            ) {
                Image(
                    painterResource(R.drawable.downloads_cover), null,
                    modifier = Modifier.size(120.dp).clip(Immersive.CoverMedium),
                )
                Text(
                    stringResource(R.string.downloads_empty_title),
                    style = Immersive.Title, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 24.dp),
                )
                Text(
                    stringResource(R.string.downloads_empty_subtitle),
                    style = Immersive.Subhead, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
                modifier = Modifier.fillMaxSize().immersiveHazeSource(),
            ) {
                item(key = "downloads:title") {
                    val n = trackCount
                    val size = Formatter.formatShortFileSize(context, OfflineStore.libraryBytes())
                    ImmersiveLargeTitle(
                        title = title,
                        subtitle = pluralStringResource(R.plurals.local_files_count, n, n) + " · " +
                            stringResource(R.string.downloads_size, size),
                    )
                    Text(
                        stringResource(R.string.downloads_source),
                        style = Immersive.Caption,
                        modifier = Modifier.padding(horizontal = Immersive.Gutter).padding(bottom = 14.dp),
                    )
                }
                if (tracks.isNotEmpty()) item(key = "downloads:quality") {
                    Text(com.music.spotui.data.offline.DownloadQualityText.summary(context, tracks),
                        style = Immersive.Caption,
                        modifier = Modifier.padding(horizontal = Immersive.Gutter).padding(bottom = 10.dp))
                }
                if (trackCount > 0) item(key = "downloads:buttons") {
                    ImmersivePlayShuffleButtons(
                        onPlay = {
                            when {
                                playingHere && SongPlayer.isPlaying() -> SongPlayer.pause()
                                playingHere -> SongPlayer.play()
                                else -> play(0)
                            }
                        },
                        onShuffle = { play((0 until trackCount).random(), shuffle = true) },
                        modifier = Modifier.padding(bottom = 14.dp),
                    )
                }
                if (trackCount > 0) item(key = "downloads:find") {
                    com.music.spotui.ui.immersive.components.ImmersiveSearchField(
                        query = find, onQueryChange = { find = it }, onSubmit = {},
                        placeholder = stringResource(R.string.immersive_detail_find),
                        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                    )
                }
                // No extension gives download files: say it where downloads would fail.
                if (!com.music.spotui.extensions.Extensions.hasDownloadSource()) item(key = "source") {
                    NoticeCard(
                        title = stringResource(R.string.downloads_need_source),
                        detail = null,
                        onClick = { navController.navigate(Routes.Extensions.route) },
                    )
                }
                // One tap empties the queue; the songs already downloaded stay untouched.
                if (stoppable > 0) item(key = "stop_all") {
                    NoticeCard(
                        title = stringResource(R.string.downloads_stop_all_title),
                        detail = stringResource(R.string.downloads_stop_all_detail),
                        icon = true,
                        onClick = { Haptics.click(); OfflineDownloader.stopAll() },
                    )
                }
                if (failedCount > 0) item(key = "retry_all_failed") {
                    NoticeCard(
                        title = stringResource(R.string.downloads_retry_all_failed_title, failedCount),
                        detail = stringResource(R.string.downloads_retry_all_failed_detail),
                        trailingIcon = Icons.Rounded.Refresh,
                        onClick = { Haptics.click(); OfflineDownloader.retryAllFailed() },
                    )
                }
                // Songs still on their way (or that could not be downloaded).
                items(waiting, key = { "w:" + it.trackId }) { r ->
                    val status = OfflineStore.status[r.trackId]
                    val problem = status is OfflineStatus.Failed || status is OfflineStatus.Unavailable
                    Column(Modifier.animateItem()) {
                        ImmersiveListRow(
                            title = r.title,
                            subtitle = failureReasonText(r.trackId, status),
                            imageUrl = r.coverUrl,
                            round = false,
                            onClick = { if (problem) OfflineDownloader.retry(r.trackId) },
                            trailing = {
                                DownloadBadge(status, size = 20.dp)
                                Spacer(Modifier.width(12.dp))
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.download_cancel),
                                    tint = Immersive.TextSecondary,
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .immersiveClickable(onClick = { Haptics.click(); OfflineDownloader.cancel(r.trackId) }, pressedScale = 0.9f)
                                        .padding(6.dp),
                                )
                            },
                        )
                        if (problem) {
                            FailedDownloadActionChips(
                                request = r,
                                status = status,
                                navController = navController,
                                context = context,
                                pillBackground = Immersive.Raised,
                                pillTextColor = Immersive.Text,
                                accentColor = Immersive.Accent,
                                modifier = Modifier.padding(start = ImmersiveRowDividerInset, end = Immersive.Gutter, bottom = 8.dp),
                            )
                        }
                    }
                }
                if (shown.isEmpty() && shownImported.isEmpty() && find.isNotBlank()) item(key = "downloads:find-empty") {
                    com.music.spotui.ui.immersive.components.ImmersiveMessageState(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim()))
                }
                itemsIndexed(shown, key = { _, t -> t.trackId }) { i, t ->
                    val current = LocalPlayer.active.value && np.uri == "local:${OfflineStore.localIdOf(t.trackId)}"
                    val song = OfflineStore.toSong(t)
                    Column(Modifier.animateItem()) {
                        ImmersiveSwipeToRemove(t.trackId, onRemove = {
                            val gone = OfflineCollections.removeSong(t.trackId)
                            Toast.makeText(
                                context,
                                if (gone) context.getString(R.string.toast_undownload) else OfflineCollections.keptMessage(context, t.trackId),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }) {
                            ImmersiveSongRow(
                                song = song,
                                subtitleOverride = com.music.spotui.data.offline.DownloadQualityText.details(context, t),
                                playing = current && SongPlayer.isPlaying(),
                                current = current,
                                // The whole list plays from this song, even when it is filtered.
                                onClick = { play(tracks.indexOf(t).coerceAtLeast(0)) },
                                onMore = { menuSong = song },
                            )
                        }
                        if (i < shown.lastIndex || shownImported.isNotEmpty()) ImmersiveRowDivider(ImmersiveRowDividerInset)
                    }
                }
                itemsIndexed(shownImported, key = { _, file -> "imported:${file.uri}" }) { i, file ->
                    val current = LocalPlayer.active.value && np.uri == "local:${file.id}"
                    Column(Modifier.animateItem()) {
                        ImmersiveListRow(
                            title = file.title,
                            subtitle = file.artist,
                            imageUrl = file.artUri.takeIf { it != android.net.Uri.EMPTY }?.toString().orEmpty(),
                            round = false,
                            onClick = { play(tracks.size + imported.indexOf(file).coerceAtLeast(0)) },
                            trailing = {
                                DownloadBadge(OfflineStatus.Done, size = 14.dp)
                            },
                        )
                        if (i < shownImported.lastIndex) ImmersiveRowDivider(ImmersiveRowDividerInset)
                    }
                }
            }
            FastScrollbar(listState, Modifier.align(Alignment.CenterEnd))
        }
        ImmersiveTopBar(title = title, listState = listState, onBack = { navController.navigateUp() })
    }
}

/** A rounded notice under the buttons: a title, an optional detail line and an optional trailing icon. */
@Composable
private fun NoticeCard(
    title: String,
    detail: String?,
    onClick: () -> Unit,
    icon: Boolean = false,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector? = if (icon) Icons.Rounded.Close else null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = Immersive.Gutter, vertical = 6.dp)
            .fillMaxWidth()
            .immersiveClickable(onClick = onClick, pressedScale = 0.98f)
            .clip(Immersive.Card)
            .background(Immersive.Raised)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Immersive.Body.copy(fontSize = 14.sp, lineHeight = 19.sp))
            if (detail != null) Text(detail, style = Immersive.Caption)
        }
        if (trailingIcon != null) {
            Spacer(Modifier.width(12.dp))
            Icon(trailingIcon, contentDescription = title, tint = Immersive.TextSecondary, modifier = Modifier.size(20.dp))
        }
    }
}
