package com.music.spotui.ui.components

import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppAccent

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.pages.ImmersiveChoiceRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.StreamingQuality
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.getStreamingQuality
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.data.preferences.setStreamingQuality

/** The streaming levels of the Web Player, one choice; saved and applied at once. */
@Composable
fun StreamingQualityPicker(modifier: Modifier = Modifier, cellular: Boolean = false, title: Int = R.string.quality_streaming_title) {
    val ctx = LocalContext.current
    var current by remember(cellular) { mutableStateOf(getStreamingQuality(ctx, cellular)) }
    // Very high (256 kbit/s) is the Web Player's level for Premium accounts: offered once the plan
    // read says Premium (reported: no higher quality with a Premium account), and kept in the
    // list while chosen (another account of the phone may be the free one).
    val premium by app.myspoti.spotify.AccountPlan.premium.collectAsState()
    QualityGroup(
        title = stringResource(title),
        detail = stringResource(R.string.quality_streaming_detail),
        options = listOfNotNull(
            Option(StreamingQuality.AUTO, R.string.quality_streaming_auto, R.string.quality_streaming_auto_detail),
            Option(StreamingQuality.LOW, R.string.quality_streaming_low, R.string.quality_streaming_low_detail),
            Option(StreamingQuality.NORMAL, R.string.quality_streaming_normal, R.string.quality_streaming_normal_detail),
            Option(StreamingQuality.HIGH, R.string.quality_streaming_high, R.string.quality_streaming_high_detail),
            Option(StreamingQuality.VERY_HIGH, R.string.quality_streaming_very_high, R.string.quality_streaming_very_high_detail)
                .takeIf { premium == true || current == StreamingQuality.VERY_HIGH },
        ),
        selected = current,
        onSelect = { current = it; setStreamingQuality(ctx, it, cellular) },
        modifier = modifier,
    )
}

/** Downloads: off, FLAC CD quality or FLAC hi-res; saved at once. */
@Composable
fun DownloadQualityPicker(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getDownloadQuality(ctx)) }
    Column(modifier) {
        QualityGroup(
            title = stringResource(R.string.quality_download_title),
            detail = stringResource(R.string.quality_download_detail),
            options = listOf(
                Option(DownloadQuality.OFF, R.string.quality_download_off, R.string.quality_download_off_detail),
                Option(DownloadQuality.SMALL, R.string.quality_download_small, R.string.quality_download_small_detail),
                Option(DownloadQuality.CD, R.string.quality_download_cd, R.string.quality_download_cd_detail),
                Option(DownloadQuality.HI_RES, R.string.quality_download_hires, R.string.quality_download_hires_detail),
                Option(DownloadQuality.ASK, R.string.quality_download_ask, R.string.quality_download_ask_detail),
            ),
            selected = current,
            onSelect = { current = it; setDownloadQuality(ctx, it) },
            modifier = Modifier,
        )
        if (current != DownloadQuality.OFF) DownloadQualityModePicker()
    }
}

@Composable
fun DownloadQualityModePicker(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(com.music.spotui.data.preferences.getDownloadQualityMode(ctx)) }
    QualityGroup(
        title = stringResource(R.string.download_quality_mode),
        detail = stringResource(R.string.download_quality_mode_detail),
        options = listOf(
            Option(com.music.spotui.data.preferences.DownloadQualityMode.REQUIRE, R.string.download_quality_require, R.string.download_quality_require_detail),
            Option(com.music.spotui.data.preferences.DownloadQualityMode.PREFER, R.string.download_quality_prefer, R.string.download_quality_prefer_detail),
        ),
        selected = current,
        onSelect = { current = it; com.music.spotui.data.preferences.setDownloadQualityMode(ctx, it) },
        modifier = modifier,
    )
}

private class Option<T>(val value: T, val label: Int, val detail: Int)

private val AskDownloadQualityChoices = listOf(
    Option(DownloadQuality.SMALL, R.string.quality_download_small, R.string.quality_download_small_detail),
    Option(DownloadQuality.CD, R.string.quality_download_cd, R.string.quality_download_cd_detail),
    Option(DownloadQuality.HI_RES, R.string.quality_download_hires, R.string.quality_download_hires_detail),
)

