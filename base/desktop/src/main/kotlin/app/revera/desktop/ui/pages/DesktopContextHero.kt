/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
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
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

private val HeroPrimaryShape = RoundedCornerShape(12.dp)
private val HeroControlShape = RoundedCornerShape(10.dp)
private val HeroTooltipShape = RoundedCornerShape(6.dp)

@Composable
internal fun DesktopContextHero(
    page: DesktopContextPage,
    services: DesktopAppServices,
    isPlayingContext: Boolean,
    shuffleActive: Boolean,
    savedState: Boolean,
    isPinned: Boolean,
    refreshing: Boolean,
    descriptionExpanded: Boolean,
    onToggleDescription: () -> Unit,
    onPlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleFollow: () -> Unit,
    onDownloadAll: () -> Unit,
    onStartRadio: () -> Unit,
    onTogglePin: () -> Unit,
    onRenamePlaylist: (String) -> Unit,
    onDeletePlaylist: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val isLikedCollection = page.uri == LIKED_SONGS_URI || page.kind == MediaKind.COLLECTION
    val bitmap = if (isLikedCollection) null else rememberDesktopArtwork(page.imageUrl ?: page.headerImageUrl, page.tracks.firstOrNull()?.localPath, services)
    val dominant = remember(page.uri, bitmap, isLikedCollection, palette.surfaceRaised) {
        if (isLikedCollection) LIKED_SONGS_ACCENT else DesktopArtworkLoader.extractAccentColor(page.uri, bitmap) ?: palette.surfaceRaised
    }
    val heroTint by animateColorAsState(
        targetValue = DesktopArtworkLoader.headerTint(dominant, darkenAmount = 0.36f),
        animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 800),
        label = "contextHeroTint",
    )
    val totalDurationMs = remember(page.tracks) { page.tracks.sumOf { it.durationMs.coerceAtLeast(0L) } }
    val artworkShape = if (page.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(12.dp)
    var showRenameDialog by remember(page.uri) { mutableStateOf(false) }
    var showDeleteDialog by remember(page.uri) { mutableStateOf(false) }
    var overflowExpanded by remember(page.uri) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to heroTint.copy(alpha = if (palette.isAmoled) 0.56f else 0.78f),
                    0.68f to heroTint.copy(alpha = 0.24f),
                    1f to Color.Transparent,
                ),
            )
            .padding(start = 26.dp, end = 32.dp, top = 26.dp, bottom = 20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                val artMod = Modifier.size(208.dp).shadow(18.dp, artworkShape)
                if (isLikedCollection) {
                    DesktopLikedSongsCover(size = 208.dp, shape = artworkShape, modifier = artMod)
                } else {
                    DesktopArtworkBox(page.imageUrl ?: page.headerImageUrl, page.tracks.firstOrNull()?.localPath, services, page.title, artMod, artworkShape, page.kind)
                }
                Spacer(Modifier.width(24.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(mediaKindLabel(page.kind).uppercase(Locale.ROOT), color = palette.textPrimary.copy(alpha = 0.84f), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = page.title.ifBlank { "Untitled" },
                        color = palette.textPrimary,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.8).sp,
                        lineHeight = 42.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val metaParts = buildList {
                        page.subtitle?.takeIf { it.isNotBlank() }?.let { add(it) }
                        page.monthlyListeners?.takeIf { it > 0L }?.let { ml ->
                            if (page.subtitle?.contains("monthly", ignoreCase = true) != true) add("${formatCompactCount(ml)} monthly listeners")
                        }
                        page.followersCount?.takeIf { it > 0L }?.let { fl -> add("${formatCompactCount(fl)} followers") }
                        if (page.tracks.isNotEmpty()) add(if (page.tracks.size == 1) "1 track" else "${page.tracks.size} tracks")
                        if (totalDurationMs > 0L) add(formatDurationMs(totalDurationMs))
                    }
                    if (metaParts.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(metaParts.joinToString(" · "), color = palette.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val desc = page.description?.trim().orEmpty()
                    if (desc.isNotEmpty() && page.kind != MediaKind.ARTIST) {
                        Spacer(Modifier.height(8.dp))
                        Text(desc, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = if (descriptionExpanded) 10 else 2, overflow = TextOverflow.Ellipsis)
                        if (desc.length > 140) {
                            Text(
                                text = if (descriptionExpanded) "Show less" else "Show more",
                                color = palette.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 3.dp).clickable(onClick = onToggleDescription).pointerHoverIcon(PointerIcon.Hand),
                            )
                        }
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                HeroPlayButton(isPlaying = isPlayingContext, onClick = onPlay)
                HeroTooltip(text = "Toggle shuffle") {
                    HeroActionIconButton(
                        icon = DesktopReveraIcons.Shuffle,
                        contentDescription = "Toggle shuffle",
                        active = shuffleActive,
                        isToggle = true,
                        onClick = onToggleShuffle,
                    )
                }
                if (!isLikedCollection) {
                    val followLabel = when {
                        page.kind == MediaKind.ARTIST && savedState -> "Following"
                        page.kind == MediaKind.ARTIST -> "Follow"
                        savedState -> "Saved"
                        else -> "Save"
                    }
                    HeroFollowButton(label = followLabel, saved = savedState, onClick = onToggleFollow)
                }
                Box {
                    HeroTooltip(text = "More options") {
                        HeroActionIconButton(
                            icon = Icons.Rounded.MoreHoriz,
                            contentDescription = "More options",
                            active = overflowExpanded,
                            accentWhenActive = false,
                            onClick = { overflowExpanded = true },
                        )
                    }
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        containerColor = palette.surfaceRaised,
                        shape = HeroControlShape,
                        border = BorderStroke(1.dp, palette.border),
                    ) {
                        val itemColors = MenuDefaults.itemColors(
                            textColor = palette.textPrimary,
                            leadingIconColor = palette.textSecondary,
                        )
                        val canStartRadio = !isLikedCollection && (
                            page.kind == MediaKind.ARTIST ||
                                page.kind == MediaKind.ALBUM ||
                                page.kind == MediaKind.PLAYLIST ||
                                page.kind == MediaKind.TRACK
                            )
                        if (canStartRadio) {
                            DropdownMenuItem(
                                text = { Text("Start Radio", fontSize = 13.sp) },
                                leadingIcon = { Icon(DesktopReveraIcons.Radio, contentDescription = null, modifier = Modifier.size(17.dp)) },
                                colors = itemColors,
                                onClick = { overflowExpanded = false; onStartRadio() },
                            )
                        }
                        if (page.tracks.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text("Download All", fontSize = 13.sp) },
                                leadingIcon = { Icon(DesktopReveraIcons.Downloads, contentDescription = null, modifier = Modifier.size(17.dp)) },
                                colors = itemColors,
                                onClick = { overflowExpanded = false; onDownloadAll() },
                            )
                        }
                        if (page.kind == MediaKind.PLAYLIST && !isLikedCollection) {
                            DropdownMenuItem(
                                text = { Text(if (isPinned) "Unpin Playlist" else "Pin Playlist", fontSize = 13.sp) },
                                leadingIcon = { Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(17.dp)) },
                                colors = itemColors,
                                onClick = { overflowExpanded = false; onTogglePin() },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Refresh metadata", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp)) },
                            enabled = !refreshing,
                            colors = itemColors,
                            onClick = { overflowExpanded = false; onRefresh() },
                        )
                        if (page.editable) {
                            HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 4.dp))
                            DropdownMenuItem(
                                text = { Text("Rename Playlist", fontSize = 13.sp) },
                                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(17.dp)) },
                                colors = itemColors,
                                onClick = { overflowExpanded = false; showRenameDialog = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete Playlist", fontSize = 13.sp) },
                                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(17.dp)) },
                                colors = MenuDefaults.itemColors(textColor = palette.destructive, leadingIconColor = palette.destructive),
                                onClick = { overflowExpanded = false; showDeleteDialog = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        RenamePlaylistDialog(page.title, onDismiss = { showRenameDialog = false }, onConfirm = { next -> showRenameDialog = false; onRenamePlaylist(next) })
    }
    if (showDeleteDialog) {
        DeletePlaylistDialog(page.title, onDismiss = { showDeleteDialog = false }, onConfirm = { showDeleteDialog = false; onDeletePlaylist() })
    }
}

