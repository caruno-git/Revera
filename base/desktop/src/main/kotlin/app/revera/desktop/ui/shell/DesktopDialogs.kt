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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val DialogCardShape = RoundedCornerShape(16.dp)
private val DialogInputShape = RoundedCornerShape(10.dp)
private val DialogRowShape = RoundedCornerShape(8.dp)
private val DialogThumbShape = RoundedCornerShape(6.dp)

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

    val scrimEnter = if (palette.liteGpuMode) fadeIn(tween(0)) else fadeIn(tween(180))
    val scrimExit = if (palette.liteGpuMode) fadeOut(tween(0)) else fadeOut(tween(140))
    val cardEnter = if (palette.liteGpuMode) fadeIn(tween(0)) else scaleIn(animationSpec = tween(210), initialScale = 0.93f) + fadeIn(tween(180))
    val cardExit = if (palette.liteGpuMode) fadeOut(tween(0)) else scaleOut(animationSpec = tween(140), targetScale = 0.95f) + fadeOut(tween(120))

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
private fun DialogScrimFrame(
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
            refraction = true,
            rim = true,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        Modifier.clip(DialogCardShape).background(palette.surfaceRaised).border(1.dp, palette.border, DialogCardShape)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.60f))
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
private fun CreatePlaylistModal(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    pendingTrack: DesktopAudioTrack?,
    cardModifier: Modifier,
    onDismiss: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    var name by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    val submit: () -> Unit = {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            errorMessage = "Enter a playlist name."
        } else if (!submitting) {
            submitting = true
            errorMessage = null
            scope.launch {
                try {
                    val createdUri = services.library.createPlaylist(trimmed)
                    if (createdUri != null) {
                        if (pendingTrack != null) services.library.addTrackToPlaylist(createdUri, pendingTrack.uri)
                        services.library.refreshLibrary(force = true)
                        onDismiss()
                        navigator.navigate(DesktopRoute.ContextDetail(createdUri, MediaKind.PLAYLIST, trimmed))
                        val msg = if (pendingTrack != null) {
                            "Created \"$trimmed\" and added \"${pendingTrack.title}\""
                        } else {
                            "Created playlist \"$trimmed\""
                        }
                        navigator.showStatus(msg)
                    } else {
                        errorMessage = "Could not create playlist with the current account."
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    services.logger.warn("DesktopDialogs", "Create playlist failed: ${e.message}", e)
                    errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Could not create playlist."
                } finally {
                    submitting = false
                }
            }
        }
    }

    DialogScrimFrame("Create Playlist", pendingTrack?.let { "Will also add \"${it.title}\"" }, cardModifier, onDismiss = { if (!submitting) onDismiss() }) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier.fillMaxWidth().height(44.dp).clip(DialogInputShape).background(palette.surface).border(1.dp, palette.glassEdge, DialogInputShape).padding(horizontal = 14.dp),
        ) {
            if (name.isEmpty()) Text("Playlist name", color = palette.textMuted, fontSize = 14.sp)
            BasicTextField(
                value = name,
                onValueChange = { name = it; if (errorMessage != null) errorMessage = null },
                enabled = !submitting,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(palette.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).onPreviewKeyEvent { ev ->
                    when {
                        ev.type != KeyEventType.KeyDown -> false
                        ev.key == Key.Enter || ev.key == Key.NumPadEnter -> true.also { submit() }
                        ev.key == Key.Escape -> true.also { if (!submitting) onDismiss() }
                        else -> false
                    }
                },
            )
        }

        errorMessage?.let { Text(it, color = palette.destructive, fontSize = 12.sp) }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            DialogPillButton("Cancel", emphasized = false, enabled = !submitting, onClick = onDismiss)
            Spacer(Modifier.size(10.dp))
            DialogPillButton(if (submitting) "Creating..." else "Create", emphasized = true, enabled = !submitting && name.isNotBlank(), onClick = submit)
        }
    }
}

