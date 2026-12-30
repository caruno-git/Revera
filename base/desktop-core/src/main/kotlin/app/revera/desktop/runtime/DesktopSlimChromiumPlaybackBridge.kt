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
import app.revera.desktop.host.SpotifyTvDrmError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
    private val onStalledTrackFallback: (suspend (DesktopAudioTrack, Long, List<DesktopAudioTrack>, Long) -> Unit)? = null,
    private val onDrmError: ((SpotifyTvDrmError) -> Unit)? = null,
    private val onBeforeRemotePlay: (suspend () -> Unit)? = null,
    private val adStallRecoveryDelayMs: Long = DEFAULT_AD_STALL_RECOVERY_DELAY_MS,
    private val trackStallRecoveryDelayMs: Long = DEFAULT_TRACK_STALL_RECOVERY_DELAY_MS,
    private val widevineCooldownMs: Long = DEFAULT_WIDEVINE_COOLDOWN_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val transport: RemoteSpotifyTvTransport? = remoteTransport ?: host?.let(::HostRemoteSpotifyTvTransport)
    private val active = AtomicBoolean(false)
    private val sessionGen = AtomicLong(0L)
    private val activeCommandGen = AtomicLong(0L)
    private val remoteClock = DesktopRemotePlaybackClock(clockMs = clockMs)
    private val seekCoalescer = DesktopRemoteSeekCoalescer()
    private val remoteVolumeSync = DesktopRemoteVolumeSync(scope = scope, clockMs = clockMs) { level ->
        val t = transport ?: throw IllegalStateException("Spotify TV transport unavailable")
        val p = t.player.value?.takeIf { t.isPlayerReady(it).value } ?: throw IllegalStateException("Spotify TV player not ready")
        p.setVolume(level)
    }
    private val autoplayDriver: DesktopSpotifyTvAutoplayDriver? = createSpotifyTvAutoplayDriver(
        scope = scope, settingsStore = settingsStore, autoplaySession = autoplaySession,
        autoplayRecommender = autoplayRecommender, recommendOverride = recommendOverride,
        logger = logger, activeProvider = { active.get() }, autoplaySuppressedProvider = autoplaySuppressedProvider,
    )
    @Volatile private var syncRateMultiplier: Float = 1.0f
    @Volatile private var lastMusicContextUri: Uri? = null
    @Volatile private var lastMusicTrackUri: Uri? = null
    @Volatile private var lastMusicOrder: List<Uri>? = null
    @Volatile private var lastSeedTracks: List<DesktopAudioTrack> = emptyList()
    @Volatile private var lastObservedNextTrackUri: Uri? = null
    @Volatile private var lastAdRecoveryUri: String? = null
    @Volatile private var stalledTrackUri: String? = null
    @Volatile private var stalledTrackAttempts: Int = 0
    @Volatile private var stalledTrackPosMs: Long = 0L
    @Volatile private var midTrackAnchorUri: String? = null
    @Volatile private var midTrackAnchorPosMs: Long = -1L
    @Volatile private var midTrackAnchorSinceMs: Long = 0L
    @Volatile private var widevineRateLimitedUntilMs: Long = 0L
    @Volatile private var widevineErrorStreak: Int = 0
    @Volatile private var midTrackWatchdogJob: Job? = null
    private var observeJob: Job? = null

    val isUsingRemote: Boolean
        get() = active.get()

    fun isWidevineRateLimited(): Boolean = clockMs() < widevineRateLimitedUntilMs

    fun startObserving() {
        val activeTransport = transport ?: return
        observeJob?.cancel()
        observeJob = scope.launch {
            activeTransport.player.collectLatest { player ->
                if (player == null) {
                    active.set(false)
                    syncRateMultiplier = 1.0f
                    resetMidTrackAnchor()
                    autoplayDriver?.onDeactivated()
                    remoteVolumeSync.resetInboundSession()
                    return@collectLatest
                }
                launch { observeInboundVolume(activeTransport, player) }
                launch { observeRemotePlayerState(activeTransport, player) }
                launch { observeDrmErrors(activeTransport, player) }
            }
        }
    }

    fun shouldRouteTrack(track: DesktopAudioTrack): Boolean {
        if (isWidevineRateLimited()) return false
        val settings = settingsStore.current()
        if (!settings.slimChromiumSpotifyAudio || !canUseHostNowOrWait()) return false
        if (librespotService?.isPremiumReady == true) return false
        if (!track.uri.startsWith("spotify:") || !track.localPath.isNullOrBlank()) return false
        val effectiveOverride = track.sourceExtensionId?.takeIf { it.isNotBlank() }
            ?: settings.perTrackSourceOverrides[track.id]?.takeIf { it.isNotBlank() }
        return isEligibleOverride(effectiveOverride)
    }

    fun shouldRouteContext(uri: Uri, startTrackUri: Uri?): Boolean {
        if (isWidevineRateLimited()) return false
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
        commandGen: Long = 0L,
        isCurrentCommand: () -> Boolean = { true },
    ): Boolean {
        val activeTransport = transport ?: return false
        if (!activeTransport.isReady && activeTransport.isStartingOrDownloading) {
            activeTransport.awaitReady(waitTimeoutMs)
        }
        if (!isCurrentCommand()) return false
        val player = activeTransport.player.value?.takeIf { activeTransport.isPlayerReady(it).value } ?: return false
        val mySession = sessionGen.incrementAndGet()
        activeCommandGen.set(commandGen)
        return try {
            active.set(true)
            onBeforeRemotePlay?.invoke()
            audioEngine.pause()
            if (!isCurrentCommand() || sessionGen.get() != mySession) {
                if (!active.get()) silenceRemoteSpotifyTvPlayer(player)
                return false
            }
            seekCoalescer.cancelPending(); remoteClock.clearSeekHold()
            if (player is DesktopSpotifyTvPlayer && (player.localMute || player.mirroring)) {
                runRemoteSafely("clear mirror mode") { player.setLocalMute(false); player.setMirroring(false) }
            }
            if (!uri.startsWith("spotify:ad:")) {
                stalledTrackUri = null; stalledTrackAttempts = 0; stalledTrackPosMs = 0L
                resetMidTrackAnchor()
                lastMusicContextUri = uri
                lastMusicTrackUri = startTrackUri ?: uri.takeIf { it.startsWith("spotify:track:") }
                lastMusicOrder = order
                if (seedTracks.isNotEmpty()) lastSeedTracks = seedTracks
                if (resetAutoplayContext) {
                    val targetUri = startTrackUri ?: uri
                    val startIndex = seedTracks.indexOfFirst { it.uri == targetUri }.takeIf { it >= 0 } ?: 0
                    autoplayDriver?.onContextStarted(uri, seedTracks, startIndex)
                        ?: autoplaySession?.resetForContext(uri, seedTracks, startIndex)
                }
            }
            syncVolumeToRemotePlayer(player, playbackProvider())
            player.play(uri, startTrackUri, positionMs = positionMs.takeIf { it > 0L }, order = order)
            if (!isCurrentCommand() || sessionGen.get() != mySession) {
                if (!active.get()) silenceRemoteSpotifyTvPlayer(player)
                return false
            }
            true
        } catch (e: CancellationException) {
            if (sessionGen.get() == mySession) {
                active.set(false)
                autoplayDriver?.onDeactivated()
                withContext(NonCancellable) { silenceRemoteSpotifyTvPlayer(player) }
            }
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Spotify TV play failed, falling back to native engine: ${e.message}")
            if (sessionGen.get() == mySession) {
                active.set(false)
                autoplayDriver?.onDeactivated()
                silenceRemoteSpotifyTvPlayer(player)
            }
            false
        }
    }

    private fun canUseHostNowOrWait(): Boolean =
        transport?.let { it.isReady || it.isStartingOrDownloading } == true

    private fun isEligibleOverride(overrideId: String?): Boolean =
        overrideId.isNullOrBlank() || overrideId == DesktopSlimChromiumAudioHost.PROVIDER_ID ||
            (overrideId == DesktopLibrespotService.PROVIDER_ID && librespotService?.isPremiumReady != true)

    suspend fun deactivateAndPause(force: Boolean = false) { deactivateAndPauseInternal(force) }

    private suspend fun deactivateAndPauseInternal(force: Boolean = false): Boolean {
        seekCoalescer.cancelPending(); remoteClock.clearSeekHold()
        sessionGen.incrementAndGet()
        val wasActive = active.getAndSet(false)
        midTrackWatchdogJob?.cancel()
        midTrackWatchdogJob = null
        resetMidTrackAnchor()
        autoplayDriver?.onDeactivated()
        val prevSync = syncRateMultiplier
        syncRateMultiplier = 1.0f
        if (abs(prevSync - 1.0f) >= SYNC_RATE_EPSILON) {
            val dsp = audioEngine.dspConfig.value
            runRemoteSafely("reset playback rate") {
                transport?.setPlaybackRate(dsp.speed.coerceIn(0.5f, 2.0f), !dsp.linkPitchToSpeed)
            }
        }
        if (!wasActive && !force) return false
        val activeTransport = transport ?: return wasActive
        val p = activeTransport.player.value?.takeIf { activeTransport.isPlayerReady(it).value } ?: return wasActive
        runRemoteSafely("pause remote player") {
            if (force) silenceRemoteSpotifyTvPlayer(p) else p.pause()
        }
        return wasActive
    }

    fun readyRemotePlayer(): Player? {
        if (!active.get()) return null
        val activeTransport = transport ?: return null
        return activeTransport.player.value?.takeIf { activeTransport.isPlayerReady(it).value }
    }

    suspend fun nextOrAutoplay(): Boolean {
        seekCoalescer.cancelPending(); remoteClock.clearSeekHold()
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
        val (effectiveSpeed, preservesPitch) = computeSpotifyTvEffectiveRate(audioEngine.dspConfig.value, clamped, SYNC_RATE_EPSILON)
        scope.launch {
            runRemoteSafely("apply sync rate") {
                activeTransport.setPlaybackRate(effectiveSpeed, preservesPitch = preservesPitch)
            }
        }
    }

    fun markLocalSeek(clampedMs: Long, fromMs: Long = -1L) {
        remoteClock.onLocalSeek(clampedMs, fromMs)
        if (midTrackAnchorUri != null) midTrackAnchorSinceMs = clockMs()
    }

    suspend fun seekRemote(positionMs: Long, onOptimisticPosition: (Long) -> Unit): Boolean =
        executeCoalescedSpotifyTvSeek(
            isActive = { active.get() }, readyPlayer = ::readyRemotePlayer, playbackProvider = playbackProvider,
            markLocalSeek = ::markLocalSeek, clearSeekHold = remoteClock::clearSeekHold,
            refreshRemote = { p -> runRemoteSafely("refresh after failed seek") { transport?.refreshState(p) } },
            seekCoalescer = seekCoalescer, logger = logger, tag = TAG,
            positionMs = positionMs, onOptimisticPosition = onOptimisticPosition,
        )

    fun onLocalVolumeChanged(clamped: Float, muted: Boolean = false) {
        remoteVolumeSync.markLocalWrite()
        if (!active.get() && transport?.isReady != true) return
        remoteVolumeSync.enqueueOutbound(if (muted) 0.0 else clamped.toDouble())
    }

    fun onLocalMutedChanged(volume: Float, muted: Boolean) {
        remoteVolumeSync.markLocalWrite()
        if (!active.get() && transport?.isReady != true) return
        remoteVolumeSync.enqueueOutbound(if (muted) 0.0 else volume.toDouble())
    }

    suspend fun onDspChanged(config: DesktopDspConfig) {
        if (!active.get()) return
        val (speed, preservesPitch) = computeSpotifyTvEffectiveRate(config, syncRateMultiplier, SYNC_RATE_EPSILON)
        transport?.setPlaybackRate(speed, preservesPitch)
    }

    fun close() {
        seekCoalescer.cancelPending()
        midTrackWatchdogJob?.cancel(); midTrackWatchdogJob = null
        observeJob?.cancel(); observeJob = null
        autoplayDriver?.onDeactivated()
        remoteVolumeSync.close()
    }

    private suspend fun observeDrmErrors(transport: RemoteSpotifyTvTransport, player: Player) {
        transport.drmErrors(player).collect { err ->
            onDrmError?.invoke(err)
            if (err.status == 429) {
                widevineRateLimitedUntilMs = clockMs() + computeNextWidevineCooldownMs(
                    baseCooldownMs = widevineCooldownMs,
                    streak = ++widevineErrorStreak,
                    maxCooldownMs = MAX_WIDEVINE_COOLDOWN_MS,
                )
            }
            if (!active.get()) return@collect
            val cur = playbackProvider()
            val fallbackTrack = resolveSpotifyTvFallbackTrack(cur, player, err.uri, lastMusicTrackUri, lastSeedTracks)
                ?: return@collect
            val resumePosMs = resolveDrmFallbackResumePosMs(err, cur, fallbackTrack)
            val upcoming = resolveSpotifyTvUpcomingQueue(cur, player, fallbackTrack, lastSeedTracks)
            logger.warn(TAG, "Spotify TV DRM error (${err.status}/${err.reason}) at ${resumePosMs}ms for ${fallbackTrack.uri}; switching to native engine (${upcoming.size + 1} track(s))")
            triggerNativeFallback(fallbackTrack, resumePosMs, upcoming)
        }
    }

    private suspend fun observeInboundVolume(transport: RemoteSpotifyTvTransport, player: Player) {
        transport.isPlayerReady(player).collectLatest { isReady ->
            if (!isReady) {
                remoteVolumeSync.resetInboundSession()
                return@collectLatest
            }
            val (effectiveSpeed, preservesPitch) = computeSpotifyTvEffectiveRate(audioEngine.dspConfig.value, syncRateMultiplier, SYNC_RATE_EPSILON)
            transport.setPlaybackRate(effectiveSpeed, preservesPitch)
            syncVolumeToRemotePlayer(player, playbackProvider())
            while (true) {
                delay(remoteVolumeSync.nextPollIntervalMs(player.state.value))
                val cur = playbackProvider()
                if (active.get() && remoteVolumeSync.shouldPollInbound(player.state.value)) {
                    remoteVolumeSync.pollInbound(player, cur.volume, cur.muted)
                        ?.let { (v, m) -> onApplyRemoteVolumeUi(v, m) }
                }
            }
        }
    }

    private suspend fun observeRemotePlayerState(transport: RemoteSpotifyTvTransport, player: Player) {
        combine(player.state, player.queue, transport.isPlayerStalled(player)) { remote, queue, stalled ->
            Triple(remote, queue, stalled)
        }.collectLatest { (remote, queue, stalled) ->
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
                    if (!remote.isPaused && remote.positionMs >= HEALTHY_WIDEVINE_RESET_POS_MS) widevineErrorStreak = 0
                    remote.item?.uri?.takeIf { it.startsWith("spotify:track:") }?.let { lastMusicTrackUri = it }
                    remote.contextUri?.takeIf { it.startsWith("spotify:") && !it.startsWith("spotify:ad:") }?.let { lastMusicContextUri = it }
                    remote.next?.uri?.takeIf { it.startsWith("spotify:track:") }?.let { lastObservedNextTrackUri = it }
                }
                remoteClock.onRemoteState(remote)
                val cur = playbackProvider()
                val effectiveQueue = queue ?: player.queue.value
                val mapped = buildSpotifyTvPlaybackState(remote, effectiveQueue, cur, audioEngine.dspConfig.value, lastSeedTracks)
                val eff = remoteClock.heldTargetMs()?.let { mapped.copy(positionMs = it) } ?: mapped
                onPublishRemoteState(eff, true)
                if (active.get()) autoplayDriver?.onRemoteState(player, remote, effectiveQueue, mapped)
                val currentTrackUri = remote.item?.uri?.takeIf { it.startsWith("spotify:track:") }
                if (!isAd && stalledTrackUri != null) {
                    val progressed = currentTrackUri != stalledTrackUri ||
                        if (stalledTrackPosMs <= 0L) !remote.isBuffering || remote.positionMs > 0L
                        else abs(remote.positionMs - stalledTrackPosMs) >= MID_TRACK_PROGRESS_EPSILON_MS
                    if (progressed) { stalledTrackUri = null; stalledTrackAttempts = 0; stalledTrackPosMs = 0L }
                }
                val itemDurationMs = remote.item?.durationMs ?: 0L
                val midTrackUri = currentTrackUri?.takeIf {
                    !isAd && !remote.isPaused && remote.positionMs > 0L &&
                        itemDurationMs > 0L && remote.positionMs < itemDurationMs - MID_TRACK_END_MARGIN_MS
                }
                if (midTrackUri != null) {
                    if (midTrackAnchorUri != midTrackUri || abs(remote.positionMs - midTrackAnchorPosMs) >= MID_TRACK_PROGRESS_EPSILON_MS) {
                        midTrackAnchorUri = midTrackUri; midTrackAnchorPosMs = remote.positionMs; midTrackAnchorSinceMs = clockMs()
                    }
                } else if (isAd || remote.isPaused || currentTrackUri != midTrackAnchorUri) {
                    resetMidTrackAnchor()
                }
                if (adBlockOn && isAd && !remote.isPaused && (remote.isBuffering || remote.next == null)) {
                    val adUri = remote.item?.uri.orEmpty()
                    val initialAdPos = remote.positionMs
                    if (adUri.isNotBlank() && lastAdRecoveryUri != adUri) {
                        delay(adStallRecoveryDelayMs)
                        val latest = player.state.value
                        val stillStuckOnSameAd = active.get() && latest?.item?.uri == adUri && !latest.isPaused &&
                            ((latest.isBuffering && latest.positionMs == 0L) ||
                                (latest.next == null && abs(latest.positionMs - initialAdPos) < 500L))
                        if (stillStuckOnSameAd) {
                            lastAdRecoveryUri = adUri
                            val nextTrack = latest.next?.uri?.takeIf { it.startsWith("spotify:track:") }
                                ?: lastObservedNextTrackUri?.takeIf { it != lastMusicTrackUri }
                                ?: resolveNextSpotifyTvTrackFromOrder(lastMusicOrder, lastMusicTrackUri)
                                ?: lastMusicTrackUri
                            val recoveryCtx = lastMusicContextUri?.takeIf { !it.startsWith("spotify:ad:") }
                            logger.warn(TAG, "Spotify TV ad stalled ($adUri), recovering to ${nextTrack ?: recoveryCtx}")
                            runRemoteSafely("recover stalled ad") { playRecoveredSpotifyTvTrack(player, recoveryCtx, nextTrack, lastMusicOrder) }
                            return@collectLatest
                        }
                    }
                }
                if (!isAd && !remote.isPaused && remote.isBuffering && remote.positionMs == 0L) {
                    val trackUri = remote.item?.uri?.takeIf { it.startsWith("spotify:track:") }.orEmpty()
                    if (trackUri.isNotBlank()) {
                        if (stalledTrackUri != trackUri) { stalledTrackUri = trackUri; stalledTrackAttempts = 0; stalledTrackPosMs = 0L }
                        if (stalledTrackAttempts < 2) {
                            delay(trackStallRecoveryDelayMs)
                            val latest = player.state.value
                            val stillStalled = active.get() && latest?.item?.uri == trackUri &&
                                !latest.isPaused && latest.isBuffering && latest.positionMs == 0L
                            if (stillStalled) {
                                handleConfirmedTrackStall(transport, player, trackUri, 0L, eff, mapped.currentTrack)
                                return@collectLatest
                            }
                        }
                    }
                }
                coroutineScope {
                    if (midTrackUri != null) {
                        midTrackWatchdogJob = launch {
                            monitorMidTrackStall(transport, player, midTrackUri, midTrackAnchorPosMs, eff)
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
    }

    private suspend fun monitorMidTrackStall(
        transport: RemoteSpotifyTvTransport,
        player: Player,
        trackUri: String,
        anchorPosMs: Long,
        snapshotState: DesktopPlaybackState,
    ) {
        while (active.get()) {
            val elapsed = (clockMs() - midTrackAnchorSinceMs).coerceAtLeast(0L)
            delay((trackStallRecoveryDelayMs - elapsed).coerceAtLeast(1L))
            if (!active.get()) return
            runRemoteSafely("verify mid-track progress") { transport.refreshState(player) }
            val latest = player.state.value ?: return
            val dur = latest.item?.durationMs ?: 0L
            val stillFrozen = active.get() && latest.item?.uri == trackUri && !latest.isPaused &&
                latest.positionMs > 0L && abs(latest.positionMs - anchorPosMs) < MID_TRACK_PROGRESS_EPSILON_MS &&
                dur > 0L && latest.positionMs < dur - MID_TRACK_END_MARGIN_MS
            if (!stillFrozen) return
            if (stalledTrackUri != trackUri) {
                stalledTrackUri = trackUri
                stalledTrackAttempts = 0
                stalledTrackPosMs = anchorPosMs
            } else if (stalledTrackPosMs <= 0L) {
                stalledTrackPosMs = anchorPosMs
            }
            val retried = handleConfirmedTrackStall(
                transport = transport, player = player, trackUri = trackUri,
                positionMs = maxOf(latest.positionMs, stalledTrackPosMs),
                snapshotState = snapshotState, fallbackTrackHint = snapshotState.currentTrack,
            )
            if (!retried) return
        }
    }

    private suspend fun handleConfirmedTrackStall(
        transport: RemoteSpotifyTvTransport,
        player: Player,
        trackUri: String,
        positionMs: Long,
        snapshotState: DesktopPlaybackState,
        fallbackTrackHint: DesktopAudioTrack?,
    ): Boolean {
        val attempt = ++stalledTrackAttempts
        if (attempt == 1) {
            logger.warn(TAG, "Spotify TV track stalled at ${positionMs}ms ($trackUri), resetting Harmony cache and retrying")
            midTrackAnchorSinceMs = clockMs()
            runRemoteSafely("reset stalled Harmony cache") { transport.resetContentCache(player) }
            replayStalledTrack(player, trackUri, positionMs = positionMs.takeIf { it > 0L })
            return true
        }
        val fallbackTrack = resolveSpotifyTvFallbackTrack(snapshotState, player, trackUri, lastMusicTrackUri, lastSeedTracks)
            ?: fallbackTrackHint ?: return false
        val resumePos = maxOf(positionMs, stalledTrackPosMs)
        val upcoming = resolveSpotifyTvUpcomingQueue(snapshotState, player, fallbackTrack, lastSeedTracks)
        logger.warn(TAG, "Spotify TV track still stalled at ${resumePos}ms ($trackUri), falling back to native engine")
        triggerNativeFallback(fallbackTrack, resumePos, upcoming)
        return false
    }

    private suspend fun replayStalledTrack(player: Player, trackUri: String, positionMs: Long?) {
        val recoveryCtx = lastMusicContextUri?.takeIf { !it.startsWith("spotify:ad:") }
        runRemoteSafely("replay stalled track") {
            if (recoveryCtx != null && !recoveryCtx.startsWith("spotify:track:")) {
                player.play(recoveryCtx, trackUri = trackUri, positionMs = positionMs, order = lastMusicOrder)
            } else {
                player.play(trackUri, trackUri = null, positionMs = positionMs, order = lastMusicOrder)
            }
        }
    }

    private suspend fun triggerNativeFallback(
        fallbackTrack: DesktopAudioTrack,
        resumePositionMs: Long,
        upcomingQueue: List<DesktopAudioTrack>,
    ) {
        val fallbackHandler = onStalledTrackFallback ?: return
        val expectedCommandGen = activeCommandGen.get()
        if (!deactivateAndPauseInternal(force = true)) return
        scope.launch {
            try {
                fallbackHandler(fallbackTrack, resumePositionMs, upcomingQueue, expectedCommandGen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Native fallback failed for ${fallbackTrack.uri}: ${e.message}")
            }
        }
    }

    private suspend fun syncVolumeToRemotePlayer(player: Player, cur: DesktopPlaybackState) {
        val target = if (cur.muted) 0.0 else cur.volume.coerceIn(0f, 1f).toDouble()
        remoteVolumeSync.markLocalWrite()
        try { player.setVolume(target); remoteVolumeSync.recordDispatched(target) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { logger.debug(TAG, "Spotify TV initial volume sync failed: ${e.message}"); remoteVolumeSync.enqueueOutbound(target) }
    }

    private fun resetMidTrackAnchor() {
        midTrackAnchorUri = null
        midTrackAnchorPosMs = -1L
        midTrackAnchorSinceMs = 0L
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

    companion object {
        private const val TAG = "SpotifyTvPlayback"
        private const val READY_WAIT_TIMEOUT_MS = 12_000L
        internal const val DEFAULT_AD_STALL_RECOVERY_DELAY_MS = 4_000L
        internal const val DEFAULT_TRACK_STALL_RECOVERY_DELAY_MS = 5_500L
        internal const val DEFAULT_WIDEVINE_COOLDOWN_MS = 5L * 60_000L
        private const val MAX_WIDEVINE_COOLDOWN_MS = 30L * 60_000L
        private const val HEALTHY_WIDEVINE_RESET_POS_MS = 15_000L
        private const val MID_TRACK_END_MARGIN_MS = 2_000L
        private const val MID_TRACK_PROGRESS_EPSILON_MS = 250L
        private const val MIN_SYNC_MULTIPLIER = 0.95f
        private const val MAX_SYNC_MULTIPLIER = 1.05f
        private const val SYNC_RATE_EPSILON = 0.0005f
    }
}
