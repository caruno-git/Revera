/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.Device
import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Uri
import app.myspoti.spotify.sync.SyncPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Minimal mirror transport abstraction over [DesktopSpotifyTvPlayer] so [DesktopSpotifyTvSyncPage]
 * and [DesktopListenSyncBridge] can be exercised in unit tests without spawning Chromium.
 */
internal interface SpotifyTvMirrorTransport {
    val ready: StateFlow<Boolean>
    val state: StateFlow<PlayerState?>
    val queue: StateFlow<Queue?>
    val drmErrors: SharedFlow<SpotifyTvDrmError>
    val localMute: Boolean
    val mirroring: Boolean

    suspend fun setLocalMute(on: Boolean)
    suspend fun setMirroring(on: Boolean)
    suspend fun playMirror(contextUri: Uri, trackUri: Uri?, positionMs: Long)
    suspend fun pause()
    suspend fun resume()
    suspend fun seek(positionMs: Long)
}

internal class DesktopSpotifyTvPlayerMirrorTransport(
    private val player: DesktopSpotifyTvPlayer,
) : SpotifyTvMirrorTransport {
    override val ready: StateFlow<Boolean> get() = player.ready
    override val state: StateFlow<PlayerState?> get() = player.state
    override val queue: StateFlow<Queue?> get() = player.queue
    override val drmErrors: SharedFlow<SpotifyTvDrmError> get() = player.drmErrors
    override val localMute: Boolean get() = player.localMute
    override val mirroring: Boolean get() = player.mirroring

    override suspend fun setLocalMute(on: Boolean) = player.setLocalMute(on)
    override suspend fun setMirroring(on: Boolean) = player.setMirroring(on)
    override suspend fun playMirror(contextUri: Uri, trackUri: Uri?, positionMs: Long) =
        player.playMirror(contextUri, trackUri, positionMs)
    override suspend fun pause() = player.pause()
    override suspend fun resume() = player.resume()
    override suspend fun seek(positionMs: Long) = player.seek(positionMs)
}

/**
 * [SyncPage] backed by the hidden Slim Chromium Spotify TV Harmony worker so [SpotifyListenSync]
 * can play the matching Spotify track completely muted alongside Hi-Res Lossless / SoundCloud /
 * YouTube Music / extension playback to keep Spotify's algorithm, Recently Played, and Wrapped
 * updated.
 */
internal class DesktopSpotifyTvSyncPage(
    private val transportFlow: StateFlow<SpotifyTvMirrorTransport?>,
    scope: CoroutineScope,
    private val licenceLimited: () -> Boolean = { false },
    private val licenceRefused: (Long) -> Boolean = { false },
    private val canMirror: () -> Boolean = { true },
    private val onDrmError: ((SpotifyTvDrmError) -> Unit)? = null,
) : SyncPage {
    private val _ready = MutableStateFlow(false)
    override val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _adPlaying = MutableStateFlow(false)
    override val adPlaying: StateFlow<Boolean> = _adPlaying.asStateFlow()

    override fun adDueAfter(): String? = null

    override val joined: StateFlow<Boolean> get() = ready
    override val joinReported: Boolean = false

    private val _playsElsewhere = MutableStateFlow(false)
    override val playsElsewhere: StateFlow<Boolean> = _playsElsewhere.asStateFlow()

    private val _state = MutableStateFlow<PlayerState?>(null)
    override val state: StateFlow<PlayerState?> = _state.asStateFlow()

    private val _queue = MutableStateFlow<Queue?>(null)
    override val queue: StateFlow<Queue?> = _queue.asStateFlow()

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    override val keepsQueue: Boolean = false

    override val localMute: Boolean
        get() = transportFlow.value?.localMute == true

    init {
        scope.launch {
            transportFlow.collectLatest { tv ->
                if (tv == null) {
                    _ready.value = false
                    _adPlaying.value = false
                    _state.value = null
                    _queue.value = null
                    return@collectLatest
                }
                launch { tv.ready.collect { _ready.value = it } }
                launch {
                    tv.state.collect { st ->
                        val isAd = st?.item?.kind == ItemKind.AD ||
                            st?.item?.uri?.startsWith("spotify:ad:") == true
                        _adPlaying.value = isAd
                        if (tv.mirroring) {
                            _state.value = st
                        }
                    }
                }
                launch {
                    tv.queue.collect { q ->
                        if (tv.mirroring) _queue.value = q
                    }
                }
                launch {
                    tv.drmErrors.collect { err -> onDrmError?.invoke(err) }
                }
            }
        }
    }

    override fun licenceLimited(): Boolean = licenceLimited.invoke()

    override fun licenceRefusedWithin(ms: Long): Boolean = licenceRefused(ms)

    override suspend fun refreshDevices() = Unit

    override suspend fun pullHere() = Unit

    override suspend fun setMirroring(on: Boolean) {
        if (on && (!canMirror() || licenceLimited())) return
        transportFlow.value?.setMirroring(on)
        if (!on) {
            _state.value = null
            _queue.value = null
        }
    }

    override suspend fun setLocalMute(on: Boolean) {
        if (on && (!canMirror() || licenceLimited())) return
        transportFlow.value?.setLocalMute(on)
    }

    override suspend fun play(contextUri: Uri, trackUri: Uri?, positionMs: Long) {
        if (!canMirror() || licenceLimited()) return
        val tv = transportFlow.value ?: return
        val target = trackUri?.takeIf { it.startsWith("spotify:track:") }
            ?: contextUri.takeIf { it.startsWith("spotify:track:") }
            ?: return
        tv.playMirror(contextUri = target, trackUri = target, positionMs = positionMs)
    }

    override suspend fun pause() {
        if (!canMirror()) return
        val tv = transportFlow.value ?: return
        if (tv.mirroring || tv.localMute) tv.pause()
    }

    override suspend fun resume() {
        if (!canMirror() || licenceLimited()) return
        val tv = transportFlow.value ?: return
        if (tv.mirroring) tv.resume()
    }

    override suspend fun seek(positionMs: Long) {
        if (!canMirror() || licenceLimited()) return
        val tv = transportFlow.value ?: return
        if (tv.mirroring) tv.seek(positionMs)
    }

    override suspend fun skipTo(item: NowPlaying) {
        play(item.uri, trackUri = item.uri, positionMs = 0L)
    }

    override suspend fun addToQueue(uris: List<Uri>) = Unit

    override suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) = Unit

    override suspend fun removeFromQueue(items: List<NowPlaying>) = Unit
}
