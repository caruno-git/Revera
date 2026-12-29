/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopLocalArtist
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.launch
import java.io.File

private val LocalPanelShape = RoundedCornerShape(12.dp)
private val LocalChipShape = RoundedCornerShape(8.dp)

@Composable
internal fun ConfiguredFoldersBar(
    directories: List<String>,
    subfolders: List<Pair<String, Int>>,
    excludedFolders: Set<String>,
    showExcludedPanel: Boolean,
    onToggleExcludedPanel: () -> Unit,
    onRevealFolder: (String) -> Unit,
    onRemoveDirectory: (String) -> Unit,
    onToggleExcludedFolder: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val allSubfolders = remember(subfolders, excludedFolders) {
        val counts = subfolders.toMap()
        val combined = (subfolders.map { it.first } + excludedFolders).distinct().sorted()
        combined.map { path -> path to (counts[path] ?: 0) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 12.dp)
            .clip(LocalPanelShape)
            .background(palette.surface)
            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, LocalPanelShape) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            directories.forEach { dirPath ->
                val shortName = File(dirPath).name.ifBlank { dirPath }
                HeroTooltip(text = dirPath) {
                    Row(
                        modifier = Modifier
                            .clip(LocalChipShape)
                            .background(palette.surfaceRaised)
                            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, LocalChipShape) else Modifier)
                            .clickable { onRevealFolder(dirPath) }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = shortName,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        DesktopIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = if (strings.isRussian) "\u0423\u0434\u0430\u043B\u0438\u0442\u044C \u043F\u0430\u043F\u043A\u0443 $shortName" else "Remove folder $shortName",
                            onClick = { onRemoveDirectory(dirPath) },
                            size = 28.dp,
                            iconSize = 14.dp,
                        )
                    }
                }
            }

            if (allSubfolders.isNotEmpty()) {
                val excludedLabel = if (excludedFolders.isEmpty()) {
                    if (strings.isRussian) "\u0418\u0441\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u044F \u043F\u043E\u0434\u043F\u0430\u043F\u043E\u043A" else "Subfolder Exclusions"
                } else if (strings.isRussian) {
                    "\u0418\u0441\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u044F (${excludedFolders.size})"
                } else {
                    "Subfolder Exclusions (${excludedFolders.size})"
                }
                DesktopFilterChip(
                    label = excludedLabel,
                    selected = showExcludedPanel,
                    onClick = onToggleExcludedPanel,
                )
            }
        }

        if (showExcludedPanel && allSubfolders.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                allSubfolders.forEach { (folderPath, count) ->
                    val excluded = folderPath in excludedFolders
                    val label = File(folderPath).name.ifBlank { folderPath }
                    Row(
                        modifier = Modifier
                            .clip(LocalChipShape)
                            .background(if (excluded) palette.destructive.copy(alpha = 0.14f) else palette.surfaceRaised)
                            .then(
                                if (excluded) Modifier.border(1.dp, palette.destructive.copy(alpha = 0.40f), LocalChipShape)
                                else if (palette.isAmoled) Modifier.border(1.dp, palette.border, LocalChipShape)
                                else Modifier,
                            )
                            .clickable { onToggleExcludedFolder(folderPath) }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Visibility,
                            contentDescription = null,
                            tint = if (excluded) palette.destructive else palette.accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = if (excluded) {
                                if (strings.isRussian) "$label (\u0441\u043A\u0440\u044B\u0442\u0430)" else "$label (Excluded)"
                            } else {
                                "$label ($count)"
                            },
                            color = if (excluded) palette.destructive else palette.textPrimary,
                            fontSize = 12.sp,
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalAlbumsGrid(
    albums: List<DesktopLocalAlbum>,
    services: DesktopAppServices,
    onOpenAlbum: (DesktopLocalAlbum) -> Unit,
    onPlayAlbum: (DesktopLocalAlbum) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val gridState = rememberLazyGridState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(172.dp),
            contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items = albums, key = { "loc-alb:${it.id}" }) { album ->
                val subtitle = buildList {
                    if (album.artist.isNotBlank()) add(album.artist)
                    album.year?.let { add(it.toString()) }
                    add("${album.tracks.size} tracks")
                }.joinToString(" · ")
                val item = DesktopMediaItem(
                    uri = "local:album:${album.id}",
                    kind = MediaKind.ALBUM,
                    title = album.name,
                    subtitle = subtitle,
                    source = DesktopTrackSource.LOCAL_FILE,
                )
                DesktopMediaCard(
                    item = item,
                    services = services,
                    localCoverPath = album.coverTrackPath,
                    onClick = { onOpenAlbum(album) },
                    onPlay = { onPlayAlbum(album) },
                )
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(gridState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
internal fun LocalAlbumDetailDrawer(
    album: DesktopLocalAlbum,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onBack: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val albumTracks = remember(album) { album.tracks.map { it.toAudioTrack() } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopArtworkBox(
                coverUrl = null,
                localPath = album.coverTrackPath,
                services = services,
                fallbackLabel = album.name,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(116.dp),
            )
            Spacer(Modifier.width(18.dp))
            Column(modifier = Modifier.weight(1f)) {
                DesktopSecondaryButton(
                    label = if (strings.isRussian) "\u0412\u0441\u0435 \u0430\u043B\u044C\u0431\u043E\u043C\u044B" else "All Local Albums",
                    icon = Icons.AutoMirrored.Rounded.ArrowBackIos,
                    onClick = onBack,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = album.name,
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    if (album.artist.isNotBlank()) add(album.artist)
                    album.year?.let { add(it.toString()) }
                    add(if (albumTracks.size == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", albumTracks.size))
                }.joinToString(" · ")
                Text(
                    text = meta,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopPrimaryButton(
                        label = strings.t("hero.play", "Play"),
                        icon = Icons.Rounded.PlayArrow,
                        enabled = albumTracks.isNotEmpty(),
                        onClick = {
                            if (albumTracks.isNotEmpty()) {
                                scope.launch {
                                    services.playback.setShuffle(false)
                                    services.playback.play(albumTracks.first(), albumTracks)
                                }
                            }
                        },
                    )
                    DesktopSecondaryButton(
                        label = strings.t("hero.shuffle", "Shuffle"),
                        icon = Icons.Rounded.Shuffle,
                        enabled = albumTracks.isNotEmpty(),
                        onClick = {
                            if (albumTracks.isNotEmpty()) {
                                scope.launch {
                                    val shuffled = albumTracks.shuffled()
                                    services.playback.setShuffle(true)
                                    services.playback.play(shuffled.first(), shuffled)
                                }
                            }
                        },
                    )
                }
            }
        }
        DesktopTrackTable(
            tracks = albumTracks,
            services = services,
            navigator = navigator,
            showAlbum = false,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun LocalArtistsView(
    artists: List<DesktopLocalArtist>,
    selectedArtistName: String?,
    onSelectArtist: (String) -> Unit,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val activeArtist = remember(artists, selectedArtistName) {
        artists.firstOrNull { it.name == selectedArtistName } ?: artists.firstOrNull()
    }
    val artistTracks = remember(activeArtist) {
        activeArtist?.albums?.flatMap { it.tracks }?.map { it.toAudioTrack() }.orEmpty()
    }
    val listState = rememberLazyListState()

    Row(
        modifier = Modifier.fillMaxSize().padding(end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .width(260.dp)
                .fillMaxHeight()
                .clip(LocalPanelShape)
                .background(palette.surface)
                .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, LocalPanelShape) else Modifier),
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize().padding(end = 8.dp),
            ) {
                items(items = artists, key = { "loc-art:${it.name}" }) { artist ->
                    val selected = artist.name == activeArtist?.name
                    val interaction = remember { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                when {
                                    selected -> palette.accent.copy(alpha = 0.16f)
                                    hovered -> palette.surfaceHover
                                    else -> Color.Transparent
                                },
                            )
                            .hoverable(interaction)
                            .clickable { onSelectArtist(artist.name) }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = artist.name.ifBlank { if (strings.isRussian) "\u041D\u0435\u0438\u0437\u0432\u0435\u0441\u0442\u043D\u044B\u0439 \u0438\u0441\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C" else "Unknown Artist" },
                            color = if (selected) palette.accent else palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (strings.isRussian) {
                                "${artist.albums.size} \u0430\u043B\u044C\u0431. · ${artist.trackCount} \u0442\u0440."
                            } else {
                                "${artist.albums.size} albums · ${artist.trackCount} tracks"
                            },
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                            maxLines = 1,
                        )
                    }
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(listState),
                style = desktopScrollbarStyle(palette),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp),
            )
        }

        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            if (activeArtist != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeArtist.name.ifBlank { if (strings.isRussian) "\u041D\u0435\u0438\u0437\u0432\u0435\u0441\u0442\u043D\u044B\u0439 \u0438\u0441\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C" else "Unknown Artist" },
                            color = palette.textPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (strings.isRussian) {
                                "${activeArtist.albums.size} \u0430\u043B\u044C\u0431. · ${artistTracks.size} \u0442\u0440."
                            } else {
                                "${activeArtist.albums.size} albums · ${artistTracks.size} tracks"
                            },
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DesktopPrimaryButton(
                            label = strings.t("library.play_all", "Play All"),
                            icon = Icons.Rounded.PlayArrow,
                            enabled = artistTracks.isNotEmpty(),
                            onClick = {
                                if (artistTracks.isNotEmpty()) {
                                    scope.launch {
                                        services.playback.setShuffle(false)
                                        services.playback.play(artistTracks.first(), artistTracks)
                                    }
                                }
                            },
                        )
                        DesktopSecondaryButton(
                            label = strings.t("hero.shuffle", "Shuffle"),
                            icon = Icons.Rounded.Shuffle,
                            enabled = artistTracks.isNotEmpty(),
                            onClick = {
                                if (artistTracks.isNotEmpty()) {
                                    scope.launch {
                                        val shuffled = artistTracks.shuffled()
                                        services.playback.setShuffle(true)
                                        services.playback.play(shuffled.first(), shuffled)
                                    }
                                }
                            },
                        )
                    }
                }
                DesktopTrackTable(
                    tracks = artistTracks,
                    services = services,
                    navigator = navigator,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
