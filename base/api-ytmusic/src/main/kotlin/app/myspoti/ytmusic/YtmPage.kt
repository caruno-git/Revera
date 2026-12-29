/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.web.PageBridge
import app.myspoti.web.PageException
import app.myspoti.web.PageHost
import app.myspoti.web.PageState
import app.myspoti.web.SyncPagePlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs

/** A playback failure, distinct from cancellation of an obsolete queue operation. */
class YtmPlaybackException(val code: String) : Exception(code)

/**
 * The official web app in the hidden page ([host]), driven through its page script (`ytm-page.js`):
 * the [SyncPagePlayer] of the YouTube Music listen sync. A song is opened inside the web app (its own
 * navigation, as a tap on it: its queue, its history), or by loading its watch page when that does
 * not take; the page is unheard and plays only the asked song (see the script). [loadMs]: how long a song's page is given to show it.
 */
class YtmPage(
    private val host: PageHost,
    val bridge: PageBridge,
    scope: CoroutineScope,
    private val loadMs: Long = 25_000,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : SyncPagePlayer {
    private val _state = MutableStateFlow<PageState?>(null)
    override val state: StateFlow<PageState?> = _state
    private val _ad = MutableStateFlow(false)
    override val adPlaying: StateFlow<Boolean> = _ad
    private val _ready = MutableStateFlow(false)
    override val ready: StateFlow<Boolean> = _ready

    /** The page says the account is signed in (its own configuration), null before the page is up. */
    val signedIn: Boolean? get() = bridge.info.value?.bool("signedIn")

    /** The web app's version and language as the page says them (for the API's requests). */
    fun pageInfo(key: String): String? = bridge.info.value?.str(key)

    private var audible = false

    init {
        scope.launch {
            bridge.ready.collectLatest { isReady ->
                if (!isReady || !audible) return@collectLatest
                try {
                    setAudible(true)
                    parseState(bridge.call("state"))?.let { fresh -> _state.value = fresh; _ad.value = fresh.ad }
                } catch (e: CancellationException) { throw e }
                catch (e: PageException) { bridge.logger?.invoke("audible restore superseded: ${e.message}") }
            }
        }
        scope.launch { combine(bridge.ready, bridge.info) { r, _ -> r && signedIn == true }.collect { _ready.value = it } }
        scope.launch {
            bridge.events.collect { (type, value) ->
                if (type != "state") return@collect
                val s = parseState(value)
                _state.value = s
                _ad.value = s?.ad == true
            }
        }
        // A page gone: no state of it is current any more.
        scope.launch { bridge.ready.collect { if (!it) { _state.value = null; _ad.value = false } } }
    }

    /** Audible account playback and unheard listen mirroring share one page, never concurrently. */
    suspend fun setAudible(on: Boolean) {
        audible = on
        if (!bridge.ready.value) return // The ready collector applies the latest ownership later.
        // A queue transition may reannounce the document while audio is being acknowledged.
        // Losing that acknowledgement does not mean playback failed: the web player may already
        // be audible. Keep ownership and retry on the current document before returning to the
        // queue controller, which otherwise publishes a false pause and stops observing its end.
        val completed = withTimeoutOrNull(30_000) {
            var applied = false
            while (!applied) {
                bridge.ready.first { it }
                val gen = bridge.generation
                try {
                    // A pause or handoff may have changed ownership while we waited.
                    call("audio", buildJsonObject { put("audible", audible) })
                    applied = true
                } catch (e: PageException) {
                    if (bridge.generation == gen && bridge.ready.value) throw e
                    delay(100)
                }
            }
            true
        }
        if (completed != true) throw PageException("audio: page did not recover in 30 s")
    }

    override suspend fun play(trackId: String, positionMs: () -> Long) {
        require(Ytm.isVideoId(trackId)) { "not a video id: $trackId" }
        // SPA navigation can reannounce the bridge before its next periodic state event.
        // Read the actual player before reopening a song that is already on the page.
        if (bridge.ready.value && _state.value == null) {
            val fresh = try { parseState(bridge.call("state")) }
                catch (e: CancellationException) { throw e }
                catch (_: PageException) { null }
            if (fresh != null) { _state.value = fresh; _ad.value = fresh.ad }
        }
        if (bridge.ready.value && _state.value?.trackId == trackId) {
            finishPlay(trackId, positionMs, keepWanted = true)
            return
        }
        val gen = bridge.generation
        // Through the page script when it is there: inside the web app ("inapp", no page load, the
        // script loads the watch page itself if that did not take), or by a load that keeps the
        // asked song; else a plain load.
        val opened = if (bridge.ready.value) try { bridge.call("open", args(trackId), timeoutMs = 3_000) }
            catch (e: CancellationException) { throw e }
            catch (_: PageException) { JsonPrimitive("inapp") }
            else null
        val viaScript = opened != null
        val inApp = (opened as? JsonPrimitive)?.contentOrNull == "inapp"
        if (!viaScript) host.navigate(Ytm.watchUrl(trackId))
        val timeout = if (audible) maxOf(loadMs, 90_000L) else loadMs
        withTimeoutOrNull(timeout) {
            if (!inApp) bridge.ready.first { it && bridge.generation != gen }
            if (!viaScript) call("want", trackId)
            _state.first { it?.trackId == trackId }
        } ?: throw PageException("the page did not show $trackId in ${timeout / 1000} s")
        finishPlay(trackId, positionMs, keepWanted = false)
    }

    /** A same-document navigation may invalidate a command while the player keeps playing. */
    private suspend fun finishPlay(trackId: String, positionMs: () -> Long, keepWanted: Boolean) {
        val started = withTimeoutOrNull(if (audible) maxOf(loadMs, 90_000L) else loadMs) {
            var reloaded = false
            while (true) {
                try {
                    bridge.ready.first { it }
                    val current = _state.first { it?.trackId == trackId }
                    if (keepWanted || reloaded) call("want", trackId)
                    // A fresh attempt clears a previous failure on the same song.
                    if (!keepWanted && !reloaded) current?.error?.let { throw YtmPlaybackException(it) }
                    seekIfOff(positionMs(), current)
                    call("resume")
                    // A command result only acknowledges the JS call. During a SPA change the
                    // player can still be unstarted/cued (or paused) until its media is ready.
                    val playing = withTimeoutOrNull(1_500) {
                        _state.first { it?.trackId == trackId && (it.error != null || (!it.paused && !it.buffering && !it.ended && !it.ad)) }
                    }
                    playing?.error?.let { throw YtmPlaybackException(it) }
                    if (playing != null) return@withTimeoutOrNull true
                } catch (_: PageException) {
                    reloaded = true
                    delay(100)
                }
            }
        }
        if (started != true) throw YtmPlaybackException("START_TIMEOUT")
    }

    private suspend fun seekIfOff(at: Long, s: PageState? = _state.value) {
        val web = s?.positionAt(wallClock()) ?: 0L
        if (abs(at - web) > SEEK_SLACK_MS) call("seek", buildJsonObject { put("ms", at) })
    }

    override suspend fun pause() { call("pause") }
    override suspend fun resume() { call("resume") }
    override suspend fun seek(positionMs: Long) { call("seek", buildJsonObject { put("ms", positionMs) }) }

    override suspend fun release() {
        if (!bridge.ready.value) return
        call("want", null)
        try { call("pause") } catch (e: CancellationException) { throw e } catch (e: PageException) { bridge.logger?.invoke("release pause skipped: ${e.message}") }
    }

    /** The page loaded again on the home page, with no song asked (the sync asks its song again once it is ready). */
    override suspend fun reload() {
        if (bridge.ready.value) try { call("want", null) }
            catch (e: CancellationException) { throw e }
            catch (e: PageException) { bridge.logger?.invoke("reload clear skipped: ${e.message}") }
        host.navigate(Ytm.ORIGIN + "/")
    }

    private fun args(videoId: String?) = buildJsonObject { if (videoId != null) put("videoId", videoId) else put("videoId", JsonNull) }

    private suspend fun call(method: String, videoId: String?) = bridge.call(method, args(videoId))
    private suspend fun call(method: String, a: JsonObject = EMPTY_ARGS) = bridge.call(method, a)

    companion object {
        private val EMPTY_ARGS = JsonObject(emptyMap())
        /** Closer than this to the asked place, a song just loaded is not sought (a seek costs a rebuffer). */
        const val SEEK_SLACK_MS = 1_500L

        /** The script's state message as a [PageState]; null when there is no player. */
        fun parseState(e: JsonElement?): PageState? {
            val o = e as? JsonObject ?: return null
            return PageState(
                trackId = o.str("trackId"),
                paused = o.bool("paused") ?: true,
                buffering = o.bool("buffering") ?: false,
                positionMs = o.long("positionMs") ?: 0L,
                timestampMs = o.long("at") ?: System.currentTimeMillis(),
                durationMs = o.long("durationMs") ?: 0L,
                ad = o.bool("ad") ?: false,
                ended = o.bool("ended") ?: false,
                error = o.str("error")?.takeIf { it in PLAYBACK_ERRORS },
            )
        }

        /** The page script, bundled as a resource of this module. */
        val SCRIPT: String by lazy { loadYtmResource("/ytmusic/ytm-page.js") }

        private val PLAYBACK_ERRORS = setOf("SABR_STREAM_REJECTED", "MEDIA_NETWORK_ERROR", "MEDIA_DECODE_ERROR", "MEDIA_UNSUPPORTED", "UNPLAYABLE", "START_TIMEOUT")

        val ERROR_SCRIPT: String by lazy { loadYtmResource("/ytmusic/ytm-playback-errors.js") }
    }
}
