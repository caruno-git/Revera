/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun EditPlaylistDetailsDialog(
    initialName: String,
    initialDescription: String,
    initialImageUrl: String?,
    services: DesktopAppServices,
    canEditCover: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String, coverEdit: PlaylistCoverEdit) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    var name by remember(initialName) { mutableStateOf(initialName) }
    var description by remember(initialDescription) { mutableStateOf(initialDescription) }
    var coverEdit by remember(initialImageUrl) { mutableStateOf<PlaylistCoverEdit>(PlaylistCoverEdit.Keep) }
    var pickingCover by remember { mutableStateOf(false) }
    val coverHover = remember { MutableInteractionSource() }
    val coverHovered by coverHover.collectIsHoveredAsState()
    val trackNameFocus = rememberDesktopTextInputFocusCallback()
    val trackDescFocus = rememberDesktopTextInputFocusCallback()

    fun launchPicker() {
        if (pickingCover) return
        scope.launch {
            pickingCover = true
            try {
                val picked = pickAndEncodePlaylistCover(services, strings.t("hero.change_cover"))
                if (picked != null) {
                    coverEdit = PlaylistCoverEdit.Replace(picked.first, picked.second)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep existing cover selection when decoding fails.
            } finally {
                pickingCover = false
            }
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.border,
        cursorColor = palette.accent,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text(strings.t("hero.edit_details"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (canEditCover) {
                    val coverShape = RoundedCornerShape(6.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(104.dp)
                                .clip(coverShape)
                                .background(palette.surface)
                                .hoverable(coverHover)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(enabled = !pickingCover) { launchPicker() },
                            contentAlignment = Alignment.Center,
                        ) {
                            when (val current = coverEdit) {
                                is PlaylistCoverEdit.Replace -> Image(
                                    bitmap = current.preview,
                                    contentDescription = strings.t("hero.change_cover"),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                PlaylistCoverEdit.Remove -> DesktopArtworkBox(
                                    null,
                                    null,
                                    services,
                                    name,
                                    Modifier.fillMaxSize(),
                                    coverShape,
                                    MediaKind.PLAYLIST,
                                )
                                PlaylistCoverEdit.Keep -> DesktopArtworkBox(
                                    initialImageUrl,
                                    null,
                                    services,
                                    name,
                                    Modifier.fillMaxSize(),
                                    coverShape,
                                    MediaKind.PLAYLIST,
                                )
                            }
                            if (coverHovered) {
                                Box(
                                    modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PhotoCamera,
                                        contentDescription = strings.t("hero.change_cover"),
                                        tint = Color.White,
                                        modifier = Modifier.size(26.dp),
                                    )
                                }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            DesktopSecondaryButton(
                                label = strings.t("hero.change_cover"),
                                icon = Icons.Rounded.PhotoCamera,
                                enabled = !pickingCover,
                                onClick = { launchPicker() },
                            )
                            val canRemove = (coverEdit is PlaylistCoverEdit.Replace) ||
                                (coverEdit is PlaylistCoverEdit.Keep && !initialImageUrl.isNullOrBlank())
                            if (canRemove) {
                                DesktopSecondaryButton(
                                    label = strings.t("hero.remove_cover"),
                                    icon = Icons.Rounded.DeleteOutline,
                                    enabled = !pickingCover,
                                    onClick = { coverEdit = PlaylistCoverEdit.Remove },
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text(strings.t("kind.playlist"), color = palette.textMuted) },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth().onFocusChanged { trackNameFocus(it.isFocused) },
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    minLines = 2,
                    maxLines = 4,
                    placeholder = { Text(strings.t("hero.description_label"), color = palette.textMuted) },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth().onFocusChanged { trackDescFocus(it.isFocused) },
                )
            }
        },
        confirmButton = {
            DesktopPrimaryButton(
                label = strings.t("common.save"),
                enabled = name.trim().isNotEmpty() && !pickingCover,
                onClick = { onConfirm(name.trim(), description.trim(), coverEdit) },
            )
        },
        dismissButton = { DesktopSecondaryButton(strings.t("common.cancel"), onClick = onDismiss) },
    )
}

@Composable
internal fun DeletePlaylistDialog(playlistName: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text(strings.t("hero.delete"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                text = strings.tf("hero.delete_confirm", playlistName),
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        },
        confirmButton = { DesktopSecondaryButton(strings.t("common.delete"), destructive = true, onClick = onConfirm) },
        dismissButton = { DesktopSecondaryButton(strings.t("common.cancel"), onClick = onDismiss) },
    )
}
