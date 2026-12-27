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
import androidx.compose.runtime.Immutable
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
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.DesktopLosslessAudioResolver
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

private val SourceMenuShape = RoundedCornerShape(10.dp)
private val SourcePillShape = RoundedCornerShape(6.dp)

@Immutable
internal data class DesktopTrackSourceOption(
    val sourceId: String?,
    val title: String,
    val subtitle: String? = null,
    val requiresLibrespotAuth: Boolean = false,
    val isAuthorizing: Boolean = false,
)

internal fun canSwitchTrackSource(track: DesktopAudioTrack): Boolean =
    track.localPath.isNullOrBlank() && !track.isLive

internal fun normalizeTrackSourceId(sourceId: String?): String? =
    sourceId?.trim()?.takeIf { it.isNotEmpty() }

internal fun resolveActiveSourceShortName(
    track: DesktopAudioTrack,
    extensions: List<DesktopExtensionRecord>,
): String? {
    val extId = track.sourceExtensionId?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        extId == DesktopLibrespotService.PROVIDER_ID ||
            track.streamUrl?.startsWith(DesktopLibrespotService.URI_SCHEME) == true -> "Spotify Direct"
        extId == DesktopLosslessAudioResolver.PROVIDER_ID -> "Hi-Fi Lossless"
        extId == DesktopSoundCloudAudioFallback.PROVIDER_ID -> "SoundCloud"
        extId == DesktopBuiltinAudioResolver.PROVIDER_ID -> "YT Music"
        extId != null -> extensions.firstOrNull { it.id == extId }?.name?.takeIf { it.isNotBlank() } ?: extId
        else -> null
    }
}

internal fun formatTrackSourceBadgeLabel(
    track: DesktopAudioTrack,
    extensions: List<DesktopExtensionRecord>,
    compact: Boolean = false,
): String {
    if (track.isLive) return "LIVE"
    if (!track.localPath.isNullOrBlank()) return track.qualityBadge()

    val extId = track.sourceExtensionId?.trim()?.takeIf { it.isNotEmpty() }
    val codecUpper = track.codec?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    if (extId == DesktopLibrespotService.PROVIDER_ID ||
        track.streamUrl?.startsWith(DesktopLibrespotService.URI_SCHEME) == true
    ) {
        if (compact) return "Spotify"
        val kbps = track.bitrateKbps?.takeIf { it > 0 }
        return if (kbps != null) "Spotify $kbps kbps" else "Spotify"
    }

    if (extId == DesktopLosslessAudioResolver.PROVIDER_ID) {
        if (compact) return "Hi-Fi"
        val depthPrefix = track.bitDepth?.takeIf { it > 16 }?.let { "$it-bit " }.orEmpty()
        return if (codecUpper != null) "Hi-Fi · $depthPrefix$codecUpper" else "Hi-Fi"
    }

    if (extId == DesktopSoundCloudAudioFallback.PROVIDER_ID) {
        return if (compact || codecUpper == null) "SoundCloud" else "SoundCloud · $codecUpper"
    }

    if (extId == DesktopBuiltinAudioResolver.PROVIDER_ID) {
        return if (compact || codecUpper == null) "YT Music" else "YT Music · $codecUpper"
    }

    if (extId != null) {
        val extName = extensions.firstOrNull { it.id == extId }?.name?.takeIf { it.isNotBlank() }
            ?: extId.substringAfterLast('.').replaceFirstChar { it.titlecase(Locale.ROOT) }
        if (compact || codecUpper == null) return extName
        return "$extName · $codecUpper"
    }

    return track.qualityBadge()
}

