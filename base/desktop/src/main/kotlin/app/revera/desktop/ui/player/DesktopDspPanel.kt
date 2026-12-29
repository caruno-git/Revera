/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.audio.DesktopEqBands
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopEqPreset
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun DesktopDspPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val dsp by services.playback.dsp.collectAsState()
    val playbackSlice by remember(services.playback) {
        services.playback.playback
            .map { it.currentTrack to it.stats.dspBypassActive }
            .distinctUntilChanged()
    }.collectAsState(initial = services.playback.playback.value.let { it.currentTrack to it.stats.dspBypassActive })
    val sleepTimerRemainingMs by services.playback.sleepTimerRemainingMs.collectAsState()
    val sleepTimerEndOfTrack by services.playback.sleepTimerEndOfTrack.collectAsState()
    val abLoop by services.playback.abLoop.collectAsState()
    val scrollState = rememberScrollState()

    var advancedExpanded by remember { mutableStateOf(false) }
    var autoEqBrowserExpanded by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }

    val updateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit = { transform ->
        scope.launch { services.playback.updateDsp(transform) }
    }
    val applyAutoEqProfile: (DesktopAutoEqProfile) -> Unit = { profile ->
        updateDsp { cur ->
            cur.copy(
                eqEnabled = true,
                eqPreset = DesktopEqPreset.CUSTOM,
                bandGainsDb = profile.gainsDb.take(DesktopEqBands.COUNT).let { list ->
                    if (list.size == DesktopEqBands.COUNT) {
                        list
                    } else {
                        List(DesktopEqBands.COUNT) { list.getOrElse(it) { 0f } }
                    }
                },
                preampDb = profile.preampDb.coerceIn(DesktopEqBands.PREAMP_MIN_DB, DesktopEqBands.PREAMP_MAX_DB),
                fixedBands = profile.fixedBands,
                autoEqName = profile.name,
                autoEqEnabled = true,
            )
        }
    }

    val bypassActive = playbackSlice.second
    val advancedBadge = when {
        bypassActive || dsp.bitPerfectBypass -> "Bit-Perfect"
        dsp.autoEqEnabled -> "AutoEQ"
        abs(dsp.preampDb) > 0.05f -> if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u043D\u043E" else "Active"
        else -> null
    }
    val animMs = if (palette.liteGpuMode) 0 else 180

    Column(modifier = modifier.fillMaxSize().background(Color.Transparent)) {
        DesktopDrawerHeader(
            title = if (s.isRussian) "\u0417\u0432\u0443\u043A \u0438 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440" else "Audio & Sound",
            subtitle = null,
            showCloseButton = false,
            actions = {
                DspHeaderResetButton(
                    label = s.t("common.reset"),
                    onClick = { updateDsp { DesktopDspConfig() } },
                )
                if (showCloseButton) {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.Close,
                        contentDescription = s.t("panel.close"),
                        onClick = { navigator.closeRightPanel() },
                        size = 34.dp,
                        iconSize = 18.dp,
                    )
                }
            },
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 1 & 2. Sound Presets + 10-Band Equalizer
                DesktopSoundPresetsAndEqSection(
                    dsp = dsp,
                    onUpdateDsp = updateDsp,
                )

                DspHairline()

                // 3. Sleep Timer
                DesktopSleepTimerCard(
                    remainingMs = sleepTimerRemainingMs,
                    endOfTrack = sleepTimerEndOfTrack,
                    onSelectMinutes = { minutes -> scope.launch { services.playback.setSleepTimerMinutes(minutes) } },
                    onToggleEndOfTrack = { enabled -> scope.launch { services.playback.setSleepTimerEndOfTrack(enabled) } },
                )

                DspHairline()

                // 4. Listening Comfort (Crossfade, AutoMix, Consistent Volume)
                DesktopListeningComfortSection(dsp = dsp, onUpdateDsp = updateDsp)

                DspHairline()

                // 5. Sound Space & Tempo (Spatial, Room Acoustics, Speed/Pitch/Tape/Slowed, A-B Loop)
                DesktopSpatialReverbSection(dsp = dsp, onUpdateDsp = updateDsp)

                DesktopSpeedPitchSection(dsp = dsp, onUpdateDsp = updateDsp)

                DesktopAbLoopCard(
                    abLoop = abLoop,
                    hasTrack = playbackSlice.first != null,
                    onSetA = { services.playback.setAbLoopPointA() },
                    onSetB = { services.playback.setAbLoopPointB() },
                    onClear = { services.playback.clearAbLoop() },
                )

                val activeTrack = playbackSlice.first
                if (activeTrack != null && canSwitchTrackSource(activeTrack)) {
                    DspActiveTrackSourceSection(
                        track = activeTrack,
                        services = services,
                        navigator = navigator,
                    )
                }

                DspHairline()

                // 6. Collapsible Advanced · Audio Engine accordion (Bit-Perfect, Preamp, AutoEQ & Import)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DspAdvancedAccordionHeader(
                        title = if (s.isRussian) "\u0414\u043E\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C\u043D\u043E · \u0417\u0432\u0443\u043A\u043E\u0432\u043E\u0439 \u0434\u0432\u0438\u0436\u043E\u043A" else "Advanced · Audio Engine",
                        badge = advancedBadge,
                        expanded = advancedExpanded,
                        onToggle = { advancedExpanded = !advancedExpanded },
                    )
                    val advEnter = if (palette.liteGpuMode) EnterTransition.None else expandVertically(tween(animMs, easing = ReveraEaseOut)) + fadeIn(tween(150, easing = ReveraEaseOut))
                    val advExit = if (palette.liteGpuMode) ExitTransition.None else shrinkVertically(tween(130, easing = ReveraStandardEasing)) + fadeOut(tween(100, easing = ReveraStandardEasing))
                    AnimatedVisibility(visible = advancedExpanded, enter = advEnter, exit = advExit) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            DspBypassSection(
                                dsp = dsp,
                                bypassActive = bypassActive,
                                onToggleBypass = { enabled -> updateDsp { it.copy(bitPerfectBypass = enabled) } },
                            )
                            DspHairline()
                            DesktopAutoEqAdvancedSection(
                                services = services,
                                dsp = dsp,
                                browserExpanded = autoEqBrowserExpanded,
                                onToggleBrowser = { autoEqBrowserExpanded = !autoEqBrowserExpanded },
                                onOpenImport = { showImportDialog = true },
                                onUpdateDsp = updateDsp,
                                onSelectAutoEq = { profile ->
                                    applyAutoEqProfile(profile)
                                    autoEqBrowserExpanded = false
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
            }

            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                style = desktopScrollbarStyle(palette),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 2.dp),
            )
        }
    }

    if (showImportDialog) {
        DesktopGraphicEqImportDialog(
            services = services,
            onDismiss = { showImportDialog = false },
            onImport = applyAutoEqProfile,
        )
    }
}

