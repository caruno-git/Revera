package com.music.spotui.ui.screens

import com.music.spotui.ui.theme.headerTint
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppAccent

import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.navigationBarsPadding
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalMusicCollection
import com.music.spotui.data.local.LocalMusicCollections
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.theme.AppBackground

/** "Local Files": the device's own audio files, played by [LocalPlayer]. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun LocalFilesScreen(navController: NavController) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(LocalMusic.hasPermission(context)) }
    var askedOnce by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf<List<LocalTrack>?>(null) }
    var find by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var browse by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("albums") }
    var selectedArtistKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok; askedOnce = true
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = LocalMusic.hasPermission(context) }
    LaunchedEffect(granted) { if (granted) tracks = LocalMusic.tracks(context, refresh = true) }

    val np by SongPlayer.nowPlaying
    val playingLocal = LocalPlayer.active.value
    var adding by remember { mutableStateOf<LocalTrack?>(null) }
    adding?.let { t -> AddLocalToPlaylistSheet(t, onDismiss = { adding = null }) }
    var choosingFolders by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    if (choosingFolders) LocalFoldersSheet(
        onChanged = { scope.launch { tracks = LocalMusic.tracks(context) } },
        onDismiss = { choosingFolders = false },
    )
    val albums = remember(tracks) { LocalMusicCollections.albums(tracks.orEmpty(), context.getString(R.string.local_files_unknown_album)) }
    val artists = remember(tracks) { LocalMusicCollections.artists(tracks.orEmpty(), context.getString(R.string.local_files_unknown_artist)) }
    val collections = when (browse) { "albums" -> albums; "artists" -> artists; else -> emptyList() }
    val selectedCollection = selectedArtistKey?.let { key -> artists.firstOrNull { it.key == key } }
    val queueTracks = selectedCollection?.tracks ?: tracks.orEmpty()
    val browseKey = selectedCollection?.key ?: "local-files"
    val playingGroup = playingLocal && LocalPlayer.localBrowseKey == browseKey
    fun playGroup(index: Int, shuffle: Boolean = false) {
        LocalPlayer.play(queueTracks, index, shuffle, context = selectedCollection?.name, browseKey = browseKey)
    }
    fun back() {
        if (selectedCollection != null) { selectedArtistKey = null; find = "" }
        else navController.navigateUp()
    }
    androidx.activity.compose.BackHandler(enabled = selectedCollection != null) { back() }

    Box(Modifier.fillMaxSize().background(com.music.spotui.ui.theme.PageFill)) {
        when {
            !granted -> EmptyState(
                title = stringResource(R.string.local_files_empty_section_title),
                subtitle = stringResource(R.string.local_files_empty_section_subtitle),
                button = stringResource(if (askedOnce) R.string.local_files_empty_section_button_go_to_settings else R.string.local_files_empty_section_dialog_permission_rationale_accept),
            ) {
                if (askedOnce) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                else launcher.launch(LocalMusic.permission)
            }
            tracks?.isEmpty() == true -> EmptyState(
                title = stringResource(R.string.local_files_empty_section_no_files_title),
                subtitle = stringResource(R.string.local_files_none_subtitle),
                button = null,
            ) {}
            else -> {
                val headerBrush = remember(com.music.spotui.ui.theme.PageFade) {
                    Brush.verticalGradient(listOf(headerTint(Color(0xFF2E5C46), 0f), com.music.spotui.ui.theme.PageFade))
                }
                val matching = remember(collections, find) {
                    if (find.isBlank()) collections
                    else collections.filter { collection ->
                        com.music.spotui.ui.components.matchesFind(find, collection.name, collection.searchArtists)
                    }
                }
                val shown = remember(queueTracks, find) {
                    if (find.isBlank()) queueTracks
                    else queueTracks.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.artist, it.album) }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                item(key = "local_header", contentType = "header") {
                    Column(
                        Modifier.fillMaxWidth().background(headerBrush)
                            .statusBarsPadding().padding(horizontal = 16.dp),
                    ) {
                        Spacer(Modifier.height(56.dp))
                        Image(
                            painterResource(R.drawable.local_files_cover), null,
                            modifier = Modifier.align(Alignment.CenterHorizontally).size(200.dp).clip(RoundedCornerShape(6.dp)),
                        )
                        Text(selectedCollection?.name ?: stringResource(R.string.local_files_title), color = AppText, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 20.dp))
                        val n = queueTracks.size
                        Text(pluralStringResource(R.plurals.local_files_count, n, n), color = AppMuted, fontSize = 14.sp,
                            modifier = Modifier.padding(top = 4.dp))
                        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!com.music.spotui.data.local.MediaLibrary.hasAccess(context)) androidx.compose.material3.OutlinedButton(
                                onClick = { choosingFolders = true },
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF7F7F7F)),
                            ) { Text(stringResource(R.string.local_folders_button), color = AppText, fontSize = 13.sp) }
                            Spacer(Modifier.weight(1f))
                            Icon(painterResource(R.drawable.ic_player_shuffle), stringResource(R.string.play_mode_item_shuffle_title), tint = AppText,
                                modifier = Modifier.size(28.dp).pressable { if (queueTracks.isNotEmpty()) playGroup(queueTracks.indices.random(), shuffle = true) })
                            Spacer(Modifier.width(20.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(56.dp)
                                    .pressable(0.92f) {
                                        when {
                                            playingGroup && SongPlayer.isPlaying() -> SongPlayer.pause()
                                            playingGroup -> SongPlayer.play()
                                            else -> if (queueTracks.isNotEmpty()) playGroup(0)
                                        }
                                    }
                                    .clip(CircleShape).background(com.music.spotui.ui.theme.AppAccent),
                            ) {
                                com.music.spotui.ui.components.PlayPauseIcon(playingGroup && SongPlayer.isPlaying(),
                                    stringResource(R.string.content_description_play_button), tint = Color.Black, modifier = Modifier.size(26.dp))
                            }
                        }
                    }
                }
                if (selectedCollection != null) item(key = "collection-back") {
                    Text(stringResource(R.string.local_files_back_to_artists),
                        color = AppAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).pressable { back() })
                }
                item(key = "browse-tabs") { LocalFilesBrowseTabs(browse) { browse = it; selectedArtistKey = null; find = "" } }
                item(key = "find") {
                    com.music.spotui.ui.components.FindInListField(find, { find = it }, stringResource(R.string.local_files_find_hint),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                if (browse != "songs" && selectedCollection == null) {
                    if (matching.isEmpty() && find.isNotBlank()) item(key = "find-empty", contentType = "empty") {
                        com.music.spotui.ui.components.FindInListEmpty(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim()))
                    }
                    itemsIndexed(matching, key = { _, collection -> "collection:${collection.key}" }, contentType = { _, _ -> "collection_row" }) { _, collection ->
                        LocalFilesCollectionRow(collection, browse == "artists") {
                            if (browse == "albums") navController.navigate(localAlbumRoute(collection.key))
                            else { selectedArtistKey = collection.key; find = "" }
                        }
                    }
                } else {
                    if (shown.isEmpty() && find.isNotBlank()) item(key = "find-empty", contentType = "empty") {
                        com.music.spotui.ui.components.FindInListEmpty(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim()))
                    }
                    itemsIndexed(shown, key = { _, t -> t.id }, contentType = { _, _ -> "track_row" }) { _, t ->
                        val current = playingLocal && np.uri == "local:${t.id}"
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().pressable(0.97f) { playGroup(queueTracks.indexOf(t)) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            GlideImage(
                                model = t.artUri, contentDescription = null, contentScale = ContentScale.Crop,
                                loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.local_files_cover),
                                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
                            )
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(
                                    t.title, color = if (current) AppAccent else AppText, fontSize = 15.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (t.artist.isNotBlank()) Text(t.artist, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.context_menu_add_to_playlist), tint = AppText,
                                modifier = Modifier.size(24.dp).pressable(0.92f) { adding = t })
                        }
                    }
                }
                item(key = "bottom_spacer", contentType = "spacer") { Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace())) }
            }
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.statusBarsPadding().padding(12.dp).size(40.dp).clip(CircleShape)
                .background(AppBackground.copy(alpha = 0.4f)).pressable { back() },
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.accessibility_navigate_back), tint = AppText)
        }
    }
}

private val LOCAL_BROWSE_OPTIONS = listOf(
    "songs" to R.string.local_files_view_songs,
    "albums" to R.string.local_files_view_albums,
    "artists" to R.string.local_files_view_artists,
)

@Composable
private fun LocalFilesBrowseTabs(selected: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        LOCAL_BROWSE_OPTIONS.forEach { (id, label) ->
            val active = id == selected
            Text(stringResource(label), color = if (active) Color.Black else AppText, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (active) AppAccent else tone(0xFF2A2A2A))
                    .pressable { onSelect(id) }.padding(horizontal = 16.dp, vertical = 9.dp))
        }
    }
}

@Composable
@OptIn(ExperimentalGlideComposeApi::class)
private fun LocalFilesCollectionRow(collection: LocalMusicCollection, artist: Boolean, onClick: () -> Unit) {
    val subtitle = if (artist) "" else collection.artistLabel.ifBlank { stringResource(R.string.local_files_unknown_artist) }
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().pressable(0.97f, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)) {
        GlideImage(model = collection.tracks.firstOrNull()?.artUri, contentDescription = null, contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.local_files_cover),
            modifier = Modifier.size(52.dp).clip(if (artist) CircleShape else RoundedCornerShape(4.dp)))
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(collection.name, color = AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(pluralStringResource(R.plurals.local_files_count, collection.tracks.size, collection.tracks.size), color = AppMuted, fontSize = 12.sp)
    }
}

@Composable
private fun EmptyState(title: String, subtitle: String, button: String?, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
    ) {
        Image(painterResource(R.drawable.local_files_cover), null, modifier = Modifier.size(120.dp).clip(RoundedCornerShape(6.dp)))
        Text(title, color = AppText, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 24.dp))
        Text(subtitle, color = AppMuted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        if (button != null) Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(top = 24.dp).height(48.dp).pressable(0.96f, onClick = onClick)
                .clip(RoundedCornerShape(50)).background(AppText).padding(horizontal = 28.dp),
        ) {
            Text(button, color = com.music.spotui.ui.theme.AppBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}


/** The phone's music folders, each shown in Local Files or left out (WhatsApp audio…). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun LocalFoldersSheet(onChanged: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var folders by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var version by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { folders = LocalMusic.folders(context) }
    com.music.spotui.ui.components.LookSheet(onDismissRequest = onDismiss, containerColor = tone(0xFF282828)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.local_folders_title), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp))
            Text(stringResource(R.string.local_folders_detail), color = AppMuted, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            LazyColumn {
                items(folders.size, key = { i -> folders[i].first }, contentType = { "folder_row" }) { i ->
                    val (folder, count) = folders[i]
                    @Suppress("UNUSED_EXPRESSION") version
                    val shown = !com.music.spotui.data.local.LocalFolders.isExcluded(context, folder)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            val name = folder.trimEnd('/').substringAfterLast('/').ifBlank { folder.ifBlank { "/" } }
                            Text(name, color = AppText, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("$folder · ${pluralStringResource(R.plurals.local_files_count, count, count)}", color = Color(0xFF9A9A9A),
                                fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        androidx.compose.material3.Switch(
                            checked = shown,
                            onCheckedChange = {
                                com.music.spotui.data.local.LocalFolders.set(context, folder, it)
                                version++
                                onChanged()
                            },
                            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = AppAccent),
                        )
                    }
                }
            }
        }
    }
}
