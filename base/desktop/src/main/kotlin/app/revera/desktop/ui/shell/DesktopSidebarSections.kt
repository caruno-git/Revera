/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.look.DesktopDownloadsCover
import app.revera.desktop.ui.look.DesktopLocalFilesCover
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CoroutineScope

private const val LIKED_SONGS_URI = "spotify:collection:tracks"
private val PlaylistCoverShape = RoundedCornerShape(7.dp)
private val FooterPillShape = RoundedCornerShape(12.dp)
private val ObsidianTileColor = Color(0xFF1D1D24)
private val PlaceholderTileColor = Color(0xFF24242E)
private val NeutralTileBorderColor = Color.White.copy(alpha = 0.14f)
private val PlaceholderTextColor = Color(0xFFF4F4F8)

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
    localTracksCount: Int,
    downloadsCount: Int,
    downloadBadge: SidebarBadge?,
    collapsed: Boolean,
    currentRoute: DesktopRoute,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
    onCreatePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    playlistsCollapsed: Boolean = false,
    onTogglePlaylistsCollapsed: () -> Unit = {},
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val likedTitle = strings.t("nav.liked_songs")
    val localTitle = strings.t("nav.local_files")
    val downloadsTitle = strings.t("nav.downloads")
    val likedSelected = (currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == LIKED_SONGS_URI) ||
        (currentRoute is DesktopRoute.Library && currentRoute.tab == DesktopLibraryTab.LIKED)
    val likedSubtitle = if (likedCount == 1) strings.t("nav.song_one") else strings.tf("nav.song_many", likedCount)
    val localSubtitle = when (localTracksCount) {
        0 -> strings.t("nav.local_library")
        1 -> strings.t("nav.local_track_one")
        else -> strings.tf("nav.local_track_many", localTracksCount)
    }
    val downloadsSubtitle = when {
        downloadBadge != null -> strings.t("nav.active_queue")
        downloadsCount == 1 -> strings.t("nav.offline_track_one")
        downloadsCount > 1 -> strings.tf("nav.offline_track_many", downloadsCount)
        else -> strings.t("nav.offline_library")
    }
    val coverSize = if (collapsed) 38.dp else 34.dp

    Column(modifier = modifier.padding(top = 2.dp)) {
        if (collapsed) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                SidebarCreatePlaylistButton(onClick = onCreatePlaylist)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 10.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SidebarPlaylistsHeaderToggle(
                    title = strings.t("nav.playlists"),
                    playlistsCollapsed = playlistsCollapsed,
                    onClick = onTogglePlaylistsCollapsed,
                )
                SidebarCreatePlaylistButton(onClick = onCreatePlaylist)
            }
        }

        AnimatedVisibility(
            visible = collapsed || !playlistsCollapsed,
            enter = if (palette.liteGpuMode) fadeIn(tween(0)) else expandVertically(tween(180)) + fadeIn(tween(150)),
            exit = if (palette.liteGpuMode) fadeOut(tween(0)) else shrinkVertically(tween(160)) + fadeOut(tween(120)),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(if (collapsed) 6.dp else 2.dp),
            ) {
                item(key = "pinned-liked-songs") {
                    SidebarMediaRow(
                        likedTitle, likedSubtitle, pinned = true, selected = likedSelected, collapsed = collapsed,
                        accessibilityLabel = "$likedTitle, $likedSubtitle",
                        onClick = { navigator.navigate(DesktopRoute.ContextDetail(LIKED_SONGS_URI, MediaKind.COLLECTION, likedTitle)) },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxSize().clip(PlaylistCoverShape)
                                .background(ObsidianTileColor)
                                .border(width = 1.dp, color = palette.accent.copy(alpha = 0.35f), shape = PlaylistCoverShape),
                        ) {
                            Icon(DesktopReveraIcons.FavoriteFilled, null, tint = palette.accent, modifier = Modifier.size(if (collapsed) 18.dp else 16.dp))
                        }
                    }
                }
                item(key = "pinned-local-files") {
                    SidebarMediaRow(
                        localTitle, localSubtitle, pinned = true, selected = currentRoute is DesktopRoute.LocalFiles, collapsed = collapsed,
                        accessibilityLabel = "$localTitle, $localSubtitle",
                        onClick = { navigator.navigate(DesktopRoute.LocalFiles) },
                    ) { DesktopLocalFilesCover(size = coverSize, shape = PlaylistCoverShape) }
                }
                item(key = "pinned-downloads") {
                    SidebarMediaRow(
                        downloadsTitle, downloadsSubtitle, pinned = true, selected = currentRoute is DesktopRoute.Downloads, collapsed = collapsed,
                        accessibilityLabel = if (downloadBadge != null) "$downloadsTitle (${downloadBadge.text})" else downloadsTitle,
                        badge = downloadBadge,
                        onClick = { navigator.navigate(DesktopRoute.Downloads) },
                    ) { DesktopDownloadsCover(size = coverSize, shape = PlaylistCoverShape) }
                }

                items(playlists, key = { it.uri }) { playlist ->
                    val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == playlist.uri
                    val isPinned = playlist.pinned || playlist.uri in pinnedUris
                    val mediaItem = remember(playlist) {
                        DesktopMediaItem(playlist.uri, MediaKind.PLAYLIST, playlist.name, playlist.owner, playlist.imageUrl)
                    }
                    DesktopMediaContextMenu(item = mediaItem, services = services, navigator = navigator, scope = scope) {
                        val artwork = rememberDesktopArtwork(coverUrl = playlist.imageUrl, services = services)
                        val owner = playlist.owner
                        val subtitle = remember(playlist.trackCount, owner, strings) {
                            when {
                                playlist.trackCount == 1 -> strings.t("nav.song_one")
                                playlist.trackCount > 1 -> strings.tf("nav.song_many", playlist.trackCount)
                                !owner.isNullOrBlank() -> owner
                                else -> ""
                            }
                        }
                        SidebarMediaRow(
                            title = playlist.name, subtitle = subtitle, pinned = isPinned, selected = isSelected,
                            collapsed = collapsed, accessibilityLabel = playlist.name,
                            onClick = { navigator.navigate(DesktopRoute.ContextDetail(playlist.uri, MediaKind.PLAYLIST, playlist.name)) },
                        ) { PlaylistCoverThumbnail(name = playlist.name, artwork = artwork) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarPlaylistsHeaderToggle(title: String, playlistsCollapsed: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val a11yLabel = if (playlistsCollapsed) strings.t("nav.expand_playlists") else strings.t("nav.collapse_playlists")
    val tint = if (hovered) palette.textPrimary else palette.textSecondary

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(SidebarItemShape)
            .background(if (hovered) Color.White.copy(alpha = 0.06f) else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = a11yLabel }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(start = 10.dp, end = 6.dp, top = 3.dp, bottom = 3.dp),
    ) {
        Text(text = title, color = tint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Icon(
            imageVector = if (playlistsCollapsed) Icons.Rounded.ChevronRight else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun SidebarCreatePlaylistButton(onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val createLabel = strings.t("nav.create_playlist")

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (hovered) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), CircleShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = createLabel }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(Icons.Rounded.Add, null, tint = if (hovered) palette.textPrimary else palette.textSecondary, modifier = Modifier.size(18.dp))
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
    badge: SidebarBadge? = null,
    cover: @Composable () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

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
                            focused || selected -> Modifier.border(1.5.dp, palette.accent, PlaylistCoverShape)
                            hovered -> Modifier.border(1.dp, Color.White.copy(alpha = 0.32f), PlaylistCoverShape)
                            else -> Modifier
                        },
                    )
                    .hoverable(interactionSource)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = accessibilityLabel; this.selected = selected }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
            ) {
                cover()
                if (badge != null) {
                    Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(8.dp).clip(CircleShape).background(badge.background))
                }
            }
        }
        return
    }

    val rowBg by animateColorAsState(
        targetValue = when {
            selected -> Color.White.copy(alpha = if (palette.isImmersive) 0.13f else 0.10f)
            hovered -> Color.White.copy(alpha = 0.06f)
            else -> Color.Transparent
        },
        animationSpec = tween(if (palette.liteGpuMode) 0 else 130),
        label = "sidebarMediaBg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(SidebarItemShape)
            .background(rowBg)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = accessibilityLabel; this.selected = selected }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(34.dp).clip(PlaylistCoverShape).background(palette.surface)) {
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (pinned) {
                        Icon(Icons.Rounded.PushPin, null, tint = palette.textMuted, modifier = Modifier.size(10.dp))
                    }
                    if (subtitle.isNotEmpty()) {
                        Text(subtitle, color = palette.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (badge != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.clip(SidebarBadgeShape).background(badge.background).padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(badge.text, color = badge.content, fontSize = 10.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
            }
        }
    }
}

@Composable
private fun PlaylistCoverThumbnail(name: String, artwork: ImageBitmap?) {
    if (artwork != null) {
        Image(artwork, null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.High, modifier = Modifier.fillMaxSize())
    } else {
        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString()
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().clip(PlaylistCoverShape).background(PlaceholderTileColor)
                .border(1.dp, NeutralTileBorderColor, PlaylistCoverShape),
        ) {
            if (initial != null) {
                Text(initial, color = PlaceholderTextColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            } else {
                Icon(DesktopReveraIcons.Playlists, null, tint = PlaceholderTextColor, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun SidebarAccountFooter(
    authState: DesktopAuthState,
    accountMode: DesktopAccountMode,
    onboardingCompleted: Boolean,
    settingsSelected: Boolean,
    collapsed: Boolean,
    services: DesktopAppServices,
    onAccountClick: () -> Unit,
    onSettingsClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val summary = remember(authState, accountMode, onboardingCompleted, palette, strings) {
        resolveAccountSummary(authState, accountMode, onboardingCompleted, palette, strings)
    }
    val accountA11y = "${summary.title}, ${summary.subtitle}, ${strings.t("nav.account_switch")}"
    val avatarBitmap = rememberDesktopArtwork(coverUrl = summary.avatarUrl, services = services)

    if (collapsed) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SidebarSettingsGearButton(selected = settingsSelected, onClick = onSettingsClick)
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            var focused by remember { mutableStateOf(false) }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(40.dp).clip(FooterPillShape)
                    .background(if (hovered) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.04f))
                    .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), FooterPillShape) else Modifier)
                    .hoverable(interaction).onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = accountA11y }.pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onAccountClick),
            ) { AccountAvatarBadge(avatarBitmap, summary.initial, summary.statusColor, sizeDp = 28) }
        }
        return
    }

    val profileInteraction = remember { MutableInteractionSource() }
    val profileHovered by profileInteraction.collectIsHoveredAsState()
    var profileFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).height(50.dp)
            .clip(FooterPillShape).background(Color.White.copy(alpha = 0.05f)).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f).height(38.dp).clip(SidebarItemShape)
                .background(if (profileHovered) Color.White.copy(alpha = 0.07f) else Color.Transparent)
                .then(if (profileFocused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape) else Modifier)
                .hoverable(profileInteraction).onFocusChanged { profileFocused = it.isFocused }
                .semantics { contentDescription = accountA11y }.pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onAccountClick)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            AccountAvatarBadge(avatarBitmap, summary.initial, summary.statusColor, sizeDp = 28)
            Column(modifier = Modifier.weight(1f)) {
                Text(summary.title, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(summary.subtitle, color = palette.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        SidebarSettingsGearButton(selected = settingsSelected, onClick = onSettingsClick)
    }
}

@Composable
private fun SidebarSettingsGearButton(selected: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val settingsLabel = LocalReveraStrings.current.t("nav.settings")
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val animDuration = if (palette.liteGpuMode) 0 else 140
    val bg by animateColorAsState(
        targetValue = when {
            selected -> palette.accent.copy(alpha = 0.20f)
            hovered -> Color.White.copy(alpha = 0.11f)
            else -> Color.Transparent
        },
        animationSpec = tween(animDuration),
        label = "settingsGearBg",
    )
    val tint by animateColorAsState(
        targetValue = when {
            selected -> palette.accent
            hovered -> palette.textPrimary
            else -> palette.textSecondary
        },
        animationSpec = tween(animDuration),
        label = "settingsGearTint",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(34.dp).clip(CircleShape).background(bg)
            .then(if (focused) Modifier.border(1.5.dp, palette.accent, CircleShape) else Modifier)
            .hoverable(interaction).onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = settingsLabel; this.selected = selected }.pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) { Icon(Icons.Rounded.Settings, null, tint = tint, modifier = Modifier.size(18.dp)) }
}

