/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val ReleaseBlockShape = RoundedCornerShape(14.dp)
private val ReleaseCoverShape = RoundedCornerShape(10.dp)
private val ActionPillShape = RoundedCornerShape(8.dp)

@Immutable
internal sealed interface DiscographyAlbumTracksState {
    data object Loading : DiscographyAlbumTracksState
    data class Loaded(val page: DesktopContextPage) : DiscographyAlbumTracksState
    data class Failed(val message: String) : DiscographyAlbumTracksState
}

@Composable
internal fun DiscographyReleaseBlock(
    item: DesktopMediaItem,
    artistName: String,
    isLatest: Boolean,
    isPlayingRelease: Boolean,
    expanded: Boolean,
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
    onPlayRelease: () -> Unit,
    onToggleExpand: () -> Unit,
    onRetryExpand: () -> Unit,
    onPlayTrack: (DesktopAudioTrack, List<DesktopAudioTrack>) -> Unit,
    onToggleTrackLike: (DesktopAudioTrack) -> Unit,
    compact: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val cardInteraction = remember { MutableInteractionSource() }
    val cardHovered by cardInteraction.collectIsHoveredAsState()
    val titleInteraction = remember { MutableInteractionSource() }
    val titleHovered by titleInteraction.collectIsHoveredAsState()
    var titleFocused by remember { mutableStateOf(false) }

    val loadedPage = (albumState as? DiscographyAlbumTracksState.Loaded)?.page
    val totalDurationMs = remember(loadedPage?.tracks) {
        loadedPage?.tracks?.sumOf { it.durationMs.coerceAtLeast(0L) } ?: 0L
    }
    val typeLabel = remember(item.releaseType, strings) { formatReleaseTypeLabel(item.releaseType, strings) }
    val metaParts = remember(item, loadedPage, totalDurationMs, strings) {
        formatFullReleaseMeta(
            item = item,
            strings = strings,
            extraReleaseDate = loadedPage?.releaseDate,
            extraTrackCount = loadedPage?.tracks?.size ?: 0,
            extraDurationMs = totalDurationMs,
            extraLabel = loadedPage?.label,
        )
    }
    val showCoArtists = remember(item.subtitle, artistName) {
        val sub = item.subtitle?.trim().orEmpty()
        sub.isNotEmpty() && !sub.equals(artistName.trim(), ignoreCase = true)
    }
    val coverSize = if (compact) 88.dp else 112.dp
    val blockBg by animateColorAsState(
        targetValue = when {
            expanded && palette.isImmersive -> palette.surface.copy(alpha = 0.86f)
            expanded -> palette.surface
            cardHovered && palette.isImmersive -> palette.surfaceHover.copy(alpha = 0.78f)
            cardHovered -> palette.surfaceHover.copy(alpha = 0.72f)
            palette.isImmersive -> palette.surface.copy(alpha = 0.72f)
            else -> palette.surface
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(150, easing = ReveraEaseOut),
        label = "discogReleaseBg",
    )

    val latestOnOpen by rememberUpdatedState(onOpenAlbum)
    val latestOnPlay by rememberUpdatedState(onPlayRelease)
    val latestOnExpand by rememberUpdatedState(onToggleExpand)
    val contextItems: () -> List<ContextMenuItem> = remember(item.uri, expanded, strings) {
        {
            listOf(
                ContextMenuItem(strings.t("hero.play", "Play")) { latestOnPlay() },
                ContextMenuItem(strings.t("row.open_album", "Open album")) { latestOnOpen() },
                ContextMenuItem(
                    if (expanded) {
                        if (strings.isRussian) "\u0421\u043A\u0440\u044B\u0442\u044C \u0442\u0440\u0435\u043A\u0438" else "Hide tracks"
                    } else {
                        if (strings.isRussian) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C \u0442\u0440\u0435\u043A\u0438" else "Show tracks"
                    },
                ) { latestOnExpand() },
                ContextMenuItem(strings.t("hero.copy_link", "Copy Link")) { copyToDesktopClipboard(item.uri) },
            )
        }
    }

    ContextMenuArea(items = contextItems) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ReleaseBlockShape)
                .background(blockBg)
                .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, ReleaseBlockShape) else Modifier)
                .hoverable(cardInteraction)
                .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (compact) 14.dp else 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(coverSize)
                        .clip(ReleaseCoverShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(role = Role.Button, onClick = onOpenAlbum),
                ) {
                    DesktopArtworkBox(
                        coverUrl = item.imageUrl,
                        localPath = if (item.uri.startsWith("local:")) item.imageUrl else null,
                        services = services,
                        fallbackLabel = item.title,
                        modifier = Modifier.fillMaxSize(),
                        shape = ReleaseCoverShape,
                        fallbackKind = MediaKind.ALBUM,
                        maxDimensionPx = 224,
                    )
                }

                Spacer(Modifier.width(if (compact) 14.dp else 18.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = typeLabel,
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        if (isLatest) {
                            DesktopStatusTag(
                                label = discographyLatestLabel(strings),
                                color = palette.accent,
                            )
                        }
                    }

                    Text(
                        text = item.title,
                        color = if (isPlayingRelease) palette.accent else palette.textPrimary,
                        fontSize = if (compact) 17.sp else 20.sp,
                        fontWeight = FontWeight.Bold,
                        textDecoration = if (titleHovered) TextDecoration.Underline else TextDecoration.None,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .onFocusChanged { titleFocused = it.isFocused }
                            .clip(RoundedCornerShape(4.dp))
                            .then(if (isKeyboardFocusVisible(titleFocused)) Modifier.border(2.dp, palette.accent, RoundedCornerShape(4.dp)) else Modifier)
                            .hoverable(titleInteraction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(role = Role.Button, onClick = onOpenAlbum),
                    )

                    if (metaParts.isNotEmpty()) {
                        Text(
                            text = metaParts.joinToString(" · "),
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (showCoArtists) {
                        Text(
                            text = item.subtitle.orEmpty(),
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(Modifier.height(4.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ReleasePlayButton(
                            playing = isPlayingRelease,
                            title = item.title,
                            highlighted = cardHovered || isPlayingRelease,
                            onClick = onPlayRelease,
                        )
                        DiscographyInlineActionPill(
                            label = if (expanded) {
                                if (strings.isRussian) "\u0421\u043A\u0440\u044B\u0442\u044C \u0442\u0440\u0435\u043A\u0438" else "Hide tracks"
                            } else {
                                if (strings.isRussian) "\u0422\u0440\u0435\u043A\u0438" else "Tracks"
                            },
                            icon = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            active = expanded,
                            onClick = onToggleExpand,
                        )
                        if (!compact) {
                            DiscographyInlineActionPill(
                                label = strings.t("row.open_album", "Open Album"),
                                onClick = onOpenAlbum,
                            )
                        }
                    }
                }
            }

            val enterAnim = if (palette.liteGpuMode) {
                EnterTransition.None
            } else {
                expandVertically(tween(180, easing = ReveraEaseOut)) + fadeIn(tween(150, easing = ReveraEaseOut))
            }
            val exitAnim = if (palette.liteGpuMode) {
                ExitTransition.None
            } else {
                shrinkVertically(tween(150, easing = ReveraStandardEasing)) + fadeOut(tween(110, easing = ReveraStandardEasing))
            }

            AnimatedVisibility(visible = expanded, enter = enterAnim, exit = exitAnim) {
                ExpandedReleaseTracksSection(
                    release = item,
                    albumState = albumState,
                    currentTrack = currentTrack,
                    playbackPlaying = playbackPlaying,
                    playbackBuffering = playbackBuffering,
                    likedBase = likedBase,
                    likedOverrides = likedOverrides,
                    downloadsByKey = downloadsByKey,
                    audioSources = audioSources,
                    services = services,
                    navigator = navigator,
                    onOpenAlbum = onOpenAlbum,
                    onRetry = onRetryExpand,
                    onPlayTrack = onPlayTrack,
                    onToggleTrackLike = onToggleTrackLike,
                )
            }
        }
    }
}

@Composable
private fun ReleasePlayButton(
    playing: Boolean,
    title: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    var focused by remember { mutableStateOf(false) }
    val bgColor by animateColorAsState(
        targetValue = if (highlighted) palette.accent else palette.surfaceRaised,
        animationSpec = if (palette.liteGpuMode) snap() else tween(150, easing = ReveraEaseOut),
        label = "discogPlayBg",
    )
    val contentColor = if (highlighted) palette.onAccent else palette.textPrimary
    Surface(
        shape = CircleShape,
        color = bgColor,
        contentColor = contentColor,
        modifier = Modifier
            .size(38.dp)
            .semantics { role = Role.Button }
            .onFocusChanged { focused = it.isFocused }
            .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.textPrimary, CircleShape) else Modifier)
            .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Box(contentAlignment = Alignment.Center) {
            ReveraGlyphSwap(targetState = playing, liteGpuMode = palette.liteGpuMode) { isPlaying ->
                Icon(
                    imageVector = if (isPlaying) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                    contentDescription = "${if (isPlaying) strings.t("hero.pause", "Pause") else strings.t("hero.play", "Play")} $title",
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun DiscographyInlineActionPill(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    active: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = when {
            active && hovered -> palette.textPrimary.copy(alpha = 0.90f)
            active -> palette.textPrimary
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "discogActionBg",
    )
    val fg = if (active) palette.page else palette.textPrimary
    Row(
        modifier = Modifier
            .height(36.dp)
            .semantics { role = Role.Button }
            .onFocusChanged { focused = it.isFocused }
            .clip(ActionPillShape)
            .background(bg)
            .then(
                when {
                    isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, ActionPillShape)
                    !active && palette.isAmoled -> Modifier.border(1.dp, palette.border, ActionPillShape)
                    else -> Modifier
                },
            )
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
    }
}
