package com.music.spotui.ui.immersive.pages

import android.text.format.Formatter
import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.SettingSection
import com.music.spotui.data.AppStorage
import com.music.spotui.data.NewReleaseNotifier
import com.music.spotui.data.local.MediaLibrary
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.DownloadQualityMode
import com.music.spotui.data.preferences.LocalFilesPref
import com.music.spotui.data.preferences.LyricsOfflinePref
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.getDownloadQualityMode
import com.music.spotui.data.preferences.isAskDownloadSource
import com.music.spotui.data.preferences.isPublicDownloads
import com.music.spotui.data.preferences.rememberPublicDownloadToggle
import com.music.spotui.data.preferences.setAskDownloadSource
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.extensions.Extensions
import com.music.spotui.radio.RadioFeaturePref
import com.music.spotui.ui.components.DownloadQualityModePicker
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.screens.cacheSizeLabel
import com.music.spotui.ui.screens.sourceLineSummary
import kotlinx.coroutines.launch

internal val DownloadChoices = listOf(
    Triple(DownloadQuality.OFF, R.string.quality_download_off, R.string.quality_download_off_detail),
    Triple(DownloadQuality.SMALL, R.string.quality_download_small, R.string.quality_download_small_detail),
    Triple(DownloadQuality.CD, R.string.quality_download_cd, R.string.quality_download_cd_detail),
    Triple(DownloadQuality.HI_RES, R.string.quality_download_hires, R.string.quality_download_hires_detail),
    Triple(DownloadQuality.ASK, R.string.quality_download_ask, R.string.quality_download_ask_detail),
)

/** The library: what it shows (local files, Live Radio, hidden songs), new releases, and podcasts' SponsorBlock. */
@Composable
internal fun LibraryPage(navController: NavController, back: () -> Unit) {
    val ctx = LocalContext.current
    ImmersivePage(title = stringResource(R.string.settings_section_library), onBack = back) {
        immersiveGroup("library", headerRes = R.string.settings_section_library) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_release_notify),
                    checked = NewReleaseNotifier.on,
                    onChecked = { NewReleaseNotifier.setOn(ctx, it) },
                    detail = stringResource(R.string.settings_release_notify_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_local_files_shown),
                    checked = LocalFilesPref.shown,
                    onChecked = { LocalFilesPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_local_files_shown_detail),
                )
            }
            // Live Radio: adds the pinned Library row under Local Files (see com.music.spotui.radio).
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.live_radio_settings_title),
                    checked = RadioFeaturePref.on,
                    onChecked = { RadioFeaturePref.set(ctx, it) },
                    detail = stringResource(R.string.live_radio_settings_detail),
                )
            }
            // Songs marked "Not interested": skipped by lists, listed here to be shown again.
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.hidden_songs_title),
                    detail = stringResource(R.string.hidden_songs_detail),
                    chevron = true,
                    onClick = { navController.navigate(Routes.HiddenSongs.route) },
                )
            }
        }
        // Podcasts: SponsorBlock (SponsorBlockGroup.kt).
        sponsorBlockGroup()
    }
}

@Composable
internal fun DownloadsPage(navController: NavController, open: (SettingsPage) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    val quality = getDownloadQuality(ctx)
    val size = Formatter.formatShortFileSize(
        ctx,
        if (MediaLibrary.hasIndexedTracks) OfflineStore.libraryBytes() else OfflineStore.totalBytes(),
    )
    // The first extension of the download order, when it announces settings here; its role quality
    // takes the place of the app's (kept, and still passed to every extension as `quality`).
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val ext = remember(registry) { Extensions.sectionPlacement(SettingSection.DOWNLOADS) }
    val extHeader = ext?.let { stringResource(R.string.ext_section_settings, it.name) }
    ImmersivePage(title = stringResource(R.string.settings_section_downloads), onBack = back) {
        immersiveGroup(
            "download-quality",
            headerRes = R.string.settings_group_download_quality,
            footerRes = if (ext?.hidesAppQuality != true) R.string.quality_download_detail else null,
        ) {
            if (ext?.hidesAppQuality != true) row {
                ImmersiveGroupRow(
                    stringResource(R.string.quality_download_title),
                    value = stringResource(DownloadChoices.first { it.first == quality }.second) + " · " +
                        stringResource(
                            if (getDownloadQualityMode(ctx) == DownloadQualityMode.REQUIRE) R.string.download_quality_require
                            else R.string.download_quality_prefer,
                        ),
                    chevron = true,
                    onClick = { open(SettingsPage.DownloadQuality) },
                )
            }
            if (Extensions.sources(Action.DOWNLOAD_SOURCE).isNotEmpty()) row {
                ImmersiveGroupRow(
                    stringResource(R.string.sources_download_title),
                    detail = sourceLineSummary(Action.DOWNLOAD_SOURCE),
                    chevron = true,
                    onClick = { open(SettingsPage.Sources) },
                )
            }
            row {
                var askSource by remember { mutableStateOf(isAskDownloadSource(ctx)) }
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_download_ask_source_title),
                    checked = askSource,
                    onChecked = {
                        askSource = it
                        setAskDownloadSource(ctx, it)
                    },
                    detail = stringResource(R.string.settings_download_ask_source_detail),
                )
            }
            if (Extensions.sources(Action.DOWNLOAD_SOURCE).isEmpty()) row {
                ImmersiveGroupRow(
                    stringResource(R.string.downloads_source_row_title),
                    detail = stringResource(
                        if (Extensions.hasDownloadSource()) R.string.downloads_source_row_on
                        else R.string.downloads_source_row_off,
                    ),
                    chevron = true,
                    onClick = { navController.navigate(Routes.Extensions.route) },
                )
            }
        }
        if (ext != null && extHeader != null) extensionSectionGroup(ext, extHeader)
        immersiveGroup(
            "download-files",
            headerRes = R.string.settings_group_download_files,
            footerRes = R.string.settings_download_folder_footer,
        ) {
            // A downloaded song's lyrics kept with it, shown without a connection.
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_download_lyrics_title),
                    checked = LyricsOfflinePref.on,
                    onChecked = { LyricsOfflinePref.set(ctx, it) },
                    detail = stringResource(R.string.settings_download_lyrics_detail),
                )
            }
            immersiveDownloadFolderRows(ctx)
            // Songs as plain files in the phone's Download folder, visible in the file manager.
            row {
                val public = isPublicDownloads(ctx)
                val granted = OfflineStore.canWritePublic(ctx)
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_download_public_title),
                    checked = public,
                    onChecked = rememberPublicDownloadToggle(ctx),
                    detail = stringResource(
                        if (public && !granted) R.string.settings_download_public_needs_access
                        else R.string.settings_download_public_detail,
                    ),
                )
            }
        }
        // Their space and their removal: in Storage.
        if (OfflineStore.tracks.isNotEmpty()) immersiveGroup("storage", headerRes = R.string.settings_section_storage) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_storage),
                    detail = stringResource(R.string.downloads_size, size),
                    chevron = true,
                    onClick = { open(SettingsPage.Storage) },
                )
            }
        }
    }
}