@Composable
internal fun AccountAvatarBadge(bitmap: ImageBitmap?, initial: String?, accentColor: Color, sizeDp: Int) {
    val palette = LocalReveraPalette.current
    val useNeutralFallback = accentColor == palette.accent || accentColor == palette.surfaceHover || accentColor == palette.surfaceRaised
    val bgColor = if (bitmap != null || useNeutralFallback) palette.surfaceRaised else accentColor
    val contentColor = if (useNeutralFallback) palette.textPrimary else readableInkOn(accentColor)
    val borderModifier = if (bitmap == null && useNeutralFallback) Modifier.border(1.dp, NeutralTileBorderColor, CircleShape) else Modifier
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(sizeDp.dp).clip(CircleShape).background(bgColor).then(borderModifier),
    ) {
        when {
            bitmap != null -> Image(bitmap, null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.High, modifier = Modifier.fillMaxSize())
            !initial.isNullOrBlank() -> Text(initial, color = contentColor, fontSize = (sizeDp * 0.44f).sp, fontWeight = FontWeight.Bold)
            else -> Icon(Icons.Rounded.Person, null, tint = contentColor, modifier = Modifier.size((sizeDp * 0.6f).dp))
        }
    }
}

private fun resolveAccountSummary(
    authState: DesktopAuthState,
    accountMode: DesktopAccountMode,
    onboardingCompleted: Boolean,
    palette: DesktopUiPalette,
    strings: ReveraStrings,
): AccountSummaryUi = when (authState) {
    is DesktopAuthState.Connected -> {
        val provider = providerLabel(authState.mode, strings)
        val title = authState.accountName.ifBlank { provider }
        AccountSummaryUi(title, provider, authState.avatarUrl, title.trim().firstOrNull()?.uppercaseChar()?.toString(), palette.surfaceRaised)
    }
    is DesktopAuthState.LaunchingBrowser -> AccountSummaryUi(strings.t("nav.account_signing_in"), authState.browserName.ifBlank { providerLabel(authState.mode, strings) }, null, null, palette.warning)
    is DesktopAuthState.AwaitingLogin -> AccountSummaryUi(strings.t("nav.account_awaiting"), providerLabel(authState.mode, strings), null, null, palette.warning)
    is DesktopAuthState.AwaitingPassQr -> AccountSummaryUi(strings.t("nav.account_qr_title"), strings.t("nav.account_qr_sub"), null, "Q", palette.warning)
    is DesktopAuthState.Error -> AccountSummaryUi(strings.t("nav.account_issue"), strings.t("nav.account_switch"), null, "!", palette.destructive)
    DesktopAuthState.SignedOut -> if (accountMode == DesktopAccountMode.NONE && onboardingCompleted) {
        AccountSummaryUi(strings.t("nav.account_local"), strings.t("nav.account_switch"), null, "L", palette.surfaceRaised)
    } else {
        AccountSummaryUi(strings.t("nav.account_signin"), strings.t("nav.account_signin_sub"), null, null, palette.surfaceRaised)
    }
}

internal fun providerLabel(mode: DesktopAccountMode, strings: ReveraStrings? = null): String = when (mode) {
    DesktopAccountMode.SPOTIFY -> "Spotify"
    DesktopAccountMode.YTMUSIC -> "YouTube Music"
    DesktopAccountMode.NONE -> strings?.t("nav.account_local") ?: "Local & Extensions"
}
