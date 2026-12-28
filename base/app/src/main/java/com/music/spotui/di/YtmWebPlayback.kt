package com.music.spotui.di

import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.web.PageState
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmPlaybackException
import com.music.spotui.data.DataSaver
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.data.preferences.YtmPlaylistAutoplayPref
import com.music.spotui.di.SongPlayer.QueueItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Audible YTM account player. The page's own autoplay is guarded; Revera owns the queue. */
object YtmWebPlayback {
    private const val PAGE_READY_TIMEOUT_MS = 30_000L
    private const val SPOTIFY_PAUSE_TIMEOUT_MS = 3_000L
    private const val TRANSPORT_CONFIRM_TIMEOUT_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = YtmWebQueue()

    var active by mutableStateOf(false)
        private set
    private var job: Job? = null
    private var cleanup: Job? = null
    private var recovery: Job? = null
    private var control: Job? = null
    private var generation = 0L
    private var observing = false
    private var readyForState = false
    private var intended = false
    private var pendingPaused: Boolean? = null
    private var lastState: PageState? = null
    private var repeat = 0
    private var radioLoading = false
    private var radioFailed = false
    private var waitingForRadio = false
    private var radioTriedSeed: String? = null

    private val autoplay = YtmAutoplayRequest(
        scope,
        allowed = { radioEnabled() && !DataSaver.active },
        load = { seed ->
            if (queue.sourceMode) Graph.api.getRecommendations(listOf(seed.substringAfterLast(':')))
            else YtmRuntime.account.actions.radio(seed).map(Graph.api::songOf)
        },
    )

    val isSource: Boolean get() = active && queue.sourceMode
    val playWhenReady: Boolean get() = intended
    val loadingRadio: Boolean get() = radioLoading
    val failedRadio: Boolean get() = radioFailed
    val radioSeedTitle: String get() = queue.radioSeedTitle()
    val position: Long get() = lastState?.positionAt(System.currentTimeMillis()) ?: 0L

    private val page get() = YtmRuntime.account.page
    private fun radioEnabled(): Boolean =
        AutoplayPref.on && (queue.sourceMode || ytmContinueAfterPlaylist(queue.context, YtmPlaylistAutoplayPref.on))

    private fun cancelRadioState(clearFailed: Boolean = false, clearTried: Boolean = false) {
        autoplay.cancel()
        radioLoading = false
        waitingForRadio = false
        if (clearFailed) radioFailed = false
        if (clearTried) radioTriedSeed = null
    }

