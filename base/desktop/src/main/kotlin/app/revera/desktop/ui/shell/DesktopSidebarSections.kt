/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.ui.DesktopLibraryTab
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopDownloadsCover
import app.revera.desktop.ui.look.DesktopLocalFilesCover
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CoroutineScope

private const val LIKED_SONGS_URI = "spotify:collection:tracks"
private val PlaylistCoverShape = RoundedCornerShape(4.dp)
private val PlaceholderTileColor = Color(0xFF28282E)
private val NeutralTileBorderColor = Color.White.copy(alpha = 0.10f)
private val PlaceholderTextColor = Color(0xFFF4F4F8)
private val LikedTileGradient = Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5)))

@Composable
internal fun SidebarLibraryMediaList(
    filter: SidebarLibraryFilter,
    searchQuery: String,
    playlists: List<DesktopPlaylistSummary>,
    savedArtists: List<DesktopMediaItem>,
    savedAlbums: List<DesktopMediaItem>,
    savedPodcasts: List<DesktopMediaItem>,
    pinnedUris: Set<String>,
    likedCount: Int,
    localTracksCount: Int,
    downloadsCount: Int,
    downloadBadge: SidebarBadge?,
    collapsed: Boolean,
    isClassicCard: Boolean,
    currentRoute: DesktopRoute,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
    onCreatePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val likedTitle = strings.t("nav.liked_songs")
    val localTitle = strings.t("nav.local_files")
    val downloadsTitle = strings.t("nav.downloads")
    val likedSelected = (currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == LIKED_SONGS_URI) ||
        (currentRoute is DesktopRoute.Library && currentRoute.tab == DesktopLibraryTab.LIKED)
    val likedSubtitle = buildString {
        append(strings.t("kind.playlist"))
        append(" · ")
        append(if (likedCount == 1) strings.t("nav.song_one") else strings.tf("nav.song_many", likedCount))
    }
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
    val coverSize = when {
        collapsed -> 46.dp
        isClassicCard -> 48.dp
        else -> 42.dp
    }

    val filteredPlaylists = remember(playlists, searchQuery) {
        if (searchQuery.isEmpty()) playlists else playlists.filter {
            it.name.contains(searchQuery, ignoreCase = true) || (it.owner?.contains(searchQuery, ignoreCase = true) == true)
        }
    }
    val filteredArtists = remember(savedArtists, searchQuery) { filterSidebarItems(savedArtists, searchQuery) }
    val filteredAlbums = remember(savedAlbums, searchQuery) { filterSidebarItems(savedAlbums, searchQuery) }
    val filteredPodcasts = remember(savedPodcasts, searchQuery) { filterSidebarItems(savedPodcasts, searchQuery) }

    val showPinned = filter == SidebarLibraryFilter.ALL || filter == SidebarLibraryFilter.PLAYLISTS
    val matchPinnedLiked = showPinned && (searchQuery.isEmpty() || likedTitle.contains(searchQuery, true) || "liked".contains(searchQuery, true))
    val matchPinnedLocal = filter == SidebarLibraryFilter.ALL && (searchQuery.isEmpty() || localTitle.contains(searchQuery, true))
    val matchPinnedDownloads = filter == SidebarLibraryFilter.ALL && (searchQuery.isEmpty() || downloadsTitle.contains(searchQuery, true))

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(if (collapsed) 8.dp else 2.dp),
    ) {
        if (collapsed && !isClassicCard) {
            item(key = "immersive-rail-create") {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(PlaylistCoverShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .reveraPressable(pressedScale = 0.93f, liteGpuMode = palette.liteGpuMode, onClick = onCreatePlaylist),
                    ) {
                        Icon(DesktopReveraIcons.Add, strings.t("nav.create_playlist"), tint = palette.textPrimary, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        if (matchPinnedLiked) {
            item(key = "pinned-liked-songs") {
                SidebarMediaRow(
                    title = likedTitle,
                    subtitle = likedSubtitle,
                    pinned = true,
                    selected = likedSelected,
                    collapsed = collapsed,
                    coverSize = coverSize,
                    coverShape = PlaylistCoverShape,
                    accessibilityLabel = "$likedTitle, $likedSubtitle",
                    onClick = { navigator.navigate(DesktopRoute.ContextDetail(LIKED_SONGS_URI, MediaKind.COLLECTION, likedTitle)) },
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxSize().clip(PlaylistCoverShape).background(LikedTileGradient),
                    ) {
                        Icon(DesktopReveraIcons.FavoriteFilled, null, tint = Color.White, modifier = Modifier.size(if (collapsed) 20.dp else 21.dp))
                    }
                }
            }
        }
        if (matchPinnedLocal) {
            item(key = "pinned-local-files") {
                SidebarMediaRow(
                    title = localTitle,
                    subtitle = localSubtitle,
                    pinned = true,
                    selected = currentRoute is DesktopRoute.LocalFiles,
                    collapsed = collapsed,
                    coverSize = coverSize,
                    coverShape = PlaylistCoverShape,
                    accessibilityLabel = "$localTitle, $localSubtitle",
                    onClick = { navigator.navigate(DesktopRoute.LocalFiles) },
                ) { DesktopLocalFilesCover(size = coverSize, shape = PlaylistCoverShape) }
            }
        }
        if (matchPinnedDownloads) {
            item(key = "pinned-downloads") {
                SidebarMediaRow(
                    title = downloadsTitle,
                    subtitle = downloadsSubtitle,
                    pinned = true,
                    selected = currentRoute is DesktopRoute.Downloads,
                    collapsed = collapsed,
                    coverSize = coverSize,
                    coverShape = PlaylistCoverShape,
                    accessibilityLabel = if (downloadBadge != null) "$downloadsTitle (${downloadBadge.text})" else downloadsTitle,
                    badge = downloadBadge,
                    onClick = { navigator.navigate(DesktopRoute.Downloads) },
                ) { DesktopDownloadsCover(size = coverSize, shape = PlaylistCoverShape) }
            }
        }

        if (filter == SidebarLibraryFilter.ALL || filter == SidebarLibraryFilter.PLAYLISTS) {
            items(filteredPlaylists, key = { "pl:${it.uri}" }) { playlist ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == playlist.uri
                val isPinned = playlist.pinned || playlist.uri in pinnedUris
                val mediaItem = remember(playlist) {
                    DesktopMediaItem(playlist.uri, MediaKind.PLAYLIST, playlist.name, playlist.owner, playlist.imageUrl)
                }
                DesktopMediaContextMenu(item = mediaItem, services = services, navigator = navigator, scope = scope) {
                    val artwork = rememberDesktopArtwork(coverUrl = playlist.imageUrl, services = services)
                    val subtitle = remember(playlist.trackCount, playlist.owner, strings) {
                        val kind = strings.t("kind.playlist")
                        val tail = when {
                            !playlist.owner.isNullOrBlank() -> playlist.owner
                            playlist.trackCount == 1 -> strings.t("nav.song_one")
                            playlist.trackCount > 1 -> strings.tf("nav.song_many", playlist.trackCount)
                            else -> ""
                        }
                        if (tail.isNullOrBlank()) kind else "$kind · $tail"
                    }
                    SidebarMediaRow(
                        title = playlist.name,
                        subtitle = subtitle,
                        pinned = isPinned,
                        selected = isSelected,
                        collapsed = collapsed,
                        coverSize = coverSize,
                        coverShape = PlaylistCoverShape,
                        accessibilityLabel = playlist.name,
                        onClick = { navigator.navigate(DesktopRoute.ContextDetail(playlist.uri, MediaKind.PLAYLIST, playlist.name)) },
                    ) { SidebarArtworkThumb(name = playlist.name, artwork = artwork, shape = PlaylistCoverShape) }
                }
            }
        }

        if (filter == SidebarLibraryFilter.ARTISTS) {
            items(filteredArtists, key = { "art:${it.uri}" }) { item ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == item.uri
                val artwork = rememberDesktopArtwork(coverUrl = item.imageUrl, services = services)
                SidebarMediaRow(
                    title = item.title,
                    subtitle = strings.t("kind.artist"),
                    pinned = false,
                    selected = isSelected,
                    collapsed = collapsed,
                    coverSize = coverSize,
                    coverShape = CircleShape,
                    accessibilityLabel = item.title,
                    onClick = { navigator.navigate(DesktopRoute.ContextDetail(item.uri, MediaKind.ARTIST, item.title)) },
                ) { SidebarArtworkThumb(name = item.title, artwork = artwork, shape = CircleShape) }
            }
        }

        if (filter == SidebarLibraryFilter.ALBUMS) {
            items(filteredAlbums, key = { "alb:${it.uri}" }) { item ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == item.uri
                val artwork = rememberDesktopArtwork(coverUrl = item.imageUrl, services = services)
                val sub = item.subtitle?.takeIf { it.isNotBlank() }?.let { "${strings.t("kind.album")} · $it" } ?: strings.t("kind.album")
                SidebarMediaRow(
                    title = item.title,
                    subtitle = sub,
                    pinned = false,
                    selected = isSelected,
                    collapsed = collapsed,
                    coverSize = coverSize,
                    coverShape = PlaylistCoverShape,
                    accessibilityLabel = item.title,
                    onClick = { navigator.navigate(DesktopRoute.ContextDetail(item.uri, MediaKind.ALBUM, item.title)) },
                ) { SidebarArtworkThumb(name = item.title, artwork = artwork, shape = PlaylistCoverShape) }
            }
        }

        if (filter == SidebarLibraryFilter.PODCASTS) {
            items(filteredPodcasts, key = { "pod:${it.uri}" }) { item ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == item.uri
                val artwork = rememberDesktopArtwork(coverUrl = item.imageUrl, services = services)
                val sub = item.subtitle?.takeIf { it.isNotBlank() }?.let { "${strings.t("kind.show")} · $it" } ?: strings.t("kind.show")
                SidebarMediaRow(
                    title = item.title,
                    subtitle = sub,
                    pinned = false,
                    selected = isSelected,
                    collapsed = collapsed,
                    coverSize = coverSize,
                    coverShape = PlaylistCoverShape,
                    accessibilityLabel = item.title,
                    onClick = { navigator.navigate(DesktopRoute.ContextDetail(item.uri, MediaKind.SHOW, item.title)) },
                ) { SidebarArtworkThumb(name = item.title, artwork = artwork, shape = PlaylistCoverShape) }
            }
        }

        val noResults = when (filter) {
            SidebarLibraryFilter.ALL -> !matchPinnedLiked && !matchPinnedLocal && !matchPinnedDownloads && filteredPlaylists.isEmpty()
            SidebarLibraryFilter.PLAYLISTS -> !matchPinnedLiked && filteredPlaylists.isEmpty()
            SidebarLibraryFilter.ARTISTS -> filteredArtists.isEmpty()
            SidebarLibraryFilter.ALBUMS -> filteredAlbums.isEmpty()
            SidebarLibraryFilter.PODCASTS -> filteredPodcasts.isEmpty()
        }
        if (noResults && !collapsed) {
            item(key = "sidebar-empty-filter") {
                Text(
                    text = strings.t("sidebar.empty_filter"),
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 18.dp),
                )
            }
        }
    }
}

private fun filterSidebarItems(items: List<DesktopMediaItem>, query: String): List<DesktopMediaItem> {
    if (query.isEmpty()) return items
    return items.filter {
        it.title.contains(query, ignoreCase = true) || (it.subtitle?.contains(query, ignoreCase = true) == true)
    }
}

@Composable
private fun SidebarMediaRow(
    title: String,
    subtitle: String,
    pinned: Boolean,
    selected: Boolean,
    collapsed: Boolean,
    coverSize: Dp,
    coverShape: Shape,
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
                    .size(coverSize)
                    .clip(coverShape)
                    .background(palette.surfaceRaised)
                    .then(
                        when {
                            focused || selected -> Modifier.border(2.dp, palette.accent, coverShape)
                            hovered -> Modifier.border(1.dp, Color.White.copy(alpha = 0.35f), coverShape)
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
            selected -> Color.White.copy(alpha = if (palette.isImmersive) 0.14f else 0.11f)
            hovered -> Color.White.copy(alpha = 0.06f)
            else -> Color.Transparent
        },
        animationSpec = tween(if (palette.liteGpuMode) 0 else 130),
        label = "sidebarMediaBg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(coverSize + 12.dp)
            .clip(SidebarItemShape)
            .background(rowBg)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), SidebarItemShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = accessibilityLabel; this.selected = selected }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.985f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(coverSize).clip(coverShape).background(palette.surface)) {
            cover()
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = if (selected) palette.accent else if (hovered) palette.textPrimary else palette.textPrimary.copy(alpha = 0.94f),
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (pinned || subtitle.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (pinned) {
                        Icon(DesktopReveraIcons.Pin, null, tint = palette.accent, modifier = Modifier.size(11.dp))
                    }
                    if (subtitle.isNotEmpty()) {
                        Text(subtitle, color = palette.textMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (badge != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.clip(SidebarBadgeShape).background(badge.background).padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(badge.text, color = badge.content, fontSize = 10.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
            }
        }
    }
}

@Composable
private fun SidebarArtworkThumb(name: String, artwork: ImageBitmap?, shape: Shape) {
    if (artwork != null) {
        Image(artwork, null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.High, modifier = Modifier.fillMaxSize())
    } else {
        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString()
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().clip(shape).background(PlaceholderTileColor)
                .border(1.dp, NeutralTileBorderColor, shape),
        ) {
            if (initial != null) {
                Text(initial, color = PlaceholderTextColor, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            } else {
                Icon(DesktopReveraIcons.Playlists, null, tint = PlaceholderTextColor, modifier = Modifier.size(18.dp))
            }
        }
    }
}