@Composable
private fun DspAdvancedAccordionHeader(
    title: String,
    badge: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 160, easing = ReveraEaseOut),
        label = "dspAdvancedChevron",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(DspControlShape)
            .background(if (hovered) dspTonalHoverFill(palette) else dspBayFill(palette))
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(interactionSource = interactionSource)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource, indication = null, role = Role.Button, onClick = onToggle)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Tune,
            contentDescription = null,
            tint = if (badge != null) palette.accent else palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!badge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(DspSegmentInnerShape)
                    .background(palette.accent.copy(alpha = 0.18f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badge,
                    color = palette.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = palette.textSecondary,
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer { rotationZ = chevronRotation },
        )
    }
}

@Composable
private fun DspBypassSection(
    dsp: DesktopDspConfig,
    bypassActive: Boolean,
    onToggleBypass: (Boolean) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val description = when {
        bypassActive -> if (s.isRussian) {
            "\u0417\u0432\u0443\u043A \u043F\u0435\u0440\u0435\u0434\u0430\u0451\u0442\u0441\u044F \u043D\u0430\u043F\u0440\u044F\u043C\u0443\u044E \u0431\u0435\u0437 \u0434\u043E\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C\u043D\u043E\u0439 \u043E\u0431\u0440\u0430\u0431\u043E\u0442\u043A\u0438."
        } else {
            "Audio is sent directly to output without extra processing."
        }
        dsp.bitPerfectBypass && !dsp.isBypassEligible -> if (s.isRussian) {
            "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0441\u044F \u0430\u0432\u0442\u043E\u043C\u0430\u0442\u0438\u0447\u0435\u0441\u043A\u0438, \u043A\u043E\u0433\u0434\u0430 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440, \u044D\u0444\u0444\u0435\u043A\u0442\u044B \u0438 \u0441\u043A\u043E\u0440\u043E\u0441\u0442\u044C \u0431\u0443\u0434\u0443\u0442 \u0441\u0431\u0440\u043E\u0448\u0435\u043D\u044B."
        } else {
            "Activates automatically once equalizer, effects, and tempo are flat."
        }
        else -> if (s.isRussian) {
            "\u041F\u0435\u0440\u0435\u0434\u0430\u0451\u0442 \u0438\u0441\u0445\u043E\u0434\u043D\u044B\u0439 \u0441\u0438\u0433\u043D\u0430\u043B \u0431\u0435\u0437 \u043E\u0431\u0440\u0430\u0431\u043E\u0442\u043A\u0438, \u043A\u043E\u0433\u0434\u0430 \u0432\u0441\u0435 \u044D\u0444\u0444\u0435\u043A\u0442\u044B \u0432\u044B\u043A\u043B\u044E\u0447\u0435\u043D\u044B."
        } else {
            "Sends audio straight to output untouched whenever sound effects are off."
        }
    }

    DspToggleRow(
        title = if (s.isRussian) "\u041F\u0440\u044F\u043C\u043E\u0439 \u0432\u044B\u0432\u043E\u0434 (Bit-Perfect)" else "Bit-Perfect Bypass",
        subtitle = description,
        statusText = if (bypassActive) {
            if (s.isRussian) "\u041D\u0430\u043F\u0440\u044F\u043C\u0443\u044E" else "Direct"
        } else if (s.isRussian) {
            "\u041E\u0431\u0440\u0430\u0431\u043E\u0442\u043A\u0430"
        } else {
            "Active"
        },
        statusColor = if (bypassActive) palette.accent else palette.textSecondary,
        checked = dsp.bitPerfectBypass,
        onCheckedChange = onToggleBypass,
    )
}

