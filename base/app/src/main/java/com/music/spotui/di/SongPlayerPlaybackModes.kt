/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import app.myspoti.api.Repeat
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.screens.SmartShuffle
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.round

/**
 * Manages playback modes and history: shuffle & SmartShuffle order, repeat modes,
 * podcast playback speed, hidden-song auto-skip, and in-app listen-history recording.
 */
internal class SongPlayerPlaybackModes(private val core: SongPlayerState) {

    private companion object {
        const val HIDDEN_SKIPS_MAX = 30
        /** Tracks shufflePlay plays without a context: the first one, plus up to 49 queued. */
        const val SHUFFLE_QUEUE_MAX = 50
        const val SHUFFLE_HOLD_MS = 2_500L
    }

    // -- Shuffle & SmartShuffle --
    /** The list and the order of the last play that was not a smart shuffle's (null: the list's own). */
    @Volatile private var plainOrder: Pair<String, List<String>?>? = null
    /** The list a smart shuffle is playing as its own mixed order. */
    @Volatile private var smartPlayed: String? = null
    /** Smart shuffle ended on this list while paused: its order comes back at the next play. */
    @Volatile private var plainOrderDue: String? = null
    /** The list and order of the last play, kept for the replays that name a song only. */
    @Volatile var playedOrder: Pair<String, List<String>?>? = null
        private set

    @Volatile private var shuffleWanted = false
    @Volatile private var shuffleWantedUntil = 0L

    // -- Repeat --
    /** 0 = off, 1 = context, 2 = track for good, 3 = track once (see [LocalRepeat]). */
    private val _repeatMode = mutableStateOf(0)
    val repeatMode: State<Int> get() = _repeatMode
    @Volatile private var repeatWanted = 0
    @Volatile private var repeatWantedUntil = 0L

    // -- Podcast speed --
    private val _speed = mutableStateOf(1.0)
    /** The speed Spotify reports for what plays (podcasts only); 1.0 for music. */
    val speed: State<Double> get() = _speed
    private var speedWanted = 1.0
    private var speedWantedUntil = 0L
    private var lastAppliedEpisodeSpeedUri = ""

    // -- Hidden songs --
    /** The hidden songs ("Not interested") skipped in a row; one met twice means the list holds nothing else. */
    private val hiddenSkipped = mutableSetOf<String>()

    // -- Listen history (in-app recap) --
    private var listenKey = ""
    private var listenSong: SongsModel? = null
    private var listenSource = ListenHistory.Source.SPOTIFY
    private var listenPlayedMs = 0L
    private var listenTickAt = 0L
    private var listenWasPlaying = false
    private var listenRecorded = false

    fun recordPlayOrder(ctx: String, sent: List<String>?) {
        playedOrder = ctx to sent
        if (SmartShuffle.on.value != ctx) {
            plainOrder = ctx to AppShuffle.unshuffled(ctx, sent)
            smartPlayed = null
        } else if (sent != null) {
            smartPlayed = ctx
        }
    }

    /**
     * Shuffle-play a list: Spotify picks the first track of its own shuffled context. With an
     * audio-source extension on, it is asked first for a random song of the list, which then
     * plays shuffled in the local player.
     */
    fun shufflePlay(songs: List<SongsModel>, askExtensions: Boolean = true) {
        if (songs.isEmpty()) return
        SongPlayer.extensionRouter.invalidateHandoff()
        val first = if (askExtensions && Extensions.hasAudioSource()) AudioRoute.shufflePick(songs) else null
        if (askExtensions && first == null) {
            Extensions.audioSkipped()?.let { AppLog.d("audio: $it, Spotify shuffles the list") }
        }
        if (first != null) {
            val ctx = SongPlayer.contextRegistry.contextFor(songs.first().url).orEmpty()
            val name = SongPlayer.contextRegistry.knownContextName(ctx)
            SongPlayer.extensionRouter.playThroughExtensions(
                trackId = first.spotifyTrackId,
                song = first,
                contextName = name,
                fallback = { shufflePlay(songs, askExtensions = false) },
                songs = songs,
                contextUri = ctx,
                spotifyFirst = false,
            ) { isLatest, _ ->
                ExtensionAudio.playList(songs, first, name, true, ctx, isLatest)
            }
            return
        }
        if (SongPlayer.extensionRouter.refusedWithoutAccountPlayer(songs.first().title, songs.first().spotifyTrackId)) return
        SongPlayer.extensionRouter.clearRoutingStateOnly()
        LocalPlayer.stop()
        val ctx = SongPlayer.contextRegistry.contextFor(songs.first().url)
        SongPlayer.skipController.cancelBurst()
        SongPlayer.spotifyWebBackend.intendPlaying()
        SongPlayer.spotifyWebBackend.transport {
            core.api.player.setShuffle(true)
            Log.d(SongPlayerConst.TAG, "shuffle-playing ${ctx ?: "a shuffled list"}: ${SongPlayer.skipController.queueTag()}")
            if (ctx == null) {
                val order = songs.shuffled().take(SHUFFLE_QUEUE_MAX)
                core.api.player.play(order.first().url)
                if (order.size > 1) core.api.player.addToQueue(order.drop(1).map { it.url })
            } else {
                core.api.player.play(ctx)
                if (NativeAudio.on && SongPlayer.connectController.activeDevice.value == null) return@transport
            }
            delay(1500)
            core.api.player.setShuffle(true)
        }
    }

