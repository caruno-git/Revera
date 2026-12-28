/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAbLoopState
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.LocalDesktopKeyboardNavActive
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val SleepTimerFirstRow = listOf(5, 15, 30)
private val SleepTimerSecondRow = listOf(45, 60)

internal val DspControlShape = RoundedCornerShape(8.dp)
internal val DspSegmentInnerShape = RoundedCornerShape(7.dp)
internal val DspBayShape = RoundedCornerShape(12.dp)
internal val DspInputShape = RoundedCornerShape(10.dp)
internal val DspMenuShape = RoundedCornerShape(10.dp)

internal fun dspTonalFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color.White.copy(alpha = 0.07f)
    else -> palette.surfaceRaised
}

internal fun dspTonalHoverFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color.White.copy(alpha = 0.13f)
    else -> palette.surfaceHover
}

internal fun dspBayFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color.Black.copy(alpha = 0.28f)
    else -> palette.surface
}

internal fun dspActiveSegmentFill(palette: DesktopUiPalette): Color =
    palette.accent.copy(alpha = if (palette.isImmersive) 0.24f else 0.20f)

internal fun dspFocusRingColor(palette: DesktopUiPalette): Color = palette.accent

internal fun Modifier.dspFocusRing(focused: Boolean, shape: Shape, color: Color): Modifier = composed {
    if (focused && LocalDesktopKeyboardNavActive.current) border(2.dp, color, shape) else this
}

@Composable
internal fun DspActiveTrackSourceSection(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    if (!canSwitchTrackSource(track)) return
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(DspControlShape)
            .background(dspBayFill(palette))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = if (s.isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A \u0430\u0443\u0434\u0438\u043E" else "Audio source",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.title,
                color = palette.textMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DesktopTrackSourceSelector(
            track = track,
            services = services,
            navigator = navigator,
            pillStyle = true,
        )
    }
}

@Composable
internal fun DspHairline(modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    HorizontalDivider(color = palette.separator, thickness = 1.dp, modifier = modifier.fillMaxWidth())
}

