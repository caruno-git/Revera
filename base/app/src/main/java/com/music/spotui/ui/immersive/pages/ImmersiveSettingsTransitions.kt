package com.music.spotui.ui.immersive.pages

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.preferences.TransitionPref
import com.music.spotui.data.preferences.TransitionPref.Mode as TransitionMode
import com.music.spotui.ui.components.AutoMixIntro
import com.music.spotui.ui.components.CrossfadeSlider
import com.music.spotui.ui.components.autoMixReasonText
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AutoMixDurationSteps = listOf(0, 2, 4, 6, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 75, 90)

/** Transitions: off, a crossfade of a chosen length, or AutoMix with its options. */
@Composable
internal fun CrossfadePage(back: () -> Unit) {
    val ctx = LocalContext.current
    val mode = TransitionPref.mode
    val scope = rememberCoroutineScope()
    var intro by remember { mutableStateOf(false) }
    // Why the song playing will not mix into the next one, while that is so.
    val reason = if (mode == TransitionMode.AUTOMIX) autoMixReasonText(AutoMix.whyNot()) else null
    var cacheRefresh by remember { mutableIntStateOf(0) }
    val cacheBytes by produceState<Long?>(null, cacheRefresh) {
        value = withContext(Dispatchers.IO) { AutoMix.cacheBytes() }
    }
    ImmersivePage(title = stringResource(R.string.settings_transitions_title), onBack = back) {
        immersiveGroup("mode", footerRes = R.string.settings_transitions_detail) {
            for ((m, title, detail) in listOf(
                Triple(TransitionMode.OFF, R.string.settings_crossfade_off, R.string.settings_transition_off_detail),
                Triple(TransitionMode.CROSSFADE, R.string.settings_crossfade_title, R.string.settings_transition_crossfade_detail),
                Triple(TransitionMode.AUTOMIX, R.string.settings_automix_title, R.string.settings_transition_automix_detail),
            )) {
                row {
                    ImmersiveChoiceRow(
                        stringResource(title),
                        selected = mode == m,
                        detail = stringResource(detail),
                        onClick = {
                            TransitionPref.set(ctx, m)
                            if (m == TransitionMode.AUTOMIX && !AutoMixIntro.seen) intro = true
                        },
                    )
                }
            }
        }
        if (reason != null) immersiveGroup("automix-now") {
            row { ImmersiveGroupRow(stringResource(reason)) }
        }
        if (mode == TransitionMode.CROSSFADE) {
            immersiveGroup("length", headerRes = R.string.settings_crossfade_length, footerRes = R.string.settings_crossfade_detail) {
                // Any length from 1 to 12 s on a slider (it was four fixed choices).
                row {
                    CrossfadeSlider(
                        Immersive.Accent,
                        Immersive.Text,
                        Immersive.TextSecondary,
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
        if (mode == TransitionMode.AUTOMIX) {
            // AutoMix, in the order its engine decides: how the songs are joined, how long and how far
            // the tempo may move, what Next does, then the musical options, the analysis and what is shown.
            autoMixChoiceGroup(
                key = "automix-style",
                headerRes = R.string.settings_automix_style,
                footerRes = R.string.settings_automix_style_detail,
                labels = listOf(R.string.settings_automix_style_blend, R.string.settings_automix_style_cut, R.string.settings_automix_style_fade),
                selected = AutoMix.style,
                onSelect = AutoMix::changeStyle,
            ) {
                // The data-plan transitions are the blend's own engine: shown only with it.
                if (AutoMix.style == 0) row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_segue),
                        checked = AutoMix.segue,
                        onChecked = AutoMix::changeSegue,
                        detail = stringResource(R.string.settings_automix_segue_detail),
                    )
                }
            }
            autoMixChoiceGroup(
                key = "automix-length",
                headerRes = R.string.settings_automix_length,
                footerRes = R.string.settings_automix_length_detail,
                labels = listOf(R.string.settings_automix_length_short, R.string.settings_automix_length_auto, R.string.settings_automix_length_long),
                selected = AutoMix.mixLength,
                onSelect = AutoMix::changeMixLength,
            ) {
                row {
                    DurationStepper(R.string.settings_automix_duration_min, AutoMix.minDurationSeconds, zero = R.string.settings_automix_duration_auto) { v ->
                        AutoMix.changeDurationBounds(v, if (AutoMix.maxDurationSeconds in 1 until v) v else AutoMix.maxDurationSeconds)
                    }
                }
                row {
                    DurationStepper(R.string.settings_automix_duration_max, AutoMix.maxDurationSeconds, zero = R.string.settings_automix_duration_none) { v ->
                        AutoMix.changeDurationBounds(if (v in 1 until AutoMix.minDurationSeconds) v else AutoMix.minDurationSeconds, v)
                    }
                }
            }
            autoMixChoiceGroup(
                key = "automix-tempo",
                headerRes = R.string.settings_automix_tempo,
                footerRes = R.string.settings_automix_tempo_detail,
                labels = listOf(R.string.settings_automix_tempo_strict, R.string.settings_automix_tempo_normal, R.string.settings_automix_tempo_wide),
                selected = AutoMix.tempoRange,
                onSelect = AutoMix::changeTempoRange,
            )
            autoMixChoiceGroup(
                key = "automix-next",
                headerRes = R.string.settings_automix_on_next,
                footerRes = R.string.settings_automix_on_next_detail,
                labels = listOf(R.string.settings_automix_next_cut, R.string.settings_automix_next_quick, R.string.settings_automix_next_full),
                selected = AutoMix.nextStyle,
                onSelect = AutoMix::changeNextStyle,
            )
            immersiveGroup("automix", headerRes = R.string.settings_automix_options, footerRes = R.string.settings_automix_detail) {
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_harmonic),
                        checked = AutoMix.harmonic,
                        onChecked = AutoMix::changeHarmonic,
                        detail = stringResource(R.string.settings_automix_harmonic_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_eq),
                        checked = AutoMix.djEq,
                        onChecked = AutoMix::changeDjEq,
                        detail = stringResource(R.string.settings_automix_eq_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_album_order),
                        checked = AutoMix.albumOrder,
                        onChecked = AutoMix::changeAlbumOrder,
                        detail = stringResource(R.string.settings_automix_album_order_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_podcasts),
                        checked = AutoMix.mixPodcasts,
                        onChecked = AutoMix::changeMixPodcasts,
                        detail = stringResource(R.string.settings_automix_podcasts_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_orpheon),
                        checked = AutoMix.orpheon,
                        onChecked = AutoMix::changeOrpheon,
                        detail = stringResource(R.string.settings_automix_orpheon_detail),
                    )
                }
                // The session DJ steers the older planner only: the data-plan transitions decide on their own.
                if (!AutoMix.segueActive) row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_session),
                        checked = AutoMix.sessionDj,
                        onChecked = AutoMix::changeSessionDj,
                        detail = stringResource(R.string.settings_automix_session_detail),
                    )
                }
            }
            immersiveGroup("automix-analysis", headerRes = R.string.settings_automix_analysis) {
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_mobile_data),
                        checked = AutoMix.analyzeOnMobileData,
                        onChecked = AutoMix::changeAnalyzeOnMobileData,
                        detail = stringResource(R.string.settings_automix_mobile_data_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_performance),
                        checked = AutoMix.performancePriority,
                        onChecked = AutoMix::changePerformancePriority,
                        detail = stringResource(R.string.settings_automix_performance_detail),
                    )
                }
            }
            immersiveGroup("automix-display", headerRes = R.string.settings_automix_display) {
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_automix_show),
                        checked = AutoMix.showInPlayer,
                        onChecked = AutoMix::changeShowInPlayer,
                        detail = stringResource(R.string.settings_automix_show_detail),
                    )
                }
                if (AutoMix.showInPlayer) listOf(
                    R.string.settings_crossfade_off,
                    R.string.settings_automix_pulse_subtle,
                    R.string.settings_automix_pulse_strong,
                ).forEachIndexed { i, label ->
                    row {
                        ImmersiveChoiceRow(
                            stringResource(R.string.settings_automix_pulse) + " · " + stringResource(label),
                            selected = AutoMix.pulseLevel == i,
                            onClick = { AutoMix.changePulseLevel(i) },
                        )
                    }
                }
            }
            // The analyses kept on the phone: dropped, the songs are analysed again when they play.
            immersiveGroup("automix-cache") {
                row {
                    ImmersiveGroupRow(
                        stringResource(R.string.settings_automix_cache),
                        detail = cacheBytes?.let { stringResource(R.string.settings_automix_cache_detail, Formatter.formatShortFileSize(ctx, it)) },
                        trailing = {
                            val hasCache = (cacheBytes ?: 0L) > 0L
                            TextButton(enabled = hasCache, onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { AutoMix.clearCache() }
                                    cacheRefresh++
                                }
                            }) {
                                Text(
                                    stringResource(R.string.settings_automix_cache_clear),
                                    color = if (hasCache) Immersive.Accent else Immersive.TextSecondary,
                                )
                            }
                        },
                    )
                }
            }
        }
    }
    if (intro) ImmersiveAlertDialog(
        onDismissRequest = { intro = false; AutoMixIntro.markSeen() },
        title = { Text(stringResource(R.string.settings_automix_intro_title), style = Immersive.Headline) },
        text = { Text(stringResource(R.string.settings_automix_intro_text), style = Immersive.Subhead) },
        confirmButton = {
            TextButton(onClick = { intro = false; AutoMixIntro.markSeen() }) {
                Text(stringResource(R.string.settings_automix_intro_ok), color = Immersive.Accent)
            }
        },
    )
}