    fun endSmartShuffle(ctx: String) {
        if (smartPlayed != ctx) return
        smartPlayed = null
        if (core.nowPlayingState.value.contextUri != ctx) return
        if (core.playing) restorePlainOrder(ctx) else plainOrderDue = ctx
    }

    fun tryRestorePlainOrderDue(): Boolean = plainOrderDue?.let { restorePlainOrder(it) } == true

    /** Plays the song now playing again in [ctx] as it was before the smart shuffle, where it is. */
    private fun restorePlainOrder(ctx: String): Boolean {
        plainOrderDue = null
        val uri = core.nowPlayingState.value.uri
        if (core.nowPlayingState.value.contextUri != ctx || uri.isBlank() || LocalPlayer.active.value) return false
        val song = if (core.isEpisodeUri(uri)) uri.removePrefix("spotify:") else uri
        Log.d(SongPlayerConst.TAG, "smart shuffle off: $ctx back in the list's order from $uri")
        SongPlayer.playSong(
            song,
            contextUri = ctx,
            order = plainOrder?.takeIf { it.first == ctx }?.second,
            positionMs = SongPlayer.getCurrentPosition(),
        )
        return true
    }

    /** Shuffle as the player shows it (Spotify's, or the local queue's). */
    fun isShuffleOn(): Boolean =
        if (LocalPlayer.active.value) LocalPlayer.shuffled else core.boundState?.shuffle?.value == true

    fun setShuffle(on: Boolean) {
        SongPlayer.activeTransportBackend().setShuffle(on)
    }

    /** Spotify's own shuffle, set on the page (Myspoti's, [AppShuffle], keeps it off). */
    fun setPageShuffle(on: Boolean) {
        shuffleWanted = on
        shuffleWantedUntil = SystemClock.elapsedRealtime() + SHUFFLE_HOLD_MS
        SongPlayer.spotifyWebBackend.command { core.api.player.setShuffle(on) }
    }

    fun applyStateShuffle(state: CurrentSongState, contextUri: String, uri: String, pageShuffle: Boolean) {
        val holding = SystemClock.elapsedRealtime() < shuffleWantedUntil
        if (holding && pageShuffle == shuffleWanted) shuffleWantedUntil = 0L
        val trusted = !holding || pageShuffle == shuffleWanted
        val dealt = AppShuffle.onPage(contextUri, uri, pageShuffle, trusted)
        if (trusted) state.shuffle.value = pageShuffle || dealt
    }

    fun setRepeat(on: Boolean) = setRepeatMode(if (on) 1 else 0)

    fun setRepeatMode(mode: Int) {
        SongPlayer.activeTransportBackend().setRepeatMode(mode)
    }

    fun setRepeatModeValue(mode: Int) {
        _repeatMode.value = mode
        core.boundState?.repeat?.value = mode != 0
    }

    fun applySpotifyRepeatMode(mode: Int) {
        Haptics.toggle(mode != 0)
        setRepeatModeValue(mode)
        repeatWanted = LocalRepeat.pageMode(mode)
        repeatWantedUntil = SystemClock.elapsedRealtime() + SHUFFLE_HOLD_MS
        SongPlayer.sessionStore.saveRepeat(mode)
        SongPlayer.spotifyWebBackend.command {
            core.api.player.setRepeat(Repeat.entries[LocalRepeat.pageMode(mode)])
        }
    }

