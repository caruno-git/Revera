/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.content.Context
import android.widget.Toast
import app.myspoti.api.canonicalUri
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import com.music.spotui.data.DataSaver
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates [SongPlayer.playSong] routing across downloads/mixed queues, network probes,
 * YouTube Music, catalog lookup, audio-source extensions, and Spotify Web / Native playback.
 */
internal class SongPlayerPlayCoordinator(private val core: SongPlayerState) {

    fun playSong(
        song: String,
        context: Context? = null,
        contextUri: String? = null,
        order: List<String>? = null,
        positionMs: Long? = null,
        songs: List<SongsModel>? = null,
        askExtensions: Boolean = true,
        alone: Boolean = false,
        spotifyFirst: Boolean = true,
        skipNetworkWait: Boolean = false,
    ) {
        SongPlayer.ytmBackend.clearPendingSwitches()
        SongPlayer.userActed()
        SongPlayer.skipController.cancelWebAutoplay()
        if (!MixedPlaylistQueue.dispatching && SongPlayer.connectController.activeDevice.value == null) {
            val key = song.removePrefix("catalog:").substringBefore('|')
            val store = OfflineStore
            val savedKey = if (key.startsWith("ytmusic:track:")) {
                OfflineSongKey.ytmKey(key)
            } else {
                core.spotifyTrackIdForPlayback(song).orEmpty()
            }
            val rows = songs ?: store.tracks[savedKey]?.takeIf { store.isDownloaded(savedKey) }?.let { listOf(store.toSong(it)) }
            val picked = rows?.firstOrNull {
                it.url.removePrefix("catalog:").substringBefore('|') == key ||
                    (savedKey.isNotBlank() && OfflineSongKey.of(it) == savedKey)
            }
            if (rows != null && picked != null &&
                (MixedPlaylistQueue.hasDownloads(rows) || (key.startsWith("ytmusic:track:") && askExtensions))
            ) {
                MixedPlaylistQueue.start(
                    rows,
                    picked,
                    SongPlayer.isShuffleOn(),
                    SongPlayer.knownContextName(contextUri.orEmpty()),
                    contextUri.orEmpty(),
                    positionMs ?: 0L,
                )
                return
            }
        }
        if (!skipNetworkWait && SongPlayer.connectController.activeDevice.value == null && NetworkStatus.checking) {
            val keepMixedQueue = MixedPlaylistQueue.dispatching
            core.waitingForNetwork = core.scope.launch {
                val probed = withTimeoutOrNull(650L) { NetworkStatus.awaitOnline() }
                val online = probed ?: NetworkStatus.isOnline(Graph.app)
                core.waitingForNetwork = null
                if (online) {
                    val previousDispatch = MixedPlaylistQueue.dispatching
                    MixedPlaylistQueue.dispatching = keepMixedQueue
                    try {
                        playSong(
                            song,
                            context,
                            contextUri,
                            order,
                            positionMs,
                            songs,
                            askExtensions,
                            alone,
                            spotifyFirst,
                            skipNetworkWait = true,
                        )
                    } finally {
                        MixedPlaylistQueue.dispatching = previousDispatch
                    }
                } else if (keepMixedQueue) {
                    MixedPlaylistQueue.step(forward = true)
                } else {
                    Toast.makeText(Graph.app, R.string.no_internet_connection, Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (SongPlayer.connectController.activeDevice.value == null && !OfflineStore.isOnline(Graph.app)) {
            Toast.makeText(Graph.app, R.string.no_internet_connection, Toast.LENGTH_SHORT).show()
            return
        }
        MixedPlaylistQueue.clear()
        val ytmKey = song.removePrefix(CatalogRuntime.PLAY_PREFIX).substringBefore('|')
        if (ytmKey.startsWith("ytmusic:track:")) {
            SongPlayer.ytmBackend.playYtmTrack(song, ytmKey, contextUri, positionMs, songs, askExtensions)
            return
        }
        if (DataSaver.active) {
            core.main.post { Toast.makeText(Graph.app, R.string.data_saver_blocked, Toast.LENGTH_SHORT).show() }
            return
        }
        YtmWebPlayback.stop()
        if (song.startsWith(CatalogRuntime.PLAY_PREFIX)) {
            SongPlayer.extensionRouter.playCatalogSong(song, context, askExtensions)
            return
        }
        val fallbackCtx = if (alone) null else contextUri ?: SongPlayer.contextRegistry.contextFor(song)
        if (!fallbackCtx.isNullOrBlank() && fallbackCtx != core.currentContextUri) {
            SongPlayer.queueManager.setQueue(SongPlayer.EngineQueue())
        }
        SongPlayer.serviceBridge.setCarFallbackSongs(
            when {
                !alone && !fallbackCtx.isNullOrBlank() && !songs.isNullOrEmpty() -> fallbackCtx to songs
                !alone && !fallbackCtx.isNullOrBlank() && SongPlayer.serviceBridge.carFallbackPair()?.first == fallbackCtx ->
                    SongPlayer.serviceBridge.carFallbackPair()
                else -> null
            },
        )
        val spoken = song.startsWith("episode:") || song.startsWith("chapter:")
        val routedId = if (spoken) null else core.spotifyTrackIdForPlayback(song)
        val isRadioStation = contextUri?.startsWith("spotify:station:") == true
        if (!spoken && !isRadioStation && !MixedPlaylistQueue.dispatching) {
            val anchorCtx = if (alone) null else fallbackCtx
            val keepExistingSession = !askExtensions && songs.isNullOrEmpty() &&
                MobileAutoplay.session.activeContextUri() == anchorCtx?.let(::canonicalUri)
            if (!keepExistingSession) {
                val seedList = songs?.takeIf { it.isNotEmpty() } ?: routedId?.let { id ->
                    listOf(
                        SongsModel(
                            id = MobileAutoplaySpotifySources.stableTrackId(id),
                            title = core.boundState?.title?.value.orEmpty().ifBlank { id },
                            album = "",
                            singer = core.boundState?.singer?.value.orEmpty(),
                            coverUri = "",
                            url = SongPlayerConst.SPOTIFY_TRACK_PREFIX + id,
                            spotifyTrackId = id,
                        ),
                    )
                }.orEmpty()
                if (seedList.isNotEmpty()) {
                    val startIdx = routedId?.let { id -> seedList.indexOfFirst { it.spotifyTrackId == id }.coerceAtLeast(0) } ?: 0
                    MobileAutoplay.onContextStarted(anchorCtx, seedList, startIdx)
                }
            }
        }
        if (SongPlayer.connectController.activeDevice.value == null &&
            askExtensions &&
            routedId != null &&
            AudioRoute.asks(routedId, Extensions.hasAudioSource(routedId))
        ) {
            val ctx = if (alone) "" else (contextUri ?: SongPlayer.contextRegistry.contextFor(song)).orEmpty()
            val shuffle = SongPlayer.isShuffleOn()
            val ctxName = SongPlayer.knownContextName(ctx)
            SongPlayer.extensionRouter.playThroughExtensions(
                trackId = routedId,
                song = songs?.firstOrNull { it.spotifyTrackId == routedId },
                contextName = ctxName,
                fallback = { playSong(song, context, contextUri, order, positionMs, askExtensions = false, alone = alone) },
                songs = songs,
                contextUri = ctx,
                spotifyFirst = spotifyFirst,
            ) { isLatest, shown ->
                ExtensionAudio.route(routedId, songs, ctxName, shuffle, ctx, isLatest, shown, positionMs ?: 0L)
            }
            return
        }
        if (routedId != null && SongPlayer.extensionRouter.refusedWithoutAccountPlayer(
                songs?.firstOrNull { it.spotifyTrackId == routedId }?.title,
                routedId,
            )
        ) {
            return
        }
        if (askExtensions && routedId != null) {
            Extensions.audioSkipped()?.let { AppLog.d("audio: $it, Spotify plays $routedId") }
        }
        SongPlayer.extensionRouter.clearRoutingStateOnly()
        LocalPlayer.stop()
        SongPlayer.skipController.cancelBurst()
        val trackId = if (spoken) song.substringAfter(':') else core.spotifyTrackIdForPlayback(song) ?: return
        val itemUri = if (spoken) "spotify:$song" else SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId
        val ctx = if (alone) null else contextUri ?: SongPlayer.contextRegistry.contextFor(song)
        SongPlayer.spotifyWebBackend.playSpotifyItem(song, trackId, itemUri, spoken, ctx, contextUri, order, positionMs)
    }
}
