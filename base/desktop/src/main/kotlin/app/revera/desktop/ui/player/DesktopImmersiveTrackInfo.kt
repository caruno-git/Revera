/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopClickableArtistsRow
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.isKeyboardFocusVisible

private val LinkFocusShape = RoundedCornerShape(6.dp)
private val TitleLegibilityShadow = Shadow(color = Color.Black.copy(alpha = 0.48f), offset = Offset(0f, 1.5f), blurRadius = 6f)
private val SubtitleLegibilityShadow = Shadow(color = Color.Black.copy(alpha = 0.36f), offset = Offset(0f, 1f), blurRadius = 4f)

@Composable
internal fun ImmersiveTrackMetaRow(
    track: DesktopAudioTrack?,
    isLiked: Boolean,
    activeRightView: ImmersiveRightView?,
    liteGpu: Boolean,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onToggleLike: () -> Unit,
    onToggleCredits: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = track?.title ?: s.t("player.nothing_playing"),
                color = Color.White,
                style = TextStyle(
                    fontSize = 24.sp,
                    lineHeight = 29.sp,
                    letterSpacing = (-0.4).sp,
                    fontWeight = FontWeight.Bold,
                    shadow = TitleLegibilityShadow,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val artistName = track?.artist?.takeIf { it.isNotBlank() }
            val distinctAlbumName = track?.album
                ?.takeIf { it.isNotBlank() && !it.equals(track.title, ignoreCase = true) }
            if (track == null || (artistName == null && distinctAlbumName == null)) {
                Text(
                    text = s.t("player.choose_track"),
                    color = Color.White.copy(alpha = 0.78f),
                    style = TextStyle(fontSize = 14.sp, shadow = SubtitleLegibilityShadow),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                ImmersiveArtistAlbumRow(
                    track = track,
                    artistName = artistName,
                    distinctAlbumName = distinctAlbumName,
                    services = services,
                    navigator = navigator,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ImmersiveGhostIconButton(
                icon = if (isLiked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite,
                tooltip = if (isLiked) s.t("player.unlike") else s.t("player.like"),
                active = isLiked,
                enabled = track != null,
                liteGpu = liteGpu,
                iconSize = 17.dp,
                buttonSize = 36.dp,
                subtleCircle = true,
                activeTint = palette.accent,
                onClick = onToggleLike,
            )
            ImmersiveGhostIconButton(
                icon = DesktopReveraIcons.AddToPlaylist,
                tooltip = s.t("player.add_to_playlist"),
                active = false,
                enabled = track != null,
                liteGpu = liteGpu,
                iconSize = 17.dp,
                buttonSize = 36.dp,
                subtleCircle = true,
                onClick = { track?.let(navigator::openAddToPlaylist) },
            )
            ImmersiveGhostIconButton(
                icon = DesktopReveraIcons.Info,
                tooltip = s.t("now_playing.credits"),
                active = activeRightView == ImmersiveRightView.CREDITS,
                enabled = track != null,
                liteGpu = liteGpu,
                iconSize = 17.dp,
                buttonSize = 36.dp,
                subtleCircle = true,
                onClick = onToggleCredits,
            )
            ImmersiveGhostIconButton(
                icon = DesktopReveraIcons.Share,
                tooltip = s.t("hero.share"),
                active = false,
                enabled = track != null,
                liteGpu = liteGpu,
                iconSize = 16.dp,
                buttonSize = 36.dp,
                subtleCircle = true,
                onClick = {
                    val active = track ?: return@ImmersiveGhostIconButton
                    val target = buildDesktopShareUrl(active.uri)
                        ?: listOf(active.title, active.artist).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { active.uri }
                    if (copyToDesktopClipboard(target)) {
                        navigator.showStatus(s.t("hero.link_copied"))
                    } else {
                        navigator.showStatus(target)
                    }
                },
            )
        }
    }
}

@Composable
private fun ImmersiveArtistAlbumRow(
    track: DesktopAudioTrack,
    artistName: String?,
    distinctAlbumName: String?,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (artistName != null) {
            DesktopClickableArtistsRow(
                track = track,
                services = services,
                navigator = navigator,
                color = Color.White.copy(alpha = 0.84f),
                hoverColor = Color.White,
                separatorColor = Color.White.copy(alpha = 0.70f),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                shadow = SubtitleLegibilityShadow,
                exitFullscreen = true,
                modifier = if (distinctAlbumName != null) Modifier.widthIn(max = 248.dp) else Modifier.weight(1f, fill = false),
            )
        }
        if (distinctAlbumName != null) {
            if (artistName != null) {
                Text(
                    text = " \u00B7 ",
                    color = Color.White.copy(alpha = 0.56f),
                    fontSize = 13.5.sp,
                    maxLines = 1,
                )
            }
            val albumUri = track.albumUri?.takeIf { it.isNotBlank() }
            val albumInteraction = remember { MutableInteractionSource() }
            val albumHovered by albumInteraction.collectIsHoveredAsState()
            var albumFocused by remember { mutableStateOf(false) }
            val showAlbumFocus = isKeyboardFocusVisible(albumFocused)
            val albumMod = if (albumUri != null) {
                Modifier
                    .weight(1f, fill = false)
                    .then(if (showAlbumFocus) Modifier.border(2.dp, palette.accent, LinkFocusShape) else Modifier)
                    .hoverable(albumInteraction)
                    .onFocusChanged { albumFocused = it.isFocused }
                    .semantics { contentDescription = s.tf("player.open_album", distinctAlbumName) }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(
                        interactionSource = albumInteraction,
                        indication = null,
                        role = Role.Button,
                    ) {
                        navigator.setImmersiveFullscreen(false)
                        navigator.navigate(DesktopRoute.ContextDetail(albumUri, MediaKind.ALBUM, distinctAlbumName))
                    }
            } else {
                Modifier.weight(1f, fill = false)
            }
            Text(
                text = distinctAlbumName,
                color = if (albumUri != null && albumHovered) Color.White else Color.White.copy(alpha = 0.72f),
                style = TextStyle(
                    fontSize = 13.5.sp,
                    textDecoration = if (albumUri != null && albumHovered) TextDecoration.Underline else TextDecoration.None,
                    shadow = SubtitleLegibilityShadow,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = albumMod,
            )
        }
    }
}

@Composable
internal fun ImmersiveUtilityControlsRow(
    activeRightView: ImmersiveRightView?,
    jamActive: Boolean,
    sleepTimerRemainingMs: Long?,
    sleepTimerEndOfTrack: Boolean,
    volume: Float,
    muted: Boolean,
    abLoopActive: Boolean,
    liteGpu: Boolean,
    compact: Boolean,
    onToggleDsp: () -> Unit,
    onToggleDevices: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
) {
    val s = LocalReveraStrings.current
    val sleepActive = sleepTimerRemainingMs != null || sleepTimerEndOfTrack
    val sliderWidth = if (compact) 88.dp else 116.dp

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (sleepActive) {
                val sleepLabel = sleepTimerRemainingMs?.let(::formatDurationMs) ?: s.t("player.end_of_track")
                DesktopCompactStatusPill(
                    icon = DesktopReveraIcons.SleepTimer,
                    label = sleepLabel,
                    active = activeRightView == ImmersiveRightView.DSP,
                    onClick = onToggleDsp,
                )
            }
            if (abLoopActive) {
                DesktopCompactStatusPill(
                    icon = DesktopReveraIcons.AbLoop,
                    label = "A-B",
                    active = activeRightView == ImmersiveRightView.DSP,
                    onClick = onToggleDsp,
                )
            }

            DesktopVolumeControl(
                volume = volume,
                muted = muted,
                onToggleMute = onToggleMute,
                onVolumeChange = onVolumeChange,
                sliderWidth = sliderWidth,
                buttonSize = 34.dp,
                activeColor = Color.White,
                inactiveColor = Color.White.copy(alpha = 0.22f),
                iconTint = Color.White.copy(alpha = 0.84f),
            )

            ImmersiveGhostIconButton(
                icon = DesktopReveraIcons.Devices,
                tooltip = s.t("player.devices"),
                active = activeRightView == ImmersiveRightView.DEVICES || jamActive,
                enabled = true,
                liteGpu = liteGpu,
                iconSize = 16.dp,
                buttonSize = 34.dp,
                showActiveDot = true,
                onClick = onToggleDevices,
            )
        }
    }
}