@Composable
internal fun DspCompactSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val trackShape = RoundedCornerShape(11.dp)
    val thumbOffsetTarget = if (checked) 16.dp else 0.dp
    val thumbOffset = if (palette.liteGpuMode) {
        thumbOffsetTarget
    } else {
        animateDpAsState(
            targetValue = thumbOffsetTarget,
            animationSpec = tween(durationMillis = 150, easing = ReveraEaseOut),
            label = "dspSwitchThumb",
        ).value
    }

    val trackColor = when {
        !enabled -> Color.White.copy(alpha = 0.06f)
        checked -> palette.accent
        hovered -> Color.White.copy(alpha = 0.22f)
        else -> Color.White.copy(alpha = 0.14f)
    }
    val thumbColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.45f)
        checked -> palette.onAccent
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }

    Box(
        modifier = modifier
            .size(width = 38.dp, height = 22.dp)
            .clip(trackShape)
            .background(trackColor)
            .dspFocusRing(focused, trackShape, dspFocusRingColor(palette))
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .semantics {
                this.contentDescription = contentDescription
                this.stateDescription = if (checked) {
                    if (s.isRussian) "\u0412\u043A\u043B\u044E\u0447\u0435\u043D\u043E" else "On"
                } else {
                    if (s.isRussian) "\u0412\u044B\u043A\u043B\u044E\u0447\u0435\u043D\u043E" else "Off"
                }
            }
            .clickable(interactionSource, indication = null, enabled = enabled, role = Role.Switch) {
                onCheckedChange(!checked)
            }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

@Composable
internal fun DspToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    statusText: String? = null,
    statusColor: Color? = null,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                color = if (enabled) palette.textPrimary else palette.textMuted,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!statusText.isNullOrBlank()) {
                Text(
                    text = statusText,
                    color = statusColor ?: palette.textSecondary,
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = DesktopTabularNumsFeature,
                    ),
                    maxLines = 1,
                )
            }
            DspCompactSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                contentDescription = title,
                enabled = enabled,
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Text(text = subtitle, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
internal fun DesktopSleepTimerCard(
    remainingMs: Long?,
    endOfTrack: Boolean,
    onSelectMinutes: (Int?) -> Unit,
    onToggleEndOfTrack: (Boolean) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val offLabel = s.t("settings.off", default = if (s.isRussian) "\u0412\u044B\u043A\u043B" else "Off")
    val endLabel = if (s.isRussian) "\u041A\u043E\u043D\u0435\u0446 \u0442\u0440\u0435\u043A\u0430" else "End of track"
    val active = remainingMs != null || endOfTrack
    val statusText = when {
        remainingMs != null -> formatDurationMs(remainingMs)
        endOfTrack -> endLabel
        else -> offLabel
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Bedtime,
                    contentDescription = null,
                    tint = if (active) palette.accent else palette.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (s.isRussian) "\u0422\u0430\u0439\u043C\u0435\u0440 \u0441\u043D\u0430" else "Sleep Timer",
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = statusText,
                color = if (active) palette.accent else palette.textSecondary,
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DspSegmentOption(
                    label = offLabel,
                    selected = !active,
                    onClick = {
                        onToggleEndOfTrack(false)
                        onSelectMinutes(null)
                    },
                    modifier = Modifier.weight(1f),
                )
                SleepTimerFirstRow.forEach { minutes ->
                    val isSelected = remainingMs != null && !endOfTrack &&
                        ((remainingMs + 59_999L) / 60_000L).toInt() == minutes
                    DspSegmentOption(
                        label = if (s.isRussian) "$minutes \u043C\u0438\u043D" else "${minutes}m",
                        selected = isSelected,
                        onClick = { onSelectMinutes(minutes) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SleepTimerSecondRow.forEach { minutes ->
                    val isSelected = remainingMs != null && !endOfTrack &&
                        ((remainingMs + 59_999L) / 60_000L).toInt() == minutes
                    DspSegmentOption(
                        label = if (s.isRussian) "$minutes \u043C\u0438\u043D" else "${minutes}m",
                        selected = isSelected,
                        onClick = { onSelectMinutes(minutes) },
                        modifier = Modifier.weight(1f),
                    )
                }
                DspSegmentOption(
                    label = endLabel,
                    selected = endOfTrack,
                    onClick = { onToggleEndOfTrack(!endOfTrack) },
                    modifier = Modifier.weight(1.75f),
                )
            }
        }
    }
}

@Composable
internal fun DesktopAbLoopCard(
    abLoop: DesktopAbLoopState,
    hasTrack: Boolean,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onClear: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val offLabel = s.t("settings.off", default = if (s.isRussian) "\u0412\u044B\u043A\u043B" else "Off")
    val pointA = abLoop.pointAMs
    val pointB = abLoop.pointBMs
    val statusText = when {
        pointA != null && pointB != null -> "${formatDurationMs(pointA)} - ${formatDurationMs(pointB)}"
        pointA != null -> "A ${formatDurationMs(pointA)} - --:--"
        pointB != null -> "--:-- - B ${formatDurationMs(pointB)}"
        else -> offLabel
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Loop,
                    contentDescription = null,
                    tint = if (abLoop.active) palette.accent else palette.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (s.isRussian) "\u041F\u043E\u0432\u0442\u043E\u0440 \u0444\u0440\u0430\u0433\u043C\u0435\u043D\u0442\u0430 A-B" else "A-B Loop",
                    color = palette.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = statusText,
                color = if (abLoop.active) palette.accent else palette.textSecondary,
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = if (abLoop.active) FontWeight.SemiBold else FontWeight.Medium,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DspTonalSegmentButton(
                label = if (pointA != null) {
                    "A ${formatDurationMs(pointA)}"
                } else if (s.isRussian) {
                    "\u0422\u043E\u0447\u043A\u0430 A"
                } else {
                    "Set A"
                },
                active = pointA != null,
                accentActive = false,
                enabled = hasTrack,
                onClick = onSetA,
                modifier = Modifier.weight(1f),
            )
            DspTonalSegmentButton(
                label = if (pointB != null) {
                    "B ${formatDurationMs(pointB)}"
                } else if (s.isRussian) {
                    "\u0422\u043E\u0447\u043A\u0430 B"
                } else {
                    "Set B"
                },
                active = pointB != null,
                accentActive = abLoop.active,
                enabled = hasTrack,
                onClick = onSetB,
                modifier = Modifier.weight(1f),
            )
            DspTonalSegmentButton(
                label = s.t("panel.queue_clear"),
                active = false,
                accentActive = false,
                enabled = pointA != null || pointB != null,
                onClick = onClear,
                modifier = Modifier.weight(0.8f),
            )
        }
    }
}

@Composable
private fun DspSegmentOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val bg = when {
        selected -> dspActiveSegmentFill(palette)
        hovered -> dspTonalHoverFill(palette)
        else -> dspTonalFill(palette)
    }
    val textColor = when {
        selected -> palette.textPrimary
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(DspSegmentInnerShape)
            .background(bg)
            .then(if (selected) Modifier.border(1.dp, palette.accent.copy(alpha = 0.55f), DspSegmentInnerShape) else Modifier)
            .dspFocusRing(focused, DspSegmentInnerShape, dspFocusRingColor(palette))
            .focusable(interactionSource = interactionSource)
            .hoverable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics { this.selected = selected }
            .clickable(interactionSource, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFeatureSettings = DesktopTabularNumsFeature,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DspTonalSegmentButton(
    label: String,
    active: Boolean,
    accentActive: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val bg = when {
        !enabled -> dspTonalFill(palette).copy(alpha = 0.5f)
        accentActive -> palette.accent.copy(alpha = if (hovered) 0.30f else 0.22f)
        active -> dspActiveSegmentFill(palette)
        hovered -> dspTonalHoverFill(palette)
        else -> dspTonalFill(palette)
    }
    val textColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.55f)
        accentActive || active -> Color.White
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(DspControlShape)
            .background(bg)
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(interactionSource, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = if (active || accentActive) FontWeight.SemiBold else FontWeight.Medium,
                fontFeatureSettings = DesktopTabularNumsFeature,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
