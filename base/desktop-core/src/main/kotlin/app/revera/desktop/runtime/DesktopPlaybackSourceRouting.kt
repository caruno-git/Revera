/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ItemKind
import app.myspoti.api.Player
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Uri
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.DesktopLosslessAudioResolver
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import app.revera.desktop.host.DesktopSpotifyTvPlayer
import app.revera.desktop.host.SpotifyTvDrmError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

private val EMPTY_DRM_ERRORS: SharedFlow<SpotifyTvDrmError> = MutableSharedFlow<SpotifyTvDrmError>().asSharedFlow()

internal interface RemoteSpotifyTvTransport {
    val isReady: Boolean
    val isStartingOrDownloading: Boolean
    val player: StateFlow<Player?>
    fun isPlayerReady(player: Player): StateFlow<Boolean>
    fun isPlayerStalled(player: Player): StateFlow<Boolean>
    fun drmErrors(player: Player): SharedFlow<SpotifyTvDrmError> = EMPTY_DRM_ERRORS
    suspend fun awaitReady(timeoutMs: Long): Boolean
    suspend fun refreshState(player: Player)
    suspend fun resetContentCache(player: Player): Boolean = false
    suspend fun setAdMuted(muted: Boolean)
    suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean)
}

internal class HostRemoteSpotifyTvTransport(
    private val host: DesktopSlimChromiumAudioHost,
) : RemoteSpotifyTvTransport {
    private val alwaysReady = MutableStateFlow(true)
    private val neverStalled = MutableStateFlow(false)

    override val isReady: Boolean get() = host.isReady
    override val isStartingOrDownloading: Boolean
        get() = host.status.value.let { it.starting || it.downloadingRuntime }
    override val player: StateFlow<Player?> get() = host.tvPlayer
    override fun isPlayerReady(player: Player): StateFlow<Boolean> =
        (player as? DesktopSpotifyTvPlayer)?.ready ?: alwaysReady
    override fun isPlayerStalled(player: Player): StateFlow<Boolean> =
        (player as? DesktopSpotifyTvPlayer)?.stalled ?: neverStalled
    override fun drmErrors(player: Player): SharedFlow<SpotifyTvDrmError> =
        (player as? DesktopSpotifyTvPlayer)?.drmErrors ?: EMPTY_DRM_ERRORS
    override suspend fun awaitReady(timeoutMs: Long): Boolean = host.awaitReady(timeoutMs)
    override suspend fun refreshState(player: Player) {
        (player as? DesktopSpotifyTvPlayer)?.refreshState()
    }
    override suspend fun resetContentCache(player: Player): Boolean =
        (player as? DesktopSpotifyTvPlayer)?.resetContentCache() ?: false
    override suspend fun setAdMuted(muted: Boolean) = host.setAdMuted(muted)
    override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) =
        host.setPlaybackRate(speed, preservesPitch)
}

/**
 * Coordinates explicit per-track source switching (Spotify TV, Auto, Extensions, Built-in
 * resolvers) without clobbering active playback if an explicit source has no match.
 */
