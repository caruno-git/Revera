package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.PlayerState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cbrt

/**
 * Manages end-of-track crossfade ramp scheduling, fail-safe volume restoration, and state-change
 * disarming for [SpotifyPlayerAudio].
 */
internal class SpotifyPlayerCrossfade(
    private val player: SpotifyPlayer,
    private val audio: SpotifyPlayerAudio,
) {
    private val bridge get() = player.bridge
    private val scope get() = player.scope
    private val clock get() = player.clock

    /** Crossfade length in seconds (0 = off). */
    @Volatile var seconds: Int = 0
        set(value) {
            val v = value.coerceIn(0, SpotifyPlayer.CROSSFADE_MAX_SECONDS)
            if (field == v) return
            field = v
            // Turned off while a ramp runs: the sound comes back at once rather than at the end
            // of a fade nobody wants any more.
            if (v == 0) {
                val was = armed
                disarm()
                if (was) scope.launch { runCatching { audio.restoreLevel() } }
            }
        }

    /** The page's element level, ramped down over the last seconds of a song. */
    @Volatile var armed: Boolean = false
        private set

    /** The song the ramp belongs to: the song after it (another uri) ends the fade-out. */
    @Volatile private var uri: String? = null

    /** When the ramp will have reached its floor; past that the next song must have come. */
    @Volatile private var until = 0L

    /** The fail-safe that puts the level back if the page never moved on. */
    private var failsafeJob: Job? = null

    /** Arms the fade-out on the dot when its window opens between two watcher ticks. */
    private var timerJob: Job? = null

    fun onState(s: PlayerState?) {
        if (!armed) return
        val item = s?.item
        when {
            // An ad takes the sound over (and is muted on its own): the fade is over.
            item?.kind == ItemKind.AD -> disarm()
            item != null && item.uri != uri -> {
                val from = uri
                disarm()
                audio.riseWhenSongPlays(from, player.lastMedia?.own?.takeIf { it > 0.01 } ?: 1.0, SpotifyPlayer.CROSSFADE_IN_MS)
            }
        }
    }

    fun disarm() {
        armed = false
        uri = null
        until = 0L
        failsafeJob?.cancel()
        failsafeJob = null
    }

    fun reset() {
        disarm()
        timerJob?.cancel()
        timerJob = null
    }

    /** Ends a crossfade; [restore] puts the element back on the page player's own volume. */
    suspend fun end(restore: Boolean) {
        if (!armed) return
        disarm()
        if (restore) runCatching { audio.restoreLevel() }
    }

    /** Returns true while crossfade owns the element level (restoring if past its deadline). */
    suspend fun guardIfArmed(): Boolean {
        if (!armed) return false
        if (clock() >= until) {
            bridge.logger?.invoke("crossfade overdue: volume restored")
            end(restore = true)
        }
        return true
    }

    /**
     * Called each watch tick: arms the fade-out when the song is inside its last [seconds].
     */
    suspend fun tick(s: PlayerState?, media: SpotifyPlayerMedia?, now: Long) {
        val secs = seconds
        if (secs <= 0 || s == null || s.isPaused || player._adPlaying.value) {
            end(restore = true)
            return
        }
        val item = s.item ?: return
        if (item.kind == ItemKind.AD || item.durationMs <= 0) return
        if (media?.active == false) {
            end(restore = true)
            return
        }
        val window = secs * 1000L
        val remaining = item.durationMs - s.positionAt(now)
        if (armed) {
            if (item.uri != uri || remaining > window) end(restore = true)
            return
        }
        if (remaining > window && remaining <= window + WATCH_TICK_WINDOW_MS) {
            if (timerJob?.isActive != true) timerJob = scope.launch {
                delay(remaining - window)
                val st = player._state.value ?: return@launch
                if (armed || st.isPaused || st.item?.uri != item.uri) return@launch
                tick(st, player.lastMedia, clock())
            }
            return
        }
        if (remaining <= 0 || remaining > window) return
        if (s.next == null && player.upcoming().isEmpty()) return
        val own = (media?.own ?: 1.0).coerceIn(0.0, 1.0)
        if (own <= 0.001) return
        arm(item.uri, remaining, own)
    }

    private suspend fun arm(trackUri: String, remainingMs: Long, own: Double) {
        val steps = (remainingMs / CROSSFADE_STEP_MS).toInt().coerceIn(2, CROSSFADE_MAX_STEPS)
        val per = (remainingMs / steps).coerceAtLeast(1L)
        val floor = cbrt(SpotifyPlayer.CROSSFADE_FLOOR)
        val levels = (1..steps).map { i ->
            val p = 1.0 - (1.0 - floor) * i / steps
            (own * p * p * p).coerceAtLeast(SpotifyPlayer.CROSSFADE_SILENT)
        }
        armed = true
        uri = trackUri
        until = clock() + remainingMs + SpotifyPlayer.CROSSFADE_FAILSAFE_MS
        failsafeJob?.cancel()
        failsafeJob = scope.launch {
            delay(remainingMs + SpotifyPlayer.CROSSFADE_FAILSAFE_MS)
            if (armed) {
                bridge.logger?.invoke("crossfade left the sound down ${(remainingMs + SpotifyPlayer.CROSSFADE_FAILSAFE_MS) / 1000}s: volume restored")
                end(restore = true)
            }
        }
        bridge.logger?.invoke("crossfade: ${remainingMs / 1000.0}s out on ${player._state.value?.item?.name}")
        runCatching {
            audio.fade(
                levels,
                ms = per,
                riseMs = SpotifyPlayer.CROSSFADE_IN_MS,
                riseWaitMs = remainingMs + SpotifyPlayer.CROSSFADE_FAILSAFE_MS,
            )
        }.onFailure { end(restore = true) }
    }

    private companion object {
        const val CROSSFADE_STEP_MS = 100L
        const val CROSSFADE_MAX_STEPS = 60
        const val WATCH_TICK_WINDOW_MS = 2_000L
    }
}
