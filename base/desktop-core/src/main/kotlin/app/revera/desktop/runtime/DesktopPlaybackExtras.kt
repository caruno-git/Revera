/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Jam
import app.myspoti.api.JamAvailability
import app.myspoti.api.JamSession
import app.myspoti.api.PlayerState
import app.revera.desktop.contracts.DesktopAbLoopState
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopJamMember
import app.revera.desktop.contracts.DesktopJamSnapshot
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URI
import kotlin.math.pow

/**
 * Manages timed sleep countdown with logarithmic volume fade-out and end-of-track auto-pause.
 */
internal class DesktopSleepTimerController(
    private val scope: CoroutineScope,
    private val fadeSecondsProvider: () -> Int,
    private val currentVolumeProvider: () -> Float,
    private val isPlayingProvider: () -> Boolean,
    private val setVolumeAction: suspend (Float) -> Unit,
    private val pauseAction: suspend () -> Unit,
    private val tickMs: Long = DEFAULT_TICK_MS,
) {
    private val mutex = Mutex()
    private var countdownJob: Job? = null

    @Volatile private var endOfTrackArmedUri: String? = null
    private val _remainingMs = MutableStateFlow<Long?>(null)
    val remainingMs: StateFlow<Long?> = _remainingMs.asStateFlow()
    private val _endOfTrack = MutableStateFlow(false)
    val endOfTrack: StateFlow<Boolean> = _endOfTrack.asStateFlow()

    suspend fun setMinutes(minutes: Int?) =
        setDurationMs(minutes?.takeIf { it > 0 }?.let { it.toLong() * MS_PER_MINUTE })

    suspend fun setDurationMs(durationMs: Long?) {
        mutex.withLock {
            countdownJob?.cancelAndJoin()
            countdownJob = null
            if (durationMs == null || durationMs <= 0L) {
                _remainingMs.value = null
                return
            }
            endOfTrackArmedUri = null
            _endOfTrack.value = false
            _remainingMs.value = durationMs
            countdownJob = scope.launch { runCountdown(durationMs) }
        }
    }

    suspend fun setEndOfTrack(enabled: Boolean, currentTrackUri: String?) {
        mutex.withLock {
            if (enabled) {
                countdownJob?.cancelAndJoin()
                countdownJob = null
                _remainingMs.value = null
                endOfTrackArmedUri = currentTrackUri?.takeIf { it.isNotBlank() }
                _endOfTrack.value = true
            } else {
                endOfTrackArmedUri = null
                _endOfTrack.value = false
            }
        }
    }

    fun onPlaybackObserved(state: DesktopPlaybackState): Boolean {
        if (!_endOfTrack.value) return false
        val currentUri = state.currentTrack?.uri?.takeIf { it.isNotBlank() } ?: return false
        val armedUri = endOfTrackArmedUri
        if (armedUri == null) {
            endOfTrackArmedUri = currentUri
            return false
        }
        if (currentUri != armedUri) {
            endOfTrackArmedUri = null
            _endOfTrack.value = false
            return true
        }
        if (!state.isPlaying && state.durationMs > 0L && state.positionMs >= state.durationMs) {
            endOfTrackArmedUri = null
            _endOfTrack.value = false
        }
        return false
    }

    fun close() {
        countdownJob?.cancel()
        countdownJob = null
        endOfTrackArmedUri = null
        _remainingMs.value = null
        _endOfTrack.value = false
    }

    private suspend fun runCountdown(durationMs: Long) {
        var remaining = durationMs
        val fadeMs = (fadeSecondsProvider().coerceAtLeast(0).toLong() * 1_000L).coerceAtMost(durationMs)
        var savedVolume: Float? = null
        try {
            while (remaining > 0L) {
                val inFade = fadeMs > 0L && remaining <= fadeMs
                val step = if (inFade) minOf(FADE_STEP_MS, remaining) else minOf(tickMs, remaining)
                if (inFade && isPlayingProvider()) {
                    val baseVolume = savedVolume ?: currentVolumeProvider().also { savedVolume = it }
                    val progress = ((fadeMs - remaining).toDouble() / fadeMs.toDouble()).coerceIn(0.0, 1.0)
                    // Logarithmic ramp from 0 dB down to -40 dB matches human loudness perception.
                    val gain = 10.0.pow(-2.0 * progress).toFloat().coerceIn(0f, 1f)
                    setVolumeAction((baseVolume * gain).coerceIn(0f, 1f))
                }
                delay(step)
                remaining = (remaining - step).coerceAtLeast(0L)
                _remainingMs.value = remaining
            }
            if (fadeMs > 0L && isPlayingProvider()) {
                if (savedVolume == null) savedVolume = currentVolumeProvider()
                setVolumeAction(0f)
            }
            _remainingMs.value = null
            pauseAction()
        } finally {
            val restoreVolume = savedVolume
            if (restoreVolume != null) {
                withContext(NonCancellable) { setVolumeAction(restoreVolume) }
            }
        }
    }

    companion object {
        private const val MS_PER_MINUTE = 60_000L
        private const val DEFAULT_TICK_MS = 1_000L
        private const val FADE_STEP_MS = 250L
    }
}

