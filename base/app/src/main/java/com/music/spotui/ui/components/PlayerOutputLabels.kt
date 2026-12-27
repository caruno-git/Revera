package com.music.spotui.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.DataSaver
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmWebPlayback
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.LocalAudioQuality
import com.music.spotui.extensions.TrackSourceOverrides
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppText
import kotlinx.coroutines.delay

/** How many times (every 2 s, about half a minute) the page is asked for the stream it plays. */
private const val QUALITY_TRIES = 15

@Composable
internal fun activeDeviceLabelContent(): String {
    CastPlayback.device.value?.let { return it.name }
    SongPlayer.activeDevice.value?.let { return it.name }
    val route = rememberAudioRoute()
    return when (route.kind) {
        // "This phone", in the player as in the official app. Spotify Connect still lists it under
        // the device's own name (the engine registers that name); only this label says "this phone".
        AudioRoute.Kind.SPEAKER -> stringResource(R.string.connect_phone_is_self)
        AudioRoute.Kind.BLUETOOTH -> route.name.ifBlank { stringResource(R.string.label_bluetooth) }
        AudioRoute.Kind.WIRED -> stringResource(R.string.headphones)
        AudioRoute.Kind.USB_DAC -> route.name.ifBlank { stringResource(R.string.nerd_output_usb) }
    }
}

@Composable
internal fun activeDeviceIconContent(): ImageVector {
    if (CastPlayback.device.value != null) return Icons.Default.Cast
    SongPlayer.activeDevice.value?.let { return deviceIconForType(it.type) }
    return when (rememberAudioRoute().kind) {
        AudioRoute.Kind.SPEAKER -> Icons.Default.Smartphone
        AudioRoute.Kind.BLUETOOTH -> Icons.Default.Bluetooth
        AudioRoute.Kind.WIRED -> Icons.Default.Headphones
        AudioRoute.Kind.USB_DAC -> Icons.Default.Headphones
    }
}

internal fun deviceIconForType(type: String): ImageVector = when (type.uppercase()) {
    "SMARTPHONE", "TABLET" -> Icons.Default.Smartphone
    "SPEAKER", "AVR", "STB", "AUDIO_DONGLE", "CAST_AUDIO" -> Icons.Default.Speaker
    "TV", "CAST_VIDEO", "GAME_CONSOLE" -> Icons.Default.Tv
    else -> Icons.Default.Computer
}

@Composable
internal fun playingSourceLabelContent(): String {
    val uri = SongPlayer.nowPlaying.value.uri
    val answers = ExtensionAudio.answers.intValue
    val downloaded = stringResource(R.string.player_source_downloaded)
    // A source picked for this track or in the quality sheet for this session: said, discreetly, at the line's end.
    val trackKey = remember(uri) {
        OfflineSongKey.ytmKey(uri)
            .ifBlank { uri.removePrefix("spotify:track:").takeIf { uri.startsWith("spotify:track:") }.orEmpty() }
    }
    val trackPinned = TrackSourceOverrides.entries[trackKey]?.audioSourceId?.takeIf { it.isNotBlank() } != null
    val sessionTag = Extensions.sessionSource.collectAsState().value?.let { stringResource(R.string.source_pick_tag) }
    val temporary = if (trackPinned) stringResource(R.string.source_pick_track_tag) else sessionTag
    if (SongPlayer.routing) return ""
    val label = when {
        YtmWebPlayback.active -> "YouTube Music"
        !LocalPlayer.active.value -> spotifyQualityLabel(uri)
        else -> localSourceLabel(uri, answers, downloaded)
    }
    return if (temporary == null || label.isBlank() || uri.startsWith("spotify:episode:")) label else "$label · $temporary"
}

@Composable
private fun localSourceLabel(uri: String, answers: Int, downloaded: String): String {
    val track = LocalPlayer.current() ?: return ""
    val format by produceState(LocalPlayer.audioFormat(), uri, answers) {
        repeat(16) {
            if (value != null) return@produceState
            delay(250L)
            value = LocalPlayer.audioFormat()
        }
    }
    return remember(track, format, answers, downloaded) { ExtensionAudio.sourceLabel(track, downloaded) }
}

