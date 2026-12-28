/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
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
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    var inputFocused by remember { mutableStateOf(false) }
    val trackFocus = rememberDesktopTextInputFocusCallback { inputFocused = it }
    var name by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val emptyNameError = if (strings.isRussian) {
        "\u0412\u0432\u0435\u0434\u0438\u0442\u0435 \u043D\u0430\u0437\u0432\u0430\u043D\u0438\u0435 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442\u0430."
    } else {
        "Enter a playlist name."
    }
    val accountError = if (strings.isRussian) {
        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0441\u043E\u0437\u0434\u0430\u0442\u044C \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442 \u0432 \u0442\u0435\u043A\u0443\u0449\u0435\u043C \u0430\u043A\u043A\u0430\u0443\u043D\u0442\u0435."
    } else {
        "Could not create a playlist with this account."
    }
    val genericCreateError = if (strings.isRussian) {
        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0441\u043E\u0437\u0434\u0430\u0442\u044C \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442. \u041F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u0441\u043D\u043E\u0432\u0430."
    } else {
        "Could not create playlist. Please try again."
    }
    val placeholderLabel = if (strings.isRussian) {
        "\u041D\u0430\u0437\u0432\u0430\u043D\u0438\u0435 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442\u0430"
    } else {
        "Playlist name"
    }
    val createBtnLabel = if (submitting) {
        if (strings.isRussian) "\u0421\u043E\u0437\u0434\u0430\u043D\u0438\u0435..." else "Creating..."
    } else {
        if (strings.isRussian) "\u0421\u043E\u0437\u0434\u0430\u0442\u044C" else "Create"
    }

    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    val submit: () -> Unit = {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            errorMessage = emptyNameError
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
                            if (strings.isRussian) {
                                "\u041F\u043B\u0435\u0439\u043B\u0438\u0441\u0442 \u00AB$trimmed\u00BB \u0441\u043E\u0437\u0434\u0430\u043D, \u0442\u0440\u0435\u043A \u0434\u043E\u0431\u0430\u0432\u043B\u0435\u043D"
                            } else {
                                "Created \"$trimmed\" and added \"${pendingTrack.title}\""
                            }
                        } else {
                            if (strings.isRussian) {
                                "\u041F\u043B\u0435\u0439\u043B\u0438\u0441\u0442 \u00AB$trimmed\u00BB \u0441\u043E\u0437\u0434\u0430\u043D"
                            } else {
                                "Created playlist \"$trimmed\""
                            }
                        }
                        navigator.showStatus(msg)
                    } else {
                        errorMessage = accountError
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    services.logger.warn("DesktopDialogs", "Create playlist failed: ${e.message}", e)
                    errorMessage = genericCreateError
                } finally {
                    submitting = false
                }
            }
        }
    }

    val subtitle = pendingTrack?.let {
        if (strings.isRussian) {
            "\u0422\u0430\u043A\u0436\u0435 \u0434\u043E\u0431\u0430\u0432\u0438\u0442 \u00AB${it.title}\u00BB"
        } else {
            "Will also add \"${it.title}\""
        }
    }

    DialogScrimFrame(
        title = strings.t("library.create_playlist"),
        subtitle = subtitle,
        cardModifier = cardModifier,
        onDismiss = { if (!submitting) onDismiss() },
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(DialogInputShape)
                .background(palette.surface)
                .then(
                    if (inputFocused) Modifier.border(2.dp, palette.accent, DialogInputShape)
                    else Modifier.border(1.dp, palette.border, DialogInputShape),
                )
                .padding(horizontal = 14.dp),
        ) {
            if (name.isEmpty()) Text(placeholderLabel, color = palette.textMuted, fontSize = 14.sp)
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
            DialogPillButton(strings.t("common.cancel"), emphasized = false, enabled = !submitting, onClick = onDismiss)
            Spacer(Modifier.size(10.dp))
            DialogPillButton(createBtnLabel, emphasized = true, enabled = !submitting && name.isNotBlank(), onClick = submit)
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
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val playlists by services.library.playlists.collectAsState()
    val editablePlaylists = remember(playlists) { playlists.filter { it.editable } }
    val trackArt = rememberDesktopArtwork(track.coverUrl, track.localPath, services)
    var busyPlaylistUri by remember { mutableStateOf<String?>(null) }
    var filterQuery by remember { mutableStateOf("") }
    var filterFocused by remember { mutableStateOf(false) }
    val trackFilterFocus = rememberDesktopTextInputFocusCallback { filterFocused = it }

    val trimmedQuery = filterQuery.trim()
    val visiblePlaylists = remember(editablePlaylists, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            editablePlaylists
        } else {
            editablePlaylists.filter { pl ->
                pl.name.contains(trimmedQuery, ignoreCase = true) ||
                    (pl.owner?.contains(trimmedQuery, ignoreCase = true) == true)
            }
        }
    }
    val noEditableLabel = if (strings.isRussian) {
        "\u041D\u0435\u0442 \u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B\u0445 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442\u043E\u0432. \u0421\u043E\u0437\u0434\u0430\u0439\u0442\u0435 \u043D\u043E\u0432\u044B\u0439 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442 \u0432\u044B\u0448\u0435."
    } else {
        "No editable playlists yet. Create a new playlist above to save this track."
    }
    val addFailedLabel = if (strings.isRussian) {
        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0434\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u0442\u0440\u0435\u043A \u0432 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442"
    } else {
        "Could not add track to playlist"
    }

    DialogScrimFrame(
        title = strings.t("player.add_to_playlist"),
        cardModifier = cardModifier,
        onDismiss = { if (busyPlaylistUri == null) onDismiss() },
    ) {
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
            title = strings.t("library.create_playlist"),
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

        if (editablePlaylists.size > 6) {
            val filterPlaceholder = strings.t("library.filter_placeholder")
            val clearLabel = strings.t("common.clear_filter")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .clip(DialogInputShape)
                    .background(palette.surface)
                    .then(
                        if (filterFocused) Modifier.border(2.dp, palette.accent, DialogInputShape)
                        else Modifier.border(1.dp, palette.border, DialogInputShape),
                    )
                    .padding(start = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DesktopReveraIcons.Search, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(15.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (filterQuery.isEmpty()) {
                        Text(filterPlaceholder, color = palette.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    BasicTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = LocalTextStyle.current.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                        ),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { trackFilterFocus(it.isFocused) }
                            .semantics { contentDescription = filterPlaceholder },
                    )
                }
                if (filterQuery.isNotEmpty()) {
                    val clearInteraction = remember { MutableInteractionSource() }
                    val clearHovered by clearInteraction.collectIsHoveredAsState()
                    var clearFocused by remember { mutableStateOf(false) }
                    val showClearFocus = app.revera.desktop.ui.look.isKeyboardFocusVisible(clearFocused)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(if (clearHovered) palette.surfaceHover else Color.Transparent)
                            .then(if (showClearFocus) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
                            .hoverable(clearInteraction)
                            .onFocusChanged { clearFocused = it.isFocused }
                            .semantics { contentDescription = clearLabel }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode) { filterQuery = "" },
                    ) {
                        Icon(DesktopReveraIcons.Close, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        if (editablePlaylists.isEmpty()) {
            Text(
                text = noEditableLabel,
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else if (visiblePlaylists.isEmpty()) {
            Text(
                text = strings.t("sidebar.empty_filter"),
                color = palette.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(visiblePlaylists, key = { it.uri }) { playlist ->
                    val artwork = rememberDesktopArtwork(coverUrl = playlist.imageUrl, services = services)
                    val meta = when {
                        playlist.trackCount == 1 -> strings.t("hero.track_one")
                        playlist.trackCount > 1 -> strings.tf("hero.track_many", playlist.trackCount)
                        else -> playlist.owner.orEmpty()
                    }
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
                                    val addedMsg = if (strings.isRussian) {
                                        "\u0414\u043E\u0431\u0430\u0432\u043B\u0435\u043D\u043E \u0432 \u00AB${playlist.name}\u00BB"
                                    } else {
                                        "Added \"${track.title}\" to \"${playlist.name}\""
                                    }
                                    navigator.showStatus(addedMsg)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    services.logger.warn("DesktopDialogs", "Add track failed: ${e.message}", e)
                                    navigator.showStatus(addFailedLabel)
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
    val strings = LocalReveraStrings.current
    var loading by remember(trackUri) { mutableStateOf(true) }
    var credits by remember(trackUri) { mutableStateOf<DesktopTrackCredits?>(null) }
    var errorMessage by remember(trackUri) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(trackUri) { mutableIntStateOf(0) }

    val loadErrorLabel = if (strings.isRussian) {
        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u0441\u0432\u0435\u0434\u0435\u043D\u0438\u044F \u043E\u0431 \u0430\u0432\u0442\u043E\u0440\u0430\u0445."
    } else {
        "Could not load track credits."
    }
    val emptyCreditsLabel = if (strings.isRussian) {
        "\u0421\u0432\u0435\u0434\u0435\u043D\u0438\u044F \u043E\u0431 \u0430\u0432\u0442\u043E\u0440\u0430\u0445 \u0434\u043B\u044F \u044D\u0442\u043E\u0433\u043E \u0442\u0440\u0435\u043A\u0430 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B."
    } else {
        "Credits are not available for this track."
    }

    LaunchedEffect(trackUri, reloadNonce) {
        loading = true
        errorMessage = null
        try {
            credits = services.library.loadTrackCredits(trackUri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopDialogs", "Load track credits failed: ${e.message}", e)
            errorMessage = loadErrorLabel
        } finally {
            loading = false
        }
    }

    DialogScrimFrame(
        title = strings.t("now_playing.credits"),
        subtitle = credits?.trackTitle?.takeIf { it.isNotBlank() } ?: trackTitle,
        cardModifier = cardModifier,
        onDismiss = onDismiss,
    ) {
        val loaded = credits
        val err = errorMessage
        when {
            loading -> DesktopListSkeleton(
                rowCount = 4,
                showLeadingArtwork = false,
                modifier = Modifier.padding(vertical = 6.dp),
            )

            err != null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(err, color = palette.destructive, fontSize = 13.sp)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogPillButton(strings.t("common.retry"), emphasized = true, enabled = true, onClick = { reloadNonce += 1 })
                }
            }

            loaded == null || loaded.roles.isEmpty() -> Text(
                text = emptyCreditsLabel,
                color = palette.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 10.dp),
            )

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
                    val sourceLine = if (strings.isRussian) {
                        "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A: $sourceLabel"
                    } else {
                        "Source: $sourceLabel"
                    }
                    Text(sourceLine, color = palette.textMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}
