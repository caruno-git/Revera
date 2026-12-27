/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/screens/DetailScreen.kt at edc1e6f. Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.PlaylistMember
import app.myspoti.engine.R
import app.myspoti.extensions.Artwork
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.HeaderFontPref
import com.music.spotui.di.Haptics
import com.music.spotui.ui.components.DownloadAsk
import com.music.spotui.ui.components.PageArtworkTitle
import com.music.spotui.ui.components.ProfileAvatar
import com.music.spotui.ui.components.rememberLinkedText
import com.music.spotui.ui.components.rememberPageArtwork
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveButton
import com.music.spotui.ui.immersive.components.ImmersiveCircleButton
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveExplicitBadge
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.screens.SmartShuffle

internal val ContextSleeveShape = RoundedCornerShape(12.dp)
private val SleeveShadow = 18.dp

/** The inset the header text shares. */
private val HeaderGutter = Immersive.Gutter + 8.dp

/** The wash behind Liked Songs' header, as the Classic page's purple-to-blue sleeve. */
internal val ContextLikedTint = Color(0xFF4A3FA8)

/**
 * Everything above the track list: the sleeve, the title, the owner, the meta line, the Play and
 * Shuffle pair and the round buttons. The wash behind it runs up under the (transparent) top bar.
 */
@Composable
internal fun ContextHeader(
    navController: NavController,
    p: ContextPageModel,
    tint: Color,
    sleeve: Dp,
    isLiked: Boolean,
    isThisContext: Boolean,
    playing: Boolean,
    saved: Boolean,
    smart: Boolean,
    shuffled: Boolean,
    genreFiltered: Boolean,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onToggleSaved: () -> Unit,
    onToggleSmart: () -> Unit,
    onAskRemoveDownloads: () -> Unit,
    onShare: (() -> Unit)? = null,
    members: List<PlaylistMember> = emptyList(),
    onMembers: () -> Unit = {},
    /** Whether the songs' handles are out; null: the songs cannot be moved here (no "Move" button). */
    moving: Boolean? = null,
    onMove: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(lerp(tint, Color.Black, 0.3f), Immersive.PageFade)))
            .padding(top = immersiveTopContentPadding(), bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(sleeve).shadow(SleeveShadow, ContextSleeveShape)) {
            if (isLiked) LikedSleeve(Modifier.matchParentSize())
            else ImmersiveCover(
                url = p.coverUri,
                modifier = Modifier.matchParentSize(),
                shape = ContextSleeveShape,
                placeholderIcon = if (p.type == "album") Icons.Rounded.Album else Icons.Rounded.QueueMusic,
            )
        }
        Spacer(Modifier.height(20.dp))
        val albumLogo = if (p.type == "album") {
            rememberPageArtwork(Artwork.ALBUM_LOGO, p.uri, p.name, p.ownerName)
        } else null
        PageArtworkTitle(albumLogo, p.name, Modifier.padding(horizontal = HeaderGutter)) {
            Text(
                text = p.name,
                style = Immersive.LargeTitle.copy(
                    fontSize = 28.sp,
                    lineHeight = 34.sp,
                    fontFamily = if (p.type == "album") {
                        HeaderFontPref.family(HeaderFontPref.Kind.ALBUM) ?: Immersive.LargeTitle.fontFamily
                    } else null,
                ),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = HeaderGutter),
            )
        }
        if (p.description.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = rememberLinkedText(p.description, Immersive.Accent),
                style = Immersive.Subhead,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = HeaderGutter),
            )
        }
        ContextOwnerRow(navController, p, members, onMembers)
        if (p.metaLine.isNotBlank() || p.explicit) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = HeaderGutter)) {
                if (p.explicit && p.type == "album") {
                    ImmersiveExplicitBadge(Immersive.TextSecondary)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = p.metaLine,
                    style = Immersive.Caption.copy(fontWeight = FontWeight.Medium),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ContextHeaderActions(
            p = p,
            isThisContext = isThisContext,
            playing = playing,
            saved = saved,
            smart = smart,
            shuffled = shuffled,
            genreFiltered = genreFiltered,
            onPlay = onPlay,
            onShuffle = onShuffle,
            onToggleSaved = onToggleSaved,
            onToggleSmart = onToggleSmart,
            onAskRemoveDownloads = onAskRemoveDownloads,
            onShare = onShare,
            moving = moving,
            onMove = onMove,
        )
    }
}

