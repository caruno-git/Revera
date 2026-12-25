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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CoroutineScope

private val PlaylistCoverShape = RoundedCornerShape(6.dp)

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
    showingPinned: Boolean,
    collapsed: Boolean,
    currentRoute: DesktopRoute,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Column(modifier = modifier.padding(top = 10.dp)) {
        if (!collapsed) {
            SidebarSectionLabel(if (showingPinned) "Pinned Playlists" else "Playlists")
        }

        if (playlists.isEmpty()) {
            if (!collapsed) {
                Text(
                    text = "No playlists loaded yet.",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(if (collapsed) 6.dp else 2.dp),
        ) {
            items(playlists, key = { it.uri }) { playlist ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail &&
                    currentRoute.uri == playlist.uri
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
                    SidebarPlaylistRow(
                        playlist = playlist,
                        selected = isSelected,
                        collapsed = collapsed,
                        services = services,
                        onClick = {
                            navigator.navigate(
                                DesktopRoute.ContextDetail(
                                    uri = playlist.uri,
                                    kind = MediaKind.PLAYLIST,
                                    titleHint = playlist.name,
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarPlaylistRow(
    playlist: DesktopPlaylistSummary,
    selected: Boolean,
    collapsed: Boolean,
    services: DesktopAppServices,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val artwork = rememberDesktopArtwork(coverUrl = playlist.imageUrl, services = services)

    if (collapsed) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(38.dp)
                    .clip(PlaylistCoverShape)
                    .background(palette.surfaceRaised)
                    .then(
                        when {
                            focused -> Modifier.border(2.dp, Color.White, PlaylistCoverShape)
                            selected -> Modifier.border(2.dp, palette.accent, PlaylistCoverShape)
                            hovered -> Modifier.border(1.dp, palette.textSecondary, PlaylistCoverShape)
                            else -> Modifier.border(1.dp, palette.border, PlaylistCoverShape)
                        },
                    )
                    .semantics {
                        contentDescription = playlist.name
                        this.selected = selected
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    ),
            ) {
                PlaylistCoverThumbnail(name = playlist.name, artwork = artwork)
            }
        }
        return
    }

    val rowBg = when {
        selected -> palette.surfaceRaised
        hovered -> palette.surfaceHover
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(SidebarItemShape)
            .background(rowBg)
            .then(
                if (focused) Modifier.border(1.5.dp, palette.accent, SidebarItemShape)
                else Modifier,
            )
            .semantics {
                contentDescription = playlist.name
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(22.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(palette.accent),
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .clip(PlaylistCoverShape)
                .background(palette.surface),
        ) {
            PlaylistCoverThumbnail(name = playlist.name, artwork = artwork)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                color = if (selected || hovered) palette.textPrimary else palette.textSecondary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val owner = playlist.owner
            val meta = remember(playlist.trackCount, owner) {
                when {
                    playlist.trackCount > 0 -> "${playlist.trackCount} tracks"
                    !owner.isNullOrBlank() -> owner
                    else -> ""
                }
            }
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
            Text(
                text = initial,
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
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
        modifier = Modifier
            .fillMaxWidth()
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        val bg = if (hovered) palette.surfaceHover else palette.surface
        val cardModifier = Modifier
            .then(if (collapsed) Modifier.size(42.dp) else Modifier.fillMaxWidth().height(50.dp))
            .clip(SidebarItemShape)
            .background(bg)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) palette.accent else palette.border,
                shape = SidebarItemShape,
            )
            .semantics {
                contentDescription = "Account: ${summary.title}, ${summary.subtitle}. Open account switcher"
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )

        if (collapsed) {
            Box(contentAlignment = Alignment.Center, modifier = cardModifier) {
                AccountAvatarBadge(
                    bitmap = avatarBitmap,
                    initial = summary.initial,
                    accentColor = summary.statusColor,
                    sizeDp = 28,
                )
            }
        } else {
            Row(
                modifier = cardModifier.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AccountAvatarBadge(
                    bitmap = avatarBitmap,
                    initial = summary.initial,
                    accentColor = summary.statusColor,
                    sizeDp = 30,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = summary.title,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = summary.subtitle,
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.SwapHoriz,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(16.dp),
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

    DesktopAuthState.SignedOut -> {
        if (accountMode == DesktopAccountMode.NONE && onboardingCompleted) {
            AccountSummaryUi(
                title = "Local & Extensions",
                subtitle = "Switch account",
                avatarUrl = null,
                initial = "L",
                statusColor = palette.surfaceHover,
            )
        } else {
            AccountSummaryUi(
                title = "Sign in",
                subtitle = "Spotify, YTM, or Local",
                avatarUrl = null,
                initial = null,
                statusColor = palette.surfaceHover,
            )
        }
    }
}

internal fun providerLabel(mode: DesktopAccountMode): String = when (mode) {
    DesktopAccountMode.SPOTIFY -> "Spotify"
    DesktopAccountMode.YTMUSIC -> "YouTube Music"
    DesktopAccountMode.NONE -> "Local & Extensions"
}