@Composable
private fun HeroPlayButton(isPlaying: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val container by animateColorAsState(
        targetValue = if (hovered) palette.accent.copy(alpha = 0.90f) else palette.accent,
        animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 140),
        label = "heroPlayBg",
    )
    Surface(
        shape = HeroPrimaryShape,
        color = container,
        contentColor = palette.onAccent,
        shadowElevation = if (palette.liteGpuMode) 0.dp else 6.dp,
        modifier = Modifier
            .height(44.dp)
            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            ReveraGlyphSwap(targetState = isPlaying, liteGpuMode = palette.liteGpuMode) { playing ->
                Icon(
                    imageVector = if (playing) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                    contentDescription = null,
                    tint = palette.onAccent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(if (isPlaying) "Pause" else "Play", color = palette.onAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeroTooltip(text: String, content: @Composable () -> Unit) {
    val palette = LocalReveraPalette.current
    TooltipArea(
        tooltip = {
            Surface(
                color = palette.surfaceRaised,
                shape = HeroTooltipShape,
                border = BorderStroke(1.dp, palette.border),
                shadowElevation = 4.dp,
            ) {
                Text(text, color = palette.textPrimary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp))
            }
        },
        delayMillis = 450,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 16.dp)),
        content = content,
    )
}

@Composable
private fun HeroActionIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    isToggle: Boolean = false,
    accentWhenActive: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val useAccent = active && accentWhenActive
    val fillColor by animateColorAsState(
        targetValue = when {
            useAccent && hovered && enabled -> palette.accent.copy(alpha = 0.24f)
            useAccent -> palette.accent.copy(alpha = 0.16f)
            (active || hovered) && enabled -> Color.White.copy(alpha = 0.15f)
            else -> Color.White.copy(alpha = 0.08f)
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 140),
        label = "heroIconBtnBg",
    )
    val borderColor = if (useAccent) palette.accent.copy(alpha = 0.45f) else palette.border
    val tint = when {
        !enabled -> palette.textMuted
        useAccent -> palette.accent
        else -> palette.textPrimary
    }
    Box(
        modifier = Modifier
            .size(40.dp)
            .reveraPressable(pressedScale = 0.93f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(HeroControlShape)
            .background(fillColor)
            .border(1.dp, borderColor, HeroControlShape)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .semantics { if (isToggle) stateDescription = if (active) "On" else "Off" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(19.dp))
    }
}

@Composable
private fun HeroFollowButton(label: String, saved: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bgColor by animateColorAsState(
        targetValue = if (hovered) Color.White.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.08f),
        animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 140),
        label = "heroFollowBg",
    )
    Row(
        modifier = Modifier
            .height(40.dp)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(HeroControlShape)
            .background(bgColor)
            .border(1.dp, palette.border, HeroControlShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        ReveraGlyphSwap(targetState = saved, liteGpuMode = palette.liteGpuMode) { isSaved ->
            Icon(
                imageVector = if (isSaved) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite,
                contentDescription = null,
                tint = if (isSaved) palette.accent else palette.textPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.width(7.dp))
        Text(label, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RenamePlaylistDialog(initialName: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val palette = LocalReveraPalette.current
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text("Rename Playlist", color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("Playlist name", color = palette.textMuted) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary,
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = palette.border,
                    cursorColor = palette.accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { DesktopPrimaryButton("Save", enabled = name.trim().isNotEmpty(), onClick = { onConfirm(name.trim()) }) },
        dismissButton = { DesktopSecondaryButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
private fun DeletePlaylistDialog(playlistName: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val palette = LocalReveraPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text("Delete Playlist", color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = { Text("Are you sure you want to delete \"$playlistName\"? This action cannot be undone.", color = palette.textSecondary, fontSize = 13.sp, lineHeight = 19.sp) },
        confirmButton = { DesktopSecondaryButton("Delete", destructive = true, onClick = onConfirm) },
        dismissButton = { DesktopSecondaryButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
fun DesktopCategoryPage(
    route: DesktopRoute.Category,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    var page by remember(route.uri) { mutableStateOf<DesktopContextPage?>(null) }
    var loading by remember(route.uri) { mutableStateOf(true) }
    var loadError by remember(route.uri) { mutableStateOf<String?>(null) }
    var refreshNonce by remember(route.uri) { mutableIntStateOf(0) }

    LaunchedEffect(route.uri, refreshNonce) {
        loading = true
        loadError = null
        try {
            val loaded = services.library.loadCategory(route.uri, route.title)
            page = loaded
            loadError = loaded.error
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Failed to load category."
        } finally {
            loading = false
        }
    }

    val currentPage = page
    val items = currentPage?.relatedItems.orEmpty()
    val gridState = rememberLazyGridState()
    val heroTint by animateColorAsState(
        targetValue = DesktopArtworkLoader.headerTint(palette.accent, 0.35f),
        animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 800),
        label = "categoryHeroTint",
    )

    Box(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
        when {
            loading && currentPage == null -> DesktopLoadingState("Loading ${route.title}…", detail = "Fetching curated playlists")
            loadError != null && items.isEmpty() -> DesktopErrorState("Could not load ${route.title}", loadError.orEmpty(), onRetry = { refreshNonce += 1 })
            else -> {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(180.dp),
                    contentPadding = PaddingValues(start = 26.dp, end = 32.dp, top = 0.dp, bottom = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "cat-hero", span = { GridItemSpan(maxLineSpan) }) {
                        val bannerShape = RoundedCornerShape(16.dp)
                        val bannerMod = Modifier.clip(bannerShape).background(Brush.horizontalGradient(listOf(heroTint.copy(alpha = 0.72f), palette.surface)))
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 10.dp).then(bannerMod).padding(horizontal = 28.dp, vertical = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("CATEGORY", color = palette.textPrimary.copy(alpha = 0.78f), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                            Text(currentPage?.title?.ifBlank { route.title } ?: route.title, color = palette.textPrimary, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
                            if (items.isNotEmpty()) Text("${items.size} curated collections", color = palette.textSecondary, fontSize = 13.sp)
                        }
                    }
                    if (items.isEmpty()) {
                        item(key = "cat-empty", span = { GridItemSpan(maxLineSpan) }) {
                            DesktopEmptyState("No playlists in ${route.title}", "Try refreshing or browse another category.", actionLabel = "Refresh", onAction = { refreshNonce += 1 })
                        }
                    } else {
                        items(items = items, key = { "cat-item:${it.uri}" }) { item ->
                            DesktopMediaCard(
                                item = item,
                                services = services,
                                onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                                onPlay = { scope.launch { playMediaItem(item, services) } },
                            )
                        }
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(gridState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp),
                )
            }
        }
    }
}
