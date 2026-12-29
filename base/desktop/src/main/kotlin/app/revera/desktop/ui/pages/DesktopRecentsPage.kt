/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopRecentEntry
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val RECENTS_DAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ROOT)
private val RECENTS_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
fun DesktopRecentsPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val snapshot by services.library.recents.collectAsState()
    val playback by rememberTrackPlaybackSlice(services.playback)
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        try {
            services.library.refreshRecents()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Errors surface via snapshot.error.
        }
    }

    val refreshAction: () -> Unit = {
        scope.launch {
            try {
                services.library.refreshRecents()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                navigator.showStatus(strings.t("recents.refresh_failed", "Could not refresh recents"))
            }
        }
    }

    val groupedEntries = remember(snapshot.entries, strings) {
        val grouped = LinkedHashMap<String, MutableList<DesktopRecentEntry>>()
        for (entry in snapshot.entries) {
            val bucket = recentDateBucket(entry.playedAtMs, strings)
            grouped.getOrPut(bucket) { mutableListOf() }.add(entry)
        }
        grouped.entries.map { it.key to it.value.toList() }
    }

    val playEntry: (DesktopRecentEntry) -> Unit = { entry ->
        scope.launch {
            runTrackAction(navigator, strings.t("recents.playback_failed", "Could not start playback")) {
                val isCurrent = playback.currentTrack?.uri == entry.uri
                if (isCurrent) {
                    services.playback.togglePlayPause()
                } else if (entry.kind == MediaKind.TRACK || entry.kind == MediaKind.EPISODE) {
                    val track = DesktopAudioTrack(
                        id = entry.uri.substringAfterLast(':').ifBlank { entry.uri },
                        uri = entry.uri,
                        title = entry.title,
                        artist = entry.subtitle,
                        durationMs = entry.durationMs,
                        coverUrl = entry.imageUrl,
                        source = entry.source,
                        isSpeech = entry.kind == MediaKind.EPISODE,
                    )
                    services.playback.play(track)
                } else {
                    services.playback.playContext(entry.uri)
                }
            }
        }
    }

    val openEntry: (DesktopRecentEntry) -> Unit = { entry ->
        if (entry.kind == MediaKind.TRACK || entry.kind == MediaKind.EPISODE) {
            playEntry(entry)
        } else {
            navigator.navigate(DesktopRoute.ContextDetail(uri = entry.uri, kind = entry.kind, titleHint = entry.title))
        }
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
                Text(strings.t("recents.title", "Recently Played"), color = palette.textPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Spacer(Modifier.height(2.dp))
                Text(strings.t("recents.subtitle", "Your playback history across tracks, albums, playlists, and radio."), color = palette.textSecondary, fontSize = 13.sp)
            }
            DesktopIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = strings.t("recents.refresh", "Refresh recently played"),
                enabled = !snapshot.loading,
                onClick = refreshAction,
                size = 38.dp,
                iconSize = 20.dp,
            )
        }

        Spacer(Modifier.height(18.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                snapshot.loading && snapshot.entries.isEmpty() -> DesktopListSkeleton(
                    rowCount = 8,
                    modifier = Modifier.padding(end = 14.dp),
                )

                snapshot.error != null && snapshot.entries.isEmpty() -> DesktopErrorState(
                    title = strings.t("recents.error_title", "Could not load recently played"),
                    message = snapshot.error.orEmpty(),
                    onRetry = refreshAction,
                )

                snapshot.entries.isEmpty() -> DesktopEmptyState(
                    title = strings.t("recents.empty_title", "No recently played history yet"),
                    detail = strings.t("recents.empty_detail", "Play tracks, albums, playlists, or live radio stations and they will appear here grouped by day."),
                    actionLabel = strings.t("recents.explore_home", "Explore Home"),
                    onAction = { navigator.navigate(DesktopRoute.Home) },
                    icon = Icons.Rounded.History,
                )

                else -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        groupedEntries.forEachIndexed { groupIdx, (dateLabel, entries) ->
                            item(key = "rec-hdr:$dateLabel") {
                                Text(
                                    text = dateLabel,
                                    color = palette.textPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = if (groupIdx > 0) 16.dp else 0.dp, bottom = 6.dp),
                                )
                            }
                            itemsIndexed(
                                items = entries,
                                key = { idx, item -> "rec:$dateLabel:${item.uri}:${item.playedAtMs}:$idx" },
                            ) { _, entry ->
                                val isCurrent = playback.currentTrack?.uri == entry.uri
                                RecentEntryRow(
                                    entry = entry,
                                    services = services,
                                    isCurrent = isCurrent,
                                    isPlaying = isCurrent && playback.isPlaying,
                                    onOpen = { openEntry(entry) },
                                    onPlay = { playEntry(entry) },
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
private fun RecentEntryRow(
    entry: DesktopRecentEntry,
    services: DesktopAppServices,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        targetValue = when {
            hovered -> palette.surfaceHover
            isCurrent -> palette.accent.copy(alpha = 0.12f)
            palette.isImmersive -> palette.surface.copy(alpha = 0.72f)
            else -> palette.surface
        },
        animationSpec = tween(150, easing = ReveraEaseOut),
        label = "recentRowBg",
    )
    val rowShape = RoundedCornerShape(12.dp)
    val artShape = if (entry.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(8.dp)
    val typeBadge = entry.typeLabel?.takeIf { it.isNotBlank() } ?: strings.kindLabel(entry.kind)
    val timeLabel = remember(entry.playedAtMs) {
        if (entry.playedAtMs <= 0L) "" else Instant.ofEpochMilli(entry.playedAtMs).atZone(ZoneId.systemDefault()).format(RECENTS_TIME_FMT)
    }
    val contextItems = remember(entry.uri, entry.kind, isPlaying, strings) {
        buildList {
            add(ContextMenuItem(if (isPlaying) strings.t("hero.pause", "Pause") else strings.t("hero.play", "Play")) { onPlay() })
            if (entry.kind != MediaKind.TRACK && entry.kind != MediaKind.EPISODE) {
                add(ContextMenuItem(strings.tf("menu.open_kind", strings.kindLabel(entry.kind))) { onOpen() })
            }
            add(ContextMenuItem(strings.t("hero.copy_link", "Copy Link")) { copyToDesktopClipboard(entry.uri) })
        }
    }

    ContextMenuArea(items = { contextItems }) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(rowShape)
                .background(bg)
                .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, rowShape) else Modifier)
                .hoverable(interaction)
                .clickable(onClick = onOpen)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (entry.uri == LIKED_SONGS_URI) {
                DesktopLikedSongsCover(size = 48.dp, shape = artShape)
            } else {
                DesktopArtworkBox(entry.imageUrl, null, services, entry.title, Modifier.size(48.dp), artShape)
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = entry.title.ifBlank { strings.t("hero.untitled", "Untitled") },
                    color = if (isCurrent) palette.accent else palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.subtitle.isNotBlank()) {
                    Text(entry.subtitle, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopStatusTag(typeBadge, palette.textSecondary)
                entry.groupCount?.takeIf { it > 1 }?.let { count ->
                    DesktopStatusTag(strings.tf("recents.plays_count", count), palette.accent)
                }
                if (entry.durationMs > 0L) {
                    Text(
                        text = formatDurationMs(entry.durationMs),
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                }
                if (timeLabel.isNotBlank()) {
                    Text(
                        text = timeLabel,
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                }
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
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) strings.t("hero.pause", "Pause") else strings.t("hero.play", "Play"),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun recentDateBucket(playedAtMs: Long, strings: ReveraStrings): String {
    if (playedAtMs <= 0L) return strings.t("recents.bucket_recent", "Recent")
    val date = Instant.ofEpochMilli(playedAtMs).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (date) {
        today -> strings.t("date.today", "Today")
        today.minusDays(1) -> strings.t("date.yesterday", "Yesterday")
        else -> date.format(RECENTS_DAY_FMT)
    }
}