@Composable
private fun <T> QualityGroup(
    title: String, detail: String, options: List<Option<T>>, selected: T,
    onSelect: (T) -> Unit, modifier: Modifier = Modifier,
) {
    // Immersive: the same choices as its Settings pages, a grouped list with a check.
    if (com.music.spotui.ui.navigation.isImmersive()) {
        Column(modifier.fillMaxWidth().padding(horizontal = 20.dp).selectableGroup()) {
            Text(title, style = Immersive.Headline, modifier = Modifier.padding(top = 4.dp))
            Text(detail, style = Immersive.Caption.copy(color = Color.White.copy(alpha = 0.72f)), modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
            Column(Modifier.fillMaxWidth().clip(Immersive.Card).background(Immersive.Raised.copy(alpha = 0.92f))) {
                options.forEachIndexed { i, o ->
                    ImmersiveChoiceRow(stringResource(o.label), selected = o.value == selected, detail = stringResource(o.detail), onClick = { onSelect(o.value) })
                    if (i < options.lastIndex) ImmersiveCardDivider()
                }
            }
        }
        return
    }
    Column(modifier.fillMaxWidth().selectableGroup()) {
        Text(title, color = AppText, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        Text(detail, color = AppMuted, fontSize = 13.sp,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp))
        for (o in options) {
            ClassicRadioOptionRow(
                label = stringResource(o.label),
                selected = o.value == selected,
                detail = stringResource(o.detail),
                onClick = { onSelect(o.value) },
            )
        }
    }
}

/**
 * "Ask each time": a download asks its quality first, once for a whole list. The
 * question is drawn by [DownloadAskHost], at the root, so it outlives the menu that
 * started the download.
 */
object DownloadAsk {
    internal class TrackPrompt(
        val song: com.music.spotui.data.entity.SongsModel,
        val askQuality: Boolean,
        val askSource: Boolean,
        val start: (DownloadQuality?, String?) -> Unit,
    )

    internal var pending by mutableStateOf<((DownloadQuality) -> Unit)?>(null)
    internal var pendingTrack by mutableStateOf<TrackPrompt?>(null)
    /** No download extension is installed: the pointer to the Extensions store is shown instead of a download that cannot run. */
    internal var needSource by mutableStateOf(false)
    /** Route the pointer's button asks the app to open (taken by [com.music.spotui.App]). */
    val openRoute = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** Runs [start] now with the Settings quality (null), or after the user picked one. */
    fun start(context: android.content.Context, start: (DownloadQuality?) -> Unit) {
        if (com.music.spotui.data.preferences.isDownloadsEnabled(context) && !com.music.spotui.extensions.Extensions.hasDownloadSource()) {
            needSource = true
            return
        }
        if (getDownloadQuality(context) == DownloadQuality.ASK) pending = { start(it) } else start(null)
    }

    /** Single-track download: optionally asks source and/or quality before starting. */
    fun startTrack(
        context: android.content.Context,
        song: com.music.spotui.data.entity.SongsModel,
        start: (DownloadQuality?, String?) -> Unit,
    ) {
        if (com.music.spotui.data.preferences.isDownloadsEnabled(context) && !com.music.spotui.extensions.Extensions.hasDownloadSource()) {
            needSource = true
            return
        }
        val askQuality = getDownloadQuality(context) == DownloadQuality.ASK
        val askSource = com.music.spotui.data.preferences.isAskDownloadSource(context) &&
            com.music.spotui.extensions.Extensions.downloadChoices().size > 1
        if (!askQuality && !askSource) start(null, null)
        else pendingTrack = TrackPrompt(song, askQuality, askSource, start)
    }
}

@Composable
fun DownloadAskHost() {
    // A download extension was installed meanwhile: the pointer to the store has done its job.
    val hasSource = com.music.spotui.extensions.Extensions.hasDownloadSource()
    LaunchedEffect(hasSource) { if (hasSource) DownloadAsk.needSource = false }
    if (DownloadAsk.needSource) NeedSourceDialog()
    DownloadAsk.pendingTrack?.let { prompt ->
        TrackDownloadAskDialog(prompt) { DownloadAsk.pendingTrack = null }
        return
    }
    val action = DownloadAsk.pending ?: return
    LookAlertDialog(
        onDismissRequest = { DownloadAsk.pending = null },
        containerColor = ClassicSheetBackground,
        title = { Text(stringResource(R.string.quality_download_title), color = AppText) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DownloadQualityModePicker()
                for (o in AskDownloadQualityChoices) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(selected = false, role = Role.Button, onClick = {
                                DownloadAsk.pending = null
                                action(o.value)
                            })
                            .padding(vertical = 8.dp),
                    ) {
                        Text(stringResource(o.label), color = AppText, fontSize = 16.sp)
                        Text(stringResource(o.detail), color = AppMuted, fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { DownloadAsk.pending = null }) {
                Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
            }
        },
    )
}

/** Downloads come from extensions: say so where the tap happened, and lead to the store. */
@Composable
private fun TrackDownloadAskDialog(prompt: DownloadAsk.TrackPrompt, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val trackKey = com.music.spotui.data.offline.OfflineSongKey.of(prompt.song)
    val sources = remember { com.music.spotui.extensions.Extensions.downloadChoices() }
    var selectedSource by remember(trackKey) {
        mutableStateOf(com.music.spotui.extensions.TrackSourceOverrides.downloadSourceOf(trackKey))
    }
    var rememberSource by remember(trackKey) { mutableStateOf(selectedSource != null) }
    var selectedQuality by remember(trackKey) { mutableStateOf(DownloadQuality.CD) }
    LookAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ClassicSheetBackground,
        title = { Text(stringResource(if (prompt.askSource && !prompt.askQuality) R.string.track_sources_download else R.string.quality_download_title), color = AppText) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (prompt.askSource) {
                    Text(stringResource(R.string.track_sources_download), color = AppMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(bottom = 4.dp))
                    val allSources = listOf(null to stringResource(R.string.track_sources_default)) + sources.map { it.id to it.name }
                    allSources.forEach { (id, label) ->
                        val on = selectedSource == id
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                .selectable(selected = on, role = Role.RadioButton, onClick = { selectedSource = id }),
                        ) {
                            RadioButton(selected = on, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = AppAccent, unselectedColor = AppMuted))
                            Text(label, color = if (on) AppAccent else AppText, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                            .selectable(selected = rememberSource, role = Role.Checkbox, onClick = { rememberSource = !rememberSource }),
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = rememberSource,
                            onCheckedChange = null,
                            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = AppAccent, uncheckedColor = AppMuted),
                        )
                        Text(stringResource(R.string.track_sources_remember), color = AppText, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
                    }
                }
                if (prompt.askQuality) {
                    DownloadQualityModePicker()
                    AskDownloadQualityChoices.forEach { o ->
                        val on = selectedQuality == o.value
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = on, role = Role.RadioButton, onClick = { selectedQuality = o.value })
                                .padding(vertical = 4.dp),
                        ) {
                            RadioButton(selected = on, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = AppAccent, unselectedColor = AppMuted))
                            Column(Modifier.padding(start = 6.dp)) {
                                Text(stringResource(o.label), color = if (on) AppAccent else AppText, fontSize = 15.sp)
                                Text(stringResource(o.detail), color = AppMuted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                if (prompt.askSource && rememberSource) {
                    com.music.spotui.extensions.TrackSourceOverrides.setDownloadSource(ctx, trackKey, selectedSource, prompt.song.title, prompt.song.singer)
                }
                onDismiss()
                prompt.start(if (prompt.askQuality) selectedQuality else null, if (prompt.askSource) selectedSource else null)
            }) { Text(stringResource(R.string.context_menu_download), color = AppAccent, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
            }
        },
    )
}

@Composable
private fun NeedSourceDialog() {
    val immersive = com.music.spotui.ui.navigation.isImmersive()
    val close = { DownloadAsk.needSource = false }
    val ink = if (immersive) Immersive.Text else AppText
    val accent = if (immersive) Immersive.Accent else AppAccent
    LookAlertDialog(
        onDismissRequest = close,
        containerColor = ClassicSheetBackground,
        title = { Text(stringResource(R.string.downloads_need_source_title), color = ink) },
        text = { Text(stringResource(R.string.downloads_need_source_detail), color = if (immersive) Immersive.TextSecondary else AppMuted, fontSize = 14.sp) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                close()
                DownloadAsk.openRoute.tryEmit(com.music.spotui.ui.navigation.Routes.Extensions.route)
            }) { Text(stringResource(R.string.setup_ext_browse), color = accent, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = close) { Text(stringResource(R.string.add_to_playlist_button_cancel), color = ink) }
        },
    )
}
