/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLocalPlaySummary
import app.revera.desktop.contracts.DesktopRecapRange
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.formatDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DesktopRecapPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val recap by services.library.recap.collectAsState()
    val playback by rememberTrackPlaybackSlice(services.playback)

    var selectedRange by remember { mutableStateOf(recap.range) }
    val listState = rememberLazyListState()

    LaunchedEffect(selectedRange) {
        try {
            services.library.refreshRecap(selectedRange)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Errors surface via recap.error.
        }
    }

    val refreshAction: () -> Unit = {
        scope.launch {
            try {
                services.library.refreshRecap(selectedRange)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus(e.message ?: "Could not refresh Listening Recap")
            }
        }
    }

    val hasData = recap.topTracks.isNotEmpty() || recap.topArtists.isNotEmpty() ||
        recap.localPlayCount > 0 || recap.topLocalTracks.isNotEmpty() || recap.topLocalArtists.isNotEmpty()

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
                Text("Listening Recap", color = palette.textPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Spacer(Modifier.height(2.dp))
                Text("Your top tracks, favorite artists, and desktop listening statistics.", color = palette.textSecondary, fontSize = 13.sp)
            }
            DesktopIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "Refresh recap",
                enabled = !recap.loading,
                onClick = refreshAction,
                size = 38.dp,
                iconSize = 20.dp,
            )
        }

        Spacer(Modifier.height(16.dp))

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DesktopRecapRange.entries.forEach { range ->
                DesktopFilterPill(
                    label = range.label,
                    selected = selectedRange == range,
                    onClick = { selectedRange = range },
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                recap.loading && !hasData -> DesktopLoadingState(
                    label = "Building your ${selectedRange.label.lowercase()} recap...",
                    detail = "Summarizing top tracks, artists, and local play history",
                )

                recap.error != null && !hasData -> DesktopErrorState(
                    title = "Could not load Listening Recap",
                    message = recap.error.orEmpty(),
                    onRetry = refreshAction,
                )

                !hasData -> DesktopEmptyState(
                    title = "No listening stats yet",
                    detail = "Listen to tracks on Revera Desktop or sign into Spotify to see your top artists, tracks, and listening minutes.",
                    actionLabel = "Explore Home",
                    onAction = { navigator.navigate(DesktopRoute.Home) },
                    icon = Icons.Rounded.BarChart,
                )

                else -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(end = 14.dp, bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item(key = "recap-stats") {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                RecapStatTile("Local Plays", formatCompactCount(recap.localPlayCount.toLong()), palette.accent, Modifier.weight(1f))
                                RecapStatTile("Minutes Listened", formatCompactCount(recap.localListeningMinutes), Color(0xFF3B82F6), Modifier.weight(1f))
                                RecapStatTile("Top Tracks", recap.topTracks.size.toString(), Color(0xFF8B5CF6), Modifier.weight(1f))
                                RecapStatTile("Top Artists", recap.topArtists.size.toString(), Color(0xFFF59E0B), Modifier.weight(1f))
                            }
                        }

                        if (recap.topArtists.isNotEmpty()) {
                            item(key = "recap-top-artists") {
                                DesktopHorizontalShelf(title = "Top Artists", subtitle = selectedRange.label) {
                                    items(items = recap.topArtists, key = { "recap-art:${it.uri}" }) { artist ->
                                        DesktopMediaCard(
                                            item = artist,
                                            services = services,
                                            onClick = { scope.launch { openMediaItem(artist, services, navigator) } },
                                            onPlay = { scope.launch { playMediaItem(artist, services) } },
                                            modifier = Modifier.width(180.dp),
                                        )
                                    }
                                }
                            }
                        }

                        if (recap.topTracks.isNotEmpty()) {
                            item(key = "recap-tracks-hdr") {
                                DesktopSectionHeader(
                                    title = "Top Tracks",
                                    subtitle = selectedRange.label,
                                    trailing = {
                                        DesktopPrimaryButton(
                                            label = "Play Top Tracks",
                                            icon = Icons.Rounded.PlayArrow,
                                            onClick = { scope.launch { services.playback.play(recap.topTracks.first(), recap.topTracks) } },
                                        )
                                    },
                                )
                            }
                            itemsIndexed(items = recap.topTracks.take(20), key = { idx, tr -> "recap-tr:${tr.uri}:$idx" }) { idx, track ->
                                val isCurrent = playback.currentTrack?.let { it.uri == track.uri || (it.id.isNotBlank() && it.id == track.id) } == true
                                RecapTopTrackRow(
                                    rank = idx + 1,
                                    track = track,
                                    services = services,
                                    isCurrent = isCurrent,
                                    isPlaying = isCurrent && playback.isPlaying,
                                    onPlay = {
                                        scope.launch {
                                            if (isCurrent) services.playback.togglePlayPause()
                                            else services.playback.play(track, recap.topTracks)
                                        }
                                    },
                                )
                            }
                        }

                        if (recap.topLocalTracks.isNotEmpty() || recap.topLocalArtists.isNotEmpty()) {
                            item(key = "recap-local-grid") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    if (recap.topLocalTracks.isNotEmpty()) {
                                        LocalRecapCard(
                                            title = "Local Top Tracks",
                                            items = recap.topLocalTracks.take(10),
                                            circularArt = false,
                                            services = services,
                                            onClickItem = { item -> navigator.navigate(DesktopRoute.Search(initialQuery = item.name)) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (recap.topLocalArtists.isNotEmpty()) {
                                        LocalRecapCard(
                                            title = "Local Top Artists",
                                            items = recap.topLocalArtists.take(10),
                                            circularArt = true,
                                            services = services,
                                            onClickItem = { item -> navigator.navigate(DesktopRoute.Search(initialQuery = item.name)) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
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
private fun RecapStatTile(
    label: String,
    value: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        tint.copy(alpha = if (palette.isAmoled) 0.16f else 0.22f),
                        if (palette.isImmersive) palette.glassFill.copy(alpha = 0.55f) else palette.surface,
                    ),
                ),
            )
            .padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(value, color = palette.textPrimary, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, color = palette.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun RecapTopTrackRow(
    rank: Int,
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(when { hovered -> Color.White.copy(alpha = 0.08f); isCurrent -> palette.accent.copy(alpha = 0.12f); else -> Color.Transparent })
            .hoverable(interaction)
            .clickable(onClick = onPlay)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(34.dp), contentAlignment = Alignment.CenterStart) {
            when {
                hovered && isPlaying -> Icon(Icons.Rounded.Pause, "Pause", tint = palette.accent, modifier = Modifier.size(18.dp))
                hovered -> Icon(Icons.Rounded.PlayArrow, "Play", tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                isPlaying -> Icon(Icons.Rounded.GraphicEq, "Playing", tint = palette.accent, modifier = Modifier.size(18.dp))
                else -> Text(rank.toString(), color = if (rank <= 3) palette.accent else palette.textSecondary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        DesktopArtworkBox(track.coverUrl, track.localPath, services, track.title, Modifier.size(44.dp), RoundedCornerShape(4.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1.6f)) {
            Text(track.title, color = if (isCurrent) palette.accent else palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (track.album.isNotBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(track.album, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        if (track.durationMs > 0L) {
            Spacer(Modifier.width(12.dp))
            Text(formatDurationMs(track.durationMs), color = palette.textSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun LocalRecapCard(
    title: String,
    items: List<DesktopLocalPlaySummary>,
    circularArt: Boolean,
    services: DesktopAppServices,
    onClickItem: (DesktopLocalPlaySummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (palette.isImmersive) palette.glassFill.copy(alpha = 0.55f) else palette.surface)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DesktopSectionHeader(title)
        items.forEachIndexed { idx, summary ->
            val minutes = (summary.totalMs / 60_000L).coerceAtLeast(0L)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onClickItem(summary) }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${idx + 1}", color = if (idx < 3) palette.accent else palette.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
                DesktopArtworkBox(summary.coverUrl, null, services, summary.name, Modifier.size(38.dp), if (circularArt) CircleShape else RoundedCornerShape(4.dp))
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(summary.name, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (summary.subtitle.isNotBlank()) {
                        Text(summary.subtitle, color = palette.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (minutes > 0L) "${summary.playCount} plays · ${minutes}m" else "${summary.playCount} plays",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }
    }
}
