/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.host.cdp.BrowserControlHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.host.DesktopSpotifyTvStateParser.boolField
import app.revera.desktop.host.DesktopSpotifyTvStateParser.intField
import app.revera.desktop.host.DesktopSpotifyTvStateParser.longField
import app.revera.desktop.host.DesktopSpotifyTvStateParser.strField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

data class SpotifyTvDrmError(
    val status: Int,
    val reason: String,
    val uri: String?,
    val positionMs: Long,
)

/**
 * [Player] implementation talking directly to Spotify TV's Harmony playback engine inside the
 * opt-in slim Chromium worker via [CdpHost].
 */
class DesktopSpotifyTvPlayer internal constructor(
    private val cdpHost: BrowserControlHost,
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val tokenProvider: suspend (forceRefresh: Boolean) -> Pair<String, Long>,
) : Player {
    @Volatile private var _booted = CompletableDeferred<Unit>()
    @Volatile private var _playerReadyDeferred = CompletableDeferred<Unit>()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _state = MutableStateFlow<PlayerState?>(null)
    override val state: StateFlow<PlayerState?> = _state.asStateFlow()

    private val _queue = MutableStateFlow<Queue?>(null)
    override val queue: StateFlow<Queue?> = _queue.asStateFlow()

    private val _stalled = MutableStateFlow(false)
    val stalled: StateFlow<Boolean> = _stalled.asStateFlow()

    private val _drmErrors = MutableSharedFlow<SpotifyTvDrmError>(extraBufferCapacity = 8)
    val drmErrors: SharedFlow<SpotifyTvDrmError> = _drmErrors.asSharedFlow()

    @Volatile private var _localMute: Boolean = false
    override val localMute: Boolean get() = _localMute

    @Volatile private var _mirroring: Boolean = false
    val mirroring: Boolean get() = _mirroring

    @Volatile private var lastDrmEventKey: String? = null
    @Volatile private var lastDrmEventAtMs: Long = 0L

    init {
        scope.launch {
            cdpHost.messages.collect { raw -> handleHostMessage(raw) }
        }
    }

    suspend fun awaitBooted() {
        val alreadyBooted = evaluateFlagSafe("Boolean(window.__reveraTv && window.__reveraTv.isBooted())")
        if (alreadyBooted) {
            _booted.complete(Unit)
            return
        }
        _booted.await()
    }

    suspend fun reloadAndAwaitBooted() {
        _ready.value = false
        _booted = CompletableDeferred()
        _playerReadyDeferred = CompletableDeferred()
        cdpHost.reload()
        _booted.await()
    }

    suspend fun probeWidevineStatus(): String = try {
        cdpHost.evaluateAsyncValue(WIDEVINE_PROBE_SCRIPT).orEmpty().ifBlank { "err:empty" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "err:${e.message ?: e::class.simpleName}"
    }

    suspend fun collectReadyDiagnostics(): String = try {
        cdpHost.evaluateAsyncValue(READY_DIAGNOSTICS_SCRIPT).orEmpty().ifBlank { "diag=empty" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "diag_err=${e.message ?: e::class.simpleName}"
    }

    suspend fun loginWithTokens(accessToken: String, expiresInSec: Int, refreshToken: String?): String {
        val tokLit = json.encodeToString(String.serializer(), accessToken)
        val refLit = if (refreshToken.isNullOrBlank()) "null" else json.encodeToString(String.serializer(), refreshToken)
        val res = cdpHost.evaluateAsyncValue("window.__reveraTv.loginWithTokens($tokLit, $expiresInSec, $refLit)")
        return res.orEmpty()
    }

    suspend fun awaitPlayerReady() {
        val alreadyReady = evaluateFlagSafe("Boolean(window.__reveraTv && window.__reveraTv.isPlayerReady())")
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

    suspend fun resetContentCache(): Boolean = try {
        cdpHost.evaluateAsyncValue("window.__reveraTv.resetContentCache()") == "true"
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    suspend fun abortOnDrmError() {
        try {
            cdpHost.evaluate("window.__reveraTv && window.__reveraTv.abortOnDrmError()")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Worker may already be closing or navigating.
        }
    }

    override suspend fun setLocalMute(on: Boolean) {
        _localMute = on
        cdpHost.evaluateAsyncValue("window.__reveraTv.setLocalMute($on)")
    }

    suspend fun setMirroring(on: Boolean) {
        _mirroring = on
        cdpHost.evaluateAsyncValue("window.__reveraTv.setMirroring($on)")
    }

    suspend fun playMirror(contextUri: Uri, trackUri: Uri?, positionMs: Long) {
        _localMute = true
        _mirroring = true
        val uriLit = json.encodeToString(String.serializer(), contextUri)
        val trackLit = if (trackUri.isNullOrBlank()) "null" else json.encodeToString(String.serializer(), trackUri)
        val pos = positionMs.coerceAtLeast(0L)
        cdpHost.evaluateAsyncValue("window.__reveraTv.playMirror($uriLit, $trackLit, $pos)")
    }

    internal fun onNetworkResponse(url: String, status: Int) {
        if (!app.myspoti.host.cdp.CdpHost.isTrackedLicenseUrl(url)) return
        if (status != 429 && status != 403 && status != 0) return
        val effectiveStatus = if (status == 0) 429 else status
        val reason = if (status == 0) "cdp_license_net_error" else "cdp_license_http_$status"
        val st = _state.value
        val uri = st?.item?.uri
        val posMs = (st?.positionMs ?: 0L).coerceAtLeast(0L)
        emitDrmErrorDeduplicated(effectiveStatus, reason, uri, posMs)
        scope.launch { abortOnDrmError() }
    }

    override suspend fun play(
        contextUri: Uri,
        trackUri: Uri?,
        index: Int?,
        positionMs: Long?,
        order: List<Uri>?,
    ) {
        _localMute = false
        _mirroring = false
        val uriLit = json.encodeToString(String.serializer(), contextUri)
        val trackLit = if (trackUri.isNullOrBlank()) "null" else json.encodeToString(String.serializer(), trackUri)
        val orderLit = if (order.isNullOrEmpty()) "null" else json.encodeToString(ListSerializer(String.serializer()), order)
        cdpHost.evaluateAsyncValue("window.__reveraTv.play($uriLit, $trackLit, $orderLit)")
        if (positionMs != null && positionMs > 0L) {
            try {
                seek(positionMs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort initial seek after Harmony starts playback.
            }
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
        val raw = try {
            cdpHost.evaluateValue("String(window.__reveraTv ? window.__reveraTv.getVolume() : 1)")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }?.trim('"')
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

    private suspend fun evaluateFlagSafe(expression: String): Boolean = try {
        cdpHost.evaluateValue(expression) == "true"
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private fun handleHostMessage(raw: String) {
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return
        when (obj.strField("type")) {
            "tv_booted" -> _booted.complete(Unit)
            "tv_player_ready" -> {
                _ready.value = true
                _playerReadyDeferred.complete(Unit)
            }
            "tv_player_lost" -> _ready.value = false
            "tv_state" -> updateStateFromJson(obj["state"] as? JsonObject)
            "tv_token_request" -> {
                val reqId = obj.intField("reqId") ?: return
                val forceRefresh = obj.boolField("forceRefresh") ?: false
                scope.launch { fulfillTokenRequest(reqId, forceRefresh) }
            }
            "tv_drm_error" -> {
                val status = obj.intField("status") ?: 0
                val reason = obj.strField("reason").orEmpty().ifBlank { "drm_error" }
                val uri = obj.strField("uri")?.takeIf { it.isNotBlank() }
                val positionMs = (obj.longField("positionMs") ?: 0L).coerceAtLeast(0L)
                emitDrmErrorDeduplicated(status, reason, uri, positionMs)
            }
        }
    }

    private fun emitDrmErrorDeduplicated(status: Int, reason: String, uri: String?, positionMs: Long) {
        val now = System.currentTimeMillis()
        val key = "${uri.orEmpty()}|$status"
        if (lastDrmEventKey == key && now - lastDrmEventAtMs < DRM_ERROR_DEDUP_MS) return
        lastDrmEventKey = key
        lastDrmEventAtMs = now
        logger.warn(TAG, "Spotify TV DRM error (status=$status, reason=$reason, uri=$uri, pos=${positionMs}ms)")
        _drmErrors.tryEmit(SpotifyTvDrmError(status = status, reason = reason, uri = uri, positionMs = positionMs))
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
            try {
                cdpHost.evaluate("window.__reveraTvResolveToken($reqId, '', 0, $errLit)")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Worker may have closed while reporting token refresh failure.
            }
        }
    }

    private fun updateStateFromJson(obj: JsonObject?) {
        val parsed = obj?.let(DesktopSpotifyTvStateParser::parseHarmonyPlayerState)
        val nextTracks = (obj?.get("nextTracks") as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(DesktopSpotifyTvStateParser::parseTrack) }
            .orEmpty()
        _queue.value = parsed?.let { Queue(current = it.item, queued = emptyList(), nextUp = nextTracks) }
        _state.value = parsed
        _stalled.value = parsed?.isBuffering == true
    }

    companion object {
        private const val TAG = "SpotifyTvPlayer"
        private const val DRM_ERROR_DEDUP_MS = 2_500L
        private val json = Json { ignoreUnknownKeys = true }

        private const val WIDEVINE_PROBE_SCRIPT = """
(async () => {
  try {
    if (!navigator || typeof navigator.requestMediaKeySystemAccess !== 'function') return 'err:no_eme_api';
    await navigator.requestMediaKeySystemAccess('com.widevine.alpha', [{
      initDataTypes: ['cenc'],
      audioCapabilities: [{ contentType: 'audio/mp4; codecs="mp4a.40.2"' }]
    }]);
    return 'ok';
  } catch (e) {
    return 'err:' + ((e && e.name) || 'Error') + ':' + String((e && e.message) || e || '');
  }
})()
"""

        private const val READY_DIAGNOSTICS_SCRIPT = """
(async () => {
  let wv = 'unknown';
  try {
    if (!navigator || typeof navigator.requestMediaKeySystemAccess !== 'function') {
      wv = 'err:no_eme_api';
    } else {
      await navigator.requestMediaKeySystemAccess('com.widevine.alpha', [{
        initDataTypes: ['cenc'],
        audioCapabilities: [{ contentType: 'audio/mp4; codecs="mp4a.40.2"' }]
      }]);
      wv = 'ok';
    }
  } catch (e) {
    wv = 'err:' + ((e && e.name) || 'Error') + ':' + String((e && e.message) || e || '');
  }
  const tv = window.__reveraTv;
  const booted = Boolean(tv && typeof tv.isBooted === 'function' && tv.isBooted());
  const ready = Boolean(tv && typeof tv.isPlayerReady === 'function' && tv.isPlayerReady());
  const rs = (typeof document !== 'undefined' && document.readyState) ? document.readyState : 'none';
  const href = (typeof location !== 'undefined' && location.href) ? String(location.href).slice(0, 80) : '';
  return 'widevine=' + wv + ' booted=' + booted + ' playerReady=' + ready + ' doc=' + rs + ' url=' + href;
})()
"""

        internal fun parseHarmonyPlayerState(obj: JsonObject): PlayerState? =
            DesktopSpotifyTvStateParser.parseHarmonyPlayerState(obj)
    }
}
