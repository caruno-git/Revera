/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

data class JamSyncTarget(
    val trackUri: String,
    val isrc: String? = null,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val serverTimestampMs: Long = 0L,
    val isPlaying: Boolean = false,
    val playbackRate: Float = 1.0f,
    val isAd: Boolean = false,
    val queue: List<JamQueueItem> = emptyList(),
    val revision: Long = 0L,
)

data class JamSyncStatusSnapshot(
    val active: Boolean = false,
    val driftMs: Long = 0L,
    val statusText: String? = null,
    val appliedRateMultiplier: Float = 1.0f,
)

/**
 * Shared playback synchronization engine driving both Spotify Local Mirror Jam and Revera Room
 * guest playback. Keeps local audio locked to an authoritative target timeline via a 150ms
 * bit-perfect deadband, smooth 0.98x..1.02x micro-rate drift nudging, and cooldown-protected
 * hard seeks on large discontinuities.
 */
class JamPlaybackSynchronizer(
    private val scope: CoroutineScope,
    private val playbackBridge: DesktopJamPlaybackBridge,
    private val logger: DesktopLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS,
) {
    private val lock = Any()
    private val reconcileLock = Any()
    private val clusterDeltaSamples = ArrayDeque<Long>(CLUSTER_DELTA_WINDOW)

    private var active: Boolean = false
    private var useServerClockDelta: Boolean = false
    private var externalClockOffsetMs: Long = 0L
    private var rollingClusterClockOffsetMs: Long = 0L
    private var currentTarget: JamSyncTarget? = null
    private var lastRevision: Long = -1L
    private var lastRequestedTrackUri: String? = null
    private var lastTrackSwitchAtMs: Long = 0L
    private var lastHardSeekAtMs: Long = Long.MIN_VALUE / 4
    private var tickJob: Job? = null

    private val _status = MutableStateFlow(JamSyncStatusSnapshot())
    val status: StateFlow<JamSyncStatusSnapshot> = _status.asStateFlow()

    fun start(useServerClockDelta: Boolean = false) {
        val oldJob: Job?
        synchronized(lock) {
            if (active) {
                this.useServerClockDelta = useServerClockDelta
                return
            }
            active = true
            this.useServerClockDelta = useServerClockDelta
            clusterDeltaSamples.clear()
            rollingClusterClockOffsetMs = 0L
            currentTarget = null
            lastRevision = -1L
            lastRequestedTrackUri = null
            lastTrackSwitchAtMs = 0L
            lastHardSeekAtMs = Long.MIN_VALUE / 4
            _status.value = JamSyncStatusSnapshot(active = true, statusText = "Connecting...")
            oldJob = tickJob
            tickJob = scope.launch {
                while (isActiveSync()) {
                    delay(tickIntervalMs)
                    if (!isActiveSync()) break
                    try {
                        reconcileTick()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.debug(TAG, "Sync tick skipped: ${e.message}")
                    }
                }
            }
        }
        oldJob?.cancel()
        playbackBridge.setListenSyncSuppressed(true)
    }

    fun setClockOffsetMs(offsetMs: Long) {
        synchronized(lock) {
            externalClockOffsetMs = offsetMs
        }
    }

    fun onTargetUpdated(target: JamSyncTarget, observedAtMs: Long = clockMs()) {
        val shouldReconcile = synchronized(lock) {
            if (!active) return
            if (target.revision > 0L && target.revision < lastRevision) return
            if (target.revision > 0L) lastRevision = target.revision
            if (useServerClockDelta && target.serverTimestampMs > 0L) {
                val sample = target.serverTimestampMs - observedAtMs
                if (clusterDeltaSamples.size >= CLUSTER_DELTA_WINDOW) {
                    clusterDeltaSamples.removeFirst()
                }
                clusterDeltaSamples.addLast(sample)
                val sorted = clusterDeltaSamples.sorted()
                rollingClusterClockOffsetMs = sorted[sorted.size / 2]
            }
            currentTarget = target
            true
        }
        if (shouldReconcile) {
            reconcileTick()
        }
    }

    fun reconcileTick() = synchronized(reconcileLock) { reconcileTickLocked() }

    private fun reconcileTickLocked() {
        val snapshot = synchronized(lock) {
            if (!active) return
            Triple(currentTarget, effectiveClockOffsetLocked(), lastRequestedTrackUri)
        }
        val target = snapshot.first ?: return
        val clockOffsetMs = snapshot.second
        val requestedUri = snapshot.third
        val nowMs = clockMs()

        if (target.isAd || target.trackUri.startsWith("spotify:ad:", ignoreCase = true)) {
            val local = playbackBridge.currentState()
            if (local.isPlaying) {
                playbackBridge.pause()
            }
            playbackBridge.setSyncRateMultiplier(1.0f)
            _status.value = JamSyncStatusSnapshot(
                active = true,
                driftMs = 0L,
                statusText = "Host playing ad",
                appliedRateMultiplier = 1.0f,
            )
            return
        }

        if (target.trackUri.isBlank()) {
            playbackBridge.setSyncRateMultiplier(1.0f)
            _status.value = JamSyncStatusSnapshot(
                active = true,
                driftMs = 0L,
                statusText = "Waiting for host track",
                appliedRateMultiplier = 1.0f,
            )
            return
        }

        val expectedPosMs = computeExpectedPositionMs(target, nowMs, clockOffsetMs)
        val local = playbackBridge.currentState()
        val localUri = local.currentTrack?.uri

        if (localUri != target.trackUri) {
            val shouldStartTrack = synchronized(lock) {
                val recentlyRequested = requestedUri == target.trackUri &&
                    (nowMs - lastTrackSwitchAtMs) < TRACK_SWITCH_RETRY_MS
                if (recentlyRequested) {
                    false
                } else {
                    lastRequestedTrackUri = target.trackUri
                    lastTrackSwitchAtMs = nowMs
                    lastHardSeekAtMs = nowMs
                    true
                }
            }
            if (shouldStartTrack) {
                val mainTrack = target.toDesktopAudioTrack()
                val queueTracks = buildList {
                    add(mainTrack)
                    target.queue
                        .filter { it.trackUri.isNotBlank() && it.trackUri != target.trackUri }
                        .forEach { add(it.toDesktopAudioTrack()) }
                }
                playbackBridge.setSyncRateMultiplier(1.0f)
                playbackBridge.playTrack(mainTrack, queueTracks, expectedPosMs)
                if (!target.isPlaying) {
                    playbackBridge.pause()
                }
                _status.value = JamSyncStatusSnapshot(
                    active = true,
                    driftMs = 0L,
                    statusText = if (target.isPlaying) "Syncing track..." else "Paused with host",
                    appliedRateMultiplier = 1.0f,
                )
            }
            return
        }

        synchronized(lock) {
            lastRequestedTrackUri = target.trackUri
        }

        if (!target.isPlaying) {
            if (local.isPlaying) {
                playbackBridge.pause()
            }
            playbackBridge.setSyncRateMultiplier(1.0f)
            val pausedDrift = local.positionMs - expectedPosMs
            if (abs(pausedDrift) > PAUSED_SEEK_THRESHOLD_MS && tryConsumeHardSeek(nowMs)) {
                playbackBridge.seekTo(expectedPosMs)
            }
            _status.value = JamSyncStatusSnapshot(
                active = true,
                driftMs = pausedDrift,
                statusText = "Paused with host",
                appliedRateMultiplier = 1.0f,
            )
            return
        }

        if (local.isBuffering) {
            playbackBridge.setSyncRateMultiplier(1.0f)
            _status.value = JamSyncStatusSnapshot(
                active = true,
                driftMs = 0L,
                statusText = "Buffering...",
                appliedRateMultiplier = 1.0f,
            )
            return
        }

        if (!local.isPlaying) {
            playbackBridge.resume()
        }

        val driftMs = local.positionMs - expectedPosMs
        val absDrift = abs(driftMs)
        val hardSeekThresholdMs = if (playbackBridge.isRemoteSpotifyTvActive()) {
            REMOTE_TV_HARD_SEEK_THRESHOLD_MS
        } else {
            LOCAL_HARD_SEEK_THRESHOLD_MS
        }

        when {
            absDrift <= LOCKED_DEADBAND_MS -> {
                playbackBridge.setSyncRateMultiplier(1.0f)
                _status.value = JamSyncStatusSnapshot(
                    active = true,
                    driftMs = driftMs,
                    statusText = "Synced",
                    appliedRateMultiplier = 1.0f,
                )
            }
            absDrift <= hardSeekThresholdMs -> applyDriftNudge(driftMs)
            else -> {
                if (tryConsumeHardSeek(nowMs)) {
                    playbackBridge.setSyncRateMultiplier(1.0f)
                    playbackBridge.seekTo(expectedPosMs)
                    _status.value = JamSyncStatusSnapshot(
                        active = true,
                        driftMs = driftMs,
                        statusText = "Resynced",
                        appliedRateMultiplier = 1.0f,
                    )
                } else {
                    applyDriftNudge(driftMs)
                }
            }
        }
    }

    fun stop() {
        val jobToCancel: Job?
        val wasActive = synchronized(lock) {
            val prev = active
            active = false
            currentTarget = null
            lastRequestedTrackUri = null
            lastRevision = -1L
            clusterDeltaSamples.clear()
            rollingClusterClockOffsetMs = 0L
            externalClockOffsetMs = 0L
            jobToCancel = tickJob
            tickJob = null
            prev
        }
        jobToCancel?.cancel()
        playbackBridge.setSyncRateMultiplier(1.0f)
        playbackBridge.setListenSyncSuppressed(false)
        if (wasActive || _status.value.active) {
            _status.value = JamSyncStatusSnapshot(active = false)
        }
    }

    private fun applyDriftNudge(driftMs: Long) {
        val multiplier = (1.0f - (driftMs / DRIFT_RATE_DIVISOR)).coerceIn(MIN_NUDGE_RATE, MAX_NUDGE_RATE)
        playbackBridge.setSyncRateMultiplier(multiplier)
        _status.value = JamSyncStatusSnapshot(
            active = true,
            driftMs = driftMs,
            statusText = "Adjusting (${driftMs}ms)",
            appliedRateMultiplier = multiplier,
        )
    }

    private fun isActiveSync(): Boolean = synchronized(lock) { active }

    private fun effectiveClockOffsetLocked(): Long =
        if (useServerClockDelta) rollingClusterClockOffsetMs else externalClockOffsetMs

    private fun tryConsumeHardSeek(nowMs: Long): Boolean = synchronized(lock) {
        if (nowMs - lastHardSeekAtMs < HARD_SEEK_COOLDOWN_MS) return false
        lastHardSeekAtMs = nowMs
        true
    }

    private fun computeExpectedPositionMs(target: JamSyncTarget, nowMs: Long, clockOffsetMs: Long): Long {
        val elapsedMs = if (target.isPlaying && target.serverTimestampMs > 0L) {
            val delta = nowMs + clockOffsetMs - target.serverTimestampMs
            (delta * target.playbackRate).toLong().coerceAtLeast(0L)
        } else {
            0L
        }
        val raw = target.positionMs + elapsedMs
        return if (target.durationMs > 0L) raw.coerceIn(0L, target.durationMs) else raw.coerceAtLeast(0L)
    }

    private fun JamSyncTarget.toDesktopAudioTrack(): DesktopAudioTrack {
        val id = trackUri.substringAfterLast(':').ifBlank { trackUri }
        return DesktopAudioTrack(
            id = id,
            uri = trackUri,
            title = title.ifBlank { "Unknown Track" },
            artist = artist,
            album = album,
            durationMs = durationMs.coerceAtLeast(0L),
            coverUrl = coverUrl?.takeIf { it.isNotBlank() },
            source = resolveJamTrackSource(trackUri),
            isrc = isrc?.takeIf { it.isNotBlank() },
        )
    }

    companion object {
        private const val TAG = "JamPlaybackSync"
        const val DEFAULT_TICK_INTERVAL_MS: Long = 500L
        const val LOCKED_DEADBAND_MS: Long = 150L
        const val LOCAL_HARD_SEEK_THRESHOLD_MS: Long = 850L
        const val REMOTE_TV_HARD_SEEK_THRESHOLD_MS: Long = 1_100L
        const val HARD_SEEK_COOLDOWN_MS: Long = 2_500L
        const val MIN_NUDGE_RATE: Float = 0.98f
        const val MAX_NUDGE_RATE: Float = 1.02f
        private const val DRIFT_RATE_DIVISOR: Float = 4_000f
        private const val PAUSED_SEEK_THRESHOLD_MS: Long = 1_500L
        private const val TRACK_SWITCH_RETRY_MS: Long = 3_500L
        private const val CLUSTER_DELTA_WINDOW: Int = 5
    }
}
