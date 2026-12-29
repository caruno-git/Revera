/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable

private val DialogCardShape = RoundedCornerShape(16.dp)
internal val DialogInputShape = RoundedCornerShape(10.dp)
private val DialogRowShape = RoundedCornerShape(10.dp)
internal val DialogThumbShape = RoundedCornerShape(8.dp)
private val DialogButtonShape = RoundedCornerShape(10.dp)

private sealed interface ActiveGlobalDialog {
    data class CreatePlaylist(val pendingTrack: DesktopAudioTrack?) : ActiveGlobalDialog

    data class AddToPlaylist(val track: DesktopAudioTrack) : ActiveGlobalDialog

    data class TrackCredits(val uri: String, val title: String) : ActiveGlobalDialog
}

@Composable
fun DesktopGlobalDialogs(services: DesktopAppServices, navigator: DesktopNavigator) {
    val palette = LocalReveraPalette.current
    val createOpen by navigator.createPlaylistDialogOpen.collectAsState()
    val addTrack by navigator.addToPlaylistTrack.collectAsState()
    val creditsTarget by navigator.trackCreditsTarget.collectAsState()
    var pendingTrack by remember { mutableStateOf<DesktopAudioTrack?>(null) }

    val currentAdd = addTrack
    val currentCredits = creditsTarget
    val activeDialog: ActiveGlobalDialog? = when {
        createOpen -> ActiveGlobalDialog.CreatePlaylist(pendingTrack)
        currentAdd != null -> ActiveGlobalDialog.AddToPlaylist(currentAdd)
        currentCredits != null -> ActiveGlobalDialog.TrackCredits(currentCredits.first, currentCredits.second)
        else -> null
    }
    var lastDialog by remember { mutableStateOf<ActiveGlobalDialog?>(null) }
    if (activeDialog != null) {
        lastDialog = activeDialog
    }

    val scrimEnter = if (palette.liteGpuMode) fadeIn(tween(0)) else fadeIn(tween(180, easing = ReveraEaseOut))
    val scrimExit = if (palette.liteGpuMode) fadeOut(tween(0)) else fadeOut(tween(140, easing = ReveraStandardEasing))
    val cardEnter = if (palette.liteGpuMode) {
        fadeIn(tween(0))
    } else {
        scaleIn(animationSpec = tween(210, easing = ReveraEaseOut), initialScale = 0.94f) +
            fadeIn(tween(180, easing = ReveraEaseOut))
    }
    val cardExit = if (palette.liteGpuMode) {
        fadeOut(tween(0))
    } else {
        scaleOut(animationSpec = tween(140, easing = ReveraStandardEasing), targetScale = 0.96f) +
            fadeOut(tween(120, easing = ReveraStandardEasing))
    }

    AnimatedVisibility(visible = activeDialog != null, enter = scrimEnter, exit = scrimExit, modifier = Modifier.fillMaxSize()) {
        val current = lastDialog ?: return@AnimatedVisibility
        val cardModifier = Modifier.animateEnterExit(enter = cardEnter, exit = cardExit)
        when (current) {
            is ActiveGlobalDialog.CreatePlaylist -> CreatePlaylistModal(
                services, navigator, current.pendingTrack, cardModifier,
                onDismiss = { pendingTrack = null; navigator.closeCreatePlaylistDialog() },
            )

            is ActiveGlobalDialog.AddToPlaylist -> AddToPlaylistModal(
                current.track, services, navigator, cardModifier,
                onCreateNew = { pendingTrack = current.track; navigator.closeAddToPlaylist(); navigator.openCreatePlaylistDialog() },
                onDismiss = { navigator.closeAddToPlaylist() },
            )

            is ActiveGlobalDialog.TrackCredits -> TrackCreditsModal(
                current.uri, current.title, services, cardModifier,
                onDismiss = { navigator.closeTrackCredits() },
            )
        }
    }
}

@Composable
internal fun DialogScrimFrame(
    title: String,
    subtitle: String? = null,
    cardModifier: Modifier = Modifier,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scrimInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = DialogCardShape,
            elevated = true,
            refraction = false,
            rim = true,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        Modifier
            .clip(DialogCardShape)
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, DialogCardShape)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss)
            .padding(24.dp),
    ) {
        Column(
            modifier = cardModifier
                .widthIn(min = 380.dp, max = 460.dp)
                .fillMaxWidth()
                .then(surfaceModifier)
                .clickable(interactionSource = cardInteraction, indication = null, onClick = {})
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, color = palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!subtitle.isNullOrBlank()) {
                        Text(subtitle, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                DialogCloseButton(onClick = onDismiss)
            }
            content()
        }
    }
}

@Composable
internal fun DialogArtworkThumb(bitmap: ImageBitmap?, fallbackIcon: ImageVector, sizeDp: Int) {
    val palette = LocalReveraPalette.current
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(sizeDp.dp).clip(DialogThumbShape).background(palette.surface)) {
        if (bitmap != null) {
            Image(bitmap = bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(imageVector = fallbackIcon, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size((sizeDp * 0.48f).dp))
        }
    }
}

@Composable
internal fun DialogSelectableRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    tintedBase: Boolean,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val bg = when {
        hovered && enabled -> palette.surfaceHover
        tintedBase -> palette.surface
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DialogRowShape)
            .background(bg)
            .then(if (showFocus && enabled) Modifier.border(2.dp, palette.accent, DialogRowShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .reveraPressable(pressedScale = 0.98f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        leading()
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (tintedBase) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = DesktopTabularNumsFeature),
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun DialogCloseButton(onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val closeLabel = LocalReveraStrings.current.t("panel.close")
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(DialogButtonShape)
            .background(if (hovered) palette.surfaceHover else Color.White.copy(alpha = 0.06f))
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, DialogButtonShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .semantics { contentDescription = closeLabel }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(DesktopReveraIcons.Close, contentDescription = null, tint = if (hovered) palette.textPrimary else palette.textSecondary, modifier = Modifier.size(16.dp))
    }
}

@Composable
internal fun DialogPillButton(label: String, emphasized: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val background = when {
        emphasized && !enabled -> palette.accent.copy(alpha = 0.35f)
        emphasized && hovered -> palette.accent.copy(alpha = 0.88f)
        emphasized -> palette.accent
        hovered && enabled -> palette.surfaceHover
        else -> Color.White.copy(alpha = 0.08f)
    }
    val textColor = when {
        emphasized -> palette.onAccent
        enabled -> palette.textPrimary
        else -> palette.textMuted
    }
    val focusRingColor = if (emphasized) Color.White else palette.accent
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(38.dp)
            .clip(DialogButtonShape)
            .background(background)
            .then(if (showFocus && enabled) Modifier.border(2.dp, focusRingColor, DialogButtonShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 18.dp),
    ) {
        Text(text = label, color = textColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
