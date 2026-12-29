/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class LocalFilesView(val labelKey: String) {
    TRACKS("search.tracks"),
    ALBUMS("search.albums"),
    ARTISTS("search.artists"),
}

@Composable
fun DesktopLocalFilesPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    val localLibrary by services.library.localLibrary.collectAsState()
    val settings by services.settings.settings.collectAsState()

    var activeView by remember { mutableStateOf(LocalFilesView.TRACKS) }
    var filterQuery by remember { mutableStateOf("") }
    var selectedAlbumId by remember { mutableStateOf<String?>(null) }
    var selectedArtistName by remember { mutableStateOf<String?>(null) }
    var showFolderFilters by remember { mutableStateOf(false) }

    val trimmedFilter = filterQuery.trim()
    val allAudioTracks = remember(localLibrary.tracks) {
        localLibrary.tracks.map { it.toAudioTrack() }
    }
    val filteredTracks = remember(allAudioTracks, trimmedFilter) {
        if (trimmedFilter.isBlank()) allAudioTracks
        else allAudioTracks.filter { tr ->
            tr.title.contains(trimmedFilter, ignoreCase = true) ||
                tr.artist.contains(trimmedFilter, ignoreCase = true) ||
                tr.album.contains(trimmedFilter, ignoreCase = true) ||
                (tr.codec?.contains(trimmedFilter, ignoreCase = true) == true)
        }
    }
    val filteredAlbums = remember(localLibrary.albums, trimmedFilter) {
        if (trimmedFilter.isBlank()) localLibrary.albums
        else localLibrary.albums.filter { album ->
            album.name.contains(trimmedFilter, ignoreCase = true) ||
                album.artist.contains(trimmedFilter, ignoreCase = true)
        }
    }
    val filteredArtists = remember(localLibrary.artists, trimmedFilter) {
        if (trimmedFilter.isBlank()) localLibrary.artists
        else localLibrary.artists.filter { artist ->
            artist.name.contains(trimmedFilter, ignoreCase = true)
        }
    }
    val selectedAlbum = remember(localLibrary.albums, selectedAlbumId) {
        selectedAlbumId?.let { id -> localLibrary.albums.firstOrNull { it.id == id } }
    }

    val addFolderAction: () -> Unit = {
        scope.launch {
            val chosen = withContext(Dispatchers.IO) {
                services.os.pickDirectory(if (strings.isRussian) "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u043F\u0430\u043F\u043A\u0443 \u0441 \u043C\u0443\u0437\u044B\u043A\u043E\u0439" else "Select Local Music Folder")
            }
            if (chosen != null) {
                try {
                    services.library.addLocalFolder(chosen.absolutePath)
                    navigator.showStatus(if (strings.isRussian) "\u0414\u043E\u0431\u0430\u0432\u043B\u0435\u043D\u0430 \u043F\u0430\u043F\u043A\u0430: ${chosen.name}" else "Added local folder: ${chosen.name}")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    navigator.showStatus(if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0434\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u043F\u0430\u043F\u043A\u0443" else "Failed to add folder")
                }
            }
        }
    }

    val rescanAction: () -> Unit = {
        scope.launch {
            try {
                services.library.scanLocalFolders()
                navigator.showStatus(if (strings.isRussian) "\u0421\u043A\u0430\u043D\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u0435 \u0437\u0430\u0432\u0435\u0440\u0448\u0435\u043D\u043E" else "Local music scan complete")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                navigator.showStatus(if (strings.isRussian) "\u041E\u0448\u0438\u0431\u043A\u0430 \u0441\u043A\u0430\u043D\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u044F" else "Scan failed")
            }
        }
    }

    val summaryText = remember(localLibrary.tracks.size, localLibrary.albums.size, localLibrary.artists.size, settings.localMusicDirectories.size, strings) {
        when {
            settings.localMusicDirectories.isEmpty() -> if (strings.isRussian) "\u041F\u0430\u043F\u043A\u0438 \u0441 \u043C\u0443\u0437\u044B\u043A\u043E\u0439 \u043D\u0435 \u0432\u044B\u0431\u0440\u0430\u043D\u044B" else "No music folders configured"
            localLibrary.tracks.isEmpty() -> if (strings.isRussian) "\u041F\u0430\u043F\u043E\u043A: ${settings.localMusicDirectories.size}" else "${settings.localMusicDirectories.size} folder(s) configured"
            strings.isRussian -> "${localLibrary.tracks.size} \u0442\u0440\u0435\u043A\u043E\u0432 · ${localLibrary.albums.size} \u0430\u043B\u044C\u0431\u043E\u043C\u043E\u0432 · ${localLibrary.artists.size} \u0438\u0441\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u0435\u0439"
            else -> "${localLibrary.tracks.size} tracks · ${localLibrary.albums.size} albums · ${localLibrary.artists.size} artists"
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.pageFill)
            .padding(start = 26.dp, end = 20.dp, top = 22.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.t("local.title"),
                    color = palette.textPrimary,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = summaryText,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopSearchInput(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = strings.t("library.filter_placeholder"),
                    modifier = Modifier.width(240.dp),
                )
                DesktopPrimaryButton(
                    label = strings.t("local.add_folder"),
                    icon = Icons.Rounded.CreateNewFolder,
                    onClick = addFolderAction,
                )
                DesktopSecondaryButton(
                    label = if (localLibrary.scanning) "${strings.t("local.rescan")}\u2026" else strings.t("local.rescan"),
                    icon = Icons.Rounded.Refresh,
                    enabled = !localLibrary.scanning && settings.localMusicDirectories.isNotEmpty(),
                    onClick = rescanAction,
                )
            }
        }

        if (settings.localMusicDirectories.isNotEmpty() || settings.excludedLocalFolders.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            ConfiguredFoldersBar(
                directories = settings.localMusicDirectories,
                subfolders = localLibrary.folders,
                excludedFolders = settings.excludedLocalFolders,
                showExcludedPanel = showFolderFilters,
                onToggleExcludedPanel = { showFolderFilters = !showFolderFilters },
                onRevealFolder = { path ->
                    scope.launch {
                        withContext(Dispatchers.IO) { services.os.revealInFileManager(File(path)) }
                    }
                },
                onRemoveDirectory = { path ->
                    scope.launch {
                        try {
                            services.library.removeLocalFolder(path)
                            val folderName = File(path).name.ifBlank { path }
                            navigator.showStatus(if (strings.isRussian) "\u041F\u0430\u043F\u043A\u0430 \u0443\u0434\u0430\u043B\u0435\u043D\u0430: $folderName" else "Removed folder: $folderName")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            navigator.showStatus(if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0443\u0434\u0430\u043B\u0438\u0442\u044C \u043F\u0430\u043F\u043A\u0443" else "Could not remove folder")
                        }
                    }
                },
                onToggleExcludedFolder = { folderPath ->
                    scope.launch {
                        services.settings.update { current ->
                            val updated = if (folderPath in current.excludedLocalFolders) {
                                current.excludedLocalFolders - folderPath
                            } else {
                                current.excludedLocalFolders + folderPath
                            }
                            current.copy(excludedLocalFolders = updated)
                        }
                        services.library.scanLocalFolders()
                    }
                },
            )
        }

        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LocalFilesView.entries.forEach { view ->
                val count = when (view) {
                    LocalFilesView.TRACKS -> filteredTracks.size
                    LocalFilesView.ALBUMS -> filteredAlbums.size
                    LocalFilesView.ARTISTS -> filteredArtists.size
                }
                DesktopFilterChip(
                    label = strings.t(view.labelKey),
                    count = count.takeIf { it > 0 },
                    selected = activeView == view,
                    onClick = {
                        activeView = view
                        selectedAlbumId = null
                    },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                settings.localMusicDirectories.isEmpty() -> {
                    DesktopEmptyState(
                        title = strings.t("local.empty"),
                        detail = if (strings.isRussian) {
                            "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u043F\u0430\u043F\u043A\u0443 \u0441 \u0444\u0430\u0439\u043B\u0430\u043C\u0438 FLAC, MP3, OGG, Opus, WAV, M4A \u0438\u043B\u0438 AAC. Revera \u043F\u0440\u043E\u0441\u043A\u0430\u043D\u0438\u0440\u0443\u0435\u0442 \u0442\u0435\u0433\u0438 \u0438 \u043E\u0431\u043B\u043E\u0436\u043A\u0438 \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u043E."
                        } else {
                            "Choose a folder on disk containing FLAC, MP3, OGG, Opus, WAV, M4A, or AAC audio files. Revera scans tags and embedded artwork locally."
                        },
                        actionLabel = strings.t("local.add_folder"),
                        onAction = addFolderAction,
                        icon = Icons.Rounded.CreateNewFolder,
                    )
                }

                localLibrary.scanning && localLibrary.tracks.isEmpty() -> {
                    DesktopListSkeleton(rowCount = 8, modifier = Modifier.padding(end = 12.dp))
                }

                localLibrary.tracks.isEmpty() -> {
                    DesktopEmptyState(
                        title = if (strings.isRussian) "\u0410\u0443\u0434\u0438\u043E\u0444\u0430\u0439\u043B\u044B \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D\u044B" else "No supported audio files found",
                        detail = if (strings.isRussian) {
                            "\u0412 \u0432\u044B\u0431\u0440\u0430\u043D\u043D\u044B\u0445 \u043F\u0430\u043F\u043A\u0430\u0445 \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D\u044B \u0444\u0430\u0439\u043B\u044B FLAC, MP3, OGG, Opus, WAV, M4A \u0438\u043B\u0438 AAC. \u041F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u0438\u0441\u043A\u043B\u044E\u0447\u0451\u043D\u043D\u044B\u0435 \u043F\u043E\u0434\u043F\u0430\u043F\u043A\u0438 \u0438\u043B\u0438 \u0434\u043E\u0431\u0430\u0432\u044C\u0442\u0435 \u0434\u0440\u0443\u0433\u0443\u044E \u043F\u0430\u043F\u043A\u0443."
                        } else {
                            "No FLAC, MP3, OGG, Opus, WAV, M4A, or AAC files were found in your active folders. Check excluded subfolders or add another directory."
                        },
                        actionLabel = strings.t("local.rescan"),
                        onAction = rescanAction,
                        secondaryActionLabel = strings.t("local.add_folder"),
                        onSecondaryAction = addFolderAction,
                        icon = Icons.Rounded.AudioFile,
                    )
                }

                else -> {
                    when (activeView) {
                        LocalFilesView.TRACKS -> {
                            if (filteredTracks.isEmpty()) {
                                DesktopEmptyState(
                                    title = "No local tracks match \"$trimmedFilter\"",
                                    detail = "Clear the search filter to show all ${allAudioTracks.size} local tracks.",
                                    actionLabel = strings.t("common.clear_filter"),
                                    onAction = { filterQuery = "" },
                                )
                            } else {
                                DesktopTrackTable(
                                    tracks = filteredTracks,
                                    services = services,
                                    navigator = navigator,
                                    onOpenAlbum = { tr ->
                                        val match = localLibrary.albums.firstOrNull {
                                            it.name.equals(tr.album, ignoreCase = true)
                                        }
                                        if (match != null) {
                                            activeView = LocalFilesView.ALBUMS
                                            selectedAlbumId = match.id
                                        }
                                    },
                                    onOpenArtist = { tr ->
                                        val match = localLibrary.artists.firstOrNull {
                                            it.name.equals(tr.artist, ignoreCase = true)
                                        }
                                        if (match != null) {
                                            activeView = LocalFilesView.ARTISTS
                                            selectedArtistName = match.name
                                        }
                                    },
                                )
                            }
                        }

                        LocalFilesView.ALBUMS -> {
                            if (selectedAlbum != null) {
                                LocalAlbumDetailDrawer(
                                    album = selectedAlbum,
                                    services = services,
                                    navigator = navigator,
                                    onBack = { selectedAlbumId = null },
                                )
                            } else if (filteredAlbums.isEmpty()) {
                                DesktopEmptyState(
                                    title = "No local albums match \"$trimmedFilter\"",
                                    detail = "Clear the filter to view all ${localLibrary.albums.size} albums.",
                                    actionLabel = strings.t("common.clear_filter"),
                                    onAction = { filterQuery = "" },
                                )
                            } else {
                                LocalAlbumsGrid(
                                    albums = filteredAlbums,
                                    services = services,
                                    onOpenAlbum = { selectedAlbumId = it.id },
                                    onPlayAlbum = { album ->
                                        val tracks = album.tracks.map { it.toAudioTrack() }
                                        if (tracks.isNotEmpty()) {
                                            scope.launch { services.playback.play(tracks.first(), tracks) }
                                        }
                                    },
                                )
                            }
                        }

                        LocalFilesView.ARTISTS -> {
                            if (filteredArtists.isEmpty()) {
                                DesktopEmptyState(
                                    title = "No local artists match \"$trimmedFilter\"",
                                    detail = "Clear the filter to view all ${localLibrary.artists.size} artists.",
                                    actionLabel = strings.t("common.clear_filter"),
                                    onAction = { filterQuery = "" },
                                )
                            } else {
                                LocalArtistsView(
                                    artists = filteredArtists,
                                    selectedArtistName = selectedArtistName,
                                    onSelectArtist = { selectedArtistName = it },
                                    services = services,
                                    navigator = navigator,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
