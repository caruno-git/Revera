/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopHomeChip
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraNowPlayingBars
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.launch
import java.time.LocalTime

private val JoinedChipStart = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 4.dp, bottomEnd = 4.dp)
private val JoinedChipEnd = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 8.dp, bottomEnd = 8.dp)
private val HomeTooltipShape = RoundedCornerShape(8.dp)

@Composable
internal fun HomeFilterChipsRow(
    chips: List<DesktopHomeChip>,
    activeFacet: String,
    isYtm: Boolean,
    onSelectFacet: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scrollState = rememberScrollState()
    val activeParent = remember(chips, activeFacet) {
        if (activeFacet.isBlank()) null
        else chips.firstOrNull { chip -> chip.id == activeFacet || chip.subChips.any { it.id == activeFacet } }
    }

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isYtm || activeParent == null || activeParent.subChips.isEmpty()) {
            DesktopFilterPill(strings.t("sidebar.all_items", "All"), selected = activeFacet.isBlank(), onClick = { onSelectFacet("") })
            chips.forEach { chip ->
                DesktopFilterPill(
                    label = localizeHomeChipLabel(chip.label, strings),
                    selected = activeFacet == chip.id,
                    onClick = { onSelectFacet(if (activeFacet == chip.id) "" else chip.id) },
                )
            }
        } else {
            val resetMod = Modifier.clip(CircleShape).background(palette.surfaceRaised)
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode) { onSelectFacet("") }
                    .then(resetMod)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DesktopReveraIcons.Close,
                    contentDescription = if (strings.isRussian) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C \u0444\u0438\u043B\u044C\u0442\u0440" else "Reset filter",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopFilterPill(
                    label = localizeHomeChipLabel(activeParent.label, strings),
                    selected = activeFacet == activeParent.id,
                    shape = JoinedChipStart,
                    onClick = { onSelectFacet(activeParent.id) },
                )
                activeParent.subChips.forEachIndexed { idx, sub ->
                    val isLast = idx == activeParent.subChips.lastIndex
                    val shown = remember(sub.id) { MutableTransitionState(false).apply { targetState = true } }
                    val chipEnter = if (palette.liteGpuMode) {
                        EnterTransition.None
                    } else {
                        expandHorizontally(
                            animationSpec = tween(180, easing = ReveraEaseOut),
                            expandFrom = Alignment.Start,
                        ) + fadeIn(tween(150, easing = ReveraEaseOut))
                    }
                    AnimatedVisibility(visibleState = shown, enter = chipEnter) {
                        DesktopFilterPill(
                            label = localizeHomeChipLabel(sub.label, strings),
                            selected = activeFacet == sub.id,
                            shape = if (isLast) JoinedChipEnd else RoundedCornerShape(4.dp),
                            onClick = { onSelectFacet(if (activeFacet == sub.id) activeParent.id else sub.id) },
                        )
                    }
                }
            }
        }
    }
}

private fun localizeHomeChipLabel(rawLabel: String, strings: ReveraStrings): String = when (rawLabel.trim().lowercase()) {
    "all" -> strings.t("sidebar.all_items", "All")
    "music" -> if (strings.isRussian) "\u041C\u0443\u0437\u044B\u043A\u0430" else "Music"
    "podcasts" -> strings.t("library.tab_podcasts", "Podcasts")
    "audiobooks" -> if (strings.isRussian) "\u0410\u0443\u0434\u0438\u043E\u043A\u043D\u0438\u0433\u0438" else "Audiobooks"
    "following" -> strings.t("hero.following", "Following")
    else -> rawLabel
}

