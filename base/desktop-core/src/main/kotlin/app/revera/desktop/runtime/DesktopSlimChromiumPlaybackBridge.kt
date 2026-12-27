/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ItemKind
import app.myspoti.api.Player
import app.myspoti.api.Uri
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.host.DesktopSpotifyTvPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates opt-in Slim Chromium Spotify TV (`vidaa`) playback routing, live progress clock,
 * volume sync, playback speed forwarding, and emergency ad muting on behalf of
 * [DesktopPlaybackControllerImpl].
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
        host?.tvPlayer?.value?.setVolume(level)
    }

    val isUsingRemote: Boolean
        get() = active.get()

    fun startObserving() {
        val h = host ?: return
        scope.launch {
            h.tvPlayer.collectLatest { player ->
                if (player == null) {
                    active.set(false)
                    remoteVolumeSync.resetInboundSession()
                    return@collectLatest
                }
                launch { observeInboundVolume(h, player) }
                launch { observeRemotePlayerState(h, player) }
            }
        }
    }

    fun shouldRouteTrack(track: DesktopAudioTrack): Boolean {
        val settings = settingsStore.current()
        if (!settings.slimChromiumSpotifyAudio || !canUseHostNowOrWait()) return false
        if (librespotService?.isPremiumReady == true) return false
        if (!track.uri.startsWith("spotify:") || !track.localPath.isNullOrBlank()) return false
        val effectiveOverride = track.sourceExtensionId?.takeIf { it.isNotBlank() }
            ?: settings.perTrackSourceOverrides[track.id]?.takeIf { it.isNotBlank() }
        return isEligibleOverride(effectiveOverride)
    }

    fun shouldRouteContext(uri: Uri, startTrackUri: Uri?): Boolean {
        val settings = settingsStore.current()
        if (!settings.slimChromiumSpotifyAudio || !canUseHostNowOrWait()) return false
        if (librespotService?.isPremiumReady == true) return false
        if (!uri.startsWith("spotify:")) return false
        val trackId = startTrackUri?.substringAfterLast(':')?.takeIf { it.isNotBlank() }
        val overrideId = trackId?.let { settings.perTrackSourceOverrides[it]?.takeIf { v -> v.isNotBlank() } }
        return isEligibleOverride(overrideId)
    }

    suspend fun tryPlay(
        uri: Uri,
        startTrackUri: Uri?,
        order: List<Uri>?,
        positionMs: Long = 0L,
        waitTimeoutMs: Long = READY_WAIT_TIMEOUT_MS,
    ): Boolean {
        val h = host ?: return false
        if (!h.isReady && (h.status.value.starting || h.status.value.downloadingRuntime)) {
            h.awaitReady(waitTimeoutMs)
        }
        val player: DesktopSpotifyTvPlayer = h.tvPlayer.value?.takeIf { it.ready.value } ?: return false
        return try {
            audioEngine.pause()
            active.set(true)
            remoteClock.clearSeekHold()
            val cur = playbackProvider()
            runCatching { player.setVolume(if (cur.muted) 0.0 else cur.volume.toDouble()) }
            player.play(
                contextUri = uri,
                trackUri = startTrackUri,
                positionMs = positionMs.takeIf { it > 0L },
                order = order,
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Spotify TV play failed, falling back to native engine: ${e.message}")
            active.set(false)
            false
        }
    }

    private fun canUseHostNowOrWait(): Boolean {
        val h = host ?: return false
        val st = h.status.value
        return h.isReady || st.starting || st.downloadingRuntime
    }

    private fun isEligibleOverride(overrideId: String?): Boolean {
        if (overrideId.isNullOrBlank()) return true
        if (overrideId == DesktopSlimChromiumAudioHost.PROVIDER_ID) return true
        if (overrideId == DesktopLibrespotService.PROVIDER_ID && librespotService?.isPremiumReady != true) return true
        return false
    }

    suspend fun deactivateAndPause() {
        if (!active.getAndSet(false)) return
        val p = host?.tvPlayer?.value?.takeIf { it.ready.value } ?: return
        runCatching { if (p.state.value?.isPaused == false) p.pause() }
    }

    fun readyRemotePlayer(): Player? =
        if (active.get()) host?.tvPlayer?.value?.takeIf { it.ready.value } else null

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

    private suspend fun observeInboundVolume(h: DesktopSlimChromiumAudioHost, player: DesktopSpotifyTvPlayer) {
        player.ready.collectLatest { isReady ->
            if (!isReady) {
                remoteVolumeSync.resetInboundSession()
                return@collectLatest
            }
            val dsp = audioEngine.dspConfig.value
            h.setPlaybackRate(dsp.speed.coerceIn(0.5f, 2.0f), !dsp.linkPitchToSpeed)
            while (true) {
                val cur = playbackProvider()
                if (active.get() && remoteVolumeSync.shouldPollInbound(player.state.value)) {
                    remoteVolumeSync.pollInbound(player, cur.volume, cur.muted)
                        ?.let { (v, m) -> onApplyRemoteVolumeUi(v, m) }
                }
                delay(remoteVolumeSync.nextPollIntervalMs(player.state.value))
            }
        }
    }

    private suspend fun observeRemotePlayerState(h: DesktopSlimChromiumAudioHost, player: DesktopSpotifyTvPlayer) {
        combine(player.state, player.stalled) { remote, stalled -> remote to stalled }
            .collectLatest { (remote, stalled) ->
                if (!active.get()) return@collectLatest
                if (remote == null) {
                    val cur = playbackProvider()
                    if (cur.isPlaying || cur.isBuffering) {
                        onPublishRemoteState(cur.copy(isPlaying = false, isBuffering = false), true)
                    }
                    return@collectLatest
                }
                val isAd = remote.item?.kind == ItemKind.AD || remote.item?.uri?.startsWith("spotify:ad:") == true
                h.setAdMuted(isAd && settingsStore.current().adBlockEnabled)
                remoteClock.onRemoteState(remote)
                val cur = playbackProvider()
                val curDsp = audioEngine.dspConfig.value
                val spd = curDsp.speed.coerceIn(0.5f, 2.0f)
                val base = mapRemoteSpotifyPlaybackState(remote, cur.volume, cur.muted)
                val stampedTrack = base.currentTrack?.copy(
                    sourceExtensionId = DesktopSlimChromiumAudioHost.PROVIDER_ID,
                    codec = "AAC",
                    bitrateKbps = 128,
                )
                val mapped = base.copy(
                    currentTrack = stampedTrack,
                    stats = base.stats.copy(
                        sourceLabel = "Spotify TV (128k AAC)",
                        codec = "AAC",
                        bitrateKbps = 128,
                        decoderBackend = "Built-in Spotify TV",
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
                    onRefreshState = { runCatching { player.refreshState() } },
                    isWindowVisible = isWindowVisible,
                    speedProvider = { audioEngine.dspConfig.value.speed.coerceIn(0.5f, 2.0f) },
                )
            }
    }

    companion object {
        private const val TAG = "SpotifyTvPlayback"
        private const val READY_WAIT_TIMEOUT_MS = 12_000L
    }
}
