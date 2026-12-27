package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.PlayerState
import app.myspoti.engine.VolumeLevel
import app.myspoti.spotify.bridge.MediaManifests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages volume normalization, fades, pause/resume ramps, local mute, Connect volume guarding,
 * streaming quality, and crossfade coordination for [SpotifyPlayer].
 */
internal class SpotifyPlayerAudio(private val player: SpotifyPlayer) {
    private val bridge get() = player.bridge
    private val scope get() = player.scope
    private val clock get() = player.clock

    private val volumeNormalization = MutableStateFlow<VolumeLevel?>(null)
    private val crossfade = SpotifyPlayerCrossfade(player, this)

    /** The volume the user wants (0..1), put back when the page is left silent by mistake. */
    @Volatile var wantedVolume: Double? = null

    /** Streaming quality ("auto", "low", "normal", "high", "very_high"), kept for every page load. */
    @Volatile var audioQuality: String = "auto"
        private set

    @Volatile var mirroring: Boolean = false
        private set

    /** The level the page is given: the user's, or the lowest one while it only mirrors. */
    val streamingLevel: String get() = if (mirroring) SpotifyPlayer.MIRROR_QUALITY else audioQuality

    /** The volume a fade comes back to, while one is under way. */
    @Volatile var fadeBackTo: Double? = null
    /** Level ramps of our own going down (a pause's), which the volume guard must not take for a lost fade. */
    private val levelRamps = AtomicInteger(0)
    /** Until then the level is still moving (a rise just started, a ramp just ended): the guard leaves it be. */
    @Volatile private var levelHeldUntil = 0L
    private var fadeBack: Job? = null

    @Volatile var localMuted: Boolean = false
        private set
    /** The song [localMuted] was last sent for: a new one is told again (its element can change). */
    @Volatile private var quietUri: String? = null

    var crossfadeSeconds: Int
        get() = crossfade.seconds
        set(value) { crossfade.seconds = value }

    val crossfadeArmed: Boolean get() = crossfade.armed
    val isFading: Boolean get() = fadeBackTo != null || fadeBack?.isActive == true

    fun setVolumeNormalization(level: VolumeLevel?) {
        volumeNormalization.value = level
    }

    fun startNormalizationWatcher() {
        scope.launch {
            var applied: Pair<String, Double>? = null
            combine(bridge.ready, player.pageState, player.adPlaying, volumeNormalization, MediaManifests.changes) { ready, state, ad, level, _ ->
                val track = state?.item?.takeIf { it.kind == ItemKind.TRACK && !ad }
                val gain = if (level != null && track != null) level.multiplier(MediaManifests.gainDb(track.uri)) else 1.0
                ready to track?.takeIf { gain < 1.0 }?.let { it.uri to gain }
            }.collect { (ready, target) ->
                if (!ready) {
                    applied = null
                } else if (applied != target) {
                    val sent = runCatching {
                        bridge.call("media.normalization", buildJsonObject {
                            if (target != null) {
                                put("uri", target.first)
                                put("gain", target.second)
                            }
                        }, timeoutMs = SpotifyPlayer.MEDIA_TIMEOUT_MS, quiet = true)
                    }.isSuccess
                    if (sent) applied = target
                }
            }
        }
    }

    suspend fun onPageReadyRestoreQuiet() {
        if (localMuted) {
            quietUri = null
            applyQuiet()
        }
    }

    suspend fun onPageReadyRestoreOptions() {
        if (streamingLevel != "auto") applyAudioQuality()
        wantedVolume?.takeIf { it > 0.0 }?.let { level ->
            runCatching { if (volume() == 0.0 && ownsConnectVolume(player.readMediaElement())) setVolume(level) }
        }
    }

    suspend fun ensureQuietForUri(uri: String?) {
        if (localMuted && uri != quietUri) {
            quietUri = uri
            applyQuiet()
        }
    }

    fun onStateCrossfade(s: PlayerState?) = crossfade.onState(s)

    suspend fun endCrossfade(restore: Boolean) = crossfade.end(restore)

    suspend fun tickCrossfade(s: PlayerState?, media: SpotifyPlayerMedia?, now: Long) = crossfade.tick(s, media, now)

    fun reset() {
        crossfade.reset()
        fadeBack?.cancel()
        fadeBack = null
    }

    /** The element back to the page player's own volume. */
    suspend fun restoreLevel() {
        bridge.call("media.volume", buildJsonObject { put("restore", true) }, timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS, quiet = true)
    }

