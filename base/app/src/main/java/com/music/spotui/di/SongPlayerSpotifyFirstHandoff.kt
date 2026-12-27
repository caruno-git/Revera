/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import android.util.Log
import app.myspoti.api.PlayerState
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.spotify.SpotifyPlayer
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.ExtensionStartupPref
import com.music.spotui.extensions.ACCOUNT_SOURCE
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.spotifyFirstRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Races Spotify playback startup against a cold audio-source extension lookup, then hands off
 * cleanly to [LocalPlayer] or [YtmWebPlayback] once Spotify silence is confirmed.
 */
internal class SongPlayerSpotifyFirstHandoff(private val core: SongPlayerState) {

    private companion object {
        const val HANDOFF_START_WAIT_MS = 8_000L
        const val HANDOFF_RESOLVE_WAIT_MS = 25_000L
        const val HANDOFF_PAUSE_WAIT_MS = 3_000L
        const val HANDOFF_END_GUARD_MS = 5_000L
    }

    val handoffGeneration = AtomicInteger()
    private var handoffResolution: Deferred<ExtensionAudio.Handoff?>? = null

    fun invalidateHandoff() {
        handoffGeneration.incrementAndGet()
        // Cancel provider work, not an in-flight pause. The latter must unwind inside the
        // transport lock before a newer command is sent.
        handoffResolution?.cancel()
        handoffResolution = null
    }

    private fun spotifyPlaysHere(): Boolean =
        core.accountPlays &&
            SongPlayer.connectController.activeDevice.value == null &&
            !MyspotiRuntime.spotify.player.playsElsewhere.value &&
            !MyspotiRuntime.spotify.player.localMute &&
            !AccountSync.holdsSpotify &&
            core.api.jam.session.value == null &&
            !core.adState.value &&
            !MyspotiRuntime.spotify.player.adPlaying.value &&
            !DataSaver.active &&
            !CastPlayback.active

