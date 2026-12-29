package com.music.spotui.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import app.myspoti.host.android.AppLog
import app.myspoti.spotify.bridge.LogMask
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import java.util.concurrent.Executors

/**
 * Myspoti's own player on a Cast device: the songs [LocalPlayer] plays (extension streams,
 * downloads, the phone's files) go to the Default Media Receiver of the chosen device, fetched
 * from the phone's [CastServer]. Spotify's songs are not cast here: Spotify Connect does that.
 *
 * [LocalPlayer] keeps the queue and its rules (shuffle, repeat, song radio); while casting its
 * ExoPlayer is stopped, and each song it moves to is loaded on the device ([follow]). The
 * device's status (position, play/pause, end of song) comes back to it, so the player screens,
 * the media notification and the controls go on as for the phone. No crossfade while casting.
 *
 * All the protocol work runs on one worker thread ([CastPlaybackSession], [CastPlaybackMediaLoader],
 * [CastPlaybackControls]); the public calls come from the main thread.
 */
object CastPlayback {
    /** The device the songs go to (or being connected to); null while they play on the phone. */
    val device = mutableStateOf<CastDevice?>(null)
    /** Connecting to [device], the songs still on the phone. */
    val connecting = mutableStateOf(false)
    /** The device's volume, 0 to 1. */
    val volume = mutableFloatStateOf(1f)
    /** The songs play on the device: LocalPlayer's own player is stopped and routes its controls here. */
    @Volatile var active = false
        private set
    /** The song the device has or is about to get. */
    @Volatile var track: LocalTrack? = null
        private set

    private const val WAKE_LOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "cast").apply { isDaemon = true } }

    private val state = CastPlaybackState(
        main = main,
        worker = worker,
        currentTrack = { track },
        isActive = { active },
        onActivated = {
            active = true
            connecting.value = false
            log("casting")
            LocalPlayer.castStarted()
        },
        onVolumeReported = { level ->
            volume.floatValue = level
        },
        onStopFromWorker = { toastRes ->
            if (toastRes != null) toast(toastRes)
            stop(back = true)
        },
        onToast = ::toast,
        onLog = ::log,
    )

    private val controls = CastPlaybackControls(state)
    private val mediaLoader = CastPlaybackMediaLoader(state, controls::position)
    private val session = CastPlaybackSession(state, mediaLoader, controls)

    init {
        controls.onMediaError = mediaLoader::loadFailed
    }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // ── Calls from the app (main thread) ──

    /** Sends the songs to [d] (only Myspoti's own player: [LocalPlayer] must be playing). */
    fun start(d: CastDevice) {
        if (!LocalPlayer.active.value) { log("not cast: a Spotify song plays (Spotify Connect casts those)"); return }
        if (device.value?.id == d.id) return
        val gen = state.nextGeneration()
        device.value = d
        connecting.value = true
        hold(true)
        log("connecting to a ${d.model.ifBlank { "Cast device" }}")
        session.startConnect(gen, d)
    }

    /** Back to the phone where the device was ([back] false: the songs stop, Spotify takes over). */
    fun stop(back: Boolean = true) {
        if (device.value == null && !active) return
        val wasActive = active
        val at = position()
        val playing = state.wantPlaying
        val gen = state.nextGeneration()
        active = false
        device.value = null
        connecting.value = false
        track = null
        hold(false)
        log(if (back) "stopped casting: back on the phone at ${at / 1000} s" else "stopped casting")
        session.stopAndTeardown(gen)
        if (back && wasActive) LocalPlayer.castEnded(at, playing)
    }

    /** [t] is the current song of [LocalPlayer] (from [atMs] when it is a new one; [playing]: also the play state wanted). */
    fun follow(t: LocalTrack?, atMs: Long, playing: Boolean? = null) {
        if (!active || t == null) return
        if (playing != null) state.wantPlaying = playing
        if (t === track) return
        track = t
        state.startMs = atMs.coerceAtLeast(0)
        state.posMs = state.startMs
        state.posAt = state.now()
        state.playerState = "BUFFERING"
        val gen = state.generation
        worker.execute { mediaLoader.load(gen, t) }
    }

    /** The same song again from its start (repeat one, a list of one song). */
    fun replay() {
        val t = track ?: return
        track = null
        follow(t, 0, true)
    }

    fun play() = controls.play()

    fun pause() = controls.pause()

    fun seek(ms: Long) = controls.seek(ms)

    fun setVolume(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        volume.floatValue = clamped
        controls.scheduleVolume(clamped)
    }

    fun position(): Long = controls.position()
    fun isPlaying(): Boolean = controls.isPlaying()
    fun playWhenReady(): Boolean = controls.playWhenReady()
    fun isBuffering(): Boolean = controls.isBuffering()
    fun state(): String = controls.stateLabel()

    /** Keeps the Wi-Fi and the CPU awake while the device fetches from the phone. */
    private fun hold(on: Boolean) {
        runCatching {
            if (on) {
                if (wifiLock == null) {
                    val wifiMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = (Graph.app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                        ?.createWifiLock(wifiMode, "myspoti:cast")?.apply { setReferenceCounted(false) }
                }
                if (wakeLock == null) {
                    wakeLock = (Graph.app.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myspoti:cast")?.apply { setReferenceCounted(false) }
                }
                wifiLock?.acquire()
                wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
            } else {
                wifiLock?.takeIf { it.isHeld }?.release()
                wakeLock?.takeIf { it.isHeld }?.release()
            }
        }
    }

    private fun toast(res: Int) {
        val name = device.value?.name.orEmpty()
        Toast.makeText(Graph.app, Graph.app.getString(res, name), Toast.LENGTH_SHORT).show()
    }

    private fun log(line: String) { AppLog.d("cast: ${LogMask.redact(line)}") }
}
