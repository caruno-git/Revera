// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.music.spotui.di

import android.os.SystemClock
import app.myspoti.api.NowPlaying
import app.myspoti.api.Queue
import app.myspoti.engine.NativeEngine
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AutoplayPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal data class NativeRadioPlan(
    val contextUri: String,
    val firstUri: String,
    val order: List<String>? = null,
)

/** Resolves a Fusion song-radio batch (falling back to Spotify's radio playlist) distinct from [seed]. */
internal suspend fun resolveNativeRadioContinuation(
    seed: String,
    fallbackContextUri: String?,
    seedSong: SongsModel? = null,
): NativeRadioPlan {
    val tail = SongPlayer.queueManager.upcomingTailSongs(seedSong)
    val fused = withTimeout(RADIO_TIMEOUT_MS) {
        MobileAutoplay.resolveRadioBatch(seed, seedSong, fallbackContextUri, queueTail = tail)
    }
    if (fused != null) {
        val (stationUri, batch) = fused
        val uris = batch.mapNotNull { t ->
            t.spotifyTrackId.takeIf(String::isNotBlank)?.let { "spotify:track:$it" }
        }
        if (uris.isNotEmpty()) {
            SongPlayer.registerContextName(
                stationUri,
                Graph.app.getString(R.string.song_radio_name, seedSong?.title?.ifBlank { null } ?: batch.first().title),
            )
            return NativeRadioPlan(stationUri, uris.first(), order = uris)
        }
    }
    val spotify = MyspotiRuntime.spotify
    val radio = withTimeout(RADIO_TIMEOUT_MS) {
        spotify.extras.radio(seed)
            ?: fallbackContextUri?.takeIf {
                it.startsWith("spotify:playlist:") || it.startsWith("spotify:album:") || it.startsWith("spotify:artist:")
            }?.let { spotify.extras.radio(it) }
    } ?: error("radio unavailable")
    val tracks = withTimeout(RADIO_TIMEOUT_MS) {
        spotify.playlists.tracks(radio, 0, 30).items
    }.filter { item -> item.uri != seed && item.uri.startsWith("spotify:track:") }
    val first = tracks.firstOrNull() ?: error("radio returned no next song")
    return NativeRadioPlan(radio, first.uri, order = null)
}

private const val RADIO_TIMEOUT_MS = 10_000L

