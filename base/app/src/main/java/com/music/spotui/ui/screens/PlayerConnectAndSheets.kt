package com.music.spotui.ui.screens

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.preferences.PlayerSourceLinePref
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.MinTouch
import com.music.spotui.ui.components.QualitySheet
import com.music.spotui.ui.components.ShareCard
import com.music.spotui.ui.components.ShareTarget
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SpotifyCode
import com.music.spotui.ui.components.StatsForNerdsSheet
import com.music.spotui.ui.components.activeDeviceIcon
import com.music.spotui.ui.components.activeDeviceLabel
import com.music.spotui.ui.components.playingSourceLabel
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerConnectRow(
    context: Context,
    title: String,
    artist: String,
    coverUri: String,
    onDevices: () -> Unit,
    onQueue: () -> Unit,
    /** False: the queue button is greyed out and does nothing (a Live Radio station has no queue). */
    queueEnabled: Boolean = true,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .padding(start = 20.dp, end = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f, fill = false)
                .heightIn(min = MinTouch)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onDevices() },
        ) {
            Icon(
                imageVector = activeDeviceIcon(),
                tint = AppAccent,
                modifier = Modifier.size(24.dp),
                contentDescription = stringResource(R.string.mr_user_route_category_name),
            )
            Column(modifier = Modifier.padding(start = 6.dp).widthIn(max = 220.dp)) {
                Text(
                    text = activeDeviceLabel(),
                    color = AppAccent,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val source = playingSourceLabel()
                var quality by remember { mutableStateOf(false) }
                var nerd by remember { mutableStateOf(false) }
                if (quality) QualitySheet { quality = false }
                if (nerd) StatsForNerdsSheet { nerd = false }
                if (source.isNotBlank() && PlayerSourceLinePref.shown) Text(
                    text = source,
                    color = AppMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = { nerd = true },
                    ) { quality = true },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            var shareMenu by remember { mutableStateOf(false) }
            val shareScope = rememberCoroutineScope()
            Box {
                Icon(
                    painter = painterResource(id = R.drawable.ic_share),
                    tint = Color.White,
                    modifier = Modifier
                        .size(MinTouch)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { shareMenu = true }
                        .wrapContentSize()
                        .size(24.dp),
                    contentDescription = stringResource(R.string.action_share_label),
                )
                DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_link)) },
                        onClick = {
                            shareMenu = false
                            val parts = SongPlayer.nowPlaying.value.uri.split(':')
                            val link = if (parts.size == 3 && parts[0] == "spotify") "https://open.spotify.com/${parts[1]}/${parts[2]}"
                            else SongPlayer.currentTrackId.takeIf { it.isNotBlank() }?.let { "https://open.spotify.com/track/$it" }
                            if (link != null) SpotifyCode.show(
                                ShareTarget(
                                    "spotify:" + link.removePrefix("https://open.spotify.com/").replace('/', ':'),
                                    title,
                                    artist,
                                    coverUri,
                                ),
                            )
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_as_image)) },
                        onClick = {
                            shareMenu = false
                            shareScope.launch {
                                ShareCard.share(
                                    context,
                                    title,
                                    artist,
                                    coverUri,
                                    context.getString(R.string.action_share_label),
                                )
                            }
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = PlayerIcons.queue,
                tint = Color.White,
                modifier = Modifier
                    .size(MinTouch)
                    .then(if (queueEnabled) Modifier else Modifier.alpha(0.3f))
                    .clickable(
                        enabled = queueEnabled,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onQueue() }
                    .wrapContentSize()
                    .size(24.dp),
                contentDescription = stringResource(R.string.action_queue_label),
            )
        }
    }
}

@Composable
fun PlayerOptionsSheet(
    navController: NavController,
    playerViewModel: PlayerViewModel,
    context: Context,
    onDismiss: () -> Unit,
    onOpenQueue: (() -> Unit)? = null,
) {
    val song = nowPlayingSong(playerViewModel)
    SongOptionsSheet(
        song = song,
        navController = navController,
        context = context,
        onDismiss = onDismiss,
        nowPlaying = true,
        onOpenQueue = onOpenQueue,
    )
}