    /** Keep ready preferred sources (and downloads) direct; only a cold answer races Spotify startup. */
    fun startSpotifyFirst(
        trackId: String,
        song: SongsModel?,
        songs: List<SongsModel>?,
        context: String,
        contextUri: String,
        spotifySkip: Boolean,
        continueCurrent: Boolean = false,
        start: () -> Unit,
    ): Boolean {
        if (ExtensionStartupPref.waitForExtensions ||
            trackId.isBlank() ||
            !MyspotiRuntime.isStarted ||
            !MyspotiRuntime.spotify.ready.value ||
            MixedPlaylistQueue.active ||
            !spotifyPlaysHere() ||
            !Extensions.hasAudioSource(trackId) ||
            !OfflineStore.isOnline(Graph.app) ||
            MyspotiRuntime.host.licenseLimited() ||
            MyspotiRuntime.spotify.player.licencesHeld ||
            (!continueCurrent && (OfflineStore.isDownloaded(trackId) || ExtensionAudio.hasFreshAnswer(trackId)))
        ) {
            return false
        }
        val uri = SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId
        val session = core.sessionGen.get()
        val sourceOrder = Extensions.audioOrderFor(trackId)
        if (sourceOrder.firstOrNull() == ACCOUNT_SOURCE) return false
        val shuffle = SongPlayer.playbackModes.isShuffleOn()
        val before = core.api.player.state.value
        if (continueCurrent) {
            if (before?.item?.uri != uri || before.isPaused) return false
        } else if (before?.item?.uri == uri && !before.isPaused) {
            return false
        }
        val issuedAt = SystemClock.elapsedRealtime()
        val scheduledRequest = handoffGeneration.get()
        var request = scheduledRequest
        var issuedTransport = SongPlayer.spotifyWebBackend.transportGen.get()
        var dispatched = false
        var matched: PlayerState? = if (continueCurrent) before else null
        core.scope.launch {
            if (scheduledRequest != handoffGeneration.get() || session != core.sessionGen.get()) return@launch
            fun ownsRequest() = dispatched &&
                request == handoffGeneration.get() &&
                issuedTransport == SongPlayer.spotifyWebBackend.transportGen.get() &&
                session == core.sessionGen.get() &&
                !LocalPlayer.active.value &&
                !SongPlayer.routing &&
                spotifyPlaysHere() &&
                (!continueCurrent || sameCurrentTrack(uri, before, core.api.player.state.value))

            fun current() = ownsRequest() &&
                Extensions.hasAudioSource(trackId) &&
                sourceOrder == Extensions.audioOrderFor(trackId)

            fun sameItem(a: PlayerState?, b: PlayerState?): Boolean =
                a != null && b != null &&
                    a.item?.uri == uri && b.item?.uri == uri &&
                    a.item?.uid == b.item?.uid && a.contextUri == b.contextUri

            try {
                spotifyFirstRoute(
                    startSpotify = {
                        val previous = SongPlayer.spotifyWebBackend.transportGen.get()
                        val previousTap = SongPlayer.skipController.tapSeq
                        if (!continueCurrent) start()
                        request = handoffGeneration.get()
                        issuedTransport = SongPlayer.spotifyWebBackend.transportGen.get()
                        dispatched = continueCurrent || previous != issuedTransport ||
                            (spotifySkip && NativeAudio.on && SongPlayer.skipController.tapSeq != previousTap)
                        if (dispatched) {
                            if (SongPlayer.extensionRouter.fallbackRest?.first != trackId) {
                                SongPlayer.extensionRouter.fallbackRest = null
                            }
                            SongPlayer.extensionRouter.spotifyFallbackId = trackId
                        }
                    },
                    resolve = {
                        if (!current()) null else coroutineScope {
                            val resolution = async {
                                withTimeoutOrNull(HANDOFF_RESOLVE_WAIT_MS) {
                                    ExtensionAudio.prepareHandoff(trackId, songs, song)
                                }
                            }
                            handoffResolution = resolution
                            try {
                                resolution.await()
                            } finally {
                                if (handoffResolution === resolution) handoffResolution = null
                            }
                        }
                    },
                    awaitPlaying = {
                        matched = withTimeoutOrNull(HANDOFF_START_WAIT_MS) {
                            core.api.player.state.first { s ->
                                !current() || (s != null && (continueCurrent || s !== before) && s.item?.uri == uri && !s.isPaused && !s.isBuffering)
                            }
                        }
                        matched != null
                    },
                    handoff = { answer ->
                        SongPlayer.spotifyWebBackend.transportLock.withLock {
                            val spotify = MyspotiRuntime.spotify.player
                            val state = core.api.player.state.value
                            if (!current() || state == null || !sameItem(matched, state) || state.isPaused || state.isBuffering ||
                                NativeAudio.skipInFlight || SongPlayer.skipController.pendingSkips != 0 ||
                                !Extensions.canUseAudioAnswer(answer.stream.providerId, trackId)
                            ) {
                                return@withLock null
                            }
                            val length = state.item?.durationMs ?: return@withLock null
                            val streamLength = answer.stream.durationMs
                            if (length <= 0L ||
                                state.positionAt(System.currentTimeMillis()) >= length - HANDOFF_END_GUARD_MS ||
                                (streamLength != null && abs(streamLength - length) > HANDOFF_END_GUARD_MS)
                            ) {
                                return@withLock null
                            }
                            val position = withTimeoutOrNull(HANDOFF_PAUSE_WAIT_MS) {
                                try {
                                    core.api.player.pause()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    return@withTimeoutOrNull null
                                }
                                val paused = core.api.player.state.first { s ->
                                    !current() || !sameItem(state, s) || s?.isPaused == true
                                }
                                if (current() && sameItem(state, paused) && paused?.isPaused == true &&
                                    confirmedSpotifySilence(spotify) && current() &&
                                    Extensions.canUseAudioAnswer(answer.stream.providerId, trackId)
                                ) {
                                    core.api.player.state.value?.takeIf { sameItem(paused, it) && it.isPaused }?.positionMs
                                } else {
                                    null
                                }
                            }
                            if (position == null && ownsRequest() && sameItem(state, core.api.player.state.value)) {
                                SongPlayer.spotifyWebBackend.transport(pullBack = false) { latest ->
                                    if (latest() && request == handoffGeneration.get() && session == core.sessionGen.get() &&
                                        spotifyPlaysHere() && sameItem(state, core.api.player.state.value)
                                    ) {
                                        core.api.player.resume()
                                    }
                                }
                            }
                            position
                        }
                    },
                    isCurrent = ::current,
                    startLocal = { answer, position ->
                        val confirmed = core.api.player.state.value
                        if (!sameItem(matched, confirmed) || confirmed?.isPaused != true) return@spotifyFirstRoute
                        ExtensionAudio.use(trackId, answer.stream)
                        SongPlayer.extensionRouter.spotifyPlayed.remove(trackId)
                        SongPlayer.extensionRouter.spotifyFallbackId = null
                        SongPlayer.extensionRouter.fallbackRest = null
                        SongPlayer.spotifyWebBackend.intendPaused()
                        core.playing = false
                        val video = answer.stream.webVideoId
                        if (video != null) {
                            val list = songs?.takeIf { it.isNotEmpty() } ?: listOfNotNull(song)
                            val picked = list.firstOrNull { it.spotifyTrackId == trackId } ?: song ?: list.first()
                            YtmWebPlayback.startSource(picked, list, video, contextUri, context, position, shuffle)
                        } else {
                            LocalPlayer.play(answer.tracks, answer.index, shuffle, context, contextUri, position, continues = true)
                        }
                        AppLog.d("audio: Spotify-first handoff after ${SystemClock.elapsedRealtime() - issuedAt} ms")
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(SongPlayerConst.TAG, "Spotify-first handoff failed: ${e.javaClass.simpleName}")
            }
        }
        return true
    }

    private fun sameCurrentTrack(uri: String, before: PlayerState?, current: PlayerState?): Boolean =
        before != null && current != null && current.item?.uri == uri &&
            current.item?.uid == before.item?.uid && current.contextUri == before.contextUri

    private suspend fun confirmedSpotifySilence(spotify: SpotifyPlayer): Boolean = try {
        spotify.outputPausedForHandoff()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}
