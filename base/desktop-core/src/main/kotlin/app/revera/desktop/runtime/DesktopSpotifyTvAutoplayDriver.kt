/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

internal typealias SpotifyTvRecommendFn = suspend (
    seedTrack: DesktopAudioTrack?,
    contextUri: String?,
    sessionState: DesktopAutoplaySessionState,
    queueTail: List<DesktopAudioTrack>,
    limit: Int,
) -> List<DesktopAudioTrack>

/**
 * Coordinates endless autoplay on Spotify TV (Harmony 4.83.0) without hijacking active playlists.
 *
 * Pre-warms recommendations when one non-queued track remains (`nonQueuedUpcoming == 1`),
 * appends verified `spotify:track:` URIs only after playlist items are exhausted
 * (`nonQueuedUpcoming == 0 && queuedUpcoming <= 2`), ignores ads/episodes/paused states,
 * and supports manual-next continuation when Harmony's upcoming queue is empty.
 */
internal class DesktopSpotifyTvAutoplayDriver(
    private val scope: CoroutineScope,
    private val settingsStore: DesktopSettingsStore,
    private val sessionState: DesktopAutoplaySessionState,
    private val logger: DesktopLogger,
    private val activeProvider: () -> Boolean,
    private val recommendTracks: SpotifyTvRecommendFn,
    private val autoplaySuppressedProvider: () -> Boolean = { false },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val retryCooldownMs: Long = DEFAULT_RETRY_COOLDOWN_MS,
) {
    constructor(
        scope: CoroutineScope,
        settingsStore: DesktopSettingsStore,
        sessionState: DesktopAutoplaySessionState,
        logger: DesktopLogger,
        activeProvider: () -> Boolean,
        autoplayRecommender: DesktopAutoplayRecommender,
        autoplaySuppressedProvider: () -> Boolean = { false },
        clockMs: () -> Long = System::currentTimeMillis,
        retryCooldownMs: Long = DEFAULT_RETRY_COOLDOWN_MS,
    ) : this(
        scope = scope,
        settingsStore = settingsStore,
        sessionState = sessionState,
        logger = logger,
        activeProvider = activeProvider,
        recommendTracks = { seedTrack, contextUri, session, queueTail, limit ->
            autoplayRecommender.recommendBatch(
                seedTrack = seedTrack,
                contextUri = contextUri,
                sessionState = session,
                queueTail = queueTail,
                limit = limit,
                requireSpotifyUris = true,
            )
        },
        autoplaySuppressedProvider = autoplaySuppressedProvider,
        clockMs = clockMs,
        retryCooldownMs = retryCooldownMs,
    )

    private val generation = AtomicLong(0L)
    private val actionMutex = Mutex()
    private val stateLock = Any()

    private var activeContextUri: String? = null
    private var prewarmedTracks: List<DesktopAudioTrack> = emptyList()
    private var prewarmedGeneration: Long = -1L
    private var prewarmInFlight: Boolean = false
    private var lastPrewarmKey: String? = null
    private var lastPrewarmAtMs: Long = 0L
    private var lastEnqueueKey: String? = null
    private var lastEnqueueAtMs: Long = 0L
    private val inFlightJobs = HashSet<Job>()

    fun onContextStarted(
        contextUri: String?,
        anchorTracks: List<DesktopAudioTrack> = emptyList(),
        startIndex: Int = 0,
    ) {
        val cleanContext = contextUri?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("spotify:ad:") }
        val toCancel = resetStateLocked(nextContextUri = cleanContext)
        toCancel.forEach { it.cancel() }
        sessionState.resetForContext(cleanContext, anchorTracks, startIndex)
    }

    fun onDeactivated() {
        val toCancel = resetStateLocked(nextContextUri = null)
        toCancel.forEach { it.cancel() }
    }

    fun onRemoteState(
        player: Player,
        remoteState: PlayerState,
        remoteQueue: Queue?,
        mappedState: DesktopPlaybackState? = null,
    ) {
        if (!activeProvider() || autoplaySuppressedProvider() || !settingsStore.current().autoplayEnabled) return
        val item = eligibleAutoplayTrackItem(remoteState, requirePlaying = true) ?: return
        val queueCurrent = remoteQueue?.current
        if (queueCurrent != null && queueCurrent.uri != item.uri) return

        val nextUp = remoteQueue?.nextUp ?: listOfNotNull(remoteState.next)
        val nonQueuedUpcoming = nextUp.count { it.provider != QUEUE_PROVIDER }
        val queuedUpcoming = nextUp.count { it.provider == QUEUE_PROVIDER }
        val currentTrack = mappedState?.currentTrack?.takeIf { it.uri == item.uri }
            ?: item.toRemoteSpotifyAudioTrack()
        val effectiveContext = resolveContextUri(remoteState)
        val queueTail = buildQueueTail(currentTrack, nextUp)

        when {
            nonQueuedUpcoming == 1 && queuedUpcoming == 0 -> {
                schedulePrewarm(
                    currentTrack = currentTrack,
                    contextUri = effectiveContext,
                    nextUp = nextUp,
                    queueTail = queueTail,
                )
            }
            nonQueuedUpcoming == 0 && queuedUpcoming <= ENQUEUE_QUEUED_THRESHOLD -> {
                scheduleEnqueue(
                    player = player,
                    remoteState = remoteState,
                    remoteQueue = remoteQueue,
                    currentTrack = currentTrack,
                    queuedUpcoming = queuedUpcoming,
                )
            }
        }
    }

    suspend fun tryManualNextOrAutoplay(player: Player): Boolean {
        val state = player.state.value ?: return false
        val item = state.item ?: return false
        if (item.kind == ItemKind.AD || DesktopAutoplaySessionState.isAdUri(item.uri)) return false

        val nextUp = player.queue.value?.nextUp ?: listOfNotNull(state.next)
        if (nextUp.isNotEmpty()) {
            if (!state.restrictions.canSkipNext) return false
            player.next()
            return true
        }

        if (autoplaySuppressedProvider() || !settingsStore.current().autoplayEnabled ||
            state.repeat != Repeat.OFF || item.kind != ItemKind.TRACK
        ) {
            return false
        }

        val currentTrack = item.toRemoteSpotifyAudioTrack()
        return actionMutex.withLock {
            if (autoplaySuppressedProvider()) return@withLock false
            val expectedGen = generation.get()
            var selected = filterCandidates(consumePrewarmed(expectedGen), currentTrack, emptyList())
            if (selected.isEmpty()) {
                val fetched = fetchSafe(currentTrack, resolveContextUri(state), listOf(currentTrack))
                selected = filterCandidates(fetched, currentTrack, emptyList())
            }
            if (selected.isEmpty() || generation.get() != expectedGen || autoplaySuppressedProvider()) return@withLock false
            val uris = selected.map { it.uri }
            player.play(contextUri = uris.first(), order = uris)
            sessionState.registerPlayedOrQueued(selected)
            logger.debug(TAG, "Spotify TV manual-next autoplay started ${uris.size} tracks")
            true
        }
    }

    internal fun prewarmedCountForTest(): Int = synchronized(stateLock) { prewarmedTracks.size }

    private fun schedulePrewarm(
        currentTrack: DesktopAudioTrack,
        contextUri: String?,
        nextUp: List<NowPlaying>,
        queueTail: List<DesktopAudioTrack>,
    ) {
        val expectedGen = generation.get()
        val key = "$expectedGen|${currentTrack.uri}"
        val now = clockMs()
        synchronized(stateLock) {
            if (prewarmedGeneration == expectedGen && prewarmedTracks.isNotEmpty()) return
            if (prewarmInFlight) return
            if (lastPrewarmKey == key && (now - lastPrewarmAtMs) < retryCooldownMs) return
            lastPrewarmKey = key
            lastPrewarmAtMs = now
            prewarmInFlight = true
        }
        launchTracked(expectedGen) {
            try {
                actionMutex.withLock {
                    if (!isAutoplayRunActive(expectedGen)) return@withLock
                    val fetched = fetchSafe(currentTrack, contextUri, queueTail)
                    val filtered = filterCandidates(fetched, currentTrack, nextUp)
                    if (isAutoplayRunActive(expectedGen) && filtered.isNotEmpty()) {
                        synchronized(stateLock) {
                            if (generation.get() == expectedGen) {
                                prewarmedTracks = filtered
                                prewarmedGeneration = expectedGen
                            }
                        }
                        logger.debug(TAG, "Spotify TV autoplay pre-warmed ${filtered.size} tracks")
                    }
                }
            } finally {
                synchronized(stateLock) {
                    if (generation.get() == expectedGen) prewarmInFlight = false
                }
            }
        }
    }

    private fun scheduleEnqueue(
        player: Player,
        remoteState: PlayerState,
        remoteQueue: Queue?,
        currentTrack: DesktopAudioTrack,
        queuedUpcoming: Int,
    ) {
        val expectedGen = generation.get()
        val attemptKey = "$expectedGen|${currentTrack.uri}|$queuedUpcoming"
        val now = clockMs()
        synchronized(stateLock) {
            if (lastEnqueueKey == attemptKey && (now - lastEnqueueAtMs) < retryCooldownMs) return
            lastEnqueueKey = attemptKey
            lastEnqueueAtMs = now
        }
        launchTracked(expectedGen) {
            actionMutex.withLock {
                if (!isAutoplayRunActive(expectedGen)) return@withLock
                val liveState = player.state.value ?: remoteState
                val liveItem = eligibleAutoplayTrackItem(liveState, requirePlaying = true) ?: return@withLock
                val liveQueue = player.queue.value ?: remoteQueue
                val liveNextUp = liveQueue?.nextUp ?: listOfNotNull(liveState.next)
                if (liveNextUp.count { it.provider != QUEUE_PROVIDER } > 0 ||
                    liveNextUp.count { it.provider == QUEUE_PROVIDER } > ENQUEUE_QUEUED_THRESHOLD
                ) {
                    return@withLock
                }
                val liveCurrent = if (liveItem.uri == currentTrack.uri) currentTrack else liveItem.toRemoteSpotifyAudioTrack()
                var selected = filterCandidates(consumePrewarmed(expectedGen), liveCurrent, liveNextUp)
                if (selected.isEmpty()) {
                    val fetched = fetchSafe(liveCurrent, resolveContextUri(liveState), buildQueueTail(liveCurrent, liveNextUp))
                    selected = filterCandidates(fetched, liveCurrent, liveNextUp)
                }
                if (selected.isEmpty() || !isAutoplayRunActive(expectedGen)) return@withLock
                val postState = player.state.value
                if (postState != null) {
                    val postItem = eligibleAutoplayTrackItem(postState, requirePlaying = true) ?: return@withLock
                    val postNextUp = player.queue.value?.nextUp ?: listOfNotNull(postState.next)
                    if (postNextUp.count { it.provider != QUEUE_PROVIDER } > 0) return@withLock
                    selected = filterCandidates(selected, postItem.toRemoteSpotifyAudioTrack(), postNextUp)
                    if (selected.isEmpty()) return@withLock
                }
                val uris = selected.map { it.uri }
                try {
                    player.addToQueue(uris)
                    sessionState.registerPlayedOrQueued(selected)
                    logger.debug(TAG, "Spotify TV autoplay appended ${uris.size} tracks")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "Spotify TV autoplay addToQueue failed: ${e.message}")
                }
            }
        }
    }

    private fun isAutoplayRunActive(expectedGen: Long): Boolean =
        generation.get() == expectedGen && activeProvider() && !autoplaySuppressedProvider() && settingsStore.current().autoplayEnabled

    private fun eligibleAutoplayTrackItem(state: PlayerState, requirePlaying: Boolean): NowPlaying? {
        if (state.repeat != Repeat.OFF) return null
        if (requirePlaying && (state.isPaused || (state.isBuffering && state.positionMs <= 0L))) return null
        val item = state.item ?: return null
        return item.takeIf { it.kind == ItemKind.TRACK && !DesktopAutoplaySessionState.isAdUri(it.uri) }
    }

    private fun launchTracked(expectedGen: Long, block: suspend () -> Unit) {
        val job = scope.launch(start = CoroutineStart.LAZY) { block() }
        val shouldStart = synchronized(stateLock) {
            if (generation.get() != expectedGen) {
                false
            } else {
                inFlightJobs += job
                true
            }
        }
        if (!shouldStart) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { synchronized(stateLock) { inFlightJobs -= job } }
        job.start()
    }

    private fun resetStateLocked(nextContextUri: String?): List<Job> = synchronized(stateLock) {
        generation.incrementAndGet()
        activeContextUri = nextContextUri
        prewarmedTracks = emptyList()
        prewarmedGeneration = -1L
        prewarmInFlight = false
        lastPrewarmKey = null
        lastPrewarmAtMs = 0L
        lastEnqueueKey = null
        lastEnqueueAtMs = 0L
        val snapshot = inFlightJobs.toList()
        inFlightJobs.clear()
        snapshot
    }

    private fun consumePrewarmed(expectedGen: Long): List<DesktopAudioTrack> = synchronized(stateLock) {
        if (prewarmedGeneration == expectedGen && prewarmedTracks.isNotEmpty()) {
            val snap = prewarmedTracks
            prewarmedTracks = emptyList()
            prewarmedGeneration = -1L
            snap
        } else {
            emptyList()
        }
    }

    private fun resolveContextUri(state: PlayerState): String? {
        val explicit = synchronized(stateLock) { activeContextUri }
        if (!explicit.isNullOrBlank()) return explicit
        return state.contextUri?.trim()?.takeIf { it.startsWith("spotify:") && !it.startsWith("spotify:ad:") }
    }

    private fun buildQueueTail(currentTrack: DesktopAudioTrack, nextUp: List<NowPlaying>): List<DesktopAudioTrack> =
        buildList(1 + nextUp.size) {
            add(currentTrack)
            nextUp.forEach { add(it.toRemoteSpotifyAudioTrack()) }
        }

    private fun filterCandidates(
        candidates: List<DesktopAudioTrack>,
        currentTrack: DesktopAudioTrack,
        nextUp: List<NowPlaying>,
    ): List<DesktopAudioTrack> {
        if (candidates.isEmpty()) return emptyList()
        val excluded = HashSet<String>(64).apply {
            addAll(sessionState.excludeKeysSnapshot())
            addAll(DesktopAutoplaySessionState.trackKeys(currentTrack))
            nextUp.forEach { np -> addAll(DesktopAutoplaySessionState.trackKeys(np.toRemoteSpotifyAudioTrack())) }
        }
        val out = ArrayList<DesktopAudioTrack>(minOf(candidates.size, BATCH_LIMIT))
        for (cand in candidates) {
            if (out.size >= BATCH_LIMIT) break
            if (!cand.uri.startsWith("spotify:track:")) continue
            if (DesktopAutoplaySessionState.extractSpotifyTrackId(cand.uri) == null) continue
            if (!DesktopAutoplaySessionState.isEligibleTrack(cand)) continue
            val keys = DesktopAutoplaySessionState.trackKeys(cand)
            if (keys.any { it in excluded }) continue
            excluded.addAll(keys)
            out += cand
        }
        return out
    }

    private suspend fun fetchSafe(
        seedTrack: DesktopAudioTrack,
        contextUri: String?,
        queueTail: List<DesktopAudioTrack>,
    ): List<DesktopAudioTrack> = try {
        recommendTracks(seedTrack, contextUri, sessionState, queueTail, BATCH_LIMIT)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "Spotify TV autoplay recommendation fetch failed: ${e.message}")
        emptyList()
    }

    companion object {
        private const val TAG = "SpotifyTvAutoplay"
        internal const val QUEUE_PROVIDER = "queue"
        internal const val BATCH_LIMIT = 8
        internal const val ENQUEUE_QUEUED_THRESHOLD = 2
        internal const val DEFAULT_RETRY_COOLDOWN_MS = 10_000L
    }
}
