/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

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
import androidx.compose.material3.LocalTextStyle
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
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.DesktopLocalFilesCover
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CoroutineScope

private const val LIKED_SONGS_URI = "spotify:collection:tracks"
private val PlaylistCoverShape = RoundedCornerShape(8.dp)
private val PlaceholderTileColor = Color(0xFF24242A)
private val LikedTileSurfaceColor = Color(0xFF202026)
private val PlaceholderTextColor = Color(0xFFF4F4F8)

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
    libraryLoading: Boolean,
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
        append(" \u00B7 ")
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
        collapsed -> 44.dp
        isClassicCard -> 46.dp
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

    val userListEmpty = when (filter) {
        SidebarLibraryFilter.ALL, SidebarLibraryFilter.PLAYLISTS -> filteredPlaylists.isEmpty()
        SidebarLibraryFilter.ARTISTS -> filteredArtists.isEmpty()
        SidebarLibraryFilter.ALBUMS -> filteredAlbums.isEmpty()
        SidebarLibraryFilter.PODCASTS -> filteredPodcasts.isEmpty()
    }
    val showLoadingSkeleton = libraryLoading && userListEmpty && searchQuery.isEmpty() && !collapsed

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(if (collapsed) 8.dp else 2.dp),
    ) {
        if (collapsed && !isClassicCard) {
            item(key = "immersive-rail-create") {
                val createLabel = strings.t("nav.create_playlist")
                val createInteraction = remember { MutableInteractionSource() }
                val createHovered by createInteraction.collectIsHoveredAsState()
                var createFocused by remember { mutableStateOf(false) }
                val showCreateFocus = isKeyboardFocusVisible(createFocused)
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(SidebarIconButtonShape)
                            .background(if (createHovered) palette.surfaceHover else palette.surfaceRaised)
                            .then(if (showCreateFocus) Modifier.border(2.dp, palette.accent, SidebarIconButtonShape) else Modifier)
                            .hoverable(createInteraction)
                            .onFocusChanged { createFocused = it.isFocused }
                            .semantics { contentDescription = createLabel }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .reveraPressable(pressedScale = 0.93f, liteGpuMode = palette.liteGpuMode, onClick = onCreatePlaylist),
                    ) {
                        Icon(DesktopReveraIcons.Add, null, tint = palette.textPrimary, modifier = Modifier.size(20.dp))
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
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(PlaylistCoverShape)
                            .background(LikedTileSurfaceColor),
                    ) {
                        Icon(DesktopReveraIcons.FavoriteFilled, null, tint = palette.accent, modifier = Modifier.size(if (collapsed) 20.dp else 21.dp))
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

        if (showLoadingSkeleton) {
            item(key = "sidebar-loading-skeleton") {
                DesktopListSkeleton(
                    rowCount = 5,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                )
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
                    val artwork = rememberDesktopArtwork(coverUrl = playlist.imageUrl, services = services, maxDimensionPx = 96)
                    val subtitle = remember(playlist.trackCount, playlist.owner, strings) {
                        val kind = strings.t("kind.playlist")
                        val tail = when {
                            !playlist.owner.isNullOrBlank() -> playlist.owner
                            playlist.trackCount == 1 -> strings.t("nav.song_one")
                            playlist.trackCount > 1 -> strings.tf("nav.song_many", playlist.trackCount)
                            else -> ""
                        }
                        if (tail.isNullOrBlank()) kind else "$kind \u00B7 $tail"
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
                DesktopMediaContextMenu(item = item, services = services, navigator = navigator, scope = scope) {
                    val artwork = rememberDesktopArtwork(coverUrl = item.imageUrl, services = services, maxDimensionPx = 96)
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
        }

        if (filter == SidebarLibraryFilter.ALBUMS) {
            items(filteredAlbums, key = { "alb:${it.uri}" }) { item ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == item.uri
                DesktopMediaContextMenu(item = item, services = services, navigator = navigator, scope = scope) {
                    val artwork = rememberDesktopArtwork(coverUrl = item.imageUrl, services = services, maxDimensionPx = 96)
                    val sub = item.subtitle?.takeIf { it.isNotBlank() }?.let { "${strings.t("kind.album")} \u00B7 $it" } ?: strings.t("kind.album")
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
        }

        if (filter == SidebarLibraryFilter.PODCASTS) {
            items(filteredPodcasts, key = { "pod:${it.uri}" }) { item ->
                val isSelected = currentRoute is DesktopRoute.ContextDetail && currentRoute.uri == item.uri
                DesktopMediaContextMenu(item = item, services = services, navigator = navigator, scope = scope) {
                    val artwork = rememberDesktopArtwork(coverUrl = item.imageUrl, services = services, maxDimensionPx = 96)
                    val sub = item.subtitle?.takeIf { it.isNotBlank() }?.let { "${strings.t("kind.show")} \u00B7 $it" } ?: strings.t("kind.show")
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
        }

        val noResults = !showLoadingSkeleton && when (filter) {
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
                    color = palette.textSecondary,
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
    val showFocus = isKeyboardFocusVisible(focused)

    if (collapsed) {
        val railBg = when {
            selected && hovered -> palette.surfaceHover
            selected -> palette.surfaceRaised
            hovered -> if (palette.isImmersive) Color.White.copy(alpha = 0.08f) else palette.surfaceHover.copy(alpha = 0.72f)
            else -> Color.Transparent
        }
        val railBorder = if (showFocus) {
            Modifier.border(2.dp, palette.accent, SidebarItemShape)
        } else {
            Modifier
        }
        TopBarTooltip(text = title) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(coverSize + 8.dp)
                        .clip(SidebarItemShape)
                        .background(railBg)
                        .then(railBorder)
                        .hoverable(interactionSource)
                        .onFocusChanged { focused = it.isFocused }
                        .semantics {
                            contentDescription = accessibilityLabel
                            this.selected = selected
                        }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(coverSize)
                            .clip(coverShape)
                            .background(palette.surfaceRaised),
                    ) {
                        cover()
                        if (badge != null) {
                            Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(7.dp).clip(CircleShape).background(badge.background))
                        }
                    }
                }
            }
        }
        return
    }

    val rowBg = when {
        selected && hovered -> palette.surfaceHover
        selected -> palette.surfaceRaised
        hovered -> if (palette.isImmersive) Color.White.copy(alpha = 0.08f) else palette.surfaceHover.copy(alpha = 0.72f)
        else -> Color.Transparent
    }
    val tabularStyle = LocalTextStyle.current.copy(fontFeatureSettings = DesktopTabularNumsFeature)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(coverSize + 12.dp)
            .clip(SidebarItemShape)
            .background(rowBg)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, SidebarItemShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = accessibilityLabel
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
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
                color = if (selected) palette.textPrimary else if (hovered) palette.textPrimary else palette.textPrimary.copy(alpha = 0.92f),
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (pinned || subtitle.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (pinned) {
                        Icon(
                            DesktopReveraIcons.Pin,
                            null,
                            tint = if (selected) palette.accent else palette.textSecondary,
                            modifier = Modifier.size(11.dp),
                        )
                    }
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = tabularStyle,
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (badge != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.clip(SidebarBadgeShape).background(badge.background).padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badge.text,
                    style = tabularStyle,
                    color = badge.content,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun SidebarArtworkThumb(name: String, artwork: ImageBitmap?, shape: Shape) {
    if (artwork != null) {
        Image(artwork, null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low, modifier = Modifier.fillMaxSize())
    } else {
        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString()
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().clip(shape).background(PlaceholderTileColor),
        ) {
            if (initial != null) {
                Text(initial, color = PlaceholderTextColor, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            } else {
                Icon(DesktopReveraIcons.Playlists, null, tint = PlaceholderTextColor, modifier = Modifier.size(18.dp))
            }
        }
    }
}
