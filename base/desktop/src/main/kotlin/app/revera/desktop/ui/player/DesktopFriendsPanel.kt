/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopFriendActivity
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DesktopFriendsPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val friends by services.library.friendActivity.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val listState = rememberLazyListState()

    var refreshing by remember { mutableStateOf(false) }

    val refreshFriends: () -> Unit = {
        scope.launch {
            refreshing = true
            try {
                services.library.refreshFriendActivity()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus("Could not refresh friend activity: ${e.message ?: "unknown error"}")
            } finally {
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshFriends()
    }

    val subtitle = when {
        accountMode != DesktopAccountMode.SPOTIFY -> "Spotify account required"
        friends.isEmpty() -> "No active listeners"
        friends.size == 1 -> "1 friend active"
        else -> "${friends.size} friends active"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surface),
    ) {
        DesktopDrawerHeader(
            title = "Friend Activity",
            subtitle = subtitle,
            showCloseButton = showCloseButton,
            onClose = { navigator.closeRightPanel() },
            actions = {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = palette.accent,
                        strokeWidth = 2.dp,
                        trackColor = palette.border,
                        gapSize = 0.dp,
                    )
                } else {
                    DesktopIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Refresh friend activity",
                        onClick = refreshFriends,
                        size = 30.dp,
                        iconSize = 17.dp,
                    )
                }
            },
        )

        if (friends.isEmpty()) {
            FriendsEmptyState(
                isSpotifyAccount = accountMode == DesktopAccountMode.SPOTIFY,
                refreshing = refreshing,
                onRefresh = refreshFriends,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        count = friends.size,
                        key = { idx -> "${friends[idx].userUri}:${friends[idx].trackUri}:$idx" },
                    ) { idx ->
                        val activity = friends[idx]
                        FriendActivityCard(
                            activity = activity,
                            services = services,
                            onPlayTrack = {
                                scope.launch {
                                    try {
                                        services.playback.play(activity.toAudioTrack())
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(
                                            "Could not play \"${activity.trackTitle}\": ${e.message ?: "unknown error"}",
                                        )
                                    }
                                }
                            },
                            onOpenContext = { ctxUri, title ->
                                val kind = MediaKind.of(ctxUri)
                                navigator.navigate(
                                    DesktopRoute.ContextDetail(
                                        uri = ctxUri,
                                        kind = if (kind == MediaKind.UNKNOWN) MediaKind.PLAYLIST else kind,
                                        titleHint = title,
                                    ),
                                )
                            },
                        )
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp, horizontal = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun FriendActivityCard(
    activity: DesktopFriendActivity,
    services: DesktopAppServices,
    onPlayTrack: () -> Unit,
    onOpenContext: (String, String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val avatar = rememberDesktopArtwork(coverUrl = activity.userAvatarUrl, services = services)
    val initial = activity.userName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val relativeTime = remember(activity.timestampMs) { formatRelativeTimeAgo(activity.timestampMs) }

    val trackInteraction = remember { MutableInteractionSource() }
    val trackHovered by trackInteraction.collectIsHoveredAsState()

    val ctxInteraction = remember { MutableInteractionSource() }
    val ctxHovered by ctxInteraction.collectIsHoveredAsState()

    Surface(
        color = palette.surfaceRaised.copy(alpha = 0.72f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, palette.border.copy(alpha = 0.85f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(palette.surfaceHover)
                        .border(1.dp, palette.border, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (avatar != null) {
                        Image(
                            bitmap = avatar,
                            contentDescription = activity.userName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            text = initial,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activity.userName,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (relativeTime.isNotEmpty()) {
                        Text(
                            text = relativeTime,
                            color = palette.textMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Clickable track row to play what the friend is listening to.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (trackHovered) palette.surfaceHover else Color.Transparent)
                    .hoverable(trackInteraction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(trackInteraction, indication = null, role = Role.Button, onClick = onPlayTrack)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                DesktopTrackArtwork(
                    coverUrl = activity.albumImageUrl,
                    localPath = null,
                    services = services,
                    size = 36.dp,
                    cornerRadius = 6.dp,
                    contentDescription = "Play ${activity.trackTitle}",
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activity.trackTitle,
                        color = if (trackHovered) palette.accent else palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = activity.artistName,
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Play track",
                    tint = if (trackHovered) palette.accent else palette.textMuted,
                    modifier = Modifier.size(18.dp),
                )
            }

            val contextName = activity.contextName?.takeIf { it.isNotBlank() }
            val contextUri = activity.contextUri?.takeIf { it.isNotBlank() }
            if (contextName != null && contextUri != null) {
                val contextIcon = when (MediaKind.of(contextUri)) {
                    MediaKind.ALBUM -> Icons.Rounded.Album
                    MediaKind.ARTIST -> Icons.Rounded.Person
                    else -> Icons.AutoMirrored.Rounded.QueueMusic
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (ctxHovered) palette.surfaceHover.copy(alpha = 0.7f) else Color.Transparent)
                        .hoverable(ctxInteraction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(ctxInteraction, indication = null, role = Role.Button) {
                            onOpenContext(contextUri, contextName)
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = contextIcon,
                        contentDescription = null,
                        tint = if (ctxHovered) palette.textPrimary else palette.textMuted,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = contextName,
                        color = if (ctxHovered) palette.textPrimary else palette.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun FriendsEmptyState(
    isSpotifyAccount: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.Group,
            contentDescription = null,
            tint = palette.textMuted,
            modifier = Modifier.size(36.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (isSpotifyAccount) "No friend activity yet" else "Sign in with Spotify",
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isSpotifyAccount) {
                "Friends who share their listening activity on Spotify will appear here as they play tracks."
            } else {
                "Connect a Spotify account in Settings to view live listening activity from friends you follow."
            },
            color = palette.textMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
        )
        if (isSpotifyAccount) {
            Spacer(Modifier.height(10.dp))
            TextButton(
                onClick = onRefresh,
                enabled = !refreshing,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (refreshing) "Refreshing..." else "Refresh",
                    color = palette.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun DesktopFriendActivity.toAudioTrack(): DesktopAudioTrack = DesktopAudioTrack(
    id = trackUri.substringAfterLast(':').ifBlank { trackUri },
    uri = trackUri,
    title = trackTitle,
    artist = artistName,
    album = albumName.orEmpty(),
    coverUrl = albumImageUrl,
    source = DesktopTrackSource.SPOTIFY_WEB,
)

internal fun formatRelativeTimeAgo(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return ""
    val diffSec = ((nowMs - timestampMs).coerceAtLeast(0L)) / 1_000L
    return when {
        diffSec < 60L -> "Just now"
        diffSec < 3_600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3_600L}h ago"
        else -> "${diffSec / 86_400L}d ago"
    }
}