internal suspend fun executePlayWithSource(
    track: DesktopAudioTrack,
    sourceExtensionId: String?,
    currentPlayback: DesktopPlaybackState,
    settingsStore: DesktopSettingsStore,
    extensions: DesktopExtensionHost,
    audioEngine: DesktopAudioEngine,
    builtinAudioResolver: DesktopBuiltinAudioResolver?,
    slimChromiumHost: DesktopSlimChromiumAudioHost?,
    slimBridge: DesktopSlimChromiumPlaybackBridge,
    resolveStream: suspend (DesktopAudioTrack, Boolean) -> DesktopAudioTrack,
    onExplicitTrackStarting: (DesktopAudioTrack) -> Unit,
    commandGen: Long = 0L,
    isCurrentCommand: () -> Boolean = { true },
) {
    val resumePos = if (currentPlayback.currentTrack?.id == track.id) {
        currentPlayback.positionMs.coerceAtLeast(0L)
    } else {
        0L
    }
    val normalizedSourceId = sourceExtensionId?.takeIf { it.isNotBlank() }

    if (normalizedSourceId == DesktopSlimChromiumAudioHost.PROVIDER_ID) {
        playWithSpotifyTvSource(
            track = track,
            resumePos = resumePos,
            currentTrackUri = currentPlayback.currentTrack?.uri,
            settingsStore = settingsStore,
            slimChromiumHost = slimChromiumHost,
            slimBridge = slimBridge,
            commandGen = commandGen,
            isCurrentCommand = isCurrentCommand,
        )
        if (isCurrentCommand()) onExplicitTrackStarting(track)
        return
    }

    if (normalizedSourceId == null) {
        settingsStore.update { current ->
            current.copy(perTrackSourceOverrides = current.perTrackSourceOverrides - track.id)
        }
        val clearedTrack = track.copy(sourceExtensionId = null)
        if (isCurrentCommand() && slimBridge.shouldRouteTrack(clearedTrack) &&
            slimBridge.tryPlay(
                uri = track.uri,
                startTrackUri = null,
                order = null,
                positionMs = resumePos,
                seedTracks = listOf(clearedTrack),
                resetAutoplayContext = currentPlayback.currentTrack?.uri != track.uri,
                commandGen = commandGen,
                isCurrentCommand = isCurrentCommand,
            )
        ) {
            if (isCurrentCommand()) onExplicitTrackStarting(clearedTrack)
            return
        }
        if (!isCurrentCommand()) return
    }

    val overridden = track.copy(
        sourceExtensionId = normalizedSourceId,
        streamUrl = null,
        streamHeaders = emptyMap(),
        dashManifest = null,
        mimeType = null,
        codec = null,
        sampleRateHz = null,
        bitDepth = null,
        bitrateKbps = null,
    )
    val trackToPlay = if (normalizedSourceId != null && builtinAudioResolver != null) {
        val resolved = resolveStream(overridden, false)
        if (!isCurrentCommand()) return
        val hasMedia = !resolved.localPath.isNullOrBlank() ||
            !resolved.streamUrl.isNullOrBlank() ||
            !resolved.dashManifest.isNullOrBlank()
        if (!hasMedia) {
            throw IllegalStateException(
                "Track is not available on ${formatDesktopAudioSourceLabel(normalizedSourceId, extensions)}",
            )
        }
        resolved
    } else {
        overridden
    }

    if (!isCurrentCommand()) return
    slimBridge.deactivateAndPause(force = true)
    if (!isCurrentCommand()) return
    settingsStore.update { current ->
        val updated = if (normalizedSourceId == null) {
            current.perTrackSourceOverrides - track.id
        } else {
            current.perTrackSourceOverrides + (track.id to normalizedSourceId)
        }
        current.copy(perTrackSourceOverrides = updated)
    }
    if (!isCurrentCommand()) return
    onExplicitTrackStarting(trackToPlay)
    audioEngine.playTrack(trackToPlay, positionMs = resumePos)
}