/**
 * Tracks A-B loop bounds per track URI and emits debounced loop-back seek positions.
 */
internal class DesktopAbLoopController(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(DesktopAbLoopState())
    val state: StateFlow<DesktopAbLoopState> = _state.asStateFlow()

    private var boundTrackUri: String? = null
    private var lastSeekAtMs: Long? = null

    fun setPointA(trackUri: String?, positionMs: Long): DesktopAbLoopState = synchronized(this) {
        val normalizedUri = trackUri?.takeIf { it.isNotBlank() }
        if (normalizedUri != null && boundTrackUri != null && normalizedUri != boundTrackUri) {
            _state.value = DesktopAbLoopState()
        }
        boundTrackUri = normalizedUri
        val pointA = positionMs.coerceAtLeast(0L)
        val existingB = _state.value.pointBMs?.takeIf { it > pointA + MIN_LOOP_SPAN_MS }
        val updated = DesktopAbLoopState(pointAMs = pointA, pointBMs = existingB)
        _state.value = updated
        lastSeekAtMs = null
        updated
    }

    fun setPointB(trackUri: String?, positionMs: Long): DesktopAbLoopState = synchronized(this) {
        val normalizedUri = trackUri?.takeIf { it.isNotBlank() }
        if (normalizedUri != null && boundTrackUri != null && normalizedUri != boundTrackUri) {
            _state.value = DesktopAbLoopState()
            boundTrackUri = normalizedUri
        }
        val current = _state.value
        val pointA = current.pointAMs ?: 0L
        val pointB = positionMs.coerceAtLeast(0L)
        if (pointB <= pointA + MIN_LOOP_SPAN_MS) return@synchronized current
        if (normalizedUri != null) boundTrackUri = normalizedUri
        val updated = DesktopAbLoopState(pointAMs = pointA, pointBMs = pointB)
        _state.value = updated
        lastSeekAtMs = null
        updated
    }

    fun clear() = synchronized(this) {
        boundTrackUri = null
        lastSeekAtMs = null
        _state.value = DesktopAbLoopState()
    }

    fun onPlaybackObserved(trackUri: String?, positionMs: Long, isPlaying: Boolean): Long? = synchronized(this) {
        val current = _state.value
        if (current.pointAMs == null && current.pointBMs == null) return@synchronized null
        val normalizedUri = trackUri?.takeIf { it.isNotBlank() }
        val bound = boundTrackUri
        if (bound != null && normalizedUri != bound) {
            boundTrackUri = null
            lastSeekAtMs = null
            _state.value = DesktopAbLoopState()
            return@synchronized null
        }
        if (bound == null && normalizedUri != null) boundTrackUri = normalizedUri

        val pointA = current.pointAMs ?: return@synchronized null
        val pointB = current.pointBMs ?: return@synchronized null
        if (!current.active || !isPlaying || positionMs < pointB) return@synchronized null

        val now = clockMs()
        val prevSeek = lastSeekAtMs
        if (prevSeek != null && now - prevSeek < SEEK_DEBOUNCE_MS) return@synchronized null
        lastSeekAtMs = now
        pointA
    }

    companion object {
        const val MIN_LOOP_SPAN_MS: Long = 500L
        const val SEEK_DEBOUNCE_MS: Long = 400L
    }
}

/**
 * Observes Spotify Jam session state and delegates Jam lifecycle actions safely.
 */