internal fun buildTrackSourceOptions(
    track: DesktopAudioTrack,
    authState: DesktopAuthState,
    librespotStatus: DesktopLibrespotStatus,
    extensions: List<DesktopExtensionRecord>,
    audioSourceIds: List<String>,
    currentOverrideId: String? = null,
    activeSourceName: String? = null,
): List<DesktopTrackSourceOption> {
    if (!canSwitchTrackSource(track)) return emptyList()

    val options = ArrayList<DesktopTrackSourceOption>(audioSourceIds.size + 3)
    val autoSubtitle = if (currentOverrideId == null && !activeSourceName.isNullOrBlank()) {
        "Smart Cascade · Using $activeSourceName"
    } else {
        "Lossless → SoundCloud → YT Music"
    }
    options += DesktopTrackSourceOption(
        sourceId = null,
        title = "Auto (Best)",
        subtitle = autoSubtitle,
    )

    val hasSpotifyPremium = (authState as? DesktopAuthState.Connected)?.isPremium == true ||
        librespotStatus.isPremiumReady
    val isSpotifyTrack = track.uri.startsWith("spotify:track:")
    if (hasSpotifyPremium && isSpotifyTrack && (librespotStatus.isPremiumReady || librespotStatus.nativeAvailable)) {
        val subtitle = when {
            librespotStatus.isPremiumReady -> "Direct Spotify CDN · 320 kbps"
            librespotStatus.authorizing -> "Authorizing in browser…"
            else -> "Click to authorize 320 kbps"
        }
        options += DesktopTrackSourceOption(
            sourceId = DesktopLibrespotService.PROVIDER_ID,
            title = "Spotify Direct (320 kbps)",
            subtitle = subtitle,
            requiresLibrespotAuth = !librespotStatus.isPremiumReady,
            isAuthorizing = librespotStatus.authorizing,
        )
    }

    val enabledById = extensions.filter { it.enabled }.associateBy { it.id }
    val seenIds = HashSet<String>()
    for (id in audioSourceIds) {
        if (!seenIds.add(id)) continue
        val ext = enabledById[id] ?: continue
        val extSubtitle = ext.author.takeIf { it.isNotBlank() }?.let { "Extension · $it" } ?: "Audio extension"
        options += DesktopTrackSourceOption(
            sourceId = ext.id,
            title = ext.name.ifBlank { ext.id },
            subtitle = extSubtitle,
        )
    }

    options += DesktopTrackSourceOption(
        sourceId = DesktopLosslessAudioResolver.PROVIDER_ID,
        title = "Hi-Fi Lossless (FLAC)",
        subtitle = "ISRC studio FLAC / 320 kbps",
    )
    options += DesktopTrackSourceOption(
        sourceId = DesktopSoundCloudAudioFallback.PROVIDER_ID,
        title = "SoundCloud",
        subtitle = "Underground & original uploads",
    )
    options += DesktopTrackSourceOption(
        sourceId = DesktopBuiltinAudioResolver.PROVIDER_ID,
        title = "YouTube Music (Songs)",
        subtitle = "Art Track fallback · strict duration",
    )
    return options
}

internal fun buildTrackSourceOptionsSnapshot(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    audioSourceIds: List<String>,
): List<DesktopTrackSourceOption> = buildTrackSourceOptions(
    track = track,
    authState = services.auth.state.value,
    librespotStatus = services.auth.librespotStatus.value,
    extensions = services.extensions.extensions.value,
    audioSourceIds = audioSourceIds,
    currentOverrideId = normalizeTrackSourceId(services.settings.current().perTrackSourceOverrides[track.id]),
)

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
    val extensions by services.extensions.extensions.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val currentOverride = normalizeTrackSourceId(settings.perTrackSourceOverrides[track.id])
    val options = buildTrackSourceOptions(
        track = track,
        authState = authState,
        librespotStatus = librespotStatus,
        extensions = extensions,
        audioSourceIds = audioSourceIds,
        currentOverrideId = currentOverride,
    )
    val itemColors = MenuDefaults.itemColors(textColor = palette.textPrimary, leadingIconColor = palette.textSecondary)
    for (option in options) {
        val isSelected = normalizeTrackSourceId(option.sourceId) == currentOverride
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

internal suspend fun executeTrackSourceSelection(
    track: DesktopAudioTrack,
    option: DesktopTrackSourceOption,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    try {
        if (option.requiresLibrespotAuth) {
            val res = services.auth.authorizeLibrespot()
            if (res.isPremiumReady) {
                navigator.showStatus("Direct Spotify 320 kbps linked")
                services.playback.playWithSource(track, DesktopLibrespotService.PROVIDER_ID)
            } else if (res.connected && !res.premium) {
                navigator.showStatus("Free account detected — using built-in engine")
            } else {
                res.lastError?.takeIf { it.isNotBlank() }?.let(navigator::showStatus)
            }
            return
        }
        services.playback.playWithSource(track, option.sourceId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        navigator.showStatus(e.message?.takeIf { it.isNotBlank() } ?: "Failed to switch audio source")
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

    val currentOverrideId = normalizeTrackSourceId(settings.perTrackSourceOverrides[track.id])
    val activeSourceName = remember(track, extensions) { resolveActiveSourceShortName(track, extensions) }
    val options = remember(
        track.uri,
        track.id,
        track.localPath,
        track.isLive,
        authState,
        librespotStatus,
        extensions,
        audioSourceIds,
        currentOverrideId,
        activeSourceName,
    ) {
        buildTrackSourceOptions(
            track = track,
            authState = authState,
            librespotStatus = librespotStatus,
            extensions = extensions,
            audioSourceIds = audioSourceIds,
            currentOverrideId = currentOverrideId,
            activeSourceName = activeSourceName,
        )
    }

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
                        val isSelected = normalizeTrackSourceId(option.sourceId) == currentOverrideId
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
