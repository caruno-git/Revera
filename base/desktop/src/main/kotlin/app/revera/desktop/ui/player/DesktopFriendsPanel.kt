/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val LIVE_LISTENING_WINDOW_MS = 15L * 60L * 1_000L
private val FriendInlineLinkShape = RoundedCornerShape(6.dp)

@Composable
fun DesktopFriendsPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val friends by services.library.friendActivity.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val listState = rememberLazyListState()

    var refreshing by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }

    val refreshFriends: () -> Unit = {
        scope.launch {
            refreshing = true
            loadError = null
            try {
                services.library.refreshFriendActivity()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("FriendsPanel", "Could not refresh friend activity: ${e.message}")
                val msg = if (s.isRussian) {
                    "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0430\u043A\u0442\u0438\u0432\u043D\u043E\u0441\u0442\u044C \u0434\u0440\u0443\u0437\u0435\u0439"
                } else {
                    "Could not refresh friend activity"
                }
                loadError = msg
                navigator.showStatus(msg)
            } finally {
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshFriends()
    }

    val subtitle = when {
        accountMode != DesktopAccountMode.SPOTIFY -> if (s.isRussian) "\u041D\u0443\u0436\u0435\u043D \u0430\u043A\u043A\u0430\u0443\u043D\u0442 Spotify" else "Spotify account required"
        friends.isEmpty() -> if (s.isRussian) "\u041D\u0435\u0442 \u0430\u043A\u0442\u0438\u0432\u043D\u044B\u0445 \u0441\u043B\u0443\u0448\u0430\u0442\u0435\u043B\u0435\u0439" else "No active listeners"
        friends.size == 1 -> if (s.isRussian) "1 \u0434\u0440\u0443\u0433 \u043E\u043D\u043B\u0430\u0439\u043D" else "1 friend active"
        else -> if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u043D\u043E \u0434\u0440\u0443\u0437\u0435\u0439: ${friends.size}" else "${friends.size} friends active"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        SidePanelHeader(
            title = s.t("panel.friends_title"),
            subtitle = subtitle,
            showCloseButton = showCloseButton,
            onClose = { navigator.closeRightPanel() },
            actions = {
                if (refreshing) {
                    Box(
                        modifier = Modifier.size(34.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            color = palette.accent,
                            strokeWidth = 2.dp,
                            trackColor = sidePanelHairlineColor(palette),
                            gapSize = 0.dp,
                        )
                    }
                } else {
                    SidePanelIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = s.t("common.refresh"),
                        onClick = refreshFriends,
                        size = 34.dp,
                        iconSize = 18.dp,
                    )
                }
            },
        )

        if (friends.isEmpty()) {
            val err = loadError
            val emptyMod = Modifier.weight(1f).fillMaxWidth()
            when {
                refreshing -> DesktopListSkeleton(
                    rowCount = 6,
                    showLeadingArtwork = true,
                    modifier = emptyMod.padding(horizontal = 16.dp, vertical = 14.dp),
                )

                err != null -> SidePanelEmptyState(
                    title = if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u043D\u043E\u0441\u0442\u044C \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u0430" else "Friend activity unavailable",
                    body = err,
                    actionLabel = s.t("common.retry"),
                    actionIcon = Icons.Rounded.Refresh,
                    onAction = refreshFriends,
                    modifier = emptyMod,
                )

                accountMode != DesktopAccountMode.SPOTIFY -> SidePanelEmptyState(
                    title = if (s.isRussian) "\u0412\u043E\u0439\u0434\u0438\u0442\u0435 \u0432 Spotify" else "Sign in with Spotify",
                    body = if (s.isRussian) {
                        "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0430\u043A\u043A\u0430\u0443\u043D\u0442 Spotify \u0432 \u043D\u0430\u0441\u0442\u0440\u043E\u0439\u043A\u0430\u0445, \u0447\u0442\u043E\u0431\u044B \u0432\u0438\u0434\u0435\u0442\u044C, \u0447\u0442\u043E \u0441\u0435\u0439\u0447\u0430\u0441 \u0441\u043B\u0443\u0448\u0430\u044E\u0442 \u0434\u0440\u0443\u0437\u044C\u044F."
                    } else {
                        "Connect a Spotify account in Settings to see live listening activity from friends you follow."
                    },
                    icon = DesktopReveraIcons.Friends,
                    actionLabel = s.t("nav.settings"),
                    onAction = { navigator.navigate(DesktopRoute.Settings) },
                    modifier = emptyMod,
                )

                else -> SidePanelEmptyState(
                    title = if (s.isRussian) "\u041F\u043E\u043A\u0430 \u043D\u0435\u0442 \u0430\u043A\u0442\u0438\u0432\u043D\u043E\u0441\u0442\u0438" else "No friend activity yet",
                    body = if (s.isRussian) {
                        "\u0414\u0440\u0443\u0437\u044C\u044F, \u0434\u0435\u043B\u044F\u0449\u0438\u0435\u0441\u044F \u0438\u0441\u0442\u043E\u0440\u0438\u0435\u0439 \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0438\u0432\u0430\u043D\u0438\u044F \u0432 Spotify, \u043F\u043E\u044F\u0432\u044F\u0442\u0441\u044F \u0437\u0434\u0435\u0441\u044C, \u043A\u043E\u0433\u0434\u0430 \u0432\u043A\u043B\u044E\u0447\u0430\u0442 \u043C\u0443\u0437\u044B\u043A\u0443."
                    } else {
                        "Friends who share their listening activity on Spotify appear here when they play tracks."
                    },
                    icon = DesktopReveraIcons.Friends,
                    actionLabel = s.t("common.refresh"),
                    actionIcon = Icons.Rounded.Refresh,
                    actionEnabled = !refreshing,
                    onAction = refreshFriends,
                    modifier = emptyMod,
                )
            }
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val activeError = loadError
                    if (!activeError.isNullOrBlank()) {
                        item(key = "friends-error") {
                            SidePanelInlineErrorBanner(
                                message = activeError,
                                actionLabel = s.t("common.retry"),
                                onAction = refreshFriends,
                                modifier = Modifier.padding(bottom = 10.dp),
                            )
                        }
                    }

                    items(
                        count = friends.size,
                        key = { idx -> "${friends[idx].userUri}:${friends[idx].trackUri}:$idx" },
                    ) { idx ->
                        val activity = friends[idx]
                        if (idx > 0) SidePanelHairline()
                        FriendActivityRow(
                            activity = activity,
                            services = services,
                            onPlayTrack = {
                                scope.launch {
                                    try {
                                        services.playback.play(activity.toAudioTrack())
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        services.logger.warn("FriendsPanel", "Could not play ${activity.trackTitle}: ${e.message}")
                                        navigator.showStatus(
                                            if (s.isRussian) {
                                                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0432\u043A\u043B\u044E\u0447\u0438\u0442\u044C «${activity.trackTitle}»"
                                            } else {
                                                "Could not play \"${activity.trackTitle}\""
                                            },
                                        )
                                    }
                                }
                            },
                            onOpenArtist = { artist -> navigator.navigate(DesktopRoute.Search(initialQuery = artist)) },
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
                            onOpenAlbumSearch = { album -> navigator.navigate(DesktopRoute.Search(initialQuery = album)) },
                        )
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun FriendActivityRow(
    activity: DesktopFriendActivity,
    services: DesktopAppServices,
    onPlayTrack: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenContext: (String, String) -> Unit,
    onOpenAlbumSearch: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val avatar = rememberDesktopArtwork(coverUrl = activity.userAvatarUrl, services = services)
    val initial = activity.userName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val relativeTime = remember(activity.timestampMs, s.isRussian) {
        formatRelativeTimeAgo(activity.timestampMs, isRussian = s.isRussian)
    }
    val liveListening = remember(activity.timestampMs) { isFriendRecentlyActive(activity.timestampMs) }

    val trackInteraction = remember { MutableInteractionSource() }
    val trackHovered by trackInteraction.collectIsHoveredAsState()
    var trackFocused by remember { mutableStateOf(false) }
    val trackHighlighted = trackHovered || isKeyboardFocusVisible(trackFocused)

    val dotCutoutColor = if (palette.isImmersive) Color(0xFF121218) else palette.sidebar

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(modifier = Modifier.size(36.dp)) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(sidePanelTonalFill(palette))
                    .border(0.5.dp, sidePanelHairlineColor(palette), CircleShape),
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
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (liveListening) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotCutoutColor)
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(palette.accent),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = activity.userName,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (relativeTime.isNotEmpty()) {
                    Text(
                        text = relativeTime,
                        color = palette.textMuted,
                        style = TextStyle(
                            fontSize = 11.sp,
                            fontFeatureSettings = DesktopTabularNumsFeature,
                        ),
                        maxLines = 1,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(SidePanelButtonShape)
                    .background(if (trackHighlighted) sidePanelHoverFill() else Color.Transparent)
                    .sidePanelFocusRing(trackFocused, SidePanelButtonShape, palette.accent)
                    .hoverable(trackInteraction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .onFocusChanged { trackFocused = it.isFocused }
                    .clickable(
                        interactionSource = trackInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onPlayTrack,
                    )
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopTrackArtwork(
                    coverUrl = activity.albumImageUrl,
                    localPath = null,
                    services = services,
                    size = 28.dp,
                    cornerRadius = 4.dp,
                    contentDescription = "Play ${activity.trackTitle}",
                    borderColor = Color.Transparent,
                )
                Text(
                    text = activity.trackTitle,
                    color = palette.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (trackHighlighted) TextDecoration.Underline else TextDecoration.None,
                    modifier = Modifier.weight(1f),
                )
                if (trackHighlighted) {
                    Icon(
                        imageVector = DesktopReveraIcons.Play,
                        contentDescription = "Play ${activity.trackTitle}",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            if (activity.artistName.isNotBlank()) {
                FriendLinkRow(
                    label = activity.artistName,
                    icon = null,
                    textColor = palette.textSecondary,
                    onClick = { onOpenArtist(activity.artistName) },
                )
            }

            val contextName = activity.contextName?.takeIf { it.isNotBlank() }
            val contextUri = activity.contextUri?.takeIf { it.isNotBlank() }
            val albumName = activity.albumName?.takeIf { it.isNotBlank() }
            if (contextName != null && contextUri != null) {
                val contextIcon = when (MediaKind.of(contextUri)) {
                    MediaKind.ALBUM -> DesktopReveraIcons.Albums
                    MediaKind.ARTIST -> DesktopReveraIcons.Artists
                    else -> DesktopReveraIcons.Playlists
                }
                FriendLinkRow(
                    label = contextName,
                    icon = contextIcon,
                    textColor = palette.textMuted,
                    onClick = { onOpenContext(contextUri, contextName) },
                )
            } else if (albumName != null) {
                FriendLinkRow(
                    label = albumName,
                    icon = DesktopReveraIcons.Albums,
                    textColor = palette.textMuted,
                    onClick = { onOpenAlbumSearch(albumName) },
                )
            }
        }
    }
}

@Composable
private fun FriendLinkRow(
    label: String,
    icon: ImageVector?,
    textColor: Color,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val active = hovered || isKeyboardFocusVisible(focused)

    Row(
        modifier = Modifier
            .clip(FriendInlineLinkShape)
            .sidePanelFocusRing(focused, FriendInlineLinkShape, palette.accent)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) palette.textPrimary else textColor,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = label,
            color = if (active) palette.textPrimary else textColor,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textDecoration = if (active) TextDecoration.Underline else TextDecoration.None,
        )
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

internal fun isFriendRecentlyActive(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (timestampMs <= 0L) return false
    val diffMs = nowMs - timestampMs
    return diffMs in 0L..LIVE_LISTENING_WINDOW_MS
}

internal fun formatRelativeTimeAgo(
    timestampMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    isRussian: Boolean = false,
): String {
    if (timestampMs <= 0L) return ""
    val diffSec = ((nowMs - timestampMs).coerceAtLeast(0L)) / 1_000L
    return when {
        diffSec < 60L -> if (isRussian) "\u0422\u043E\u043B\u044C\u043A\u043E \u0447\u0442\u043E" else "Just now"
        diffSec < 3_600L -> if (isRussian) "${diffSec / 60L} \u043C\u0438\u043D \u043D\u0430\u0437\u0430\u0434" else "${diffSec / 60L}m ago"
        diffSec < 86_400L -> if (isRussian) "${diffSec / 3_600L} \u0447 \u043D\u0430\u0437\u0430\u0434" else "${diffSec / 3_600L}h ago"
        else -> if (isRussian) "${diffSec / 86_400L} \u0434 \u043D\u0430\u0437\u0430\u0434" else "${diffSec / 86_400L}d ago"
    }
}
