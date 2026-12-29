package com.music.spotui.cast

import android.os.Handler
import android.os.SystemClock
import app.myspoti.engine.R
import app.myspoti.spotify.bridge.LogMask
import com.music.spotui.data.local.LocalTrack
import org.json.JSONObject
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

internal enum class CastPhase { NONE, LAUNCHING, RECONNECTING, READY }

/**
 * Shared protocol and playback state for [CastPlayback].
 * Worker-thread fields are mutated exclusively on [worker]; `@Volatile` fields are read from the main thread.
 */
internal class CastPlaybackState(
    val main: Handler,
    val worker: ScheduledExecutorService,
    val currentTrack: () -> LocalTrack?,
    val isActive: () -> Boolean,
    val onActivated: () -> Unit,
    val onVolumeReported: (Float) -> Unit,
    val onStopFromWorker: (Int?) -> Unit,
    val onToast: (Int) -> Unit,
    val onLog: (String) -> Unit,
) {
    // ── Worker-thread state ──
    var channel: CastChannel? = null
    var phase: CastPhase = CastPhase.NONE
    var session: CastProtocol.App? = null
    var requestId: Int = 0
    var loadRequest: Int = -1
    var mediaSessionId: Int = -1
    var finishedFor: Int = -1
    /** After a load: the play state the user wants is set once the device has the song. */
    var settleAfterLoad: Boolean = false
    /** The song the device has (its LOAD sent). */
    var loaded: LocalTrack? = null
    var failures: Int = 0
    var reconnects: Int = 0
    var launchRequest: Int = -1
    var launchAnswered: Boolean = false
    /** The media server restarted on another address at the last connection. */
    var serverMoved: Boolean = false
    /** The generation whose status polling runs. */
    var polling: Int = -1

    // ── Read from the main thread ──
    /** Each start and end makes a new generation: what an older one left running stops. */
    @Volatile var generation: Int = 0
    /** Where to start the current track when its load is still to be sent. */
    @Volatile var startMs: Long = 0L
    @Volatile var wantPlaying: Boolean = false
    @Volatile var playerState: String = "IDLE"
    @Volatile var posMs: Long = 0L
    @Volatile var posAt: Long = 0L

    fun nextGeneration(): Int = ++generation

    fun nextRequestId(): Int = ++requestId

    fun send(namespace: String, json: JSONObject, destination: String? = null) {
        val c = channel ?: return
        val to = destination ?: session?.transportId ?: return
        try {
            c.send(to, namespace, json)
        } catch (e: Exception) {
            log("send failed: ${e.javaClass.simpleName}")
        }
    }

    fun postIfCurrent(gen: Int, action: () -> Unit) {
        main.post { if (gen == generation) action() }
    }

    fun now(): Long = SystemClock.elapsedRealtime()

    fun log(line: String) = onLog(line)
}

/**
 * CastV2 session and transport lifecycle: TLS channel setup, Default Media Receiver launch/join,
 * incoming namespace dispatch, exponential reconnect backoff, and clean teardown.
 */
