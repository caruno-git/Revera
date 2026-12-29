package app.myspoti.spotify

import app.myspoti.api.NowPlaying
import app.myspoti.api.Uri
import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.bridge.PageDevice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private val EMPTY_BRIDGE_ARGS = JsonObject(emptyMap())

/**
 * A song the user picked: the list, the song (null: the list from its start), when, and the
 * order given with it (a sorted list or a smart shuffle plays as that order, not as the list).
 */
internal data class SpotifyPlayerPick(
    val context: Uri,
    val track: Uri?,
    val at: Long,
    val order: List<Uri>?,
    val positionMs: Long? = null,
    val index: Int? = null,
)

/**
 * The song the user's skips point at, kept through what the page cannot take a skip in:
 * an ad break (skips refused, "The operation is not allowed"), a reload ("local player is
 * disabled", "not ready"). Skips then move this intent instead of reaching the page, and
 * whatever recovers playback (the ad recovery, a reload, the end of the ad) plays it.
 * [from]: the song shown when it was set (the page has not moved while it reports it).
 */
internal data class SpotifyPlayerSkipIntent(
    val context: Uri?,
    val item: NowPlaying,
    val from: Uri?,
    val at: Long,
    val adSeen: Boolean = false,
)

/** The page's media element as `media.state` reads it. [active]: null when unknown. */
internal data class SpotifyPlayerMedia(
    val paused: Boolean,
    val muted: Boolean,
    val level: Double,
    val own: Double,
    val time: Double,
    /** What the page player itself is set to; null when the page did not say. */
    val playerVolume: Double?,
    val active: Boolean?,
    /** An active non-local device, distinct from an empty Connect list; null on older bridges. */
    val remote: Boolean?,
    /** HTMLMediaElement readyState / networkState and its error, for the log only (a stall's "why"). */
    val readyState: Int = -1,
    val networkState: Int = -1,
    val error: String? = null,
    /** The element has media keys (1) or not (0), and how often it waited for a key ("waitingforkey"); -1: not said. */
    val keys: Int = -1,
    val keyWaits: Int = -1,
) {
    fun describe(): String =
        "paused=$paused muted=$muted volume=$level own=$own t=${"%.1f".format(time)} ready=$readyState net=$networkState error=${error ?: "none"} keys=$keys keyWaits=$keyWaits active=$active remote=$remote"
}

internal fun queueItemRef(item: NowPlaying): JsonObject = buildJsonObject {
    put("uri", item.uri)
    item.uid?.let { put("uid", it) }
}

/**
 * Whether a volume set on the page now is this page's own: the page player's volume is the
 * Connect volume of the active device, so it may be set by us (not by the user) only when
 * [media] says this page is that device. Unknown (no element, the device list not read) is no.
 */
internal fun ownsConnectVolume(media: SpotifyPlayerMedia?): Boolean = media?.active == true

/** The page's own device has joined Spotify Connect, or the host does not report joins. */
internal fun pageDeviceJoined(): Boolean = !PageDevice.reported || PageDevice.joined.value

internal suspend fun SpotifyPlayer.readMediaElement(requirePauseEvidence: Boolean = false): SpotifyPlayerMedia? {
    val o = bridge.call("media.state", timeoutMs = SpotifyPlayer.MEDIA_TIMEOUT_MS, quiet = true) as? JsonObject ?: return null
    fun p(k: String) = o[k] as? JsonPrimitive
    val paused = p("paused")?.booleanOrNull
    if (requirePauseEvidence && paused == null) return null
    return SpotifyPlayerMedia(
        paused = paused ?: true,
        muted = p("muted")?.booleanOrNull ?: false,
        level = p("level")?.doubleOrNull ?: 1.0,
        own = p("own")?.doubleOrNull ?: 1.0,
        time = p("time")?.doubleOrNull ?: 0.0,
        playerVolume = p("playerVolume")?.doubleOrNull,
        // The device list is read at most every few seconds in the page: what it did not
        // answer this time is what it answered last time.
        active = p("active")?.booleanOrNull ?: lastMedia?.active,
        remote = p("remote")?.booleanOrNull ?: lastMedia?.remote,
        readyState = p("readyState")?.intOrNull ?: -1,
        networkState = p("networkState")?.intOrNull ?: -1,
        error = p("error")?.contentOrNull?.takeIf { it != "null" },
        keys = p("keys")?.intOrNull ?: -1,
        keyWaits = p("keyWaits")?.intOrNull ?: -1,
    )
}