@Composable
internal fun HomeShortcutGridSection(
    items: List<DesktopMediaItem>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onHoverTint: (Color?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val cols = if (maxWidth >= 860.dp) 4 else 2
        val rows = remember(items, cols) { items.chunked(cols) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            rows.forEach { rowItems ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    rowItems.forEach { item ->
                        DesktopShortcutTile(
                            item = item,
                            services = services,
                            onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                            onPlay = { scope.launch { playMediaItem(item, services) } },
                            onHoverTint = onHoverTint,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(cols - rowItems.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun LocalAlbumsCarousel(
    albums: List<DesktopLocalAlbum>,
    totalCount: Int,
    services: DesktopAppServices,
    onOpenLocalFiles: () -> Unit,
    onPlayAlbum: (DesktopLocalAlbum) -> Unit,
) {
    val strings = LocalReveraStrings.current
    DesktopHorizontalShelf(
        title = strings.t("nav.local_files"),
        subtitle = "$totalCount",
        trailing = { DesktopSecondaryButton(strings.t("library.open_local_files"), onClick = onOpenLocalFiles) },
    ) {
        items(items = albums, key = { "local-album:${it.id}" }) { album ->
            val mediaItem = DesktopMediaItem(
                uri = "local:album:${album.id}",
                kind = MediaKind.ALBUM,
                title = album.name,
                subtitle = album.artist.ifBlank { strings.tf("hero.track_many", album.tracks.size) },
                source = DesktopTrackSource.LOCAL_FILE,
            )
            DesktopMediaCard(
                item = mediaItem,
                services = services,
                onClick = onOpenLocalFiles,
                onPlay = { onPlayAlbum(album) },
                modifier = Modifier.width(180.dp),
                localCoverPath = album.coverTrackPath,
            )
        }
    }
}

@Composable
internal fun OfflineQuickTrackRow(
    item: DesktopDownloadItem,
    services: DesktopAppServices,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onReveal: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    hovered -> palette.surfaceHover
                    isCurrent -> palette.accent.copy(alpha = 0.12f)
                    else -> Color.Transparent
                },
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onPlay)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopArtworkBox(item.coverUrl, item.outputPath, services, item.title, Modifier.size(42.dp), RoundedCornerShape(8.dp), MediaKind.TRACK)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, color = if (isCurrent) palette.accent else palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.artist.ifBlank { item.album }, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val quality = item.qualityLabel?.takeIf { it.isNotBlank() } ?: item.sourceName
        if (!quality.isNullOrBlank()) {
            Spacer(Modifier.width(10.dp))
            DesktopStatusTag(quality, palette.textSecondary)
        }
        if (item.durationMs > 0L) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = formatDurationMs(item.durationMs),
                color = palette.textSecondary,
                fontSize = 12.sp,
                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
            )
        }
        Spacer(Modifier.width(10.dp))
        if (isCurrent) {
            ReveraNowPlayingBars(playing = isPlaying, color = palette.accent, modifier = Modifier.size(16.dp))
        } else {
            Icon(DesktopReveraIcons.Play, strings.t("hero.play"), tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(4.dp))
        DesktopIconButton(Icons.Rounded.FolderOpen, strings.t("row.reveal_file"), onReveal, size = 36.dp, iconSize = 16.dp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeRefreshTooltip(text: String, content: @Composable () -> Unit) {
    val palette = LocalReveraPalette.current
    TooltipArea(
        tooltip = {
            Box(
                Modifier
                    .shadow(4.dp, HomeTooltipShape)
                    .clip(HomeTooltipShape)
                    .background(palette.surfaceRaised)
                    .border(1.dp, palette.border, HomeTooltipShape)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(text, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        },
        delayMillis = 400,
        tooltipPlacement = TooltipPlacement.ComponentRect(anchor = Alignment.BottomCenter, alignment = Alignment.BottomCenter, offset = DpOffset(0.dp, 6.dp)),
        content = content,
    )
}

internal fun resolveHomeChips(
    accountMode: DesktopAccountMode,
    feedChips: List<DesktopHomeChip>,
    settings: DesktopSettings,
): List<DesktopHomeChip> {
    val base = if (feedChips.isNotEmpty()) {
        feedChips
    } else if (accountMode == DesktopAccountMode.SPOTIFY) {
        listOf(
            DesktopHomeChip("music-chip", "Music", listOf(DesktopHomeChip("music-following-chip", "Following"))),
            DesktopHomeChip("podcasts-chip", "Podcasts"),
            DesktopHomeChip("audiobooks-chip", "Audiobooks"),
        )
    } else {
        emptyList()
    }
    return base.filterNot { chip ->
        (settings.hidePodcasts && chip.id.contains("podcast", ignoreCase = true)) ||
            (settings.hideAudiobooks && chip.id.contains("audiobook", ignoreCase = true))
    }
}

internal fun filterShelvesByPreferences(
    shelves: List<DesktopHomeShelf>,
    settings: DesktopSettings,
): List<DesktopHomeShelf> {
    if (!settings.hidePodcasts && !settings.hideAudiobooks && !settings.hideDj) return shelves
    return shelves.mapNotNull { shelf ->
        val kept = shelf.items.filterNot { item ->
            (settings.hidePodcasts && (item.kind == MediaKind.SHOW || item.kind == MediaKind.EPISODE)) ||
                (settings.hideAudiobooks && (item.kind == MediaKind.AUDIOBOOK || item.kind == MediaKind.CHAPTER)) ||
                (settings.hideDj && (item.uri.contains(":dj", ignoreCase = true) || item.title.equals("DJ", ignoreCase = true)))
        }
        if (kept.isEmpty()) null else shelf.copy(items = kept)
    }
}

internal fun localizeGreeting(raw: String, strings: ReveraStrings): String {
    val trimmed = raw.trim()
    return when {
        trimmed.isBlank() -> timeOfDayGreeting(strings)
        trimmed.equals("Good morning", ignoreCase = true) -> strings.t("home.good_morning")
        trimmed.equals("Good afternoon", ignoreCase = true) -> strings.t("home.good_afternoon")
        trimmed.equals("Good evening", ignoreCase = true) -> strings.t("home.good_evening")
        else -> trimmed
    }
}

private fun timeOfDayGreeting(strings: ReveraStrings): String = when (LocalTime.now().hour) {
    in 5..11 -> strings.t("home.good_morning")
    in 12..17 -> strings.t("home.good_afternoon")
    else -> strings.t("home.good_evening")
}
