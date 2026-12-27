package com.music.spotui.ui.screens

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.SettingSection
import com.music.spotui.data.AppLanguage
import com.music.spotui.data.AppStorage
import com.music.spotui.data.NewReleaseNotifier
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.GeniusPref
import com.music.spotui.data.preferences.LocalFilesPref
import com.music.spotui.data.preferences.LyricsBlurPref
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.data.preferences.LyricsOfflinePref
import com.music.spotui.data.preferences.LyricsRomanizationPref
import com.music.spotui.data.preferences.LyricsTranslateButtonPref
import com.music.spotui.data.preferences.getLyricTranslateLang
import com.music.spotui.data.preferences.isAskDownloadSource
import com.music.spotui.data.preferences.isLyricsExtraSources
import com.music.spotui.data.preferences.isLyricsWordSync
import com.music.spotui.data.preferences.isPublicDownloads
import com.music.spotui.data.preferences.rememberPublicDownloadToggle
import com.music.spotui.data.preferences.setAskDownloadSource
import com.music.spotui.data.preferences.setLyricTranslateLang
import com.music.spotui.data.preferences.setLyricsExtraSources
import com.music.spotui.data.preferences.setLyricsWordSync
import com.music.spotui.extensions.Extensions
import com.music.spotui.radio.RadioFeaturePref
import com.music.spotui.ui.components.ClassicDownloadFolderSettings
import com.music.spotui.ui.components.DownloadQualityPicker
import com.music.spotui.ui.components.LyricsAppearanceControls
import com.music.spotui.ui.components.MediaLibraryUsageRow
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch

@Composable
internal fun SettingsLibraryTab(navController: NavController) {
    val ctx = LocalContext.current
    Section(R.string.settings_section_library)
    OptionRow(
        label = stringResource(R.string.settings_release_notify),
        detail = stringResource(R.string.settings_release_notify_detail),
        checked = NewReleaseNotifier.on,
        onChecked = { NewReleaseNotifier.setOn(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_local_files_shown),
        detail = stringResource(R.string.settings_local_files_shown_detail),
        checked = LocalFilesPref.shown,
        onChecked = { LocalFilesPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.live_radio_settings_title),
        detail = stringResource(R.string.live_radio_settings_detail),
        checked = RadioFeaturePref.on,
        onChecked = { RadioFeaturePref.set(ctx, it) },
    )
    Column(
        Modifier.fillMaxWidth().clickable { navController.navigate(Routes.HiddenSongs.route) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.hidden_songs_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.hidden_songs_detail), color = AppMuted, fontSize = 12.sp)
    }
    SponsorBlockSettings()
}

@Composable
internal fun SettingsLyricsTab() {
    val ctx = LocalContext.current
    Section(R.string.settings_section_lyrics)
    var wordSync by remember { mutableStateOf(isLyricsWordSync(ctx)) }
    OptionRow(
        label = stringResource(R.string.lyrics_word_sync_title),
        detail = stringResource(if (wordSync) R.string.lyrics_word_sync_on else R.string.lyrics_word_sync_off),
        checked = wordSync,
        onChecked = {
            wordSync = it
            setLyricsWordSync(ctx, it)
            LyricsApi.wordSync = it
            LyricsApi.forgetAll()
        },
    )
    var lyricsExtra by remember { mutableStateOf(isLyricsExtraSources(ctx)) }
    OptionRow(
        label = stringResource(R.string.lyrics_extra_title),
        detail = stringResource(R.string.lyrics_extra_summary),
        checked = lyricsExtra,
        onChecked = {
            lyricsExtra = it
            setLyricsExtraSources(ctx, it)
            LyricsApi.extraSources = it
            LyricsApi.extraSourcesOff = !it
            LyricsApi.forgetAll()
        },
    )
    OptionRow(
        label = stringResource(R.string.settings_genius_title),
        detail = stringResource(R.string.settings_genius_detail),
        checked = GeniusPref.on,
        onChecked = { GeniusPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_lyrics_keep_awake_title),
        detail = stringResource(R.string.settings_lyrics_keep_awake_detail),
        checked = LyricsKeepAwakePref.on,
        onChecked = { LyricsKeepAwakePref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.lyrics_romanization),
        detail = stringResource(R.string.settings_lyrics_romanization_detail),
        checked = LyricsRomanizationPref.on,
        onChecked = { LyricsRomanizationPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.lyrics_show_translate_button),
        detail = stringResource(R.string.lyrics_button_detail),
        checked = LyricsTranslateButtonPref.on,
        onChecked = { LyricsTranslateButtonPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_lyrics_blur_title),
        detail = stringResource(R.string.settings_lyrics_blur_detail),
        checked = LyricsBlurPref.on,
        onChecked = { LyricsBlurPref.set(ctx, it) },
    )
    LyricsTranslationRow()
    LyricsAppearanceControls()
}

