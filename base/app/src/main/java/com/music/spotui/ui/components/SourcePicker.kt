package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import app.myspoti.engine.R
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.ACCOUNT_SOURCE
import com.music.spotui.extensions.BuiltinAudioSources
import com.music.spotui.extensions.TrackSourceOverrides
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.di.YtmRuntime
import com.music.spotui.di.YtmWebPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.pages.ImmersiveChoiceRow
import com.music.spotui.ui.immersive.pages.ImmersiveGroupRow
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText

/**
 * What the quality sheet's Source section shows, the same in both looks: the audio sources the
 * user can pick (Spotify and the extensions on, in the order they are asked now), their names, the
 * one the song plays from (null: being asked, a download), the one first for this session (null:
 * the order of Settings) and the one being asked for the song after a tap.
 */
private class SourceChoices(
    val ids: List<String>,
    val names: Map<String, String>,
    val playing: String?,
    val lead: String?,
    val trackOverride: String?,
    val trackOnly: Boolean,
    val canScopeTrack: Boolean,
    val downloadedBy: String?,
    val redownloadLabel: String?,
    val asking: String?,
    val ytmEnabled: Boolean,
    val ytmSignedIn: Boolean,
    val primaryAccount: String,
)

/**
 * The quality sheet's Source section: another audio source for this song and the next ones, until
 * the app restarts (SongPlayer.switchSource, Extensions.setSessionSource); "Back to my order" while
 * one is. Bundled YTM stays visible when disabled; episodes keep their service's own player.
 * Drawn in each look's own way ([ImmersiveSourcePicker], [ClassicSourcePicker]).
 */