/**
 * A playback command, sent again when the page was not able to take it yet: a page just
 * (re)loaded says "ready" a moment before Spotify Connect knows its device ("No such
 * device"), and a reload under way refuses everything ("not ready").
 */
internal suspend fun SpotifyPlayer.sendCommand(
    method: String,
    args: JsonObject = EMPTY_BRIDGE_ARGS,
    timeoutMs: Long = 20_000,
    label: String? = null,
): JsonElement {
    var attempt = 0
    while (true) {
        try {
            return bridge.call(method, args, timeoutMs, label = label)
        } catch (e: BridgeException) {
            val transient = e.message.orEmpty().let { m -> SpotifyPlayer.TRANSIENT.any { it in m } }
            if (!transient || ++attempt > SpotifyPlayer.COMMAND_RETRIES) throw e
            bridge.logger?.invoke("$method not taken (${e.message}): sent again")
            delay(SpotifyPlayer.COMMAND_RETRY_MS * attempt)
            if (!bridge.ready.value) withTimeoutOrNull(SpotifyPlayer.READY_WAIT_MS) { bridge.ready.first { it } }
        }
    }
}

/**
 * Asks the page whether its WebView has a working Widevine ([SpotifyPlayer.drmMissing]), after a play failed:
 * never at boot, where the probe ran alongside the player's own EME set-up and the page of
 * 2.0.2-beta.1 never registered its device. The page asks once; later calls only repeat the answer.
 */
internal fun SpotifyPlayer.probeDrm() {
    scope.launch { runCatching { bridge.call("drm.probe", timeoutMs = 5_000, quiet = true) } }
}

/**
 * A new page says "ready" before its device has joined Spotify Connect. Reported (2.2.0, log
 * seen): a play sent then was answered "ok" by the page, its Connect command 404
 * DEVICE_NOT_FOUND, the device joining 0.9 s later, and nothing played. Waited for, at most
 * [SpotifyPlayer.JOIN_WAIT_MS], when the host reports the joins.
 */
internal suspend fun SpotifyPlayer.awaitDeviceJoined(): Boolean {
    if (!PageDevice.reported || PageDevice.joined.value) return true
    val started = clock()
    val joined = withTimeoutOrNull(SpotifyPlayer.JOIN_WAIT_MS) { PageDevice.joined.first { it } } != null
    bridge.logger?.invoke(
        if (joined) "page device joined after ${clock() - started} ms: playing"
        else "page device not joined after ${SpotifyPlayer.JOIN_WAIT_MS / 1000} s: playing anyway",
    )
    return joined
}

/**
 * A page just back settles before we play on it: its device has joined Spotify Connect and it
 * has told its first state ([seq]: [SpotifyPlayer.stateSeq] when it said ready). That was a fixed
 * [SpotifyPlayer.RESTORE_GAP_MS] after every reload (a stuck ad, a stall, a pick made during it), which the
 * join and the page's first state now end sooner; [SpotifyPlayer.RESTORE_GAP_MS] stays the longest wait,
 * and the whole wait when the host does not report joins.
 */
internal suspend fun SpotifyPlayer.awaitPageSettled(seq: Int) {
    if (!PageDevice.reported) {
        delay(SpotifyPlayer.RESTORE_GAP_MS)
        return
    }
    val started = clock()
    withTimeoutOrNull(SpotifyPlayer.RESTORE_GAP_MS) {
        PageDevice.joined.first { it }
        while (stateSeq == seq) delay(50)
    }
    bridge.logger?.invoke("page back settled after ${clock() - started} ms")
}
