/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackController
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale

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
    // Keep track titles and artists generous on 3-pane layouts before revealing secondary columns.
    var remaining = availableWidth - 436.dp
    val useAlbum = wantAlbum && remaining >= 156.dp
    if (useAlbum) remaining -= 160.dp
    val useAddedAt = wantAddedAt && remaining >= 132.dp
    return ResponsiveTrackColumns(showAlbum = useAlbum, showAddedAt = useAddedAt, showSource = wantSource)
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
