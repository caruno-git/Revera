/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraLoadingSpinner
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val DiscogActionPillShape = RoundedCornerShape(8.dp)
private val DiscogViewToggleContainerShape = RoundedCornerShape(10.dp)
private val DiscogViewToggleSegmentShape = RoundedCornerShape(8.dp)

@Composable
internal fun ExpandedReleaseTracksSection(
    release: DesktopMediaItem,
    albumState: DiscographyAlbumTracksState?,
    currentTrack: DesktopAudioTrack?,
    playbackPlaying: Boolean,
    playbackBuffering: Boolean,
    likedBase: Set<String>,
    likedOverrides: Map<String, Boolean>,
    downloadsByKey: Map<String, DesktopDownloadItem>,
    audioSources: List<Pair<String, String>>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenAlbum: () -> Unit,
    onRetry: () -> Unit,
    onPlayTrack: (DesktopAudioTrack, List<DesktopAudioTrack>) -> Unit,
    onToggleTrackLike: (DesktopAudioTrack) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
        HorizontalDivider(color = palette.separator, thickness = 0.5.dp)
        Spacer(Modifier.height(10.dp))
        when (albumState) {
            null, DiscographyAlbumTracksState.Loading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ReveraLoadingSpinner(color = palette.accent, size = 18.dp, strokeWidth = 2.dp)
                    Text(
                        text = if (strings.isRussian) {
                            "\u0417\u0430\u0433\u0440\u0443\u0436\u0430\u0435\u043C \u0442\u0440\u0435\u043A\u0438 \u0440\u0435\u043B\u0438\u0437\u0430\u2026"
                        } else {
                            "Loading release tracks\u2026"
                        },
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                    )
                }
            }

            is DiscographyAlbumTracksState.Failed -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = albumState.message,
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    DesktopSecondaryButton(
                        label = strings.t("common.retry", "Retry"),
                        onClick = onRetry,
                    )
                }
            }

            is DiscographyAlbumTracksState.Loaded -> {
                val tracks = albumState.page.tracks
                if (tracks.isEmpty()) {
                    Text(
                        text = if (strings.isRussian) {
                            "\u0422\u0440\u0435\u043A\u0438 \u044D\u0442\u043E\u0433\u043E \u0440\u0435\u043B\u0438\u0437\u0430 \u043F\u043E\u043A\u0430 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B."
                        } else {
                            "No tracks available for this release yet."
                        },
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                    )
                } else {
                    tracks.forEachIndexed { idx, track ->
                        val isCurrent = currentTrack.matchesTrack(track)
                        val isLiked = likedOverrides[track.uri] ?: (track.uri in likedBase)
                        DesktopTrackRow(
                            index = idx + 1,
                            track = track,
                            services = services,
                            navigator = navigator,
                            isCurrentTrack = isCurrent,
                            isPlaying = isCurrent && playbackPlaying,
                            isBuffering = isCurrent && playbackBuffering,
                            isLiked = isLiked,
                            downloadItem = downloadsByKey[track.id] ?: downloadsByKey[track.uri],
                            audioSources = audioSources,
                            onPlay = { onPlayTrack(track, tracks) },
                            onToggleLike = { onToggleTrackLike(track) },
                            showAlbum = false,
                            showAddedAt = false,
                            showSource = false,
                            onOpenAlbum = { onOpenAlbum() },
                            onOpenArtist = { tr -> navigateToContextCreator(tr.primaryArtistUri, tr.artist, navigator) },
                        )
                    }
                    val releaseFooter = buildList {
                        strings.formatReleaseDate(albumState.page.releaseDate ?: release.releaseDate)?.let { add(it) }
                        albumState.page.label?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                    }.joinToString(" · ")
                    if (releaseFooter.isNotBlank()) {
                        Text(
                            text = releaseFooter,
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                            modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DiscographySortButton(
    sort: DesktopDiscographySort,
    onToggle: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val label = when (sort) {
        DesktopDiscographySort.NEWEST_FIRST -> if (strings.isRussian) {
            "\u0421\u043D\u0430\u0447\u0430\u043B\u0430 \u043D\u043E\u0432\u044B\u0435"
        } else {
            "Newest first"
        }
        DesktopDiscographySort.OLDEST_FIRST -> if (strings.isRussian) {
            "\u0421\u043D\u0430\u0447\u0430\u043B\u0430 \u0441\u0442\u0430\u0440\u044B\u0435"
        } else {
            "Oldest first"
        }
    }
    val bg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else palette.surfaceRaised,
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "discogSortBg",
    )
    Row(
        modifier = Modifier
            .height(36.dp)
            .semantics { role = Role.Button }
            .onFocusChanged { focused = it.isFocused }
            .clip(DiscogActionPillShape)
            .background(bg)
            .then(
                when {
                    isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, DiscogActionPillShape)
                    palette.isAmoled -> Modifier.border(1.dp, palette.border, DiscogActionPillShape)
                    else -> Modifier
                },
            )
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onToggle)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.SwapVert, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
        Text(text = label, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun DiscographyViewModeToggle(
    mode: DesktopDiscographyViewMode,
    onSelect: (DesktopDiscographyViewMode) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(DiscogViewToggleContainerShape)
            .background(palette.surfaceRaised)
            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, DiscogViewToggleContainerShape) else Modifier)
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ViewModeSegment(
            icon = Icons.AutoMirrored.Rounded.ViewList,
            contentDescription = if (strings.isRussian) "\u0421\u043F\u0438\u0441\u043E\u043A" else "List view",
            selected = mode == DesktopDiscographyViewMode.LIST,
            onClick = { onSelect(DesktopDiscographyViewMode.LIST) },
        )
        ViewModeSegment(
            icon = Icons.Rounded.GridView,
            contentDescription = if (strings.isRussian) "\u0421\u0435\u0442\u043A\u0430" else "Grid view",
            selected = mode == DesktopDiscographyViewMode.GRID,
            onClick = { onSelect(DesktopDiscographyViewMode.GRID) },
        )
    }
}

@Composable
private fun ViewModeSegment(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = when {
            selected -> palette.textPrimary
            hovered -> palette.surfaceHover
            else -> Color.Transparent
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "discogViewModeBg",
    )
    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 32.dp)
            .semantics { role = Role.Button }
            .onFocusChanged { focused = it.isFocused }
            .clip(DiscogViewToggleSegmentShape)
            .background(bg)
            .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, DiscogViewToggleSegmentShape) else Modifier)
            .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) palette.page else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
    }
}
