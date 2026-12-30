package com.music.spotui.di

import android.net.Uri
import android.os.Handler
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.myspoti.engine.R
import app.myspoti.host.android.Covers
import com.music.spotui.automix.AutoMix
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.ExtStreamCache
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.LosslessWifiPref
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.WebAudioRequired
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Load error policy that fails immediately when no extension provided usable audio, preventing
 * Media3's retry loop from hammering extensions repeatedly for an unavailable track.
 */
@OptIn(UnstableApi::class)
private object NoAudioNotRetried : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (AudioRoute.isNoAudio(info.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(info)
}

/**
 * Routes audio sources (encrypted offline downloads, cached extension streams, DASH/FLAC remux,
 * live radio, and local files) into Media3, manages lookahead prefetching, and handles stream,
 * radio, and deleted-download error recovery for [LocalPlayer].
 */
internal class LocalPlayerSourceRouter(
    private val mainHandler: Handler,
    private val isActive: () -> Boolean,
    private val mainPlayer: () -> ExoPlayer?,
    private val hasOutgoing: () -> Boolean,
    private val currentTrack: () -> LocalTrack?,
    private val trackSnapshot: () -> List<LocalTrack>,
    private val trackAt: (Int) -> LocalTrack?,
    private val repeatMode: () -> Int,
    private val durationMs: () -> Long,
    private val positionMs: () -> Long,
    private val onEndFade: () -> Unit,
    private val onAutoMixSettingsChanged: () -> Unit,
    private val onSwapTrack: (ExoPlayer, Int, LocalTrack) -> Unit,
    private val onDropTrack: (ExoPlayer, Int) -> Unit,
    private val onShiftNoFadeFor: (Int) -> Unit,
    private val onContinueIfLast: (ExoPlayer) -> Unit,
    private val onPublish: () -> Unit,
    private val log: (String) -> Unit,
) {
    val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val errors = StreamErrors()

    /** Downloads deleted during this session, keyed by URI string so active queues can recover. */
    private val deletedDownloads = HashMap<String, SongsModel>()

    /** The song whose audio duration was already compared against metadata (see [checkLength]). */
    private var lengthChecked: LocalTrack? = null

    /**
     * Live radio streams drop often on unstable networks and are reconnected with exponential
     * backoff. Retries reset only after the stream stays playing for [RADIO_STEADY_MS].
     */
    private var radioRetries = 0
    private val radioSteady = Runnable { radioRetries = 0 }

    @OptIn(UnstableApi::class)
    fun createMediaSourceFactory(): DefaultMediaSourceFactory =
        DefaultMediaSourceFactory(ExtStreamCache.Factory(Graph.app))
            .setLoadErrorHandlingPolicy(NoAudioNotRetried)

    fun buildMediaItem(track: LocalTrack): MediaItem = MediaItem.Builder()
        .setUri(track.uri)
        .setMediaId(track.id.toString())
        .setMimeType(track.mimeType)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album)
                .setArtworkUri(Uri.parse(Covers.large(track.artUri.toString())))
                .setDurationMs(track.durationMs.takeIf { it > 0 })
                .build(),
        )
        .build()

    /** Spotify track id of a downloaded or extension-streamed track; empty for device files. */
    fun spotifyIdOf(track: LocalTrack): String =
        track.catalogKey.takeIf { it.isNotBlank() && OfflineSongKey.ytmUri(it) == null }
            ?: OfflineStore.byLocalId(track.id)?.let {
                if (OfflineSongKey.ytmUri(it.trackId) == null) it.trackId else ""
            }
            ?: track.uri.takeIf { it.scheme == ExtensionAudio.SCHEME }?.lastPathSegment.orEmpty()
                .takeUnless { OfflineSongKey.ytmUri(it) != null }.orEmpty()

    fun notePlayed() {
        errors.played()
    }

    fun resetRadioRetries() {
        radioRetries = 0
        mainHandler.removeCallbacks(radioSteady)
    }

    fun clearSessionState() {
        deletedDownloads.clear()
        mainHandler.removeCallbacks(radioSteady)
    }

    fun onPlayingChanged(isPlaying: Boolean, isRadio: Boolean) {
        mainHandler.removeCallbacks(radioSteady)
        if (!isPlaying) LocalQueuePrefetch.cancel()
        if (isPlaying && isRadio) {
            mainHandler.postDelayed(radioSteady, RADIO_STEADY_MS)
        }
    }

    /** Resolves and warms upcoming extension tracks through [LocalQueuePrefetch] only while actively playing. */
    fun prefetchNext(player: ExoPlayer, forceRestart: Boolean = false) {
        val tracks = trackSnapshot()
        if (!isActive() || CastPlayback.active || tracks.isEmpty() ||
            player.playbackState != Player.STATE_READY || !player.isPlaying
        ) {
            LocalQueuePrefetch.cancel()
            return
        }
        val cur = player.currentMediaItemIndex
        if (cur !in tracks.indices) {
            LocalQueuePrefetch.cancel()
            return
        }
        val remaining = (durationMs() - positionMs()).coerceAtLeast(0L)
        LocalQueuePrefetch.schedule(tracks, cur, repeatMode(), remaining, forceRestart = forceRestart)
    }

    /** Prefetch mode or queue depth changed in Settings: cancel or re-run immediately. */
    fun prefetchSettingsChanged() {
        val p = mainPlayer() ?: return
        if (!isActive()) {
            LocalQueuePrefetch.cancel()
            return
        }
        prefetchNext(p, forceRestart = true)
    }

    /** Network metered/Wi-Fi or Data Saver state changed: re-evaluate lookahead prefetching. */
    fun networkPolicyChanged() {
        mainHandler.post {
            val p = mainPlayer() ?: return@post
            if (!isActive()) {
                LocalQueuePrefetch.cancel()
                return@post
            }
            prefetchNext(p, forceRestart = true)
        }
    }

    /**
     * Audio-source extensions changed: re-query upcoming tracks and retry a track currently
     * stopped on a missing source error.
     */
    fun sourcesChanged() {
        val p = mainPlayer() ?: return
        if (CastPlayback.active) return
        errors.played()
        val item = p.currentMediaItem?.localConfiguration?.uri
        if (p.playerError != null && item?.scheme == ExtensionAudio.SCHEME) {
            log("${currentTrack()?.title}: the audio sources changed, asked again")
            p.prepare()
            p.play()
        }
        AutoMix.sourcesChanged()
        onAutoMixSettingsChanged()
        LocalQueuePrefetch.reset(clearHeads = true)
        prefetchNext(p, forceRestart = true)
    }

    /**
     * Reopens the currently playing extension track at the same position from its newly chosen
     * source while preserving queue, shuffle, repeat, and play/pause state.
     */
    fun reopen(): Boolean {
        val p = mainPlayer() ?: return false
        if (CastPlayback.active || !isActive()) return false
        if (p.currentMediaItem?.localConfiguration?.uri?.scheme != ExtensionAudio.SCHEME) return false
        if (hasOutgoing()) onEndFade()
        onAutoMixSettingsChanged()
        val at = p.currentPosition
        log("${currentTrack()?.title}: another source picked, opened again at $at ms")
        errors.played()
        p.stop()
        p.seekTo(p.currentMediaItemIndex, at)
        p.prepare()
        return true
    }

    /** Re-resolves streamed audio after a network restriction changes; local downloads stay local. */
    fun streamingPolicyChanged() {
        val t = currentTrack() ?: return
        if (t.uri.scheme != ExtensionAudio.SCHEME) return
        if (!LosslessWifiPref.on || DataSaver.wifi) {
            mainPlayer()?.takeIf { isActive() }?.let { prefetchNext(it, forceRestart = true) }
            return
        }
        LocalQueuePrefetch.cancel(clearHeads = true)
        if (ExtensionAudio.allowed(t.uri.lastPathSegment.orEmpty())) return
        log("${t.title}: lossless Wi-Fi policy changed, resolving a permitted source")
        val p = mainPlayer() ?: return
        if (!p.playWhenReady) {
            if (hasOutgoing()) onEndFade()
            val at = p.currentPosition
            p.stop()
            p.seekTo(p.currentMediaItemIndex, at)
            return // Resume prepares the replacement; changing networks must not start music.
        }
        reopen()
    }

    /**
     * Updates queued items whose offline files were removed while playing: swaps them to streamed
     * sources online or drops them offline while letting the active file finish. Main thread only.
     */
    fun downloadsDeleted(gone: Map<String, SongsModel>) {
        val p = mainPlayer() ?: return
        val tracks = trackSnapshot()
        if (!isActive() || tracks.isEmpty()) return
        deletedDownloads.putAll(gone)
        val cur = p.currentMediaItemIndex
        val plan = DeletedDownloads.plan(
            tracks.map { t -> gone[t.uri.toString()]?.spotifyTrackId },
            cur,
            OfflineStore.isOnline(Graph.app),
        )
        if (plan.all { it == DeletedDownloads.Fix.KEEP }) return
        var streamed = 0
        var dropped = 0
        var droppedBefore = 0
        for (i in plan.indices.reversed()) {
            when (plan[i]) {
                DeletedDownloads.Fix.STREAM -> {
                    val uriKey = trackAt(i)?.uri?.toString() ?: continue
                    val song = gone[uriKey] ?: continue
                    onSwapTrack(p, i, ExtensionAudio.localTrack(song))
                    streamed++
                }
                DeletedDownloads.Fix.DROP -> {
                    onDropTrack(p, i)
                    dropped++
                    if (i < cur) droppedBefore++
                }
                DeletedDownloads.Fix.KEEP -> Unit
            }
        }
        onShiftNoFadeFor(droppedBefore)
        log("downloads deleted while playing: $streamed songs of the queue play from their source, $dropped left out (offline or no id); ${currentTrack()?.title} ends from its open file")
        prefetchNext(p)
        onContinueIfLast(p)
        onPublish()
    }

    /** Handles ExoPlayer playback failures across web fallback, live radio, missing files, and extensions. */
    fun onPlayerError(player: ExoPlayer, error: PlaybackException) {
        val web = generateSequence<Throwable>(error) { it.cause }.take(8)
            .filterIsInstance<WebAudioRequired>().firstOrNull()
        if (web != null && SongPlayer.playWebSource(web.videoId)) return
        log("error ${error.errorCodeName}: ${sanitizeUrls(error.cause?.toString() ?: error.message.orEmpty())}")
        val station = currentTrack()?.takeIf { it.isRadio }
        if (station != null) {
            radioError(player, station, error)
            return
        }
        val item = player.currentMediaItem?.localConfiguration?.uri ?: return
        if (item.scheme == ExtensionAudio.SCHEME) {
            Extensions.noteAttempt(item.lastPathSegment) {
                it.copy(error = "${error.errorCodeName}: ${error.cause ?: error.message.orEmpty()}")
            }
        }
        if (item.scheme != ExtensionAudio.SCHEME && DeletedDownloads.isMissingFile(error.errorCode, error.cause)) {
            fileGone(player, item)
            return
        }
        if (item.scheme != ExtensionAudio.SCHEME) return
        val t = currentTrack() ?: return
        val noAudio = AudioRoute.isNoAudio(error)
        if (noAudio && !player.playWhenReady && LosslessWifiPref.on && !DataSaver.wifi) {
            log("${t.title}: restricted source stopped while paused; resolve on the next Play")
            return
        }
        val again = errors.alreadyRetried(item.toString())
        if (!noAudio && !again) {
            log("${t.title}: the stream failed, the extensions are asked again once")
            val at = player.currentPosition
            ioScope.launch {
                try {
                    ExtensionAudio.resolve(item, again = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("${t.title}: extension re-resolve failed (${sanitizeUrls(e.message.orEmpty())})")
                }
                mainHandler.post {
                    if (mainPlayer() === player && player.currentMediaItem?.localConfiguration?.uri == item) {
                        player.prepare()
                        player.seekTo(at)
                    }
                }
            }
            return
        }
        if (SongPlayer.playUnavailableOnSpotify(t, player.currentPosition)) return
        when (errors.failed(item.toString(), player.hasNextMediaItem())) {
            StreamErrors.Step.SKIP -> {
                log("skipped ${t.title}: no extension had it and Spotify cannot play it now")
                Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable_skipped, t.title), Toast.LENGTH_SHORT).show()
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
            else -> {
                log("stopped on ${t.title}: it cannot be played, and the songs after it failed too or none follows")
                Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable, t.title), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Recovers when the backing file disappeared mid-session (deleted download or removed local file). */
    private fun fileGone(player: ExoPlayer, uri: Uri) {
        val i = player.currentMediaItemIndex
        val t = trackAt(i) ?: return
        val song = deletedDownloads[uri.toString()]
            ?.takeIf { it.spotifyTrackId.isNotBlank() && OfflineStore.isOnline(Graph.app) }
        if (song != null) {
            log("${t.title}: its download was deleted, it plays from its source")
            val at = player.currentPosition
            onSwapTrack(player, i, ExtensionAudio.localTrack(song))
            player.seekTo(i, at)
            player.prepare()
            player.play()
            return
        }
        // No retry: a missing file will not reappear on a second open.
        errors.alreadyRetried(uri.toString())
        when (errors.failed(uri.toString(), player.hasNextMediaItem())) {
            StreamErrors.Step.SKIP -> {
                log("skipped ${t.title}: its file is gone")
                Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable_skipped, t.title), Toast.LENGTH_SHORT).show()
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
            else -> {
                log("stopped on ${t.title}: its file is gone, and the songs after it failed too or none follows")
                Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable, t.title), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Reconnects only transient network/5xx errors on live radio; format/404 errors stop immediately. */
    @OptIn(UnstableApi::class)
    private fun radioError(player: ExoPlayer, station: LocalTrack, error: PlaybackException) {
        val status = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        val network = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_TIMEOUT -> true
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> status != null && status >= 500
            else -> false
        }
        if (network) {
            reconnectRadio(player, station)
            return
        }
        radioRetries = 0
        log("${station.title}: not reconnected, the stream itself failed (${error.errorCodeName})")
        Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable, station.title), Toast.LENGTH_LONG).show()
    }

    fun reconnectRadio(player: ExoPlayer, station: LocalTrack) {
        if (radioRetries >= RADIO_TRIES) {
            radioRetries = 0
            log("${station.title}: gave up reconnecting after repeated failures")
            Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable, station.title), Toast.LENGTH_LONG).show()
            return
        }
        radioRetries++
        val delayMs = (1000L shl (radioRetries - 1)).coerceAtMost(16_000L)
        log("${station.title}: stream dropped, reconnecting in ${delayMs}ms (try $radioRetries/$RADIO_TRIES)")
        mainHandler.postDelayed(
            {
                if (mainPlayer() === player && currentTrack() === station && player.playWhenReady) {
                    player.seekTo(player.currentMediaItemIndex, 0L)
                    player.prepare()
                    player.play()
                }
            },
            delayMs,
        )
    }

    /** Diagnostic summary of the current source type, seekability, state, and lengths. */
    fun describe(track: LocalTrack?, player: ExoPlayer?, playbackState: String): String {
        val t = track ?: return "nothing"
        val p = player ?: return "no player"
        val id = t.uri.lastPathSegment.orEmpty()
        val what = when {
            t.uri.scheme == ExtensionAudio.SCHEME ->
                "extension ${ExtensionAudio.providerOf(id) ?: "?"} (${ExtensionAudio.deliveryOf(id) ?: "not answered"})"
            OfflineStore.byLocalId(t.id) != null -> "download"
            else -> "file"
        }
        val seek = when {
            CastPlayback.active -> "casting"
            p.isCurrentMediaItemSeekable -> "seekable"
            else -> "NOT seekable"
        }
        return "$what, $seek, $playbackState, ${p.duration.takeIf { it > 0 } ?: "unknown"} ms long (song ${t.durationMs} ms)"
    }

    /** Logs decoded vs announced vs catalog duration once per song to aid synced-lyrics diagnosis. */
    fun checkLength(player: ExoPlayer, track: LocalTrack?) {
        val t = track ?: return
        if (lengthChecked === t) return
        lengthChecked = t
        val audio = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val announced = t.uri.takeIf { it.scheme == ExtensionAudio.SCHEME }?.lastPathSegment
            ?.let(ExtensionAudio::announcedLengthOf)
        log(
            "${t.title}: lengths player ${audio ?: "unknown"} ms, extension ${announced?.let { "$it ms" } ?: "none"}, Spotify ${t.durationMs} ms" +
                if (player.isCurrentMediaItemSeekable) "" else ", NOT seekable",
        )
        audio ?: return
        if (t.durationMs > 0 && abs(audio - t.durationMs) > LENGTH_GAP_MS) {
            log("${t.title}: the audio lasts $audio ms, the song ${t.durationMs} ms (synced lyrics may be off by the difference)")
        }
    }

    private fun sanitizeUrls(text: String): String = text.replace(URI_REGEX, "<address>").take(200)

    private companion object {
        const val RADIO_TRIES = 5
        const val RADIO_STEADY_MS = 30_000L
        const val LENGTH_GAP_MS = 2_000L
        val URI_REGEX = Regex("\\b\\w+://\\S+")
    }
}
