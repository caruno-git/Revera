/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.NowPlaying
import app.myspoti.api.sync.ListenSync
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.QueueTake
import app.myspoti.api.sync.SyncTrack
import app.myspoti.api.sync.TrackIdResolver
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.sync.SpotifyApiPage
import app.myspoti.spotify.sync.SpotifyListenSync
import app.myspoti.spotify.sync.SpotifySyncRules
import app.myspoti.spotify.sync.SyncPage
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DesktopListenSyncBridge private constructor(
    scope: CoroutineScope,
    private val logger: DesktopLogger,
    val licenceGuard: DesktopLicenceStormGuard,
    private val clock: () -> Long,
    syncDispatcher: CoroutineDispatcher?,
    private val spotifyTvMirrorFlow: StateFlow<SpotifyTvMirrorTransport?>?,
) : Closeable {
    constructor(
        scope: CoroutineScope,
        logger: DesktopLogger,
        licenceGuard: DesktopLicenceStormGuard = DesktopLicenceStormGuard(),
        clock: () -> Long = System::currentTimeMillis,
        syncDispatcher: CoroutineDispatcher? = null,
        slimChromiumHost: DesktopSlimChromiumAudioHost? = null,
    ) : this(
        scope = scope,
        logger = logger,
        licenceGuard = licenceGuard,
        clock = clock,
        syncDispatcher = syncDispatcher,
        spotifyTvMirrorFlow = slimChromiumHost?.tvPlayer?.let { tvFlow ->
            tvFlow.map { player -> player?.let(::DesktopSpotifyTvPlayerMirrorTransport) }
                .stateIn(scope, SharingStarted.Eagerly, tvFlow.value?.let(::DesktopSpotifyTvPlayerMirrorTransport))
        },
    )
    private sealed interface BoundProvider {
        data object None : BoundProvider
        data class Spotify(val api: SpotifyApi) : BoundProvider
        data class YouTubeMusic(val account: YtmAccount) : BoundProvider
    }

    private val ownedDispatcher: ExecutorCoroutineDispatcher? =
        if (syncDispatcher == null) {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "revera-listen-sync").apply { isDaemon = true }
            }.asCoroutineDispatcher()
        } else {
            null
        }

    private val dispatcher: CoroutineDispatcher = syncDispatcher ?: requireNotNull(ownedDispatcher)
    private val bridgeJob = SupervisorJob(scope.coroutineContext[Job])
    private val bridgeScope = CoroutineScope(bridgeJob + dispatcher)

    private val stateLock = Any()
    private val closed = AtomicBoolean(false)

    private var boundProvider: BoundProvider = BoundProvider.None
    private var attachedHost: ListenSyncHost? = null
    private var attachedResolver: TrackIdResolver = TrackIdResolver.KnownIds
    @Volatile
    private var enabledSetting = true

    private var bindingJob: Job? = null
    private var holdTickerJob: Job? = null
    @Volatile
    private var activeSync: ListenSync? = null

    private val _status = MutableStateFlow(DesktopListenSyncSnapshot())
    val status: StateFlow<DesktopListenSyncSnapshot> = _status.asStateFlow()

    fun attachHost(
        host: ListenSyncHost,
        resolver: TrackIdResolver = TrackIdResolver.KnownIds,
    ) {
        if (closed.get()) return
        synchronized(stateLock) {
            attachedHost = host
            attachedResolver = resolver
            rebuildBindingLocked("host attached")
        }
    }

    fun detachHost() {
        synchronized(stateLock) {
            attachedHost = null
            rebuildBindingLocked("host detached")
        }
    }

    fun bindSpotify(api: SpotifyApi) {
        if (closed.get()) return
        synchronized(stateLock) {
            boundProvider = BoundProvider.Spotify(api)
            rebuildBindingLocked("switched to Spotify")
        }
    }

    fun bindYouTubeMusic(account: YtmAccount) {
        if (closed.get()) return
        synchronized(stateLock) {
            boundProvider = BoundProvider.YouTubeMusic(account)
            rebuildBindingLocked("switched to YouTube Music")
        }
    }

    fun unbind(reason: String = "account disconnected") {
        synchronized(stateLock) {
            boundProvider = BoundProvider.None
            teardownBindingLocked(reason)
            publishSnapshotLocked()
        }
    }

    fun setEnabled(enabled: Boolean) {
        enabledSetting = enabled
        val sync = activeSync
        if (sync != null) {
            bridgeScope.launch {
                sync.refresh()
                publishSnapshot()
            }
        } else {
            publishSnapshot()
        }
    }

    fun onLocal(now: LocalNow) {
        val sync = activeSync ?: return
        bridgeScope.launch {
            if (licenceGuard.isLicenceLimited(clock())) {
                if (sync.running) {
                    sync.stop("Widevine licence cooldown", pauseRemote = true)
                    publishSnapshot()
                }
                return@launch
            }
            sync.onLocal(now)
            publishSnapshot()
        }
    }

    fun onLocalRepeat() {
        val sync = activeSync ?: return
        bridgeScope.launch {
            sync.onLocalRepeat()
            publishSnapshot()
        }
    }

    fun onLocalQueueChanged(queued: List<SyncTrack>) {
        val sync = activeSync ?: return
        bridgeScope.launch {
            sync.localQueueChanged(queued)
        }
    }

    fun adoptRemoteQueue(localNext: List<SyncTrack>): List<QueueTake> =
        activeSync?.adoptRemoteQueue(localNext).orEmpty()

    fun remoteQueueTaken(taken: List<SyncTrack>) {
        val sync = activeSync ?: return
        bridgeScope.launch {
            sync.remoteQueueTaken(taken)
        }
    }

    fun leaving(device: String) {
        val sync = activeSync ?: return
        bridgeScope.launch {
            sync.leaving(device)
            publishSnapshot()
        }
    }

    fun stopSync(reason: String, pauseRemote: Boolean = true) {
        val sync = activeSync ?: return
        bridgeScope.launch {
            sync.stop(reason, pauseRemote)
            publishSnapshot()
        }
    }

    suspend fun stopSyncAndAwait(reason: String, pauseRemote: Boolean = true) {
        val sync = activeSync ?: return
        withTimeoutOrNull(2_000L) {
            withContext(dispatcher) {
                sync.stop(reason, pauseRemote)
                sync.awaitEnded()
                publishSnapshot()
            }
        }
    }

    fun refresh() {
        val sync = activeSync
        if (sync != null) {
            bridgeScope.launch {
                sync.refresh()
                publishSnapshot()
            }
        } else {
            publishSnapshot()
        }
    }

    fun recordLicenceFailure(httpStatus: Int, detail: String? = null) {
        val decision = licenceGuard.recordHttpStatus(httpStatus, detail, clock())
        if (decision != null) {
            logger.warn(
                TAG,
                "Licence HTTP $httpStatus: backing off ${decision.delayMs} ms " +
                    "(failures=${decision.failureCount}, storm=${decision.stormActive})",
            )
            ensureHoldTicker()
        }
        publishSnapshot()
    }

    fun currentSync(): ListenSync? = activeSync

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(stateLock) {
            teardownBindingLocked("bridge closed")
            boundProvider = BoundProvider.None
            attachedHost = null
            holdTickerJob?.cancel()
            holdTickerJob = null
        }
        bridgeJob.cancel()
        ownedDispatcher?.close()
    }

    private fun rebuildBindingLocked(reason: String) {
        teardownBindingLocked(reason)
        if (closed.get()) {
            publishSnapshotLocked()
            return
        }
        when (val provider = boundProvider) {
            BoundProvider.None -> {
                publishSnapshotLocked()
                return
            }
            is BoundProvider.Spotify -> {
                val childJob = SupervisorJob(bridgeJob)
                val childScope = CoroutineScope(childJob + dispatcher)
                bindingJob = childJob
                setupSpotifyBindingLocked(provider.api, attachedHost, attachedResolver, childScope)
            }
            is BoundProvider.YouTubeMusic -> {
                val childJob = SupervisorJob(bridgeJob)
                val childScope = CoroutineScope(childJob + dispatcher)
                bindingJob = childJob
                setupYtmBindingLocked(provider.account, attachedHost, attachedResolver, childScope)
            }
        }
        publishSnapshotLocked()
    }

    private fun setupSpotifyBindingLocked(
        api: SpotifyApi,
        host: ListenSyncHost?,
        resolver: TrackIdResolver,
        childScope: CoroutineScope,
    ) {
        childScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                api.bridge.events.collect { (type, payload) ->
                    if (type != "licence") return@collect
                    val obj = payload as? JsonObject ?: return@collect
                    val statusCode = (obj["status"] as? JsonPrimitive)?.intOrNull ?: 0
                    if (statusCode >= 400) {
                        recordLicenceFailure(statusCode)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Spotify licence monitor stopped: ${e.message}", e)
            }
        }

        if (host == null) return
        val adapter = BridgeHostAdapter(host)
        val useTvMirror = spotifyTvMirrorFlow != null
        val page: SyncPage = if (useTvMirror) {
            DesktopSpotifyTvSyncPage(
                transportFlow = spotifyTvMirrorFlow,
                scope = childScope,
                licenceLimited = { licenceGuard.isLicenceLimited(clock()) },
                licenceRefused = { windowMs -> licenceGuard.licenceRefusedWithin(windowMs, clock()) },
                canMirror = { !adapter.engineIntended && adapter.localActive && !licenceGuard.isLicenceLimited(clock()) },
                onDrmError = { err -> recordLicenceFailure(err.status, err.reason) },
            )
        } else {
            SpotifyApiPage(
                api = { api },
                licenceLimited = { licenceGuard.isLicenceLimited(clock()) },
                licenceRefused = { windowMs -> licenceGuard.licenceRefusedWithin(windowMs, clock()) },
            )
        }
        val sync = SpotifyListenSync(
            page = page,
            host = adapter,
            scope = childScope,
            clock = clock,
            resolver = resolver,
        )
        activeSync = sync
        childScope.launch {
            sync.attach()
            publishSnapshot()
        }

        val stateSource = if (useTvMirror) page.state else api.player.pageState
        childScope.launch {
            var lastPlaying = false
            var lastUri: String? = null
            try {
                stateSource.collect { playerState ->
                    if (playerState != null && !playerState.isBuffering) {
                        val playing = !playerState.isPaused
                        val uri = playerState.item?.uri
                        val moved = playing && (!lastPlaying || lastUri != uri)
                        lastPlaying = playing
                        lastUri = uri
                        if (adapter.localActive) {
                            if (sync.running) {
                                sync.onProviderState(playerState)
                            }
                        } else if (!useTvMirror && (moved || sync.waitsBack)) {
                            sync.onProviderPlayback(playerState, moved, adapter.engineIntended)
                        }
                    }
                    publishSnapshot()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Spotify state bridge stopped: ${e.message}", e)
            }
        }
    }

    private fun setupYtmBindingLocked(
        account: YtmAccount,
        host: ListenSyncHost?,
        resolver: TrackIdResolver,
        childScope: CoroutineScope,
    ) {
        if (host == null) return
        val adapter = BridgeHostAdapter(host)
        val sync = account.listenSync(
            syncHost = adapter,
            scope = childScope,
            clock = clock,
            resolver = resolver,
        )
        activeSync = sync
        childScope.launch {
            sync.attach()
            publishSnapshot()
        }
        childScope.launch {
            try {
                account.page.state.collect {
                    publishSnapshot()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "YouTube Music state bridge stopped: ${e.message}", e)
            }
        }
    }

    private fun teardownBindingLocked(reason: String) {
        val previous = activeSync
        activeSync = null
        val previousJob = bindingJob
        bindingJob = null
        if (previous != null) {
            previous.stop(reason, pauseRemote = false)
        }
        previousJob?.cancel()
    }

    private fun ensureHoldTicker() {
        synchronized(stateLock) {
            if (closed.get() || holdTickerJob?.isActive == true) return
            holdTickerJob = bridgeScope.launch {
                while (licenceGuard.holdRemainingMs(clock()) > 0L) {
                    delay(HOLD_TICK_MS)
                    publishSnapshot()
                }
                publishSnapshot()
            }
        }
    }

    private fun publishSnapshot() {
        synchronized(stateLock) {
            publishSnapshotLocked()
        }
    }

    private fun publishSnapshotLocked() {
        val now = clock()
        val guardSnap = licenceGuard.snapshot(now)
        val syncStatus = activeSync?.status()
        val providerName = syncStatus?.provider ?: when (boundProvider) {
            is BoundProvider.Spotify -> SpotifySyncRules.PROVIDER
            is BoundProvider.YouTubeMusic -> Ytm.PROVIDER
            BoundProvider.None -> ""
        }
        val effectiveEnabled = syncStatus?.on ?: (enabledSetting && (attachedHost?.enabled ?: true))
        val syncNote = syncStatus?.note?.takeIf { it.isNotBlank() }
        val note = when {
            guardSnap.stormActive && guardSnap.holdRemainingMs > 0L -> {
                val secs = ((guardSnap.holdRemainingMs + 999L) / 1_000L).coerceAtLeast(1L)
                "Licence backoff active (${secs}s)"
            }
            syncNote != null -> syncNote
            boundProvider !is BoundProvider.None && attachedHost == null -> "Waiting for local playback"
            else -> null
        }
        _status.value = DesktopListenSyncSnapshot(
            enabled = effectiveEnabled,
            running = syncStatus?.running ?: false,
            provider = providerName,
            activeUri = syncStatus?.uri,
            note = note,
            licenceGuard = guardSnap,
        )
    }

    private inner class BridgeHostAdapter(
        private val delegate: ListenSyncHost,
    ) : ListenSyncHost {
        override fun local(): LocalNow? = delegate.local()

        override fun queued(): List<SyncTrack> = delegate.queued()

        override val localActive: Boolean
            get() = delegate.localActive

        override val routing: Boolean
            get() = delegate.routing

        override val enabled: Boolean
            get() = enabledSetting && delegate.enabled

        override val dataSaver: Boolean
            get() = delegate.dataSaver

        override val engineIntended: Boolean
            get() = delegate.engineIntended

        override fun pause() = delegate.pause()

        override fun resume() = delegate.resume()

        override fun seekTo(ms: Long) = delegate.seekTo(ms)

        override fun next() = delegate.next()

        override fun previous() = delegate.previous()

        override fun stop() = delegate.stop()

        override fun playRemotePick(item: NowPlaying, contextUri: String?, positionMs: Long) =
            delegate.playRemotePick(item, contextUri, positionMs)

        override fun playHereAgain() = delegate.playHereAgain()

        override fun syncRunning(on: Boolean) {
            delegate.syncRunning(on)
            publishSnapshot()
        }

        override fun log(line: String) {
            delegate.log(line)
            logger.debug(TAG, line)
        }
    }

    companion object {
        private const val TAG = "ListenSyncBridge"
        private const val HOLD_TICK_MS = 1_000L

        internal fun withMirrorTransport(
            scope: CoroutineScope,
            logger: DesktopLogger,
            mirrorFlow: StateFlow<SpotifyTvMirrorTransport?>,
            licenceGuard: DesktopLicenceStormGuard = DesktopLicenceStormGuard(),
            clock: () -> Long = System::currentTimeMillis,
            syncDispatcher: CoroutineDispatcher? = null,
        ): DesktopListenSyncBridge = DesktopListenSyncBridge(
            scope = scope,
            logger = logger,
            licenceGuard = licenceGuard,
            clock = clock,
            syncDispatcher = syncDispatcher,
            spotifyTvMirrorFlow = mirrorFlow,
        )
    }
}
