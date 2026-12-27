/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.AlbumRef
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.host.cdp.CdpHost
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * [Player] implementation talking directly to Spotify TV's Harmony playback engine inside the
 * opt-in slim Chromium worker via [CdpHost].
 */
class DesktopSpotifyTvPlayer internal constructor(
    private val cdpHost: CdpHost,
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val tokenProvider: suspend (forceRefresh: Boolean) -> Pair<String, Long>,
) : Player {
    private val _booted = CompletableDeferred<Unit>()
    private val _playerReadyDeferred = CompletableDeferred<Unit>()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _state = MutableStateFlow<PlayerState?>(null)
    override val state: StateFlow<PlayerState?> = _state.asStateFlow()

    private val _queue = MutableStateFlow<Queue?>(null)
    override val queue: StateFlow<Queue?> = _queue.asStateFlow()

    private val _stalled = MutableStateFlow(false)
    val stalled: StateFlow<Boolean> = _stalled.asStateFlow()

    init {
        scope.launch {
            cdpHost.messages.collect { raw -> handleHostMessage(raw) }
        }
    }

    suspend fun awaitBooted() {
        val alreadyBooted = runCatching {
            cdpHost.evaluateValue("Boolean(window.__reveraTv && window.__reveraTv.isBooted())") == "true"
        }.getOrDefault(false)
        if (alreadyBooted) {
            _booted.complete(Unit)
            return
        }
        _booted.await()
    }

    suspend fun loginWithTokens(accessToken: String, expiresInSec: Int, refreshToken: String?): String {
        val tokLit = json.encodeToString(String.serializer(), accessToken)
        val refLit = if (refreshToken.isNullOrBlank()) "null" else json.encodeToString(String.serializer(), refreshToken)
        val res = cdpHost.evaluateAsyncValue("window.__reveraTv.loginWithTokens($tokLit, $expiresInSec, $refLit)")
        return res.orEmpty()
    }

    suspend fun awaitPlayerReady() {
        val alreadyReady = runCatching {
            cdpHost.evaluateValue("Boolean(window.__reveraTv && window.__reveraTv.isPlayerReady())") == "true"
        }.getOrDefault(false)
        if (alreadyReady) {
            _ready.value = true
            _playerReadyDeferred.complete(Unit)
            return
        }
        _playerReadyDeferred.await()
    }

    suspend fun refreshState() {
        val raw = cdpHost.evaluateAsyncValue("(async () => JSON.stringify(await window.__reveraTv.refreshState()))()") ?: return
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        updateStateFromJson(obj)
    }

    override suspend fun play(
        contextUri: Uri,
        trackUri: Uri?,
        index: Int?,
        positionMs: Long?,
        order: List<Uri>?,
    ) {
        val uriLit = json.encodeToString(String.serializer(), contextUri)
        val trackLit = if (trackUri.isNullOrBlank()) "null" else json.encodeToString(String.serializer(), trackUri)
        val orderLit = if (order.isNullOrEmpty()) "null" else json.encodeToString(ListSerializer(String.serializer()), order)
        cdpHost.evaluateAsyncValue("window.__reveraTv.play($uriLit, $trackLit, $orderLit)")
        if (positionMs != null && positionMs > 0L) {
            runCatching { seek(positionMs) }
        }
    }

    override suspend fun pause() {
        cdpHost.evaluateAsyncValue("window.__reveraTv.pause()")
    }

    override suspend fun resume() {
        cdpHost.evaluateAsyncValue("window.__reveraTv.resume()")
    }

    override suspend fun seek(positionMs: Long) {
        cdpHost.evaluateAsyncValue("window.__reveraTv.seek(${positionMs.coerceAtLeast(0L)})")
    }

    override suspend fun next() {
        cdpHost.evaluateAsyncValue("window.__reveraTv.next()")
    }

    override suspend fun previous() {
        cdpHost.evaluateAsyncValue("window.__reveraTv.previous()")
    }

    override suspend fun setShuffle(on: Boolean) {
        cdpHost.evaluateAsyncValue("window.__reveraTv.setShuffle($on)")
    }

    override suspend fun setRepeat(mode: Repeat) {
        val modeLit = json.encodeToString(String.serializer(), mode.name)
        cdpHost.evaluateAsyncValue("window.__reveraTv.setRepeat($modeLit)")
    }

    override suspend fun addToQueue(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val urisLit = json.encodeToString(ListSerializer(String.serializer()), uris)
        cdpHost.evaluateAsyncValue("window.__reveraTv.addToQueue($urisLit)")
    }

    override suspend fun removeFromQueue(items: List<NowPlaying>) = Unit

    override suspend fun clearQueue() = Unit

    override suspend fun skipTo(item: NowPlaying) {
        play(item.uri)
    }

    override suspend fun playNext(uris: List<Uri>) {
        addToQueue(uris)
    }

    override suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) {
        addToQueue(uris)
    }

    override suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean) = Unit

    override suspend fun volume(): Double {
        val raw = runCatching { cdpHost.evaluateValue("String(window.__reveraTv ? window.__reveraTv.getVolume() : 1)") }
            .getOrNull()
            ?.trim('"')
        return raw?.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 1.0
    }

    override suspend fun setVolume(level: Double) {
        val clamped = level.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0
        cdpHost.evaluateAsyncValue("window.__reveraTv.setVolume($clamped)")
    }

    override suspend fun setSpeed(speed: Double) {
        val clamped = speed.takeIf { it.isFinite() }?.coerceIn(0.5, 2.0) ?: 1.0
        cdpHost.evaluateAsyncValue("window.__reveraTv.setSpeed($clamped)")
    }

    private fun handleHostMessage(raw: String) {
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return
        when (obj.str("type")) {
            "tv_booted" -> _booted.complete(Unit)
            "tv_player_ready" -> {
                _ready.value = true
                _playerReadyDeferred.complete(Unit)
            }
            "tv_player_lost" -> _ready.value = false
            "tv_state" -> updateStateFromJson(obj["state"] as? JsonObject)
            "tv_token_request" -> {
                val reqId = obj.int("reqId") ?: return
                val forceRefresh = obj.bool("forceRefresh") ?: false
                scope.launch { fulfillTokenRequest(reqId, forceRefresh) }
            }
        }
    }

    private suspend fun fulfillTokenRequest(reqId: Int, forceRefresh: Boolean) {
        try {
            val (token, expiresAtMs) = tokenProvider(forceRefresh)
            val tokLit = json.encodeToString(String.serializer(), token)
            cdpHost.evaluate("window.__reveraTvResolveToken($reqId, $tokLit, $expiresAtMs, null)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errLit = json.encodeToString(String.serializer(), e.message ?: "Token refresh failed")
            logger.debug(TAG, "Spotify TV token request #$reqId failed: ${e.message}")
            runCatching { cdpHost.evaluate("window.__reveraTvResolveToken($reqId, '', 0, $errLit)") }
        }
    }

    private fun updateStateFromJson(obj: JsonObject?) {
        val parsed = obj?.let(::parseHarmonyPlayerState)
        _state.value = parsed
        _stalled.value = parsed?.isBuffering == true
        val nextTracks = (obj?.get("nextTracks") as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::parseTrack) }
            .orEmpty()
        _queue.value = parsed?.let { Queue(current = it.item, queued = emptyList(), nextUp = nextTracks) }
    }

    companion object {
        private const val TAG = "SpotifyTvPlayer"
        private val json = Json { ignoreUnknownKeys = true }

        internal fun parseHarmonyPlayerState(obj: JsonObject): PlayerState? {
            if (obj.isEmpty()) return null
            val itemObj = obj["item"] as? JsonObject
            val item = itemObj?.let(::parseTrack)
            val prev = (obj["previous"] as? JsonObject)?.let(::parseTrack)
            val next = (obj["next"] as? JsonObject)?.let(::parseTrack)
            val restObj = obj["restrictions"] as? JsonObject
            val restrictions = PlayerRestrictions(
                canPause = restObj?.bool("canPause") ?: true,
                canResume = restObj?.bool("canResume") ?: true,
                canSeek = restObj?.bool("canSeek") ?: true,
                canSkipNext = restObj?.bool("canSkipNext") ?: true,
                canSkipPrevious = restObj?.bool("canSkipPrevious") ?: true,
            )
            val repeat = when (obj.str("repeat")?.uppercase()) {
                "TRACK" -> Repeat.TRACK
                "CONTEXT" -> Repeat.CONTEXT
                else -> Repeat.OFF
            }
            return PlayerState(
                item = item,
                contextUri = obj.str("contextUri"),
                contextName = obj.str("contextName"),
                previous = prev,
                next = next,
                isPaused = obj.bool("isPaused") ?: true,
                isBuffering = obj.bool("isBuffering") ?: false,
                positionMs = (obj.long("positionMs") ?: 0L).coerceAtLeast(0L),
                timestampMs = obj.long("timestampMs") ?: System.currentTimeMillis(),
                speed = obj.double("speed")?.takeIf { it.isFinite() } ?: 1.0,
                shuffle = obj.bool("shuffle") ?: false,
                repeat = repeat,
                restrictions = restrictions,
            )
        }

        private fun parseTrack(obj: JsonObject): NowPlaying? {
            val uri = obj.str("uri")?.takeIf { it.isNotBlank() } ?: return null
            val kind = when (obj.str("kind")?.uppercase()) {
                "AD" -> ItemKind.AD
                "EPISODE" -> ItemKind.EPISODE
                else -> if (uri.startsWith("spotify:ad:")) ItemKind.AD else ItemKind.TRACK
            }
            val artists = (obj["artists"] as? JsonArray).orEmpty().mapNotNull { entry ->
                val a = entry as? JsonObject ?: return@mapNotNull null
                val name = a.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ArtistRef(uri = a.str("uri").orEmpty(), name = name)
            }
            val albumObj = obj["album"] as? JsonObject
            val albumImages = (albumObj?.get("images") as? JsonArray).orEmpty().mapNotNull { entry ->
                val im = entry as? JsonObject ?: return@mapNotNull null
                val url = im.str("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Image(url = url, width = im.int("width"), height = im.int("height"))
            }
            val album = albumObj?.let {
                val name = it.str("name").orEmpty()
                if (name.isBlank() && albumImages.isEmpty()) null
                else AlbumRef(uri = it.str("uri").orEmpty(), name = name, images = albumImages)
            }
            val imageUrl = obj.str("imageUrl")?.takeIf { it.isNotBlank() }
                ?: albumImages.firstOrNull()?.url
            return NowPlaying(
                kind = kind,
                uri = uri,
                uid = obj.str("uid"),
                name = obj.str("name").orEmpty().ifBlank { if (kind == ItemKind.AD) "Advertisement" else "Unknown Track" },
                artists = artists,
                album = album,
                imageUrl = imageUrl,
                durationMs = (obj.long("durationMs") ?: 0L).coerceAtLeast(0L),
                explicit = obj.bool("explicit") ?: false,
                provider = obj.str("provider"),
                mediaType = obj.str("mediaType"),
            )
        }

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
        private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
        private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    }
}