internal class DesktopJamCoordinator(
    private val auth: DesktopAuthSession,
    private val logger: DesktopLogger,
    private val scope: CoroutineScope,
) {
    private val _jam = MutableStateFlow(DesktopJamSnapshot())
    val jam: StateFlow<DesktopJamSnapshot> = _jam.asStateFlow()

    @Volatile private var availabilityKnown: Boolean = false
    @Volatile private var cachedInviteSessionId: String? = null
    @Volatile private var cachedInviteUrl: String? = null
    private var observeJob: Job? = null

    fun startObserving() {
        observeJob?.cancel()
        observeJob = scope.launch {
            auth.spotifyApi.collectLatest { api ->
                if (api == null) {
                    availabilityKnown = false
                    clearInviteCache()
                    _jam.value = DesktopJamSnapshot()
                    return@collectLatest
                }
                availabilityKnown = probeAvailability(api.jam)
                api.jam.session.collect { session ->
                    val inviteUrl = resolveInviteUrl(api.jam, session)
                    _jam.value = mapJamSession(session, availabilityKnown || session != null, inviteUrl)
                }
            }
        }
    }

    suspend fun refreshJam() = runJamAction("Failed to refresh Jam", "Sign in to Spotify to use Jam") { jamApi ->
        jamApi.refresh()
        availabilityKnown = jamApi.availability() == JamAvailability.AVAILABLE
        val session = jamApi.session.value
        val inviteUrl = resolveInviteUrl(jamApi, session)
        _jam.value = mapJamSession(session, available = availabilityKnown || session != null, inviteUrl = inviteUrl)
    }

    suspend fun startJam() = runJamAction("Failed to start Jam", "Sign in to Spotify to start a Jam") { jamApi ->
        val session = jamApi.start()
        availabilityKnown = true
        val inviteUrl = resolveInviteUrl(jamApi, session)
        _jam.value = mapJamSession(session, available = true, inviteUrl = inviteUrl)
    }

    suspend fun joinJam(token: String) {
        val cleanToken = extractJamJoinToken(token)
        if (cleanToken.isEmpty()) {
            _jam.update { it.copy(error = "Enter a Jam join token or invite link") }
            return
        }
        runJamAction("Failed to join Jam", "Sign in to Spotify to join a Jam") { jamApi ->
            val session = jamApi.join(cleanToken)
            val inviteUrl = resolveInviteUrl(jamApi, session)
            _jam.value = mapJamSession(session, available = true, inviteUrl = inviteUrl)
        }
    }

    suspend fun leaveJam() = runJamAction("Failed to leave Jam", null) { jamApi ->
        jamApi.leave()
        clearInviteCache()
        _jam.value = mapJamSession(jamApi.session.value, available = availabilityKnown, inviteUrl = null)
    }

    suspend fun endJam() = runJamAction("Failed to end Jam", null) { jamApi ->
        jamApi.end()
        clearInviteCache()
        _jam.value = mapJamSession(jamApi.session.value, available = availabilityKnown, inviteUrl = null)
    }

    fun close() {
        observeJob?.cancel()
        observeJob = null
    }

    private suspend fun runJamAction(
        fallbackError: String,
        signedOutError: String?,
        action: suspend (Jam) -> Unit,
    ) {
        val api = auth.spotifyApi.value
        if (api == null) {
            _jam.value = DesktopJamSnapshot(available = false, error = signedOutError)
            return
        }
        try {
            action(api.jam)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "$fallbackError: ${e.message}", e)
            _jam.update { it.copy(error = e.message ?: fallbackError) }
        }
    }

    private suspend fun probeAvailability(jam: Jam): Boolean = try {
        jam.availability() == JamAvailability.AVAILABLE
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "Jam availability check skipped: ${e.message}")
        false
    }

    private suspend fun resolveInviteUrl(jam: Jam, session: JamSession?): String? {
        if (session == null) {
            clearInviteCache()
            return null
        }
        session.inviteLink?.takeIf { it.isNotBlank() }?.let { return it }
        if (cachedInviteSessionId == session.id && !cachedInviteUrl.isNullOrBlank()) return cachedInviteUrl
        val fetched = try {
            jam.inviteLink()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val resolved = fetched ?: session.joinToken?.takeIf { it.isNotBlank() }?.let {
            "https://open.spotify.com/socialsession/$it"
        }
        cachedInviteSessionId = session.id
        cachedInviteUrl = resolved
        return resolved
    }

    private fun clearInviteCache() {
        cachedInviteSessionId = null
        cachedInviteUrl = null
    }

    companion object {
        private const val TAG = "DesktopJam"
    }
}

internal fun mapJamSession(
    session: JamSession?,
    available: Boolean,
    inviteUrl: String? = session?.inviteLink,
    error: String? = null,
): DesktopJamSnapshot {
    if (session == null) {
        return DesktopJamSnapshot(available = available, active = false, error = error)
    }
    return DesktopJamSnapshot(
        available = true,
        active = true,
        sessionId = session.id,
        inviteUrl = inviteUrl ?: session.inviteLink,
        isHost = session.isHost,
        members = session.members.map { DesktopJamMember(it.userUri, it.name, it.imageUrl, it.host) },
        error = error,
    )
}

internal fun extractJamJoinToken(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("spotify:socialsession:", ignoreCase = true)) {
        return trimmed.substringAfterLast(':').trim()
    }
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        val segments = runCatching { URI(trimmed).path.orEmpty() }
            .getOrDefault("")
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.isNotEmpty()) return segments.last().trim()
    }
    return trimmed
}

