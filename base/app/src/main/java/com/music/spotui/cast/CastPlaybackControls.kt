package com.music.spotui.cast

import com.music.spotui.di.LocalPlayer
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Cast playback controls and state sync: MEDIA_STATUS reconciliation, periodic position polling,
 * play/pause/seek commands, debounced receiver volume updates, and local position extrapolation.
 */
internal class CastPlaybackControls(
    private val state: CastPlaybackState,
) {
    var onMediaError: (Int, String) -> Unit = { _, _ -> }

    private val volumeLock = Any()
    private var pendingVolume: Double = Double.NaN
    private var volumeScheduled = false

    fun play() {
        state.wantPlaying = true
        state.worker.execute { command("PLAY") }
    }

    fun pause() {
        state.wantPlaying = false
        if (state.playerState == "PLAYING") {
            state.posMs = position()
            state.posAt = state.now()
        }
        state.worker.execute { command("PAUSE") }
    }

    fun seek(ms: Long) {
        state.posMs = ms.coerceAtLeast(0)
        state.posAt = state.now()
        if (state.loaded !== state.currentTrack()) state.startMs = state.posMs
        state.worker.execute {
            val id = state.mediaSessionId
            if (state.phase == CastPhase.READY && id >= 0 && state.loaded === state.currentTrack()) {
                state.send(CastProtocol.NS_MEDIA, CastProtocol.seek(state.nextRequestId(), id, ms))
            }
        }
    }

    fun scheduleVolume(clamped: Float) {
        val schedule = synchronized(volumeLock) {
            pendingVolume = clamped.toDouble()
            if (volumeScheduled) {
                false
            } else {
                volumeScheduled = true
                true
            }
        }
        if (schedule) {
            state.worker.schedule({
                val toSend = synchronized(volumeLock) {
                    volumeScheduled = false
                    val v = pendingVolume
                    pendingVolume = Double.NaN
                    v
                }
                if (!toSend.isNaN() && state.phase == CastPhase.READY) {
                    state.send(CastProtocol.NS_RECEIVER, CastProtocol.setVolume(state.nextRequestId(), toSend), CastProtocol.RECEIVER)
                }
            }, VOLUME_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
        }
    }

    fun resetVolume() {
        synchronized(volumeLock) { pendingVolume = Double.NaN }
    }

    fun position(): Long = if (state.playerState == "PLAYING") state.posMs + (state.now() - state.posAt) else state.posMs

    fun isPlaying(): Boolean = state.playerState == "PLAYING"

    fun playWhenReady(): Boolean = state.wantPlaying

    fun isBuffering(): Boolean = state.playerState == "BUFFERING" || (state.isActive() && state.loaded !== state.currentTrack())

    fun stateLabel(): String = "cast ${state.playerState.lowercase()}"

    fun mediaStatus(gen: Int, json: JSONObject) {
        val s = CastProtocol.media(json) ?: return
        val forLoad = json.optInt("requestId", 0).let { it != 0 && it == state.loadRequest }
        when {
            forLoad -> state.mediaSessionId = s.mediaSessionId
            // Waiting for the load's answer: the song before may still speak.
            state.mediaSessionId < 0 || s.mediaSessionId < state.mediaSessionId -> return
            // Loaded by another sender meanwhile: followed.
            s.mediaSessionId > state.mediaSessionId -> state.mediaSessionId = s.mediaSessionId
        }
        state.playerState = s.playerState
        state.posMs = s.positionMs
        state.posAt = state.now()
        if (s.playerState == "PLAYING") state.failures = 0
        if (state.settleAfterLoad && s.playerState != "IDLE") {
            state.settleAfterLoad = false
            if (state.wantPlaying && s.playerState == "PAUSED") command("PLAY")
            else if (!state.wantPlaying && s.playerState != "PAUSED") command("PAUSE")
        } else if (!state.settleAfterLoad) {
            // Paused or played from the device itself (or another phone): the app shows it.
            if (s.playerState == "PAUSED") state.wantPlaying = false
            if (s.playerState == "PLAYING") state.wantPlaying = true
        }
        if (s.playerState == "IDLE") {
            when (s.idleReason) {
                "FINISHED" -> if (state.finishedFor != s.mediaSessionId && state.loaded === state.currentTrack()) {
                    state.finishedFor = s.mediaSessionId
                    state.log("song ended on the device")
                    state.main.post { if (gen == state.generation && state.isActive()) LocalPlayer.castFinished() }
                }
                "ERROR" -> onMediaError(gen, "the device could not play the song")
            }
        }
        state.main.post { if (gen == state.generation && state.isActive()) LocalPlayer.castChanged() }
    }

    /** The device does not say where it is while it plays: asked every 5 s (the position between is counted here). */
    fun schedulePoll(gen: Int) {
        if (state.polling == gen) return
        state.polling = gen
        poll(gen)
    }

    private fun poll(gen: Int) {
        val delaySec = if (state.playerState == "PAUSED") POLL_PAUSED_SEC else POLL_PLAYING_SEC
        state.worker.schedule({
            if (gen != state.generation) return@schedule
            if (state.phase == CastPhase.READY && state.mediaSessionId >= 0 && state.playerState != "IDLE") {
                state.send(
                    CastProtocol.NS_MEDIA,
                    CastProtocol.type("GET_STATUS").put("mediaSessionId", state.mediaSessionId).put("requestId", state.nextRequestId()),
                )
            }
            poll(gen)
        }, delaySec, TimeUnit.SECONDS)
    }

    private fun command(type: String) {
        val id = state.mediaSessionId
        if (state.phase != CastPhase.READY || id < 0 || state.loaded !== state.currentTrack()) return
        state.send(CastProtocol.NS_MEDIA, CastProtocol.media(type, state.nextRequestId(), id))
    }

    private companion object {
        const val VOLUME_DEBOUNCE_MS = 80L
        const val POLL_PLAYING_SEC = 5L
        const val POLL_PAUSED_SEC = 15L
    }
}
