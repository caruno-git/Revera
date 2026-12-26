/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

private val SortHeaderClipShape = RoundedCornerShape(4.dp)

@Immutable
internal data class DesktopTrackPlaybackSlice(
    val currentTrack: DesktopAudioTrack?,
    val isPlaying: Boolean,
)

@Composable
internal fun rememberTrackPlaybackSlice(playback: DesktopPlaybackController): State<DesktopTrackPlaybackSlice> {
    val flow = remember(playback) {
        playback.playback
            .map { DesktopTrackPlaybackSlice(it.currentTrack, it.isPlaying) }
            .distinctUntilChanged()
    }
    return flow.collectAsState(
        initial = playback.playback.value.let { DesktopTrackPlaybackSlice(it.currentTrack, it.isPlaying) },
    )
}

@Immutable
private data class TrackTablePlaybackSlice(
    val currentUri: String?,
    val currentId: String?,
    val isPlaying: Boolean,
) {
    fun matches(track: DesktopAudioTrack): Boolean {
        val activeUri = currentUri
        if (activeUri != null && activeUri == track.uri) return true
        val activeId = currentId
        return !activeId.isNullOrBlank() && activeId == track.id
    }

    companion object {
        fun from(state: DesktopPlaybackState): TrackTablePlaybackSlice = TrackTablePlaybackSlice(
            currentUri = state.currentTrack?.uri,
            currentId = state.currentTrack?.id,
            isPlaying = state.isPlaying,
        )
    }
}

enum class DesktopTrackSortColumn {
    INDEX,
    TITLE,
    ARTIST,
    ALBUM,
    ADDED_AT,
    QUALITY,
    DURATION,
}

data class DesktopTrackSortState(
    val column: DesktopTrackSortColumn = DesktopTrackSortColumn.INDEX,
    val ascending: Boolean = true,
) {
    fun toggle(target: DesktopTrackSortColumn): DesktopTrackSortState =
        if (column == target) copy(ascending = !ascending)
        else DesktopTrackSortState(column = target, ascending = true)
}

fun sortDesktopTracks(
    tracks: List<DesktopAudioTrack>,
    sort: DesktopTrackSortState,
): List<DesktopAudioTrack> {
    if (tracks.size <= 1) return tracks
    if (sort.column == DesktopTrackSortColumn.INDEX) {
        return if (sort.ascending) tracks else tracks.asReversed()
    }
    val comparator = when (sort.column) {
        DesktopTrackSortColumn.INDEX -> compareBy<DesktopAudioTrack> { 0 }
        DesktopTrackSortColumn.TITLE -> compareBy<DesktopAudioTrack>(
            { it.title.lowercase(Locale.ROOT) },
            { it.artist.lowercase(Locale.ROOT) },
        )
        DesktopTrackSortColumn.ARTIST -> compareBy<DesktopAudioTrack>(
            { it.artist.lowercase(Locale.ROOT) },
            { it.title.lowercase(Locale.ROOT) },
        )
        DesktopTrackSortColumn.ALBUM -> compareBy<DesktopAudioTrack>(
            { it.album.lowercase(Locale.ROOT) },
            { it.title.lowercase(Locale.ROOT) },
        )
        DesktopTrackSortColumn.ADDED_AT -> compareBy<DesktopAudioTrack>(
            { it.addedAt.orEmpty() },
            { it.title.lowercase(Locale.ROOT) },
        )
        DesktopTrackSortColumn.QUALITY -> compareBy<DesktopAudioTrack>(
            { it.qualityBadge().lowercase(Locale.ROOT) },
            { it.title.lowercase(Locale.ROOT) },
        )
        DesktopTrackSortColumn.DURATION -> compareBy<DesktopAudioTrack> { it.durationMs }
    }
    return tracks.sortedWith(if (sort.ascending) comparator else comparator.reversed())
}

@Immutable
internal data class ResponsiveTrackColumns(
    val showAlbum: Boolean,
    val showAddedAt: Boolean,
    val showSource: Boolean,
)

internal fun resolveResponsiveTrackColumns(
    availableWidth: Dp,
    wantAlbum: Boolean,
    wantAddedAt: Boolean,
    wantSource: Boolean,
): ResponsiveTrackColumns {
    var remaining = availableWidth - 470.dp
    val useAlbum = wantAlbum && remaining >= 145.dp
    if (useAlbum) remaining -= 150.dp
    val useAddedAt = wantAddedAt && remaining >= 128.dp
    if (useAddedAt) remaining -= 128.dp
    val useSource = wantSource && remaining >= 148.dp
    return ResponsiveTrackColumns(showAlbum = useAlbum, showAddedAt = useAddedAt, showSource = useSource)
}

internal fun hasMeaningfulAlbumColumn(tracks: List<DesktopAudioTrack>): Boolean =
    tracks.any { it.album.isNotBlank() }