/** Keep the source's tap target while waiting for its codec and bitrate. */
@Composable
private fun spotifyQualityLabel(uri: String): String {
    if (SongPlayer.activeDevice.value != null || uri.isBlank() || CastPlayback.device.value != null) return ""
    // Start with fresh quality state on a track change, not the previous stream's bitrate.
    return key(uri) {
        val details by produceState("") {
            repeat(QUALITY_TRIES) { i ->
                delay(if (i == 0) 1500L else 2000L)
                val (bitrate, mime) = MyspotiRuntime.spotify.player.audioInfo(uri)
                if (bitrate > 0 && mime.isNotBlank()) {
                    value = "${codecName(mime)} · ${bitrate / 1000} kbit/s"
                    return@produceState
                }
            }
        }
        formatSpotifySourceLabel(
            uri,
            details,
            stringResource(R.string.sources_account),
            stringResource(R.string.player_source_spotify),
        )
    }
}

@Composable
internal fun playingExtensionNameContent(): String? {
    val uri = SongPlayer.nowPlaying.value.uri
    val answers = ExtensionAudio.answers.intValue
    if (SongPlayer.routing) return null
    if (YtmWebPlayback.active) return "YouTube Music"
    if (!LocalPlayer.active.value) return null
    return remember(uri, answers) { LocalPlayer.current()?.let(ExtensionAudio::streamedBy) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QualitySheetContent(onDismiss: () -> Unit) {
    val local = LocalPlayer.active.value
    val webYtm = YtmWebPlayback.active
    val answers = ExtensionAudio.answers.intValue
    val qualityUri = SongPlayer.nowPlaying.value.uri
    val now by produceState<String?>(null, local, webYtm, answers, qualityUri) {
        value = if (webYtm) {
            "YouTube Music"
        } else if (local) {
            LocalPlayer.current()?.let(LocalAudioQuality::detailedLabel).orEmpty()
        } else {
            val (bitrate, mime) = MyspotiRuntime.spotify.player.audioInfo(qualityUri)
            if (bitrate <= 0 || mime.isBlank()) "" else "${codecName(mime)} · ${bitrate / 1000} kbit/s"
        }
        if (local) {
            repeat(16) {
                if (LocalPlayer.audioFormat() != null) return@produceState
                delay(250L)
                value = LocalPlayer.current()?.let(LocalAudioQuality::detailedLabel).orEmpty()
            }
        } else if (!webYtm) {
            repeat(QUALITY_TRIES) {
                if (!value.isNullOrBlank()) return@produceState
                delay(2000L)
                val (bitrate, mime) = MyspotiRuntime.spotify.player.audioInfo(qualityUri)
                if (bitrate > 0 && mime.isNotBlank()) value = "${codecName(mime)} · ${bitrate / 1000} kbit/s"
            }
        }
    }
    LookSheet(onDismissRequest = onDismiss, containerColor = ClassicSheetBackground) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                stringResource(R.string.quality_sheet_title),
                color = AppText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            val text = now
            Text(
                when {
                    text == null -> "…"
                    text.isBlank() -> stringResource(R.string.quality_now_unknown)
                    else -> stringResource(R.string.quality_now, text)
                },
                color = AppAccent,
                fontSize = 15.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            // A song an extension gives: the sources asked for it, and why this one plays.
            val extId = if (local) {
                LocalPlayer.current()?.uri
                    ?.takeIf { it.scheme == ExtensionAudio.SCHEME }
                    ?.lastPathSegment
            } else null
            var why by remember { mutableStateOf(false) }
            if (extId != null) {
                Text(
                    stringResource(R.string.why_source_title),
                    color = AppText,
                    fontSize = 15.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { why = true }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                )
                if (why) WhySourceSheet(extId, detectedLabel(LocalPlayer.audioFormat())) { why = false }
            }
            // Another audio source for this song and the next ones, until the app restarts.
            SourcePicker(Modifier.padding(top = 12.dp))
            // The level of the network in use now (Wi-Fi and mobile data each keep their own).
            if (!local && !webYtm) {
                StreamingQualityPicker(
                    Modifier.padding(top = 12.dp),
                    cellular = DataSaver.metered,
                    title = if (DataSaver.metered) R.string.quality_streaming_cell_title else R.string.quality_streaming_wifi_title,
                )
            }
        }
    }
}
