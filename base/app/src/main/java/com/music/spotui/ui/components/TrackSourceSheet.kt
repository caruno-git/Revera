package com.music.spotui.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowCircleDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.BuiltinAudioSources
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.TrackSourceOverrides
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.pages.ImmersiveChoiceRow
import com.music.spotui.ui.immersive.pages.ImmersiveGroupRow
import com.music.spotui.ui.immersive.sheets.ImmersiveSheet
import com.music.spotui.ui.immersive.sheets.ImmersiveSheetDivider
import com.music.spotui.ui.immersive.sheets.ImmersiveSheetHeader
import com.music.spotui.ui.navigation.isImmersive
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackSourceSheet(
    song: SongsModel,
    nowPlaying: Boolean = false,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val registry by Extensions.registry.collectAsState()
    val trackKey = OfflineSongKey.of(song)
    val overrides = TrackSourceOverrides.entries
    val override = overrides[trackKey]
    val audioPin = override?.audioSourceId?.takeIf { it.isNotBlank() }
    val downloadPin = override?.downloadSourceId?.takeIf { it.isNotBlank() }
    val accountName = stringResource(R.string.sources_account)
    val primaryAccount = com.music.spotui.data.preferences.AccountProviderPref.id
    val audioIds = remember(registry, primaryAccount) {
        BuiltinAudioSources.pickerOrder(BuiltinAudioSources.pickerIds(Extensions.audioChoices()), primaryAccount)
    }
    val audioNames = remember(audioIds, registry, accountName) {
        resolveAudioSourceNames(audioIds, registry, accountName)
    }
    val downloadSources = remember(registry) { Extensions.downloadChoices() }
    val downloadSourceIds = remember(downloadSources) { downloadSources.map { it.id }.toSet() }
    val downloadNames = remember(downloadSources) { downloadSources.associate { it.id to it.name } }
    val hasDownload = Extensions.hasDownloadSource()
    val offlineTrack = OfflineStore.tracks[trackKey]?.takeIf { OfflineStore.isDownloaded(trackKey) }
    val downloaded = offlineTrack != null
    val headerSubtitle = remember(song.title, song.singer, offlineTrack?.source) {
        val base = "${song.title} · ${song.singer}"
        val src = offlineTrack?.source?.takeIf { it.isNotBlank() }
        if (src != null) "$base · $src" else base
    }
    val selectedDownloadName = downloadPin?.let { downloadNames[it] ?: registry.find(it)?.name ?: it }
    val downloadActionLabel = when {
        downloaded && selectedDownloadName != null -> stringResource(R.string.track_sources_redownload_from, selectedDownloadName)
        downloaded -> stringResource(R.string.track_sources_redownload)
        selectedDownloadName != null -> stringResource(R.string.track_sources_download_from, selectedDownloadName)
        else -> stringResource(R.string.track_sources_download_now)
    }
    val immersive = isImmersive()

    fun selectAudio(id: String?) {
        if (id == null) {
            TrackSourceOverrides.setAudioSource(ctx, trackKey, null, song.title, song.singer)
            Haptics.confirm()
            if (nowPlaying) {
                val target = Extensions.audioOrderFor(trackKey).firstOrNull()
                if (target != null) SongPlayer.switchSource(target, trackOnly = false) { }
            }
        } else {
            if (nowPlaying) {
                SongPlayer.switchSource(id, trackOnly = true) { r ->
                    val name = audioNames[id] ?: id
                    val msg = when (r) {
                        SongPlayer.SourceSwitch.MISSING -> ctx.getString(R.string.source_pick_missing, name)
                        SongPlayer.SourceSwitch.NEXT_SONG -> {
                            TrackSourceOverrides.setAudioSource(ctx, trackKey, id, song.title, song.singer)
                            if (id in downloadSourceIds) {
                                TrackSourceOverrides.setDownloadSource(ctx, trackKey, id, song.title, song.singer)
                            }
                            Haptics.confirm()
                            ctx.getString(R.string.source_pick_next, name)
                        }
                        SongPlayer.SourceSwitch.PLAYING -> {
                            Haptics.confirm()
                            ctx.getString(R.string.source_pick_track_saved, name)
                        }
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
            } else {
                TrackSourceOverrides.setAudioSource(ctx, trackKey, id, song.title, song.singer)
                if (id in downloadSourceIds) {
                    TrackSourceOverrides.setDownloadSource(ctx, trackKey, id, song.title, song.singer)
                }
                Haptics.confirm()
                Toast.makeText(ctx, ctx.getString(R.string.source_pick_track_saved, audioNames[id] ?: id), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun selectDownload(id: String?) {
        TrackSourceOverrides.setDownloadSource(ctx, trackKey, id, song.title, song.singer)
        Haptics.confirm()
    }

    fun triggerDownload() {
        val chosen = downloadPin
        DownloadAsk.start(ctx) { q ->
            if (downloaded) OfflineCollections.redownloadSong(song, q, sourceId = chosen)
            else OfflineCollections.downloadSong(song, q, sourceId = chosen)
            Haptics.confirm()
            Toast.makeText(ctx, ctx.getString(R.string.download_notification_downloading), Toast.LENGTH_SHORT).show()
        }
        onDismiss()
    }

    if (immersive) {
        ImmersiveSheet(onDismiss = onDismiss, imageUrl = song.coverUri) {
            ImmersiveSheetHeader(title = stringResource(R.string.track_sources_title), subtitle = headerSubtitle, coverUrl = song.coverUri)
            ImmersiveSheetDivider()
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
                if (audioIds.size > 1) {
                    Text(stringResource(R.string.track_sources_streaming), style = Immersive.Headline, modifier = Modifier.padding(bottom = 8.dp))
                    Column(Modifier.fillMaxWidth().clip(Immersive.Card).background(Immersive.Raised.copy(alpha = 0.92f))) {
                        ImmersiveChoiceRow(stringResource(R.string.track_sources_default), selected = audioPin == null, onClick = { selectAudio(null) })
                        audioIds.forEach { id ->
                            ImmersiveCardDivider()
                            ImmersiveChoiceRow(audioNames[id] ?: id, selected = audioPin == id, detail = audioSourceRoleLabel(id, primaryAccount), onClick = { selectAudio(id) })
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
                Text(stringResource(R.string.track_sources_download), style = Immersive.Headline, modifier = Modifier.padding(bottom = 8.dp))
                if (downloadSources.isEmpty()) {
                    Text(stringResource(R.string.track_sources_no_download), style = Immersive.Caption.copy(color = Color.White.copy(alpha = 0.72f)))
                } else {
                    Column(Modifier.fillMaxWidth().clip(Immersive.Card).background(Immersive.Raised.copy(alpha = 0.92f))) {
                        ImmersiveChoiceRow(stringResource(R.string.track_sources_default), selected = downloadPin == null, onClick = { selectDownload(null) })
                        downloadSources.forEach { ext ->
                            ImmersiveCardDivider()
                            ImmersiveChoiceRow(ext.name, selected = downloadPin == ext.id, onClick = { selectDownload(ext.id) })
                        }
                    }
                }
                if (hasDownload) {
                    Spacer(Modifier.height(14.dp))
                    Column(Modifier.fillMaxWidth().clip(Immersive.Card).background(Immersive.Raised.copy(alpha = 0.92f))) {
                        ImmersiveGroupRow(
                            title = downloadActionLabel,
                            icon = if (downloaded) Icons.Rounded.Refresh else Icons.Rounded.ArrowCircleDown,
                            onClick = ::triggerDownload,
                        )
                    }
                }
                if (override != null && !override.isEmpty) {
                    Spacer(Modifier.height(10.dp))
                    Column(Modifier.fillMaxWidth().clip(Immersive.Card).background(Immersive.Raised.copy(alpha = 0.92f))) {
                        ImmersiveGroupRow(
                            title = stringResource(R.string.track_sources_reset),
                            icon = Icons.Rounded.Restore,
                            onClick = { TrackSourceOverrides.clearTrack(ctx, trackKey); Haptics.confirm() },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    } else {
        LookSheet(onDismissRequest = onDismiss, containerColor = ClassicSheetBackground) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                Text(stringResource(R.string.track_sources_title), color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Text(headerSubtitle, color = AppMuted, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp))
                HorizontalDivider(color = ClassicSheetDividerColor, thickness = 0.5.dp)
                if (audioIds.size > 1) {
                    Text(stringResource(R.string.track_sources_streaming), color = AppText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp))
                    ClassicRadioOptionRow(stringResource(R.string.track_sources_default), audioPin == null, minHeight = 50.dp, verticalPadding = 2.dp, labelFontSize = 15.sp) { selectAudio(null) }
                    audioIds.forEach { id ->
                        ClassicRadioOptionRow(audioNames[id] ?: id, audioPin == id, detail = audioSourceRoleLabel(id, primaryAccount), minHeight = 50.dp, verticalPadding = 2.dp, labelFontSize = 15.sp) { selectAudio(id) }
                    }
                }
                Text(stringResource(R.string.track_sources_download), color = AppText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp))
                if (downloadSources.isEmpty()) {
                    Text(stringResource(R.string.track_sources_no_download), color = AppMuted, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                } else {
                    ClassicRadioOptionRow(stringResource(R.string.track_sources_default), downloadPin == null, minHeight = 50.dp, verticalPadding = 2.dp, labelFontSize = 15.sp) { selectDownload(null) }
                    downloadSources.forEach { ext ->
                        ClassicRadioOptionRow(ext.name, downloadPin == ext.id, minHeight = 50.dp, verticalPadding = 2.dp, labelFontSize = 15.sp) { selectDownload(ext.id) }
                    }
                }
                if (hasDownload) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp))
                            .background(tone(0xFF333333)).clickable(onClick = ::triggerDownload).padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Text(downloadActionLabel,
                            color = AppAccent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (override != null && !override.isEmpty) {
                    TextButton(
                        onClick = { TrackSourceOverrides.clearTrack(ctx, trackKey); Haptics.confirm() },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text(stringResource(R.string.track_sources_reset), color = AppMuted)
                    }
                }
            }
        }
    }
}
