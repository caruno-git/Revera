package com.music.spotui.di

import app.myspoti.engine.NativeEngine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The song to go on with after the native engine lost its connection, and where it was. */
internal data class ResumeTarget(val uri: String, val contextUri: String?, val positionMs: Long)

/**
 * What the engine should go on with, from the last state it published ([now]); null when nothing was
 * meant to sound. A song waiting for data counts: the connection is found dead 10 to 40 s after it
 * went, mostly after the 15 to 25 s of sound in memory. [pausedUri]: the song last seen paused, so
 * that a jump in a paused song is not taken for one that plays. [lastPauseAt]: the user's last pause.
 */
internal fun resumeTarget(now: NativeEngine.Now?, pausedUri: String?, lastPauseAt: Long, atMs: Long): ResumeTarget? {
    if (now == null || !now.uri.startsWith("spotify:") || lastPauseAt >= now.atMs) return null
    if (!now.playing && (!now.buffering || now.uri == pausedUri)) return null
    val played = if (now.playing) ((atMs - now.atMs).coerceAtLeast(0) * now.speed).toLong() else 0L
    val position = (now.positionMs + played).coerceAtLeast(0)
    return ResumeTarget(now.uri, now.contextUri, if (now.durationMs > 0) position.coerceAtMost(now.durationMs) else position)
}

/** The player failed because its audio did not come in: not a licence refused or a file it cannot play. */
internal fun lostItsData(failure: String): Boolean = listOf(
    "ERROR_CODE_IO_UNSPECIFIED", "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT", "ERROR_CODE_TIMEOUT",
).any { it in failure }

/** About a quarter of an hour of trying, closely at first: a tunnel, a lift, a stretch of road without signal. */
internal val RECOVERY_WAITS_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L, 20_000L, 30_000L, 30_000L, 30_000L, 60_000L, 60_000L) + List(5) { 120_000L }

/** Waits [ms], or only until the network is back ([online] was not true, and is again). */
internal suspend fun waitOrOnline(ms: Long, online: Flow<Boolean?>) {
    withTimeoutOrNull(ms) {
        online.first { it != true }
        online.first { it == true }
        delay(ROUTE_SETTLES_MS)
    }
}
private const val ROUTE_SETTLES_MS = 500L

/** [attempt]s after each of [waits] (see [waitOrOnline]), until one says it is done, or [still] that something else was asked for. */
internal suspend fun recoverRetrying(
    waits: List<Long>, online: Flow<Boolean?>, still: () -> Boolean, failed: (Exception) -> Unit, attempt: suspend (Int) -> Boolean,
): Boolean {
    waits.forEachIndexed { i, wait ->
        waitOrOnline(wait, online)
        if (!still()) return false
        try {
            if (attempt(i + 1)) return true
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            failed(e)
        }
    }
    return false
}

/** Goes on with [target] on this fresh engine while it is [still] the one asked; false when the song did not come. */
internal suspend fun NativeEngine.resumeWith(target: ResumeTarget, loadWaitMs: Long, still: () -> Boolean): Boolean {
    // Transfer may already restore the current song and its position. Never send a second play
    // plus a seek in that case.
    val since = clockMs()
    transfer("resume")
    if (!still()) return true
    if (awaitLoaded(target.uri, since, 2_500L) || now.value?.uri == target.uri) return true
    if (!still() || now.value != null) return true
    val context = target.contextUri?.takeIf { it.isNotBlank() && it != target.uri }
    val playSince = clockMs()
    if (context != null) play(context, target.uri) else play(target.uri)
    if (!awaitLoaded(target.uri, playSince, loadWaitMs)) return !still()
    val loaded = now.value
    if (still() && loaded?.uri == target.uri && target.positionMs > 0 && target.positionMs < loaded.durationMs) seekTo(target.positionMs)
    return true
}
