/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import app.myspoti.api.NowPlaying as ApiNowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.Covers
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.catalog.SpotifyMatch
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.ConnectMirrorPref
import com.music.spotui.data.preferences.ExtensionStartupPref
import com.music.spotui.data.preferences.SpotifyAudioSourcePref
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates audio-source extension routing, fallback tracking, cold/routing stepping,
 * remote-play following, and cross-provider catalog resolution.
 */
internal class SongPlayerExtensionRouter(private val core: SongPlayerState) {

    private companion object {
        /** How long a resume pulled from another device waits to play here before the extensions are not asked. */
        const val RESUME_AFTER_PULL_MS = 20_000L
    }

    /** Bumped by every play; a resolution that finishes after a newer one was asked plays nothing. */
    private val routeAsk = AtomicInteger()

    private val routingState = mutableStateOf<String?>(null)
    private var routingUntil = 0L
    private var routingContext = ""
    private var routingContextUri = ""
    private var routingSongs: List<SongsModel>? = null

    val routing: Boolean
        get() = routingState.value != null && SystemClock.elapsedRealtime() < routingUntil

    val handoffGeneration: AtomicInteger
        get() = SongPlayer.handoff.handoffGeneration

    /** The songs the extensions had nothing for this session: a resume of one goes straight to Spotify. */
    val spotifyPlayed: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /**
     * The song Spotify plays because no extension had it: only that one falls back, the song after
     * it is asked to the extensions again ([backToExtensions]).
     */
    var spotifyFallbackId: String? = null

    /**
     * The song Spotify plays for want of the extensions while the local player played a queue, the
     * songs that came after it there, and that queue's name.
     */
    var fallbackRest: Triple<String, List<SongsModel>, String>? = null

    /** A resume sent to Spotify because another device played: the song and when, until it plays here. */
    @Volatile private var resumeAfterPull: Pair<String, Long>? = null

    fun hasRoutingState(): Boolean = routingState.value != null

    fun clearRoutingStateOnly() {
        routeAsk.incrementAndGet()
        routingState.value = null
    }

    fun cancelRouting() {
        routeAsk.incrementAndGet()
        routingState.value = null
        routingSongs = null
    }

    fun invalidateHandoff() = SongPlayer.handoff.invalidateHandoff()

    fun recordSpotifyFallback(trackId: String, rest: List<SongsModel>, contextName: String) {
        spotifyPlayed.add(trackId)
        spotifyFallbackId = trackId
        fallbackRest = Triple(trackId, rest, contextName)
    }

    /**
     * The song [trackId] ([title] when known) would now go to Spotify for want of an extension: with
     * Spotify audio disabled it is not played, the loading ends and the user is told no source had it.
     */
    fun refusedWithoutAccountPlayer(title: String?, trackId: String): Boolean {
        if (core.accountPlays) return false
        AppLog.d("audio: no source plays ${title ?: trackId}; Spotify audio is disabled")
        audioSourcesUnavailable()
        return true
    }

    fun audioSourcesUnavailable() {
        cancelRouting()
        core.playing = false
        core.bufferingState.value = false
        val message = if (Extensions.sourceLine(Action.AUDIO_SOURCE).isEmpty()) {
            R.string.playback_no_audio_sources
        } else {
            R.string.why_source_none_chosen
        }
        core.main.post { Toast.makeText(Graph.app, message, Toast.LENGTH_LONG).show() }
        SongPlayer.serviceBridge.pushNotification(null, core.boundState?.likeState?.value ?: false)
    }

