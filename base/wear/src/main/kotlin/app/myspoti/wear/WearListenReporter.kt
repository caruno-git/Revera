package app.myspoti.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Relays [WatchLocal]'s playback state to the phone when the watch's own engine cannot mirror
 * plays ([WatchSync.relays]). Coalesces rapid state changes so only the latest update is sent.
 */
internal class WearListenReporter(private val scope: CoroutineScope) {
    private val lock = Any()

    /** The phone was told of a song and has not been told it stopped. */
    private var relayed = false
    private var phoneLink: PhoneLink? = null
    private var lastUri: String? = null
    private var lastPlaying = false
    private var lastPosMs = -1L
    private var lastAtMs = 0L
    private var pending: String? = null
    private var reporting = false

    fun resetTrack() {
        synchronized(lock) { lastUri = null }
    }

    fun report(
        app: Context,
        track: WatchTrack?,
        positionMs: Long,
        durationMs: Long,
        playing: Boolean,
        stopped: Boolean = false,
    ) {
        val relay = WatchSync.relays
        val body = synchronized(lock) {
            if (!relay && !relayed) return
            // Relayed before and not now: the phone is told the song stopped, once.
            val stop = stopped || !relay
            relayed = !stop
            if (stop || track == null) {
                lastUri = null
                "{\"stopped\":true}"
            } else {
                val nowElapsed = SystemClock.elapsedRealtime()
                if (
                    track.uri == lastUri &&
                    playing == lastPlaying &&
                    abs(positionMs - lastPosMs) < MIN_POS_DELTA_MS &&
                    nowElapsed - lastAtMs < MIN_INTERVAL_MS
                ) {
                    return
                }
                lastUri = track.uri
                lastPlaying = playing
                lastPosMs = positionMs
                lastAtMs = nowElapsed
                buildJsonObject {
                    put("uri", JsonPrimitive(track.uri))
                    put("name", JsonPrimitive(track.name))
                    put("artists", JsonArray(track.artists.map(::JsonPrimitive)))
                    put("durationMs", JsonPrimitive(durationMs))
                    put("positionMs", JsonPrimitive(positionMs))
                    put("playing", JsonPrimitive(playing))
                }.toString()
            }
        }
        enqueue(app, body)
    }

    private fun enqueue(app: Context, body: String) {
        val link = synchronized(lock) {
            pending = body
            if (reporting) return
            reporting = true
            phoneLink ?: PhoneLink(app).also { phoneLink = it }
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                val next = synchronized(lock) {
                    val queued = pending
                    if (queued == null) {
                        reporting = false
                        null
                    } else {
                        pending = null
                        queued
                    }
                } ?: break
                try {
                    link.listen(next)
                } catch (e: CancellationException) {
                    synchronized(lock) { reporting = false }
                    throw e
                } catch (e: Exception) {
                    Log.d(TAG, "listen not told to the phone: ${e.message}")
                }
            }
        }
    }

    private companion object {
        const val TAG = "Revera"
        const val MIN_POS_DELTA_MS = 1_500L
        const val MIN_INTERVAL_MS = 2_000L
    }
}
