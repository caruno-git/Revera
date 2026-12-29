package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

internal enum class YtmQueueEnd { STOP, NEXT, REPEAT_TRACK, REPEAT_ONCE, REPEAT_QUEUE, RADIO }

/** Existing queue and repeat modes take precedence over account radio. A user pause wins. */
internal fun ytmQueueEnd(wantsPlay: Boolean, hasNext: Boolean, repeat: Int, autoplay: Boolean, dataSaver: Boolean): YtmQueueEnd = when {
    !wantsPlay -> YtmQueueEnd.STOP
    repeat == 2 -> YtmQueueEnd.REPEAT_TRACK
    repeat == 3 -> YtmQueueEnd.REPEAT_ONCE
    hasNext -> YtmQueueEnd.NEXT
    repeat == 1 -> YtmQueueEnd.REPEAT_QUEUE
    autoplay && !dataSaver -> YtmQueueEnd.RADIO
    else -> YtmQueueEnd.STOP
}

/** YouTube can emit a final media pause immediately before its ended state. */
internal fun ytmPlayIntent(previous: Boolean, paused: Boolean, positionMs: Long, durationMs: Long): Boolean =
    !paused || (previous && durationMs > 0 && positionMs >= durationMs - 500)

/** One cancellable radio request; stale, disabled or superseded requests cannot start playback. */
internal class YtmAutoplayRequest(
    private val scope: CoroutineScope,
    private val allowed: () -> Boolean,
    private val load: suspend (String) -> List<SongsModel>,
    private val timeoutMs: Long = 20_000,
) {
    private var job: Job? = null
    private var version = 0L
    val pending: Boolean get() = job?.isActive == true

    fun start(
        seed: String,
        current: () -> Boolean,
        completed: (List<SongsModel>) -> Unit,
        stopped: () -> Unit,
        failed: (Exception) -> Unit,
    ): Boolean {
        if (pending || !allowed()) return false
        val mine = ++version
        val request = scope.launch(start = CoroutineStart.LAZY) {
            fun valid() = mine == version && current()
            try {
                val songs = withTimeout(timeoutMs) { load(seed) }
                if (valid()) { if (allowed()) completed(songs) else stopped() }
            } catch (e: TimeoutCancellationException) {
                if (valid()) { if (allowed()) failed(e) else stopped() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (valid()) { if (allowed()) failed(e) else stopped() }
            } finally { if (mine == version) job = null }
        }
        job = request
        request.start()
        return true
    }

    fun cancel() { version++; job?.cancel(); job = null }
}

/** Turning autoplay off removes only future automatic entries, retaining history and manual choices. */
internal fun ytmWithoutAutoplayTail(current: Int, ids: List<String>, automatic: Set<String>, manual: Set<String>): List<Int> =
    ids.indices.filter { it <= current || ids[it] !in automatic || ids[it] in manual }

/** Downloaded YTM audio stays local; only its optional continuation requires the account and network. */
internal fun ytmDownloadRadioAllowed(ytm: Boolean, autoplay: Boolean, repeat: Int, dataSaver: Boolean, online: Boolean): Boolean =
    ytm && autoplay && repeat == 0 && !dataSaver && online

/** Explicit radio/single songs retain autoplay; playlists require their separate opt-in. */
internal fun ytmContinueAfterPlaylist(context: String, enabled: Boolean): Boolean =
    !context.startsWith("ytmusic:playlist:") || enabled
