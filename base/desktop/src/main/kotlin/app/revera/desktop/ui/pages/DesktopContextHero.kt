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
import androidx.compose.ui.text.style.TextDecoration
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val HeroMenuShape = RoundedCornerShape(10.dp)
private val HeroTooltipShape = RoundedCornerShape(6.dp)
private val ISO_DATE_PATTERN = Regex("""\d{4}-\d{2}-\d{2}(?:T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?)?""")

internal fun ReveraStrings.kindLabel(kind: MediaKind): String = when (kind) {
    MediaKind.TRACK -> t("kind.track")
    MediaKind.ALBUM -> t("kind.album")
    MediaKind.ARTIST -> t("kind.artist")
    MediaKind.PLAYLIST -> t("kind.playlist")
    MediaKind.COLLECTION -> t("kind.collection")
    MediaKind.SHOW -> t("kind.show")
    MediaKind.EPISODE -> t("kind.episode")
    MediaKind.AUDIOBOOK -> t("kind.audiobook")
    MediaKind.USER -> t("kind.user")
    else -> mediaKindLabel(kind)
}

private fun ReveraStrings.sanitizeReleaseDates(raw: String): String =
    ISO_DATE_PATTERN.replace(raw) { match -> formatReleaseDate(match.value) ?: match.value }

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
    onOpenArtist: ((uri: String?, name: String) -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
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

    val trackCountLabel = page.tracks.size.takeIf { it > 0 }?.let { count ->
        if (count == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", count)
    }
    val supportsCreatorRow = !isLikedCollection &&
        (page.kind == MediaKind.ALBUM || page.kind == MediaKind.TRACK || page.kind == MediaKind.PLAYLIST)
    val creatorName = if (supportsCreatorRow) {
        page.primaryArtistName?.trim()?.takeIf { it.isNotEmpty() } ?: page.subtitle?.trim()?.takeIf { it.isNotEmpty() }
    } else null
    val displayTitle = if (isLikedCollection) strings.t("nav.liked_songs") else page.title.ifBlank { strings.t("hero.untitled") }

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
                    DesktopArtworkBox(page.imageUrl ?: page.headerImageUrl, page.tracks.firstOrNull()?.localPath, services, displayTitle, artMod, artworkShape, page.kind)
                }
                Spacer(Modifier.width(24.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.kindLabel(page.kind).uppercase(strings.locale), color = palette.textPrimary.copy(alpha = 0.84f), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = displayTitle,
                        color = palette.textPrimary,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.8).sp,
                        lineHeight = 42.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (creatorName != null) {
                        val trailingMeta = buildList {
                            page.followersCount?.takeIf { it > 0L }?.let { add(strings.tf("now_playing.followers", strings.formatGroupedNumber(it))) }
                            trackCountLabel?.let { add(it) }
                            if (totalDurationMs > 0L) add(formatDurationMs(totalDurationMs))
                        }
                        Spacer(Modifier.height(10.dp))
                        HeroCreatorRow(
                            avatarUrl = page.primaryArtistAvatarUrl,
                            creatorName = creatorName,
                            trailingMeta = trailingMeta,
                            services = services,
                            onClickCreator = if (onOpenArtist != null) ({ onOpenArtist(page.primaryArtistUri, creatorName) }) else null,
                        )
                    } else {
                        val metaParts = buildList {
                            if (!isLikedCollection) {
                                val hasListeners = (page.monthlyListeners ?: 0L) > 0L
                                page.subtitle?.trim()?.takeIf { it.isNotEmpty() && (!hasListeners || !it.contains("monthly", ignoreCase = true)) }?.let { add(it) }
                                page.monthlyListeners?.takeIf { it > 0L }?.let { add(strings.tf("now_playing.monthly_listeners", strings.formatGroupedNumber(it))) }
                                page.followersCount?.takeIf { it > 0L }?.let { add(strings.tf("now_playing.followers", strings.formatGroupedNumber(it))) }
                            }
                            trackCountLabel?.let { add(it) }
                            if (totalDurationMs > 0L) add(formatDurationMs(totalDurationMs))
                        }
                        if (metaParts.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(metaParts.joinToString(" · "), color = palette.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    val desc = resolveHeroDescription(page, isLikedCollection, strings)
                    if (desc.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(desc, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = if (descriptionExpanded) 10 else 2, overflow = TextOverflow.Ellipsis)
                        if (desc.length > 140) {
                            Text(
                                text = if (descriptionExpanded) strings.t("hero.show_less") else strings.t("hero.show_more"),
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
                HeroPlayButton(isPlaying = isPlayingContext, tooltip = if (isPlayingContext) strings.t("hero.pause") else strings.t("hero.play"), onClick = onPlay)
                HeroActionIconButton(DesktopReveraIcons.Shuffle, strings.t("hero.shuffle"), shuffleActive, onToggleShuffle, isToggle = true)
                if (!isLikedCollection) {
                    if (page.kind == MediaKind.ARTIST) {
                        HeroFollowButton(if (savedState) strings.t("hero.following") else strings.t("hero.follow"), savedState, onToggleFollow)
                    } else {
                        val saveLabel = if (savedState) strings.t("hero.saved") else strings.t("hero.save")
                        HeroActionIconButton(if (savedState) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite, saveLabel, savedState, onToggleFollow, isToggle = true)
                    }
                }
                if (page.tracks.isNotEmpty()) {
                    HeroActionIconButton(DesktopReveraIcons.Downloads, strings.t("hero.download_all"), false, onDownloadAll)
                }
                Box {
                    HeroActionIconButton(Icons.Rounded.MoreHoriz, strings.t("hero.more"), overflowExpanded, { overflowExpanded = true }, accentWhenActive = false)
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        containerColor = palette.surfaceRaised,
                        shape = HeroMenuShape,
                        border = BorderStroke(1.dp, palette.border),
                    ) {
                        val canStartRadio = !isLikedCollection &&
                            (page.kind == MediaKind.ARTIST || page.kind == MediaKind.ALBUM || page.kind == MediaKind.PLAYLIST || page.kind == MediaKind.TRACK)
                        if (canStartRadio) {
                            HeroMenuItem(strings.t("hero.start_radio"), DesktopReveraIcons.Radio, { overflowExpanded = false; onStartRadio() })
                        }
                        if (page.kind == MediaKind.PLAYLIST && !isLikedCollection) {
                            HeroMenuItem(if (isPinned) strings.t("hero.unpin") else strings.t("hero.pin"), Icons.Rounded.PushPin, { overflowExpanded = false; onTogglePin() })
                        }
                        HeroMenuItem(strings.t("hero.refresh"), Icons.Rounded.Refresh, { overflowExpanded = false; onRefresh() }, enabled = !refreshing)
                        if (page.editable) {
                            HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 4.dp))
                            HeroMenuItem(strings.t("hero.rename"), Icons.Rounded.Edit, { overflowExpanded = false; showRenameDialog = true })
                            HeroMenuItem(strings.t("hero.delete"), Icons.Rounded.DeleteOutline, { overflowExpanded = false; showDeleteDialog = true }, destructive = true)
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

private fun resolveHeroDescription(page: DesktopContextPage, isLikedCollection: Boolean, strings: ReveraStrings): String = when {
    page.kind == MediaKind.ARTIST || isLikedCollection -> ""
    page.kind == MediaKind.ALBUM -> {
        val formattedDate = strings.formatReleaseDate(page.releaseDate)
        val cleanLabel = page.label?.trim()?.takeIf { it.isNotEmpty() }
        listOfNotNull(formattedDate, cleanLabel).joinToString(" · ").ifBlank {
            page.description?.trim()?.takeIf { it.isNotEmpty() }?.let { strings.sanitizeReleaseDates(it) }.orEmpty()
        }
    }
    else -> page.description?.trim()?.takeIf { it.isNotEmpty() }?.let { strings.sanitizeReleaseDates(it) }.orEmpty()
}

@Composable
private fun HeroCreatorRow(
    avatarUrl: String?,
    creatorName: String,
    trailingMeta: List<String>,
    services: DesktopAppServices,
    onClickCreator: (() -> Unit)?,
) {
    val palette = LocalReveraPalette.current
    val hoverInteraction = remember { MutableInteractionSource() }
    val hovered by hoverInteraction.collectIsHoveredAsState()
    val clickInteraction = remember { MutableInteractionSource() }
    val nameMod = if (onClickCreator != null) {
        Modifier.hoverable(hoverInteraction).clickable(interactionSource = clickInteraction, indication = null, onClick = onClickCreator).pointerHoverIcon(PointerIcon.Hand)
    } else Modifier
    Row(verticalAlignment = Alignment.CenterVertically) {
        DesktopArtworkBox(avatarUrl, null, services, creatorName, Modifier.size(24.dp), CircleShape, MediaKind.ARTIST)
        Spacer(Modifier.width(8.dp))
        Text(
            text = creatorName, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            textDecoration = if (hovered && onClickCreator != null) TextDecoration.Underline else TextDecoration.None,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = nameMod,
        )
        if (trailingMeta.isNotEmpty()) {
            Text(
                text = " · ${trailingMeta.joinToString(" · ")}", color = palette.textSecondary, fontSize = 13.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

@Composable
private fun HeroMenuItem(label: String, icon: ImageVector, onClick: () -> Unit, enabled: Boolean = true, destructive: Boolean = false) {
    val palette = LocalReveraPalette.current
    val colors = if (destructive) MenuDefaults.itemColors(textColor = palette.destructive, leadingIconColor = palette.destructive)
    else MenuDefaults.itemColors(textColor = palette.textPrimary, leadingIconColor = palette.textSecondary)
    DropdownMenuItem(
        text = { Text(label, fontSize = 13.sp) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp)) },
        enabled = enabled,
        colors = colors,
        onClick = onClick,
    )
}

@Composable
private fun HeroPlayButton(isPlaying: Boolean, tooltip: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val container by animateColorAsState(
        targetValue = if (hovered) palette.accent.copy(alpha = 0.90f) else palette.accent,
        animationSpec = if (palette.liteGpuMode) snap() else tween(140),
        label = "heroPlayBg",
    )
    HeroTooltip(text = tooltip) {
        Surface(
            shape = CircleShape,
            color = container,
            contentColor = palette.onAccent,
            shadowElevation = if (palette.liteGpuMode) 0.dp else 8.dp,
            modifier = Modifier.size(50.dp).reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick).hoverable(interaction).pointerHoverIcon(PointerIcon.Hand),
        ) {
            Box(contentAlignment = Alignment.Center) {
                ReveraGlyphSwap(targetState = isPlaying, liteGpuMode = palette.liteGpuMode) { playing ->
                    Icon(if (playing) DesktopReveraIcons.Pause else DesktopReveraIcons.Play, tooltip, tint = palette.onAccent, modifier = Modifier.size(26.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HeroTooltip(text: String, content: @Composable () -> Unit) {
    val palette = LocalReveraPalette.current
    TooltipArea(
        tooltip = {
            Surface(color = palette.surfaceRaised, shape = HeroTooltipShape, border = BorderStroke(1.dp, palette.border), shadowElevation = 4.dp) {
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
    isToggle: Boolean = false,
    accentWhenActive: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val useAccent = active && accentWhenActive
    val fillColor by animateColorAsState(
        targetValue = when {
            useAccent && hovered -> palette.accent.copy(alpha = 0.24f)
            useAccent -> palette.accent.copy(alpha = 0.16f)
            active || hovered -> Color.White.copy(alpha = 0.15f)
            else -> Color.White.copy(alpha = 0.08f)
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(140),
        label = "heroIconBtnBg",
    )
    HeroTooltip(text = contentDescription) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .reveraPressable(pressedScale = 0.93f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                .clip(CircleShape)
                .background(fillColor)
                .border(1.dp, if (useAccent) palette.accent.copy(alpha = 0.45f) else palette.border, CircleShape)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .semantics { if (isToggle) stateDescription = if (active) "On" else "Off" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = contentDescription, tint = if (useAccent) palette.accent else palette.textPrimary, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
private fun HeroFollowButton(label: String, saved: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bgColor by animateColorAsState(
        targetValue = if (hovered) Color.White.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.08f),
        animationSpec = if (palette.liteGpuMode) snap() else tween(140),
        label = "heroFollowBg",
    )
    Row(
        modifier = Modifier
            .height(36.dp)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(CircleShape)
            .background(bgColor)
            .border(1.dp, if (saved) palette.accent.copy(alpha = 0.50f) else palette.border, CircleShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(label, color = if (saved) palette.accent else palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RenamePlaylistDialog(initialName: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text(strings.t("hero.rename"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text(strings.t("kind.playlist"), color = palette.textMuted) },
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
        confirmButton = { DesktopPrimaryButton(strings.t("common.save"), enabled = name.trim().isNotEmpty(), onClick = { onConfirm(name.trim()) }) },
        dismissButton = { DesktopSecondaryButton(strings.t("common.cancel"), onClick = onDismiss) },
    )
}

@Composable
private fun DeletePlaylistDialog(playlistName: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text(strings.t("hero.delete"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = { Text("Are you sure you want to delete \"$playlistName\"? This action cannot be undone.", color = palette.textSecondary, fontSize = 13.sp, lineHeight = 19.sp) },
        confirmButton = { DesktopSecondaryButton(strings.t("common.delete"), destructive = true, onClick = onConfirm) },
        dismissButton = { DesktopSecondaryButton(strings.t("common.cancel"), onClick = onDismiss) },
    )
}

@Composable
fun DesktopCategoryPage(route: DesktopRoute.Category, services: DesktopAppServices, navigator: DesktopNavigator, modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    var page by remember(route.uri) { mutableStateOf<DesktopContextPage?>(null) }
    var loading by remember(route.uri) { mutableStateOf(true) }
    var loadError by remember(route.uri) { mutableStateOf<String?>(null) }
    var refreshNonce by remember(route.uri) { mutableIntStateOf(0) }

    LaunchedEffect(route.uri, refreshNonce) {
        loading = true; loadError = null
        try {
            val loaded = services.library.loadCategory(route.uri, route.title)
            page = loaded; loadError = loaded.error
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
    val heroTint by animateColorAsState(DesktopArtworkLoader.headerTint(palette.accent, 0.35f), if (palette.liteGpuMode) snap() else tween(800), label = "categoryHeroTint")

    Box(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
        when {
            loading && currentPage == null -> DesktopLoadingState("${route.title}…")
            loadError != null && items.isEmpty() -> DesktopErrorState(route.title, loadError.orEmpty(), onRetry = { refreshNonce += 1 }, retryLabel = strings.t("common.retry"))
            else -> {
                LazyVerticalGrid(
                    state = gridState, columns = GridCells.Adaptive(180.dp),
                    contentPadding = PaddingValues(start = 26.dp, end = 32.dp, top = 0.dp, bottom = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "cat-hero", span = { GridItemSpan(maxLineSpan) }) {
                        val bannerMod = Modifier.clip(RoundedCornerShape(16.dp)).background(Brush.horizontalGradient(listOf(heroTint.copy(alpha = 0.72f), palette.surface)))
                        Column(modifier = Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 10.dp).then(bannerMod).padding(horizontal = 28.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(strings.t("kind.category").uppercase(strings.locale), color = palette.textPrimary.copy(alpha = 0.78f), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                            Text(currentPage?.title?.ifBlank { route.title } ?: route.title, color = palette.textPrimary, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
                            if (items.isNotEmpty()) Text("${items.size}", color = palette.textSecondary, fontSize = 13.sp)
                        }
                    }
                    if (items.isEmpty()) {
                        item(key = "cat-empty", span = { GridItemSpan(maxLineSpan) }) {
                            DesktopEmptyState(route.title, "Try refreshing or browse another category.", actionLabel = strings.t("common.refresh"), onAction = { refreshNonce += 1 })
                        }
                    } else {
                        items(items = items, key = { "cat-item:${it.uri}" }) { item ->
                            DesktopMediaCard(item, services, onClick = { scope.launch { openMediaItem(item, services, navigator) } }, onPlay = { scope.launch { playMediaItem(item, services) } })
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(gridState), style = desktopScrollbarStyle(palette), modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp))
            }
        }
    }
}
