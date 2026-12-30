package app.myspoti.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.math.roundToInt

/**
 * [inner] with the fades the Web Player's page gives its own sound: down before a pause and up
 * after a resume, down before another song cuts it off, down over the end of a song and up into the next one (the crossfade setting; one
 * song at a time plays, so a fade and not an overlap), and the sleep timer's slow end.
 *
 * One coroutine takes every call and event in order, so no fade races a command. The level is kept
 * as the ear hears it (0..1, its cube is the amplitude) and follows from the song's position, never
 * from a timer of its own: whatever happens to a fade, a song that plays comes back to its level.
 */
class FadingPlayer(
    private val inner: DrmPlayer,
    /** The player's life: with it cancelled nothing is passed on any more. */
    scope: CoroutineScope,
    private val nowMs: () -> Long,
    /** The length of the fade at the end of a song, 0 for none. */
    private val crossfadeMs: () -> Long,
) : DrmPlayer by inner {
    /** [then] is done in silence (the pause, the load of the next song); null for a rise. */
    private class Ramp(val from: Double, val startedAt: Long, val ms: Long, val toPause: Boolean = false, val then: (() -> Unit)? = null)
    private class Sleep(val startedAt: Long, val ms: Long, val done: CompletableDeferred<Unit>)

    private val steps = Channel<() -> Unit>(Channel.UNLIMITED)

    private var volume = FULL
    private var sentVolume = FULL
    private var level = 1.0
    private var sleepLevel = 1.0
    private var ramp: Ramp? = null
    private var sleep: Sleep? = null
    private var riseMs = RISE_MS

    private var playing = false
    /** Paused from here: a position still on its way is not a song that plays. */
    private var pauseSent = false
    private var muted = false
    private var speed = 1.0
    private var durationMs = 0L
    private var position = 0L
    private var positionAtMs = 0L
    /** A next song was prepared: without one the end of the song is left as it is. */
    private var hasNext = false
    private var crossing = false

    init {
        scope.launch {
            while (true) {
                @OptIn(ExperimentalCoroutinesApi::class)
                val step = select<(() -> Unit)?> {
                    steps.onReceive { it }
                    if (fading()) onTimeout(if (ramp != null) RAMP_STEP_MS else STEP_MS) { null }
                }
                step?.invoke()
                tick()
            }
        }
    }

    private fun post(step: () -> Unit) { steps.trySend(step) }

    /**
     * Loads asked for and not yet given to [inner]: the song going out still tells its place then,
     * which would be taken for the new song's. Only an error goes out, as in the player itself.
     */
    private val loadsWaiting = MutableStateFlow(0)

    override fun setListener(listener: (PlayerEvent) -> Unit) = inner.setListener { e ->
        if (e is PlayerEvent.Error || loadsWaiting.value == 0) {
            post { heard(e) }
            listener(e)
        }
    }

    override fun load(media: PlayableMedia, positionMs: Long, playWhenReady: Boolean, licence: LicenceChannel) {
        loadsWaiting.update { it + 1 }
        command {
            val now = {
                loadsWaiting.update { it - 1 }
                loadNow(media, positionMs, playWhenReady, licence)
            }
            if (playing && !muted && level * sleepLevel > UNHEARD) ramp = Ramp(level, nowMs(), SKIP_MS, then = now) else now()
        }
    }

    private fun loadNow(media: PlayableMedia, positionMs: Long, playWhenReady: Boolean, licence: LicenceChannel) {
        val next = crossing
        ramp = null
        crossing = false; playing = false; pauseSent = false; hasNext = false
        durationMs = media.durationMs
        at(positionMs)
        riseMs = if (next) CROSSFADE_IN_MS else RISE_MS
        // Any other song starts at once on its level, set after the load: the song before it is gone then.
        if (next) { level = 0.0; apply() }
        inner.load(media, positionMs, playWhenReady, licence)
        if (!next) level = 1.0
    }

    /** A command of the engine's: a load still fading the song before it goes first, so they keep their order. */
    private fun command(step: () -> Unit) = post { loadWaiting(); step() }
    private fun loadWaiting() { ramp?.takeIf { !it.toPause }?.then?.let { ramp = null; it() } }

    override fun preload(media: PlayableMedia, licence: LicenceChannel) = command { hasNext = true; inner.preload(media, licence) }

    override fun pause() = command {
        if (!playing || muted || level * sleepLevel <= UNHEARD) pauseNow()
        else if (ramp?.toPause != true) ramp = Ramp(level, nowMs(), PAUSE_MS, toPause = true, then = ::pauseNow)
    }

    private fun pauseNow() {
        ramp = null
        playing = false; pauseSent = true
        inner.pause()
        level = 0.0
        riseMs = RISE_MS
        endSleep()
    }

    override fun resume() = command {
        if (ramp?.toPause == true) ramp = null
        pauseSent = false
        if (sleep == null) sleepLevel = 1.0
        inner.resume()
    }

    override fun stop() = command {
        inner.stop()
        ramp = null
        playing = false; pauseSent = false; hasNext = false; crossing = false
        level = 1.0
        endSleep()
    }

    override fun seekTo(positionMs: Long) = command { inner.seekTo(positionMs) }
    override fun setVolume(volume: Int) = post { this.volume = volume.coerceIn(0, FULL) }
    override fun setSpeed(speed: Double) = command { at(positionNow()); this.speed = speed; inner.setSpeed(speed) }
    override fun setMuted(muted: Boolean) = command { this.muted = muted; inner.setMuted(muted) }

    /** Down to silence over [ms]: returns once there, for the pause that follows. Cancelled, the level comes back. */
    suspend fun fadeOut(ms: Long) {
        val done = CompletableDeferred<Unit>()
        post {
            sleep?.done?.complete(Unit)
            if (playing && ms > 0) sleep = Sleep(nowMs(), ms, done) else done.complete(Unit)
        }
        try {
            done.await()
        } catch (e: CancellationException) {
            post {
                // Also when silence was just reached: no pause follows any more.
                if (sleep == null || sleep?.done === done) {
                    level *= sleepLevel
                    endSleep()
                }
            }
            throw e
        }
    }

    private fun endSleep() {
        sleep?.done?.complete(Unit)
        sleep = null
        sleepLevel = 1.0
    }

    private fun heard(e: PlayerEvent) {
        when (e) {
            is PlayerEvent.Loaded -> if (e.durationMs > 0) durationMs = e.durationMs
            is PlayerEvent.Playing -> { pauseSent = false; playing = true; at(e.positionMs) }
            is PlayerEvent.Position -> if (!pauseSent) { playing = true; at(e.positionMs) }
            is PlayerEvent.Seeked -> at(e.positionMs)
            is PlayerEvent.Paused, is PlayerEvent.Buffering, is PlayerEvent.Ended, is PlayerEvent.Error -> {
                ramp?.then?.let { ramp = null; it() }
                playing = false
                ramp = null
            }
        }
    }

    private fun at(positionMs: Long) { position = positionMs; positionAtMs = nowMs() }
    private fun positionNow(): Long = if (playing) position + ((nowMs() - positionAtMs) * speed).toLong() else position

    /** Where the level belongs at this place in the song. */
    private fun wanted(): Double {
        val window = if (hasNext && !muted) minOf(crossfadeMs(), durationMs / 2) else 0L
        // What is left, in real time: an episode at double speed is over twice as soon.
        val left = ((durationMs - positionNow()) / speed).toLong()
        if (window <= 0 || left >= window) return 1.0
        return CROSSFADE_FLOOR + (1.0 - CROSSFADE_FLOOR) * left.coerceAtLeast(0) / window
    }

    private fun fading(): Boolean = ramp != null || sleep != null || (playing && (level < 1.0 || crossing))

    private fun tick() {
        val now = nowMs()
        sleep?.let { s ->
            sleepLevel = (1.0 - (now - s.startedAt).toDouble() / s.ms).coerceIn(0.0, 1.0)
            // Kept at 0 for the pause that follows, also over a change of song.
            if (sleepLevel <= 0.0) { sleep = null; s.done.complete(Unit) }
        }
        if (playing) {
            val wanted = wanted()
            crossing = wanted < 1.0
            if (ramp == null && level < wanted - UNHEARD) ramp = Ramp(level, now, riseMs)
            val r = ramp
            if (r == null) level = wanted
            else {
                val t = ((now - r.startedAt).toDouble() / r.ms).coerceIn(0.0, 1.0)
                level = r.from + ((if (r.then != null) 0.0 else wanted) - r.from) * t
                if (t >= 1.0) { ramp = null; if (r.then != null) { apply(); r.then.invoke() } }
            }
        }
        apply()
    }

    private fun apply() {
        val heard = level * sleepLevel
        val v = (volume * heard * heard * heard).roundToInt()
        if (v != sentVolume) { sentVolume = v; inner.setVolume(v) }
    }

    companion object {
        /** The page's own times (SpotifyPlayer): a pause, a resume, the song after a crossfade. */
        const val PAUSE_MS = 160L
        /** Before another song cuts this one off: only long enough that it does not click. */
        const val SKIP_MS = 60L
        const val RISE_MS = 500L
        const val CROSSFADE_IN_MS = 600L
        private const val RAMP_STEP_MS = 20L
        private const val STEP_MS = 50L
        private const val FULL = 65535
        /** Where a crossfade ends, as the page does: 2 % of the amplitude. */
        private const val CROSSFADE_FLOOR = 0.2714
        private const val UNHEARD = 0.03
    }
}