@Composable
internal fun SettingsDownloadsTab(
    navController: NavController,
    onOpenSourcesTab: () -> Unit,
) {
    val ctx = LocalContext.current
    val registry by Extensions.registry.collectAsStateWithLifecycle()

    Section(R.string.settings_section_downloads)
    val ext = remember(registry) { Extensions.sectionPlacement(SettingSection.DOWNLOADS) }
    DownloadQualityPicker()
    ext?.let { ExtensionSectionSettings(it) }
    if (Extensions.sources(Action.DOWNLOAD_SOURCE).isNotEmpty()) Column(
        Modifier.fillMaxWidth().clickable(onClick = onOpenSourcesTab).padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.sources_download_title), color = AppText, fontSize = 16.sp)
        Text(sourceLineSummary(Action.DOWNLOAD_SOURCE).orEmpty(), color = AppMuted, fontSize = 12.sp)
    }
    else Column(
        Modifier.fillMaxWidth().clickable { navController.navigate(Routes.Extensions.route) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.downloads_source_row_title), color = AppText, fontSize = 16.sp)
        Text(
            stringResource(
                if (Extensions.hasDownloadSource()) R.string.downloads_source_row_on
                else R.string.downloads_source_row_off,
            ),
            color = AppMuted,
            fontSize = 12.sp,
        )
    }
    var askSource by remember { mutableStateOf(isAskDownloadSource(ctx)) }
    OptionRow(
        label = stringResource(R.string.settings_download_ask_source_title),
        detail = stringResource(R.string.settings_download_ask_source_detail),
        checked = askSource,
        onChecked = {
            askSource = it
            setAskDownloadSource(ctx, it)
        },
    )
    OptionRow(
        label = stringResource(R.string.settings_download_lyrics_title),
        detail = stringResource(R.string.settings_download_lyrics_detail),
        checked = LyricsOfflinePref.on,
        onChecked = { LyricsOfflinePref.set(ctx, it) },
    )
    ClassicDownloadFolderSettings()
    val publicDownloads = isPublicDownloads(ctx)
    val allFilesGranted = OfflineStore.canWritePublic(ctx)
    OptionRow(
        label = stringResource(R.string.settings_download_public_title),
        detail = stringResource(if (publicDownloads && !allFilesGranted) R.string.settings_download_public_needs_access else R.string.settings_download_public_detail),
        checked = publicDownloads,
        onChecked = rememberPublicDownloadToggle(ctx),
    )
    Section(R.string.settings_section_storage)
    StorageRows()
    if (OfflineStore.tracks.isNotEmpty()) RemoveDownloadsRow()
}

