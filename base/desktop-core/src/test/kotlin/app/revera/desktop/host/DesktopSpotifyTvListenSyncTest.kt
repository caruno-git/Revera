/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.ArtistRef
import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.SyncTrack
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopPlaybackAdapters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DesktopSpotifyTvListenSyncTest {

    @Test
    fun mutedSpotifyTvMirrorPlaysAlongsideHiResExtensionAndStopsWhenToggleOff(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val logger = RecordingDesktopLogger()
        val fakeTransport = FakeMirrorTransport()
        val mirrorFlow = MutableStateFlow<SpotifyTvMirrorTransport?>(fakeTransport)
        val http = OkHttpClient()
        val tokenProvider = SpotifyDirectTokenProvider(http, File(tmpDir.toFile(), "totp.json"), logger)
        val directHost = DirectSpotifyBridgeHost(tokenProvider, logger, scope)
        val api = SpotifyApi(directHost, scope, http)
        val bridge = DesktopListenSyncBridge.withMirrorTransport(
            scope = scope,
            logger = logger,
            mirrorFlow = mirrorFlow,
        )
        val trackUri = "spotify:track:7BtajZvJRI3xAFNFbRb2HJ"
        var currentLocal: LocalNow? = LocalNow(
            track = SyncTrack(ids = mapOf("spotify" to "7BtajZvJRI3xAFNFbRb2HJ"), title = "we were in the bar", artists = listOf("overtonight"), durationMs = 180_000L),
            live = true,
            playing = true,
            positionMs = 1_200L,
            durationMs = 180_000L,
            buffering = false,
            audible = true,
            rate = 1f,
            contextUri = "spotify:playlist:3ooskW1EpPmmdGuxIz4Ih5",
        )
        var enabledFlag = true
        val syncHost = object : ListenSyncHost {
            override fun local(): LocalNow? = currentLocal
            override fun queued(): List<SyncTrack> = emptyList()
            override val localActive: Boolean get() = currentLocal != null
            override val routing: Boolean get() = false
            override val enabled: Boolean get() = enabledFlag
            override val dataSaver: Boolean get() = false
            override val engineIntended: Boolean get() = false
            override fun pause() = Unit
            override fun resume() = Unit
            override fun seekTo(ms: Long) = Unit
            override fun next() = Unit
            override fun previous() = Unit
            override fun stop() = Unit
            override fun playRemotePick(item: NowPlaying, contextUri: Uri?, positionMs: Long) = Unit
            override fun playHereAgain() = Unit
            override fun syncRunning(on: Boolean) = Unit
            override fun log(line: String) = Unit
        }

        try {
            bridge.attachHost(syncHost)
            bridge.bindSpotify(api)
            bridge.setEnabled(true)

            bridge.onLocal(requireNotNull(currentLocal))

            assertTrue(awaitUntil { fakeTransport.playMirrorCalls.isNotEmpty() }, "Expected muted Spotify TV mirror play")
            assertTrue(fakeTransport.localMute, "Spotify TV mirror must always be strictly muted")
            assertTrue(fakeTransport.mirroring)
            assertEquals(trackUri, fakeTransport.playMirrorCalls.first().second)

            // Pause on Hi-Res engine pauses muted background Spotify mirror.
            val pausedLocal = requireNotNull(currentLocal).copy(playing = false, audible = false, positionMs = 12_000L)
            currentLocal = pausedLocal
            bridge.onLocal(pausedLocal)
            assertTrue(awaitUntil { fakeTransport.pauseCalls.get() >= 1 }, "Expected mirror pause on local pause")

            // Turning Listen Sync toggle off stops mirroring cleanly.
            enabledFlag = false
            bridge.setEnabled(false)
            assertTrue(awaitUntil { !bridge.status.value.running && !fakeTransport.mirroring })
            assertFalse(fakeTransport.localMute)
        } finally {
            bridge.close()
            directHost.close()
            scope.cancel()
        }
    }

    @Test
    fun spotifyTvDrmErrorFeedsLicenceStormGuardInListenSyncBridge(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val logger = RecordingDesktopLogger()
        val fakeTransport = FakeMirrorTransport()
        val mirrorFlow = MutableStateFlow<SpotifyTvMirrorTransport?>(fakeTransport)
        val http = OkHttpClient()
        val tokenProvider = SpotifyDirectTokenProvider(http, File(tmpDir.toFile(), "totp.json"), logger)
        val directHost = DirectSpotifyBridgeHost(tokenProvider, logger, scope)
        val api = SpotifyApi(directHost, scope, http)
        val bridge = DesktopListenSyncBridge.withMirrorTransport(
            scope = scope,
            logger = logger,
            mirrorFlow = mirrorFlow,
        )
        val syncHost = object : ListenSyncHost {
            override fun local(): LocalNow? = null
            override fun queued(): List<SyncTrack> = emptyList()
            override val localActive: Boolean = false
            override val routing: Boolean = false
            override val enabled: Boolean = true
            override val dataSaver: Boolean = false
            override val engineIntended: Boolean = false
            override fun pause() = Unit
            override fun resume() = Unit
            override fun seekTo(ms: Long) = Unit
            override fun next() = Unit
            override fun previous() = Unit
            override fun stop() = Unit
            override fun playRemotePick(item: NowPlaying, contextUri: Uri?, positionMs: Long) = Unit
            override fun playHereAgain() = Unit
            override fun syncRunning(on: Boolean) = Unit
            override fun log(line: String) = Unit
        }
        try {
            bridge.attachHost(syncHost)
            bridge.bindSpotify(api)
            delay(40)
            fakeTransport.emitDrmError(
                SpotifyTvDrmError(429, "cdp_license_http_429", "spotify:track:7BtajZvJRI3xAFNFbRb2HJ", 300L),
            )
            assertTrue(awaitUntil { bridge.licenceGuard.snapshot().failureCount >= 1 })
            assertTrue(bridge.licenceGuard.isLicenceLimited())
        } finally {
            bridge.close()
            directHost.close()
            scope.cancel()
        }
    }

    @Test
    fun toLocalNowMapsHiResAndExtensionStreamsWithContextAndExcludesLocalFiles() {
        val track = DesktopAudioTrack(
            id = "7BtajZvJRI3xAFNFbRb2HJ",
            uri = "spotify:track:7BtajZvJRI3xAFNFbRb2HJ",
            title = "we were in the bar",
            artist = "overtonight",
            durationMs = 158_000L,
            source = DesktopTrackSource.EXTENSION,
            sourceExtensionId = "revera.builtin.lossless",
        )
        val nextTrack = track.copy(id = "6xuU641VsO42KonLF0A4mb", uri = "spotify:track:6xuU641VsO42KonLF0A4mb", title = "next")
        val state = DesktopPlaybackState(
            currentTrack = track,
            isPlaying = true,
            positionMs = 5_000L,
            durationMs = 158_000L,
            queue = listOf(track, nextTrack),
            queueIndex = 0,
        )
        val localNow = DesktopPlaybackAdapters.toLocalNow(state, speed = 1f, contextUri = "spotify:collection:tracks")
        assertNotNull(localNow)
        assertEquals("spotify:collection:tracks", localNow!!.contextUri)
        assertEquals("6xuU641VsO42KonLF0A4mb", localNow.next?.ids?.get("spotify"))

        val localFileState = state.copy(currentTrack = track.copy(source = DesktopTrackSource.LOCAL_FILE))
        assertNull(DesktopPlaybackAdapters.toLocalNow(localFileState, speed = 1f))
        val downloadState = state.copy(currentTrack = track.copy(source = DesktopTrackSource.DOWNLOAD))
        assertNull(DesktopPlaybackAdapters.toLocalNow(downloadState, speed = 1f))
    }

    @Test
    fun listenSyncNeverMutesOrPlaysMirrorDuringLicenceBackoffOrRemoteSpotifyPlayback(@TempDir tmpDir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val logger = RecordingDesktopLogger()
        val fakeTransport = FakeMirrorTransport()
        val mirrorFlow = MutableStateFlow<SpotifyTvMirrorTransport?>(fakeTransport)
        val http = OkHttpClient()
        val tokenProvider = SpotifyDirectTokenProvider(http, File(tmpDir.toFile(), "totp.json"), logger)
        val directHost = DirectSpotifyBridgeHost(tokenProvider, logger, scope)
        val api = SpotifyApi(directHost, scope, http)
        val bridge = DesktopListenSyncBridge.withMirrorTransport(
            scope = scope,
            logger = logger,
            mirrorFlow = mirrorFlow,
        )
        val localNow = LocalNow(
            track = SyncTrack(ids = mapOf("spotify" to "7BtajZvJRI3xAFNFbRb2HJ"), title = "we were in the bar", artists = listOf("overtonight"), durationMs = 180_000L),
            live = true,
            playing = true,
            positionMs = 1_500L,
            durationMs = 180_000L,
            buffering = false,
            audible = true,
            rate = 1f,
            contextUri = "spotify:playlist:3ooskW1EpPmmdGuxIz4Ih5",
        )
        var remoteActive = true
        val syncHost = object : ListenSyncHost {
            override fun local(): LocalNow? = if (remoteActive) null else localNow
            override fun queued(): List<SyncTrack> = emptyList()
            override val localActive: Boolean get() = !remoteActive
            override val routing: Boolean get() = false
            override val enabled: Boolean get() = true
            override val dataSaver: Boolean get() = false
            override val engineIntended: Boolean get() = remoteActive
            override fun pause() = Unit
            override fun resume() = Unit
            override fun seekTo(ms: Long) = Unit
            override fun next() = Unit
            override fun previous() = Unit
            override fun stop() = Unit
            override fun playRemotePick(item: NowPlaying, contextUri: Uri?, positionMs: Long) = Unit
            override fun playHereAgain() = Unit
            override fun syncRunning(on: Boolean) = Unit
            override fun log(line: String) = Unit
        }
        try {
            bridge.attachHost(syncHost)
            bridge.bindSpotify(api)
            bridge.setEnabled(true)

            // 1) While direct Spotify TV playback is active, ListenSync must never mute or mirror.
            bridge.onLocal(localNow)
            delay(1_200)
            assertTrue(fakeTransport.playMirrorCalls.isEmpty())
            assertFalse(fakeTransport.localMute)

            // 2) Even when switching to native engine, active 429 licence backoff blocks mirror plays.
            remoteActive = false
            bridge.recordLicenceFailure(429, "cdp_license_http_429")
            bridge.onLocal(localNow)
            delay(1_200)
            assertTrue(fakeTransport.playMirrorCalls.isEmpty())
            assertFalse(fakeTransport.localMute)
        } finally {
            bridge.close()
            directHost.close()
            scope.cancel()
        }
    }

    private class FakeMirrorTransport : SpotifyTvMirrorTransport {
        private val _ready = MutableStateFlow(true)
        override val ready: StateFlow<Boolean> = _ready.asStateFlow()
        private val _state = MutableStateFlow<PlayerState?>(null)
        override val state: StateFlow<PlayerState?> = _state.asStateFlow()
        private val _queue = MutableStateFlow<Queue?>(null)
        override val queue: StateFlow<Queue?> = _queue.asStateFlow()
        private val _drmErrors = MutableSharedFlow<SpotifyTvDrmError>(extraBufferCapacity = 8)
        override val drmErrors: SharedFlow<SpotifyTvDrmError> = _drmErrors.asSharedFlow()

        @Volatile override var localMute: Boolean = false
        @Volatile override var mirroring: Boolean = false

        val playMirrorCalls = CopyOnWriteArrayList<Triple<Uri, Uri?, Long>>()
        val pauseCalls = AtomicInteger(0)

        fun emitDrmError(err: SpotifyTvDrmError) {
            _drmErrors.tryEmit(err)
        }

        override suspend fun setLocalMute(on: Boolean) {
            localMute = on
        }

        override suspend fun setMirroring(on: Boolean) {
            mirroring = on
        }

        override suspend fun playMirror(contextUri: Uri, trackUri: Uri?, positionMs: Long) {
            localMute = true
            mirroring = true
            playMirrorCalls += Triple(contextUri, trackUri, positionMs)
            val uri = trackUri ?: contextUri
            val item = NowPlaying(
                kind = ItemKind.TRACK,
                uri = uri,
                uid = null,
                name = "Mirrored Track",
                artists = listOf(ArtistRef("spotify:artist:1", "Artist")),
                album = null,
                imageUrl = null,
                durationMs = 180_000L,
            )
            _state.value = PlayerState(
                item = item,
                contextUri = contextUri,
                isPaused = false,
                isBuffering = false,
                positionMs = positionMs,
                timestampMs = System.currentTimeMillis(),
                speed = 1.0,
                shuffle = false,
                repeat = Repeat.OFF,
                restrictions = PlayerRestrictions(),
            )
        }

        override suspend fun pause() {
            pauseCalls.incrementAndGet()
            _state.value = _state.value?.copy(isPaused = true)
        }

        override suspend fun resume() {
            _state.value = _state.value?.copy(isPaused = false)
        }

        override suspend fun seek(positionMs: Long) {
            _state.value = _state.value?.copy(positionMs = positionMs)
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(15)
        }
        return predicate()
    }
}
