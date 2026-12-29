/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.myspoti.api.JamSession
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopJamMember
import app.revera.desktop.contracts.DesktopJamMode
import app.revera.desktop.contracts.DesktopJamSnapshot
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

interface DesktopJamPlaybackBridge {
    fun currentState(): DesktopPlaybackState
    fun playTrack(track: DesktopAudioTrack, queue: List<DesktopAudioTrack>, positionMs: Long)
    fun pause()
    fun resume()
    fun seekTo(positionMs: Long)
    fun next()
    fun previous()
    fun enqueue(track: DesktopAudioTrack)
    fun setSyncRateMultiplier(multiplier: Float)
    fun setListenSyncSuppressed(suppressed: Boolean)
    fun isRemoteSpotifyTvActive(): Boolean
}

/**
 * Unified Jam controller supporting Revera Rooms (free for all account modes), Spotify Local
 * Mirror Jam (free Spotify CONTROL join + local synced playback), and native Spotify Jam.
 */
class DesktopJamController(
    private val auth: DesktopAuthSession,
    private val scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val playbackBridge: DesktopJamPlaybackBridge,
    private val httpClient: OkHttpClient = OkHttpClient(),
) : Closeable {

    private val actionMutex = Mutex()
    private val synchronizer = JamPlaybackSynchronizer(scope, playbackBridge, logger)
    private val hostBroadcastTracker = JamHostBroadcastTracker()
    private val inviteCache = SpotifyJamInviteCache()
    private val closed = AtomicBoolean(false)
    private val relayRevision = AtomicLong(0L)

    private val _state = MutableStateFlow(DesktopJamSnapshot(available = true))
    val state: StateFlow<DesktopJamSnapshot> = _state.asStateFlow()

    @Volatile private var canHostSpotify: Boolean = false
    @Volatile private var roomServer: ReveraJamWsServer? = null
    @Volatile private var roomClient: ReveraJamRoomClient? = null
    @Volatile private var hostBroadcastPipeline: JamHostBroadcastPipeline? = null
    @Volatile private var clusterObserver: SpotifyClusterObserver? = null
    @Volatile private var mirroringSessionId: String? = null

    private var authObserveJob: Job? = null
    private var syncStatusJob: Job? = null
    private var roomClientCollectJob: Job? = null
    private var clusterCollectJob: Job? = null

    fun startObserving() {
        if (closed.get()) return
        authObserveJob?.cancel()
        syncStatusJob?.cancel()

        syncStatusJob = scope.launch {
            synchronizer.status.collect { sync ->
                if (!sync.active) return@collect
                _state.update { cur ->
                    if (!cur.active) cur else cur.copy(syncDriftMs = sync.driftMs, syncStatus = sync.statusText)
                }
            }
        }

        authObserveJob = scope.launch {
            auth.spotifyApi.collectLatest { api ->
                if (api == null) {
                    actionMutex.withLock {
                        canHostSpotify = false
                        inviteCache.clear()
                        if (_state.value.mode == DesktopJamMode.SPOTIFY_JAM || _state.value.mode == DesktopJamMode.SPOTIFY_MIRROR) {
                            stopMirroringLocked()
                            _state.value = DesktopJamStateMapper.idleSnapshot(canHostSpotify = false)
                        } else {
                            _state.update { it.copy(available = true, canHostSpotifyJam = false) }
                        }
                    }
                    return@collectLatest
                }
                val avail = DesktopJamStateMapper.probeSpotifyAvailability(api.jam, logger, TAG)
                actionMutex.withLock {
                    canHostSpotify = avail
                    _state.update { it.copy(available = true, canHostSpotifyJam = avail) }
                }
                api.jam.session.collect { session ->
                    actionMutex.withLock {
                        if (!(_state.value.mode == DesktopJamMode.REVERA_ROOM && _state.value.active)) {
                            applySpotifySessionLocked(api, session)
                        }
                    }
                }
            }
        }
    }

    fun trySendGuestCommand(
        action: String,
        positionMs: Long? = null,
        track: DesktopAudioTrack? = null,
    ): Boolean {
        val snap = _state.value
        if (!snap.active || snap.mode != DesktopJamMode.REVERA_ROOM || snap.isHost || !snap.allowGuestControl) {
            return false
        }
        val client = roomClient ?: return false
        if (!client.connected.value) return false
        return client.sendCommand(action, positionMs, track?.toJamQueueItem())
    }

    fun isGuestSyncActive(): Boolean {
        val snap = _state.value
        return snap.active && (snap.mirroringLocally || (snap.mode == DesktopJamMode.REVERA_ROOM && !snap.isHost))
    }

    fun refresh() = launchSerialized("Failed to refresh Jam") {
        val api = auth.spotifyApi.value
        if (api == null) {
            canHostSpotify = false
            _state.update { it.copy(available = true, canHostSpotifyJam = false, error = null) }
            return@launchSerialized
        }
        api.jam.refresh()
        canHostSpotify = DesktopJamStateMapper.probeSpotifyAvailability(api.jam, logger, TAG)
        if (_state.value.mode == DesktopJamMode.REVERA_ROOM && _state.value.active) {
            _state.update { it.copy(canHostSpotifyJam = canHostSpotify) }
        } else {
            applySpotifySessionLocked(api, api.jam.session.value)
        }
    }

    fun start() = launchSerialized("Failed to start Spotify Jam") {
        val api = auth.spotifyApi.value
        if (api == null) {
            _state.update {
                it.copy(available = true, error = "Sign in with Spotify Premium to start a Spotify Jam, or create a Revera Room.")
            }
            return@launchSerialized
        }
        teardownReveraRoomLocked()
        stopMirroringLocked()
        val session = api.jam.start()
        canHostSpotify = true
        _state.value = DesktopJamStateMapper.mapSpotifySnapshot(
            session = session,
            inviteUrl = inviteCache.resolve(api.jam, session),
            mirroring = false,
            canHostSpotify = canHostSpotify,
            syncStatus = synchronizer.status.value,
        )
    }

    fun startReveraRoom(allowGuestControl: Boolean = true, relayUrl: String? = null) =
        launchSerialized("Failed to start Revera Room", resetToIdleOnFailure = true) {
            teardownAllSessionsLocked(leaveSpotify = true)
            val (displayName, avatarUrl) = DesktopJamStateMapper.resolveProfileIdentity(auth.state.value)
            val normalizedRelay = relayUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (normalizedRelay == null) {
                startLocalReveraRoomLocked(displayName, avatarUrl, allowGuestControl)
            } else {
                startRelayReveraRoomLocked(displayName, avatarUrl, allowGuestControl, normalizedRelay)
            }
        }

    fun join(rawTokenOrLink: String) = launchSerialized("Failed to join session") {
        val parsed = ReveraJamInviteParser.resolveAndParse(rawTokenOrLink, httpClient)
        if (parsed == null) {
            _state.update { it.copy(available = true, error = "Enter a valid Spotify Jam link, token, or Revera Room invite.") }
            return@launchSerialized
        }
        when (parsed) {
            is ParsedJamInvite.ReveraRoom -> joinReveraRoomLocked(parsed, rawTokenOrLink.trim())
            is ParsedJamInvite.SpotifyJam -> joinSpotifyJamLocked(parsed.joinToken)
        }
    }

    fun setMirrorEnabled(enabled: Boolean) = launchSerialized("Failed to toggle local mirror") {
        val cur = _state.value
        val isSpotify = cur.mode == DesktopJamMode.SPOTIFY_JAM || cur.mode == DesktopJamMode.SPOTIFY_MIRROR
        if (!cur.active || !isSpotify) return@launchSerialized
        val api = auth.spotifyApi.value ?: return@launchSerialized
        if (enabled) {
            val sessionId = cur.sessionId ?: api.jam.session.value?.id
            if (clusterObserver == null || mirroringSessionId != sessionId) {
                startSpotifyMirrorLocked(api, sessionId)
            }
            _state.update { it.copy(mode = DesktopJamMode.SPOTIFY_MIRROR, mirroringLocally = true, syncStatus = "Starting mirror...", error = null) }
        } else {
            stopMirroringLocked()
            _state.update { it.copy(mode = DesktopJamMode.SPOTIFY_JAM, mirroringLocally = false, syncDriftMs = 0L, syncStatus = null) }
        }
    }

    fun setGuestControl(allow: Boolean) = launchSerialized("Failed to update guest controls") {
        val cur = _state.value
        if (!cur.active || cur.mode != DesktopJamMode.REVERA_ROOM || !cur.isHost) return@launchSerialized
        roomServer?.setAllowGuestControl(allow)
        roomClient?.setGuestControl(allow)
        _state.update { it.copy(allowGuestControl = allow) }
    }

    fun leave() = launchSerialized("Failed to leave session") {
        teardownAllSessionsLocked(leaveSpotify = true)
        _state.value = DesktopJamStateMapper.idleSnapshot(canHostSpotify)
    }

    fun end() = launchSerialized("Failed to end session") {
        val mode = _state.value.mode
        if (mode == DesktopJamMode.SPOTIFY_JAM || mode == DesktopJamMode.SPOTIFY_MIRROR) {
            stopMirroringLocked()
            runSpotifyJamSafely("end Spotify Jam") { auth.spotifyApi.value?.jam?.end() }
            inviteCache.clear()
        } else {
            teardownReveraRoomLocked()
        }
        _state.value = DesktopJamStateMapper.idleSnapshot(canHostSpotify)
    }

    fun onPlaybackObserved(playbackState: DesktopPlaybackState) {
        if (closed.get()) return
        val snap = _state.value
        if (!snap.active || snap.mode != DesktopJamMode.REVERA_ROOM || !snap.isHost) return
        val pipeline = hostBroadcastPipeline ?: return
        val roomState = hostBroadcastTracker.nextRoomStateIfDue(playbackState) ?: return
        pipeline.enqueue(roomState)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        authObserveJob?.cancel()
        authObserveJob = null
        syncStatusJob?.cancel()
        syncStatusJob = null
        teardownReveraRoomLocked()
        stopMirroringLocked()
    }

    private fun launchSerialized(
        fallbackError: String,
        resetToIdleOnFailure: Boolean = false,
        block: suspend () -> Unit,
    ) {
        if (closed.get()) return
        scope.launch {
            actionMutex.withLock {
                if (closed.get()) return@withLock
                _state.update { it.copy(busy = true) }
                try {
                    block()
                    if (closed.get()) {
                        teardownReveraRoomLocked()
                        stopMirroringLocked()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "$fallbackError: ${e.message}", e)
                    val msg = e.message ?: fallbackError
                    if (resetToIdleOnFailure) _state.value = DesktopJamStateMapper.idleSnapshot(canHostSpotify, error = msg)
                    else _state.update { it.copy(available = true, error = msg) }
                } finally {
                    _state.update { it.copy(busy = false) }
                }
            }
        }
    }

    private fun startLocalReveraRoomLocked(displayName: String, avatarUrl: String?, allowGuestControl: Boolean) {
        val server = ReveraJamWsServer(
            scope = scope,
            logger = logger,
            hostName = displayName,
            hostAvatarUrl = avatarUrl,
            initialAllowGuestControl = allowGuestControl,
            onGuestCommand = ::dispatchGuestCommand,
            onMembersChanged = { members ->
                _state.update { cur ->
                    if (cur.mode != DesktopJamMode.REVERA_ROOM || !cur.isHost) cur
                    else cur.copy(members = members.map { it.toDesktopJamMember() })
                }
            },
        )
        val info = server.start()
        roomServer = server
        hostBroadcastPipeline = JamHostBroadcastPipeline(scope, logger) { state -> server.publishState(state) }
        hostBroadcastTracker.reset()

        val initial = playbackBridge.currentState()
        val upcoming = initial.toUpcomingJamQueue()
        val nowMs = System.currentTimeMillis()
        initial.toJamRoomState(nowMs, upcoming)?.let { initialState ->
            server.publishState(initialState)
            hostBroadcastTracker.record(
                initialState.trackUri, initialState.isPlaying, initialState.positionMs, nowMs,
                upcoming.joinToString("|") { it.trackUri },
            )
        }

        _state.value = DesktopJamSnapshot(
            available = true, active = true, sessionId = info.roomId, inviteUrl = info.inviteUrl, isHost = true,
            members = server.currentMembers().map { it.toDesktopJamMember() }, mode = DesktopJamMode.REVERA_ROOM,
            canHostSpotifyJam = canHostSpotify, allowGuestControl = allowGuestControl, syncStatus = "Hosting room",
        )
    }

    private fun startRelayReveraRoomLocked(displayName: String, avatarUrl: String?, allowGuestControl: Boolean, relayBaseUrl: String) {
        val roomId = ReveraJamWsServer.generateRoomId()
        val token = ReveraJamWsServer.generateRoomToken()
        val roomWsUrl = "${relayBaseUrl.trimEnd('/')}/jam/$roomId"
        val inviteUrl = ReveraJamInviteParser.buildInviteUrl(roomWsUrl, token, displayName)
        relayRevision.set(0L)
        hostBroadcastTracker.reset()

        val client = ReveraJamRoomClient(
            wsUrl = roomWsUrl, token = token, memberName = displayName, avatarUrl = avatarUrl,
            role = RoomClientRole.HOST, initialAllowGuestControl = allowGuestControl,
            scope = scope, logger = logger, httpClient = httpClient,
            onCommandReceived = ::dispatchGuestCommand,
            onRoomClosed = ::handleRemoteRoomClosed,
        )
        roomClient = client
        hostBroadcastPipeline = JamHostBroadcastPipeline(scope, logger) { state ->
            client.sendState(state.copy(revision = relayRevision.incrementAndGet()))
        }
        attachRoomClientCollectors(client, isHost = true)
        client.connect()

        _state.value = DesktopJamSnapshot(
            available = true, active = true, sessionId = roomId, inviteUrl = inviteUrl, isHost = true,
            members = listOf(DesktopJamMember("revera:user:host", displayName, avatarUrl, isHost = true)),
            mode = DesktopJamMode.REVERA_ROOM, canHostSpotifyJam = canHostSpotify,
            allowGuestControl = allowGuestControl, syncStatus = "Connecting relay...", relayUrl = relayBaseUrl,
        )
    }

    private suspend fun joinReveraRoomLocked(invite: ParsedJamInvite.ReveraRoom, rawInviteText: String) {
        teardownAllSessionsLocked(leaveSpotify = true)
        val (displayName, avatarUrl) = DesktopJamStateMapper.resolveProfileIdentity(auth.state.value)
        synchronizer.start(useServerClockDelta = false)

        val client = ReveraJamRoomClient(
            wsUrl = invite.wsUrl, token = invite.token, memberName = displayName, avatarUrl = avatarUrl,
            role = RoomClientRole.GUEST, scope = scope, logger = logger, httpClient = httpClient,
            onStateReceived = { roomState -> synchronizer.onTargetUpdated(roomState.toSyncTarget()) },
            onRoomClosed = ::handleRemoteRoomClosed,
        )
        roomClient = client
        attachRoomClientCollectors(client, isHost = false)
        client.connect()

        _state.value = DesktopJamSnapshot(
            available = true, active = true, sessionId = invite.roomId, inviteUrl = rawInviteText, isHost = false,
            mode = DesktopJamMode.REVERA_ROOM, canHostSpotifyJam = canHostSpotify, allowGuestControl = true,
            syncStatus = "Connecting...", relayUrl = invite.wsUrl.takeIf { it.startsWith("wss://", ignoreCase = true) },
        )
    }

    private suspend fun joinSpotifyJamLocked(joinToken: String) {
        val api = auth.spotifyApi.value
        if (api == null) {
            _state.update { it.copy(available = true, error = "Sign in with Spotify to join a Spotify Jam, or join a Revera Room invite.") }
            return
        }
        teardownReveraRoomLocked()
        val session = api.jam.join(joinToken)
        val autoMirror = !session.isHost && !session.listensHere
        if (autoMirror) {
            if (clusterObserver == null || mirroringSessionId != session.id) {
                startSpotifyMirrorLocked(api, session.id)
            }
        } else {
            stopMirroringLocked()
        }
        _state.value = DesktopJamStateMapper.mapSpotifySnapshot(
            session = session,
            inviteUrl = inviteCache.resolve(api.jam, session),
            mirroring = autoMirror,
            canHostSpotify = canHostSpotify,
            syncStatus = synchronizer.status.value,
        )
    }

    private fun startSpotifyMirrorLocked(api: SpotifyApi, sessionId: String?) {
        stopMirroringLocked()
        val observer = SpotifyClusterObserver(api, scope, logger, httpClient)
        clusterObserver = observer
        mirroringSessionId = sessionId
        synchronizer.start(useServerClockDelta = true)
        clusterCollectJob = observeSpotifyClusterSnapshots(scope, observer, synchronizer)
        observer.start()
    }

    private fun attachRoomClientCollectors(client: ReveraJamRoomClient, isHost: Boolean) {
        roomClientCollectJob?.cancel()
        roomClientCollectJob = observeReveraRoomClient(scope, client, isHost, _state, synchronizer)
    }

    private fun handleRemoteRoomClosed(reason: String) {
        if (closed.get()) return
        scope.launch {
            actionMutex.withLock {
                if (closed.get()) return@withLock
                teardownReveraRoomLocked()
                _state.value = DesktopJamStateMapper.idleSnapshot(canHostSpotify, error = reason)
            }
        }
    }

    private suspend fun applySpotifySessionLocked(api: SpotifyApi, session: JamSession?) {
        if (session == null) {
            stopMirroringLocked()
            inviteCache.clear()
            if (_state.value.mode != DesktopJamMode.REVERA_ROOM) {
                _state.value = DesktopJamStateMapper.idleSnapshot(canHostSpotify)
            }
            return
        }
        val inviteUrl = inviteCache.resolve(api.jam, session)
        val shouldMirror = !session.isHost && !session.listensHere && (_state.value.mirroringLocally || _state.value.sessionId != session.id)
        if (shouldMirror && (clusterObserver == null || mirroringSessionId != session.id)) {
            startSpotifyMirrorLocked(api, session.id)
        }
        _state.value = DesktopJamStateMapper.mapSpotifySnapshot(
            session = session,
            inviteUrl = inviteUrl,
            mirroring = clusterObserver != null,
            canHostSpotify = canHostSpotify,
            syncStatus = synchronizer.status.value,
        )
    }

    private fun dispatchGuestCommand(msg: JamWireMessage) {
        scope.launch {
            DesktopJamStateMapper.executeGuestCommand(msg, playbackBridge, logger, TAG)
        }
    }

    private suspend fun teardownAllSessionsLocked(leaveSpotify: Boolean) {
        teardownReveraRoomLocked()
        stopMirroringLocked()
        if (leaveSpotify) {
            val api = auth.spotifyApi.value
            if (api?.jam?.session?.value != null) {
                runSpotifyJamSafely("leave Spotify Jam") { api.jam.leave() }
            }
            inviteCache.clear()
        }
    }

    private fun teardownReveraRoomLocked() {
        hostBroadcastPipeline?.close()
        hostBroadcastPipeline = null
        roomClientCollectJob?.cancel()
        roomClientCollectJob = null
        roomClient?.close()
        roomClient = null
        roomServer?.close()
        roomServer = null
        synchronizer.stop()
        hostBroadcastTracker.reset()
    }

    private inline fun runSpotifyJamSafely(label: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Failed to $label: ${e.message}")
        }
    }

    private fun stopMirroringLocked() {
        clusterCollectJob?.cancel()
        clusterCollectJob = null
        clusterObserver?.close()
        clusterObserver = null
        mirroringSessionId = null
        synchronizer.stop()
    }

    companion object {
        private const val TAG = "DesktopJamController"
    }
}
