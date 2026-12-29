/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.gql.SpotifyHttp
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.Closeable
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class ClusterNextTrack(
    val uri: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
)

data class ClusterPlaybackSnapshot(
    val activeDeviceId: String?,
    val trackUri: String?,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String?,
    val durationMs: Long,
    val positionMs: Long,
    val serverTimestampMs: Long,
    val isPlaying: Boolean,
    val isPaused: Boolean,
    val playbackRate: Float,
    val isAd: Boolean,
    val nextTracks: List<ClusterNextTrack> = emptyList(),
    val observedAtMs: Long = System.currentTimeMillis(),
) {
    fun toSyncTarget(isrc: String?): JamSyncTarget = JamSyncTarget(
        trackUri = trackUri.orEmpty(),
        isrc = isrc,
        title = title,
        artist = artist,
        album = album,
        coverUrl = coverUrl,
        durationMs = durationMs,
        positionMs = positionMs,
        serverTimestampMs = serverTimestampMs,
        isPlaying = !isPaused && isPlaying,
        playbackRate = playbackRate,
        isAd = isAd,
        queue = nextTracks.map {
            JamQueueItem(it.uri, null, it.title, it.artist, it.album, it.coverUrl, it.durationMs)
        },
    )
}

/**
 * Passive HOBS (`connect-state/v1/devices/hobs_*`) observer over Spotify's Dealer WebSocket
 * with gzipped-frame decompression, 30s keepalive, REST cluster fallback polling, and cached
 * track ISRC resolution for local mirror playback.
 */
