/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Player
import app.myspoti.api.Uri
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.DesktopLosslessAudioResolver
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.host.DesktopSpotifyTvPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal interface RemoteSpotifyTvTransport {
    val isReady: Boolean
    val isStartingOrDownloading: Boolean
    val player: StateFlow<Player?>
    fun isPlayerReady(player: Player): StateFlow<Boolean>
    fun isPlayerStalled(player: Player): StateFlow<Boolean>
    suspend fun awaitReady(timeoutMs: Long): Boolean
    suspend fun refreshState(player: Player)
    suspend fun resetContentCache(player: Player): Boolean = false
    suspend fun setAdMuted(muted: Boolean)
    suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean)
}

internal class HostRemoteSpotifyTvTransport(
    private val host: DesktopSlimChromiumAudioHost,
) : RemoteSpotifyTvTransport {
    private val alwaysReady = MutableStateFlow(true)
    private val neverStalled = MutableStateFlow(false)

    override val isReady: Boolean get() = host.isReady
    override val isStartingOrDownloading: Boolean
        get() = host.status.value.let { it.starting || it.downloadingRuntime }
    override val player: StateFlow<Player?> get() = host.tvPlayer
    override fun isPlayerReady(player: Player): StateFlow<Boolean> =
        (player as? DesktopSpotifyTvPlayer)?.ready ?: alwaysReady
    override fun isPlayerStalled(player: Player): StateFlow<Boolean> =
        (player as? DesktopSpotifyTvPlayer)?.stalled ?: neverStalled
    override suspend fun awaitReady(timeoutMs: Long): Boolean = host.awaitReady(timeoutMs)
    override suspend fun refreshState(player: Player) {
        (player as? DesktopSpotifyTvPlayer)?.refreshState()
    }
    override suspend fun resetContentCache(player: Player): Boolean =
        (player as? DesktopSpotifyTvPlayer)?.resetContentCache() ?: false
    override suspend fun setAdMuted(muted: Boolean) = host.setAdMuted(muted)
    override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) =
        host.setPlaybackRate(speed, preservesPitch)
}

/**
 * Coordinates explicit per-track source switching (Spotify TV, Auto, Extensions, Built-in
 * resolvers) without clobbering active playback if an explicit source has no match.
 */
internal suspend fun executePlayWithSource(
    track: DesktopAudioTrack,
    sourceExtensionId: String?,
    currentPlayback: DesktopPlaybackState,
    settingsStore: DesktopSettingsStore,
    extensions: DesktopExtensionHost,
    audioEngine: DesktopAudioEngine,
    builtinAudioResolver: DesktopBuiltinAudioResolver?,
    slimChromiumHost: DesktopSlimChromiumAudioHost?,
    slimBridge: DesktopSlimChromiumPlaybackBridge,
    resolveStream: suspend (DesktopAudioTrack, Boolean) -> DesktopAudioTrack,
    onExplicitTrackStarting: (DesktopAudioTrack) -> Unit,
) {
    val resumePos = if (currentPlayback.currentTrack?.id == track.id) {
        currentPlayback.positionMs.coerceAtLeast(0L)
    } else {
        0L
    }
    val normalizedSourceId = sourceExtensionId?.takeIf { it.isNotBlank() }

    if (normalizedSourceId == DesktopSlimChromiumAudioHost.PROVIDER_ID) {
        playWithSpotifyTvSource(
            track = track,
            resumePos = resumePos,
            currentTrackUri = currentPlayback.currentTrack?.uri,
            settingsStore = settingsStore,
            slimChromiumHost = slimChromiumHost,
            slimBridge = slimBridge,
        )
        onExplicitTrackStarting(track)
        return
    }

    if (normalizedSourceId == null) {
        settingsStore.update { current ->
            current.copy(perTrackSourceOverrides = current.perTrackSourceOverrides - track.id)
        }
        val clearedTrack = track.copy(sourceExtensionId = null)
        if (slimBridge.shouldRouteTrack(clearedTrack) &&
            slimBridge.tryPlay(
                uri = track.uri,
                startTrackUri = null,
                order = null,
                positionMs = resumePos,
                seedTracks = listOf(clearedTrack),
                resetAutoplayContext = currentPlayback.currentTrack?.uri != track.uri,
            )
        ) {
            onExplicitTrackStarting(clearedTrack)
            return
        }
    }

    val overridden = track.copy(
        sourceExtensionId = normalizedSourceId,
        streamUrl = null,
        streamHeaders = emptyMap(),
        dashManifest = null,
        mimeType = null,
        codec = null,
        sampleRateHz = null,
        bitDepth = null,
        bitrateKbps = null,
    )
    val trackToPlay = if (normalizedSourceId != null && builtinAudioResolver != null) {
        val resolved = resolveStream(overridden, false)
        val hasMedia = !resolved.localPath.isNullOrBlank() ||
            !resolved.streamUrl.isNullOrBlank() ||
            !resolved.dashManifest.isNullOrBlank()
        if (!hasMedia) {
            throw IllegalStateException(
                "Track is not available on ${formatDesktopAudioSourceLabel(normalizedSourceId, extensions)}",
            )
        }
        resolved
    } else {
        overridden
    }

    slimBridge.deactivateAndPause()
    settingsStore.update { current ->
        val updated = if (normalizedSourceId == null) {
            current.perTrackSourceOverrides - track.id
        } else {
            current.perTrackSourceOverrides + (track.id to normalizedSourceId)
        }
        current.copy(perTrackSourceOverrides = updated)
    }
    onExplicitTrackStarting(trackToPlay)
    audioEngine.playTrack(trackToPlay, positionMs = resumePos)
}