private fun LazyListScope.autoMixChoiceGroup(
    key: String,
    @StringRes headerRes: Int,
    @StringRes footerRes: Int,
    labels: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
    extra: ImmersiveGroupScope.() -> Unit = {},
) {
    immersiveGroup(key, headerRes = headerRes, footerRes = footerRes) {
        labels.forEachIndexed { i, label ->
            row { ImmersiveChoiceRow(stringResource(label), selected = selected == i, onClick = { onSelect(i) }) }
        }
        extra()
    }
}

/** A whole number of seconds from 0 to 90 with − and +; 0 reads as [zero] ("Automatic", "No limit"). */
@Composable
private fun DurationStepper(title: Int, value: Int, zero: Int, onChange: (Int) -> Unit) {
    val steps = AutoMixDurationSteps
    val at = steps.indexOfFirst { it >= value }.let { if (it < 0) steps.lastIndex else it }
    val label = if (value == 0) stringResource(zero) else stringResource(R.string.settings_automix_seconds, value)
    ImmersiveGroupRow(
        stringResource(title),
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = at > 0, onClick = { onChange(steps[at - 1]) }) { Text("−", style = Immersive.Headline) }
                Text(
                    text = label,
                    style = Immersive.Body.copy(color = Immersive.TextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                TextButton(
                    enabled = at < steps.lastIndex,
                    onClick = { onChange(steps[(if (steps[at] == value) at + 1 else at).coerceAtMost(steps.lastIndex)]) },
                ) { Text("+", style = Immersive.Headline) }
            }
        },
    )
}
