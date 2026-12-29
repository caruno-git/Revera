package com.music.spotui.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.automix.segue.MixIdea
import app.myspoti.engine.BuildConfig
import app.myspoti.engine.R
import com.music.spotui.automix.AutoMix
import com.music.spotui.automix.AutoMixDiagnostics
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.TransitionPref
import com.music.spotui.data.preferences.TransitionPref.Mode as TransitionMode
import com.music.spotui.di.LocalPlayer
import com.music.spotui.ui.components.AutoMixIntro
import com.music.spotui.ui.components.CrossfadeSlider
import com.music.spotui.ui.components.autoMixReasonText
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Transitions in the Playback tab: what is on, one line; its choices and AutoMix's options on their own page. */
@Composable
internal fun TransitionsLink(onOpen: () -> Unit) {
    val seconds = CrossfadePref.seconds
    PlaybackSettingsLink(
        title = stringResource(R.string.settings_transitions_title),
        detail = stringResource(R.string.settings_transitions_detail),
        value = when (TransitionPref.mode) {
            TransitionMode.AUTOMIX -> stringResource(R.string.settings_automix_title)
            TransitionMode.CROSSFADE -> stringResource(R.string.settings_transition_crossfade_value, seconds)
            TransitionMode.OFF -> stringResource(R.string.settings_crossfade_off)
        },
        valueColor = AppAccent,
        onOpen = onOpen,
    )
}

