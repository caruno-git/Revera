package com.music.spotui.video

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Music videos from YouTube, synced to the Spotify playback.
 *
 * Spotify keeps playing the audio (so plays count, as always); the official video
 * plays muted on top, at the same relative time. The song->video time map is found
 * once per track by aligning the YouTube Music song audio (same master as Spotify)
 * with the video's soundtrack ([AudioAlign]) and cached on disk.
 */
object MusicVideoController {
    private const val TAG = "MusicVideo"

    sealed interface State {
        data object Idle : State
        data object Searching : State
        data class Ready(
            val trackId: String,
            val videoUrl: String,
            val map: AudioAlign.TimeMap,
            val mapComplete: Boolean = false,
            internal val refinementToken: String? = null,
        ) : State
        data object Unavailable : State
    }

    /** Video state for the track on screen. */
    val state = mutableStateOf<State>(State.Idle)
    /** The user switched to the video for this track. */
    val on = mutableStateOf(false)
    val fullscreen = mutableStateOf(false)
    /** The activity is in its picture-in-picture window: the clip's surface is the window's own. */
    val inPip = mutableStateOf(false)
    /** width / height of the playing video. */
    val aspect = mutableFloatStateOf(16f / 9f)
    /** The clip's own sound instead of the song's: off for now; the clip is a picture over the song's sound. */
    val clipSound = mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app: Context get() = Graph.app
    private val cache = MusicVideoAnswerCache { app }
    private val resolver = MusicVideoResolver { app }
    private val playback = MusicVideoPlayback(
        appProvider = { app },
        scope = scope,
        host = object : MusicVideoPlayback.Host {
            override val state = MusicVideoController.state
            override val on = MusicVideoController.on
            override val aspect = MusicVideoController.aspect
            override val clipSound = MusicVideoController.clipSound
            override fun isAppVisible(): Boolean = appVisible
            override fun currentTrackId(): String = currentTrackId
            override fun surfaceCount(): Int = surfaces
            override fun onEnsureRefinement(ready: State.Ready) = ensureRefinement(ready)
            override fun onPlaybackStopped() = stop()
        },
    )

    val player: ExoPlayer? get() = playback.player
    val videoDurationMs: Long get() = playback.videoDurationMs

    private var prepareJob: Job? = null
    private var refineJob: Job? = null
    private var surfaceIdleJob: Job? = null
    private val generation = AtomicLong()
    private val prefetchSequence = AtomicLong()
    private var currentTitle = ""
    private var currentArtist = ""
    private var currentDuration = 0L
    private var currentTrackId = ""
    private var nextPrepareAt = 0L

    // Background look-ups for tracks not on screen yet (the next one), one at a time.
    private val prefetching = Collections.synchronizedSet(HashSet<String>())
    private val prefetchJobs = ConcurrentHashMap<String, Job>()

    // The last prefetched track and when to look again: the caller repeats on every player
    // update, and without this each repeat would read and parse the disk cache again.
    @Volatile private var settledId = ""
    @Volatile private var settledUntil = 0L

    /** The user is in video mode (kept across tracks and app switches). */
    @Volatile var wantVideo = false
        private set

    /** Surfaces showing the video right now (player screen, full screen). */
    @Volatile var surfaces = 0
        set(value) {
            field = value.coerceAtLeast(0)
            surfaceIdleJob?.cancel()
            surfaceIdleJob = null
            if (field > 0) {
                (state.value as? State.Ready)?.let(::ensureRefinement)
            } else {
                // A fullscreen handoff briefly detaches the old surface before the new one attaches.
                surfaceIdleJob = scope.launch {
                    delay(500)
                    if (surfaces == 0) refineJob?.cancel()
                }
            }
        }

    // Set by the activity's onStart / onStop; nothing is on screen before the first start.
    @Volatile private var appVisible = false

    /** The app is on screen (look-ups at track start then, not in the background). */
    val inForeground: Boolean get() = appVisible

    private var playerScreens = 0

    /** A player screen is showing: the one place a clip lookup pays off unprompted. */
    val hasPlayerScreen: Boolean get() = playerScreens > 0