@Composable
private fun DspHeaderResetButton(
    label: String,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(DspControlShape)
            .background(if (hovered) dspTonalHoverFill(palette) else Color.Transparent)
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(interactionSource = interactionSource)
            .hoverable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.RestartAlt,
            contentDescription = null,
            tint = if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = label,
            color = if (hovered) palette.textPrimary else palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DspResettableSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    defaultValue: Float,
    onValueChange: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val clampedDefault = defaultValue.coerceIn(valueRange.start, valueRange.endInclusive)
    val fraction = ((clamped - valueRange.start) / span).coerceIn(0f, 1f)
    val isModified = enabled && abs(clamped - clampedDefault) > 0.005f
    val resetTooltip = if (s.isRussian) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C: $label" else "Reset $label"

    val sliderFocusSource = remember { MutableInteractionSource() }
    val sliderFocused by sliderFocusSource.collectIsFocusedAsState()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                color = if (enabled) palette.textSecondary else palette.textMuted.copy(alpha = 0.65f),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (isModified) {
                    val resetSource = remember { MutableInteractionSource() }
                    val resetHovered by resetSource.collectIsHoveredAsState()
                    val resetFocused by resetSource.collectIsFocusedAsState()
                    TooltipArea(
                        tooltip = {
                            Surface(
                                color = palette.surfaceRaised,
                                shape = DspControlShape,
                                shadowElevation = if (palette.liteGpuMode) 0.dp else 4.dp,
                            ) {
                                Text(
                                    text = resetTooltip,
                                    color = palette.textPrimary,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        },
                        delayMillis = 350,
                        tooltipPlacement = TooltipPlacement.ComponentRect(
                            anchor = Alignment.TopCenter,
                            alignment = Alignment.TopCenter,
                            offset = DpOffset(0.dp, (-4).dp),
                        ),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(DspSegmentInnerShape)
                                .background(if (resetHovered) dspTonalHoverFill(palette) else Color.Transparent)
                                .dspFocusRing(resetFocused, DspSegmentInnerShape, dspFocusRingColor(palette))
                                .focusable(interactionSource = resetSource)
                                .hoverable(resetSource)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .semantics { contentDescription = resetTooltip }
                                .clickable(resetSource, indication = null, role = Role.Button, onClick = onReset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = null,
                                tint = if (resetHovered) palette.textPrimary else palette.textSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
                Text(
                    text = valueText,
                    color = if (enabled) palette.textPrimary else palette.textMuted.copy(alpha = 0.65f),
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = DesktopTabularNumsFeature,
                    ),
                    modifier = Modifier
                        .then(if (isModified) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                        .pointerInput(enabled, isModified) {
                            if (!enabled) return@pointerInput
                            detectTapGestures(onDoubleTap = { onReset() })
                        },
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(DspControlShape)
                .dspFocusRing(sliderFocused, DspControlShape, dspFocusRingColor(palette))
                .focusable(enabled = enabled, interactionSource = sliderFocusSource)
                .semantics { contentDescription = "$label: $valueText" }
                .onPreviewKeyEvent { event ->
                    if (!enabled || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val stepDelta = if (steps > 0) span / (steps + 1) else span * 0.05f
                    when (event.key) {
                        Key.DirectionLeft, Key.DirectionDown -> {
                            onValueChange((clamped - stepDelta).coerceIn(valueRange.start, valueRange.endInclusive))
                            true
                        }
                        Key.DirectionRight, Key.DirectionUp -> {
                            onValueChange((clamped + stepDelta).coerceIn(valueRange.start, valueRange.endInclusive))
                            true
                        }
                        Key.Zero, Key.NumPad0 -> {
                            onReset()
                            true
                        }
                        else -> false
                    }
                },
        ) {
            DesktopThinSlider(
                value = fraction,
                onValueChange = { raw ->
                    val clampedFraction = raw.coerceIn(0f, 1f)
                    val snappedFraction = if (steps > 0) {
                        val segments = steps + 1
                        ((clampedFraction * segments).roundToInt().toFloat() / segments).coerceIn(0f, 1f)
                    } else {
                        clampedFraction
                    }
                    onValueChange((valueRange.start + snappedFraction * span).coerceIn(valueRange.start, valueRange.endInclusive))
                },
                enabled = enabled,
                idleHeight = 4.dp,
                activeHeight = 6.dp,
                activeColor = if (!enabled) palette.textMuted.copy(alpha = 0.35f) else palette.accent,
                inactiveColor = Color.White.copy(alpha = if (enabled) 0.16f else 0.07f),
                showThumbOnHover = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
