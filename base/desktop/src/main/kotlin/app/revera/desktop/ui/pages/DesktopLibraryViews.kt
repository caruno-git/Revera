/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.launch

@Composable
internal fun PlaylistsGridView(
    playlists: List<DesktopPlaylistSummary>,
    likedTracks: List<DesktopAudioTrack>,
    rawEmpty: Boolean,
    filterQuery: String,
    pinnedSet: Set<String>,
    accountMode: DesktopAccountMode,
    isSignedIn: Boolean,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val likedTitle = strings.t("nav.liked_songs")
    val showLikedHero = (filterQuery.isBlank() || "liked songs".contains(filterQuery, ignoreCase = true) || likedTitle.contains(filterQuery, ignoreCase = true)) &&
        (likedTracks.isNotEmpty() || accountMode != DesktopAccountMode.NONE)

    if (playlists.isEmpty() && !showLikedHero) {
        LibraryEmptyView(
            categoryLabel = strings.t("library.tab_playlists"),
            rawEmpty = rawEmpty,
            filterQuery = filterQuery,
            isSignedIn = isSignedIn,
            isPlaylistsTab = true,
            navigator = navigator,
            onClearFilter = onClearFilter,
            onRefresh = onRefresh,
        )
        return
    }
    val gridState = rememberLazyGridState()
    val source = if (accountMode == DesktopAccountMode.YTMUSIC) DesktopTrackSource.YTMUSIC else DesktopTrackSource.SPOTIFY_WEB

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(180.dp),
            contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (showLikedHero) {
                item(key = "pl-liked-hero", span = { GridItemSpan(minOf(2, maxLineSpan)) }) {
                    LikedSongsHeroCard(
                        likedTracks = likedTracks,
                        onOpen = {
                            navigator.navigate(DesktopRoute.ContextDetail(LIKED_SONGS_URI, MediaKind.COLLECTION, likedTitle))
                        },
                        onPlay = {
                            scope.launch {
                                if (likedTracks.isNotEmpty()) {
                                    services.playback.setShuffle(false)
                                    services.playback.play(likedTracks.first(), likedTracks)
                                } else {
                                    services.playback.playContext(LIKED_SONGS_URI)
                                }
                            }
                        },
                    )
                }
            }
            items(items = playlists, key = { "pl:${it.uri}" }) { playlist ->
                val pinned = playlist.pinned || playlist.uri in pinnedSet
                val subtitle = buildList {
                    playlist.owner?.takeIf { it.isNotBlank() }?.let { add(it) }
                    if (playlist.trackCount > 0) {
                        add(if (playlist.trackCount == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", playlist.trackCount))
                    }
                }.joinToString(" · ").ifBlank { strings.t("kind.playlist") }
                val cardItem = DesktopMediaItem(playlist.uri, MediaKind.PLAYLIST, playlist.name, subtitle, playlist.imageUrl, source = source)
                DesktopMediaCard(
                    item = cardItem,
                    services = services,
                    isPinned = pinned,
                    onTogglePin = {
                        scope.launch {
                            runTrackAction(navigator, "Failed to update pin") { services.library.togglePinPlaylist(playlist.uri) }
                        }
                    },
                    onClick = { navigator.navigate(DesktopRoute.ContextDetail(playlist.uri, MediaKind.PLAYLIST, playlist.name)) },
                    onPlay = {
                        scope.launch {
                            runTrackAction(navigator, "Could not start playlist") { services.playback.playContext(playlist.uri) }
                        }
                    },
                )
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(gridState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun LikedSongsHeroCard(
    likedTracks: List<DesktopAudioTrack>,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fabProgress by animateFloatAsState(
        targetValue = if (hovered) 1f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else tween(180, easing = ReveraEaseOut),
        label = "likedHeroFab",
    )
    val previewLine = remember(likedTracks) {
        likedTracks.take(5).joinToString("  •  ") { tr ->
            if (tr.artist.isNotBlank()) "${tr.artist} - ${tr.title}" else tr.title
        }
    }
    val emptyPreview = if (strings.isRussian) {
        "\u0417\u0434\u0435\u0441\u044C \u043F\u043E\u044F\u0432\u044F\u0442\u0441\u044F \u0442\u0440\u0435\u043A\u0438, \u043A\u043E\u0442\u043E\u0440\u044B\u043C \u0432\u044B \u043F\u043E\u0441\u0442\u0430\u0432\u0438\u0442\u0435 \u043B\u0430\u0439\u043A."
    } else {
        "Tracks you like will appear right here."
    }
    val cardShape = RoundedCornerShape(14.dp)
    val heroGradient = remember(palette.surface, palette.accent) {
        Brush.linearGradient(
            listOf(
                palette.accent.copy(alpha = 0.24f),
                palette.accent.copy(alpha = 0.08f),
                Color.Transparent,
            ),
        )
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(238.dp)
            .clip(cardShape)
            .background(palette.surface)
            .background(heroGradient)
            .then(if (palette.isAmoled) Modifier.border(width = 1.dp, color = palette.border, shape = cardShape) else Modifier)
            .hoverable(interaction)
            .clickable(onClick = onOpen)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(22.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = previewLine.ifBlank { emptyPreview },
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.88f),
            )
            Column(modifier = Modifier.padding(end = 56.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(palette.accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(DesktopReveraIcons.FavoriteFilled, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                    }
                    Text(strings.t("nav.liked_songs"), color = palette.textPrimary, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                }
                Text(
                    text = if (likedTracks.size == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", likedTracks.size),
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                )
            }
        }
        if (fabProgress > 0.02f) {
            Surface(
                shape = CircleShape,
                color = palette.accent,
                contentColor = palette.onAccent,
                shadowElevation = if (palette.liteGpuMode) 0.dp else 8.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(44.dp)
                    .graphicsLayer {
                        alpha = fabProgress
                        if (!palette.liteGpuMode) {
                            translationY = (1f - fabProgress) * 10f
                        }
                    }
                    .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                    .pointerHoverIcon(PointerIcon.Hand),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(DesktopReveraIcons.Play, strings.t("hero.play"), tint = palette.onAccent, modifier = Modifier.size(21.dp))
                }
            }
        }
    }
}

@Composable
internal fun LikedSongsView(
    tracks: List<DesktopAudioTrack>,
    rawEmpty: Boolean,
    filterQuery: String,
    isSignedIn: Boolean,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    if (tracks.isEmpty()) {
        LibraryEmptyView(
            categoryLabel = strings.t("library.tab_liked"),
            rawEmpty = rawEmpty,
            filterQuery = filterQuery,
            isSignedIn = isSignedIn,
            isPlaylistsTab = false,
            navigator = navigator,
            onClearFilter = onClearFilter,
            onRefresh = onRefresh,
        )
        return
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (tracks.size == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", tracks.size),
                color = palette.textSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                HeroTooltip(text = strings.t("library.play_all")) {
                    Surface(
                        shape = CircleShape,
                        color = palette.accent,
                        contentColor = palette.onAccent,
                        shadowElevation = if (palette.liteGpuMode) 0.dp else 4.dp,
                        modifier = Modifier
                            .size(44.dp)
                            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode) {
                                scope.launch {
                                    services.playback.setShuffle(false)
                                    services.playback.play(tracks.first(), tracks)
                                }
                            }
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(DesktopReveraIcons.Play, strings.t("library.play_all"), tint = palette.onAccent, modifier = Modifier.size(21.dp))
                        }
                    }
                }
                HeroTooltip(text = strings.t("library.shuffle_all")) {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.Shuffle,
                        contentDescription = strings.t("library.shuffle_all"),
                        onClick = {
                            scope.launch {
                                val sh = tracks.shuffled()
                                services.playback.setShuffle(true)
                                services.playback.play(sh.first(), sh)
                            }
                        },
                        size = 38.dp,
                        iconSize = 19.dp,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.surfaceRaised)
                            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, CircleShape) else Modifier),
                    )
                }
            }
        }
        DesktopTrackTable(tracks = tracks, services = services, navigator = navigator, showAddedAt = true, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun MediaItemsGridView(
    label: String,
    items: List<DesktopMediaItem>,
    rawEmpty: Boolean,
    filterQuery: String,
    isSignedIn: Boolean,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    if (items.isEmpty()) {
        LibraryEmptyView(
            categoryLabel = label,
            rawEmpty = rawEmpty,
            filterQuery = filterQuery,
            isSignedIn = isSignedIn,
            isPlaylistsTab = false,
            navigator = navigator,
            onClearFilter = onClearFilter,
            onRefresh = onRefresh,
        )
        return
    }
    val gridState = rememberLazyGridState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(180.dp),
            contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items = items, key = { "$label:${it.uri}" }) { item ->
                DesktopMediaCard(
                    item = item,
                    services = services,
                    onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                    onPlay = { scope.launch { playMediaItem(item, services) } },
                )
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(gridState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
internal fun LibraryEmptyView(
    categoryLabel: String,
    rawEmpty: Boolean,
    filterQuery: String,
    isSignedIn: Boolean,
    isPlaylistsTab: Boolean,
    navigator: DesktopNavigator,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    val strings = LocalReveraStrings.current
    when {
        !rawEmpty && filterQuery.isNotBlank() -> DesktopEmptyState(
            title = "\"$filterQuery\"",
            detail = if (strings.isRussian) {
                "\u041D\u0435\u0442 \u0441\u043E\u0432\u043F\u0430\u0434\u0435\u043D\u0438\u0439 \u0432 \u0440\u0430\u0437\u0434\u0435\u043B\u0435 «$categoryLabel»."
            } else {
                "No matches in $categoryLabel."
            },
            actionLabel = strings.t("common.clear_filter"),
            onAction = onClearFilter,
        )

        isSignedIn && isPlaylistsTab -> DesktopEmptyState(
            title = if (strings.isRussian) "\u041F\u043E\u043A\u0430 \u043D\u0435\u0442 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442\u043E\u0432" else "No playlists yet",
            detail = if (strings.isRussian) {
                "\u0421\u043E\u0437\u0434\u0430\u0439\u0442\u0435 \u043F\u0435\u0440\u0432\u044B\u0439 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442, \u0447\u0442\u043E\u0431\u044B \u0441\u043E\u0431\u0438\u0440\u0430\u0442\u044C \u0442\u0440\u0435\u043A\u0438 \u043F\u043E\u0434 \u043B\u044E\u0431\u043E\u0435 \u043D\u0430\u0441\u0442\u0440\u043E\u0435\u043D\u0438\u0435."
            } else {
                "Create your first playlist to organize tracks for every mood."
            },
            actionLabel = strings.t("library.create_playlist"),
            onAction = { navigator.openCreatePlaylistDialog() },
        )

        isSignedIn -> DesktopEmptyState(
            title = if (strings.isRussian) "\u0420\u0430\u0437\u0434\u0435\u043B «$categoryLabel» \u043F\u043E\u043A\u0430 \u043F\u0443\u0441\u0442" else "No $categoryLabel yet",
            detail = if (strings.isRussian) {
                "\u041E\u0442\u043A\u0440\u043E\u0439\u0442\u0435 \u0433\u043B\u0430\u0432\u043D\u0443\u044E, \u0447\u0442\u043E\u0431\u044B \u043D\u0430\u0445\u043E\u0434\u0438\u0442\u044C \u0438 \u0441\u043E\u0445\u0440\u0430\u043D\u044F\u0442\u044C \u043C\u0443\u0437\u044B\u043A\u0443 \u0432 \u0441\u0432\u043E\u044E \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0443."
            } else {
                "Explore Home to discover and save music to your library."
            },
            actionLabel = if (strings.isRussian) "\u041D\u0430 \u0433\u043B\u0430\u0432\u043D\u0443\u044E" else "Explore Home",
            onAction = { navigator.navigate(DesktopRoute.Home) },
        )

        else -> DesktopEmptyState(
            title = categoryLabel,
            detail = strings.t("library.signin_detail"),
            actionLabel = strings.t("common.refresh"),
            onAction = onRefresh,
        )
    }
}