@Composable
private fun ContextOwnerRow(
    navController: NavController,
    p: ContextPageModel,
    members: List<PlaylistMember>,
    onMembers: () -> Unit,
) {
    if (members.size > 1) {
        // Collaborative: everyone who adds to it, their faces overlapping; a tap lists them.
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = HeaderGutter).immersiveClickable(onClick = onMembers),
        ) {
            Box(Modifier.width((24 + 16 * (members.size.coerceAtMost(4) - 1)).dp).height(24.dp)) {
                members.take(4).forEachIndexed { n, m ->
                    Box(Modifier.padding(start = (16 * n).dp).size(24.dp).clip(CircleShape).background(Immersive.Page).padding(1.dp)) {
                        ProfileAvatar(m.imageUrl, m.name, 22.dp)
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (members.size <= 2) members.joinToString(", ") { it.name }
                else stringResource(R.string.playlist_members_more, members.first().name, members.size - 1),
                style = Immersive.Headline.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal, color = Immersive.Accent),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else if (p.ownerName.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(horizontal = HeaderGutter)
                .immersiveClickable(onClick = {
                    if (p.ownerUri.startsWith("spotify:artist:")) {
                        navController.navigate(artistRoute(p.ownerName.substringBefore(",").trim(), p.ownerUri.substringAfterLast(":")))
                    } else if (CatalogRuntime.isCatalogUri(p.ownerUri)) {
                        // The artist of an album of another provider: its page, by its whole uri.
                        navController.navigate(artistRoute(p.ownerName.substringBefore(",").trim(), p.ownerUri))
                    } else if (p.ownerUri.startsWith("spotify:user:")) {
                        navController.navigate(profileRoute(p.ownerUri.substringAfterLast(":"), p.ownerName))
                    }
                }),
        ) {
            if (p.ownerAvatar.isNotBlank()) {
                ImmersiveCover(p.ownerAvatar, Modifier.size(24.dp), CircleShape, border = false)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = p.ownerName,
                style = Immersive.Headline.copy(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal, color = Immersive.Accent),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ContextHeaderActions(
    p: ContextPageModel,
    isThisContext: Boolean,
    playing: Boolean,
    saved: Boolean,
    smart: Boolean,
    shuffled: Boolean,
    genreFiltered: Boolean,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onToggleSaved: () -> Unit,
    onToggleSmart: () -> Unit,
    onAskRemoveDownloads: () -> Unit,
    onShare: (() -> Unit)?,
    moving: Boolean?,
    onMove: () -> Unit,
) {
    val context = LocalContext.current
    if (p.tracks.isNotEmpty()) {
        val thisPlaying = isThisContext && playing
        Spacer(Modifier.height(18.dp))
        // Each button at most 240 dp, the pair centred: on a large window they were 400 dp wide.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        ) {
            ImmersiveButton(
                text = stringResource(if (thisPlaying) R.string.immersive_detail_pause else R.string.immersive_shell_play),
                icon = if (thisPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                onClick = onPlay,
                modifier = Modifier.weight(1f, fill = false).widthIn(max = 240.dp).fillMaxWidth(),
            )
            ImmersiveButton(
                text = stringResource(R.string.immersive_shell_shuffle),
                icon = if (shuffled && smart) Icons.Rounded.AutoAwesome else Icons.Rounded.Shuffle,
                onClick = onShuffle,
                // Lit while this list plays shuffled (or smart-shuffled): a tap then plays another random song.
                filled = shuffled,
                modifier = Modifier.weight(1f, fill = false).widthIn(max = 240.dp).fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(14.dp))
        val onSpotify = !CatalogRuntime.isCatalogUri(p.uri)
        if (onSpotify || p.uri.startsWith("ytmusic:") || onShare != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onSpotify && p.type != "liked") ImmersiveCircleButton(
                    icon = if (saved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = stringResource(if (saved) R.string.immersive_detail_unsave else R.string.immersive_detail_save),
                    onClick = onToggleSaved,
                    tint = if (saved) Immersive.Accent else Immersive.Text,
                )
                if (onSpotify || p.uri.startsWith("ytmusic:")) {
                    val ids = p.tracks.map(OfflineSongKey::of).filter { it.isNotBlank() }.distinct()
                    val downloadedCount = p.tracks.distinctBy(OfflineSongKey::of).count { song ->
                        val id = OfflineSongKey.of(song)
                        id.isNotBlank() && (
                            OfflineStore.playbackStatus(song) == OfflineStatus.Done ||
                                OfflineStore.status[id] is OfflineStatus.Unavailable
                            )
                    }
                    val busy = ids.any {
                        val st = OfflineStore.status[it]
                        st == OfflineStatus.Queued || st is OfflineStatus.Downloading
                    }
                    val listKept = OfflineCollections.isDownloaded(p.uri)
                    LaunchedEffect(listKept, p.complete, p.tracks.size) { if (listKept && p.complete) OfflineCollections.sync(p) }
                    DownloadCircle(downloadedCount, ids.size, busy, listKept) {
                        if (listKept) onAskRemoveDownloads()
                        else DownloadAsk.start(context) { q ->
                            Haptics.confirm()
                            OfflineCollections.download(p, q)
                            Toast.makeText(context, context.getString(R.string.download_notification_downloading), Toast.LENGTH_SHORT).show()
                        }
                    }
                    if (onSpotify && !genreFiltered && SmartShuffle.canPlay(p.uri)) ImmersiveCircleButton(
                        icon = Icons.Rounded.AutoAwesome,
                        contentDescription = stringResource(R.string.smart_shuffle_title),
                        onClick = onToggleSmart,
                        tint = if (smart) Immersive.Accent else Immersive.Text,
                    )
                    if (onSpotify && moving != null) ImmersiveCircleButton(
                        icon = Icons.Rounded.DragHandle,
                        contentDescription = stringResource(if (moving) R.string.done else R.string.edit_playlist_items_move_chip),
                        onClick = onMove,
                        tint = if (moving) Immersive.Accent else Immersive.Text,
                    )
                }
                if (onShare != null) ImmersiveCircleButton(
                    icon = Icons.Rounded.Share,
                    contentDescription = stringResource(R.string.context_menu_share),
                    onClick = onShare,
                    tint = Immersive.Text,
                )
            }
        }
    } else if (onShare != null) {
        Spacer(Modifier.height(14.dp))
        ImmersiveCircleButton(
            icon = Icons.Rounded.Share,
            contentDescription = stringResource(R.string.context_menu_share),
            onClick = onShare,
            tint = Immersive.Text,
        )
    }
}

/** The Liked Songs artwork: purple-to-blue gradient with a white heart. */
@Composable
private fun LikedSleeve(modifier: Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(ContextSleeveShape)
            .background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)))),
    ) {
        Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.fillMaxSize(0.4f))
    }
}

