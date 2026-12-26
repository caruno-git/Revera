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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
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
                services.os.pickDirectory("Select Local Music Folder")
            }
            if (chosen != null) {
                try {
                    services.library.addLocalFolder(chosen.absolutePath)
                    navigator.showStatus("Added local folder: ${chosen.name}")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    navigator.showStatus(e.message ?: "Failed to add folder")
                }
            }
        }
    }

    val rescanAction: () -> Unit = {
        scope.launch {
            try {
                services.library.scanLocalFolders()
                navigator.showStatus("Local music scan complete")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus(e.message ?: "Scan failed")
            }
        }
    }

    val summaryText = remember(localLibrary.tracks.size, localLibrary.albums.size, settings.localMusicDirectories.size) {
        when {
            settings.localMusicDirectories.isEmpty() -> "No music folders configured"
            localLibrary.tracks.isEmpty() -> "${settings.localMusicDirectories.size} folder(s) configured"
            else -> "${localLibrary.tracks.size} tracks · ${localLibrary.albums.size} albums · ${localLibrary.artists.size} artists"
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page)
            .padding(start = 24.dp, end = 18.dp, top = 20.dp),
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
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = summaryText,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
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
                            navigator.showStatus("Removed folder: ${File(path).name.ifBlank { path }}")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            navigator.showStatus(e.message ?: "Could not remove folder")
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
                        detail = "Choose a folder on disk containing FLAC, MP3, OGG, Opus, WAV, M4A, or AAC audio files. Revera scans tags and embedded artwork locally.",
                        actionLabel = strings.t("local.add_folder"),
                        onAction = addFolderAction,
                        icon = Icons.Rounded.CreateNewFolder,
                    )
                }

                localLibrary.scanning && localLibrary.tracks.isEmpty() -> {
                    DesktopLoadingState(
                        label = "Scanning local music folders...",
                        detail = "Reading audio tags and indexing tracks",
                    )
                }

                localLibrary.tracks.isEmpty() -> {
                    DesktopEmptyState(
                        title = "No supported audio files found",
                        detail = "No FLAC, MP3, OGG, Opus, WAV, M4A, or AAC files were found in your active folders. Check excluded subfolders or add another directory.",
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