/**
 * Transitions: off, a crossfade (its length under it) or AutoMix (its options under it), with
 * what the choice does in one line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransitionsRow() {
    val ctx = LocalContext.current
    val transition = TransitionPref
    val automix = AutoMix
    val mode = transition.mode
    var intro by remember { mutableStateOf(false) }

    @Composable
    fun Chip(label: String, selected: Boolean, onClick: () -> Unit) = Text(
        label,
        color = if (selected) Color.Black else AppText,
        fontSize = 14.sp,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) AppAccent else tone(0xFF2A2A2A))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_transitions_title), color = AppText, fontSize = 16.sp)
        Text(
            stringResource(R.string.settings_transitions_detail),
            color = AppMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 10.dp),
        ) {
            Chip(stringResource(R.string.settings_crossfade_off), mode == TransitionMode.OFF) { transition.set(ctx, TransitionMode.OFF) }
            Chip(stringResource(R.string.settings_crossfade_title), mode == TransitionMode.CROSSFADE) { transition.set(ctx, TransitionMode.CROSSFADE) }
            Chip(stringResource(R.string.settings_automix_title), mode == TransitionMode.AUTOMIX) {
                transition.set(ctx, TransitionMode.AUTOMIX)
                if (!AutoMixIntro.seen) intro = true
            }
        }
        Text(
            stringResource(
                when (mode) {
                    TransitionMode.OFF -> R.string.settings_transition_off_detail
                    TransitionMode.CROSSFADE -> R.string.settings_transition_crossfade_detail
                    TransitionMode.AUTOMIX -> R.string.settings_transition_automix_detail
                },
            ),
            color = AppMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (mode == TransitionMode.AUTOMIX) Text(
            stringResource(R.string.settings_automix_detail),
            color = AppMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (mode == TransitionMode.AUTOMIX) autoMixReasonText(automix.whyNot())?.let {
            Text(stringResource(it), color = AppAccent, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        }
        if (mode == TransitionMode.CROSSFADE) CrossfadeSlider(
            AppAccent,
            AppText,
            AppMuted,
            Modifier.padding(top = 12.dp),
        )
    }

    if (mode == TransitionMode.AUTOMIX) {
        if (automix.style == 0) OptionRow(
            stringResource(R.string.settings_automix_segue),
            stringResource(R.string.settings_automix_segue_detail),
            checked = automix.segue,
            onChecked = automix::changeSegue,
        )
        if (!automix.segueActive) OptionRow(
            stringResource(R.string.settings_automix_session),
            stringResource(R.string.settings_automix_session_detail),
            checked = automix.sessionDj,
            onChecked = automix::changeSessionDj,
        )
        OptionRow(
            stringResource(R.string.settings_automix_orpheon),
            stringResource(R.string.settings_automix_orpheon_detail),
            checked = automix.orpheon,
            onChecked = automix::changeOrpheon,
        )
        if (BuildConfig.APPLICATION_ID == "app.revera.automixlab") {
            for (idea in MixIdea.values()) OptionRow(
                idea.title,
                idea.detail,
                checked = automix.hasIdea(idea),
                enabled = automix.orpheon,
                onChecked = { automix.changeIdea(idea, it) },
            )
        }
        OptionRow(
            stringResource(R.string.settings_automix_album_order),
            stringResource(R.string.settings_automix_album_order_detail),
            checked = automix.albumOrder,
            onChecked = automix::changeAlbumOrder,
        )
        OptionRow(
            stringResource(R.string.settings_automix_podcasts),
            stringResource(R.string.settings_automix_podcasts_detail),
            checked = automix.mixPodcasts,
            onChecked = automix::changeMixPodcasts,
        )
        OptionRow(
            stringResource(R.string.settings_automix_harmonic),
            stringResource(R.string.settings_automix_harmonic_detail),
            checked = automix.harmonic,
            onChecked = automix::changeHarmonic,
        )
        OptionRow(
            stringResource(R.string.settings_automix_eq),
            stringResource(R.string.settings_automix_eq_detail),
            checked = automix.djEq,
            onChecked = automix::changeDjEq,
        )
        OptionRow(
            stringResource(R.string.settings_automix_show),
            stringResource(R.string.settings_automix_show_detail),
            checked = automix.showInPlayer,
            onChecked = automix::changeShowInPlayer,
        )
        OptionRow(
            stringResource(R.string.settings_automix_mobile_data),
            stringResource(R.string.settings_automix_mobile_data_detail),
            checked = automix.analyzeOnMobileData,
            onChecked = automix::changeAnalyzeOnMobileData,
        )

        @Composable
        fun Choices(title: Int, detail: Int?, labels: List<Int>, selected: Int, pick: (Int) -> Unit) =
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text(stringResource(title), color = AppText, fontSize = 16.sp)
                detail?.let { Text(stringResource(it), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)) }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 10.dp),
                ) {
                    labels.forEachIndexed { i, l -> Chip(stringResource(l), selected == i) { pick(i) } }
                }
            }

        Choices(
            R.string.settings_automix_on_next,
            R.string.settings_automix_on_next_detail,
            listOf(R.string.settings_automix_next_cut, R.string.settings_automix_next_quick, R.string.settings_automix_next_full),
            automix.nextStyle,
            automix::changeNextStyle,
        )
        Choices(
            R.string.settings_automix_style,
            R.string.settings_automix_style_detail,
            listOf(R.string.settings_automix_style_blend, R.string.settings_automix_style_cut, R.string.settings_automix_style_fade),
            automix.style,
            automix::changeStyle,
        )
        Choices(
            R.string.settings_automix_length,
            R.string.settings_automix_length_detail,
            listOf(R.string.settings_automix_length_short, R.string.settings_automix_length_auto, R.string.settings_automix_length_long),
            automix.mixLength,
            automix::changeMixLength,
        )
        AutoMixDurationBoundsRow()
        OptionRow(
            stringResource(R.string.settings_automix_performance),
            stringResource(R.string.settings_automix_performance_detail),
            checked = automix.performancePriority,
            onChecked = automix::changePerformancePriority,
        )
        Choices(
            R.string.settings_automix_tempo,
            R.string.settings_automix_tempo_detail,
            listOf(R.string.settings_automix_tempo_strict, R.string.settings_automix_tempo_normal, R.string.settings_automix_tempo_wide),
            automix.tempoRange,
            automix::changeTempoRange,
        )
        if (automix.showInPlayer) Choices(
            R.string.settings_automix_pulse,
            null,
            listOf(R.string.settings_crossfade_off, R.string.settings_automix_pulse_subtle, R.string.settings_automix_pulse_strong),
            automix.pulseLevel,
            automix::changePulseLevel,
        )
        AutoMixDiagnosticsPanel()
        AutoMixCacheRow()
    }
    if (intro) AlertDialog(
        onDismissRequest = { intro = false; AutoMixIntro.markSeen() },
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.settings_automix_intro_title), color = AppText) },
        text = { Text(stringResource(R.string.settings_automix_intro_text), color = AppMuted) },
        confirmButton = {
            TextButton(onClick = { intro = false; AutoMixIntro.markSeen() }) {
                Text(stringResource(R.string.settings_automix_intro_ok), color = AppAccent)
            }
        },
    )
}

@Composable
private fun AutoMixDurationBoundsRow() {
    val automix = AutoMix
    var minText by remember(automix.minDurationSeconds) { mutableStateOf(automix.minDurationSeconds.toString()) }
    var maxText by remember(automix.maxDurationSeconds) { mutableStateOf(automix.maxDurationSeconds.toString()) }
    val minValue = minText.toIntOrNull()?.takeIf { it in 0..90 }
    val maxValue = maxText.toIntOrNull()?.takeIf { it in 0..90 }
    val bounds = if (minValue != null && maxValue != null && (maxValue == 0 || minValue <= maxValue)) {
        minValue to maxValue
    } else null
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_automix_duration), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.settings_automix_duration_detail), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
            OutlinedTextField(
                minText,
                { minText = it.filter(Char::isDigit).take(2) },
                label = { Text(stringResource(R.string.settings_automix_duration_min)) },
                singleLine = true,
                isError = minValue == null || (maxValue != null && maxValue > 0 && minValue > maxValue),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                maxText,
                { maxText = it.filter(Char::isDigit).take(2) },
                label = { Text(stringResource(R.string.settings_automix_duration_max)) },
                singleLine = true,
                isError = maxValue == null || (minValue != null && maxValue != 0 && minValue > maxValue),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        if (bounds == null) Text(
            stringResource(R.string.settings_automix_duration_error),
            color = AppAccent,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
        else if (bounds.first != automix.minDurationSeconds || bounds.second != automix.maxDurationSeconds) {
            TextButton(
                onClick = { automix.changeDurationBounds(bounds.first, bounds.second) },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(R.string.settings_automix_duration_apply))
            }
        }
    }
}

/** Event-driven status and recent AutoMix events; copied text is redacted before leaving the app. */
@Composable
private fun AutoMixDiagnosticsPanel() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val expandedState = remember { mutableStateOf(false) }
    val expanded = expandedState.value
    val events = AutoMix.journalSnapshot
    val cue by LocalPlayer.mixCue
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_automix_diagnostics), color = AppText, fontSize = 16.sp)
                Text(
                    stringResource(
                        if (cue == null) R.string.settings_automix_diagnostics_no_plan
                        else if (cue?.mixing == true) R.string.settings_automix_diagnostics_running
                        else R.string.settings_automix_diagnostics_planned,
                    ),
                    color = AppMuted,
                    fontSize = 12.sp,
                )
            }
            TextButton(onClick = {
                val reason = autoMixReasonText(AutoMix.whyNot())?.let(context.resources::getString).orEmpty()
                val cueLine = cue?.let {
                    "${if (it.mixing) "running" else "planned"} ${it.style}, A ${it.exitMs}-${it.endMs} ms, B ${it.entryMs}-${it.resumeMs} ms"
                } ?: "no transition planned"
                val safeEvents = AutoMixDiagnostics.safeJournal(events.takeLast(20))
                val report = buildString {
                    appendLine("AutoMix diagnostics")
                    appendLine("Enabled: ${AutoMix.on}")
                    appendLine("Transition: $cueLine")
                    if (reason.isNotBlank()) appendLine("Reason: $reason")
                    appendLine("Recent events:")
                    safeEvents.forEach { appendLine(it) }
                }
                clipboard.setText(AnnotatedString(report))
            }) { Text(stringResource(R.string.settings_automix_diagnostics_copy), color = AppAccent) }
            TextButton(onClick = { expandedState.value = !expanded }) {
                Text(stringResource(if (expanded) R.string.settings_automix_diagnostics_hide else R.string.settings_automix_diagnostics_show), color = AppAccent)
            }
        }
        if (expanded) {
            cue?.let {
                Text(
                    stringResource(
                        R.string.settings_automix_diagnostics_cue,
                        stringResource(if (it.mixing) R.string.settings_automix_diagnostics_running_short else R.string.settings_automix_diagnostics_planned_short),
                        it.style.name,
                        it.exitMs,
                        it.endMs,
                        it.entryMs,
                        it.resumeMs,
                    ),
                    color = AppMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            autoMixReasonText(AutoMix.whyNot())?.let {
                Text(stringResource(it), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
            val visible = events.takeLast(12)
            if (visible.isEmpty()) Text(stringResource(R.string.settings_automix_diagnostics_empty), color = AppMuted, fontSize = 12.sp)
            else visible.forEach { Text(it, color = AppMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp)) }
            Text(stringResource(R.string.settings_automix_diagnostics_privacy), color = AppMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** The AutoMix analyses kept on the phone: their space, and a button that drops them (analysed again when played). */
@Composable
private fun AutoMixCacheRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val bytes by produceState<Long?>(null, refresh) {
        value = withContext(Dispatchers.IO) { AutoMix.cacheBytes() }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_automix_cache), color = AppText, fontSize = 16.sp)
            Text(
                bytes?.let { stringResource(R.string.settings_automix_cache_detail, Formatter.formatShortFileSize(ctx, it)) }.orEmpty(),
                color = AppMuted,
                fontSize = 12.sp,
            )
        }
        TextButton(
            enabled = (bytes ?: 0L) > 0L,
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { AutoMix.clearCache() }
                    refresh++
                }
            },
        ) { Text(stringResource(R.string.settings_automix_cache_clear), color = AppAccent) }
    }
}
