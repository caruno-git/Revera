/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Player
import app.myspoti.api.Uri
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates opt-in Slim Chromium Spotify Web Player routing, live progress clock, volume sync,
 * playback speed forwarding, and emergency ad muting on behalf of [DesktopPlaybackControllerImpl].
 */
internal class DesktopSlimChromiumPlaybackBridge(
    private val scope: CoroutineScope,
    private val settingsStore: DesktopSettingsStore,
    private val audioEngine: DesktopAudioEngine,
    private val logger: DesktopLogger,
    private val librespotService: DesktopLibrespotService?,
    private val host: DesktopSlimChromiumAudioHost?,
    private val playbackProvider: () -> DesktopPlaybackState,
    private val isWindowVisible: () -> Boolean,
    private val onPublishRemoteState: suspend (state: DesktopPlaybackState, updateOs: Boolean) -> Unit,
    private val onApplyRemoteVolumeUi: (volume: Float, muted: Boolean) -> Unit,
) {
    private val active = AtomicBoolean(false)
    private val remoteClock = DesktopRemotePlaybackClock()
    private val remoteVolumeSync = DesktopRemoteVolumeSync(scope = scope) { level ->
        host?.playerSpotifyApi?.value?.player?.setVolume(level)
    }

    val isUsingRemote: Boolean
        get() = active.get()

    fun startObserving() {
        val h = host ?: return
        scope.launch {
            h.playerSpotifyApi.collectLatest { api ->
                if (api == null) {
                    active.set(false)
                    remoteVolumeSync.resetInboundSession()
                    return@collectLatest
                }
                launch { observeInboundVolume(h, api) }
                launch { observeRemotePlayerState(h, api) }
            }
        }
    }

    fun shouldRouteTrack(track: DesktopAudioTrack): Boolean {
        val settings = settingsStore.current()
        if (!settings.slimChromiumSpotifyAudio || host?.isReady != true) return false
        if (librespotService?.isPremiumReady == true) return false
        if (!track.uri.startsWith("spotify:") || !track.localPath.isNullOrBlank()) return false
        if (!track.sourceExtensionId.isNullOrBlank()) return false
        return settings.perTrackSourceOverrides[track.id].isNullOrBlank()
    }

    fun shouldRouteContext(uri: Uri, startTrackUri: Uri?): Boolean {
        val settings = settingsStore.current()
        if (!settings.slimChromiumSpotifyAudio || host?.isReady != true) return false
        if (librespotService?.isPremiumReady == true) return false
        if (!uri.startsWith("spotify:")) return false
        val trackId = startTrackUri?.substringAfterLast(':')?.takeIf { it.isNotBlank() }
        return trackId == null || settings.perTrackSourceOverrides[trackId].isNullOrBlank()
    }

    suspend fun tryPlay(uri: Uri, startTrackUri: Uri?, order: List<Uri>?): Boolean {
        val api: SpotifyApi = host?.playerSpotifyApi?.value?.takeIf { it.ready.value } ?: return false
        return try {
            audioEngine.pause()
            active.set(true)
            remoteClock.clearSeekHold()
            api.player.play(uri, trackUri = startTrackUri, order = order)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Slim Chromium Spotify play failed, falling back to native engine: ${e.message}")
            active.set(false)
            false
        }
    }

    suspend fun deactivateAndPause() {
        if (!active.getAndSet(false)) return
        val p = host?.playerSpotifyApi?.value?.takeIf { it.ready.value }?.player ?: return
        runCatching { if (p.state.value?.isPaused == false) p.pause() }
    }

    fun readyRemotePlayer(): Player? =
        if (active.get()) host?.playerSpotifyApi?.value?.takeIf { it.ready.value }?.player else null

    fun markLocalSeek(clampedMs: Long) {
        remoteClock.onLocalSeek(clampedMs)
    }

    fun onLocalVolumeChanged(clamped: Float) {
        remoteVolumeSync.markLocalWrite()
        if (active.get()) {
            val cur = playbackProvider()
            onApplyRemoteVolumeUi(clamped, if (clamped > 0f) false else cur.muted)
            remoteVolumeSync.enqueueOutbound(clamped.toDouble())
        }
    }

    fun onLocalMutedChanged(muted: Boolean) {
        remoteVolumeSync.markLocalWrite()
        if (active.get()) {
            val cur = playbackProvider()
            onApplyRemoteVolumeUi(cur.volume, muted)
            remoteVolumeSync.enqueueOutbound(if (muted) 0.0 else cur.volume.toDouble())
        }
    }

    suspend fun onDspChanged(config: DesktopDspConfig) {
        if (active.get()) {
            host?.setPlaybackRate(config.speed.coerceIn(0.5f, 2.0f), !config.linkPitchToSpeed)
        }
    }

    fun close() {
        remoteVolumeSync.close()
    }

    private suspend fun observeInboundVolume(h: DesktopSlimChromiumAudioHost, api: SpotifyApi) {
        api.ready.collectLatest { isReady ->
            if (!isReady) {
                remoteVolumeSync.resetInboundSession()
                return@collectLatest
            }
            val dsp = audioEngine.dspConfig.value
            h.setPlaybackRate(dsp.speed.coerceIn(0.5f, 2.0f), !dsp.linkPitchToSpeed)
            while (true) {
                val cur = playbackProvider()
                if (active.get() && remoteVolumeSync.shouldPollInbound(api.player.state.value)) {
                    remoteVolumeSync.pollInbound(api.player, cur.volume, cur.muted)
                        ?.let { (v, m) -> onApplyRemoteVolumeUi(v, m) }
                }
                delay(remoteVolumeSync.nextPollIntervalMs(api.player.state.value))
            }
        }
    }

    private suspend fun observeRemotePlayerState(h: DesktopSlimChromiumAudioHost, api: SpotifyApi) {
        combine(api.player.state, api.player.stalled) { remote, stalled -> remote to stalled }
            .collectLatest { (remote, stalled) ->
                if (!active.get()) return@collectLatest
                if (remote == null) {
                    val cur = playbackProvider()
                    if (cur.isPlaying || cur.isBuffering) {
                        onPublishRemoteState(cur.copy(isPlaying = false, isBuffering = false), true)
                    }
                    return@collectLatest
                }
                val isAd = remote.item?.uri?.startsWith("spotify:ad:") == true
                h.setAdMuted(isAd && settingsStore.current().adBlockEnabled)
                remoteClock.onRemoteState(remote)
                val cur = playbackProvider()
                val curDsp = audioEngine.dspConfig.value
                val spd = curDsp.speed.coerceIn(0.5f, 2.0f)
                val base = mapRemoteSpotifyPlaybackState(remote, cur.volume, cur.muted)
                val mapped = base.copy(
                    stats = base.stats.copy(
                        sourceLabel = "Spotify (Slim Chromium)",
                        speedFactor = spd,
                        pitchFactor = if (curDsp.linkPitchToSpeed) spd else 1.0f,
                    ),
                )
                val eff = if (remoteClock.isHoldingSeek()) mapped.copy(positionMs = cur.positionMs) else mapped
                onPublishRemoteState(eff, true)
                remoteClock.runForState(
                    remote = remote,
                    stalled = stalled,
                    isStillRemote = { active.get() },
                    onTick = { pos, syncOs ->
                        onPublishRemoteState(playbackProvider().copy(positionMs = pos), syncOs)
                    },
                    onRefreshState = { runCatching { api.player.refreshState() } },
                    isWindowVisible = isWindowVisible,
                    speedProvider = { audioEngine.dspConfig.value.speed.coerceIn(0.5f, 2.0f) },
                )
            }
    }

    companion object {
        private const val TAG = "SlimChromiumPlayback"
    }
}