    fun restoreRepeat(state: CurrentSongState) {
        val mode = SongPlayer.sessionStore.loadSavedRepeat() ?: return
        _repeatMode.value = mode
        state.repeat.value = mode != 0
        MyspotiRuntime.spotify.player.restoreRepeat(Repeat.entries[LocalRepeat.pageMode(mode)])
    }

    /** Off, the queue, the song for good, the song once, off. */
    fun cycleRepeat() = setRepeatMode((_repeatMode.value + 1) % 4)

    /** A manual move on a Spotify song cancels repeat once: it was for the song left. */
    fun cancelRepeatOnce(why: String) {
        if (_repeatMode.value != LocalRepeat.ONCE) return
        AppLog.d("repeat once: cancelled ($why), back to off")
        setRepeatMode(LocalRepeat.OFF)
    }

    fun handleRepeatOnceOnState(
        itemName: String,
        repeat: Repeat,
        trackChanged: Boolean,
        predicted: Long,
        lengthBefore: Long,
        reported: Long,
        seeking: Boolean,
    ) {
        if (repeat == Repeat.TRACK && _repeatMode.value == LocalRepeat.ONCE) {
            if (LocalRepeat.pageRestarted(!trackChanged, predicted, lengthBefore, reported)) {
                AppLog.d("repeat once: $itemName replayed, back to off")
                setRepeatMode(LocalRepeat.OFF)
            } else if (trackChanged && core.nowPlayingState.value.uri.isNotBlank() && !seeking) {
                AppLog.d("repeat once: cancelled ($itemName plays now), back to off")
                setRepeatMode(LocalRepeat.OFF)
            }
        }
    }

    fun applyStateRepeat(state: CurrentSongState, repeat: Repeat) {
        val repeatHeld = SystemClock.elapsedRealtime() < repeatWantedUntil
        if (repeatHeld && repeat.ordinal == repeatWanted) repeatWantedUntil = 0L
        if (!LocalPlayer.active.value && (!repeatHeld || repeat.ordinal == repeatWanted)) {
            if (!(repeat == Repeat.TRACK && _repeatMode.value == LocalRepeat.ONCE)) {
                _repeatMode.value = repeat.ordinal
            }
            state.repeat.value = repeat != Repeat.OFF
        }
    }

    fun setSpeed(speed: Double) {
        val clamped = round(speed.coerceIn(0.5, 3.5) * 20.0) / 20.0
        core.positionMs = SongPlayer.getCurrentPosition()
        core.positionAt = SystemClock.elapsedRealtime()
        _speed.value = clamped
        speedWanted = clamped
        speedWantedUntil = SystemClock.elapsedRealtime() + 4_000L
        SongPlayer.sessionStore.savePodcastSpeed(clamped)
        LocalPlayer.setEpisodeSpeed(clamped.toFloat())
        SongPlayer.spotifyWebBackend.command { core.api.player.setSpeed(clamped) }
        core.boundState?.let { SongPlayer.serviceBridge.pushNotification(null, it.likeState.value) }
    }

    fun applyStateSpeed(uri: String, rawSpeed: Double) {
        val reportedSpeed = rawSpeed.takeIf { it > 0.0 } ?: 1.0
        val epNow = core.isEpisodeUri(uri)
        if (epNow && lastAppliedEpisodeSpeedUri != uri) {
            lastAppliedEpisodeSpeedUri = uri
            val savedEpSpeed = SongPlayer.sessionStore.loadSavedPodcastSpeed()
            if (abs(savedEpSpeed - 1.0) >= 0.02 && abs(reportedSpeed - savedEpSpeed) >= 0.02) {
                _speed.value = savedEpSpeed
                speedWanted = savedEpSpeed
                speedWantedUntil = SystemClock.elapsedRealtime() + 4_000L
                LocalPlayer.setEpisodeSpeed(savedEpSpeed.toFloat())
                SongPlayer.spotifyWebBackend.command { core.api.player.setSpeed(savedEpSpeed) }
            } else {
                _speed.value = reportedSpeed
            }
        } else if (!epNow) {
            lastAppliedEpisodeSpeedUri = ""
            _speed.value = 1.0
        } else {
            val speedHeld = SystemClock.elapsedRealtime() < speedWantedUntil
            if (speedHeld && abs(reportedSpeed - speedWanted) < 0.02) speedWantedUntil = 0L
            if (!speedHeld) _speed.value = reportedSpeed
        }
    }