/**
 * The download button of an album / playlist: an arrow, a progress ring while songs download, then
 * a bin once all of them are on the phone (tap = remove the downloads). The Classic button's
 * states in a round 44 dp button.
 */
@Composable
private fun DownloadCircle(downloaded: Int, total: Int, busy: Boolean, kept: Boolean, onClick: () -> Unit) {
    val all = kept && !busy
    Box(
        modifier = Modifier
            .immersiveClickable(onClick = onClick)
            .size(44.dp)
            .clip(CircleShape)
            .background(Immersive.Raised),
        contentAlignment = Alignment.Center,
    ) {
        when {
            all -> Icon(
                Icons.Rounded.DeleteOutline,
                stringResource(R.string.context_menu_undownload),
                tint = Immersive.Accent,
                modifier = Modifier.size(22.dp),
            )
            busy -> if (total > 0) CircularProgressIndicator(
                progress = { downloaded.toFloat() / total },
                color = Immersive.Accent,
                trackColor = Immersive.Separator,
                strokeWidth = 2.dp,
                modifier = Modifier.size(22.dp),
            ) else CircularProgressIndicator(color = Immersive.Accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            else -> Icon(
                Icons.Rounded.Download,
                stringResource(R.string.context_menu_download),
                tint = Immersive.Text,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
