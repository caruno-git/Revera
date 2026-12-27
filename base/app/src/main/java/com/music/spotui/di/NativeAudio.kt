// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.music.spotui.di

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.annotation.OptIn as AndroidOptIn
import androidx.media3.common.util.UnstableApi
import app.myspoti.api.NowPlaying
import app.myspoti.engine.NativeEngine
import app.myspoti.engine.VolumeLevel
import app.myspoti.engine.android.AndroidEnvironment
import app.myspoti.engine.android.ChromiumHttp
import app.myspoti.engine.android.Media3DrmPlayer
import app.myspoti.engine.android.OkHttpWebSockets
import app.myspoti.engine.android.WidevineInfo
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.NativeTokens
import app.myspoti.host.android.PlaybackService
import app.myspoti.spotify.AccountAudio
import app.myspoti.spotify.sync.MirrorEngine
import com.music.spotui.data.preferences.EqualizerPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * The native engine (:engine-android) as the account's audio ([AccountAudio]) and listen mirror
 * device ([MirrorEngine]). Delegates device persistence, HTTP/player instrumentation, skip
 * coalescing, and recovery handling to `NativeAudio*.kt` internal collaborators.
 */
object NativeAudio : AccountAudio, MirrorEngine {
    private const val ASIDE_MS = 15 * 60_000L
    private const val FOREGROUND_MS = 2_000L
    internal const val LOAD_WAIT_MS = 6_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val diagnostics = NativeAudioDiagnostics()
    private val steps = NativeAudioStepQueue(scope, diagnostics)
    private val recovery = NativeAudioRecovery(scope, diagnostics)
    private val explicitLoadGeneration = AtomicLong()

    /** The setting: the engine plays the account's songs only when explicitly enabled. */
    @Volatile
    var enabled: Boolean = NativeAudioDeviceStore.loadEnabled(Graph.app)
        private set

    @Volatile
    var normalizationLevel: VolumeLevel? = NativeAudioDeviceStore.loadNormalizationLevel(Graph.app)
        private set

    /** Until when the engine is left aside after it could not play: the page plays meanwhile. */
    @Volatile
    private var asideUntil = 0L

    @Volatile
    private var mirrorHolds = false

    @Volatile
    private var accountReset: Job? = null

    /** When the user last paused through the engine: a pause after a skip ends the skip's watch. */
    @Volatile
    private var lastPauseAt = 0L

    @Volatile
    private var engine: NativeEngine? = null

    @Volatile
    private var player: Media3DrmPlayer? = null

    private var engineObservers: Job? = null
    private var http: ChromiumHttp? = null

    private val _current = MutableStateFlow<NativeEngine?>(null)

    /** The engine registered on the account now, or null. */
    override val current: StateFlow<NativeEngine?> = _current

    override val on: Boolean get() = enabled && System.currentTimeMillis() >= asideUntil
    override val deviceId: String? get() = engine?.deviceId
    override val holdsPlayback: Boolean get() = engine?.now?.value != null
    override val mirrors: Boolean get() = engine?.let { mirrorHolds || it.muted } == true