    /** Lands within the episode when skipping: Spotify refuses a position past the end. */
    fun skipBy(deltaMs: Long) {
        val duration = SongPlayer.getDuration()
        val target = (SongPlayer.getCurrentPosition() + deltaMs).coerceAtLeast(0L)
        SongPlayer.seekTo(if (duration > 0) target.coerceAtMost(duration - 1_000L) else target)
    }

    /**
     * A hidden song the player moved on to by itself is skipped. Songs picked by hand play; a run
     * of skips ends at the first song met twice, or at [HIDDEN_SKIPS_MAX], and that song then plays.
     */
    fun skipHidden(id: String, uri: String) {
        val byHand = uri == core.playedByHand
        if (!byHand) core.playedByHand = ""
        if (byHand || !HiddenSongs.isHidden(id)) {
            hiddenSkipped.clear()
            return
        }
        if (!hiddenSkipped.add(id) || hiddenSkipped.size > HIDDEN_SKIPS_MAX) {
            AppLog.d("hidden: only hidden songs left, $id plays")
            hiddenSkipped.clear()
            core.playedByHand = uri
            return
        }
        AppLog.d("hidden: $id skipped (not interested)")
        core.main.post {
            if (core.nowPlayingState.value.uri == uri && !LocalPlayer.active.value) {
                SongPlayer.next(by = "hidden song")
            }
        }
    }

    /**
     * "Not interested": the song is kept in a list on this phone (nothing goes to Spotify), taken
     * out of the queue, and skipped if it plays now. From then on lists skip it ([skipHidden]).
     */
    fun hideSong(song: SongsModel) {
        val id = song.spotifyTrackId
        if (id.isBlank()) return
        HiddenSongs.hide(Graph.app, song)
        Haptics.confirm()
        SongPlayer.queueManager.engineQueue.value
            .let { it.queued + it.nextUp }
            .filter { it.provider != SongPlayer.LOCAL && it.uri == SongPlayerConst.SPOTIFY_TRACK_PREFIX + id }
            .forEach(SongPlayer.queueManager::removeFromQueue)
        LocalPlayer.upcoming()
            .filter { LocalPlayer.spotifyIdOf(it.second) == id }
            .map { it.first }
            .sortedDescending()
            .forEach(LocalPlayer::remove)
        val playingNow = if (LocalPlayer.active.value) {
            LocalPlayer.current()?.let(LocalPlayer::spotifyIdOf) == id
        } else {
            core.trackIdOf(core.nowPlayingState.value.uri) == id
        }
        if (playingNow) SongPlayer.next(by = "not interested")
    }

    fun flushListen() {
        val s = listenSong ?: return
        if (listenRecorded || listenPlayedMs < ListenHistory.MIN_PLAYED_MS) return
        listenRecorded = true
        ListenHistory.record(
            ListenHistory.Listen(
                System.currentTimeMillis(),
                listenKey,
                s.title,
                s.singer,
                s.album,
                s.coverUri,
                listenPlayedMs,
                listenSource,
                ListenHistory.artistsOf(s.singer, s.artistIds),
            ),
        )
    }

    /** Adds the time played since the last call; records once past MIN_PLAYED_MS on pause or track change. */
    fun trackListen(key: String, song: SongsModel?, source: ListenHistory.Source, isPlaying: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (listenWasPlaying && listenTickAt > 0) listenPlayedMs += now - listenTickAt
        if (key != listenKey) {
            flushListen()
            listenKey = key
            listenSong = song
            listenSource = source
            listenPlayedMs = 0
            listenRecorded = false
        } else if (!isPlaying) {
            flushListen()
        }
        listenTickAt = now
        listenWasPlaying = isPlaying
    }

    fun resetForAccountChange() {
        AppShuffle.forget()
        plainOrderDue = null
        _repeatMode.value = LocalRepeat.OFF
        core.boundState?.let {
            it.shuffle.value = false
            it.repeat.value = false
        }
    }
}