    /** A composed player screen still requests clip lookup after an app switch. */
    @MainThread
    fun attachPlayerScreen() {
        playerScreens++
    }

    @MainThread
    fun detachPlayerScreen() {
        playerScreens = (playerScreens - 1).coerceAtLeast(0)
    }

    init {
        // Once per start, a little after it, so it never competes with the first screen.
        scope.launch(Dispatchers.IO) {
            delay(15_000)
            try {
                cache.housekeeping()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Video cache housekeeping failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Resolve and cache a track's video in the background, without touching the UI state. */
    fun prefetch(trackId: String, title: String, artist: String, durationMs: Long) {
        if (
            DataSaver.active ||
            !MusicVideoPref.on ||
            !appVisible ||
            !EnergySettings.state.value.policy.allowBackgroundLookups ||
            trackId.isBlank() ||
            trackId == currentTrackId
        ) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (trackId == settledId && now < settledUntil) return
        // Already answered (or failed a moment ago): nothing to look up, nothing to read.
        if (cache.recentAnswer(trackId) != null || now < cache.retryAt(trackId)) return
        if (prepareJob?.isActive == true || prefetching.isNotEmpty()) return
        if (!prefetching.add(trackId)) return
        val request = -prefetchSequence.incrementAndGet()
        val published = AtomicBoolean(false)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (!appVisible || !EnergySettings.state.value.policy.allowBackgroundLookups) return@launch
            try {
                val result = withContext(Dispatchers.IO) {
                    cache.read(trackId) ?: resolver.resolve(trackId, title, artist, durationMs, request)
                        ?.also { cache.write(trackId, it) }
                }
                // Only the answer on disk is kept: no audio, no features, no clip stream is held for a song not playing yet.
                settledId = trackId
                val retryAt = if (result == null) cache.markFailed(trackId) else Long.MAX_VALUE
                settledUntil = retryAt
                if (trackId == currentTrackId && state.value is State.Searching) {
                    if (result == null) nextPrepareAt = retryAt
                    published.set(result != null)
                    publishAnswer(result ?: State.Idle)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                settledId = trackId
                val retryAt = cache.markFailed(trackId)
                settledUntil = retryAt
                if (trackId == currentTrackId && state.value is State.Searching) {
                    nextPrepareAt = retryAt
                    state.value = State.Idle
                }
                Log.w(TAG, "Video prefetch failed: ${e.javaClass.simpleName}")
            }
        }
        prefetchJobs[trackId] = job
        job.invokeOnCompletion {
            if (prefetchJobs.remove(trackId, job)) prefetching.remove(trackId)
            if (!published.get()) {
                resolver.discardRetained(scope, request = request)
                scope.launch {
                    if (currentTrackId == trackId && state.value is State.Searching && prepareJob?.isActive != true && trackId !in prefetching) {
                        nextPrepareAt = 0L
                        state.value = State.Idle
                    }
                }
            }
        }
        job.start()
    }

    /** Find (or load) the video of the track now playing. Disk access stays on IO. */
    fun prepare(trackId: String, title: String, artist: String, durationMs: Long) {
        // Data saver on mobile data: no look-up (it downloads audio) and no video stream.
        if (trackId.isBlank() || !appVisible || DataSaver.active || !MusicVideoPref.on) return
        currentTitle = title
        currentArtist = artist
        currentDuration = durationMs
        if (trackId == currentTrackId && (state.value !is State.Idle || SystemClock.elapsedRealtime() < nextPrepareAt)) return
        if (currentTrackId != trackId) {
            playback.resetErrorRetry()
            nextPrepareAt = 0L
        }
        val request = generation.incrementAndGet()
        currentTrackId = trackId
        // Let the current track take the shared resolver before unrelated queued lookups.
        prefetchJobs.entries.filter { it.key != trackId }.forEach { it.value.cancel() }
        prepareJob?.cancel()
        refineJob?.cancel()
        resolver.discardRetained(scope)
        wantVideo = wantVideo || on.value
        if (on.value) {
            on.value = false
            fullscreen.value = false
            playback.cancelSync()
        }
        playback.resetForTrackChange()
        // Back on a song already answered: its stored answer is used at once, nothing is looked up again.
        cache.recentAnswer(trackId)?.let { hit ->
            publishAnswer(hit)
            return
        }
        // A look-up that failed less than 30 s ago waits, even when the song was left and came back.
        val retryAt = cache.retryAt(trackId)
        if (SystemClock.elapsedRealtime() < retryAt) {
            nextPrepareAt = retryAt
            state.value = State.Idle
            return
        }
        state.value = State.Searching
        if (trackId in prefetching) return
        prepareJob = scope.launch {
            var published = false
            try {
                val result = withContext(Dispatchers.IO) {
                    val cached = cache.read(trackId)
                    if (cached != null) {
                        cached
                    } else {
                        val resolved = resolver.resolve(trackId, title, artist, durationMs, request)
                        // A finished look-up is stored even when the song was left meanwhile.
                        if (resolved != null) cache.write(trackId, resolved)
                        currentCoroutineContext().ensureActive()
                        resolved
                    }
                }
                if (generation.get() != request || currentTrackId != trackId) return@launch
                if (result == null) {
                    nextPrepareAt = cache.markFailed(trackId)
                    state.value = State.Idle
                    return@launch
                }
                published = true
                publishAnswer(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation.get() == request) {
                    nextPrepareAt = cache.markFailed(trackId)
                    state.value = State.Idle
                }
                Log.w(TAG, "Video preparation failed: ${e.javaClass.simpleName}")
            } finally {
                if (!published) resolver.discardRetained(scope, request = request)
            }
        }
    }

    /** Full FFT work starts only after the prefix has been cached and video is requested. */
    private fun ensureRefinement(s: State.Ready) {
        val current = state.value as? State.Ready ?: return
        if (current.trackId != s.trackId || current.videoUrl != s.videoUrl || current.mapComplete) return
        if (
            s.mapComplete ||
            !on.value ||
            !SongPlayer.isPlaying() ||
            SongPlayer.isBuffering ||
            !appVisible ||
            surfaces <= 0 ||
            SongPlayer.activeDevice.value != null ||
            refineJob?.isActive == true
        ) {
            return
        }
        val request = generation.get()
        val title = currentTitle
        val artist = currentArtist
        val duration = currentDuration
        refineJob = scope.launch {
            val full = resolver.computeFullMap(s, title, artist, duration) ?: return@launch
            if (generation.get() != request) return@launch
            val result = s.copy(map = full, mapComplete = true, refinementToken = null)
            withContext(Dispatchers.IO) { cache.write(s.trackId, result) }
            val active = state.value as? State.Ready
            if (generation.get() == request && active?.trackId == s.trackId && active.videoUrl == s.videoUrl) {
                state.value = result
            }
            Log.i(TAG, "Full map ready: ${full.segments.size} segments, score ${full.score}")
        }
    }

    /**
     * The Now Playing screen shows a track with a known video: resolve and buffer it
     * now (paused, muted, at the mapped time) so switching is immediate.
     */
    fun warm() {
        val ready = state.value as? State.Ready ?: return
        playback.warm(ready)
    }

    private fun publishAnswer(result: State) {
        state.value = result
        if (result is State.Ready) {
            playback.preloadStream(result.videoUrl)
            resumeWanted()
        }
    }

    private fun resumeWanted() {
        if (wantVideo && !on.value && SongPlayer.activeDevice.value == null) {
            val ready = state.value as? State.Ready ?: return
            on.value = true
            playback.start(ready)
        }
    }

    fun setOn(value: Boolean) {
        if (!value) {
            Haptics.click()
            wantVideo = false
            on.value = false
            fullscreen.value = false
            stop()
            return
        }
        val ready = state.value as? State.Ready ?: return
        Haptics.click()
        wantVideo = true
        on.value = true
        playback.start(ready)
    }

    fun setClipSound(value: Boolean) {
        Haptics.click()
        clipSound.value = false
        if (!value) playback.hush(false)
        // The clip is played again with (or without) its soundtrack, at the same place.
        (state.value as? State.Ready)?.let { if (on.value) playback.start(it) }
    }

    /** Headers googlevideo expects for the client the URL was made for (else 403). */
    fun streamHeaders(url: String): Map<String, String> = MusicVideoPlayback.streamHeaders(url)

    private fun stop() {
        playback.stop()
        refineJob?.cancel()
    }

    fun position(): Long = playback.position()

    fun duration(): Long = playback.duration()

    fun seekTo(ms: Long) = playback.seekTo(ms)

    /** Audio transport has priority over optional clip work during startup/rebuffering. */
    fun onAudioBuffering(buffering: Boolean, trackId: String) {
        if (!buffering) {
            val ready = (state.value as? State.Ready)?.takeIf { it.trackId == trackId }
            if (SongPlayer.isPlaying() && appVisible && ready != null) {
                // Back from the background while the audio was buffering: onForeground
                // left the clip stopped. Restart it once, not on every status event.
                if (on.value && !playback.isSyncActive()) playback.start(ready)
                else if (!on.value) resumeWanted()
                if (on.value) ensureRefinement(ready)
            } else {
                refineJob?.cancel()
            }
            return
        }
        prepareJob?.cancel()
        // The look-up of the song about to start is not thrown away: prepare() adopts it when it finishes.
        prefetchJobs.forEach { (id, job) -> if (id != trackId || currentTrackId == trackId) job.cancel() }
        refineJob?.cancel()
        if (state.value is State.Searching) {
            state.value = State.Idle
            nextPrepareAt = 0L
        }
        if (trackId.isNotBlank() && currentTrackId != trackId) {
            generation.incrementAndGet()
            resolver.discardRetained(scope)
            currentTrackId = trackId
            nextPrepareAt = 0L
            wantVideo = wantVideo || on.value
            on.value = false
            fullscreen.value = false
            playback.cancelSync()
            playback.resetForTrackChange()
            state.value = State.Idle
        }
    }

    /** Called on a policy change so an old high-quality source is not reused. */
    fun onEnergyPolicyChanged() {
        scope.launch {
            playback.invalidateWarm()
            if (!EnergySettings.state.value.policy.allowBackgroundLookups) {
                prefetchJobs.values.forEach { it.cancel() }
            }
            if (on.value && appVisible) {
                (state.value as? State.Ready)?.let(playback::start)
            } else if (!EnergySettings.state.value.policy.allowBackgroundLookups) {
                playback.stopPlayerMedia()
            }
        }
    }

    /** Signed out: no clip, no lookups, nothing kept from the account's songs. */
    fun clearSession() {
        wantVideo = false
        on.value = false
        fullscreen.value = false
        prepareJob?.cancel()
        prefetchJobs.values.forEach { it.cancel() }
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        settledId = ""
        cache.clearMemory()
        resolver.discardRetained(scope)
        playback.clearSources()
        playback.resetErrorRetry()
        stop()
        playback.releasePlayer()
        currentTrackId = ""
        state.value = State.Idle
    }

    /** App in the background: release the video player and decoder; video mode stays. */
    fun onBackground() {
        appVisible = false
        playback.hush(false)
        prepareJob?.cancel()
        prefetchJobs.values.forEach { it.cancel() }
        refineJob?.cancel()
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        playback.cancelSync()
        resolver.discardRetained(scope)
        playback.releasePlayer()
        if (state.value is State.Searching) {
            state.value = State.Idle
            nextPrepareAt = 0L
        }
    }

    /** Back in the foreground: the sync loop seeks the video to the song and plays. */
    fun onForeground() {
        appVisible = true
        if (
            SongPlayer.isBuffering ||
            !videoLookupOnResumeAllowed(
                EnergySettings.state.value.policy.allowBackgroundLookups,
                wantVideo,
                on.value,
                playerScreens > 0,
            )
        ) {
            return
        }
        val actual = SongPlayer.currentTrackId
        if (actual.isNotBlank() && actual != currentTrackId) {
            prepare(actual, Graph.currentSongState.title.value, Graph.currentSongState.singer.value, SongPlayer.getDuration())
        } else if (state.value is State.Idle && currentTrackId.isNotBlank()) {
            prepare(currentTrackId, currentTitle, currentArtist, currentDuration)
        } else if (on.value) {
            (state.value as? State.Ready)?.let(playback::start)
        } else {
            resumeWanted()
        }
    }
}
