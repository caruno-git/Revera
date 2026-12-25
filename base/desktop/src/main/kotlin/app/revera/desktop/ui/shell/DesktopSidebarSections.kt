/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.ui.DesktopLibraryTab
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CoroutineScope

private val PlaylistCoverShape = RoundedCornerShape(6.dp)
private val LikedSongsGradient = Brush.linearGradient(
    colors = listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)),
)

private data class AccountSummaryUi(
    val title: String,
    val subtitle: String,
    val avatarUrl: String?,
    val initial: String?,
    val statusColor: Color,
)

@Composable
internal fun SidebarPlaylistsSection(
    playlists: List<DesktopPlaylistSummary>,
    pinnedUris: Set<String>,
    likedCount: Int,
    collapsed: Boolean,
    currentRoute: DesktopRoute,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
    onCreatePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val likedSelected = currentRoute is DesktopRoute.Library && currentRoute.tab == DesktopLibraryTab.LIKED
    val likedSubtitle = if (likedCount == 1) "1 song" else "$likedCount songs"

    Column(modifier = modifier.padding(top = 2.dp)) {
        if (collapsed) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            ) {
                SidebarCreatePlaylistButton(onClick = onCreatePlaylist)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 10.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SidebarSectionLabel(text = "Your Playlists")
                SidebarCreatePlaylistButton(onClick = onCreatePlaylist)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(if (collapsed) 6.dp else 2.dp),
        ) {
            item(key = "pinned-liked-songs") {
                SidebarMediaRow(
                    title = "Liked Songs",
                    subtitle = likedSubtitle,
                    pinned = true,
                    selected = likedSelected,
                    collapsed = collapsed,
                    accessibilityLabel = "Liked Songs, $likedSubtitle",
                    onClick = { navigator.navigate(DesktopRoute.Library(DesktopLibraryTab.LIKED)) },
                    cover = {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxSize().background(LikedSongsGradient),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Favorite,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(if (collapsed) 18.dp else 15.dp),
                            )
                        }
                    },
                )
            }

            items(playlists, key = { it.uri }) { playlist ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == playlist.uri
                val isPinned = playlist.pinned || playlist.uri in pinnedUris
                val mediaItem = remember(playlist) {
                    DesktopMediaItem(
                        uri = playlist.uri,
                        kind = MediaKind.PLAYLIST,
                        title = playlist.name,
                        subtitle = playlist.owner,
                        imageUrl = playlist.imageUrl,
                    )
                }
                DesktopMediaContextMenu(
                    item = mediaItem,
                    services = services,
                    navigator = navigator,
                    scope = scope,
                ) {
                    val artwork = rememberDesktopArtwork(coverUrl = playlist.imageUrl, services = services)
                    val owner = playlist.owner
                    val subtitle = remember(playlist.trackCount, owner) {
                        when {
                            playlist.trackCount > 0 -> "${playlist.trackCount} songs"
                            !owner.isNullOrBlank() -> owner
                            else -> ""
                        }
                    }
                    SidebarMediaRow(
                        title = playlist.name,
                        subtitle = subtitle,
                        pinned = isPinned,
                        selected = isSelected,
                        collapsed = collapsed,
                        accessibilityLabel = playlist.name,
                        onClick = {
                            navigator.navigate(
                                DesktopRoute.ContextDetail(
                                    uri = playlist.uri,
                                    kind = MediaKind.PLAYLIST,
                                    titleHint = playlist.name,
                                ),
                            )
                        },
                        cover = { PlaylistCoverThumbnail(name = playlist.name, artwork = artwork) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarCreatePlaylistButton(onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (hovered) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), CircleShape) else Modifier)
            .semantics { contentDescription = "Create playlist" }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = null,
            tint = if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SidebarMediaRow(
    title: String,
    subtitle: String,
    pinned: Boolean,
    selected: Boolean,
    collapsed: Boolean,
    accessibilityLabel: String,
    onClick: () -> Unit,
    cover: @Composable () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    if (collapsed) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(38.dp)
                    .clip(PlaylistCoverShape)
                    .background(palette.surfaceRaised)
                    .then(
                        when {
                            focused || selected -> Modifier.border(1.5.dp, Color.White.copy(alpha = 0.75f), PlaylistCoverShape)
                            hovered -> Modifier.border(1.dp, Color.White.copy(alpha = 0.30f), PlaylistCoverShape)
                            else -> Modifier
                        },
                    )
                    .semantics {
                        contentDescription = accessibilityLabel
                        this.selected = selected
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onClick),
            ) {
                cover()
            }
        }
        return
    }

    val rowBg = when {
        selected -> Color.White.copy(alpha = 0.10f)
        hovered -> Color.White.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(SidebarItemShape)
            .background(rowBg)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape) else Modifier)
            .semantics {
                contentDescription = accessibilityLabel
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(32.dp).clip(PlaylistCoverShape).background(palette.surface),
        ) {
            cover()
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (selected || hovered) palette.textPrimary else palette.textSecondary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (pinned || subtitle.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(11.dp),
                        )
                    }
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            color = palette.textMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistCoverThumbnail(
    name: String,
    artwork: ImageBitmap?,
) {
    val palette = LocalReveraPalette.current
    if (artwork != null) {
        Image(
            bitmap = artwork,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString()
        if (initial != null) {
            Text(text = initial, color = palette.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        } else {
            Icon(
                imageVector = Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
internal fun SidebarAccountFooter(
    authState: DesktopAuthState,
    accountMode: DesktopAccountMode,
    onboardingCompleted: Boolean,
    collapsed: Boolean,
    services: DesktopAppServices,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val summary = remember(authState, accountMode, onboardingCompleted, palette) {
        resolveAccountSummary(authState, accountMode, onboardingCompleted, palette)
    }
    val avatarBitmap = rememberDesktopArtwork(coverUrl = summary.avatarUrl, services = services)

    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val bg = if (hovered) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.03f)
        val cardModifier = Modifier
            .then(if (collapsed) Modifier.size(40.dp) else Modifier.fillMaxWidth().height(46.dp))
            .clip(SidebarItemShape)
            .background(bg)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape) else Modifier)
            .semantics {
                contentDescription = "Account: ${summary.title}, ${summary.subtitle}. Open account switcher"
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onClick)

        if (collapsed) {
            Box(contentAlignment = Alignment.Center, modifier = cardModifier) {
                AccountAvatarBadge(avatarBitmap, summary.initial, summary.statusColor, sizeDp = 28)
            }
        } else {
            Row(
                modifier = cardModifier.padding(horizontal = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AccountAvatarBadge(avatarBitmap, summary.initial, summary.statusColor, sizeDp = 28)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = summary.title,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = summary.subtitle,
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.SwapHoriz,
                    contentDescription = null,
                    tint = if (hovered) palette.textPrimary else palette.textMuted,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
internal fun AccountAvatarBadge(
    bitmap: ImageBitmap?,
    initial: String?,
    accentColor: Color,
    sizeDp: Int,
) {
    val palette = LocalReveraPalette.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(if (bitmap != null) palette.surfaceRaised else accentColor),
    ) {
        when {
            bitmap != null -> Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            !initial.isNullOrBlank() -> Text(
                text = initial,
                color = readableInkOn(accentColor),
                fontSize = (sizeDp * 0.44f).sp,
                fontWeight = FontWeight.Bold,
            )

            else -> Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = readableInkOn(accentColor),
                modifier = Modifier.size((sizeDp * 0.6f).dp),
            )
        }
    }
}

private fun resolveAccountSummary(
    authState: DesktopAuthState,
    accountMode: DesktopAccountMode,
    onboardingCompleted: Boolean,
    palette: DesktopUiPalette,
): AccountSummaryUi = when (authState) {
    is DesktopAuthState.Connected -> {
        val provider = providerLabel(authState.mode)
        val title = authState.accountName.ifBlank { provider }
        AccountSummaryUi(
            title = title,
            subtitle = provider,
            avatarUrl = authState.avatarUrl,
            initial = title.trim().firstOrNull()?.uppercaseChar()?.toString(),
            statusColor = palette.accent,
        )
    }

    is DesktopAuthState.LaunchingBrowser -> AccountSummaryUi(
        title = "Signing in...",
        subtitle = authState.browserName.ifBlank { providerLabel(authState.mode) },
        avatarUrl = null,
        initial = null,
        statusColor = palette.warning,
    )

    is DesktopAuthState.AwaitingLogin -> AccountSummaryUi(
        title = "Awaiting sign-in",
        subtitle = providerLabel(authState.mode),
        avatarUrl = null,
        initial = null,
        statusColor = palette.warning,
    )

    is DesktopAuthState.AwaitingPassQr -> AccountSummaryUi(
        title = "Phone pairing",
        subtitle = "Scan QR to connect",
        avatarUrl = null,
        initial = "Q",
        statusColor = palette.warning,
    )

    is DesktopAuthState.Error -> AccountSummaryUi(
        title = "Sign-in issue",
        subtitle = "Switch account",
        avatarUrl = null,
        initial = "!",
        statusColor = palette.destructive,
    )

    DesktopAuthState.SignedOut -> if (accountMode == DesktopAccountMode.NONE && onboardingCompleted) {
        AccountSummaryUi("Local & Extensions", "Switch account", null, "L", palette.surfaceHover)
    } else {
        AccountSummaryUi("Sign in", "Spotify, YTM, or Local", null, null, palette.surfaceHover)
    }
}

internal fun providerLabel(mode: DesktopAccountMode): String = when (mode) {
    DesktopAccountMode.SPOTIFY -> "Spotify"
    DesktopAccountMode.YTMUSIC -> "YouTube Music"
    DesktopAccountMode.NONE -> "Local & Extensions"
}