internal class CastPlaybackSession(
    private val state: CastPlaybackState,
    private val mediaLoader: CastPlaybackMediaLoader,
    private val controls: CastPlaybackControls,
) {
    fun startConnect(gen: Int, d: CastDevice) {
        state.worker.execute { connect(gen, d, CastPhase.LAUNCHING) }
        // Not ready in time: back to the phone (it never stopped playing there unless the device was ready).
        state.worker.schedule({
            if (gen == state.generation && state.phase != CastPhase.READY) {
                fail(gen, "no answer from the device in 15 s")
            }
        }, LAUNCH_TIMEOUT_SEC, TimeUnit.SECONDS)
    }

    fun stopAndTeardown(gen: Int) {
        state.worker.execute {
            teardown(stopApp = true)
            if (gen == state.generation) CastServer.stop()
        }
    }

    private fun connect(gen: Int, d: CastDevice, then: CastPhase) {
        if (gen != state.generation) return
        // A new device (or the first): the receiver of the one before is stopped.
        if (then == CastPhase.LAUNCHING) {
            teardown(stopApp = true)
        } else {
            state.channel?.close()
            state.channel = null
        }
        val c = CastChannel(
            d.host,
            d.port,
            onMessage = { m, json -> state.worker.execute { if (gen == state.generation) heard(gen, m, json) } },
            onClosed = { why -> state.worker.execute { if (gen == state.generation && why != null) lost(gen, d, why) } },
        )
        try {
            c.open(CONNECT_TIMEOUT_MS)
            state.serverMoved = CastServer.start(c.localAddress)
        } catch (e: Exception) {
            c.close()
            state.log("connection failed: ${e.javaClass.simpleName}")
            if (then == CastPhase.RECONNECTING) retry(gen, d) else fail(gen, "connection failed")
            return
        }
        state.channel = c
        state.phase = then
        if (then == CastPhase.LAUNCHING) {
            state.log("connected, launching the Default Media Receiver")
            launch()
        } else {
            state.log("connected again, asking the device what it plays")
            state.send(CastProtocol.NS_RECEIVER, CastProtocol.type("GET_STATUS").put("requestId", state.nextRequestId()), CastProtocol.RECEIVER)
        }
    }

    private fun heard(gen: Int, m: CastMessage, json: JSONObject) {
        val type = json.optString("type")
        when (m.namespace) {
            CastProtocol.NS_RECEIVER -> when (type) {
                "RECEIVER_STATUS" -> receiverStatus(gen, CastProtocol.receiver(json), json.optInt("requestId", 0))
                "LAUNCH_ERROR" -> fail(gen, "the device refused to launch the receiver (${LogMask.shown(json.optString("reason"), 60)})")
            }
            CastProtocol.NS_CONNECTION -> if (type == "CLOSE" && m.source == state.session?.transportId && state.phase == CastPhase.READY) {
                state.log("the receiver closed the connection")
                endFromDevice(gen)
            }
            CastProtocol.NS_MEDIA -> when (type) {
                "MEDIA_STATUS" -> controls.mediaStatus(gen, json)
                "LOAD_FAILED" -> mediaLoader.loadFailed(gen, "load failed")
                "LOAD_CANCELLED" -> state.log("load cancelled (a newer one replaced it)")
                "INVALID_REQUEST" -> state.log("invalid request: ${LogMask.shown(json.optString("reason"), 80)}")
            }
        }
    }

    private fun receiverStatus(gen: Int, r: CastProtocol.Receiver, request: Int) {
        r.volume?.let { v -> state.postIfCurrent(gen) { state.onVolumeReported(v.toFloat()) } }
        when (state.phase) {
            CastPhase.LAUNCHING -> {
                // The answer to the launch (a receiver another phone had running may show before it).
                if (request == state.launchRequest) state.launchAnswered = true
                else if (request != 0 || !state.launchAnswered) return
                val a = r.app?.takeIf { it.transportId.isNotBlank() } ?: return
                state.session = a
                joinApp()
                state.log("receiver running")
                ready(gen, reload = state.isActive())
            }
            CastPhase.RECONNECTING -> {
                val a = r.app
                if (a != null && a.sessionId == state.session?.sessionId) {
                    joinApp()
                    state.reconnects = 0
                    state.log("reconnected to the same receiver session")
                    // The phone's address changed (another network): the song's address died with it.
                    if (state.serverMoved) {
                        ready(gen, reload = true)
                    } else {
                        state.send(CastProtocol.NS_MEDIA, CastProtocol.type("GET_STATUS").put("requestId", state.nextRequestId()))
                    }
                } else {
                    state.log("the receiver session is gone: launching it again")
                    state.session = null
                    state.phase = CastPhase.LAUNCHING
                    launch()
                }
            }
            CastPhase.READY -> if (r.app == null || r.app.sessionId != state.session?.sessionId) {
                state.log("the receiver stopped on the device or another app took it")
                endFromDevice(gen)
            }
            CastPhase.NONE -> Unit
        }
    }

    private fun launch() {
        val req = state.nextRequestId()
        state.launchRequest = req
        state.launchAnswered = false
        state.send(CastProtocol.NS_RECEIVER, CastProtocol.launch(req), CastProtocol.RECEIVER)
    }

    /** The virtual connection to the receiver app, needed before any media message. */
    private fun joinApp() {
        val a = state.session ?: return
        state.phase = CastPhase.READY
        state.send(CastProtocol.NS_CONNECTION, CastProtocol.connect(), a.transportId)
    }

    /** The receiver runs: the songs move to it (first time), or the song is loaded again (it restarted). */
    private fun ready(gen: Int, reload: Boolean) {
        controls.schedulePoll(gen)
        if (reload) {
            state.loaded = null
            val t = state.currentTrack() ?: return
            state.startMs = controls.position()
            mediaLoader.load(gen, t)
            return
        }
        state.postIfCurrent(gen, state.onActivated)
    }

    /** The connection dropped (Wi-Fi, device restart): connected again, at most 4 tries over about 15 s. */
    private fun lost(gen: Int, d: CastDevice, why: Throwable) {
        state.log("connection lost: ${why.javaClass.simpleName}")
        state.channel = null
        if (state.phase == CastPhase.NONE) return
        state.phase = CastPhase.RECONNECTING
        retry(gen, d)
    }

    private fun retry(gen: Int, d: CastDevice) {
        if (gen != state.generation) return
        if (++state.reconnects > RECONNECT_DELAYS_S.size) {
            state.log("could not connect again: back on the phone")
            state.postIfCurrent(gen) { state.onStopFromWorker(R.string.cast_lost) }
            return
        }
        val delaySec = RECONNECT_DELAYS_S[state.reconnects - 1]
        state.log("connecting again in $delaySec s (try ${state.reconnects})")
        state.worker.schedule({ if (gen == state.generation) connect(gen, d, CastPhase.RECONNECTING) }, delaySec, TimeUnit.SECONDS)
    }

    private fun fail(gen: Int, why: String) {
        state.log("cast failed: $why")
        teardown(stopApp = false)
        state.postIfCurrent(gen) { state.onStopFromWorker(R.string.cast_failed) }
    }

    /** The device ended the session itself: the songs come back to the phone, paused where they were. */
    private fun endFromDevice(gen: Int) {
        state.phase = CastPhase.NONE
        state.wantPlaying = false
        state.postIfCurrent(gen) { state.onStopFromWorker(null) }
    }

    private fun teardown(stopApp: Boolean) {
        val c = state.channel
        if (c != null && stopApp && state.phase == CastPhase.READY) {
            state.session?.let { a ->
                runCatching { c.send(CastProtocol.RECEIVER, CastProtocol.NS_RECEIVER, CastProtocol.stopApp(state.nextRequestId(), a.sessionId)) }
            }
        }
        c?.close()
        state.channel = null
        state.phase = CastPhase.NONE
        state.session = null
        state.loaded = null
        state.mediaSessionId = -1
        state.loadRequest = -1
        state.finishedFor = -1
        state.reconnects = 0
        state.failures = 0
        mediaLoader.reset()
        controls.resetVolume()
        state.playerState = "IDLE"
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val LAUNCH_TIMEOUT_SEC = 15L
        val RECONNECT_DELAYS_S = longArrayOf(1L, 2L, 4L, 8L)
    }
}