    /**
     * One call for a whole fade: the page applies [levels] one after the other while the host
     * does not wait for them. [restore] ends on the page player's own volume.
     */
    suspend fun fade(
        levels: List<Double>,
        restore: Boolean = false,
        ms: Long = SpotifyPlayer.FADE_STEP_MS,
        riseMs: Long? = null,
        riseWaitMs: Long = 0L,
    ) {
        bridge.call("media.fade", buildJsonObject {
            putJsonArray("steps") { levels.forEach { add(JsonPrimitive(it.coerceIn(0.0, 1.0))) } }
            put("ms", ms)
            put("restore", restore)
            riseMs?.let { r -> put("rise", buildJsonObject { put("ms", r); put("wait", riseWaitMs) }) }
        }, timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS, quiet = true)
    }

    /**
     * After a skip or the end of a crossfade: once the next song is reported playing, or none
     * was in [SpotifyPlayer.FADE_BACK_MAX_MS], the level comes up from wherever the page holds it.
     */
    fun riseWhenSongPlays(from: String?, target: Double, riseMs: Long) {
        fadeBackTo = target
        fadeBack?.cancel()
        fadeBack = scope.launch {
            val moved = withTimeoutOrNull(SpotifyPlayer.FADE_BACK_MAX_MS) {
                player._state.first { it != null && !it.isPaused && (it.item?.uri != from || it.positionMs < 1_500) }
            }
            if (moved != null) {
                withTimeoutOrNull(SpotifyPlayer.SWITCH_BUFFER_MAX_MS) { player._state.first { it == null || !it.isBuffering } }
                delay(SpotifyPlayer.SWITCH_GRACE_MS)
            }
            runCatching {
                bridge.call(
                    "media.rise",
                    buildJsonObject { put("ms", riseMs); put("wait", SpotifyPlayer.RISE_WAIT_MS); put("keep", true) },
                    timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS,
                    quiet = true,
                )
            }.onFailure { runCatching { restoreLevel() } }
            levelHeldUntil = clock() + riseMs + SpotifyPlayer.LEVEL_HELD_GRACE_MS
            fadeBackTo = null
        }
    }

    suspend fun withFade(block: suspend () -> Unit) {
        val crossfading = crossfade.armed
        if (crossfading) crossfade.disarm()
        val s = player._state.value
        if (s == null || s.isPaused || player._adPlaying.value) {
            if (crossfading) runCatching { restoreLevel() }
            block()
            return
        }
        if (!crossfading) {
            runQuickSkipFade(s, block)
            return
        }
        runCrossfadeSkipFade(s, crossfading = true, block = block)
    }

    private suspend fun runQuickSkipFade(s: PlayerState, block: suspend () -> Unit) {
        val from = s.item?.uri
        val fromPos = s.positionAt(clock())
        fadeBack?.cancel()
        fadeBackTo = 1.0
        levelRamps.incrementAndGet()
        var sent = false
        try {
            if (!s.isBuffering) {
                withTimeoutOrNull(SpotifyPlayer.QUICK_SKIP_FADE_MS + SpotifyPlayer.QUICK_SKIP_TAIL_MS + SpotifyPlayer.QUICK_SKIP_AWAIT_GRACE_MS) {
                    runCatching {
                        bridge.call(
                            "media.ramp",
                            buildJsonObject {
                                put("to", 0)
                                put("ms", SpotifyPlayer.QUICK_SKIP_FADE_MS)
                                put("tail", SpotifyPlayer.QUICK_SKIP_TAIL_MS)
                                put("await", true)
                            },
                            timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS,
                            quiet = true,
                        )
                    }
                }
            }
            block()
            sent = true
        } finally {
            levelRamps.decrementAndGet()
            if (sent) {
                fadeBack = scope.launch {
                    withTimeoutOrNull(SpotifyPlayer.QUICK_SKIP_RESTORE_MAX_MS) {
                        player._state.first {
                            it != null && (
                                it.item?.uri != from ||
                                    (fromPos >= 1_500L && it.positionMs < 1_500L) ||
                                    it.positionMs + 500L < fromPos
                                )
                        }
                    }
                    delay(SpotifyPlayer.QUICK_SKIP_RESTORE_DELAY_MS)
                    runCatching { restoreLevel() }
                    levelHeldUntil = clock() + SpotifyPlayer.LEVEL_HELD_GRACE_MS
                    fadeBackTo = null
                }
            } else {
                fadeBackTo = null
                withContext(NonCancellable) { runCatching { restoreLevel() } }
            }
        }
    }