    fun start(
        key: String,
        songs: List<SongsModel>? = null,
        contextUri: String = "",
        contextName: String = "",
        positionMs: Long = 0L,
        shuffle: Boolean = false,
        queueIndex: Int? = null,
        source: Boolean = false,
        paused: Boolean = false,
        askExtensions: Boolean = true,
    ) {
        if (!YtmAudioSourcePref.on) return
        if (!source && !paused && askExtensions) {
            SongPlayer.playSong(key, songs = songs, contextUri = contextUri, positionMs = positionMs)
            return
        }
        if (!source && !paused && !MixedPlaylistQueue.dispatching && songs != null && MixedPlaylistQueue.hasDownloads(songs)) {
            val target = key.removePrefix("catalog:").substringBefore('|')
            val found = songs.firstOrNull { it.url.removePrefix("catalog:").substringBefore('|') == target }
            if (found != null) {
                MixedPlaylistQueue.start(songs, found, shuffle, contextName, contextUri, positionMs)
                return
            }
        }
        if (DataSaver.active) {
            Toast.makeText(Graph.app, R.string.data_saver_blocked, Toast.LENGTH_SHORT).show()
            return
        }
        if (!NetworkStatus.isOnline(Graph.app)) {
            Toast.makeText(Graph.app, R.string.no_internet_connection, Toast.LENGTH_SHORT).show()
            return
        }
        val takingOwnership = !active
        val target = key.removePrefix("catalog:").substringBefore('|')
        if (!target.startsWith(if (source) "spotify:track:" else "ytmusic:track:")) return
        queue.sourceMode = source
        cancelRadioState(clearFailed = true, clearTried = true)
        job?.cancel(); recovery?.cancel(); control?.cancel(); pendingPaused = null
        val mine = ++generation
        active = true
        YtmRuntime.host.setPlaybackVisible(true)
        readyForState = false; lastState = null; intended = !paused
        queue.context = contextUri; queue.name = contextName
        if (queueIndex == null) queue.shuffle = shuffle
        val knownSong = songs?.firstOrNull { queue.uri(it) == target }
        if (queueIndex != null) {
            queue.index = queueIndex
        } else {
            queue.clear()
            if (knownSong != null) queue.select(knownSong, songs.orEmpty())
        }
        if (source && knownSong != null) {
            lastState = PageState(queue.videoId(knownSong), true, false, positionMs, System.currentTimeMillis(), knownSong.durationMs.toLong())
        }
        SongPlayer.prepareYtmPlayback()
        publish(lastState, loading = true)
        observe()
        job = scope.launch {
            try {
                NetworkStatus.read {
                    cleanup?.join()
                    AccountSync.listen.stop("YouTube Music is the audible account player")
                    AccountSync.listen.awaitEnded()
                    if (takingOwnership && MyspotiRuntime.spotify.ready.value) pauseSpotifyForTakeover()
                    val song = knownSong ?: Graph.api.songOf(YtmRuntime.account.metadata.track(target))
                    if (mine != generation) return@read
                    if (queueIndex == null && knownSong == null) queue.select(song, songs.orEmpty())
                    publish(lastState, loading = true)
                    prefetchRadio()
                    SongPlayer.requestSaved(target)
                    val videoId = queue.videoId(song)
                    if (queue.sourceMode && videoId.isBlank()) error("YouTube Music match missing")
                    if (!YtmRuntime.account.refreshSignIn()) error("YouTube Music is signed out")
                    playOnPage(videoId, mine, openIfNeeded = true) { positionMs }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                playbackFailed(e, mine)
            }
        }
    }

    fun startSource(
        song: SongsModel,
        songs: List<SongsModel>,
        videoId: String,
        contextUri: String,
        contextName: String,
        positionMs: Long = 0L,
        shuffle: Boolean = false,
        paused: Boolean = false,
    ) {
        if (!Ytm.isVideoId(videoId)) return
        if (!YtmAudioSourcePref.on || !YtmRuntime.signedIn) {
            SongPlayer.webSourceFailed(song, songs, contextUri, positionMs, paused)
            return
        }
        queue.sourceVideos[song.spotifyTrackId] = videoId
        val originalQueued = SongPlayer.engineQueue.value.queued
        val (sameQueue, at) = queue.matchSourceQueue(song, songs, contextUri)
        start("spotify:track:${song.spotifyTrackId}", songs, contextUri, contextName, positionMs, shuffle, queueIndex = at, source = true, paused = paused)
        if (!sameQueue && queue.preserveManualQueued(originalQueued)) SongPlayer.onYtmQueueChanged()
    }

    private suspend fun pauseSpotifyForTakeover() {
        // Queue steps do not wake or command Spotify's WebView again.
        withTimeoutOrNull(SPOTIFY_PAUSE_TIMEOUT_MS) {
            try {
                MyspotiRuntime.spotify.player.pause()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("ytmusic: pausing previous Spotify session skipped: ${e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun playOnPage(videoId: String, mine: Long, openIfNeeded: Boolean, positionProvider: () -> Long) {
        if (!page.ready.value) {
            if (openIfNeeded) YtmRuntime.account.open()
            withTimeoutOrNull(PAGE_READY_TIMEOUT_MS) { page.ready.first { it } }
                ?: throw YtmPlaybackException("START_TIMEOUT")
        }
        if (!active || mine != generation) return
        page.setAudible(intended)
        page.play(videoId, positionProvider)
        if (!active || mine != generation) return
        page.setAudible(intended)
        if (!active || mine != generation) return
        if (!intended) page.pause()
        readyForState = true
        page.state.value?.let(::onState)
    }

    private fun observe() {
        if (observing) return
        observing = true
        scope.launch {
            snapshotFlow { radioEnabled() && !DataSaver.active }.collect { allowed ->
                if (!allowed) {
                    val wasWaiting = waitingForRadio
                    cancelRadioState()
                    if (!radioEnabled()) queue.dropRadioTail()
                    if (wasWaiting) finishQueue() else SongPlayer.onYtmQueueChanged()
                } else {
                    radioTriedSeed = null; prefetchRadio()
                }
            }
        }
        scope.launch { page.state.collect { if (active && readyForState && it != null) onState(it) } }
        scope.launch {
            page.ready.collect { ready ->
                if (active && readyForState && !ready) {
                    readyForState = false
                    val song = queue.picked ?: return@collect
                    val mine = generation
                    val at = position
                    recovery?.cancel()
                    recovery = scope.launch {
                        try {
                            playOnPage(queue.videoId(song), mine, openIfNeeded = false) { at }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (active) playbackFailed(e, mine)
                        }
                    }
                }
            }
        }
    }

    private fun onState(state: PageState) {
        val song = queue.picked ?: return
        val error = state.error
        if (state.trackId == queue.videoId(song) && error != null) {
            job?.cancel(); recovery?.cancel(); control?.cancel()
            playbackFailed(YtmPlaybackException(error), generation)
            return
        }
        if (state.ad) {
            publish(state.copy(positionMs = position, durationMs = song.durationMs.toLong()), loading = false)
            return
        }
        if (state.trackId != queue.videoId(song)) return
        lastState = state
        if (state.ended) {
            if (intended && pendingPaused != true && MixedPlaylistQueue.onYtmEnded(queue.uri(song))) return
            if (!radioEnabled()) queue.dropRadioTail()
            readyForState = false
            when (ytmQueueEnd(intended && pendingPaused != true, queue.hasNext, repeat, radioEnabled(), DataSaver.active)) {
                YtmQueueEnd.REPEAT_TRACK -> playIndex(queue.index)
                YtmQueueEnd.REPEAT_ONCE -> { repeat = 0; SongPlayer.setRepeatMode(0); playIndex(queue.index) }
                YtmQueueEnd.NEXT -> playIndex(queue.index + 1)
                YtmQueueEnd.REPEAT_QUEUE -> playIndex(0)
                YtmQueueEnd.RADIO -> continueWithRadio()
                YtmQueueEnd.STOP -> finishQueue()
            }
            return
        }
        val pending = pendingPaused
        if (pending != null && state.paused != pending) {
            publish(state.copy(paused = pending), loading = !pending)
            return
        }
        pendingPaused = null
        intended = ytmPlayIntent(intended, state.paused, state.positionMs, state.durationMs)
        publish(state, loading = state.buffering)
        prefetchRadio()
    }

    private fun playbackFailed(error: Exception, mine: Long) {
        if (mine != generation) return
        val keepPaused = !intended
        intended = false; readyForState = false; pendingPaused = null
        AppLog.d("ytmusic playback failed: ${error.javaClass.simpleName}: ${error.message}")
        lastState = lastState?.copy(paused = true, buffering = false)
        publish(lastState, loading = false)
        val code = (error as? YtmPlaybackException)?.code
        val message = when (code) {
            "SABR_STREAM_REJECTED" -> R.string.ytm_stream_rejected
            "START_TIMEOUT" -> R.string.ytm_start_timeout
            null -> R.string.ytm_playback_failed
            else -> R.string.ytm_stream_failed
        }
        val text = if (code != null && message == R.string.ytm_stream_failed) Graph.app.getString(message, code) else Graph.app.getString(message)
        Toast.makeText(Graph.app, text, Toast.LENGTH_LONG).show()
        // A failed start must not become audible later while the UI is stopped.
        cleanup = scope.launch { if (mine == generation) silencePage() }
        if (queue.sourceMode) {
            val original = queue.picked
            if (original != null && mine == generation) {
                SongPlayer.webSourceFailed(original, queue.list, queue.context, position, keepPaused)
            }
        }
    }

    private suspend fun silencePage() {
        try { page.setAudible(false) } catch (ce: CancellationException) { throw ce } catch (ex: Exception) {
            AppLog.d("ytmusic: setAudible(false) failed: ${ex.javaClass.simpleName}")
        }
        try { page.pause() } catch (ce: CancellationException) { throw ce } catch (ex: Exception) {
            AppLog.d("ytmusic: pause cleanup failed: ${ex.javaClass.simpleName}")
        }
    }

    private fun finishQueue() {
        intended = false
        publish(lastState?.copy(paused = true, buffering = false), loading = false)
    }

    /** Request the last track's radio while it is still playing, so the queue is known in advance. */
    private fun prefetchRadio() {
        val song = queue.picked ?: return
        val seed = queue.uri(song)
        if (!active || queue.hasNext || repeat != 0 || autoplay.pending || radioTriedSeed == seed ||
            !radioEnabled() || DataSaver.active
        ) return
        val mine = generation
        radioTriedSeed = seed; radioLoading = true; radioFailed = false
        SongPlayer.onYtmQueueChanged()
        val accepted = autoplay.start(
            seed,
            current = { active && mine == generation && queue.picked?.let(queue::uri) == seed && repeat == 0 },
            completed = { candidates ->
                radioLoading = false
                queue.appendRadio(seed, candidates)
                // Publish the entire new tail before changing the current song.
                SongPlayer.onYtmQueueChanged()
                if (waitingForRadio) advanceFromRadioWait()
            },
            stopped = {
                radioLoading = false; SongPlayer.onYtmQueueChanged()
                if (waitingForRadio) { waitingForRadio = false; finishQueue() }
            },
            failed = { error ->
                radioLoading = false; radioFailed = true
                AppLog.d("ytmusic radio failed: ${error.javaClass.simpleName}")
                SongPlayer.onYtmQueueChanged()
                if (waitingForRadio) advanceFromRadioWait()
            },
        )
        if (!accepted) {
            radioLoading = false; SongPlayer.onYtmQueueChanged()
            if (waitingForRadio) { waitingForRadio = false; finishQueue() }
        }
    }

    private fun continueWithRadio() {
        waitingForRadio = true
        if (queue.hasNext) { advanceFromRadioWait(); return }
        publish(lastState?.copy(paused = false, buffering = true, ended = false), loading = true)
        if (!autoplay.pending) { radioTriedSeed = null; prefetchRadio() }
    }

    private fun advanceFromRadioWait() {
        waitingForRadio = false
        if (intended && queue.hasNext) playIndex(queue.index + 1) else finishQueue()
    }

    fun retryRadio() { radioTriedSeed = null; prefetchRadio() }

    private fun publish(state: PageState?, loading: Boolean) {
        val song = queue.picked ?: return
        YtmRuntime.host.setPlaybackVisible(loading || state?.paused == false)
        SongPlayer.onYtmPlayback(
            song, queue.context, queue.name, state, state?.paused == false, loading,
            queue.list.getOrNull(queue.index - 1), queue.list.getOrNull(queue.index + 1), queue.list.drop(queue.index + 1),
        )
    }

    private fun playIndex(at: Int) {
        val song = queue.list.getOrNull(at) ?: return
        queue.applyRadioContextFor(at)
        if (queue.sourceMode) {
            // Re-evaluate the ordinary source order on every new recording, including after Settings changes.
            queue.index = at
            val ctx = queue.context.ifBlank { null }
            SongPlayer.playSong(
                "spotify:track:${song.spotifyTrackId}",
                contextUri = ctx,
                songs = queue.list,
                alone = ctx == null,
                spotifyFirst = false,
            )
        } else {
            start(song.url, queue.list, queue.context, queue.name, queueIndex = at)
        }
    }

    fun step(forward: Boolean, restartAllowed: Boolean = true) {
        if (!ensureQueue()) return
        if (!forward && restartAllowed && position > 3_000L) { seek(0L); return }
        val next = queue.index + if (forward) 1 else -1
        when {
            next in queue.list.indices -> playIndex(next)
            forward && repeat == 1 && queue.list.isNotEmpty() -> playIndex(0)
            !forward && queue.list.isNotEmpty() -> playIndex(0)
            forward && radioEnabled() && !DataSaver.active -> { intended = true; continueWithRadio() }
            else -> pause()
        }
    }

    fun pause() = setPaused(true)

    fun resume() {
        intended = true
        if (autoplay.pending && waitingForRadio) return
        if (lastState?.ended == true && queue.atLast && repeat == 0 && radioEnabled() && !DataSaver.active) {
            continueWithRadio(); return
        }
        if (!readyForState && job?.isActive != true) {
            queue.picked?.let { start(queue.uri(it), queue.list, queue.context, queue.name, position, queueIndex = queue.index, source = queue.sourceMode, askExtensions = false) }
        } else {
            setPaused(false)
        }
    }

    private fun setPaused(paused: Boolean) {
        intended = !paused
        if (paused && waitingForRadio) { cancelRadioState(); SongPlayer.onYtmQueueChanged() }
        control?.cancel(); pendingPaused = paused
        publish(lastState?.copy(paused = paused, positionMs = position, timestampMs = System.currentTimeMillis()), loading = !paused)
        if (!readyForState) {
            val mine = generation
            if (paused) control = scope.launch {
                if (active && mine == generation && !intended) runCatching { page.setAudible(false) }
            }
            return // start/recovery applies the latest intent once the page is ready.
        }
        val mine = generation
        control = scope.launch {
            try {
                page.setAudible(!paused)
                if (paused) page.pause() else page.resume()
                withTimeoutOrNull(TRANSPORT_CONFIRM_TIMEOUT_MS) {
                    page.state.first { it != null && it.trackId == queue.picked?.let(queue::videoId) && it.paused == paused }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("ytmusic transport failed: ${e.javaClass.simpleName}")
            }
            if (active && mine == generation) { pendingPaused = null; page.state.value?.let(::onState) }
        }
    }

    fun seek(ms: Long) {
        if (waitingForRadio) { cancelRadioState(); intended = false; SongPlayer.onYtmQueueChanged() }
        val target = ms.coerceIn(0L, queue.picked?.durationMs?.toLong()?.takeIf { it > 0L } ?: Long.MAX_VALUE)
        lastState = lastState?.copy(positionMs = target, timestampMs = System.currentTimeMillis())
        publish(lastState, loading = true)
        command { page.seek(target) }
    }

    fun setRepeat(mode: Int) {
        repeat = mode
        val wasWaiting = waitingForRadio
        if (mode != 0) {
            cancelRadioState(); queue.dropRadioTail()
            if (wasWaiting) finishQueue() else SongPlayer.onYtmQueueChanged()
        } else {
            radioTriedSeed = null; prefetchRadio()
        }
    }

    fun setShuffle(on: Boolean) { queue.applyShuffle(on); publish(lastState, false) }
    fun queueItems(): Pair<List<QueueItem>, List<QueueItem>> = queue.queueItems()
    fun enqueue(songs: List<SongsModel>, next: Boolean): Int {
        val valid = queue.filterEnqueueable(songs)
        if (valid.isEmpty() || !ensureQueue()) return 0
        val count = queue.enqueueFiltered(valid, next)
        publish(lastState, false)
        return count
    }

    /** Change only YTM's suggested tail; the current track and explicit queue stay intact. */
    fun replaceRecommendations(songs: List<SongsModel>): Int {
        if (!ensureQueue()) return 0
        cancelRadioState(clearFailed = true)
        val count = queue.replaceRecommendations(songs)
        publish(lastState, false)
        return count
    }

    private fun ensureQueue(): Boolean {
        if (active) return queue.picked != null
        val restored = queue.restoreFromEngineQueue() ?: return false
        active = true; intended = false; readyForState = false; lastState = restored
        return true
    }

    fun skipTo(uid: String) { queue.indexOfUid(uid).takeIf { it >= 0 }?.let(::playIndex) }
    fun remove(uid: String) { if (queue.remove(uid)) publish(lastState, false) }
    fun clearQueued() { queue.clearQueued(); publish(lastState, false) }
    fun move(uid: String, target: String?, after: Boolean, intoQueue: Boolean = false) {
        if (queue.move(uid, target, after, intoQueue)) publish(lastState, false)
    }

    private fun command(action: suspend () -> Unit) = scope.launch {
        if (!active || !readyForState) return@launch
        try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) {
            AppLog.d("ytmusic command failed: ${e.javaClass.simpleName}")
        }
    }

    suspend fun awaitStopped() { cleanup?.join() }

    fun stop() {
        if (!active) return
        SongPlayer.onYtmStopped()
        active = false
        YtmRuntime.host.setPlaybackVisible(false)
        readyForState = false; intended = false; generation++
        cancelRadioState()
        job?.cancel(); recovery?.cancel(); control?.cancel(); pendingPaused = null
        cleanup = scope.launch { silencePage(); if (!YtmRuntime.available) YtmRuntime.host.unload() }
    }
}