/** Coalesces rapid next/previous taps, drives song radio at queue end, and recovers stuck skips. */
internal class NativeAudioStepQueue(
    private val scope: CoroutineScope,
    private val diagnostics: NativeAudioDiagnostics,
) {
    private val queuedSteps = AtomicInteger(0)
    private val lastNextTap = AtomicLong(0L)
    private val drainingSteps = AtomicBoolean(false)
    private var skipWatch: Job? = null
    private var lastNativeRadioSeed = ""
    private var lastNativeRadioAt = 0L

    val skipInFlight: Boolean get() = drainingSteps.get() || queuedSteps.get() != 0
    val queuedCount: Int get() = queuedSteps.get()

    fun clearQueued() {
        queuedSteps.set(0)
    }

    fun cancelWatch() {
        skipWatch?.cancel()
    }

    fun skipNextQueued() {
        NativeAudio.invalidateRecovery()
        lastNextTap.set(SystemClock.elapsedRealtime())
        queuedSteps.incrementAndGet()
        diagnostics.commandAtMs = System.currentTimeMillis()
        drainSteps()
    }

    fun skipPrevQueued() {
        NativeAudio.invalidateRecovery()
        val cur = queuedSteps.get()
        if (cur > 0) {
            queuedSteps.decrementAndGet()
            return
        }
        queuedSteps.decrementAndGet()
        diagnostics.commandAtMs = System.currentTimeMillis()
        drainSteps()
    }

    private fun forwardQueue(queue: Queue?): NativeEngine.ForwardQueue? {
        val current = queue?.current ?: return null
        fun entry(item: NowPlaying) = NativeEngine.QueueEntry(item.uri, item.uid)
        return NativeEngine.ForwardQueue(entry(current), (queue.queued + queue.nextUp).map(::entry))
    }

    private suspend fun collectSteps(): Int {
        val deadline = SystemClock.elapsedRealtime() + NEXT_BATCH_MAX_MS
        while (queuedSteps.get() > 0) {
            val now = SystemClock.elapsedRealtime()
            val wait = minOf(lastNextTap.get() + NEXT_QUIET_MS, deadline) - now
            if (wait <= 0L) break
            delay(wait)
        }
        return queuedSteps.getAndSet(0)
    }

    private fun drainSteps() {
        if (!drainingSteps.compareAndSet(false, true)) return
        scope.launch {
            try {
                // Once a step had to be played cold, the engine has no song to skip from: further
                // taps in the same burst would each ask for another transfer and wait for it.
                var coldStep = false
                while (NativeAudio.on && !coldStep) {
                    val delta = collectSteps()
                    if (delta == 0) break
                    if (delta > 0) {
                        val active = NativeAudio.currentEngine()
                        val from = active?.now?.value?.uri
                        val fallbackCtx = active?.now?.value?.contextUri ?: NativeAudio.lastPlayContextUri()
                        if ((!SongPlayer.hasNonAutoplaySongAfter() || active?.hasNoNonAutoplayNext() == true) &&
                            startNativeSongRadio(from, fallbackCtx)
                        ) {
                            continue
                        }
                        if (delta > 1) {
                            if (tryJumpForward(delta)) {
                                watchSkip(from, diagnostics.commandAtMs)
                                continue
                            }
                            diagnostics.log("next burst: no verified target for $delta steps, using normal Next")
                        }
                        repeat(delta) {
                            if (coldStep || !NativeAudio.on) return@repeat
                            coldStep = runSingleStep(forward = true)
                        }
                        if (!coldStep) watchSkip(from, diagnostics.commandAtMs)
                    } else {
                        repeat(-delta) {
                            if (coldStep || !NativeAudio.on) return@repeat
                            coldStep = runSingleStep(forward = false)
                        }
                    }
                }
                if (coldStep || !NativeAudio.on) queuedSteps.set(0)
            } finally {
                drainingSteps.set(false)
                if (queuedSteps.get() != 0) drainSteps()
            }
        }
    }

    private suspend fun tryJumpForward(delta: Int): Boolean = try {
        withTimeout(STEP_TIMEOUT_MS) {
            NativeAudio.foreground()
            val e = NativeAudio.ready()
            val player = MyspotiRuntime.spotify.player
            val sent = e.now.value != null && (
                e.jumpForward(delta) { forwardQueue(player.queue.value) } ||
                    run {
                        val queue = try {
                            withTimeoutOrNull(800L) { player.readQueue() }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            null
                        }
                        queue != null && NativeAudio.currentEngine() === e && e.jumpForward(delta) { forwardQueue(queue) }
                    }
                )
            if (sent) diagnostics.log("next burst: sent one jump for $delta steps")
            sent
        }
    } catch (e: TimeoutCancellationException) {
        diagnostics.log("next burst timed out: ${e.message}")
        // It may already have reached Spotify; do not send the same burst twice.
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The server may have applied the command despite a failed response.
        diagnostics.log("next burst failed: ${e.message}")
        true
    }

    private suspend fun runSingleStep(forward: Boolean): Boolean {
        diagnostics.commandAtMs = System.currentTimeMillis()
        var cold = false
        try {
            withTimeout(STEP_TIMEOUT_MS) {
                NativeAudio.foreground()
                val e = NativeAudio.ready()
                if (NativeAudio.ensureActiveSession(e)) {
                    if (forward) e.skipNext() else e.previous()
                } else {
                    SongPlayer.playColdStepFromNative(forward = forward)
                    cold = true
                }
            }
        } catch (e: TimeoutCancellationException) {
            diagnostics.log("${if (forward) "skipNext" else "previous"} failed or hung: ${e.message}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostics.log("${if (forward) "skipNext" else "previous"} failed: ${e.message}")
        }
        return cold
    }

    private fun startNativeSongRadio(seedUri: String?, fallbackContextUri: String? = null): Boolean {
        val seed = seedUri?.takeIf { it.startsWith("spotify:track:") } ?: return false
        if (!AutoplayPref.on || DataSaver.active || SongPlayer.repeatMode.value != LocalRepeat.OFF) return false
        if (MyspotiRuntime.isStarted && MyspotiRuntime.spotify.jam.session.value != null) return false
        val now = System.currentTimeMillis()
        if (seed == lastNativeRadioSeed && now - lastNativeRadioAt < RADIO_DEBOUNCE_MS) return true
        lastNativeRadioSeed = seed
        lastNativeRadioAt = now
        val e = NativeAudio.currentEngine() ?: return false
        val seedSong = SongPlayer.queueManager.engineQueue.value.current
        scope.launch {
            fun stillValid() =
                NativeAudio.currentEngine() === e && NativeAudio.on && AutoplayPref.on && NativeAudio.lastPauseAtMs() <= now
            try {
                if (!stillValid()) return@launch
                diagnostics.log("autoplay (native): starting Fusion song radio for $seed")
                val plan = resolveNativeRadioContinuation(seed, fallbackContextUri, seedSong)
                if (!stillValid()) return@launch
                diagnostics.log("autoplay (native): continuing in ${plan.contextUri} -> ${plan.firstUri} (order=${plan.order?.size ?: 0})")
                e.play(plan.contextUri, plan.firstUri, order = plan.order, shuffle = if (plan.order != null) false else null)
            } catch (ce: CancellationException) {
                if (ce is TimeoutCancellationException) {
                    diagnostics.log("autoplay (native) failed: ${ce.javaClass.simpleName}: ${ce.message}")
                } else {
                    throw ce
                }
            } catch (ex: Exception) {
                diagnostics.log("autoplay (native) failed: ${ex.javaClass.simpleName}: ${ex.message}")
            }
        }
        return true
    }

    private fun watchSkip(from: String?, at: Long) {
        if (from == null) return
        if (!SongPlayer.hasNonAutoplaySongAfter()) {
            startNativeSongRadio(from, NativeAudio.currentEngine()?.now?.value?.contextUri ?: NativeAudio.lastPlayContextUri())
            return
        }
        skipWatch?.cancel()
        skipWatch = scope.launch {
            delay(SKIP_WATCH_MS)
            if (!skipStuck(from, at)) return@launch
            diagnostics.log("skip stuck: ${NativeAudio.snapshot()}; asking for the skip again")
            try {
                withTimeout(STEP_TIMEOUT_MS) { NativeAudio.ready().skipNext() }
            } catch (e: TimeoutCancellationException) {
                diagnostics.log("repeated skip failed or hung: ${e.message}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostics.log("repeated skip failed or hung: ${e.message}")
            }
            delay(SKIP_STEP_MS)
            if (!skipStuck(from, at)) return@launch
            diagnostics.log("skip stuck still: ${NativeAudio.snapshot()}; playing the next song by name")
            SongPlayer.playColdStepFromNative(forward = true)
            delay(SKIP_STEP_MS)
            if (!skipStuck(from, at)) return@launch
            diagnostics.log("skip stuck for good: ${NativeAudio.snapshot()}")
            NativeAudio.setAside("a skip did not move the engine")
            delay(600L)
            SongPlayer.playColdStepFromNative(forward = true)
        }
    }

    private fun skipStuck(from: String, at: Long): Boolean {
        if (!NativeAudio.on || diagnostics.commandAtMs != at || skipInFlight ||
            NativeAudio.lastPauseAtMs() > at || NativeAudio.mirrors
        ) {
            return false
        }
        val now = NativeAudio.currentEngine()?.now?.value ?: return true
        return now.uri == from
    }

    private companion object {
        // A burst on the phone can include a >220 ms gap even during continuous tapping.
        const val NEXT_QUIET_MS = 320L
        const val NEXT_BATCH_MAX_MS = 2_000L
        const val STEP_TIMEOUT_MS = 8_000L
        const val SKIP_WATCH_MS = 6_000L
        const val SKIP_STEP_MS = 5_000L
        const val RADIO_DEBOUNCE_MS = 8_000L
    }
}
