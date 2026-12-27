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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Coordinates opt-in Slim Chromium Spotify TV (`vidaa`) playback routing, live progress clock,
 * volume sync, playback speed forwarding, endless autoplay, and emergency ad muting on behalf of
 * [DesktopPlaybackControllerImpl].
 */
internal class DesktopSlimChromiumPlaybackBridge(
    private val scope: CoroutineScope,
    private val settingsStore: DesktopSettingsStore,
    private val audioEngine: DesktopAudioEngine,
    private val logger: DesktopLogger,
    private val librespotService: DesktopLibrespotService?,
    host: DesktopSlimChromiumAudioHost?,
    private val playbackProvider: () -> DesktopPlaybackState,
    private val isWindowVisible: () -> Boolean,
    private val onPublishRemoteState: suspend (state: DesktopPlaybackState, updateOs: Boolean) -> Unit,
    private val onApplyRemoteVolumeUi: (volume: Float, muted: Boolean) -> Unit,
    autoplayRecommender: DesktopAutoplayRecommender? = null,
    private val autoplaySession: DesktopAutoplaySessionState? = null,
    remoteTransport: RemoteSpotifyTvTransport? = null,
    recommendOverride: SpotifyTvRecommendFn? = null,
    autoplaySuppressedProvider: () -> Boolean = { false },
    private val onStalledTrackFallback: (suspend (DesktopAudioTrack) -> Unit)? = null,
    private val adStallRecoveryDelayMs: Long = AD_STALL_RECOVERY_DELAY_MS,
    private val trackStallRecoveryDelayMs: Long = TRACK_STALL_RECOVERY_DELAY_MS,
) {
    private val transport: RemoteSpotifyTvTransport? = remoteTransport ?: host?.let(::HostRemoteSpotifyTvTransport)
    private val active = AtomicBoolean(false)
    private val remoteClock = DesktopRemotePlaybackClock()
    private val remoteVolumeSync = DesktopRemoteVolumeSync(scope = scope) { level ->
        transport?.player?.value?.setVolume(level)
    }
    private val autoplayDriver: DesktopSpotifyTvAutoplayDriver? = autoplaySession?.let { session ->
        val recommendFn: SpotifyTvRecommendFn = recommendOverride
            ?: autoplayRecommender?.let { recommender ->
                { seedTrack, ctxUri, state, queueTail, limit ->
                    recommender.recommendBatch(
                        seedTrack = seedTrack,
                        contextUri = ctxUri,
                        sessionState = state,
                        queueTail = queueTail,
                        limit = limit,
                        requireSpotifyUris = true,
                    )
                }
            }
            ?: return@let null
        DesktopSpotifyTvAutoplayDriver(
            scope = scope,
            settingsStore = settingsStore,
            sessionState = session,
            logger = logger,
            activeProvider = { active.get() },
            recommendTracks = recommendFn,
            autoplaySuppressedProvider = autoplaySuppressedProvider,
        )
    }
    @Volatile private var syncRateMultiplier: Float = 1.0f
    @Volatile private var lastMusicContextUri: Uri? = null
    @Volatile private var lastMusicTrackUri: Uri? = null
    @Volatile private var lastMusicOrder: List<Uri>? = null
    @Volatile private var lastObservedNextTrackUri: Uri? = null
    @Volatile private var lastAdRecoveryUri: String? = null
    @Volatile private var stalledTrackUri: String? = null
    @Volatile private var stalledTrackAttempts: Int = 0
    private var observeJob: Job? = null

    val isUsingRemote: Boolean
        get() = active.get()

    fun startObserving() {
        val activeTransport = transport ?: return
        observeJob?.cancel()
        observeJob = scope.launch {
            activeTransport.player.collectLatest { player ->
                if (player == null) {
                    active.set(false)
                    syncRateMultiplier = 1.0f
                    autoplayDriver?.onDeactivated()
                    remoteVolumeSync.resetInboundSession()
                    return@collectLatest
                }
                launch { observeInboundVolume(activeTransport, player) }
                launch { observeRemotePlayerState(activeTransport, player) }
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
        seedTracks: List<DesktopAudioTrack> = emptyList(),
        resetAutoplayContext: Boolean = true,
    ): Boolean {
        val activeTransport = transport ?: return false
        if (!activeTransport.isReady && activeTransport.isStartingOrDownloading) {
            activeTransport.awaitReady(waitTimeoutMs)
        }
        val player = activeTransport.player.value?.takeIf { activeTransport.isPlayerReady(it).value } ?: return false
        return try {
            audioEngine.pause()
            active.set(true)
            remoteClock.clearSeekHold()
            if (!uri.startsWith("spotify:ad:")) {
                stalledTrackUri = null
                stalledTrackAttempts = 0
                lastMusicContextUri = uri
                lastMusicTrackUri = startTrackUri ?: uri.takeIf { it.startsWith("spotify:track:") }
                lastMusicOrder = order
                if (resetAutoplayContext) {
                    val targetUri = startTrackUri ?: uri
                    val startIndex = seedTracks.indexOfFirst { it.uri == targetUri }.takeIf { it >= 0 } ?: 0
                    val driver = autoplayDriver
                    if (driver != null) {
                        driver.onContextStarted(uri, seedTracks, startIndex)
                    } else {
                        autoplaySession?.resetForContext(uri, seedTracks, startIndex)
                    }
                }
            }
            val cur = playbackProvider()
            runRemoteSafely("set initial volume") {
                player.setVolume(if (cur.muted) 0.0 else cur.volume.toDouble())
            }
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
            autoplayDriver?.onDeactivated()
            false
        }
    }

    private fun canUseHostNowOrWait(): Boolean {
        val activeTransport = transport ?: return false
        return activeTransport.isReady || activeTransport.isStartingOrDownloading
    }

    private fun isEligibleOverride(overrideId: String?): Boolean {
        if (overrideId.isNullOrBlank()) return true
        if (overrideId == DesktopSlimChromiumAudioHost.PROVIDER_ID) return true
        if (overrideId == DesktopLibrespotService.PROVIDER_ID && librespotService?.isPremiumReady != true) return true
        return false
    }

    suspend fun deactivateAndPause() {
        val wasActive = active.getAndSet(false)
        autoplayDriver?.onDeactivated()
        val prevSync = syncRateMultiplier
        syncRateMultiplier = 1.0f
        if (abs(prevSync - 1.0f) >= SYNC_RATE_EPSILON) {
            val dsp = audioEngine.dspConfig.value
            runRemoteSafely("reset playback rate") {
                transport?.setPlaybackRate(dsp.speed.coerceIn(0.5f, 2.0f), !dsp.linkPitchToSpeed)
            }
        }
        if (!wasActive) return
        val activeTransport = transport ?: return
        val p = activeTransport.player.value?.takeIf { activeTransport.isPlayerReady(it).value } ?: return
        runRemoteSafely("pause remote player") {
            if (p.state.value?.isPaused == false) p.pause()
        }
    }

    fun readyRemotePlayer(): Player? {
        if (!active.get()) return null
        val activeTransport = transport ?: return null
        return activeTransport.player.value?.takeIf { activeTransport.isPlayerReady(it).value }
    }

    suspend fun nextOrAutoplay(): Boolean {
        val player = readyRemotePlayer() ?: return false
        val driver = autoplayDriver
        if (driver != null) {
            return driver.tryManualNextOrAutoplay(player)
        }
        if (player.state.value?.item == null) return false
        player.next()
        return true
    }

    fun setSyncRateMultiplier(multiplier: Float) {
        val clamped = if (multiplier.isFinite()) multiplier.coerceIn(MIN_SYNC_MULTIPLIER, MAX_SYNC_MULTIPLIER) else 1.0f
        syncRateMultiplier = clamped
        if (!active.get()) return
        val activeTransport = transport ?: return
        val (effectiveSpeed, preservesPitch) = computeEffectiveRate(audioEngine.dspConfig.value, clamped)
        scope.launch {
            runRemoteSafely("apply sync rate") {
                activeTransport.setPlaybackRate(effectiveSpeed, preservesPitch = preservesPitch)
            }
        }
    }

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
            val (effectiveSpeed, preservesPitch) = computeEffectiveRate(config, syncRateMultiplier)
            transport?.setPlaybackRate(effectiveSpeed, preservesPitch)
        }
    }

    fun close() {
        observeJob?.cancel()
        observeJob = null
        autoplayDriver?.onDeactivated()
        remoteVolumeSync.close()
    }

    private suspend fun observeInboundVolume(transport: RemoteSpotifyTvTransport, player: Player) {
        transport.isPlayerReady(player).collectLatest { isReady ->
            if (!isReady) {
                remoteVolumeSync.resetInboundSession()
                return@collectLatest
            }
            val (effectiveSpeed, preservesPitch) = computeEffectiveRate(audioEngine.dspConfig.value, syncRateMultiplier)
            transport.setPlaybackRate(effectiveSpeed, preservesPitch)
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

    private suspend fun observeRemotePlayerState(transport: RemoteSpotifyTvTransport, player: Player) {
        combine(player.state, player.queue, transport.isPlayerStalled(player)) { remote, queue, stalled ->
            Triple(remote, queue, stalled)
        }
            .collectLatest { (remote, queue, stalled) ->
                if (!active.get()) return@collectLatest
                if (remote == null) {
                    val cur = playbackProvider()
                    if (cur.isPlaying || cur.isBuffering) {
                        onPublishRemoteState(cur.copy(isPlaying = false, isBuffering = false), true)
                    }
                    return@collectLatest
                }
                val isAd = remote.item?.kind == ItemKind.AD || remote.item?.uri?.startsWith("spotify:ad:") == true
                val adBlockOn = settingsStore.current().adBlockEnabled
                transport.setAdMuted(isAd && adBlockOn)
                if (!isAd) {
                    lastAdRecoveryUri = null
                    remote.item?.uri?.takeIf { it.startsWith("spotify:track:") }?.let { lastMusicTrackUri = it }
                    remote.contextUri?.takeIf { it.startsWith("spotify:") && !it.startsWith("spotify:ad:") }
                        ?.let { lastMusicContextUri = it }
                    remote.next?.uri?.takeIf { it.startsWith("spotify:track:") }?.let { lastObservedNextTrackUri = it }
                }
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
                val effectiveQueue = queue ?: player.queue.value
                val queueCurrent = effectiveQueue?.current ?: remote.item
                val nextItems = effectiveQueue?.nextUp ?: listOfNotNull(remote.next)
                val mappedQueue = (listOfNotNull(queueCurrent) + nextItems).map {
                    it.toRemoteSpotifyAudioTrack(DesktopSlimChromiumAudioHost.PROVIDER_ID, "AAC", 128)
                }
                val mappedQueueIndex = if (queueCurrent != null && mappedQueue.isNotEmpty()) 0 else -1
                val mapped = base.copy(
                    currentTrack = stampedTrack,
                    queue = mappedQueue,
                    queueIndex = mappedQueueIndex,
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
                if (active.get()) {
                    autoplayDriver?.onRemoteState(player, remote, effectiveQueue, mapped)
                }
                if (!isAd && (!remote.isBuffering || remote.positionMs > 0L)) {
                    stalledTrackUri = null
                    stalledTrackAttempts = 0
                }
                if (adBlockOn && isAd && !remote.isPaused && (remote.isBuffering || remote.next == null)) {
                    val adUri = remote.item?.uri.orEmpty()
                    val initialAdPos = remote.positionMs
                    if (adUri.isNotBlank() && lastAdRecoveryUri != adUri) {
                        delay(adStallRecoveryDelayMs)
                        val latest = player.state.value
                        val stillStuckOnSameAd = active.get() &&
                            latest?.item?.uri == adUri &&
                            !latest.isPaused &&
                            ((latest.isBuffering && latest.positionMs == 0L) ||
                                (latest.next == null && abs(latest.positionMs - initialAdPos) < 500L))
                        if (stillStuckOnSameAd) {
                            lastAdRecoveryUri = adUri
                            val nextTrack = latest.next?.uri?.takeIf { it.startsWith("spotify:track:") }
                                ?: lastObservedNextTrackUri?.takeIf { it != lastMusicTrackUri }
                                ?: resolveNextFromLastOrder()
                                ?: lastMusicTrackUri
                            val recoveryCtx = lastMusicContextUri?.takeIf { !it.startsWith("spotify:ad:") }
                            logger.warn(TAG, "Spotify TV ad stalled ($adUri), recovering to ${nextTrack ?: recoveryCtx}")
                            runRemoteSafely("recover stalled ad") {
                                when {
                                    recoveryCtx != null && !recoveryCtx.startsWith("spotify:track:") && nextTrack != null ->
                                        player.play(recoveryCtx, trackUri = nextTrack)
                                    nextTrack != null ->
                                        player.play(nextTrack, trackUri = nextTrack, order = lastMusicOrder)
                                    recoveryCtx != null ->
                                        player.play(recoveryCtx)
                                    else -> player.next()
                                }
                            }
                            return@collectLatest
                        }
                    }
                }
                if (!isAd && !remote.isPaused && remote.isBuffering && remote.positionMs == 0L) {
                    val trackUri = remote.item?.uri?.takeIf { it.startsWith("spotify:track:") }.orEmpty()
                    if (trackUri.isNotBlank()) {
                        if (stalledTrackUri != trackUri) {
                            stalledTrackUri = trackUri
                            stalledTrackAttempts = 0
                        }
                        if (stalledTrackAttempts < 2) {
                            delay(trackStallRecoveryDelayMs)
                            val latest = player.state.value
                            val stillStalled = active.get() &&
                                latest?.item?.uri == trackUri &&
                                !latest.isPaused &&
                                latest.isBuffering &&
                                latest.positionMs == 0L
                            if (stillStalled) {
                                val attempt = ++stalledTrackAttempts
                                if (attempt == 1) {
                                    logger.warn(TAG, "Spotify TV track stalled at 0:00 ($trackUri), resetting Harmony cache and retrying")
                                    runRemoteSafely("reset stalled Harmony cache") { transport.resetContentCache(player) }
                                    val recoveryCtx = lastMusicContextUri?.takeIf { !it.startsWith("spotify:ad:") }
                                    runRemoteSafely("replay stalled track") {
                                        if (recoveryCtx != null && !recoveryCtx.startsWith("spotify:track:")) {
                                            player.play(recoveryCtx, trackUri = trackUri, order = lastMusicOrder)
                                        } else {
                                            player.play(trackUri, trackUri = null, order = lastMusicOrder)
                                        }
                                    }
                                    return@collectLatest
                                }
                                val fallbackTrack = stampedTrack
                                val fallbackHandler = onStalledTrackFallback
                                if (fallbackTrack != null && fallbackHandler != null) {
                                    logger.warn(TAG, "Spotify TV track still stalled after retry ($trackUri), falling back to native engine")
                                    deactivateAndPause()
                                    fallbackHandler(fallbackTrack)
                                    return@collectLatest
                                }
                            }
                        }
                    }
                }
                remoteClock.runForState(
                    remote = remote,
                    stalled = stalled,
                    isStillRemote = { active.get() },
                    onTick = { pos, syncOs ->
                        onPublishRemoteState(playbackProvider().copy(positionMs = pos), syncOs)
                    },
                    onRefreshState = { runRemoteSafely("refresh remote state") { transport.refreshState(player) } },
                    isWindowVisible = isWindowVisible,
                    speedProvider = { (audioEngine.dspConfig.value.speed * syncRateMultiplier).coerceIn(0.5f, 2.0f) },
                )
            }
    }

    private fun computeEffectiveRate(dsp: DesktopDspConfig, syncMultiplier: Float): Pair<Float, Boolean> {
        val effectiveSpeed = (dsp.speed * syncMultiplier).coerceIn(0.5f, 2.0f)
        val preservesPitch = if (abs(syncMultiplier - 1.0f) >= SYNC_RATE_EPSILON) true else !dsp.linkPitchToSpeed
        return effectiveSpeed to preservesPitch
    }

    private inline fun runRemoteSafely(action: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Spotify TV $action failed: ${e.message}")
        }
    }

    private fun resolveNextFromLastOrder(): Uri? {
        val list = lastMusicOrder ?: return null
        if (list.size <= 1) return null
        val cur = lastMusicTrackUri ?: return list.firstOrNull()
        val idx = list.indexOf(cur)
        return if (idx in 0 until list.lastIndex) list[idx + 1] else list.firstOrNull()
    }

    companion object {
        private const val TAG = "SpotifyTvPlayback"
        private const val READY_WAIT_TIMEOUT_MS = 12_000L
        internal const val DEFAULT_AD_STALL_RECOVERY_DELAY_MS = 4_000L
        internal const val DEFAULT_TRACK_STALL_RECOVERY_DELAY_MS = 5_500L
        private const val AD_STALL_RECOVERY_DELAY_MS = DEFAULT_AD_STALL_RECOVERY_DELAY_MS
        private const val TRACK_STALL_RECOVERY_DELAY_MS = DEFAULT_TRACK_STALL_RECOVERY_DELAY_MS
        private const val MIN_SYNC_MULTIPLIER = 0.95f
        private const val MAX_SYNC_MULTIPLIER = 1.05f
        private const val SYNC_RATE_EPSILON = 0.0005f
    }
}
