// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.engine.PlaybackMetrics
import app.myspoti.engine.PlayerEvent

/**
 * Translates Media3 [Player.Listener] callbacks into [PlayerEvent] emissions, drives the 250 ms
 * position ticker while audio is actually playing, and accumulates buffering/stall/seek metrics.
 */
@OptIn(UnstableApi::class)
internal class Media3PlaybackTracker(
    private val handler: Handler,
    private val exoProvider: () -> ExoPlayer,
    private val currentItem: () -> CdnItem?,
    private val hasPendingLoads: () -> Boolean,
    private val wantsPlay: () -> Boolean,
    private val clearWantsPlay: () -> Unit,
    private val onPlayerPause: () -> ((String) -> Unit)?,
    private val emit: (PlayerEvent) -> Unit,
    private val log: (String) -> Unit,
) : Player.Listener {
    private var mediaGeneration = 0L
    private var activeMediaId: String? = null
    private var loadedSent = false
    private var endedSent = false
    private var status: Status? = null
    private var seekPending = false
    private var loadAtMs = 0L

    // Metrics, read from the engine's thread.
    @Volatile private var initialBufferingMs = 0L
    @Volatile private var stallStartMs = 0L
    @Volatile private var stalls = 0
    @Volatile private var stalledMs = 0L
    @Volatile private var maxStalledMs = 0L
    @Volatile private var seekStartMs = 0L
    @Volatile private var seekRebufferingMs = 0L

    private enum class Status { PLAYING, PAUSED, BUFFERING }

    private fun currentMediaMatches(): Boolean =
        activeMediaId != null && exoProvider().currentMediaItem?.mediaId == activeMediaId

    private fun position(): Long = exoProvider().currentPosition.coerceAtLeast(0)

    private val ticker = object : Runnable {
        override fun run() {
            if (currentItem() != null && currentMediaMatches() && !hasPendingLoads() && exoProvider().isPlaying) {
                emit(PlayerEvent.Position(position()))
                // A track that starts on time, at most 250 ms between reports (the core asks for <= 500).
                handler.postDelayed(this, 250)
            }
        }
    }

    fun beginLoad(item: CdnItem, nowMs: Long): String {
        loadedSent = false
        endedSent = false
        status = null
        seekPending = false
        initialBufferingMs = 0
        stallStartMs = 0
        stalls = 0
        stalledMs = 0
        maxStalledMs = 0
        seekStartMs = 0
        seekRebufferingMs = 0
        loadAtMs = nowMs
        item.loadedAtMs = nowMs
        val mediaId = "${item.media.fileId}:${++mediaGeneration}"
        activeMediaId = mediaId
        return mediaId
    }

    fun markPausedConfirmed() {
        status = Status.PAUSED
        emit(PlayerEvent.Paused(position()))
    }

    fun markPlayingConfirmed() {
        status = Status.PLAYING
        emit(PlayerEvent.Playing(position()))
    }

    fun markSeekStarted(nowMs: Long) {
        seekPending = true
        seekStartMs = nowMs
        endedSent = false
    }

    fun clearOnStop() {
        activeMediaId = null
        handler.removeCallbacks(ticker)
        status = null
    }

    fun stopTicker() {
        handler.removeCallbacks(ticker)
    }

    fun samplePlaybackState() {
        onPlaybackStateChanged(exoProvider().playbackState)
    }

    fun metrics(item: CdnItem?): PlaybackMetrics {
        if (item == null) return PlaybackMetrics()
        val ongoing = stallStartMs.takeIf { it > 0 }?.let { System.currentTimeMillis() - it } ?: 0
        return PlaybackMetrics(
            totalBytes = item.totalBytes.get(),
            firstBytesLatencyMs = item.firstBytesLatencyMs,
            initialBufferingMs = initialBufferingMs,
            stalls = stalls,
            stalledMs = stalledMs + ongoing,
            maxStalledMs = maxOf(maxStalledMs, ongoing),
            seekRebufferingMs = seekRebufferingMs,
            bandwidthAvgBps = item.bandwidthBps(),
            segmentsFetched = item.segmentsFetched.get(),
        )
    }

    private fun seeked() {
        if (!seekPending) return
        seekPending = false
        if (seekStartMs > 0) seekRebufferingMs += System.currentTimeMillis() - seekStartMs
        seekStartMs = 0
        emit(PlayerEvent.Seeked(position()))
    }

    /** One status from Media3's three flags: what Spotify is told depends on audio really playing. */
    private fun evaluate() {
        val exo = exoProvider()
        if (currentItem() == null || !currentMediaMatches() || hasPendingLoads() ||
            exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED
        ) return
        val s = when {
            exo.isPlaying -> Status.PLAYING
            !exo.playWhenReady || exo.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE -> Status.PAUSED
            else -> Status.BUFFERING
        }
        if (s == status) return
        status = s
        val pos = position()
        when (s) {
            Status.PLAYING -> {
                if (loadAtMs > 0) {
                    log("first audio ${System.currentTimeMillis() - loadAtMs} ms after load, at $pos ms")
                    loadAtMs = 0
                }
                emit(PlayerEvent.Playing(pos))
                handler.removeCallbacks(ticker)
                handler.postDelayed(ticker, 250)
            }
            Status.PAUSED -> {
                handler.removeCallbacks(ticker)
                emit(PlayerEvent.Paused(pos))
            }
            Status.BUFFERING -> {
                handler.removeCallbacks(ticker)
                emit(PlayerEvent.Buffering(pos))
            }
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        val item = currentItem() ?: return
        val exo = exoProvider()
        if (!currentMediaMatches() || hasPendingLoads() || state != exo.playbackState) return
        val now = System.currentTimeMillis()
        when (state) {
            Player.STATE_READY -> {
                if (!loadedSent) {
                    loadedSent = true
                    initialBufferingMs = now - item.loadedAtMs
                    emit(PlayerEvent.Loaded(exo.duration.takeIf { it != C.TIME_UNSET } ?: item.media.durationMs))
                }
                if (stallStartMs > 0) {
                    val d = now - stallStartMs
                    stalledMs += d
                    maxStalledMs = maxOf(maxStalledMs, d)
                    stallStartMs = 0
                }
                seeked()
            }
            Player.STATE_BUFFERING -> if (loadedSent && !seekPending && exo.playWhenReady) {
                stalls++
                stallStartMs = now
            }
            Player.STATE_ENDED -> if (!endedSent) {
                endedSent = true
                handler.removeCallbacks(ticker)
                status = null
                val end = exo.duration.takeIf { it != C.TIME_UNSET } ?: position()
                log("ended at $end ms")
                emit(PlayerEvent.Ended(end))
            }
        }
        evaluate()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) = evaluate()

    override fun onPlaybackSuppressionReasonChanged(reason: Int) = evaluate()

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        val exo = exoProvider()
        if (!playWhenReady && currentItem() != null && currentMediaMatches() && !exo.playWhenReady && wantsPlay()) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            ) {
                clearWantsPlay()
            }
            when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> onPlayerPause()?.invoke("audio focus lost")
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> onPlayerPause()?.invoke("audio becoming noisy")
            }
        }
        evaluate()
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        // A seek inside buffered data may not leave READY: report it once the position moved.
        val mediaId = activeMediaId
        val exo = exoProvider()
        if (reason == Player.DISCONTINUITY_REASON_SEEK && mediaId != null && currentMediaMatches() && exo.playbackState == Player.STATE_READY) {
            handler.post {
                if (mediaId == activeMediaId && currentMediaMatches() && !hasPendingLoads() && exo.playbackState == Player.STATE_READY) {
                    seeked()
                }
            }
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        val exo = exoProvider()
        if (currentItem() == null || !currentMediaMatches() || exo.playerError != error) return
        val why = generateSequence(error.cause) { it.cause }.mapNotNull { it.message }.firstOrNull() ?: error.message
        log("error ${error.errorCodeName}: $why")
        handler.removeCallbacks(ticker)
        status = null
        emit(PlayerEvent.Error("${error.errorCodeName}: $why", position()))
    }
}