class SpotifyClusterObserver(
    private val spotifyApi: SpotifyApi,
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) : Closeable {

    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)
    private val lastEventAtMs = AtomicLong(0L)
    private val isrcCache = ConcurrentHashMap<String, String>()

    private val _snapshot = MutableStateFlow<ClusterPlaybackSnapshot?>(null)
    val snapshot: StateFlow<ClusterPlaybackSnapshot?> = _snapshot.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile private var resolvedDealerHost: String = DEFAULT_DEALER_HOST
    @Volatile private var resolvedSpclientHost: String = DEFAULT_SPCLIENT_HOST
    @Volatile private var activeHobsDeviceId: String? = null
    @Volatile private var activeSocket: WebSocket? = null

    private var observerJob: Job? = null
    private var pollWatchdogJob: Job? = null

    fun start() {
        synchronized(lifecycleLock) {
            if (!running.compareAndSet(false, true)) return
            lastEventAtMs.set(0L)
            observerJob = scope.launch(Dispatchers.IO) { runObserverLoop() }
            pollWatchdogJob = scope.launch(Dispatchers.IO) { runFallbackPollLoop() }
        }
    }

    fun stop() {
        val sock: WebSocket?
        val hobsId: String?
        synchronized(lifecycleLock) {
            if (!running.compareAndSet(true, false)) return
            _connected.value = false
            observerJob?.cancel()
            observerJob = null
            pollWatchdogJob?.cancel()
            pollWatchdogJob = null
            sock = activeSocket
            activeSocket = null
            hobsId = activeHobsDeviceId
            activeHobsDeviceId = null
        }
        runCatching { sock?.close(1000, "observer_stopped") }
        if (!hobsId.isNullOrBlank()) {
            val host = resolvedSpclientHost
            scope.launch(Dispatchers.IO) {
                withContext(NonCancellable) { withTimeoutOrNull(2_000L) { deregisterHobs(host, hobsId) } }
            }
        }
    }

    override fun close() = stop()

    suspend fun fetchTrackIsrc(trackUri: String): String? {
        if (!trackUri.startsWith("spotify:track:", ignoreCase = true)) return null
        isrcCache[trackUri]?.let { return it.takeIf { s -> s.isNotEmpty() } }
        val hex32 = spotifyIdToHex32(trackUri.substringAfterLast(':')) ?: return null
        return try {
            val (code, body) = spotifyApi.http.send("GET", "https://$resolvedSpclientHost/metadata/4/track/$hex32?market=from_token")
            if (code !in 200..299) {
                cacheIsrc(trackUri, "")
                return null
            }
            val extIds = (SpotifyClusterFrameParser.parseJsonObject(body)?.get("external_id") as? JsonArray).orEmpty()
            val isrc = extIds.firstNotNullOfOrNull { el ->
                val item = el as? JsonObject ?: return@firstNotNullOfOrNull null
                val type = (item["type"] as? JsonPrimitive)?.contentOrNull
                val id = (item["id"] as? JsonPrimitive)?.contentOrNull
                if (type.equals("isrc", ignoreCase = true)) id?.takeIf { it.isNotBlank() } else null
            }
            cacheIsrc(trackUri, isrc.orEmpty())
            isrc
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "ISRC lookup skipped for $trackUri: ${e.message}")
            null
        }
    }

    private fun cacheIsrc(trackUri: String, value: String) {
        if (isrcCache.size >= MAX_ISRC_CACHE_SIZE) isrcCache.clear()
        isrcCache[trackUri] = value
    }

    private suspend fun runObserverLoop() {
        resolveEndpoints()
        var attempt = 0
        while (running.get()) {
            try {
                runSingleDealerSession(
                    forceRefreshCreds = attempt > 0,
                    onConnected = { attempt = 0 },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _connected.value = false
                logger.debug(TAG, "Cluster observer session interrupted: ${e.message}")
            }

            if (!running.get()) break
            delay((BASE_RECONNECT_MS shl attempt.coerceAtMost(3)).coerceAtMost(MAX_RECONNECT_MS))
            attempt++
        }
    }

    private suspend fun runSingleDealerSession(
        forceRefreshCreds: Boolean,
        onConnected: () -> Unit,
    ) {
        val creds = spotifyApi.http.credentials(forceRefresh = forceRefreshCreds)
        val hobsId = buildHobsDeviceId(creds.clientDeviceId)
        val connIdDeferred = CompletableDeferred<String>()
        val closedDeferred = CompletableDeferred<Unit>()
        val lastPongAtMs = AtomicLong(clockMs())
        val request = Request.Builder()
            .url("wss://$resolvedDealerHost/?access_token=${creds.accessToken}")
            .header("Origin", "https://open.spotify.com")
            .header("User-Agent", SpotifyHttp.USER_AGENT)
            .build()

        val socket = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.contains("\"pong\"", ignoreCase = true)) lastPongAtMs.set(clockMs())
                    if (!connIdDeferred.isCompleted) extractConnectionId(text)?.let(connIdDeferred::complete)
                    parseDealerFrame(text, clockMs())?.let { snap ->
                        lastEventAtMs.set(clockMs())
                        _snapshot.value = snap
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    _connected.value = false
                    if (!connIdDeferred.isCompleted) {
                        connIdDeferred.completeExceptionally(IllegalStateException("Dealer closed: $code"))
                    }
                    closedDeferred.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    _connected.value = false
                    if (!connIdDeferred.isCompleted) connIdDeferred.completeExceptionally(t)
                    closedDeferred.complete(Unit)
                }
            },
        )
        var pingJob: Job? = null
        try {
            synchronized(lifecycleLock) {
                if (!running.get()) {
                    runCatching { socket.close(1000, "observer_stopped") }
                    return
                }
                activeSocket = socket
            }

            val connectionId = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { connIdDeferred.await() }
            if (connectionId.isNullOrBlank()) {
                throw IllegalStateException("Dealer did not supply Spotify-Connection-Id")
            }

            activeHobsDeviceId = hobsId
            registerHobs(resolvedSpclientHost, hobsId, connectionId)
            _connected.value = true
            onConnected()

            pingJob = scope.launch(Dispatchers.IO) {
                while (running.get() && !closedDeferred.isCompleted) {
                    delay(PING_INTERVAL_MS)
                    val sentAt = clockMs()
                    if (!socket.send("""{"type":"ping"}""")) break
                    delay(PONG_TIMEOUT_MS)
                    if (lastPongAtMs.get() < sentAt) {
                        logger.debug(TAG, "Dealer ping timed out; reconnecting")
                        socket.close(1001, "ping_timeout")
                        break
                    }
                }
            }
            closedDeferred.await()
        } finally {
            pingJob?.cancel()
            synchronized(lifecycleLock) {
                if (activeSocket === socket) activeSocket = null
            }
            _connected.value = false
            runCatching { socket.close(1000, "session_ended") }
        }
    }

    private suspend fun runFallbackPollLoop() {
        while (running.get()) {
            delay(FALLBACK_POLL_INTERVAL_MS)
            if (!running.get()) break
            val lastEvent = lastEventAtMs.get()
            if (!_connected.value || lastEvent == 0L || (clockMs() - lastEvent) > STALE_DEALER_THRESHOLD_MS) {
                pollClusterSnapshotOnce()
            }
        }
    }

    private suspend fun pollClusterSnapshotOnce() {
        try {
            val (code, body) = spotifyApi.http.send("GET", "https://$resolvedSpclientHost/connect-state/v1/cluster")
            if (code in 200..299) {
                SpotifyClusterFrameParser.parseJsonObject(body)
                    ?.let { parseClusterJson(it, clockMs()) }
                    ?.let { snap ->
                        lastEventAtMs.set(clockMs())
                        _snapshot.value = snap
                    }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Fallback cluster poll failed: ${e.message}")
        }
    }

    private suspend fun registerHobs(spclientHost: String, hobsDeviceId: String, connectionId: String) {
        val resp = spotifyApi.http.sendRaw(
            method = "PUT",
            url = "https://$spclientHost/connect-state/v1/devices/$hobsDeviceId",
            body = HOBS_BODY_BYTES,
            headers = mapOf("x-spotify-connection-id" to connectionId, "content-type" to "application/json"),
        )
        if (resp.status !in 200..299) throw IllegalStateException("HOBS registration HTTP ${resp.status}")
        SpotifyClusterFrameParser.parseJsonObject(resp.body)
            ?.let { parseClusterJson(it, clockMs()) }
            ?.let { snap ->
                lastEventAtMs.set(clockMs())
                _snapshot.value = snap
            }
    }

    private suspend fun deregisterHobs(spclientHost: String, hobsDeviceId: String) {
        try {
            spotifyApi.http.sendRaw("DELETE", "https://$spclientHost/connect-state/v1/devices/$hobsDeviceId", null, emptyMap())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "HOBS deregister skipped: ${e.message}")
        }
    }

    private suspend fun resolveEndpoints() {
        try {
            val req = Request.Builder().url(APRESOLVE_URL).get().build()
            val body = withContext(Dispatchers.IO) {
                httpClient.newCall(req).execute().use { if (it.isSuccessful) it.body.string() else null }
            } ?: return
            val obj = SpotifyClusterFrameParser.parseJsonObject(body) ?: return
            ((obj["dealer-g2"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull
                ?.substringBefore(':')?.takeIf { it.isNotBlank() }?.let { resolvedDealerHost = it }
            ((obj["spclient"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull
                ?.substringBefore(':')?.takeIf { it.isNotBlank() }?.let { resolvedSpclientHost = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "AP resolve fallback to defaults: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "SpotifyClusterObserver"
        private const val APRESOLVE_URL = "https://apresolve.spotify.com/?type=dealer-g2&type=spclient"
        private const val DEFAULT_DEALER_HOST = "dealer.spotify.com"
        private const val DEFAULT_SPCLIENT_HOST = "spclient.wg.spotify.com"
        private const val HANDSHAKE_TIMEOUT_MS = 12_000L
        private const val PING_INTERVAL_MS = 30_000L
        private const val PONG_TIMEOUT_MS = 10_000L
        private const val STALE_DEALER_THRESHOLD_MS = 15_000L
        private const val FALLBACK_POLL_INTERVAL_MS = 4_000L
        private const val BASE_RECONNECT_MS = 2_000L
        private const val MAX_RECONNECT_MS = 15_000L
        private const val MAX_ISRC_CACHE_SIZE = 512

        private val HOBS_BODY_BYTES: ByteArray = buildJsonObject {
            put("member_type", "CONNECT_STATE")
            putJsonObject("device") {
                putJsonObject("device_info") {
                    putJsonObject("capabilities") {
                        put("can_be_player", false)
                        put("hidden", true)
                        put("needs_full_player_state", true)
                    }
                }
            }
        }.toString().toByteArray(StandardCharsets.UTF_8)

        fun buildHobsDeviceId(clientDeviceId: String): String =
            SpotifyClusterFrameParser.buildHobsDeviceId(clientDeviceId)

        fun extractConnectionId(frameText: String): String? =
            SpotifyClusterFrameParser.extractConnectionId(frameText)

        fun parseDealerFrame(frameText: String, observedAtMs: Long = System.currentTimeMillis()): ClusterPlaybackSnapshot? =
            SpotifyClusterFrameParser.parseDealerFrame(frameText, observedAtMs)

        fun parseClusterJson(root: JsonObject, observedAtMs: Long = System.currentTimeMillis()): ClusterPlaybackSnapshot? =
            SpotifyClusterFrameParser.parseClusterJson(root, observedAtMs)

        fun spotifyIdToHex32(base62Id: String): String? =
            SpotifyClusterFrameParser.spotifyIdToHex32(base62Id)

        fun resolveCoverUrl(raw: String?): String? =
            SpotifyClusterFrameParser.resolveCoverUrl(raw)
    }
}