internal fun hasMeaningfulAddedAtColumn(tracks: List<DesktopAudioTrack>): Boolean =
    tracks.any { !it.addedAt.isNullOrBlank() }

internal fun hasMeaningfulQualityColumn(tracks: List<DesktopAudioTrack>): Boolean {
    if (tracks.isEmpty()) return false
    val hasQualityMetadata = tracks.any { track ->
        !track.codec.isNullOrBlank() ||
            (track.bitrateKbps ?: 0) > 0 ||
            (track.sampleRateHz ?: 0) > 0 ||
            (track.bitDepth ?: 0) > 0 ||
            track.isLive ||
            !track.localPath.isNullOrBlank()
    }
    if (hasQualityMetadata) return true
    val firstBadge = tracks.first().qualityBadge()
    return tracks.any { it.qualityBadge() != firstBadge }
}

@Composable
fun DesktopTrackTable(
    tracks: List<DesktopAudioTrack>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showAlbum: Boolean = true,
    showAddedAt: Boolean = false,
    showSource: Boolean = true,
    sortable: Boolean = true,
    onPlayTrack: ((DesktopAudioTrack, List<DesktopAudioTrack>) -> Unit)? = null,
    onOpenAlbum: ((DesktopAudioTrack) -> Unit)? = null,
    onOpenArtist: ((DesktopAudioTrack) -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val playbackSlice by remember(services.playback) {
        services.playback.playback
            .map(TrackTablePlaybackSlice::from)
            .distinctUntilChanged()
    }.collectAsState(initial = TrackTablePlaybackSlice.from(services.playback.playback.value))
    val likedTracks by services.library.likedTracks.collectAsState()
    val downloadItems by services.downloads.items.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val scope = rememberCoroutineScope()

    var sortState by remember { mutableStateOf(DesktopTrackSortState()) }
    val sortedTracks = remember(tracks, sortState) { sortDesktopTracks(tracks, sortState) }
    val effectiveShowAlbum = remember(showAlbum, tracks) { showAlbum && hasMeaningfulAlbumColumn(tracks) }
    val effectiveShowAddedAt = remember(showAddedAt, tracks) { showAddedAt && hasMeaningfulAddedAtColumn(tracks) }
    val effectiveShowSource = remember(showSource, tracks) { showSource && hasMeaningfulQualityColumn(tracks) }
    val likedBase = remember(likedTracks) { likedTracks.mapTo(HashSet()) { it.uri } }
    val likedOverrides = remember { mutableStateMapOf<String, Boolean>() }
    val downloadsByKey = remember(downloadItems) {
        buildMap<String, DesktopDownloadItem> {
            for (item in downloadItems) {
                put(item.trackId, item)
                put(item.uri, item)
            }
        }
    }
    val audioSources = remember(extensions) {
        services.extensions.audioSourceIds().map { id ->
            val label = extensions.firstOrNull { it.id == id }?.name ?: id
            id to label
        }
    }
    val listState = rememberLazyListState()
    val onSortColumn = remember(sortable) {
        { col: DesktopTrackSortColumn ->
            if (sortable) sortState = sortState.toggle(col)
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val responsiveCols = resolveResponsiveTrackColumns(
            availableWidth = maxWidth,
            wantAlbum = effectiveShowAlbum,
            wantAddedAt = effectiveShowAddedAt,
            wantSource = effectiveShowSource,
        )
        Column(modifier = Modifier.fillMaxSize()) {
            DesktopTrackTableHeader(
                showAlbum = responsiveCols.showAlbum,
                showAddedAt = responsiveCols.showAddedAt,
                showSource = responsiveCols.showSource,
                sortState = if (sortable) sortState else null,
                onSortColumn = onSortColumn,
            )
            HorizontalDivider(color = palette.separator, thickness = 1.dp)

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                ) {
                    itemsIndexed(
                        items = sortedTracks,
                        key = { idx, track -> "${track.uri}#${track.id}#$idx" },
                        contentType = { _, _ -> "track-row" },
                    ) { idx, track ->
                        val isCurrent = playbackSlice.matches(track)
                        val isLiked = likedOverrides[track.uri] ?: (track.uri in likedBase)
                        val dlItem = downloadsByKey[track.id] ?: downloadsByKey[track.uri]

                        DesktopTrackRow(
                            index = idx + 1,
                            track = track,
                            services = services,
                            navigator = navigator,
                            isCurrentTrack = isCurrent,
                            isPlaying = isCurrent && playbackSlice.isPlaying,
                            isLiked = isLiked,
                            downloadItem = dlItem,
                            audioSources = audioSources,
                            showAlbum = responsiveCols.showAlbum,
                            showAddedAt = responsiveCols.showAddedAt,
                            showSource = responsiveCols.showSource,
                            onPlay = {
                                if (isCurrent) {
                                    scope.launch { services.playback.togglePlayPause() }
                                } else if (onPlayTrack != null) {
                                    onPlayTrack(track, sortedTracks)
                                } else {
                                    scope.launch { services.playback.play(track, sortedTracks) }
                                }
                            },
                            onToggleLike = {
                                scope.launch {
                                    val updated = runTrackAction(navigator, "Failed to update liked state") {
                                        services.library.toggleLike(track)
                                    }
                                    if (updated != null) {
                                        likedOverrides[track.uri] = updated
                                    }
                                }
                            },
                            onOpenAlbum = onOpenAlbum,
                            onOpenArtist = onOpenArtist,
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

@Composable
fun DesktopTrackTableHeader(
    showAlbum: Boolean = true,
    showAddedAt: Boolean = false,
    showSource: Boolean = true,
    sortState: DesktopTrackSortState? = null,
    onSortColumn: ((DesktopTrackSortColumn) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val strings = LocalReveraStrings.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SortHeaderCell(
            label = "#",
            column = DesktopTrackSortColumn.INDEX,
            sortState = sortState,
            onSort = onSortColumn,
            alignEnd = false,
            center = true,
            modifier = Modifier.width(34.dp),
        )
        Spacer(Modifier.width(8.dp))
        SortHeaderCell(
            label = strings.t("table.title"),
            column = DesktopTrackSortColumn.TITLE,
            sortState = sortState,
            onSort = onSortColumn,
            modifier = Modifier.weight(2.6f),
        )
        if (showAlbum) {
            Spacer(Modifier.width(12.dp))
            SortHeaderCell(
                label = strings.t("table.album"),
                column = DesktopTrackSortColumn.ALBUM,
                sortState = sortState,
                onSort = onSortColumn,
                modifier = Modifier.weight(1.45f),
            )
        }
        if (showAddedAt) {
            Spacer(Modifier.width(12.dp))
            SortHeaderCell(
                label = strings.t("table.date_added"),
                column = DesktopTrackSortColumn.ADDED_AT,
                sortState = sortState,
                onSort = onSortColumn,
                modifier = Modifier.width(116.dp),
            )
        }
        if (showSource) {
            Spacer(Modifier.width(12.dp))
            SortHeaderCell(
                label = strings.t("table.quality"),
                column = DesktopTrackSortColumn.QUALITY,
                sortState = sortState,
                onSort = onSortColumn,
                modifier = Modifier.width(136.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        DurationSortHeaderCell(
            label = strings.t("table.duration"),
            sortState = sortState,
            onSort = onSortColumn,
            modifier = Modifier.width(54.dp),
        )
        Spacer(Modifier.width(8.dp))
        Spacer(Modifier.width(120.dp))
    }
}

@Composable
private fun DurationSortHeaderCell(
    label: String,
    sortState: DesktopTrackSortState?,
    onSort: ((DesktopTrackSortColumn) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val active = sortState?.column == DesktopTrackSortColumn.DURATION
    val clickableModifier = if (onSort != null && sortState != null) {
        Modifier
            .clip(SortHeaderClipShape)
            .clickable { onSort(DesktopTrackSortColumn.DURATION) }
            .pointerHoverIcon(PointerIcon.Hand)
    } else {
        Modifier
    }
    HeroTooltip(text = label) {
        Row(
            modifier = modifier.then(clickableModifier),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = label,
                tint = if (active) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.size(15.dp),
            )
            if (sortState != null && sortState.column == DesktopTrackSortColumn.DURATION) {
                Spacer(Modifier.width(2.dp))
                Icon(
                    imageVector = if (sortState.ascending) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (sortState.ascending) "Sorted ascending" else "Sorted descending",
                    tint = palette.accent,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun SortHeaderCell(
    label: String,
    column: DesktopTrackSortColumn,
    sortState: DesktopTrackSortState?,
    onSort: ((DesktopTrackSortColumn) -> Unit)?,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
    center: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val active = sortState?.column == column
    val clickableModifier = if (onSort != null && sortState != null) {
        Modifier
            .clip(SortHeaderClipShape)
            .clickable { onSort(column) }
            .pointerHoverIcon(PointerIcon.Hand)
    } else {
        Modifier
    }

    Row(
        modifier = modifier.then(clickableModifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = when {
            center -> Arrangement.Center
            alignEnd -> Arrangement.End
            else -> Arrangement.Start
        },
    ) {
        Text(
            text = label,
            color = if (active) palette.textPrimary else palette.textSecondary.copy(alpha = 0.80f),
            fontSize = 11.sp,
            letterSpacing = 0.4.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (sortState != null && sortState.column == column) {
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = if (sortState.ascending) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (sortState.ascending) "Sorted ascending" else "Sorted descending",
                tint = palette.accent,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
