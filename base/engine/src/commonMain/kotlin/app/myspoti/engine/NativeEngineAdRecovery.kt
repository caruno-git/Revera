// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Handles server-inserted ad breaks without fetching or reporting ad media (ADS.md): sends a
 * single `skip_next` on first encounter, falls back to the next playable music state in the
 * current state machine on repeated ad pushes, and retries briefly before reporting a stall.
 */
internal class NativeEngineAdRecovery(
    private val scope: CoroutineScope,
    private val lock: Mutex,
    private val emit: (EngineEvent) -> Unit,
    private val sendSkipNext: suspend () -> Boolean,
) {
    private var blockedAdUri: String? = null
    private var adStallReported = false

    fun clearBlock() {
        blockedAdUri = null
    }

    suspend fun handleAdTrack(
        state: SmState,
        track: SmTrack,
        paused: Boolean,
        previousPosition: Long?,
        acknowledgeAtMs: Long?,
        hasCurrentPlayback: () -> Boolean,
        currentMachine: () -> StateMachine?,
        onStopForAd: suspend () -> Unit,
        onAckOnly: suspend (Long) -> Unit,
        loadMusic: suspend (stateIndex: Int, state: SmState, track: SmTrack, paused: Boolean, previousPosition: Long?) -> Unit,
    ) {
        if (blockedAdUri != null && hasCurrentPlayback()) {
            if (acknowledgeAtMs != null) onAckOnly(acknowledgeAtMs)
            return
        }
        // No ad request is made and nothing is reported as played (decision of 2026-10-16).
        onStopForAd()
        if (blockedAdUri != null) {
            if (tryLoadMusicAfterAd(state, track.metadata.uri, paused, previousPosition, currentMachine, loadMusic)) {
                return
            }
            if (!adStallReported) {
                adStallReported = true
                val adUri = blockedAdUri ?: track.metadata.uri
                scheduleRetry(state, adUri, paused, previousPosition, hasCurrentPlayback, currentMachine, loadMusic)
            }
            return
        }
        blockedAdUri = track.metadata.uri
        adStallReported = false
        emit(EngineEvent.AdBreak(track.metadata.uri, track.metadata.duration))
        scope.launch {
            runCatching { sendSkipNext() }.onFailure { err ->
                val sm = currentMachine()
                val nextPair = sm?.states?.firstNotNullOfOrNull { st ->
                    val tr = sm.tracks.getOrNull(st.track)
                    if (tr != null && isMusicTrack(tr)) st to tr else null
                }
                if (sm != null && nextPair != null) {
                    lock.withLock {
                        val idx = sm.states.indexOfFirst { it.id == nextPair.first.id }
                        loadMusic(idx, nextPair.first, nextPair.second, paused, previousPosition)
                    }
                } else {
                    emit(EngineEvent.Failure("ad not passed: ${err.message}"))
                }
            }
        }
    }

    private fun scheduleRetry(
        state: SmState,
        adUri: String,
        paused: Boolean,
        previousPosition: Long?,
        hasCurrentPlayback: () -> Boolean,
        currentMachine: () -> StateMachine?,
        loadMusic: suspend (stateIndex: Int, state: SmState, track: SmTrack, paused: Boolean, previousPosition: Long?) -> Unit,
    ) {
        scope.launch {
            var recovered = false
            for (wait in AD_RETRY_WAITS) {
                delay(wait)
                recovered = lock.withLock {
                    if (blockedAdUri == null || hasCurrentPlayback()) {
                        true
                    } else {
                        try {
                            tryLoadMusicAfterAd(state, adUri, paused, previousPosition, currentMachine, loadMusic)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            false
                        }
                    }
                }
                if (recovered) break
            }
            if (!recovered) {
                lock.withLock {
                    if (blockedAdUri != null && !hasCurrentPlayback()) {
                        emit(EngineEvent.Failure("ad stalled: no music transition in server queue"))
                    }
                }
            }
        }
    }

    /**
     * Loads the first music after the ad at [state] in the current machine: through its
     * transitions, else the first music state the machine lists. [adUri] finds the ad's state
     * again when the machine was replaced since ([state] is another machine's then). True when
     * a song loaded (the ad stays blocked until a song plays, as before).
     */
    private suspend fun tryLoadMusicAfterAd(
        state: SmState,
        adUri: String,
        paused: Boolean,
        previousPosition: Long?,
        currentMachine: () -> StateMachine?,
        loadMusic: suspend (stateIndex: Int, state: SmState, track: SmTrack, paused: Boolean, previousPosition: Long?) -> Unit,
    ): Boolean {
        val sm = currentMachine() ?: return false
        val found = findMusicAfterAd(sm, state, adUri) ?: return false
        loadMusic(found.first, found.second, found.third, paused, previousPosition)
        blockedAdUri = adUri
        return true
    }

    companion object {
        // Waits before the post-ad search is retried on the next machines, then the engine stalls.
        private val AD_RETRY_WAITS = longArrayOf(2_000L, 4_000L)

        internal fun isMusicTrack(t: SmTrack): Boolean =
            t.contentType != "AD" &&
                (t.metadata.uri.startsWith("spotify:track:") || t.metadata.uri.startsWith("spotify:episode:"))

        internal fun findMusicAfterAd(sm: StateMachine, state: SmState, adUri: String): Triple<Int, SmState, SmTrack>? {
            fun isAd(st: SmState, uri: String?): Boolean =
                sm.tracks.getOrNull(st.track)?.let { it.contentType == "AD" && (uri == null || it.metadata.uri == uri) } == true

            val start = sm.states.firstOrNull { it.id == state.id }
                ?: sm.states.firstOrNull { isAd(it, adUri) }
                ?: sm.states.firstOrNull { isAd(it, null) }

            if (start != null) {
                val visited = HashSet<String>()
                var cursor: SmState = start
                while (visited.add(cursor.id)) {
                    val ref = cursor.transitions.skipNext ?: cursor.transitions.advance ?: break
                    val idx = ref.stateIndex ?: break
                    val step = sm.states.getOrNull(idx) ?: break
                    cursor = step
                    val candidate = sm.tracks.getOrNull(step.track) ?: break
                    if (isMusicTrack(candidate)) return Triple(idx, step, candidate)
                }
            }

            val states = sm.states
            val count = states.size
            val startIdx = if (start != null) (states.indexOfFirst { it.id == start.id }.coerceAtLeast(0) + 1) else 0
            val limit = if (start != null && count > 0) count - 1 else count
            for (offset in 0 until limit) {
                val idx = (startIdx + offset) % count
                val st = states[idx]
                val candidate = sm.tracks.getOrNull(st.track) ?: continue
                if (isMusicTrack(candidate)) return Triple(idx, st, candidate)
            }
            return null
        }
    }
}