    override fun mirrorHeld(on: Boolean) {
        mirrorHolds = on
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override val now: StateFlow<NativeEngine.Now?> by lazy {
        _current.flatMapLatest { it?.now ?: flowOf(null) }
            .stateIn(scope, SharingStarted.Eagerly, null)
    }

    internal val skipInFlight: Boolean get() = steps.skipInFlight

    internal fun currentEngine(): NativeEngine? = engine
    internal fun lastPlayContextUri(): String? = recovery.lastContextUri()
    internal fun lastPauseAtMs(): Long = lastPauseAt
    internal fun refreshAudioFocus() { player?.refreshAudioFocus() }

    internal fun invalidateRecovery() {
        recovery.invalidate()
        explicitLoadGeneration.incrementAndGet()
    }

    /** The engine could not play ([why]): the page is the player for [ASIDE_MS], then the engine is tried again. */
    internal fun setAside(why: String) {
        asideUntil = System.currentTimeMillis() + ASIDE_MS
        diagnostics.log("left aside for ${ASIDE_MS / 60_000} min, the page plays: $why")
        scope.launch { runCatching { stopEngine() } }
    }

    /**
     * The page's listen-sync mirror starts: the engine stops and leaves the account's devices
     * until the account's songs play again.
     */
    fun leaveForMirror() {
        invalidateRecovery()
        if (engine == null) return
        diagnostics.log("the listen mirror plays on the page: the engine stops until the account's songs play again")
        scope.launch { runCatching { stopEngine() } }
    }

    fun leaveForRemoteDevice(name: String) {
        invalidateRecovery()
        if (engine == null) return
        diagnostics.log("playback transferred to $name: the local engine stops")
        scope.launch { runCatching { stopEngine() } }
    }

    fun set(context: Context, value: Boolean) {
        invalidateRecovery()
        enabled = value
        asideUntil = 0L
        NativeAudioDeviceStore.saveEnabled(context, value)
        diagnostics.log("the engine plays the account's songs: ${if (value) "on" else "off"}")
        if (!value) scope.launch { runCatching { stopEngine() } }
    }

    fun setNormalizationLevel(context: Context, level: VolumeLevel?) {
        normalizationLevel = level
        NativeAudioDeviceStore.saveNormalizationLevel(context, level)
        player?.refreshVolumeNormalization()
        LocalPlayer.refreshVolumeNormalization()
        if (MyspotiRuntime.isStarted) MyspotiRuntime.spotify.player.setVolumeNormalization(level)
    }

    /** Hands the engine to the account's player and its device list; once, when the runtime is up. */
    fun attach() {
        val spotify = MyspotiRuntime.spotify
        spotify.player.audio = this
        spotify.player.setVolumeNormalization(normalizationLevel)
        spotify.devices.ownDeviceId = { deviceId }
        spotify.devices.staleOwnDeviceIds = { NativeAudioDeviceStore.staleDeviceIds }
        NativeAudioDeviceStore.deregisterPreviousDevice(scope, { engine?.deviceId }, diagnostics::log)
    }

    /** The engine, started and registered first if it was not (account player or listen mirror). */
    override suspend fun ready(): NativeEngine {
        accountReset?.join()
        return startEngine(Graph.app, forceL3 = false)
    }

    /** A provider change drops this session without changing the native-player preference. */
    fun resetPlayback() {
        invalidateRecovery()
        steps.clearQueued()
        steps.cancelWatch()
        recovery.clearLastPlay()
        mirrorHolds = false
        engineObservers?.cancel()
        player?.release()
        accountReset = scope.launch(start = CoroutineStart.UNDISPATCHED) { stopEngine() }
    }

    override suspend fun play(
        contextUri: String,
        trackUri: String?,
        index: Int?,
        positionMs: Long?,
        order: List<String>?,
        shuffle: Boolean?,
    ) {
        steps.clearQueued()
        invalidateRecovery()
        val generation = explicitLoadGeneration.incrementAndGet()
        val e = try {
            ready()
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            if (generation != explicitLoadGeneration.get()) return
            setAside("it did not start (${ex.javaClass.simpleName})")
            throw ex
        }
        foreground()
        if (generation != explicitLoadGeneration.get() || engine !== e) return
        diagnostics.commandAtMs = System.currentTimeMillis()
        val since = e.clockMs()
        if (trackUri != null && trackUri != contextUri) {
            e.play(contextUri, trackUri, index, order = order?.takeIf { it.isNotEmpty() }, shuffle = shuffle)
        } else {
            e.play(contextUri, shuffle = shuffle)
        }
        val expected = trackUri ?: contextUri.takeIf {
            it.startsWith("spotify:track:") || it.startsWith("spotify:episode:")
        }
        if (positionMs != null && positionMs > 0L && expected != null &&
            e.awaitLoaded(expected, since, LOAD_WAIT_MS) &&
            generation == explicitLoadGeneration.get() && engine === e && e.now.value?.uri == expected
        ) {
            e.seekTo(positionMs)
        }
    }

    override suspend fun pause() {
        invalidateRecovery()
        lastPauseAt = System.currentTimeMillis()
        steps.clearQueued()
        engine?.pause()
    }

    override suspend fun resume() {
        invalidateRecovery()
        val e = ready()
        foreground()
        if (ensureActiveSession(e)) e.resume() else SongPlayer.playColdResumeFromNative()
    }

    override suspend fun seek(positionMs: Long) {
        invalidateRecovery()
        steps.clearQueued()
        engine?.seekTo(positionMs)
    }

    override suspend fun setSpeed(speed: Double) {
        diagnostics.commandAtMs = System.currentTimeMillis()
        ready().setSpeed(speed)
    }

    override suspend fun next() {
        invalidateRecovery()
        diagnostics.commandAtMs = System.currentTimeMillis()
        ready().skipNext()
    }

    override suspend fun previous() {
        invalidateRecovery()
        diagnostics.commandAtMs = System.currentTimeMillis()
        ready().previous()
    }

    override suspend fun skipTo(
        item: NowPlaying,
        contextUri: String?,
        order: List<String>?,
        shuffle: Boolean?,
    ) {
        invalidateRecovery()
        steps.clearQueued()
        val e = try {
            ready()
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            setAside("it did not start (${ex.message})")
            throw ex
        }
        foreground()
        diagnostics.commandAtMs = System.currentTimeMillis()
        if (item.provider == "queue" || !item.uid.isNullOrBlank()) {
            e.skipTo(item.uri, item.uid)
        } else if (!contextUri.isNullOrBlank() && item.uri != contextUri) {
            e.play(contextUri, item.uri, null, order = order?.takeIf { it.isNotEmpty() }, shuffle = shuffle)
        } else {
            e.play(item.uri, shuffle = shuffle)
        }
    }

    fun skipNextQueued() = steps.skipNextQueued()
    fun skipPrevQueued() = steps.skipPrevQueued()

    /** Kept independently of Logcat: system UI noise must not erase the engine's last failure. */
    fun diagnosticDetails(): List<Pair<String, String>> =
        listOf(
            "native" to "enabled=$enabled available=$on mirror=$mirrors ${statusSummary()}",
            "native state" to snapshot(),
            "native skips" to "inFlight=$skipInFlight queued=${steps.queuedCount}",
        ) + diagnostics.entries()

    /** Runs [intent]'s native-* command; returns the short reply the broadcast carries back. */
    fun command(context: Context, cmd: String, intent: Intent): String =
        NativeAudioCommands.dispatch(context, cmd, intent, scope, diagnostics)

    internal suspend fun ensureActiveSession(e: NativeEngine): Boolean {
        if (e.now.value != null) return true
        val since = e.clockMs()
        try {
            e.transfer("restore")
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            diagnostics.log("session restore transfer failed: ${ex.javaClass.simpleName}")
        }
        return e.awaitLoaded(null, since, 2_500L) || e.now.value != null
    }

    /** The playback service in the foreground before the engine's player asks for audio focus. */
    internal suspend fun foreground() {
        if (PlaybackService.isRunning) return
        PlaybackService.ensureStarted(Graph.app)
        withTimeoutOrNull(FOREGROUND_MS) {
            while (!PlaybackService.isRunning) delay(40L)
        }
        delay(150L)
    }

    internal fun snapshot(): String {
        val n = engine?.now?.value
            ?: return "nothing loaded (engine ${if (engine == null) "stopped" else "up"})"
        return "${n.name} playing=${n.playing} buffering=${n.buffering} at ${n.positionMs} ms, reported ${System.currentTimeMillis() - n.atMs} ms ago"
    }

    internal fun statusSummary(): String {
        val e = engine
        return "engine=${if (e == null) "stopped" else "device ${e.deviceId.take(8)}… on ${e.spclient.substringAfter("://")}"} " +
            "widevine=${WidevineInfo.summary} http=${http?.status ?: "-"} last=${diagnostics.lastEvent}"
    }

    @AndroidOptIn(UnstableApi::class)
    internal suspend fun startEngine(context: Context, forceL3: Boolean): NativeEngine = lock.withLock {
        engine?.let { return it }
        val startedAt = SystemClock.elapsedRealtime()
        fun stage(name: String) = diagnostics.log("native init $name: ${SystemClock.elapsedRealtime() - startedAt} ms")
        val spotify = MyspotiRuntime.spotify
        val config = NativeTokens.config(spotify.http)
        stage("configuration")
        val existingHttp = http
        val chromium = if (existingHttp != null && !existingHttp.status.startsWith("unavailable")) {
            existingHttp
        } else {
            existingHttp?.close()
            ChromiumHttp(context).also { http = it }
        }
        val logged = NativeLoggedHttp(chromium, diagnostics::log)
        // The native account renderer can be built before LocalPlayer has ever been used.
        withContext(Dispatchers.Main.immediate) { EqualizerPref.initialize() }
        val p = Media3DrmPlayer(
            context,
            chromium,
            log = diagnostics::log,
            forceL3 = forceL3,
            relaxAudioFocus = { SongPlayer.relaxCallFocus },
            audioProcessors = arrayOf(EqualizerProcessor()),
            volumeLevel = { normalizationLevel },
        ).also {
            player = it
            it.refreshAudioFocus()
        }
        stage("audio player created")
        val e = NativeEngine(
            logged,
            NativeTokens(spotify.http),
            OkHttpWebSockets(MyspotiRuntime.apiHttp),
            NativeObservedPlayer(p, diagnostics),
            AndroidEnvironment,
            config,
            scope,
        )
        stage("engine created")
        val observers = SupervisorJob(scope.coroutineContext[Job])
        val observerScope = CoroutineScope(scope.coroutineContext + observers)
        engine = e
        engineObservers = observers
        recovery.attachObservers(observerScope, e, p)
        diagnostics.log("starting: widevine ${WidevineInfo.summary}, ${config.deviceName}, app ${config.appVersion}")
        var startedOk = false
        try {
            e.start()
            startedOk = true
        } finally {
            if (!startedOk) {
                engine = null
                player = null
                engineObservers = null
                dispose(e, p, observers)
            }
        }
        NativeAudioDeviceStore.rememberDevice(e.deviceId, e.spclient)
        diagnostics.log("registered ${e.deviceId.take(8)}… on ${e.spclient.substringAfter("://")}, http ${chromium.status}")
        _current.value = e
        e
    }

    internal fun dropped(e: NativeEngine) {
        scope.launch {
            lock.withLock {
                if (engine !== e) return@withLock
                diagnostics.log("the dealer closed: the engine leaves the account until its next use")
                val oldPlayer = player
                val oldObservers = engineObservers
                engine = null
                player = null
                _current.value = null
                engineObservers = null
                dispose(e, oldPlayer, oldObservers)
            }
            NativeAudioDeviceStore.deregisterPreviousDevice(scope, { engine?.deviceId }, diagnostics::log)
        }
    }

    internal suspend fun stopEngine() = lock.withLock {
        val stopped = engine
        val stoppedId = stopped?.deviceId
        val oldPlayer = player
        val oldObservers = engineObservers
        engine = null
        player = null
        engineObservers = null
        _current.value = null
        dispose(stopped, oldPlayer, oldObservers)
        if (stoppedId != null) NativeAudioDeviceStore.clearRememberedDevice(stoppedId)
        diagnostics.log("stopped")
    }

    /** Local audio stops immediately; a dead network cannot hold the next engine behind close(). */
    private suspend fun dispose(e: NativeEngine?, p: Media3DrmPlayer?, observers: Job?) {
        withContext(NonCancellable) {
            observers?.cancel()
            p?.release()
            if (e != null) {
                try {
                    withTimeout(3_000L) { e.close() }
                } catch (ce: TimeoutCancellationException) {
                    diagnostics.log("close failed or timed out: ${ce.message}")
                } catch (ex: Exception) {
                    diagnostics.log("close failed or timed out: ${ex.message}")
                }
            }
        }
    }
}

/**
 * Whether an "ad stalled" engine failure (see [NativeAudio]) should advance to the next song on
 * Spotify: only when the engine is the heard player. While the mirror holds it ([mirrors]) or the
 * local player has a queue ([localActive]), the heard song is the local player's and goes on;
 * the engine is left aside and the mirror moves to the page.
 */
internal fun adStallAdvances(mirrors: Boolean, localActive: Boolean): Boolean = !mirrors && !localActive
