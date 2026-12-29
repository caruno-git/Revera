/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.runtime.Immutable
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.DesktopLosslessAudioResolver
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopSlimChromiumStatus
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.ui.DesktopNavigator
import kotlinx.coroutines.CancellationException
import java.util.Locale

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
        extId == DesktopSlimChromiumAudioHost.PROVIDER_ID -> "Spotify TV"
        extId == DesktopLosslessAudioResolver.PROVIDER_ID -> "Hi-Fi Lossless"
        extId == DesktopSoundCloudAudioFallback.PROVIDER_ID -> "SoundCloud"
        extId == DesktopBuiltinAudioResolver.PROVIDER_ID -> "YT Music"
        extId != null -> extensions.firstOrNull { it.id == extId }?.name?.takeIf { it.isNotBlank() } ?: extId
        else -> null
    }
}

internal fun resolveEffectiveSelectedSourceId(
    currentOverrideId: String?,
    options: List<DesktopTrackSourceOption>,
): String? {
    val norm = normalizeTrackSourceId(currentOverrideId) ?: return null
    return if (options.any { normalizeTrackSourceId(it.sourceId) == norm }) norm else null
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

    if (extId == DesktopSlimChromiumAudioHost.PROVIDER_ID) {
        return if (compact) "Spotify TV" else "Spotify TV · ${codecUpper ?: "AAC"}"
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
    slimChromiumStatus: DesktopSlimChromiumStatus = DesktopSlimChromiumStatus(),
    slimChromiumEnabled: Boolean = false,
): List<DesktopTrackSourceOption> {
    if (!canSwitchTrackSource(track)) return emptyList()

    val connectedSpotify = (authState as? DesktopAuthState.Connected)?.takeIf { it.mode == DesktopAccountMode.SPOTIFY }
    val hasSpotifyPremium = connectedSpotify?.isPremium == true || librespotStatus.isPremiumReady
    val isSpotifyTrack = track.uri.startsWith("spotify:track:")
    val options = ArrayList<DesktopTrackSourceOption>(audioSourceIds.size + 5)
    val autoSubtitle = when {
        currentOverrideId == null && !activeSourceName.isNullOrBlank() -> "Using $activeSourceName"
        slimChromiumEnabled && !hasSpotifyPremium && isSpotifyTrack -> "Spotify TV (128k AAC) → Smart Cascade"
        else -> "Lossless → SoundCloud → YT Music"
    }
    options += DesktopTrackSourceOption(
        sourceId = null,
        title = "Auto (Best)",
        subtitle = autoSubtitle,
    )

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

    if (isSpotifyTrack && (connectedSpotify != null || slimChromiumEnabled)) {
        val tvSubtitle = when {
            slimChromiumStatus.ready -> "Spotify TV · 128 kbps AAC"
            slimChromiumStatus.downloadingRuntime ->
                "Downloading built-in engine (${slimChromiumStatus.downloadProgressPercent}%)…"
            slimChromiumStatus.starting -> "Starting Spotify TV…"
            slimChromiumStatus.pairingRequired -> "Pair at spotify.com/pair to enable"
            else -> "Native Spotify Free · 128 kbps AAC"
        }
        options += DesktopTrackSourceOption(
            sourceId = DesktopSlimChromiumAudioHost.PROVIDER_ID,
            title = "Spotify TV (128k AAC)",
            subtitle = tvSubtitle,
            isAuthorizing = slimChromiumStatus.starting || slimChromiumStatus.downloadingRuntime,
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
): List<DesktopTrackSourceOption> {
    val curSettings = services.settings.current()
    return buildTrackSourceOptions(
        track = track,
        authState = services.auth.state.value,
        librespotStatus = services.auth.librespotStatus.value,
        extensions = services.extensions.extensions.value,
        audioSourceIds = audioSourceIds,
        currentOverrideId = normalizeTrackSourceId(curSettings.perTrackSourceOverrides[track.id]),
        slimChromiumStatus = services.auth.slimChromiumStatus.value,
        slimChromiumEnabled = curSettings.slimChromiumSpotifyAudio,
    )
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
                navigator.showStatus("Free account detected, using built-in engine")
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

@Immutable
internal data class TrackSourcePillPresentation(
    val sourceName: String,
    val qualityTag: String?,
    val accessibilityLabel: String,
)

internal enum class TrackSourceMenuGroup(val label: String) {
    AUTOMATIC("Automatic"),
    DIRECT_SPOTIFY("Direct Spotify"),
    HI_RES_EXTENSIONS("Hi-Res & Extensions"),
    FALLBACK("Fallback"),
}

@Immutable
internal data class GroupedTrackSourceSection(
    val group: TrackSourceMenuGroup,
    val options: List<DesktopTrackSourceOption>,
)

internal fun resolveTrackSourcePillPresentation(
    track: DesktopAudioTrack,
    extensions: List<DesktopExtensionRecord>,
    compact: Boolean = false,
): TrackSourcePillPresentation? {
    val badgeLabel = formatTrackSourceBadgeLabel(track, extensions, compact = compact)
    if (badgeLabel.isBlank()) return null

    if (track.isLive) {
        return TrackSourcePillPresentation(
            sourceName = "LIVE",
            qualityTag = null,
            accessibilityLabel = badgeLabel,
        )
    }

    val codecUpper = track.codec?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
    val depthPrefix = track.bitDepth?.takeIf { it > 16 }?.let { "$it-bit " }.orEmpty()
    val kbps = track.bitrateKbps?.takeIf { it > 0 }

    if (!track.localPath.isNullOrBlank()) {
        val tag = when {
            compact -> null
            codecUpper != null -> "$depthPrefix$codecUpper"
            kbps != null -> "${kbps}k"
            else -> null
        }
        return TrackSourcePillPresentation(
            sourceName = if (tag != null) "Local" else badgeLabel,
            qualityTag = tag,
            accessibilityLabel = badgeLabel,
        )
    }

    val extId = track.sourceExtensionId?.trim()?.takeIf { it.isNotEmpty() }

    if (extId == DesktopLibrespotService.PROVIDER_ID ||
        track.streamUrl?.startsWith(DesktopLibrespotService.URI_SCHEME) == true
    ) {
        return TrackSourcePillPresentation(
            sourceName = "Spotify",
            qualityTag = if (compact) null else kbps?.let { "${it}k" },
            accessibilityLabel = badgeLabel,
        )
    }

    if (extId == DesktopSlimChromiumAudioHost.PROVIDER_ID) {
        val codec = codecUpper ?: "AAC"
        return TrackSourcePillPresentation(
            sourceName = "Spotify TV",
            qualityTag = if (compact) null else "${kbps ?: 128}k $codec",
            accessibilityLabel = badgeLabel,
        )
    }

    if (extId == DesktopLosslessAudioResolver.PROVIDER_ID) {
        return TrackSourcePillPresentation(
            sourceName = "Hi-Fi",
            qualityTag = if (compact) null else codecUpper?.let { "$depthPrefix$it" },
            accessibilityLabel = badgeLabel,
        )
    }

    if (extId == DesktopSoundCloudAudioFallback.PROVIDER_ID) {
        return TrackSourcePillPresentation(
            sourceName = "SoundCloud",
            qualityTag = if (compact) null else codecUpper,
            accessibilityLabel = badgeLabel,
        )
    }

    if (extId == DesktopBuiltinAudioResolver.PROVIDER_ID) {
        return TrackSourcePillPresentation(
            sourceName = "YT Music",
            qualityTag = if (compact) null else codecUpper,
            accessibilityLabel = badgeLabel,
        )
    }

    if (extId != null) {
        val extName = extensions.firstOrNull { it.id == extId }?.name?.takeIf { it.isNotBlank() }
            ?: extId.substringAfterLast('.').replaceFirstChar { it.titlecase(Locale.ROOT) }
        return TrackSourcePillPresentation(
            sourceName = extName,
            qualityTag = if (compact) null else codecUpper?.let { "$depthPrefix$it" },
            accessibilityLabel = badgeLabel,
        )
    }

    return TrackSourcePillPresentation(
        sourceName = badgeLabel,
        qualityTag = null,
        accessibilityLabel = badgeLabel,
    )
}

internal fun groupTrackSourceOptions(
    options: List<DesktopTrackSourceOption>,
): List<GroupedTrackSourceSection> {
    val buckets = linkedMapOf<TrackSourceMenuGroup, MutableList<DesktopTrackSourceOption>>(
        TrackSourceMenuGroup.AUTOMATIC to mutableListOf(),
        TrackSourceMenuGroup.DIRECT_SPOTIFY to mutableListOf(),
        TrackSourceMenuGroup.HI_RES_EXTENSIONS to mutableListOf(),
        TrackSourceMenuGroup.FALLBACK to mutableListOf(),
    )
    for (option in options) {
        val group = when (normalizeTrackSourceId(option.sourceId)) {
            null -> TrackSourceMenuGroup.AUTOMATIC
            DesktopLibrespotService.PROVIDER_ID,
            DesktopSlimChromiumAudioHost.PROVIDER_ID -> TrackSourceMenuGroup.DIRECT_SPOTIFY
            DesktopSoundCloudAudioFallback.PROVIDER_ID,
            DesktopBuiltinAudioResolver.PROVIDER_ID -> TrackSourceMenuGroup.FALLBACK
            else -> TrackSourceMenuGroup.HI_RES_EXTENSIONS
        }
        buckets[group]?.add(option)
    }
    return buckets.entries
        .filter { it.value.isNotEmpty() }
        .map { GroupedTrackSourceSection(group = it.key, options = it.value) }
}
