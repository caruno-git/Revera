/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PlaybackService
import app.myspoti.spotify.TransferAfterAd
import com.music.spotui.connect.RemoteAdMute
import com.music.spotui.connect.SonosLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Manages Spotify Connect device discovery, active remote tracking, playback transfer,
 * takeover pull-back, and remote volume synchronization.
 */
internal class SongPlayerConnectController(private val core: SongPlayerState) {

    private companion object {
        const val CHOSEN_PREFS = "myspoti_connect_choice"
        const val CHOSEN_KEEP_MS = 24 * 3600_000L
        const val AUTO_PULL_MS = 60_000L
        /** After pulling playback back, the page needs a moment before it takes commands. */
        const val PULL_BACK_SETTLE_MS = 600L
        const val PULL_BACK_WAIT_MS = 6_000L
        const val DEVICES_WAIT_MS = 2_000L
        const val DISCOVERY_WAIT_MS = 800L
        /**
         * How long the device list read by [takeBackPlayback] is trusted. Long enough that a burst of
         * taps pays for it once, short enough that a device taking playback in between is noticed.
         */
        const val DEVICES_FRESH_MS = 10_000L
    }

    private val _activeDevice = mutableStateOf<SongPlayer.ConnectDevice?>(null)
    /** The device currently playing, when known and not this one. */
    val activeDevice: State<SongPlayer.ConnectDevice?> get() = _activeDevice

    private var deviceRefreshJob: Job? = null

    /**
     * The other device picked in Myspoti to play on; null: this phone. Kept over a restart of the
     * app (a day at most): forgotten, the first skip after the app came back took the device for one
     * that took playback by itself and pulled the music back to the phone (B12).
     */
    private var chosenRemote: String?
        get() {
            if (!chosenLoaded) {
                chosenLoaded = true
                chosen = runCatching {
                    val p = chosenPrefs()
                    p.getString("device", null)?.takeIf { System.currentTimeMillis() - p.getLong("at", 0L) < CHOSEN_KEEP_MS }
                }.getOrNull()
            }
            return chosen
        }
        set(value) {
            chosenLoaded = true
            chosen = value
            runCatching {
                chosenPrefs().edit()
                    .putString("device", value)
                    .putLong("at", System.currentTimeMillis())
                    .apply()
            }
        }

    @Volatile private var chosen: String? = null
    @Volatile private var chosenLoaded = false

    private fun chosenPrefs(): SharedPreferences =
        Graph.app.getSharedPreferences(CHOSEN_PREFS, Context.MODE_PRIVATE)

    /** [chosenRemote], read by RemoteAdMute (only that device's ads are muted). */
    val chosenRemoteId: String? get() = chosenRemote

    /** When [takeBackPlayback] last read the device list; 0 = never read (read it now). */
    @Volatile private var devicesFreshUntil = 0L
    /** Debounce for a device that took playback while we were listening here. */
    @Volatile private var lastAutoPullAt = 0L

    /** Volume (0..100) of the device that plays, as last reported. State: the player's volume bar follows it. */
    private val _remoteVolume = mutableIntStateOf(100)
    val remoteVolume: Int get() = _remoteVolume.intValue
    @Volatile private var volumeHoldUntil = 0L
    /**
     * The device [remoteVolume] is the level of (reported by it, or set by the user while it played);
     * null: the first 100 %, never any device's.
     */
    @Volatile private var remoteVolumeOf: String? = null

    /** A transfer asked during an ad waits for its end (the page refuses commands meanwhile). */
    private val transferAfterAd by lazy {
        TransferAfterAd(core.scope, MyspotiRuntime.spotify.player.adPlaying, log = { AppLog.d("connect: $it") })
    }

