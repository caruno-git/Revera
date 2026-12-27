/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CreatePlaylistModal(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    pendingTrack: DesktopAudioTrack?,
    cardModifier: Modifier,
    onDismiss: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val trackFocus = rememberDesktopTextInputFocusCallback()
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
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { trackFocus(it.isFocused) }
                    .onPreviewKeyEvent { ev ->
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
internal fun AddToPlaylistModal(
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
internal fun TrackCreditsModal(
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
