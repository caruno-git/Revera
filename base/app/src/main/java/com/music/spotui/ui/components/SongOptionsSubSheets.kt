package com.music.spotui.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.Credits
import app.myspoti.engine.R
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Surface
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.extensions.ExtensionBlocks
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.placeJson
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import kotlinx.coroutines.CancellationException
import java.text.DecimalFormat

internal enum class SongSubSheet {
    TRACK_SOURCES,
    AB_LOOP,
    NERD,
    QUALITY,
    CREDITS,
    SPEED,
    SAVED_IN,
    ADD_TO,
    SLEEP,
}

@Composable
internal fun SongOptionsSubSheetHost(
    active: SongSubSheet,
    song: SongsModel,
    context: Context,
    nowPlaying: Boolean,
    currentPlaylistId: String?,
    onDone: () -> Unit,
) {
    when (active) {
        SongSubSheet.TRACK_SOURCES -> TrackSourceSheet(song = song, nowPlaying = nowPlaying, onDismiss = onDone)
        SongSubSheet.AB_LOOP -> AbLoopSheet(onDismiss = onDone)
        SongSubSheet.NERD -> StatsForNerdsSheet(onDismiss = onDone)
        SongSubSheet.QUALITY -> QualitySheet(onDismiss = onDone)
        SongSubSheet.CREDITS -> CreditsSheet(song = song, onDismiss = onDone)
        SongSubSheet.SPEED -> SpeedSheet(episode = song.url.startsWith("episode:"), onDismiss = onDone)
        SongSubSheet.SAVED_IN -> SavedInSheet(song = song, context = context, onDismiss = onDone)
        SongSubSheet.ADD_TO -> AddToPlaylistSheet(song = song, context = context, onDismiss = onDone, excludePlaylistId = currentPlaylistId)
        SongSubSheet.SLEEP -> SleepTimerSheet(onDismiss = onDone)
    }
}

/** The track's credits (performers, writers, producers), as Spotify lists them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreditsSheetContent(song: SongsModel, onDismiss: () -> Unit) {
    val credits by produceState<Credits?>(null, song.spotifyTrackId) {
        value = try {
            MyspotiRuntime.api.extras.credits("spotify:track:${song.spotifyTrackId}")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Credits(emptyList())
        }
    }
    LookSheet(
        onDismissRequest = onDismiss,
        containerColor = ClassicSheetBackground,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(
                stringResource(R.string.track_credits),
                color = AppText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(20.dp, 8.dp),
            )
            Text(
                song.title,
                color = AppMuted,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            val roles = credits?.roles
            if (roles == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp))
            } else {
                roles.forEach { role ->
                    Column(Modifier.padding(20.dp, 10.dp)) {
                        Text(role.artists.joinToString(", ") { it.name }, color = AppText, fontSize = 16.sp)
                        Text(role.role, color = AppMuted, fontSize = 13.sp)
                    }
                }
            }
            // What extensions add about the song (trackinfo.provide), under Spotify's credits.
            if (song.spotifyTrackId.isNotBlank()) {
                val info = remember(song.spotifyTrackId) {
                    Extensions.trackInfo(
                        song.spotifyTrackId,
                        song.title,
                        song.singer,
                        song.album,
                        song.durationMs.toLong(),
                        song.coverUri,
                    )
                }
                ExtensionBlocks(
                    Hook.TRACK_INFO,
                    Surface.TRACK_INFO,
                    info.toJson(),
                    context = placeJson("track", info.uri, info.title, info.artist),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeedSheetContent(episode: Boolean, onDismiss: () -> Unit) {
    if (episode) {
        PodcastSpeedSheet(onDismiss)
        return
    }
    val context = LocalContext.current
    val pref = EqualizerPref
    var draft by remember(pref.speed) { mutableFloatStateOf(pref.speed) }
    val formatter = remember { DecimalFormat("0.##") }
    LookSheet(onDismissRequest = onDismiss, containerColor = ClassicSheetBackground) {
        Column(Modifier.fillMaxWidth().padding(24.dp)) {
            Text("${stringResource(R.string.playback_speed)} · ${formatter.format(draft)}×", color = AppText)
            Slider(
                value = draft,
                onValueChange = { draft = it },
                onValueChangeFinished = { pref.setSpeed(context, draft) },
                valueRange = 0.5f..2f,
                steps = 29,
            )
        }
    }
}