    fun playThroughExtensions(
        trackId: String,
        song: SongsModel?,
        contextName: String,
        fallback: () -> Unit,
        songs: List<SongsModel>? = null,
        contextUri: String = "",
        spotifyFirst: Boolean = true,
        spotifySkip: Boolean = false,
        play: suspend (isLatest: () -> Boolean, shown: (SongsModel) -> Unit) -> Boolean,
    ) {
        invalidateHandoff()
        if (spotifyFirst && SongPlayer.handoff.startSpotifyFirst(
                trackId,
                song,
                songs,
                contextName,
                contextUri,
                spotifySkip,
                start = fallback,
            )
        ) {
            return
        }
        val ask = routeAsk.incrementAndGet()
        val accountAtRequest = AccountProviderPref.id
        val isLatest = { routeAsk.get() == ask && AccountProviderPref.id == accountAtRequest }
        spotifyFallbackId = null
        fallbackRest = null
        SongPlayer.skipController.cancelBurst()
        val spotifyStartup = OfflineSongKey.ytmUri(trackId) != null && SpotifyAudioSourcePref.on
        routingState.value = trackId
        routingUntil = SystemClock.elapsedRealtime() + if (spotifyStartup) 80_000L else SongPlayerConst.ROUTE_HOLD_MS
        routingContext = contextName
        routingContextUri = contextUri
        routingSongs = songs
        if (YtmWebPlayback.active) {
            YtmWebPlayback.pause()
        } else if (LocalPlayer.active.value) {
            LocalPlayer.pause()
        } else if (core.playing) {
            SongPlayer.spotifyWebBackend.intendPaused()
            SongPlayer.spotifyWebBackend.transport(pullBack = false) { core.api.player.pause() }
        }
        core.playing = false
        core.bufferingState.value = true
        core.positionMs = 0
        core.positionAt = SystemClock.elapsedRealtime()
        song?.let(::showRouted)
        core.scope.launch {
            val played = try {
                play(isLatest) { s -> core.main.post { if (isLatest()) showRouted(s) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("audio: asking the extensions for $trackId failed: $e")
                false
            }
            if (!played) {
                core.main.post {
                    if (isLatest() && OfflineSongKey.ytmUri(trackId) == null && refusedWithoutAccountPlayer(song?.title, trackId)) {
                        return@post
                    }
                    if (isLatest()) {
                        AppLog.d("audio: no extension had ${song?.title ?: trackId}, the account player takes over")
                        val ytm = OfflineSongKey.ytmUri(trackId) != null
                        if (!ytm) spotifyPlayed.add(trackId)
                        routingState.value = null
                        routingSongs = null
                        spotifyFallbackId = trackId.takeUnless { ytm }
                        fallback()
                    }
                }
            }
        }
    }

    fun stepWhileRoutingOrCold(forward: Boolean, restartAllowed: Boolean = true): Boolean {
        val wasRouting = routing
        val coldLocal = !LocalPlayer.active.value && !wasRouting &&
            SongPlayer.connectController.activeDevice.value == null &&
            (SongPlayer.sessionStore.restoredLocal || (!core.playing && !core.stateSeen && Extensions.hasAudioSource()))
        if (!wasRouting && !coldLocal) return false
        val curId = (if (wasRouting) routingState.value else null) ?: core.trackIdOf(core.nowPlayingState.value.uri)
        val q = SongPlayer.queueManager.engineQueue.value
        val list = routingSongs?.takeIf { wasRouting && it.isNotEmpty() }
            ?: (listOfNotNull(q.current) + (q.queued + q.nextUp).map { it.song }).takeIf { it.isNotEmpty() }
        val idx = list?.indexOfFirst { it.spotifyTrackId == curId && curId.isNotBlank() } ?: -1
        val target = when {
            forward && idx >= 0 -> list?.getOrNull(idx + 1)
            forward -> core.nowPlayingState.value.next ?: (q.queued + q.nextUp).firstOrNull()?.song
            !forward && restartAllowed && !wasRouting && SongPlayer.getCurrentPosition() > 3_000L -> {
                SongPlayer.seekTo(0L)
                return true
            }
            !forward && idx > 0 -> list?.getOrNull(idx - 1)
            !forward -> core.nowPlayingState.value.prev
            else -> null
        }
        if (target != null && target.spotifyTrackId.isNotBlank()) {
            SongPlayer.sessionStore.restoredLocal = false
            val ctx = (if (wasRouting) routingContextUri else core.nowPlayingState.value.contextUri).ifBlank { null }
            val nextSongs = when {
                list != null && idx >= 0 && forward -> list.drop(idx + 1)
                list != null && idx > 0 && !forward -> list.drop(idx - 1)
                else -> SongPlayer.queueManager.upcomingSongs(target)
            }
            val key = target.url.takeIf { it.startsWith("spotify:") || it.startsWith("episode:") || it.startsWith("chapter:") }
                ?: (SongPlayerConst.SPOTIFY_TRACK_PREFIX + target.spotifyTrackId)
            SongPlayer.playSong(key, contextUri = ctx, songs = nextSongs, alone = ctx == null)
            return true
        }
        if (wasRouting && forward && curId.isNotBlank()) {
            val request = routeAsk.incrementAndGet()
            val user = handoffGeneration.get()
            routingState.value = null
            routingSongs = null
            core.scope.launch {
                val rec = withTimeoutOrNull(8_000L) {
                    runCatching { Graph.api.getRecommendations(listOf(curId)) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }?.firstOrNull { it.spotifyTrackId.isNotBlank() && it.spotifyTrackId != curId }
                if (rec != null) {
                    val key = rec.url.takeIf { it.startsWith("spotify:") }
                        ?: (SongPlayerConst.SPOTIFY_TRACK_PREFIX + rec.spotifyTrackId)
                    core.main.post {
                        if (routeAsk.get() == request && handoffGeneration.get() == user) {
                            SongPlayer.playSong(key, songs = listOf(rec), alone = true)
                        }
                    }
                } else {
                    core.main.post {
                        if (routeAsk.get() == request && handoffGeneration.get() == user) {
                            core.bufferingState.value = false
                        }
                    }
                }
            }
            return true
        }
        if (wasRouting && !forward && LocalPlayer.active.value && LocalPlayer.current() != null) {
            cancelRouting()
            LocalPlayer.resume()
            return true
        }
        return false
    }

    private fun showRouted(song: SongsModel) {
        val uri = song.url.removePrefix("catalog:").takeIf { it.startsWith("ytmusic:track:") }
            ?: (SongPlayerConst.SPOTIFY_TRACK_PREFIX + song.spotifyTrackId)
        core.currentTrackId = if (uri.startsWith("ytmusic:")) "" else song.spotifyTrackId
        core.durationMs = song.durationMs.toLong()
        val changed = core.nowPlayingState.value.uri != uri
        if (changed) core.nowPlayingState.value = SongPlayer.NowPlaying(uri = uri, contextName = routingContext)
        val liked = SongPlayer.libraryStore.likedFor(uri, SongPlayer.libraryStore.library[uri] ?: false)
        val cover = Covers.large(song.coverUri)
        core.boundState?.let { st ->
            st.likeState.value = liked
            st.updateSongState(cover, song.title, song.singer, false, core.songIdFor(song.spotifyTrackId, uri), 0, song.album)
        }
        SongPlayer.serviceBridge.pushNotification(song.copy(coverUri = cover), liked)
        if (changed) SongPlayer.libraryStore.refreshCurrentLiked()
        if (MusicVideoController.inForeground && EnergySettings.state.value.policy.allowBackgroundLookups) {
            LyricsApi.prefetch(SongPlayer.serviceBridge.lyricsTrack(song))
        }
    }

    fun backToExtensions(
        asked: SongsModel,
        leftId: String,
        songs: List<SongsModel>,
        forward: Boolean = true,
        spotifyFirst: Boolean = true,
        fallback: () -> Unit,
    ): Boolean {
        val target = fallbackRest?.takeIf { forward && it.first == leftId }?.second?.firstOrNull() ?: asked
        val id = target.spotifyTrackId
        val remote = SongPlayer.connectController.activeDevice.value != null || routing || LocalPlayer.active.value
        if (!AudioRoute.backFromFallback(spotifyFallbackId, leftId, id, Extensions.hasAudioSource(id), remote)) {
            return false
        }
        if (id in spotifyPlayed || Extensions.missedLately(id)) {
            spotifyFallbackId = id
            fallbackRest = fallbackRest?.takeIf { it.first == leftId }?.let { (_, rest, n) ->
                AudioRoute.resumeList(rest, id)?.let { Triple(id, it.drop(1), n) }
            }
            return false
        }
        AppLog.d("audio: back to the extensions for ${target.title}")
        val ctx = core.nowPlayingState.value.contextUri
        val local = fallbackRest?.takeIf { it.first == leftId }?.let { (_, rest, name) ->
            AudioRoute.resumeList(rest, id)?.let { it to name }
        }
        val name = local?.second ?: SongPlayer.contextRegistry.knownContextName(ctx)
        val shuffle = SongPlayer.playbackModes.isShuffleOn()
        val routeList = local?.first ?: songs
        if (!spotifyFirst && !ExtensionStartupPref.waitForExtensions &&
            local == null && core.api.player.state.value?.item?.uri == SongPlayerConst.SPOTIFY_TRACK_PREFIX + id
        ) {
            invalidateHandoff()
            spotifyFallbackId = id
            val resolving = SongPlayer.handoff.startSpotifyFirst(
                id,
                target,
                routeList,
                name,
                ctx,
                spotifySkip = false,
                continueCurrent = true,
            ) {}
            AppLog.d("audio: automatic advance keeps Spotify playing; handoff resolving=$resolving")
            return true
        }
        playThroughExtensions(
            trackId = id,
            song = target,
            contextName = name,
            fallback = fallback,
            songs = routeList,
            contextUri = ctx,
            spotifyFirst = spotifyFirst && local == null && target.spotifyTrackId == asked.spotifyTrackId,
            spotifySkip = forward,
        ) { isLatest, shown ->
            ExtensionAudio.route(id, routeList, name, shuffle, ctx, isLatest, shown)
        }
        return true
    }

    fun resumeThroughExtensions(restoredLocal: Boolean = false): Boolean {
        val np = core.nowPlayingState.value
        val id = core.trackIdOf(np.uri)
        val why = when {
            !np.uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) || id.isBlank() -> "not a song"
            MixedPlaylistQueue.active -> "mixed queue owns playback"
            routing -> "a song is being asked"
            SongPlayer.connectController.activeDevice.value != null && !restoredLocal -> "another device plays"
            id in spotifyPlayed -> "no extension had it this session"
            !Extensions.hasAudioSource(id) && !(restoredLocal && Extensions.audioSourceOn()) -> Extensions.audioSkipped() ?: "no audio source on"
            else -> null
        }
        if (why != null) {
            if (np.uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) AppLog.d("audio: resume of $id on Spotify: $why")
            if (SongPlayer.connectController.activeDevice.value != null && !restoredLocal && Extensions.hasAudioSource()) {
                resumeAfterPull = id to SystemClock.elapsedRealtime()
            }
            return false
        }
        val q = SongPlayer.queueManager.engineQueue.value
        val songs = (listOfNotNull(q.current) + (q.queued + q.nextUp).map { it.song })
            .takeIf { l -> l.any { it.spotifyTrackId == id } }
        AppLog.d("audio: resume of $id asked to the extensions")
        val ctx = np.contextUri.ifBlank { null }
        SongPlayer.playSong(
            np.uri,
            contextUri = ctx,
            positionMs = SongPlayer.getCurrentPosition(),
            songs = songs,
            alone = ctx == null,
        )
        return true
    }

    fun checkResumeAfterPull(s: PlayerState, uri: String) {
        resumeAfterPull?.let { (pulledId, at) ->
            when {
                SystemClock.elapsedRealtime() - at > RESUME_AFTER_PULL_MS -> resumeAfterPull = null
                !s.isPaused && !s.isBuffering && core.trackIdOf(uri) == pulledId &&
                    SongPlayer.connectController.activeDevice.value == null -> {
                    resumeAfterPull = null
                    core.main.post {
                        if (LocalPlayer.active.value || routing || SongPlayer.connectController.activeDevice.value != null) {
                            return@post
                        }
                        AppLog.d("audio: $pulledId pulled back to this phone: the extensions play it again")
                        resumeThroughExtensions()
                    }
                }
            }
        }
    }

    fun followRemotePlay(item: ApiNowPlaying, contextUri: String?, positionMs: Long) {
        if (!item.uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
            AccountSync.listen.stop("${item.uri} picked on another device", pauseRemote = false)
            LocalPlayer.stop()
            return
        }
        val after = SongPlayer.queueManager.apiQueue?.let { it.queued + it.nextUp }.orEmpty()
            .filter { it.uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) && it.uri != item.uri }
        val ctx = contextUri?.ifBlank { null }
        SongPlayer.playSong(
            item.uri,
            contextUri = ctx,
            positionMs = positionMs.takeIf { it > 0 },
            songs = listOf(core.songOf(item)) + after.map(core::songOf),
            alone = ctx == null,
            spotifyFirst = false,
        )
    }

    fun backThroughExtensions() {
        if (LocalPlayer.active.value || routing || !ConnectMirrorPref.on) return
        if (core.api.player.state.value?.isPaused != false) return
        SongPlayer.connectController.markLocalPlaybackDevice()
        if (resumeThroughExtensions()) AppLog.d("mirror: playback back on this phone, the extensions play it again")
    }

    fun audioSourcesChanged(added: List<String>, any: Boolean) {
        spotifyPlayed.clear()
        if (!any) return
        val local = LocalPlayer.active.value
        ExtensionAudio.forgetAllBut(if (local) LocalPlayer.current()?.let(LocalPlayer::spotifyIdOf) else routingState.value)
        if (local) {
            LocalPlayer.sourcesChanged()
            return
        }
        if (added.isEmpty() || SongPlayer.connectController.activeDevice.value != null || routing || DataSaver.active) return
        val id = core.trackIdOf(core.nowPlayingState.value.uri).ifBlank { return }
        spotifyFallbackId = id
        val next = SongPlayer.queueManager.engineQueue.value
            .let { it.queued + it.nextUp }
            .map { it.song }
            .firstOrNull { it.spotifyTrackId.isNotBlank() && it.spotifyTrackId != id }
        AppLog.d("audio: ${added.joinToString()} gives audio now: the song after $id goes to the extensions${next?.let { ", ${it.title} asked ahead" } ?: ""}")
        if (next != null) {
            core.scope.launch {
                runCatching { ExtensionAudio.warm(listOf(next)) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    fun playCatalogSong(song: String, context: Context?, askExtensions: Boolean) {
        val uri = song.removePrefix(CatalogRuntime.PLAY_PREFIX)
        val request = handoffGeneration.get()
        val session = core.sessionGen.get()
        core.scope.launch {
            val m = try {
                CatalogRuntime.spotifyMatchFor(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SpotifyMatch.Unavailable(e.message ?: e.javaClass.simpleName)
            }
            if (request != handoffGeneration.get() || session != core.sessionGen.get()) return@launch
            if (m !is SpotifyMatch.Found) {
                AppLog.d("catalog: $uri not played on Spotify: $m")
                SpotifyMatch.message(m)?.let { Toast.makeText(Graph.app, it, Toast.LENGTH_SHORT).show() }
                return@launch
            }
            val (id, t) = m.id to m.track
            AppLog.d("catalog: $uri resolved to spotify:track:$id for playback")
            SongPlayer.playSong(
                core.buildSpotifyPlayQuery(id, t.name, t.artists.joinToString(", ") { it.name }),
                context,
                askExtensions = askExtensions,
                alone = true,
            )
        }
    }

    fun resetForAccountChange() {
        fallbackRest = null
    }

    fun clearSession() {
        invalidateHandoff()
        cancelRouting()
        spotifyFallbackId = null
    }
}