    private suspend fun runCrossfadeSkipFade(s: PlayerState, crossfading: Boolean, block: suspend () -> Unit) {
        val seen = player.lastMedia
        if (seen?.active == false) {
            if (crossfading) runCatching { restoreLevel() }
            block()
            return
        }
        val target = fadeBackTo ?: seen?.own?.takeIf { crossfading && it > 0.01 } ?: seen?.level?.takeIf { it > 0.01 } ?: 1.0
        val from = s.item?.uri
        val startedAt = clock()
        fadeBackTo = target
        fadeBack?.cancel()
        val riseMs = if (crossfading) SpotifyPlayer.CROSSFADE_IN_MS else SpotifyPlayer.SKIP_RISE_MS
        runCatching {
            if (crossfading) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    runCatching {
                        bridge.call(
                            "media.ramp",
                            buildJsonObject { put("to", 0); put("ms", SpotifyPlayer.FADE_OUT_STEP_MS * SpotifyPlayer.FADE_OUT_STEPS.size) },
                            timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS,
                            quiet = true,
                        )
                    }
                }
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    runCatching {
                        bridge.call(
                            "media.rise",
                            buildJsonObject { put("ms", riseMs); put("wait", SpotifyPlayer.SWITCH_HOLD_MAX_MS); put("switch", true) },
                            timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS,
                            quiet = true,
                        )
                    }
                }
            } else scope.launch(start = CoroutineStart.UNDISPATCHED) {
                runCatching {
                    fade(
                        SpotifyPlayer.FADE_OUT_STEPS.map { it * target },
                        ms = SpotifyPlayer.FADE_OUT_STEP_MS,
                        riseMs = riseMs,
                        riseWaitMs = SpotifyPlayer.SWITCH_HOLD_MAX_MS,
                    )
                }
            }
        }
        var sent = false
        try {
            val low = crossfading && (seen?.level ?: target) < target * SpotifyPlayer.SKIP_HOLD_LEVEL
            if (!low) delay(SpotifyPlayer.SKIP_HOLD_MS - (clock() - startedAt))
            block()
            sent = true
        } finally {
            if (sent) riseWhenSongPlays(from, target, riseMs)
            else {
                fadeBackTo = null
                withContext(NonCancellable) { runCatching { restoreLevel() } }
            }
        }
    }

    suspend fun pauseOver(fadeMs: Long) {
        player.outside()?.takeIf { it.holdsPlayback }?.let { a -> player.pausedByUser = true; a.pause(); return }
        if (fadeMs <= SpotifyPlayer.PAUSE_MS) player.pausedByUser = true
        endCrossfade(restore = true)
        val s = player._state.value
        if (!player._adPlaying.value && (s == null || s.isPaused)) {
            bridge.logger?.invoke("pause: nothing plays, not sent")
            return
        }
        val level = player.lastMedia?.level?.takeIf { it > 0.01 }
        val fadeOut = level != null && !player._adPlaying.value && player.lastMedia?.active != false
        if (fadeOut) {
            fadeBack?.cancel()
            fadeBackTo = null
            levelRamps.incrementAndGet()
        }
        try {
            if (fadeOut) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    runCatching {
                        bridge.call(
                            "media.ramp",
                            buildJsonObject { put("to", 0); put("ms", fadeMs) },
                            timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS,
                            quiet = true,
                        )
                    }
                }
                delay(fadeMs)
            } else if (fadeMs > SpotifyPlayer.PAUSE_MS) {
                delay(fadeMs)
            }
            if (fadeMs > SpotifyPlayer.PAUSE_MS) {
                if (player._state.value?.isPaused != false) return
                player.pausedByUser = true
            }
            player.sendCommand("player.pause")
        } finally {
            if (fadeOut) {
                withContext(NonCancellable) { runCatching { fade(listOf(level), restore = true, ms = 1) } }
                levelHeldUntil = clock() + SpotifyPlayer.LEVEL_HELD_GRACE_MS
                levelRamps.decrementAndGet()
            }
        }
    }

    suspend fun resumeWithRise() {
        val quiet = player._adPlaying.value || localMuted || crossfade.armed ||
            player._state.value?.isPaused == false || player.lastMedia?.active == false
        if (quiet) {
            player.sendCommand("player.resume")
            return
        }
        fadeBackTo = player.lastMedia?.own?.takeIf { it > 0.01 } ?: 1.0
        fadeBack?.cancel()
        bridge.logger?.invoke("resume: rising from silence over ${SpotifyPlayer.RISE_MS} ms once the sound starts")
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                bridge.call(
                    "media.rise",
                    buildJsonObject { put("ms", SpotifyPlayer.RISE_MS); put("wait", SpotifyPlayer.RISE_WAIT_MS) },
                    timeoutMs = SpotifyPlayer.LEVEL_TIMEOUT_MS,
                    quiet = true,
                )
            }
        }
        var resumed = false
        try {
            player.sendCommand("player.resume")
            resumed = true
        } finally {
            if (!resumed) {
                withContext(NonCancellable) { runCatching { restoreLevel() } }
                fadeBackTo = null
            }
        }
        fadeBack = scope.launch {
            try {
                delay(SpotifyPlayer.RISE_WAIT_MS + SpotifyPlayer.RISE_MS + 200)
            } finally {
                fadeBackTo = null
            }
        }
    }

    /** Restores volume if the page was left silent by mistake while a song plays here. */
    suspend fun guardVolume(s: PlayerState?, media: SpotifyPlayerMedia?) {
        if (s == null || s.isPaused || s.isBuffering || player._adPlaying.value || isFading) return
        if (levelRamps.get() > 0 || clock() < levelHeldUntil) return
        if (player.remoteActive) return
        if (crossfade.guardIfArmed()) return
        if (media?.muted == true) {
            bridge.logger?.invoke("media element muted during a song: unmuted")
            applyQuiet()
        }
        val wanted = wantedVolume
        val v = media?.playerVolume ?: runCatching { volume() }.getOrNull() ?: return
        if (wanted != null && wanted > 0.0 && v <= 0.0 && ownsConnectVolume(media)) {
            bridge.logger?.invoke("page silent during a song: volume back to $wanted")
            runCatching { setVolume(wanted) }
        }
        if (!localMuted && media != null && media.active != false && media.own > 0.001 && media.level < media.own * 0.5) {
            bridge.logger?.invoke("page player silent during a song: level ${media.level} back to ${media.own}")
            runCatching { restoreLevel() }
        }
    }

    suspend fun setLocalMute(on: Boolean) {
        localMuted = on
        quietUri = if (on) player._state.value?.item?.uri else null
        applyQuiet()
    }

    private suspend fun applyQuiet() {
        runCatching { bridge.call("media.quiet", buildJsonObject { put("on", localMuted) }) }
    }

    suspend fun volume(): Double = bridge.call("volume.get").jsonPrimitive.double

    suspend fun setVolume(level: Double) {
        val clamped = level.coerceIn(0.0, 1.0)
        wantedVolume = clamped
        if (fadeBackTo != null) fadeBackTo = clamped
        bridge.call("volume.set", buildJsonObject { put("level", clamped) })
    }

    suspend fun setAudioQuality(level: String) {
        audioQuality = level
        if (bridge.ready.value) applyAudioQuality()
    }

    suspend fun setMirroring(on: Boolean) {
        if (mirroring == on) return
        mirroring = on
        player.publish()
        if (bridge.ready.value) applyAudioQuality()
    }

    suspend fun applyAudioQuality() {
        val level = streamingLevel
        runCatching { bridge.call("player.setAudioQuality", buildJsonObject { put("level", level) }) }
            .onFailure { bridge.logger?.invoke("audio quality $level not set: ${it.message}") }
    }

    suspend fun audioInfo(expectedUri: String?): Pair<Int, String> {
        if (expectedUri.isNullOrBlank()) return 0 to ""
        val native = player.audio?.takeIf { it.on && it.holdsPlayback && !it.mirrors && !mirroring }
        if (native != null) {
            val n = native.now?.value
            return if (n?.uri == expectedUri && n.bitrate > 0 && n.codec.isNotBlank()) n.bitrate to n.codec else 0 to ""
        }
        if (!bridge.ready.value || player._shown.value?.item?.uri != expectedUri) return 0 to ""
        return try {
            val o = bridge.call("player.audioInfo", quiet = true) as? JsonObject ?: return 0 to ""
            if (player._shown.value?.item?.uri != expectedUri || player.audio?.let { it.on && it.holdsPlayback && !it.mirrors } == true) return 0 to ""
            (o["bitrate"]?.jsonPrimitive?.content?.toDoubleOrNull()?.toInt() ?: 0) to (o["mime"]?.jsonPrimitive?.content.orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0 to ""
        }
    }
}