@Composable
fun SourcePicker(modifier: Modifier = Modifier) {
    val registry by Extensions.registry.collectAsState()
    val lead by Extensions.sessionSource.collectAsState()
    val answers = ExtensionAudio.answers.intValue
    val uri = SongPlayer.nowPlaying.value.uri
    val local = LocalPlayer.active.value
    val localTrack = if (local) LocalPlayer.current() else null
    val trackKey = remember(uri, localTrack?.id) {
        OfflineSongKey.ytmKey(uri)
            .ifBlank { uri.removePrefix("spotify:track:").takeIf { uri.startsWith("spotify:track:") }.orEmpty() }
            .ifBlank { localTrack?.let { OfflineStore.byLocalId(it.id)?.trackId }.orEmpty() }
    }
    val overrideEntry = TrackSourceOverrides.entries[trackKey]
    val trackOverride = overrideEntry?.audioSourceId?.takeIf { it.isNotBlank() }
    val downloadPin = overrideEntry?.downloadSourceId?.takeIf { it.isNotBlank() }
    val downloadSources = remember(registry) { Extensions.downloadChoices() }
    val downloadSourceIds = remember(downloadSources) { downloadSources.map { it.id }.toSet() }
    val downloadNames = remember(downloadSources) { downloadSources.associate { it.id to it.name } }
    val downloaded = remember(trackKey, OfflineStore.tracks[trackKey]) {
        trackKey.takeIf { it.isNotBlank() }?.let { k -> OfflineStore.tracks[k]?.takeIf { OfflineStore.isDownloaded(k) } }
    }
    var trackOnly by remember(trackKey) { mutableStateOf(trackOverride != null || downloaded != null) }
    // The primary account's built-in player first, then secondary built-in, then extensions in order.
    val primaryAccount = com.music.spotui.data.preferences.AccountProviderPref.id
    val ids = remember(registry, lead, YtmRuntime.signedIn, YtmAudioSourcePref.on, com.music.spotui.data.preferences.SpotifyAudioSourcePref.on, primaryAccount) {
        BuiltinAudioSources.pickerOrder(BuiltinAudioSources.pickerIds(Extensions.audioChoices()), primaryAccount)
    }
    if (ids.none { it != ACCOUNT_SOURCE } || uri.startsWith("spotify:episode:")) return
    val account = stringResource(R.string.sources_account)
    val names = remember(ids, registry, account) { resolveAudioSourceNames(ids, registry, account) }
    val playing = remember(uri, local, answers, SongPlayer.routing, YtmWebPlayback.active) {
        when {
            SongPlayer.routing -> null
            YtmWebPlayback.active -> BuiltinAudioSources.YTM
            !local -> ACCOUNT_SOURCE
            // A song played from its download plays from no source.
            else -> LocalPlayer.current()?.uri?.takeIf { it.scheme == ExtensionAudio.SCHEME }?.lastPathSegment?.let(ExtensionAudio::providerOf)
        }
    }
    var asking by remember { mutableStateOf<String?>(null) }
    var signingIn by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val pick = { id: String ->
        // One ask at a time: a second tap waits for the first source's answer.
        if (asking == null) {
            asking = id
            val pinForTrack = trackOnly && trackKey.isNotBlank()
            SongPlayer.switchSource(id, trackOnly = pinForTrack) { r ->
                asking = null
                val name = names[id] ?: id
                when (r) {
                    SongPlayer.SourceSwitch.MISSING -> ctx.getString(R.string.source_pick_missing, name)
                    SongPlayer.SourceSwitch.NEXT_SONG -> ctx.getString(R.string.source_pick_next, name)
                    SongPlayer.SourceSwitch.PLAYING -> if (pinForTrack) ctx.getString(R.string.source_pick_track_saved, name) else null
                }?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show() }
            }
        }
    }
    val reset = { Extensions.setSessionSource(null) }
    val resetTrack = { if (trackKey.isNotBlank()) TrackSourceOverrides.setAudioSource(ctx, trackKey, null) }
    val targetDownloadId = downloadPin ?: trackOverride?.takeIf { it in downloadSourceIds }
    val redownload: (() -> Unit)? = downloaded?.takeIf { Extensions.hasDownloadSource() }?.let { offline ->
        {
            val srcName = targetDownloadId?.let { downloadNames[it] ?: registry.find(it)?.name ?: it }
            DownloadAsk.start(ctx) { q ->
                OfflineCollections.redownloadSong(OfflineStore.toSong(offline), q, sourceId = targetDownloadId)
                android.widget.Toast.makeText(
                    ctx,
                    if (srcName != null) ctx.getString(R.string.track_sources_redownload_from, srcName)
                    else ctx.getString(R.string.download_notification_downloading),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val downloadedBy = downloaded?.source?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.track_sources_downloaded_by, it) }
    val redownloadLabel = if (downloaded != null && Extensions.hasDownloadSource()) {
        val srcName = targetDownloadId?.let { downloadNames[it] ?: registry.find(it)?.name ?: it }
        if (srcName != null) stringResource(R.string.track_sources_redownload_from, srcName)
        else stringResource(R.string.track_sources_redownload)
    } else null
    val select: (String) -> Unit = { id ->
        if (asking == null) {
            if (id == BuiltinAudioSources.YTM) {
                val previous = Extensions.sessionSource.value
                YtmAudioSourcePref.set(ctx, true)
                if (previous != null) Extensions.setSessionSource(previous)
                if (!YtmRuntime.signedIn) signingIn = true else pick(id)
            } else pick(id)
        }
    }
    if (signingIn) YtmSignInDialog(onSignedIn = {
        scope.launch {
            val refreshed = try {
                YtmRuntime.refreshSession()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (refreshed) pick(BuiltinAudioSources.YTM)
        }
    }, onDismiss = { signingIn = false })
    val c = SourceChoices(
        ids = ids,
        names = names,
        playing = playing,
        lead = lead,
        trackOverride = trackOverride,
        trackOnly = trackOnly,
        canScopeTrack = trackKey.isNotBlank(),
        downloadedBy = downloadedBy,
        redownloadLabel = redownloadLabel,
        asking = asking,
        ytmEnabled = YtmAudioSourcePref.on,
        ytmSignedIn = YtmRuntime.signedIn,
        primaryAccount = primaryAccount,
    )
    if (com.music.spotui.ui.navigation.isImmersive()) ImmersiveSourcePicker(c, select, reset, resetTrack, redownload, { trackOnly = it }, modifier)
    else ClassicSourcePicker(c, select, reset, resetTrack, redownload, { trackOnly = it }, modifier)
}

/** What a source's row says under its name: being asked, pinned for track, first for this session, playing now; else, for the account's player, what it is. */
@Composable
private fun detailOf(c: SourceChoices, id: String): String? = when {
    id == BuiltinAudioSources.YTM && !c.ytmEnabled -> stringResource(R.string.source_pick_ytm_disabled)
    id == BuiltinAudioSources.YTM && !c.ytmSignedIn -> stringResource(R.string.settings_ytm_signed_out)
    id == c.asking -> "…"
    id == c.trackOverride -> stringResource(R.string.source_pick_track_pinned)
    id == c.lead -> stringResource(R.string.source_pick_temporary)
    id == c.playing -> stringResource(R.string.source_pick_playing)
    else -> audioSourceRoleLabel(id, c.primaryAccount)
}

@Composable
private fun ScopeToggle(trackOnly: Boolean, onChange: (Boolean) -> Unit, immersive: Boolean, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val pills = listOf(false to R.string.source_pick_scope_session, true to R.string.source_pick_scope_track)
        pills.forEach { (isTrack, labelRes) ->
            val selected = trackOnly == isTrack
            val bg = when {
                selected && immersive -> Immersive.Accent.copy(alpha = 0.24f)
                selected -> AppAccent.copy(alpha = 0.2f)
                immersive -> Immersive.Raised.copy(alpha = 0.72f)
                else -> Color.White.copy(alpha = 0.08f)
            }
            val fg = when {
                selected && immersive -> Immersive.Accent
                selected -> AppAccent
                immersive -> Color.White.copy(alpha = 0.8f)
                else -> AppMuted
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(bg)
                    .clickable { onChange(isTrack) }.padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(stringResource(labelRes), color = fg, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

/** Immersive: as its Settings pages and the streaming levels under it, a grouped card with a check on the source playing. */
@Composable
private fun ImmersiveSourcePicker(
    c: SourceChoices,
    pick: (String) -> Unit,
    reset: () -> Unit,
    resetTrack: () -> Unit,
    redownload: (() -> Unit)?,
    onScopeChange: (Boolean) -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp).selectableGroup()) {
        Text(stringResource(R.string.source_pick_title), style = Immersive.Headline, modifier = Modifier.padding(top = 4.dp))
        Text(
            stringResource(if (c.trackOnly && c.canScopeTrack) R.string.source_pick_track_detail else R.string.source_pick_detail),
            style = Immersive.Caption.copy(color = Color.White.copy(alpha = 0.72f)),
            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
        )
        c.downloadedBy?.let {
            Text(it, style = Immersive.Caption.copy(color = Immersive.Accent), modifier = Modifier.padding(bottom = 8.dp))
        }
        if (c.canScopeTrack) ScopeToggle(c.trackOnly, onScopeChange, immersive = true, modifier = Modifier.padding(bottom = 10.dp))
        Column(Modifier.fillMaxWidth().clip(Immersive.Card).background(Immersive.Raised.copy(alpha = 0.92f))) {
            c.ids.forEachIndexed { i, id ->
                ImmersiveChoiceRow(c.names[id] ?: id, selected = id == c.playing, detail = detailOf(c, id), onClick = { pick(id) })
                if (i < c.ids.lastIndex || redownload != null || c.lead != null || c.trackOverride != null) ImmersiveCardDivider()
            }
            if (redownload != null && c.redownloadLabel != null) {
                ImmersiveGroupRow(c.redownloadLabel, icon = Icons.Rounded.Refresh, onClick = redownload)
                if (c.lead != null || c.trackOverride != null) ImmersiveCardDivider()
            }
            if (c.trackOverride != null) {
                ImmersiveGroupRow(stringResource(R.string.source_pick_track_reset), detail = stringResource(R.string.source_pick_track_reset_detail),
                    icon = Icons.Rounded.Restore, onClick = resetTrack)
                if (c.lead != null) ImmersiveCardDivider()
            }
            if (c.lead != null) ImmersiveGroupRow(stringResource(R.string.source_pick_reset), detail = stringResource(R.string.source_pick_reset_detail),
                icon = Icons.Rounded.Restore, onClick = reset)
        }
    }
}

/** Classic: as the streaming levels under it, radio rows, the source playing selected. */
@Composable
private fun ClassicSourcePicker(
    c: SourceChoices,
    pick: (String) -> Unit,
    reset: () -> Unit,
    resetTrack: () -> Unit,
    redownload: (() -> Unit)?,
    onScopeChange: (Boolean) -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxWidth().selectableGroup()) {
        Text(stringResource(R.string.source_pick_title), color = AppText, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        Text(
            stringResource(if (c.trackOnly && c.canScopeTrack) R.string.source_pick_track_detail else R.string.source_pick_detail),
            color = AppMuted, fontSize = 13.sp,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
        )
        c.downloadedBy?.let {
            Text(it, color = AppAccent, fontSize = 12.sp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp))
        }
        if (c.canScopeTrack) ScopeToggle(c.trackOnly, onScopeChange, immersive = false, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp))
        for (id in c.ids) {
            ClassicRadioOptionRow(
                label = c.names[id] ?: id,
                selected = id == c.playing,
                detail = detailOf(c, id),
                detailColor = if (id == c.lead || id == c.trackOverride) AppAccent else AppMuted,
                onClick = { pick(id) },
            )
        }
        if (redownload != null && c.redownloadLabel != null) TextButton(onClick = redownload, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(c.redownloadLabel, color = AppAccent, fontSize = 14.sp)
        }
        if (c.trackOverride != null) TextButton(onClick = resetTrack, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.source_pick_track_reset), color = AppAccent, fontSize = 14.sp)
        }
        if (c.lead != null) TextButton(onClick = reset, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.source_pick_reset), color = AppAccent, fontSize = 14.sp)
        }
    }
}
