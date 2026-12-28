// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.music.spotui.di

import android.content.Context
import android.content.Intent
import app.myspoti.engine.EngineEvent
import app.myspoti.engine.NativeEngine
import app.myspoti.engine.android.Media3DrmPlayer
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PhoneCall
import com.music.spotui.data.preferences.AutoplayPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Tracks engine playback events, dealer disconnect recovery, device take-back, and autoplay. */
internal class NativeAudioRecovery(
    private val scope: CoroutineScope,
    private val diagnostics: NativeAudioDiagnostics,
) {
    private data class LastPlay(
        val uri: String,
        val contextUri: String?,
        val positionMs: Long,
        val atMs: Long,
    )

    @Volatile
    private var lastPlay: LastPlay? = null

    private var pausedSince = 0L
    private var lastTakeBackAt = 0L

    /** Songs whose radio failed and for which Spotify's own autoplay was asked once. */
    private val autoplayFallbackAt = ConcurrentHashMap<String, Long>()
    private val recoveryGeneration = AtomicLong()

    fun lastContextUri(): String? = lastPlay?.contextUri

    fun invalidate() {
        recoveryGeneration.incrementAndGet()
    }

    fun clearLastPlay() {
        lastPlay = null
    }

    private fun ownsRecovery(generation: Long): Boolean =
        recoveryGeneration.get() == generation &&
            NativeAudio.on &&
            !NativeAudio.mirrors &&
            SongPlayer.chosenRemoteId == null &&
            !PhoneCall.busy

    fun attachObservers(
        observerScope: CoroutineScope,
        e: NativeEngine,
        p: Media3DrmPlayer,
    ) {
        // A pause the player made itself (focus lost, headphones out) becomes a pause command, so
        // the account's state follows and the engine reports it when the push comes back.
        p.onPlayerPause = { why ->
            if (NativeAudio.currentEngine() === e) {
                diagnostics.log("player paused itself: $why")
                observerScope.launch {
                    try {
                        e.pause()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (ex: Exception) {
                        diagnostics.log("self-pause command failed: ${ex.javaClass.simpleName}")
                    }
                }
            }
        }
        observerScope.launch {
            e.now.collect { n ->
                if (NativeAudio.currentEngine() !== e) return@collect
                if (n != null && n.uri.startsWith("spotify:") && n.durationMs > 0L) {
                    val at = System.currentTimeMillis()
                    if (n.playing) {
                        pausedSince = 0L
                        val pos = if (!n.buffering) n.positionMs + ((at - n.atMs) * n.speed).toLong() else n.positionMs
                        lastPlay = LastPlay(n.uri, n.contextUri, pos.coerceAtMost(n.durationMs), at)
                    } else if (pausedSince == 0L) {
                        pausedSince = at
                    } else if (at - pausedSince > PAUSE_EXPIRE_MS) {
                        lastPlay = null
                    }
                }
            }
        }
        observerScope.launch {
            e.events.collect { ev ->
                if (NativeAudio.currentEngine() !== e) return@collect
                handleEvent(e, ev)
            }
        }
    }

    private fun handleEvent(e: NativeEngine, ev: EngineEvent) {
        val description = if (ev === EngineEvent.Disconnected) "Disconnected" else ev.toString()
        diagnostics.lastEvent = description.take(120)
        diagnostics.log("event $description")
        if (ev is EngineEvent.Failure || ev is EngineEvent.Unauthorized) diagnostics.log("attention: $ev")

        if (ev is EngineEvent.Failure && ev.message.startsWith("player:")) {
            NativeAudio.setAside(ev.message)
        }
        if (ev is EngineEvent.Failure && ev.message.startsWith("ad stalled")) {
            NativeAudio.setAside(ev.message)
            if (adStallAdvances(NativeAudio.mirrors, LocalPlayer.active.value)) {
                scope.launch {
                    delay(800L)
                    SongPlayer.playColdStepFromNative(forward = true)
                }
            } else {
                diagnostics.log("ad stalled on the unheard mirror: the local song goes on, the mirror moves to the page")
            }
        }
        if (ev is EngineEvent.Disconnected) {
            handleDisconnect(e)
        }
        if (ev is EngineEvent.PlaybackTaken && SongPlayer.chosenRemoteId == null) {
            val takenUri = ev.uri
            if (takenUri != null) handlePlaybackTaken(e, takenUri, ev.positionMs)
        }
        if (ev is EngineEvent.ContextEnded && AutoplayPref.on) {
            handleContextEnded(e, ev)
        }
    }

    private fun handleDisconnect(e: NativeEngine) {
        val snapshot = e.now.value
        val generation = recoveryGeneration.get()
        // Do not turn a paused (or already replaced) session into a new play.
        val last = lastPlay?.takeIf {
            snapshot?.playing == true && snapshot.uri == it.uri && NativeAudio.lastPauseAtMs() < it.atMs
        }
        lastPlay = null
        NativeAudio.dropped(e)
        if (last == null) return
        scope.launch {
            delay(1_000L)
            if (NativeAudio.currentEngine() != null || !ownsRecovery(generation)) return@launch
            try {
                diagnostics.log("recovery #$generation: registering again and resuming ${last.uri}")
                val fresh = NativeAudio.ready()
                if (!ownsRecovery(generation) || NativeAudio.currentEngine() !== fresh) return@launch
                // Transfer may already restore the current song and its position. Never
                // send a second play plus a wall-clock extrapolated seek in that case.
                val since = fresh.clockMs()
                fresh.transfer("resume")
                if (!ownsRecovery(generation) || NativeAudio.currentEngine() !== fresh) return@launch
                if (fresh.awaitLoaded(last.uri, since, 2_500L) || fresh.now.value?.uri == last.uri) return@launch
                if (!ownsRecovery(generation) || NativeAudio.currentEngine() !== fresh || fresh.now.value != null) return@launch
                val context = last.contextUri?.takeIf { it.isNotBlank() && it != last.uri }
                val playSince = fresh.clockMs()
                if (context != null) fresh.play(context, last.uri) else fresh.play(last.uri)
                if (fresh.awaitLoaded(last.uri, playSince, NativeAudio.LOAD_WAIT_MS) &&
                    ownsRecovery(generation) && NativeAudio.currentEngine() === fresh
                ) {
                    val now = fresh.now.value
                    if (now?.uri == last.uri && last.positionMs > 0L && last.positionMs < now.durationMs) {
                        fresh.seekTo(last.positionMs)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                diagnostics.log("recovery #$generation failed: ${ex.javaClass.simpleName}")
            }
        }
    }

    private fun handlePlaybackTaken(e: NativeEngine, takenUri: String, takenPosition: Long) {
        scope.launch {
            val at = System.currentTimeMillis()
            if (at - lastTakeBackAt < TAKE_BACK_GAP_MS) return@launch
            lastTakeBackAt = at
            delay(500L)
            if (NativeAudio.currentEngine() !== e || !NativeAudio.on || SongPlayer.chosenRemoteId != null) return@launch
            try {
                diagnostics.log("playback taken by another device: bringing it back")
                e.transfer("resume")
                if (NativeAudio.currentEngine() !== e) return@launch
                val since = e.clockMs()
                e.play(takenUri, takenUri)
                if (takenPosition > 0L && e.awaitLoaded(takenUri, since, NativeAudio.LOAD_WAIT_MS)) {
                    e.seekTo(takenPosition)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                diagnostics.log("taking playback back failed: ${ex.message}")
            }
        }
    }

    private fun handleContextEnded(e: NativeEngine, ev: EngineEvent.ContextEnded) {
        val seed = ev.uri
        scope.launch {
            val endedAt = System.currentTimeMillis()
            fun stillOnEndedSong(): Boolean {
                if (NativeAudio.currentEngine() !== e || NativeAudio.lastPauseAtMs() > endedAt) return false
                val cur = e.now.value ?: return true
                return cur.uri == seed || !cur.playing
            }
            try {
                diagnostics.log("autoplay: ContextEnded for $seed (cur=${e.now.value?.uri}, playing=${e.now.value?.playing})")
                if (!stillOnEndedSong()) return@launch
                val ctxUri = ev.contextUri ?: e.now.value?.contextUri ?: lastPlay?.contextUri
                val seedSong = SongPlayer.queueManager.engineQueue.value.current
                val plan = resolveNativeRadioContinuation(seed, ctxUri, seedSong)
                if (!stillOnEndedSong()) return@launch
                diagnostics.log("autoplay: continuing in ${plan.contextUri} -> ${plan.firstUri} (order=${plan.order?.size ?: 0})")
                e.play(plan.contextUri, plan.firstUri, order = plan.order, shuffle = if (plan.order != null) false else null)
            } catch (ce: CancellationException) {
                if (ce is TimeoutCancellationException) {
                    handleAutoplayFailure(e, seed, ce)
                } else {
                    throw ce
                }
            } catch (ex: Exception) {
                handleAutoplayFailure(e, seed, ex)
            }
        }
    }

    private fun handleAutoplayFailure(e: NativeEngine, seed: String, error: Exception) {
        diagnostics.log("autoplay failed: ${error.javaClass.simpleName}: ${error.message}")
        // A radio we could not ask must not end the music. The song alone lets Spotify's own
        // autoplay choose what comes next; once per song so a failing radio cannot loop.
        val now = System.currentTimeMillis()
        if (now - (autoplayFallbackAt[seed] ?: 0L) <= AUTOPLAY_FALLBACK_WINDOW_MS) return
        if (autoplayFallbackAt.size > MAX_FALLBACK_TRACKS) autoplayFallbackAt.clear()
        autoplayFallbackAt[seed] = now
        scope.launch {
            try {
                if (NativeAudio.currentEngine() === e) e.play(seed)
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                diagnostics.log("autoplay fallback failed: ${ex.message}")
            }
        }
    }

    private companion object {
        const val PAUSE_EXPIRE_MS = 3_000L
        const val TAKE_BACK_GAP_MS = 10_000L
        const val AUTOPLAY_FALLBACK_WINDOW_MS = 60_000L
        const val MAX_FALLBACK_TRACKS = 64
    }
}

/** Debug broadcast command dispatcher (`native-*`) for [NativeAudio]. */
internal object NativeAudioCommands {
    fun dispatch(
        context: Context,
        cmd: String,
        intent: Intent,
        scope: CoroutineScope,
        diagnostics: NativeAudioDiagnostics,
    ): String {
        val arg = intent.getStringExtra("arg")?.trim().orEmpty()
        val app = context.applicationContext
        if (cmd == "native-status") return NativeAudio.statusSummary()
        if (cmd == "native-audio") {
            if (arg == "on" || arg == "off") NativeAudio.set(app, arg == "on")
            val asideNote = if (NativeAudio.enabled && !NativeAudio.on) " (left aside, the page plays)" else ""
            return "native audio ${if (NativeAudio.enabled) "on" else "off"}$asideNote"
        }
        if (cmd == "native-log") {
            return diagnostics.tail(arg.toIntOrNull() ?: 60)
        }
        if (!MyspotiRuntime.isStarted) return "error: the app's runtime is not started (open the app once)"
        diagnostics.log("command $cmd ${arg.take(80)}")
        scope.launch {
            try {
                when (cmd) {
                    "native-play" -> {
                        require(arg.startsWith("spotify:")) { "native-play needs a spotify: uri" }
                        val e = NativeAudio.startEngine(app, intent.getBooleanExtra("l3", false))
                        diagnostics.commandAtMs = System.currentTimeMillis()
                        e.play(arg)
                    }
                    "native-pause" -> NativeAudio.currentEngine()?.pause()
                    "native-resume" -> NativeAudio.currentEngine()?.resume()
                    "native-seek" -> NativeAudio.currentEngine()?.seekTo(
                        arg.toLongOrNull() ?: error("native-seek needs a position in ms"),
                    )
                    "native-next" -> NativeAudio.currentEngine()?.let { e ->
                        diagnostics.commandAtMs = System.currentTimeMillis()
                        if (arg.startsWith("spotify:")) e.play(arg) else e.skipNext()
                    }
                    "native-prev" -> NativeAudio.currentEngine()?.previous()
                    "native-transfer" -> NativeAudio.startEngine(app, intent.getBooleanExtra("l3", false)).transfer("restore")
                    "native-stop" -> NativeAudio.stopEngine()
                    else -> diagnostics.log("unknown command $cmd")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                diagnostics.log("$cmd failed: ${ex.javaClass.simpleName}: ${ex.message}")
            }
        }
        return "sent $cmd"
    }
}
