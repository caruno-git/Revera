/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.DesktopLiveRadioCover
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraNowPlayingBars
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

private enum class RadioTab {
    BROWSE,
    FAVORITES,
}

private val FALLBACK_RADIO_GENRES = listOf(
    "pop", "rock", "jazz", "electronic", "lo-fi", "classical",
    "ambient", "hip-hop", "chill", "synthwave", "indie", "news",
)

@Composable
fun DesktopLiveRadioPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val snapshot by services.radio.snapshot.collectAsState()
    val playback by rememberTrackPlaybackSlice(services.playback)

    var activeTab by remember { mutableStateOf(RadioTab.BROWSE) }
    var searchInput by remember { mutableStateOf(snapshot.query) }
    var pickingRandom by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (snapshot.stations.isEmpty()) {
            try {
                services.radio.loadInitial()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Errors surface via snapshot.error.
            }
        }
    }

    val favoriteUuids = remember(snapshot.favorites) { snapshot.favorites.mapTo(HashSet()) { it.uuid } }
    val tagNames = remember(snapshot.popularTags) {
        if (snapshot.popularTags.isNotEmpty()) snapshot.popularTags.map { it.name }.distinct() else FALLBACK_RADIO_GENRES
    }
    val visibleStations = remember(activeTab, snapshot.stations, snapshot.favorites, searchInput) {
        if (activeTab == RadioTab.BROWSE) {
            snapshot.stations
        } else {
            val q = searchInput.trim()
            if (q.isBlank()) snapshot.favorites
            else snapshot.favorites.filter { st ->
                st.name.contains(q, true) || st.country.contains(q, true) || st.tags.any { it.contains(q, true) }
            }
        }
    }

    val runSearch: (String, String?) -> Unit = { q, tag ->
        scope.launch {
            try {
                services.radio.search(q, tag)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                navigator.showStatus(strings.t("radio.search_failed", "Radio search failed"))
            }
        }
    }

    val playStation: (DesktopRadioStation) -> Unit = { station ->
        scope.launch {
            val curId = playback.currentTrack?.id
            val radioId = "radio-${station.uuid}"
            runTrackAction(navigator, strings.t("radio.start_failed", "Could not start radio stream")) {
                if (curId == radioId) {
                    services.playback.togglePlayPause()
                } else {
                    services.playback.playRadioStation(station)
                    navigator.showStatus(strings.tf("radio.tuned_to", station.name))
                }
            }
        }
    }

    val playRandomStation: () -> Unit = {
        scope.launch {
            pickingRandom = true
            try {
                val picked = services.radio.randomStation()
                if (picked != null) {
                    services.playback.playRadioStation(picked)
                    navigator.showStatus(strings.tf("radio.tuned_to", picked.name))
                } else {
                    navigator.showStatus(strings.t("radio.no_random", "No playable random station available right now"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                navigator.showStatus(strings.t("radio.random_failed", "Could not load random station"))
            } finally {
                pickingRandom = false
            }
        }
    }

    val listState = rememberLazyListState()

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
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DesktopLiveRadioCover(size = 52.dp, shape = RoundedCornerShape(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.t("nav.live_radio", "Live Radio"), color = palette.textPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                    Spacer(Modifier.height(2.dp))
                    val subtitle = buildString {
                        append(strings.t("radio.subtitle", "Worldwide internet radio directory"))
                        if (snapshot.stations.isNotEmpty()) {
                            val stationsLabel = if (strings.isRussian) {
                                formatRussianStationsCount(snapshot.stations.size)
                            } else {
                                strings.tf("radio.stations_count", snapshot.stations.size)
                            }
                            append(" \u00B7 $stationsLabel")
                        }
                        if (snapshot.favorites.isNotEmpty()) append(" \u00B7 ${strings.tf("radio.favorites_count", snapshot.favorites.size)}")
                    }
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopPrimaryButton(
                    label = if (pickingRandom) strings.t("radio.tuning", "Tuning\u2026") else strings.t("radio.random_station", "Random Station"),
                    icon = DesktopReveraIcons.Shuffle,
                    enabled = !pickingRandom,
                    onClick = playRandomStation,
                )
                DesktopIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = strings.t("radio.refresh", "Refresh stations"),
                    enabled = !snapshot.loading,
                    onClick = { scope.launch { services.radio.loadInitial() } },
                    size = 38.dp,
                    iconSize = 20.dp,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesktopSearchInput(
                value = searchInput,
                onValueChange = { searchInput = it },
                placeholder = if (activeTab == RadioTab.BROWSE) {
                    strings.t("radio.search_placeholder", "Search stations by name, genre, or country\u2026")
                } else {
                    strings.t("radio.filter_favorites", "Filter favorite stations\u2026")
                },
                onSubmit = { if (activeTab == RadioTab.BROWSE) runSearch(searchInput, snapshot.selectedTag) },
                onClear = {
                    searchInput = ""
                    if (activeTab == RadioTab.BROWSE) runSearch("", snapshot.selectedTag)
                },
                modifier = Modifier.weight(1f),
            )
            if (activeTab == RadioTab.BROWSE) {
                DesktopSecondaryButton(strings.t("search.title", "Search"), onClick = { runSearch(searchInput, snapshot.selectedTag) })
            }
            DesktopFilterPill(
                label = strings.t("radio.tab_browse", "Browse"),
                selected = activeTab == RadioTab.BROWSE,
                onClick = { activeTab = RadioTab.BROWSE },
            )
            DesktopFilterPill(
                label = strings.t("radio.tab_favorites", "Favorites"),
                count = snapshot.favorites.size.takeIf { it > 0 },
                selected = activeTab == RadioTab.FAVORITES,
                onClick = { activeTab = RadioTab.FAVORITES },
            )
        }

        if (activeTab == RadioTab.BROWSE) {
            Spacer(Modifier.height(12.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(end = 12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                item(key = "tag-all") {
                    DesktopFilterPill(
                        label = strings.t("radio.top_stations", "Top Stations"),
                        selected = snapshot.selectedTag == null,
                        onClick = { runSearch(searchInput, null) },
                    )
                }
                items(items = tagNames, key = { "tag:$it" }) { tag ->
                    val selected = snapshot.selectedTag.equals(tag, ignoreCase = true)
                    val display = tag.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString() }
                    DesktopFilterPill(
                        label = display,
                        selected = selected,
                        onClick = { runSearch(searchInput, if (selected) null else tag) },
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                activeTab == RadioTab.BROWSE && snapshot.loading && visibleStations.isEmpty() -> DesktopListSkeleton(
                    rowCount = 8,
                    modifier = Modifier.padding(end = 14.dp),
                )

                activeTab == RadioTab.BROWSE && snapshot.error != null && visibleStations.isEmpty() -> DesktopErrorState(
                    title = strings.t("radio.error_title", "Could not load radio stations"),
                    message = snapshot.error.orEmpty(),
                    onRetry = { runSearch(searchInput, snapshot.selectedTag) },
                )

                visibleStations.isEmpty() -> DesktopEmptyState(
                    title = if (activeTab == RadioTab.FAVORITES) {
                        strings.t("radio.empty_favorites_title", "No favorite stations yet")
                    } else {
                        strings.t("radio.empty_browse_title", "No matching stations found")
                    },
                    detail = if (activeTab == RadioTab.FAVORITES) {
                        strings.t("radio.empty_favorites_detail", "Heart any station while browsing Live Radio to save it for instant 1-click playback.")
                    } else {
                        strings.t("radio.empty_browse_detail", "Try another genre tag, clear the search query, or roll a Random Station.")
                    },
                    actionLabel = if (activeTab == RadioTab.FAVORITES) {
                        strings.t("radio.browse_stations", "Browse Stations")
                    } else {
                        strings.t("radio.reset_filter", "Reset Filter")
                    },
                    onAction = {
                        if (activeTab == RadioTab.FAVORITES) {
                            activeTab = RadioTab.BROWSE
                        } else {
                            searchInput = ""
                            runSearch("", null)
                        }
                    },
                    icon = DesktopReveraIcons.Radio,
                )

                else -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(items = visibleStations, key = { "st:${it.uuid}" }) { station ->
                            val isCurrent = playback.currentTrack?.id == "radio-${station.uuid}"
                            val isFav = station.uuid in favoriteUuids
                            RadioStationRow(
                                station = station,
                                services = services,
                                isCurrent = isCurrent,
                                isPlaying = isCurrent && playback.isPlaying,
                                isFavorite = isFav,
                                onPlay = { playStation(station) },
                                onToggleFavorite = {
                                    scope.launch {
                                        runTrackAction(navigator, strings.t("radio.favorite_failed", "Could not update favorite")) {
                                            val added = services.radio.toggleFavorite(station)
                                            navigator.showStatus(
                                                if (added) {
                                                    strings.tf("radio.saved_favorite", station.name)
                                                } else {
                                                    strings.tf("radio.removed_favorite", station.name)
                                                },
                                            )
                                        }
                                    }
                                },
                            )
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
private fun RadioStationRow(
    station: DesktopRadioStation,
    services: DesktopAppServices,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val favInteraction = remember { MutableInteractionSource() }
    val favHovered by favInteraction.collectIsHoveredAsState()
    val bitmap = rememberDesktopArtwork(coverUrl = station.favicon.ifBlank { null }, localPath = null, services = services)
    val rowShape = RoundedCornerShape(12.dp)
    val bg = when {
        hovered -> palette.surfaceHover
        isCurrent -> palette.accent.copy(alpha = 0.14f)
        else -> palette.surface
    }
    ContextMenuArea(
        items = {
            listOf(
                ContextMenuItem(if (isPlaying) strings.t("hero.pause", "Pause") else strings.t("radio.play_station", "Play Station")) { onPlay() },
                ContextMenuItem(if (isFavorite) strings.t("radio.remove_favorite", "Remove from Favorites") else strings.t("radio.add_favorite", "Add to Favorites")) { onToggleFavorite() },
                ContextMenuItem(strings.t("menu.copy_stream_url", "Copy Stream URL")) { copyToDesktopClipboard(station.streamUrl) },
            )
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(rowShape)
                .background(bg)
                .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, rowShape) else Modifier)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = interaction, indication = null, onClick = onPlay)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = station.name,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Low,
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)),
                )
            } else {
                DesktopLiveRadioCover(size = 52.dp, shape = RoundedCornerShape(8.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = station.name.ifBlank { strings.t("radio.unnamed_station", "Unnamed Station") },
                        color = if (isCurrent) palette.accent else palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isCurrent) {
                        ReveraNowPlayingBars(playing = isPlaying, color = palette.accent, modifier = Modifier.size(16.dp))
                    }
                    if (isPlaying) {
                        DesktopStatusTag("LIVE", palette.accent)
                    }
                }
                val meta = buildList {
                    if (station.country.isNotBlank()) add(station.country)
                    station.tags.take(3).filter { it.isNotBlank() }.forEach { add(it) }
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(meta, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val streamBadge = buildList {
                    station.codec.trim().uppercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let { add(it) }
                    if (station.bitrateKbps > 0) add("${station.bitrateKbps} kbps")
                }.joinToString(" · ")
                if (streamBadge.isNotEmpty()) {
                    DesktopStatusTag(streamBadge, palette.textMuted)
                }
                if (station.hls) {
                    DesktopStatusTag("HLS", palette.accent)
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (favHovered) palette.surfaceHover else Color.Transparent)
                        .hoverable(favInteraction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = favInteraction, indication = null, onClick = onToggleFavorite),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isFavorite) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite,
                        contentDescription = if (isFavorite) strings.t("radio.remove_favorite", "Remove from Favorites") else strings.t("radio.add_favorite", "Add to Favorites"),
                        tint = if (isFavorite) palette.accent else if (favHovered) palette.textPrimary else palette.textSecondary,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (hovered || isPlaying) palette.accent else palette.surfaceRaised,
                    contentColor = if (hovered || isPlaying) palette.onAccent else palette.textPrimary,
                    modifier = Modifier
                        .size(40.dp)
                        .clickable(onClick = onPlay)
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isPlaying) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                            contentDescription = "${if (isPlaying) strings.t("hero.pause", "Pause") else strings.t("hero.play", "Play")} ${station.name}",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun formatRussianStationsCount(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "\u0441\u0442\u0430\u043D\u0446\u0438\u0439"
        mod10 == 1 -> "\u0441\u0442\u0430\u043D\u0446\u0438\u044F"
        mod10 in 2..4 -> "\u0441\u0442\u0430\u043D\u0446\u0438\u0438"
        else -> "\u0441\u0442\u0430\u043D\u0446\u0438\u0439"
    }
    return "$count $word"
}