@Composable
internal fun DownloadQualityPage(back: () -> Unit) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getDownloadQuality(ctx)) }
    ImmersivePage(title = stringResource(R.string.quality_download_title), onBack = back) {
        immersiveGroup("choices", footerRes = R.string.quality_download_detail) {
            DownloadChoices.forEach { (value, label, detail) ->
                row {
                    ImmersiveChoiceRow(
                        stringResource(label),
                        selected = current == value,
                        detail = stringResource(detail),
                        onClick = { current = value; setDownloadQuality(ctx, value) },
                    )
                }
            }
        }
        item(key = "quality-mode") { DownloadQualityModePicker() }
    }
}

/** What the app keeps on the phone: the media cache's size, the caches (emptied here) and the downloads. */
@Composable
internal fun StoragePage(back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var clearing by remember { mutableStateOf(false) }
    val usage by produceState<AppStorage.Usage?>(null, refresh) { value = AppStorage.usage(ctx) }
    val size = Formatter.formatShortFileSize(ctx, OfflineStore.totalBytes())
    val librarySize = Formatter.formatShortFileSize(ctx, OfflineStore.libraryBytes())
    val hasLibrary = MediaLibrary.hasIndexedTracks
    val opened = AppStorage.mediaCacheMbOpen
    val labels = AppStorage.MEDIA_CACHE_CHOICES.associateWith { cacheSizeLabel(it) }
    ImmersivePage(title = stringResource(R.string.settings_section_storage), onBack = back) {
        if (hasLibrary) immersiveGroup("library-storage", headerRes = R.string.settings_section_library) {
            row {
                ImmersiveGroupRow(
                    title = stringResource(R.string.settings_section_media_library),
                    detail = stringResource(R.string.downloads_size, librarySize),
                )
            }
        }
        immersiveGroup(
            "media",
            headerRes = R.string.settings_storage_media_cache,
            footerRes = if (opened != null && opened != AppStorage.mediaCacheMb) R.string.settings_storage_media_cache_restart
            else R.string.settings_storage_media_cache_detail,
        ) {
            AppStorage.MEDIA_CACHE_CHOICES.forEach { mb ->
                row {
                    ImmersiveChoiceRow(
                        labels.getValue(mb),
                        selected = AppStorage.mediaCacheMb == mb,
                        onClick = { AppStorage.chooseMediaCacheMb(mb) },
                    )
                }
            }
        }
        immersiveGroup("caches", headerRes = R.string.settings_group_cache_cleanup) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_storage_clear_on_start),
                    checked = AppStorage.clearMediaOnNewSession,
                    onChecked = AppStorage::chooseClearMediaOnNewSession,
                    detail = stringResource(R.string.settings_storage_clear_on_start_detail),
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_storage_clear_cache),
                    detail = usage?.let { stringResource(R.string.settings_storage_clear_cache_detail, Formatter.formatShortFileSize(ctx, it.caches)) },
                    enabled = !clearing,
                    onClick = {
                        clearing = true
                        scope.launch {
                            AppStorage.clearCaches(ctx)
                            clearing = false
                            refresh++
                            Toast.makeText(ctx, ctx.getString(R.string.settings_storage_cleared), Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
        if (OfflineStore.tracks.isNotEmpty()) immersiveGroup("remove", headerRes = R.string.settings_section_downloads) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_item_remove_downloads_title),
                    detail = stringResource(R.string.downloads_size, size),
                    destructive = true,
                    onClick = { ask = true },
                )
            }
        }
    }
    if (ask) ImmersiveAlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(stringResource(R.string.settings_storage_remove_downloads_dialog_title), style = Immersive.Headline) },
        text = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_description), style = Immersive.Subhead) },
        confirmButton = {
            TextButton(onClick = { ask = false; OfflineDownloader.removeAll() }) {
                Text(stringResource(R.string.playlist_entity_remove_download_dialog_positive_button), color = Immersive.Destructive)
            }
        },
        dismissButton = {
            TextButton(onClick = { ask = false }) { Text(stringResource(R.string.add_to_playlist_button_cancel), color = Immersive.Accent) }
        },
    )
}