/**
 * Tracks active playback time for non-live tracks and emits a track at most once per play
 * instance after it has played for at least [minPlayMs].
 */
internal class DesktopLocalPlayTracker(
    private val minPlayMs: Long = MIN_RECORD_PLAY_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private var activeTrack: DesktopAudioTrack? = null
    private var accumulatedMs: Long = 0L
    private var playingSinceMs: Long? = null
    private var lastPositionMs: Long = 0L
    private var recorded: Boolean = false

    fun onExplicitPlayStarting(nextTrack: DesktopAudioTrack): DesktopAudioTrack? = synchronized(this) {
        val pending = flushIfEligibleLocked()
        if (isEligible(nextTrack)) startTrackLocked(nextTrack, clockMs(), 0L) else resetLocked()
        pending
    }

    fun onPlaybackObserved(state: DesktopPlaybackState): DesktopAudioTrack? = synchronized(this) {
        val track = state.currentTrack
        if (track == null || !isEligible(track)) {
            val pending = flushIfEligibleLocked()
            resetLocked()
            return@synchronized pending
        }
        val now = clockMs()
        val current = activeTrack
        val activeNow = state.isPlaying && !state.isBuffering
        if (current == null || current.uri != track.uri || current.id != track.id) {
            val pending = flushIfEligibleLocked()
            startTrackLocked(track, if (activeNow) now else null, state.positionMs.coerceAtLeast(0L))
            return@synchronized pending
        }
        if (recorded && activeNow && lastPositionMs >= minPlayMs && state.positionMs < REPEAT_RESTART_WINDOW_MS) {
            startTrackLocked(track, now, state.positionMs.coerceAtLeast(0L))
            return@synchronized null
        }
        activeTrack = track
        playingSinceMs?.let { accumulatedMs += (now - it).coerceAtLeast(0L) }
        playingSinceMs = if (activeNow) now else null
        lastPositionMs = state.positionMs.coerceAtLeast(0L)
        if (!recorded && accumulatedMs >= minPlayMs) {
            recorded = true
            return@synchronized track
        }
        null
    }

    private fun startTrackLocked(track: DesktopAudioTrack, startedAtMs: Long?, positionMs: Long) {
        activeTrack = track
        accumulatedMs = 0L
        playingSinceMs = startedAtMs
        lastPositionMs = positionMs
        recorded = false
    }

    private fun flushIfEligibleLocked(): DesktopAudioTrack? {
        val current = activeTrack ?: return null
        val now = clockMs()
        playingSinceMs?.let {
            accumulatedMs += (now - it).coerceAtLeast(0L)
            playingSinceMs = null
        }
        if (!recorded && isEligible(current) && accumulatedMs >= minPlayMs) {
            recorded = true
            return current
        }
        return null
    }

    private fun resetLocked() {
        activeTrack = null
        accumulatedMs = 0L
        playingSinceMs = null
        lastPositionMs = 0L
        recorded = false
    }

    private fun isEligible(track: DesktopAudioTrack): Boolean =
        !track.isLive && track.source != DesktopTrackSource.LIVE_RADIO && track.uri.isNotBlank()

    companion object {
        const val MIN_RECORD_PLAY_MS: Long = 10_000L
        private const val REPEAT_RESTART_WINDOW_MS: Long = 2_000L
    }
}

internal fun mapRemoteSpotifyPlaybackState(
    remote: PlayerState,
    volume: Float,
    muted: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): DesktopPlaybackState {
    val item = remote.item
    val track = item?.let { np ->
        DesktopAudioTrack(
            id = np.uri.substringAfterLast(':'),
            uri = np.uri,
            title = np.name,
            artist = np.artists.joinToString(", ") { it.name },
            artists = np.artists.map { it.name },
            primaryArtistUri = np.artists.firstOrNull()?.uri?.takeIf { it.isNotBlank() },
            album = np.album?.name.orEmpty(),
            albumUri = np.album?.uri?.takeIf { it.isNotBlank() },
            durationMs = np.durationMs,
            coverUrl = np.imageUrl,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )
    }
    val speed = remote.speed.takeIf { it.isFinite() && it > 0.0 }?.toFloat() ?: 1.0f
    val stats = DesktopAudioStats(
        sourceLabel = "Spotify Web Player", codec = "Web Audio", decoderBackend = "Chromium CDP",
        outputDevice = "Browser Audio", speedFactor = speed, dspBypassActive = true,
    )
    return DesktopPlaybackState(
        currentTrack = track, isPlaying = !remote.isPaused, isBuffering = remote.isBuffering,
        positionMs = remote.positionAt(nowMs), durationMs = item?.durationMs ?: 0L,
        volume = volume, muted = muted, shuffle = remote.shuffle, repeat = remote.repeat, stats = stats,
    )
}