    /**
     * The newest volume asked for, sent one at a time by [volumeSender]. A drag on the player's
     * volume bar asks for dozens of levels a second: sent each in its own command they could
     * reach the device out of order and leave it on an older level.
     */
    private val volumeToSend = MutableStateFlow<Int?>(null)
    private val volumeSender by lazy {
        core.scope.launch {
            volumeToSend.collect { v ->
                if (v != null) {
                    runCatching {
                        // Another device plays: its own volume, as Spotify's apps set it; else (or refused) the page's.
                        val target = _activeDevice.value?.id
                        val sent = target != null && runCatching {
                            MyspotiRuntime.spotify.devices.setVolume(target, v / 100.0)
                        }.onFailure {
                            if (it is CancellationException) throw it
                            Log.w(SongPlayerConst.TAG, "device volume failed: ${it.message}")
                        }.getOrDefault(false)
                        if (!sent) core.api.player.setVolume(v / 100.0)
                    }.onFailure {
                        if (it is CancellationException) throw it
                        Log.w(SongPlayerConst.TAG, "volume failed: ${it.message}")
                    }
                }
            }
        }
    }

    fun clearActiveDevice() {
        _activeDevice.value = null
    }

    fun markLocalPlaybackDevice() {
        _activeDevice.value = null
        MyspotiRuntime.spotify.player.remoteControl = false
    }

    fun refreshDevice() {
        deviceRefreshJob?.cancel()
        deviceRefreshJob = core.scope.launch {
            delay(450)
            try {
                core.api.devices.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch
            }
            val active = core.api.devices.devices.value.firstOrNull { it.active }
            _activeDevice.value = active?.takeIf { !it.local }?.let {
                SongPlayer.ConnectDevice(it.id, it.name, it.type, false, true)
            }
            MyspotiRuntime.spotify.player.remoteControl = _activeDevice.value != null
            // A negative volume is a device with a fixed one (Web Player: disable_volume): not 0 %.
            // Nor the 0 of a device muted for an ad (RemoteAdMute): the bar keeps the user's level.
            active?.volume?.takeIf { it >= 0 }?.let {
                if (SystemClock.elapsedRealtime() > volumeHoldUntil && !RemoteAdMute.muting) {
                    _remoteVolume.intValue = (it * 100).toInt().coerceIn(0, 100)
                    remoteVolumeOf = active.id
                }
            }
            PlaybackService.setPlaybackDevice(_activeDevice.value != null, remoteVolume)
            // A device took playback without being picked here: on the next track change bring it
            // back instead of leaving the screen on the last song. A transfer alone does not change
            // play/pause, so this cannot start music the user had paused.
            if (_activeDevice.value != null && chosenRemote == null && NativeAudio.on &&
                SystemClock.elapsedRealtime() - lastAutoPullAt > AUTO_PULL_MS
            ) {
                lastAutoPullAt = SystemClock.elapsedRealtime()
                takeBackPlayback()
            }
        }
    }

    /** Devices of the account, this phone first. */
    suspend fun devices(): List<SongPlayer.ConnectDevice> {
        // What the Web Player's own picker does when it opens: it asks Spotify to look for devices again.
        withTimeoutOrNull(DISCOVERY_WAIT_MS) {
            runCatching { MyspotiRuntime.spotify.raw.service("ConnectDiscoveryAPI", "startActiveDiscovery") }
                .onFailure { if (it is CancellationException) throw it }
        }
        runCatching { core.api.devices.refresh() }
            .onFailure { if (it is CancellationException) throw it }
        val list = core.api.devices.devices.value.map {
            SongPlayer.ConnectDevice(it.id, it.name, it.type, it.local, it.active)
        }.sortedWith(compareByDescending<SongPlayer.ConnectDevice> { it.isSelf }.thenBy { it.name })
        _activeDevice.value = list.firstOrNull { it.isActive && !it.isSelf }
        // Kinds only (no names or ids): a report that says "no speaker" shows whether Spotify listed one.
        AppLog.d("connect: picker lists ${list.size} devices (${list.joinToString { it.type.lowercase() }})")
        return list
    }

