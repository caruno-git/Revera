/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewFilter
import app.revera.desktop.contracts.DesktopWhatsNewItem
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val WHATS_NEW_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.ROOT)
private val WHATS_NEW_DATE_YEAR_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ROOT)

@Composable
fun DesktopWhatsNewPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val snapshot by services.library.whatsNew.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val playback by rememberTrackPlaybackSlice(services.playback)

    var selectedFilter by remember { mutableStateOf(snapshot.filter) }
    val listState = rememberLazyListState()

    LaunchedEffect(selectedFilter, accountMode) {
        if (accountMode != DesktopAccountMode.NONE) {
            try {
                services.library.refreshWhatsNew(selectedFilter)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Errors surface via snapshot.error.
            }
        }
    }

    val refreshAction: () -> Unit = {
        scope.launch {
            try {
                services.library.refreshWhatsNew(selectedFilter)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                navigator.showStatus(strings.t("whats_new.refresh_failed", "Could not refresh What's New"))
            }
        }
    }

    val playItem: (DesktopWhatsNewItem) -> Unit = { item ->
        scope.launch {
            runTrackAction(navigator, strings.t("recents.playback_failed", "Could not start playback")) {
                val isCurrent = playback.currentTrack?.uri == item.uri
                if (isCurrent) {
                    services.playback.togglePlayPause()
                } else if (item.kind == MediaKind.TRACK || item.kind == MediaKind.EPISODE) {
                    val track = DesktopAudioTrack(
                        id = item.id,
                        uri = item.uri,
                        title = item.title,
                        artist = item.subtitle,
                        durationMs = item.durationMs,
                        coverUrl = item.imageUrl,
                        source = DesktopTrackSource.SPOTIFY_WEB,
                        isSpeech = item.kind == MediaKind.EPISODE,
                    )
                    services.playback.play(track)
                } else {
                    services.playback.playContext(item.uri)
                }
            }
        }
    }

    val openItem: (DesktopWhatsNewItem) -> Unit = { item ->
        navigator.navigate(DesktopRoute.ContextDetail(uri = item.uri, kind = item.kind, titleHint = item.title))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.pageFill)
            .padding(start = 26.dp, end = 20.dp, top = 22.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(strings.t("nav.whats_new", "What's New"), color = palette.textPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Spacer(Modifier.height(2.dp))
                Text(strings.t("whats_new.subtitle", "The latest releases from artists, podcasts, and shows you follow."), color = palette.textSecondary, fontSize = 13.sp)
            }
            DesktopIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = strings.t("whats_new.refresh", "Refresh What's New"),
                enabled = !snapshot.loading && accountMode != DesktopAccountMode.NONE,
                onClick = refreshAction,
                size = 38.dp,
                iconSize = 20.dp,
            )
        }

        Spacer(Modifier.height(16.dp))

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DesktopWhatsNewFilter.entries.forEach { filter ->
                DesktopFilterPill(
                    label = filter.label,
                    selected = selectedFilter == filter,
                    onClick = { selectedFilter = filter },
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        val hasItems = snapshot.newItems.isNotEmpty() || snapshot.earlierItems.isNotEmpty()
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                accountMode == DesktopAccountMode.NONE -> DesktopEmptyState(
                    title = strings.t("whats_new.signin_title", "Sign in to see What's New"),
                    detail = strings.t("whats_new.signin_detail", "Connect your Spotify account to track new singles, albums, and podcast episodes from artists and creators you follow."),
                    actionLabel = strings.t("library.connect_account", "Connect Account"),
                    onAction = onOpenWelcome,
                    icon = Icons.Rounded.NewReleases,
                )

                snapshot.loading && !hasItems -> DesktopListSkeleton(
                    rowCount = 7,
                    modifier = Modifier.padding(end = 14.dp),
                )

                snapshot.error != null && !hasItems -> DesktopErrorState(
                    title = strings.t("whats_new.error_title", "Could not load What's New"),
                    message = snapshot.error.orEmpty(),
                    onRetry = refreshAction,
                )

                !hasItems -> DesktopEmptyState(
                    title = strings.tf("whats_new.empty_title", selectedFilter.label),
                    detail = strings.t("whats_new.empty_detail", "Follow more artists or shows to receive their latest releases here as soon as they drop."),
                    actionLabel = strings.t("common.refresh", "Refresh"),
                    onAction = refreshAction,
                    icon = Icons.Rounded.NewReleases,
                )

                else -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (snapshot.newItems.isNotEmpty()) {
                            item(key = "wn-new-hdr") {
                                Row(
                                    modifier = Modifier.padding(bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(palette.accent))
                                    Text(strings.t("whats_new.section_new", "New"), color = palette.textPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            items(items = snapshot.newItems, key = { "wn-new:${it.id}:${it.uri}" }) { item ->
                                val isPlaying = playback.isPlaying && playback.currentTrack?.uri == item.uri
                                WhatsNewRow(
                                    item = item,
                                    services = services,
                                    isPlaying = isPlaying,
                                    showUnseenDot = true,
                                    onOpen = { openItem(item) },
                                    onPlay = { playItem(item) },
                                )
                            }
                        }

                        if (snapshot.earlierItems.isNotEmpty()) {
                            item(key = "wn-earlier-hdr") {
                                Text(
                                    text = strings.t("whats_new.section_earlier", "Earlier"),
                                    color = palette.textPrimary,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = if (snapshot.newItems.isNotEmpty()) 16.dp else 0.dp, bottom = 6.dp),
                                )
                            }
                            items(items = snapshot.earlierItems, key = { "wn-old:${it.id}:${it.uri}" }) { item ->
                                val isPlaying = playback.isPlaying && playback.currentTrack?.uri == item.uri
                                WhatsNewRow(
                                    item = item,
                                    services = services,
                                    isPlaying = isPlaying,
                                    showUnseenDot = false,
                                    onOpen = { openItem(item) },
                                    onPlay = { playItem(item) },
                                )
                            }
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(listState),
                        style = desktopScrollbarStyle(palette),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun WhatsNewRow(
    item: DesktopWhatsNewItem,
    services: DesktopAppServices,
    isPlaying: Boolean,
    showUnseenDot: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val rowShape = RoundedCornerShape(12.dp)
    val bg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else palette.surface,
        animationSpec = tween(150, easing = ReveraEaseOut),
        label = "wnRowBg",
    )
    val surfaceMod = Modifier
        .clip(rowShape)
        .background(bg)
        .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, rowShape) else Modifier)
    val dateLabel = remember(item.releaseLabel, item.releaseDateMs, strings) {
        item.releaseLabel.ifBlank { formatWhatsNewDate(item.releaseDateMs, strings) }
    }
    val contextItems = remember(item.uri, item.kind, strings) {
        listOf(
            ContextMenuItem(strings.t("hero.play", "Play")) { onPlay() },
            ContextMenuItem(strings.tf("menu.open_kind", strings.kindLabel(item.kind))) { onOpen() },
            ContextMenuItem(strings.t("hero.copy_link", "Copy Link")) { copyToDesktopClipboard(item.uri) },
        )
    }

    ContextMenuArea(items = { contextItems }) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .reveraHoverLift(hovered = hovered, hoverScale = 1.012f, liteGpuMode = palette.liteGpuMode)
                .reveraPressable(pressedScale = 0.985f, liteGpuMode = palette.liteGpuMode, onClick = onOpen)
                .then(surfaceMod)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(64.dp)) {
                DesktopArtworkBox(item.imageUrl, null, services, item.title, Modifier.fillMaxSize(), RoundedCornerShape(8.dp), item.kind)
                if (showUnseenDot || item.unseen) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(palette.accent),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = item.title,
                        color = if (isPlaying) palette.accent else palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.explicit) {
                        DesktopStatusTag("E", palette.textSecondary)
                    }
                }
                Text(
                    text = item.subtitle.ifBlank { strings.kindLabel(item.kind) },
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    add(strings.kindLabel(item.kind))
                    if (dateLabel.isNotBlank()) add(dateLabel)
                    if (item.durationMs > 0L) add(formatDurationMs(item.durationMs))
                }.joinToString(" · ")
                Text(
                    text = meta,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Surface(
                shape = CircleShape,
                color = if (hovered || isPlaying) palette.accent else palette.surfaceRaised,
                contentColor = if (hovered || isPlaying) palette.onAccent else palette.textPrimary,
                modifier = Modifier
                    .size(40.dp)
                    .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                    .pointerHoverIcon(PointerIcon.Hand),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    ReveraGlyphSwap(targetState = isPlaying, liteGpuMode = palette.liteGpuMode) { playing ->
                        Icon(
                            imageVector = if (playing) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                            contentDescription = "${if (playing) strings.t("hero.pause", "Pause") else strings.t("hero.play", "Play")} ${item.title}",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun formatWhatsNewDate(releaseDateMs: Long, strings: ReveraStrings): String {
    if (releaseDateMs <= 0L) return ""
    val date = Instant.ofEpochMilli(releaseDateMs).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when {
        date == today -> strings.t("date.today", "Today")
        date == today.minusDays(1) -> strings.t("date.yesterday", "Yesterday")
        date.year == today.year -> date.format(WHATS_NEW_DATE_FMT)
        else -> date.format(WHATS_NEW_DATE_YEAR_FMT)
    }
}
