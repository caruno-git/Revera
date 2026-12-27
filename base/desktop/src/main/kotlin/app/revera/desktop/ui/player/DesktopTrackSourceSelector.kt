/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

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
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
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
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.launch

private val SourceMenuShape = RoundedCornerShape(10.dp)
private val SourcePillShape = RoundedCornerShape(6.dp)

@Composable
internal fun DesktopTrackSourceSubmenuItems(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    audioSourceIds: List<String>,
    onSelect: (DesktopTrackSourceOption) -> Unit,
) {
    val palette = LocalReveraPalette.current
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
    for (option in options) {
        val isSelected = normalizeTrackSourceId(option.sourceId) == effectiveSelected
        DropdownMenuItem(
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "  ${option.title}",
                        fontSize = 12.sp,
                        color = if (isSelected) palette.accent else palette.textSecondary,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (option.requiresLibrespotAuth && !option.subtitle.isNullOrBlank()) {
                        Text(
                            text = "  ${option.subtitle}",
                            fontSize = 10.sp,
                            color = palette.textMuted,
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
    val badgeLabel = remember(track, extensions, compactLabel) {
        formatTrackSourceBadgeLabel(track, extensions, compact = compactLabel)
    }
    if (badgeLabel.isBlank()) return

    val openStats = onOpenStats ?: { navigator.toggleRightPanel(DesktopRightPanel.STATS) }
    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()

    var menuExpanded by remember(track.id) { mutableStateOf(false) }
    var switching by remember(track.id) { mutableStateOf(false) }
    val busy = switching || librespotStatus.authorizing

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

    val labelColor = when {
        menuExpanded || statsActive -> palette.accent
        onDarkSurface && hovered -> Color.White
        onDarkSurface -> Color.White.copy(alpha = 0.78f)
        hovered -> palette.textSecondary
        else -> palette.textMuted
    }
    val dotColor = if (onDarkSurface) Color.White.copy(alpha = 0.50f) else palette.textMuted

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (prefixDot) {
            Text(
                text = " · ",
                color = dotColor,
                fontSize = 12.sp,
                maxLines = 1,
            )
        }
        Box {
            val triggerModifier = Modifier
                .hoverable(hoverSource)
                .then(
                    if (pillStyle) {
                        val bg = when {
                            menuExpanded || statsActive -> palette.accent.copy(alpha = 0.16f)
                            onDarkSurface && hovered -> Color.White.copy(alpha = 0.16f)
                            onDarkSurface -> Color.White.copy(alpha = 0.09f)
                            hovered -> palette.surfaceHover
                            else -> Color.White.copy(alpha = 0.07f)
                        }
                        val border = when {
                            menuExpanded || statsActive -> palette.accent.copy(alpha = 0.55f)
                            onDarkSurface -> Color.White.copy(alpha = 0.16f)
                            else -> Color.White.copy(alpha = 0.12f)
                        }
                        Modifier
                            .clip(SourcePillShape)
                            .background(bg)
                            .border(1.dp, border, SourcePillShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    } else {
                        Modifier
                    },
                )
                .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode) {
                    if (canSwitch) {
                        menuExpanded = true
                    } else {
                        openStats()
                    }
                }
                .pointerHoverIcon(PointerIcon.Hand)
                .semantics {
                    contentDescription = if (canSwitch) {
                        "Audio source: $badgeLabel"
                    } else {
                        "${s.t("player.stats")}: $badgeLabel"
                    }
                    selected = menuExpanded || statsActive
                }

            Row(
                modifier = triggerModifier,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = badgeLabel,
                    color = labelColor,
                    fontSize = if (pillStyle) 11.sp else 12.sp,
                    fontWeight = if (pillStyle || menuExpanded || statsActive) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (!pillStyle) {
                        Modifier.widthIn(max = if (compactLabel) 108.dp else 156.dp)
                    } else {
                        Modifier.widthIn(max = 200.dp)
                    },
                )
                if (canSwitch) {
                    Spacer(Modifier.width(2.dp))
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
                            tint = labelColor,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            if (canSwitch) {
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = palette.surfaceRaised,
                    shape = SourceMenuShape,
                    modifier = Modifier.widthIn(min = 236.dp, max = 304.dp),
                ) {
                    options.forEach { option ->
                        val isSelected = normalizeTrackSourceId(option.sourceId) == effectiveOverrideId
                        DropdownMenuItem(
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    Text(
                                        text = option.title,
                                        color = if (isSelected) palette.accent else palette.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = option.subtitle
                                    if (!sub.isNullOrBlank()) {
                                        Text(
                                            text = sub,
                                            color = if (isSelected) palette.accent.copy(alpha = 0.80f) else palette.textMuted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                            trailingIcon = when {
                                isSelected -> {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = palette.accent,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                option.isAuthorizing -> {
                                    {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            color = palette.accent,
                                            strokeWidth = 2.dp,
                                            trackColor = palette.border,
                                            gapSize = 0.dp,
                                        )
                                    }
                                }
                                else -> null
                            },
                            onClick = {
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
                        )
                    }
                    HorizontalDivider(color = palette.border.copy(alpha = 0.6f), thickness = 1.dp)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Audio Stats",
                                color = if (statsActive) palette.accent else palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (statsActive) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = if (statsActive) palette.accent else palette.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            openStats()
                        },
                    )
                }
            }
        }
    }
}
