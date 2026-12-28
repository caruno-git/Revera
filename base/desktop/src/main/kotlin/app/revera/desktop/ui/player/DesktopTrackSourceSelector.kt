/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MenuDefaults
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.launch

private val SourceControlShape = RoundedCornerShape(8.dp)

@Composable
internal fun DesktopTrackSourceSubmenuItems(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    audioSourceIds: List<String>,
    onSelect: (DesktopTrackSourceOption) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val isLight = !palette.isImmersive && palette.surfaceRaised.luminance() > 0.5f
    val authState by services.auth.state.collectAsState()
    val librespotStatus by services.auth.librespotStatus.collectAsState()
    val slimChromiumStatus by services.auth.slimChromiumStatus.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val rawOverride = normalizeTrackSourceId(settings.perTrackSourceOverrides[track.id])
    val options = buildTrackSourceOptions(
        track = track,
        authState = authState,
        librespotStatus = librespotStatus,
        extensions = extensions,
        audioSourceIds = audioSourceIds,
        currentOverrideId = rawOverride,
        slimChromiumStatus = slimChromiumStatus,
        slimChromiumEnabled = settings.slimChromiumSpotifyAudio,
    )
    val effectiveSelected = resolveEffectiveSelectedSourceId(rawOverride, options)
    val itemColors = MenuDefaults.itemColors(textColor = palette.textPrimary, leadingIconColor = palette.textSecondary)
    val authColor = if (isLight) Color(0xFFB45309) else Color(0xFFFBBF24)

    for (option in options) {
        val isSelected = normalizeTrackSourceId(option.sourceId) == effectiveSelected
        DropdownMenuItem(
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "  ${option.title}",
                        fontSize = 12.sp,
                        color = if (isSelected) palette.textPrimary else palette.textSecondary,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (option.requiresLibrespotAuth && !option.subtitle.isNullOrBlank()) {
                        Text(
                            text = "  ${option.subtitle}",
                            fontSize = 10.sp,
                            color = authColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            trailingIcon = if (isSelected) {
                { Icon(Icons.Rounded.Check, null, tint = palette.accent, modifier = Modifier.size(15.dp)) }
            } else null,
            colors = itemColors,
            onClick = { onSelect(option) },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
    }
}

@Composable
internal fun DesktopTrackSourceSelector(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    statsActive: Boolean = false,
    compactLabel: Boolean = false,
    prefixDot: Boolean = false,
    pillStyle: Boolean = false,
    onDarkSurface: Boolean = false,
    onOpenStats: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val authState by services.auth.state.collectAsState()
    val librespotStatus by services.auth.librespotStatus.collectAsState()
    val slimChromiumStatus by services.auth.slimChromiumStatus.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val audioSourceIds = remember(extensions) { services.extensions.audioSourceIds() }

    val canSwitch = canSwitchTrackSource(track)
    val presentation = remember(track, extensions, compactLabel) {
        resolveTrackSourcePillPresentation(
            track = track,
            extensions = extensions,
            compact = compactLabel,
        )
    } ?: return

    val rawOverrideId = normalizeTrackSourceId(settings.perTrackSourceOverrides[track.id])
    val activeSourceName = remember(track, extensions) { resolveActiveSourceShortName(track, extensions) }
    val options = remember(
        track.uri,
        track.id,
        track.localPath,
        track.isLive,
        authState,
        librespotStatus,
        slimChromiumStatus,
        settings.slimChromiumSpotifyAudio,
        extensions,
        audioSourceIds,
        rawOverrideId,
        activeSourceName,
    ) {
        buildTrackSourceOptions(
            track = track,
            authState = authState,
            librespotStatus = librespotStatus,
            extensions = extensions,
            audioSourceIds = audioSourceIds,
            currentOverrideId = rawOverrideId,
            activeSourceName = activeSourceName,
            slimChromiumStatus = slimChromiumStatus,
            slimChromiumEnabled = settings.slimChromiumSpotifyAudio,
        )
    }
    val effectiveOverrideId = resolveEffectiveSelectedSourceId(rawOverrideId, options)

    val openStats = onOpenStats ?: { navigator.toggleRightPanel(DesktopRightPanel.STATS) }
    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    var menuExpanded by remember(track.id) { mutableStateOf(false) }
    var switching by remember(track.id) { mutableStateOf(false) }
    val busy = switching || librespotStatus.authorizing

    val darkChrome = onDarkSurface || palette.isImmersive || palette.surfaceRaised.luminance() <= 0.5f
    val triggerBg = when {
        darkChrome && (menuExpanded || statsActive) -> Color.White.copy(alpha = 0.14f)
        darkChrome && hovered -> Color.White.copy(alpha = 0.11f)
        darkChrome -> Color.White.copy(alpha = 0.06f)
        menuExpanded || statsActive -> Color.Black.copy(alpha = 0.12f)
        hovered -> Color.Black.copy(alpha = 0.09f)
        else -> Color.Black.copy(alpha = 0.05f)
    }
    val primaryTextColor = if (onDarkSurface || palette.isImmersive) Color.White else palette.textPrimary
    val qualityTextColor = if (onDarkSurface || palette.isImmersive) Color.White.copy(alpha = 0.68f) else palette.textSecondary
    val chevronColor = when {
        menuExpanded || statsActive -> primaryTextColor
        hovered -> primaryTextColor
        else -> qualityTextColor
    }
    val chevronRotation by animateFloatAsState(
        targetValue = if (menuExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 160, easing = ReveraEaseOut),
        label = "sourceSelectorChevron",
    )

    val horizontalPad = if (pillStyle) 9.dp else if (compactLabel) 7.dp else 8.dp
    val verticalPad = if (pillStyle) 4.dp else 3.dp
    val textSize = if (compactLabel) 11.sp else 11.5.sp

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (prefixDot) {
            Text(
                text = " · ",
                color = if (onDarkSurface) Color.White.copy(alpha = 0.45f) else palette.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
        Box {
            Row(
                modifier = Modifier
                    .clip(SourceControlShape)
                    .background(triggerBg)
                    .then(if (showFocus) Modifier.border(2.dp, palette.accent, SourceControlShape) else Modifier)
                    .onFocusChanged { focused = it.isFocused }
                    .hoverable(hoverSource)
                    .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode) {
                        if (canSwitch) menuExpanded = true else openStats()
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics {
                        role = Role.Button
                        contentDescription = if (canSwitch) {
                            "Audio source: ${presentation.accessibilityLabel}"
                        } else {
                            "${s.t("player.stats")}: ${presentation.accessibilityLabel}"
                        }
                        selected = menuExpanded || statsActive
                    }
                    .padding(horizontal = horizontalPad, vertical = verticalPad),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = presentation.sourceName,
                    color = primaryTextColor,
                    fontSize = textSize,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = if (compactLabel) 96.dp else 132.dp),
                )
                val tag = presentation.qualityTag
                if (!tag.isNullOrBlank()) {
                    Text(
                        text = " · $tag",
                        color = qualityTextColor,
                        style = LocalTextStyle.current.copy(
                            fontSize = textSize,
                            fontWeight = FontWeight.Normal,
                            fontFeatureSettings = DesktopTabularNumsFeature,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (canSwitch) {
                    Spacer(Modifier.width(4.dp))
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(11.dp),
                            color = palette.accent,
                            strokeWidth = 1.5.dp,
                            trackColor = palette.border,
                            gapSize = 0.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = chevronColor,
                            modifier = Modifier
                                .size(12.dp)
                                .graphicsLayer { rotationZ = chevronRotation },
                        )
                    }
                }
            }

            if (canSwitch) {
                DesktopTrackSourceDropdownMenu(
                    expanded = menuExpanded,
                    options = options,
                    effectiveOverrideId = effectiveOverrideId,
                    statsActive = statsActive,
                    onDismiss = { menuExpanded = false },
                    onSelectOption = { option ->
                        menuExpanded = false
                        scope.launch {
                            switching = true
                            try {
                                executeTrackSourceSelection(track, option, services, navigator)
                            } finally {
                                switching = false
                            }
                        }
                    },
                    onOpenStats = {
                        menuExpanded = false
                        openStats()
                    },
                )
            }
        }
    }
}