@Composable
private fun AddToPlaylistModal(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    cardModifier: Modifier,
    onCreateNew: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val playlists by services.library.playlists.collectAsState()
    val editablePlaylists = remember(playlists) { playlists.filter { it.editable } }
    val trackArt = rememberDesktopArtwork(track.coverUrl, track.localPath, services)
    var busyPlaylistUri by remember { mutableStateOf<String?>(null) }

    DialogScrimFrame("Add to Playlist", cardModifier = cardModifier, onDismiss = { if (busyPlaylistUri == null) onDismiss() }) {
        Row(
            modifier = Modifier.fillMaxWidth().clip(DialogInputShape).background(palette.surface).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DialogArtworkThumb(trackArt, DesktopReveraIcons.Playlists, sizeDp = 40)
            Column(modifier = Modifier.weight(1f)) {
                Text(track.title, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (track.artist.isNotBlank()) Text(track.artist, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        DialogSelectableRow(
            title = "Create New Playlist",
            subtitle = "",
            enabled = busyPlaylistUri == null,
            tintedBase = true,
            onClick = onCreateNew,
            leading = {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(34.dp).clip(DialogThumbShape).background(palette.accent.copy(alpha = 0.18f))) {
                    Icon(DesktopReveraIcons.Add, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                }
            },
        )

        if (editablePlaylists.isEmpty()) {
            Text(
                text = "No editable playlists available yet. Create a new playlist above to save this track.",
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(editablePlaylists, key = { it.uri }) { playlist ->
                    val artwork = rememberDesktopArtwork(coverUrl = playlist.imageUrl, services = services)
                    val meta = if (playlist.trackCount > 0) "${playlist.trackCount} tracks" else playlist.owner.orEmpty()
                    val isBusy = busyPlaylistUri == playlist.uri
                    DialogSelectableRow(
                        title = playlist.name,
                        subtitle = meta,
                        enabled = busyPlaylistUri == null,
                        tintedBase = false,
                        onClick = {
                            busyPlaylistUri = playlist.uri
                            scope.launch {
                                try {
                                    services.library.addTrackToPlaylist(playlist.uri, track.uri)
                                    onDismiss()
                                    navigator.showStatus("Added \"${track.title}\" to \"${playlist.name}\"")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    services.logger.warn("DesktopDialogs", "Add track failed: ${e.message}", e)
                                    navigator.showStatus(e.message?.takeIf { it.isNotBlank() } ?: "Could not add track to playlist")
                                } finally {
                                    busyPlaylistUri = null
                                }
                            }
                        },
                        leading = { DialogArtworkThumb(artwork, DesktopReveraIcons.Playlists, sizeDp = 34) },
                        trailing = if (isBusy) {
                            { CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.accent) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackCreditsModal(
    trackUri: String,
    trackTitle: String,
    services: DesktopAppServices,
    cardModifier: Modifier,
    onDismiss: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    var loading by remember(trackUri) { mutableStateOf(true) }
    var credits by remember(trackUri) { mutableStateOf<DesktopTrackCredits?>(null) }
    var errorMessage by remember(trackUri) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(trackUri) { mutableIntStateOf(0) }

    LaunchedEffect(trackUri, reloadNonce) {
        loading = true
        errorMessage = null
        try {
            credits = services.library.loadTrackCredits(trackUri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopDialogs", "Load track credits failed: ${e.message}", e)
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Could not load track credits."
        } finally {
            loading = false
        }
    }

    DialogScrimFrame(
        title = "Credits",
        subtitle = credits?.trackTitle?.takeIf { it.isNotBlank() } ?: trackTitle,
        cardModifier = cardModifier,
        onDismiss = onDismiss,
    ) {
        val loaded = credits
        val err = errorMessage
        when {
            loading -> Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
                Text("Loading credits...", color = palette.textSecondary, fontSize = 13.sp)
            }

            err != null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(err, color = palette.destructive, fontSize = 13.sp)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogPillButton("Retry", emphasized = true, enabled = true, onClick = { reloadNonce += 1 })
                }
            }

            loaded == null || loaded.roles.isEmpty() -> Text("Credits are not available for this track.", color = palette.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(vertical = 10.dp))

            else -> {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(loaded.roles) { (roleLabel, contributors) ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(roleLabel, color = palette.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(contributors.joinToString(", ").ifBlank { "-" }, color = palette.textPrimary, fontSize = 14.sp, lineHeight = 20.sp)
                        }
                    }
                }
                loaded.source?.takeIf { it.isNotBlank() }?.let { sourceLabel ->
                    Text("Source: $sourceLabel", color = palette.textMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun DialogArtworkThumb(bitmap: ImageBitmap?, fallbackIcon: ImageVector, sizeDp: Int) {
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
private fun DialogSelectableRow(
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
    val bg = when {
        hovered && enabled -> Color.White.copy(alpha = 0.10f)
        tintedBase -> Color.White.copy(alpha = 0.05f)
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(DialogRowShape).background(bg).hoverable(interaction)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .reveraPressable(pressedScale = 0.98f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        leading()
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontSize = 13.sp, fontWeight = if (tintedBase) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = palette.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

@Composable
private fun DialogCloseButton(onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(30.dp).clip(CircleShape)
            .background(if (hovered) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.06f))
            .hoverable(interaction)
            .semantics { contentDescription = "Close dialog" }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(DesktopReveraIcons.Close, contentDescription = null, tint = if (hovered) palette.textPrimary else palette.textSecondary, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun DialogPillButton(label: String, emphasized: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val background = when {
        emphasized && !enabled -> palette.accent.copy(alpha = 0.35f)
        emphasized && hovered -> palette.accent.copy(alpha = 0.88f)
        emphasized -> palette.accent
        hovered && enabled -> Color.White.copy(alpha = 0.14f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val textColor = when {
        emphasized -> palette.onAccent
        enabled -> palette.textPrimary
        else -> palette.textMuted
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.height(34.dp).clip(CircleShape).background(background).hoverable(interaction)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .reveraPressable(pressedScale = 0.95f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 18.dp),
    ) {
        Text(text = label, color = textColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