    /**
     * Another device took playback without being picked here (the Spotify app opened on the
     * same account, for instance): Myspoti's play, skip and previous then drove that device,
     * where a free account's commands are refused. The music comes back to this phone first.
     */
    suspend fun takeBackPlayback() {
        // Unconditional read keeps "a device that took playback is pulled back at once"
        // (measured 8-36 ms from the page's cache); DEVICES_FRESH_MS retained as candidate cleanup.
        devicesFreshUntil = 0L
        val started = System.currentTimeMillis()
        withTimeoutOrNull(DEVICES_WAIT_MS) {
            runCatching { core.api.devices.refresh() }
                .onFailure { if (it is CancellationException) throw it }
        }
        Log.i(SongPlayerConst.TAG, "device list read in ${System.currentTimeMillis() - started} ms")
        val active = core.api.devices.devices.value.firstOrNull { it.active }
        _activeDevice.value = active?.takeIf { !it.local }?.let {
            SongPlayer.ConnectDevice(it.id, it.name, it.type, false, true)
        }
        MyspotiRuntime.spotify.player.remoteControl = _activeDevice.value != null
        val remote = _activeDevice.value ?: return
        if (remote.id == chosenRemote) return
        // A Jam joined here: the music plays on the host's device and the commands go to it.
        if (core.api.jam.session.value == null) {
            withTimeoutOrNull(1_500) {
                runCatching { core.api.jam.refresh() }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
        if (remote.id.startsWith("social-connect") || core.api.jam.session.value?.isHost == false) {
            Log.i(SongPlayerConst.TAG, "playback on ${remote.name} in a Jam: left there")
            return
        }
        Log.i(SongPlayerConst.TAG, "playback taken by ${remote.name}: pulled back here")
        val before = core.api.player.state.value?.let { s ->
            s.item?.uri?.let { uri -> uri to s.positionAt(System.currentTimeMillis()) }
        }
        val pulled = withTimeoutOrNull(PULL_BACK_WAIT_MS) {
            runCatching { core.api.devices.pullHere() }
                .onFailure { if (it is CancellationException) throw it }
        }
        devicesFreshUntil = 0L
        if (pulled?.isSuccess != true) {
            Log.w(SongPlayerConst.TAG, "pull here failed: ${pulled?.exceptionOrNull()?.message ?: "no answer"}")
        }
        if (pulled == null) {
            Log.w(SongPlayerConst.TAG, "pull here hangs: player page reloaded")
            AppLog.d("pull here hangs (no answer in ${PULL_BACK_WAIT_MS / 1000} s): player page reloaded")
            MyspotiRuntime.spotify.player.reloadPage()
        }
        _activeDevice.value = null
        MyspotiRuntime.spotify.player.remoteControl = false
        PlaybackService.setPlaybackDevice(false, remoteVolume)
        delay(PULL_BACK_SETTLE_MS)
        // Same item but an earlier position: the page restarted it. Put the listener back where they were.
        before?.let { (uri, pos) ->
            val now = core.api.player.state.value
            val at = now?.positionAt(System.currentTimeMillis()) ?: return@let
            if (now.item?.uri == uri && pos > 3_000 && at < pos - 3_000) {
                Log.i(SongPlayerConst.TAG, "playback came back at $at ms on the same item: back to $pos ms")
                runCatching { core.api.player.seek(pos) }
                    .onFailure { if (it is CancellationException) throw it }
            } else {
                Log.i(SongPlayerConst.TAG, "playback came back at $at ms (item ${now.item?.uri})")
            }
        }
    }

    /**
     * Move playback to [device] (Spotify Connect transfer). During an ad, once it is over: with the
     * song and the place that play then ([transferNow] reads them when it runs).
     */
    fun transferTo(device: SongPlayer.ConnectDevice) {
        SongPlayer.extensionRouter.invalidateHandoff()
        Haptics.confirm()
        if (!MyspotiRuntime.isStarted) {
            transferNow(device)
            return
        }
        if (transferAfterAd.run(device.name) { transferNow(device) }) {
            core.main.post {
                Toast.makeText(
                    Graph.app,
                    Graph.app.getString(R.string.connect_after_ad, device.name),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun transferNow(device: SongPlayer.ConnectDevice) {
        chosenRemote = if (device.isSelf) null else device.id
        _activeDevice.value = if (device.isSelf) null else device
        MyspotiRuntime.spotify.player.remoteControl = !device.isSelf
        if (!device.isSelf) NativeAudio.leaveForRemoteDevice(device.name)
        // A downloaded or streamed song plays in Myspoti's own player, which no other device can
        // reach: the device gets the same Spotify song, list and place, played by Spotify.
        val trackId = core.currentTrackId
        val webSource = YtmWebPlayback.isSource
        if (device.isSelf && webSource) return
        if (!device.isSelf && (LocalPlayer.active.value || webSource) && trackId.isNotBlank()) {
            val track = SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId
            val context = (if (webSource) core.nowPlayingState.value.contextUri else LocalPlayer.contextUri)
                .ifBlank { track }
            val at = if (webSource) SongPlayer.getCurrentPosition() else LocalPlayer.position()
            val wasPlaying = if (webSource) YtmWebPlayback.playWhenReady else LocalPlayer.isPlaying()
            Log.i(SongPlayerConst.TAG, "local song to ${device.name}: $track in $context at $at ms")
            AccountSync.listen.leaving(device.name)
            if (webSource) YtmWebPlayback.stop()
            LocalPlayer.stop()
            SongPlayer.spotifyWebBackend.command(onFailure = { transferFailed(device) }) {
                if (webSource) YtmWebPlayback.awaitStopped()
                core.api.devices.transfer(device.id)
                core.api.player.play(context, trackUri = track.takeIf { it != context }, positionMs = at)
                if (!wasPlaying) {
                    core.api.player.pause()
                } else {
                    SonosLocal.afterTransfer(device.id, device.name, true)
                }
            }
            return
        }
        val wanted = SongPlayer.isPlaying()
        SongPlayer.spotifyWebBackend.command(onFailure = { transferFailed(device) }) {
            if (device.isSelf) {
                core.api.devices.pullHere()
            } else {
                core.api.devices.transfer(device.id)
                // A Sonos may take the song and stay paused: its own play is pressed then.
                SonosLocal.afterTransfer(device.id, device.name, wanted)
            }
        }
    }

    private fun transferFailed(device: SongPlayer.ConnectDevice) {
        if (device.isSelf || chosenRemote != device.id) return
        chosenRemote = null
        _activeDevice.value = null
        core.main.post {
            Toast.makeText(
                Graph.app,
                Graph.app.getString(R.string.cast_failed, device.name),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** [remoteVolume] when it is [deviceId]'s own level, else null (RemoteAdMute never restores a guess). */
    fun knownRemoteVolume(deviceId: String): Int? = remoteVolume.takeIf { remoteVolumeOf == deviceId }

    /** Set the volume of the device that plays (volume keys, system slider, the player's volume bar). */
    fun setRemoteVolume(volume: Int) {
        _remoteVolume.intValue = volume.coerceIn(0, 100)
        remoteVolumeOf = _activeDevice.value?.id
        volumeHoldUntil = SystemClock.elapsedRealtime() + 1500
        volumeSender
        // A device muted for an ad is at 0 whatever the bar says: the same level as the last one sent
        // would not go out through [volumeToSend], so it is sent here.
        if (RemoteAdMute.userSetVolume()) {
            val v = remoteVolume
            core.scope.launch {
                runCatching { core.api.player.setVolume(v / 100.0) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
        volumeToSend.value = remoteVolume
        PlaybackService.setPlaybackDevice(_activeDevice.value != null, remoteVolume)
    }

    fun clearSession() {
        _activeDevice.value = null
        if (MyspotiRuntime.isStarted) MyspotiRuntime.spotify.player.remoteControl = false
        // The Connect device picked was the account's that leaves: the next one starts on this phone.
        chosenRemote = null
    }
}