/**
 * "Translation language": the language lyrics are translated into, picked from the app's languages
 * (the same list and names as "App language"); Automatic is the phone's language.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricsTranslationRow() {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getLyricTranslateLang(ctx)) }
    var picking by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.language_auto)
    fun label(tag: String) = if (tag == AppLanguage.SYSTEM) auto else AppLanguage.nativeName(tag)
    Column(
        Modifier.fillMaxWidth().clickable { picking = true }.padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.lyrics_translation_title), color = AppText, fontSize = 16.sp)
        Text(label(current), color = AppMuted, fontSize = 12.sp)
    }
    if (picking) ModalBottomSheet(
        onDismissRequest = { picking = false },
        containerColor = tone(0xFF282828),
    ) {
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            item(key = "trans_header", contentType = "header") {
                Text(
                    stringResource(R.string.lyrics_translation_title),
                    color = AppText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Text(
                    stringResource(R.string.lyrics_translation_detail),
                    color = AppMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                )
            }
            items(
                count = AppLanguage.AVAILABLE.size,
                key = { i -> AppLanguage.AVAILABLE[i] },
                contentType = { "language_row" },
            ) { i ->
                val tag = AppLanguage.AVAILABLE[i]
                val selected = tag == current
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable {
                        picking = false
                        if (!selected) {
                            current = tag
                            setLyricTranslateLang(ctx, tag)
                        }
                    }.padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text(label(tag), color = if (selected) AppAccent else AppText, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    if (selected) Icon(Icons.Default.Check, null, tint = AppAccent)
                }
            }
        }
    }
}

/** A size in MB as the storage rows show it ("256 MB", "1 GB"). */
@Composable
internal fun cacheSizeLabel(mb: Int): String =
    if (mb >= 1024) stringResource(R.string.settings_storage_gb, mb / 1024) else stringResource(R.string.settings_storage_mb, mb)

/** Storage: the media cache's size (applied when the app starts again) and the caches' space, with a button that empties them. */
@Composable
internal fun StorageRows() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = AppStorage
    var refresh by remember { mutableIntStateOf(0) }
    var clearing by remember { mutableStateOf(false) }
    val usage by produceState<AppStorage.Usage?>(null, refresh) { value = storage.usage(ctx) }
    OptionRow(
        label = stringResource(R.string.settings_storage_clear_on_start),
        detail = stringResource(R.string.settings_storage_clear_on_start_detail),
        checked = storage.clearMediaOnNewSession,
        onChecked = storage::chooseClearMediaOnNewSession,
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_storage_media_cache), color = AppText, fontSize = 16.sp)
        val open = storage.mediaCacheMbOpen
        Text(
            stringResource(if (open != null && open != storage.mediaCacheMb) R.string.settings_storage_media_cache_restart else R.string.settings_storage_media_cache_detail),
            color = AppMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            for (mb in storage.MEDIA_CACHE_CHOICES) {
                val selected = storage.mediaCacheMb == mb
                Text(
                    cacheSizeLabel(mb),
                    color = if (selected) Color.Black else AppText,
                    fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (selected) AppAccent else tone(0xFF2A2A2A))
                        .clickable { storage.chooseMediaCacheMb(mb) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().clickable(enabled = !clearing) {
            clearing = true
            scope.launch {
                storage.clearCaches(ctx)
                clearing = false
                refresh++
                Toast.makeText(ctx, ctx.getString(R.string.settings_storage_cleared), Toast.LENGTH_SHORT).show()
            }
        }.padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.settings_storage_clear_cache), color = AppText, fontSize = 16.sp)
        Text(
            usage?.let { stringResource(R.string.settings_storage_clear_cache_detail, Formatter.formatShortFileSize(ctx, it.caches)) }.orEmpty(),
            color = AppMuted,
            fontSize = 12.sp,
        )
    }
    MediaLibraryUsageRow()
}

/** "Remove all downloads", with the space they take; asks first, like the official app. */
@Composable
private fun RemoveDownloadsRow() {
    val ctx = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    val size = Formatter.formatShortFileSize(ctx, OfflineStore.totalBytes())
    Column(
        Modifier.fillMaxWidth().clickable { ask = true }.padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.settings_item_remove_downloads_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.downloads_size, size), color = AppMuted, fontSize = 12.sp)
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.settings_storage_remove_downloads_dialog_title), color = AppText) },
        text = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_description), color = AppMuted) },
        confirmButton = {
            TextButton(onClick = {
                ask = false
                OfflineDownloader.removeAll()
            }) { Text(stringResource(R.string.playlist_entity_remove_download_dialog_positive_button), color = AppAccent) }
        },
        dismissButton = {
            TextButton(onClick = { ask = false }) {
                Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
            }
        },
    )
}