internal fun seedSpotifyTvContextAsync(
    scope: CoroutineScope,
    library: DesktopLibraryStore,
    autoplaySession: DesktopAutoplaySessionState?,
    logger: DesktopLogger,
    uri: Uri,
    startTrackUri: Uri?,
    activeContextProvider: () -> String?,
) {
    if (autoplaySession == null) return
    scope.launch {
        try {
            val tracks = library.loadContext(uri).tracks
            if (tracks.isEmpty() || activeContextProvider() != uri) return@launch
            val startIndex = startTrackUri?.let { target ->
                tracks.indexOfFirst { it.uri == target }
            }?.takeIf { it >= 0 } ?: 0
            autoplaySession.mergeContextAnchorsIfActive(uri, tracks, startIndex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("DesktopPlayback", "Async Spotify TV anchor warm skipped for $uri: ${e.message}")
        }
    }
}

internal suspend fun playWithSpotifyTvSource(
    track: DesktopAudioTrack,
    resumePos: Long,
    currentTrackUri: String?,
    settingsStore: DesktopSettingsStore,
    slimChromiumHost: DesktopSlimChromiumAudioHost?,
    slimBridge: DesktopSlimChromiumPlaybackBridge,
) {
    if (!track.uri.startsWith("spotify:")) {
        throw IllegalStateException("Spotify TV only supports Spotify tracks")
    }
    if (!settingsStore.current().slimChromiumSpotifyAudio) {
        settingsStore.update { it.copy(slimChromiumSpotifyAudio = true) }
    }
    slimChromiumHost?.awaitReady(timeoutMs = 20_000L)
    val played = slimBridge.tryPlay(
        uri = track.uri,
        startTrackUri = null,
        order = null,
        positionMs = resumePos,
        waitTimeoutMs = 20_000L,
        seedTracks = listOf(track),
        resetAutoplayContext = currentTrackUri != track.uri,
    )
    if (!played) {
        val st = slimChromiumHost?.status?.value
        val reason = st?.lastError?.takeIf { it.isNotBlank() }
            ?: if (st?.pairingRequired == true) {
                "Pair Spotify TV at spotify.com/pair first"
            } else {
                "Spotify TV audio engine is not ready yet"
            }
        throw IllegalStateException(reason)
    }
    settingsStore.update { current ->
        current.copy(
            perTrackSourceOverrides = current.perTrackSourceOverrides + (track.id to DesktopSlimChromiumAudioHost.PROVIDER_ID),
        )
    }
}

internal fun formatDesktopAudioSourceLabel(sourceId: String, extensions: DesktopExtensionHost): String = when (sourceId) {
    DesktopLibrespotService.PROVIDER_ID -> "Spotify Direct"
    DesktopSlimChromiumAudioHost.PROVIDER_ID -> "Spotify TV"
    DesktopLosslessAudioResolver.PROVIDER_ID -> "Hi-Fi Lossless"
    DesktopSoundCloudAudioFallback.PROVIDER_ID -> "SoundCloud"
    DesktopBuiltinAudioResolver.PROVIDER_ID -> "YouTube Music"
    else -> extensions.extensions.value.firstOrNull { it.id == sourceId }?.name?.ifBlank { sourceId } ?: sourceId
}