internal fun seedSpotifyTvContextAsync(
    scope: CoroutineScope,
    library: DesktopLibraryStore,
    autoplaySession: DesktopAutoplaySessionState?,
    logger: DesktopLogger,
    uri: Uri,
    startTrackUri: Uri?,
    activeContextProvider: () -> String?,
) {
    if (autoplaySession == null) return
    scope.launch {
        try {
            val tracks = library.loadContext(uri).tracks
            if (tracks.isEmpty() || activeContextProvider() != uri) return@launch
            val startIndex = startTrackUri?.let { target ->
                tracks.indexOfFirst { it.uri == target }
            }?.takeIf { it >= 0 } ?: 0
            autoplaySession.mergeContextAnchorsIfActive(uri, tracks, startIndex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("DesktopPlayback", "Async Spotify TV anchor warm skipped for $uri: ${e.message}")
        }
    }
}

internal suspend fun playWithSpotifyTvSource(
    track: DesktopAudioTrack,
    resumePos: Long,
    currentTrackUri: String?,
    settingsStore: DesktopSettingsStore,
    slimChromiumHost: DesktopSlimChromiumAudioHost?,
    slimBridge: DesktopSlimChromiumPlaybackBridge,
    commandGen: Long = 0L,
    isCurrentCommand: () -> Boolean = { true },
) {
    if (!track.uri.startsWith("spotify:")) {
        throw IllegalStateException("Spotify TV only supports Spotify tracks")
    }
    if (!settingsStore.current().slimChromiumSpotifyAudio) {
        settingsStore.update { it.copy(slimChromiumSpotifyAudio = true) }
    }
    slimChromiumHost?.awaitReady(timeoutMs = 20_000L)
    if (!isCurrentCommand()) return
    val played = slimBridge.tryPlay(
        uri = track.uri,
        startTrackUri = null,
        order = null,
        positionMs = resumePos,
        waitTimeoutMs = 20_000L,
        seedTracks = listOf(track),
        resetAutoplayContext = currentTrackUri != track.uri,
        commandGen = commandGen,
        isCurrentCommand = isCurrentCommand,
    )
    if (!isCurrentCommand()) return
    if (!played) {
        val st = slimChromiumHost?.status?.value
        val reason = st?.lastError?.takeIf { it.isNotBlank() }
            ?: if (st?.pairingRequired == true) {
                "Pair Spotify TV at spotify.com/pair first"
            } else {
                "Spotify TV audio engine is not ready yet"
            }
        throw IllegalStateException(reason)
    }
    settingsStore.update { current ->
        current.copy(
            perTrackSourceOverrides = current.perTrackSourceOverrides + (track.id to DesktopSlimChromiumAudioHost.PROVIDER_ID),
        )
    }
}

internal fun createSpotifyTvAutoplayDriver(
    scope: CoroutineScope,
    settingsStore: DesktopSettingsStore,
    autoplaySession: DesktopAutoplaySessionState?,
    autoplayRecommender: DesktopAutoplayRecommender?,
    recommendOverride: SpotifyTvRecommendFn?,
    logger: DesktopLogger,
    activeProvider: () -> Boolean,
    autoplaySuppressedProvider: () -> Boolean,
): DesktopSpotifyTvAutoplayDriver? = autoplaySession?.let { session ->
    val recommendFn: SpotifyTvRecommendFn = recommendOverride
        ?: autoplayRecommender?.let { recommender ->
            { seedTrack, ctxUri, state, queueTail, limit ->
                recommender.recommendBatch(
                    seedTrack = seedTrack,
                    contextUri = ctxUri,
                    sessionState = state,
                    queueTail = queueTail,
                    limit = limit,
                    requireSpotifyUris = true,
                )
            }
        }
        ?: return@let null
    DesktopSpotifyTvAutoplayDriver(
        scope = scope,
        settingsStore = settingsStore,
        sessionState = session,
        logger = logger,
        activeProvider = activeProvider,
        recommendTracks = recommendFn,
        autoplaySuppressedProvider = autoplaySuppressedProvider,
    )
}

internal fun computeSpotifyTvEffectiveRate(
    dsp: DesktopDspConfig,
    syncMultiplier: Float,
    epsilon: Float,
): Pair<Float, Boolean> {
    val effectiveSpeed = (dsp.speed * syncMultiplier).coerceIn(0.5f, 2.0f)
    val preservesPitch = if (kotlin.math.abs(syncMultiplier - 1.0f) >= epsilon) true else !dsp.linkPitchToSpeed
    return effectiveSpeed to preservesPitch
}

internal fun resolveNextSpotifyTvTrackFromOrder(order: List<Uri>?, currentTrackUri: Uri?): Uri? {
    val list = order ?: return null
    if (list.size <= 1) return null
    val cur = currentTrackUri ?: return list.firstOrNull()
    val idx = list.indexOf(cur)
    return if (idx in 0 until list.lastIndex) list[idx + 1] else list.firstOrNull()
}

internal fun buildSpotifyTvPlaybackState(
    remote: PlayerState,
    effectiveQueue: Queue?,
    cur: DesktopPlaybackState,
    dsp: DesktopDspConfig,
    seedTracks: List<DesktopAudioTrack> = emptyList(),
): DesktopPlaybackState {
    val spd = dsp.speed.coerceIn(0.5f, 2.0f)
    val knownByUri = HashMap<String, DesktopAudioTrack>(seedTracks.size + cur.queue.size + 1)
    for (t in seedTracks) {
        if (t.title.isNotBlank() && t.title != "Unknown Track") knownByUri[t.uri] = t
    }
    for (t in cur.queue) {
        if (t.title.isNotBlank() && t.title != "Unknown Track" && !knownByUri.containsKey(t.uri)) {
            knownByUri[t.uri] = t
        }
    }
    cur.currentTrack?.takeIf { it.title.isNotBlank() && it.title != "Unknown Track" }?.let {
        knownByUri.putIfAbsent(it.uri, it)
    }
    fun enrichIfPlaceholder(track: DesktopAudioTrack): DesktopAudioTrack {
        val missingMeta = (track.title.isBlank() || track.title == "Unknown Track") && track.artist.isBlank()
        if (!missingMeta) return track
        val known = knownByUri[track.uri] ?: return track
        return track.copy(
            title = known.title,
            artist = known.artist,
            artists = known.artists,
            primaryArtistUri = track.primaryArtistUri ?: known.primaryArtistUri,
            album = track.album.ifBlank { known.album },
            albumUri = track.albumUri ?: known.albumUri,
            durationMs = if (track.durationMs > 0L) track.durationMs else known.durationMs,
            coverUrl = track.coverUrl ?: known.coverUrl,
        )
    }
    val base = mapRemoteSpotifyPlaybackState(remote, cur.volume, cur.muted)
    val stampedTrack = base.currentTrack?.copy(
        sourceExtensionId = DesktopSlimChromiumAudioHost.PROVIDER_ID,
        codec = "AAC",
        bitrateKbps = 128,
    )?.let(::enrichIfPlaceholder)
    val queueCurrent = effectiveQueue?.current ?: remote.item
    val nextItems = effectiveQueue?.nextUp ?: listOfNotNull(remote.next)
    val mappedQueue = (listOfNotNull(queueCurrent) + nextItems).map {
        enrichIfPlaceholder(it.toRemoteSpotifyAudioTrack(DesktopSlimChromiumAudioHost.PROVIDER_ID, "AAC", 128))
    }
    return base.copy(
        currentTrack = stampedTrack,
        queue = mappedQueue,
        queueIndex = if (queueCurrent != null && mappedQueue.isNotEmpty()) 0 else -1,
        stats = base.stats.copy(
            sourceLabel = "Spotify TV (128k AAC)",
            codec = "AAC",
            bitrateKbps = 128,
            decoderBackend = "Built-in Spotify TV",
            speedFactor = spd,
            pitchFactor = if (dsp.linkPitchToSpeed) spd else 1.0f,
        ),
    )
}

internal suspend fun playRecoveredSpotifyTvTrack(
    player: Player,
    recoveryCtx: Uri?,
    nextTrack: Uri?,
    lastMusicOrder: List<Uri>?,
) {
    when {
        recoveryCtx != null && !recoveryCtx.startsWith("spotify:track:") && nextTrack != null ->
            player.play(recoveryCtx, trackUri = nextTrack)
        nextTrack != null ->
            player.play(nextTrack, trackUri = nextTrack, order = lastMusicOrder)
        recoveryCtx != null ->
            player.play(recoveryCtx)
        else -> player.next()
    }
}

internal fun resolveSpotifyTvFallbackTrack(
    cur: DesktopPlaybackState,
    player: Player,
    preferredUri: String?,
    lastMusicTrackUri: Uri?,
    seedTracks: List<DesktopAudioTrack>,
): DesktopAudioTrack? {
    val targetUri = preferredUri?.takeIf { it.isNotBlank() && !it.startsWith("spotify:ad:") }
        ?: cur.currentTrack?.uri?.takeIf { !it.startsWith("spotify:ad:") }
        ?: player.state.value?.item?.uri?.takeIf { !it.startsWith("spotify:ad:") }
        ?: lastMusicTrackUri
    val fromSeed = targetUri?.let { uri -> seedTracks.firstOrNull { it.uri == uri } }
    if (fromSeed != null) return fromSeed
    cur.currentTrack?.takeIf { targetUri == null || it.uri == targetUri }?.let { return it }
    player.state.value?.item
        ?.takeIf { it.kind != ItemKind.AD && (targetUri == null || it.uri == targetUri) }
        ?.let { return it.toRemoteSpotifyAudioTrack(DesktopSlimChromiumAudioHost.PROVIDER_ID, "AAC", 128) }
    return seedTracks.firstOrNull()
}

internal fun resolveSpotifyTvFallbackPositionMs(
    reportedPosMs: Long,
    cur: DesktopPlaybackState,
    fallbackTrack: DesktopAudioTrack,
): Long {
    val raw = when {
        reportedPosMs > 0L -> reportedPosMs
        cur.currentTrack?.uri == fallbackTrack.uri && cur.positionMs > 0L -> cur.positionMs
        else -> 0L
    }
    val dur = fallbackTrack.durationMs.takeIf { it > 0L } ?: cur.durationMs
    return if (dur > 0L) raw.coerceIn(0L, (dur - 1_000L).coerceAtLeast(0L)) else raw.coerceAtLeast(0L)
}

internal fun resolveSpotifyTvUpcomingQueue(
    cur: DesktopPlaybackState,
    player: Player,
    fallbackTrack: DesktopAudioTrack,
    seedTracks: List<DesktopAudioTrack>,
): List<DesktopAudioTrack> {
    val seedByUri = seedTracks.associateBy { it.uri }
    val out = ArrayList<DesktopAudioTrack>()
    val seen = HashSet<String>()
    seen.add(fallbackTrack.uri)

    fun addCandidate(track: DesktopAudioTrack) {
        if (track.uri.startsWith("spotify:ad:")) return
        if (!seen.add(track.uri)) return
        out += seedByUri[track.uri] ?: track
    }

    val remoteAfter = if (cur.queueIndex in cur.queue.indices) cur.queue.drop(cur.queueIndex + 1) else emptyList()
    for (t in remoteAfter) addCandidate(t)
    for (np in player.queue.value?.nextUp.orEmpty()) {
        addCandidate(np.toRemoteSpotifyAudioTrack(DesktopSlimChromiumAudioHost.PROVIDER_ID, "AAC", 128))
    }
    val seedIdx = seedTracks.indexOfFirst { it.uri == fallbackTrack.uri }
    if (seedIdx >= 0) {
        for (i in (seedIdx + 1) until seedTracks.size) addCandidate(seedTracks[i])
    } else if (out.isEmpty()) {
        for (t in seedTracks) addCandidate(t)
    }
    return out
}

internal fun computeNextWidevineCooldownMs(baseCooldownMs: Long, streak: Int, maxCooldownMs: Long): Long {
    val multiplier = when (streak.coerceAtMost(3)) {
        1 -> 1L
        2 -> 3L
        else -> 6L
    }
    return (baseCooldownMs * multiplier).coerceAtMost(maxCooldownMs)
}

internal fun resolveDrmFallbackResumePosMs(
    err: SpotifyTvDrmError,
    cur: DesktopPlaybackState,
    fallbackTrack: DesktopAudioTrack,
    earlyResetThresholdMs: Long = 2_500L,
): Long {
    val raw = resolveSpotifyTvFallbackPositionMs(err.positionMs, cur, fallbackTrack)
    val earlyLicense = err.reason.contains("license_") || err.reason == "eme_key_timeout"
    return if (earlyLicense && raw < earlyResetThresholdMs) 0L else raw
}

internal fun orderContextTracks(tracks: List<DesktopAudioTrack>, order: List<Uri>?): List<DesktopAudioTrack> {
    if (tracks.isEmpty() || order.isNullOrEmpty()) return tracks
    val byUri = tracks.associateBy { it.uri }
    return order.mapNotNull { byUri[it] }.ifEmpty { tracks }
}

internal fun buildOptimisticBufferingState(
    current: DesktopPlaybackState,
    track: DesktopAudioTrack?,
    queue: List<DesktopAudioTrack> = emptyList(),
    startIndex: Int = -1,
): DesktopPlaybackState {
    if (track == null) {
        return current.copy(isPlaying = false, isBuffering = true, error = null)
    }
    val nextQueue = if (queue.isNotEmpty()) queue else listOf(track)
    val safeIndex = if (startIndex in nextQueue.indices) startIndex else 0
    return current.copy(
        currentTrack = track,
        isPlaying = false,
        isBuffering = true,
        positionMs = 0L,
        durationMs = track.durationMs.coerceAtLeast(0L),
        queue = nextQueue,
        queueIndex = safeIndex,
        error = null,
    )
}

internal fun buildPlaybackErrorState(current: DesktopPlaybackState, message: String): DesktopPlaybackState =
    current.copy(isPlaying = false, isBuffering = false, error = message.ifBlank { "Playback failed" })

internal suspend fun loadContextWithError(
    library: DesktopLibraryStore,
    uri: Uri,
): Pair<List<DesktopAudioTrack>, String?> = try {
    val page = library.loadContext(uri)
    page.tracks to page.error?.takeIf { it.isNotBlank() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    emptyList<DesktopAudioTrack>() to (e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
}

internal suspend fun silenceRemoteSpotifyTvPlayer(player: Player) {
    if (player is DesktopSpotifyTvPlayer) {
        runCatching { player.abortOnDrmError() }
    }
    runCatching { player.pause() }
}

internal fun buildCleanNativeFallbackQueue(
    track: DesktopAudioTrack,
    upcomingQueue: List<DesktopAudioTrack>,
    enrichTrack: (DesktopAudioTrack) -> DesktopAudioTrack,
): List<DesktopAudioTrack> {
    fun cleanTrack(item: DesktopAudioTrack): DesktopAudioTrack = enrichTrack(
        item.copy(
            sourceExtensionId = null,
            streamUrl = null,
            streamHeaders = emptyMap(),
            dashManifest = null,
            mimeType = null,
            codec = null,
            bitrateKbps = null,
        ),
    )
    val cleanCurrent = cleanTrack(track)
    val cleanUpcoming = upcomingQueue
        .filter { it.uri != cleanCurrent.uri && !it.uri.startsWith("spotify:ad:") }
        .map(::cleanTrack)
    return listOf(cleanCurrent) + cleanUpcoming
}

internal fun formatDesktopAudioSourceLabel(sourceId: String, extensions: DesktopExtensionHost): String = when (sourceId) {
    DesktopLibrespotService.PROVIDER_ID -> "Spotify Direct"
    DesktopSlimChromiumAudioHost.PROVIDER_ID -> "Spotify TV"
    DesktopLosslessAudioResolver.PROVIDER_ID -> "Hi-Fi Lossless"
    DesktopSoundCloudAudioFallback.PROVIDER_ID -> "SoundCloud"
    DesktopBuiltinAudioResolver.PROVIDER_ID -> "YouTube Music"
    else -> extensions.extensions.value.firstOrNull { it.id == sourceId }?.name?.ifBlank { sourceId } ?: sourceId
}
