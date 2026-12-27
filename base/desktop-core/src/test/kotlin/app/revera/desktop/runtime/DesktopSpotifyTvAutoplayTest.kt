/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.ArtistRef
import app.myspoti.api.ItemKind
import app.myspoti.api.MediaKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Player
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.api.sync.LocalNow
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopJamMode
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopSpotifyTvBridgeScript
import app.revera.desktop.host.DesktopSpotifyTvPlayer
import app.revera.desktop.host.RecordingDesktopLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DesktopSpotifyTvAutoplayTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun noEnqueueOrSkipDuringAdvertisementWhenQueueIsEmpty() = runTest {
        val player = FakeSpotifyTvPlayer()
        val recCalls = AtomicInteger(0)
        val driver = createDriver(this, DesktopAutoplaySessionState()) { _, _, _, _, _ ->
            recCalls.incrementAndGet()
            listOf(audioTrack("111111111111111111111a", "Recommended 1", "Artist R1"))
        }
        val adItem = nowPlaying("spotify:ad:promo01", "Sponsor Break", "Spotify", kind = ItemKind.AD)
        val adState = playerState(item = adItem, isPaused = false, repeat = Repeat.OFF)
        val emptyQueue = Queue(current = adItem, queued = emptyList(), nextUp = emptyList())
        player.emit(adState, emptyQueue)

        driver.onRemoteState(player, adState, emptyQueue)
        advanceUntilIdle()
        assertEquals(0, recCalls.get())
        assertTrue(player.addedQueues.isEmpty())

        assertFalse(driver.tryManualNextOrAutoplay(player))
        assertEquals(0, player.nextCalls.get())
        assertTrue(player.playCalls.isEmpty())
        assertTrue(player.addedQueues.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun protectsPlaylistAgainstPrematureQueueHijackWhileNonQueuedTracksRemain() = runTest {
        val player = FakeSpotifyTvPlayer()
        val recCalls = AtomicInteger(0)
        val driver = createDriver(this, DesktopAutoplaySessionState()) { _, _, _, _, _ ->
            recCalls.incrementAndGet()
            listOf(audioTrack("222222222222222222222a", "Auto A", "Artist A"))
        }
        val current = nowPlaying("spotify:track:p100000000000000000001", "P1", "Artist 1")
        val nextUp3 = listOf(
            nowPlaying("spotify:track:p200000000000000000002", "P2", "Artist 2", provider = "context"),
            nowPlaying("spotify:track:p300000000000000000003", "P3", "Artist 3", provider = null),
            nowPlaying("spotify:track:p400000000000000000004", "P4", "Artist 4", provider = "context"),
        )
        val st3 = playerState(item = current, next = nextUp3.first())
        val q3 = Queue(current = current, queued = emptyList(), nextUp = nextUp3)
        player.emit(st3, q3)
        driver.onRemoteState(player, st3, q3)
        advanceUntilIdle()
        assertEquals(0, recCalls.get())
        assertTrue(player.addedQueues.isEmpty())

        val nextUp2 = nextUp3.drop(1)
        val st2 = playerState(item = nextUp3.first(), next = nextUp2.first())
        val q2 = Queue(current = nextUp3.first(), queued = emptyList(), nextUp = nextUp2)
        player.emit(st2, q2)
        driver.onRemoteState(player, st2, q2)
        advanceUntilIdle()
        assertEquals(0, recCalls.get())
        assertTrue(player.addedQueues.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun prewarmsAtOneNonQueuedRemainingThenEnqueuesVerifiedSpotifyUrisAtZero() = runTest {
        val player = FakeSpotifyTvPlayer()
        val session = DesktopAutoplaySessionState()
        val recCalls = AtomicInteger(0)
        val valid1 = audioTrack("4uLU6hMCjMI75M1A2tKUQC", "Valid One", "Artist V1")
        val valid2 = audioTrack("7ouMYWpwJ422jRcDASZB7P", "Valid Two", "Artist V2")
        val invalidYtm = DesktopAudioTrack("dQw4w9WgXcQ", "ytmusic:track:dQw4w9WgXcQ", "Invalid YTM", "Other", source = DesktopTrackSource.YTMUSIC)
        val driver = createDriver(this, session) { _, _, _, _, _ ->
            recCalls.incrementAndGet()
            listOf(invalidYtm, valid1, valid2)
        }
        val t1 = nowPlaying("spotify:track:1111111111111111111111", "Track 1", "Seed Artist")
        val t2 = nowPlaying("spotify:track:2222222222222222222222", "Track 2", "Seed Artist")
        val prewarmState = playerState(item = t1, next = t2, contextUri = "spotify:playlist:pl1")
        val prewarmQueue = Queue(current = t1, queued = emptyList(), nextUp = listOf(t2))
        player.emit(prewarmState, prewarmQueue)

        driver.onRemoteState(player, prewarmState, prewarmQueue)
        advanceUntilIdle()
        assertEquals(1, recCalls.get())
        assertTrue(player.addedQueues.isEmpty())
        assertEquals(2, driver.prewarmedCountForTest())

        val lastState = playerState(item = t2, next = null, contextUri = "spotify:playlist:pl1")
        val lastQueue = Queue(current = t2, queued = emptyList(), nextUp = emptyList())
        player.emit(lastState, lastQueue)
        driver.onRemoteState(player, lastState, lastQueue)
        advanceUntilIdle()

        assertEquals(1, recCalls.get())
        assertEquals(listOf(listOf(valid1.uri, valid2.uri)), player.addedQueues)
        val excluded = session.excludeKeysSnapshot()
        assertTrue(excluded.contains("u:${valid1.uri.lowercase()}"))
        assertTrue(excluded.contains("u:${valid2.uri.lowercase()}"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun appendsContinuouslyAcrossThreeRoundsWithZeroDuplicateUris() = runTest {
        val player = FakeSpotifyTvPlayer()
        val session = DesktopAutoplaySessionState()
        val round = AtomicInteger(0)
        val seedTrack = audioTrack("0000000000000000000000", "Seed Song", "Seed Band")
        val roundTracks = listOf(
            listOf(seedTrack, audioTrack("111111111111111111111a", "Auto 1", "Band 1"), audioTrack("111111111111111111111b", "Auto 2", "Band 2"), audioTrack("111111111111111111111c", "Auto 3", "Band 3")),
            listOf(audioTrack("111111111111111111111b", "Auto 2", "Band 2"), audioTrack("222222222222222222222a", "Auto 4", "Band 4"), audioTrack("222222222222222222222b", "Auto 5", "Band 5"), audioTrack("222222222222222222222c", "Auto 6", "Band 6")),
            listOf(audioTrack("222222222222222222222a", "Auto 4", "Band 4"), audioTrack("333333333333333333333a", "Auto 7", "Band 7"), audioTrack("333333333333333333333b", "Auto 8", "Band 8"), audioTrack("333333333333333333333c", "Auto 9", "Band 9")),
        )
        val driver = createDriver(this, session) { _, _, _, _, _ -> roundTracks.getOrElse(round.getAndIncrement()) { emptyList() } }
        driver.onContextStarted("spotify:playlist:endless", listOf(seedTrack), 0)

        val npSeed = nowPlaying(seedTrack.uri, seedTrack.title, seedTrack.artist)
        val st1 = playerState(item = npSeed)
        val q1 = Queue(current = npSeed, queued = emptyList(), nextUp = emptyList())
        player.emit(st1, q1)
        driver.onRemoteState(player, st1, q1)
        advanceUntilIdle()
        assertEquals(1, player.addedQueues.size)
        assertEquals(3, player.queue.value?.nextUp?.size)

        val afterR1 = player.queue.value?.nextUp.orEmpty()
        val st2 = playerState(item = afterR1.first(), next = afterR1.getOrNull(1))
        val q2 = Queue(current = afterR1.first(), queued = emptyList(), nextUp = afterR1.drop(1))
        player.emit(st2, q2)
        driver.onRemoteState(player, st2, q2)
        advanceUntilIdle()
        assertEquals(2, player.addedQueues.size)
        assertEquals(5, player.queue.value?.nextUp?.size)

        val afterR2 = player.queue.value?.nextUp.orEmpty()
        val st3 = playerState(item = afterR2[2], next = afterR2[3])
        val q3 = Queue(current = afterR2[2], queued = emptyList(), nextUp = afterR2.drop(3))
        player.emit(st3, q3)
        driver.onRemoteState(player, st3, q3)
        advanceUntilIdle()
        assertEquals(3, player.addedQueues.size)

        val allEnqueued = player.addedQueues.flatten()
        assertEquals(9, allEnqueued.size)
        assertEquals(9, allEnqueued.toSet().size)
        assertFalse(allEnqueued.contains(seedTrack.uri))
    }

    @Test
    fun manualNextAtEmptySpotifyTvQueueStartsAutoplayBatchAndUpdatesPlaybackQueue(@TempDir tmpDir: Path) = runBlocking {
        val player = FakeSpotifyTvPlayer().apply { autoEmitOnPlay = false }
        val transport = FakeRemoteTransport(player)
        val settings = FakeSettingsStore(DesktopSettings(autoplayEnabled = true, slimChromiumSpotifyAudio = true))
        val rec1 = audioTrack("444444444444444444444a", "Next Auto 1", "Artist N1")
        val rec2 = audioTrack("444444444444444444444b", "Next Auto 2", "Artist N2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = buildController(
            tmpDir.toFile(), scope, settings, FakeAudioEngine(), DesktopAutoplaySessionState(), transport,
            recommendOverride = { _, _, _, _, _ -> listOf(rec1, rec2) },
        )
        try {
            val seed = audioTrack("5555555555555555555555", "Last Track", "Seed Band")
            controller.play(seed)
            val seedNp = nowPlaying(seed.uri, seed.title, seed.artist)
            // Paused at last track with empty queue: background autoplay must not fire, manual next must.
            player.emit(playerState(item = seedNp, isPaused = true), Queue(current = seedNp, queued = emptyList(), nextUp = emptyList()))
            assertTrue(player.addedQueues.isEmpty())
            assertEquals(listOf(seed.uri), controller.playback.value.queue.map { it.uri })
            assertEquals(0, controller.playback.value.queueIndex)

            player.autoEmitOnPlay = true
            controller.next()
            val lastPlay = player.playCalls.lastOrNull()
            assertNotNull(lastPlay)
            assertEquals(rec1.uri, lastPlay?.first)
            assertEquals(listOf(rec1.uri, rec2.uri), lastPlay?.second)
            assertEquals(rec1.uri, controller.playback.value.currentTrack?.uri)
            assertEquals(listOf(rec1.uri, rec2.uri), controller.playback.value.queue.map { it.uri })
            assertEquals(0, controller.playback.value.queueIndex)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun fastSkipThroughControllerNextRecordsSkipFeedbackForBothNativeAndSpotifyTv(@TempDir tmpDir: Path) = runBlocking {
        var nowMs = 1_000L
        val session = DesktopAutoplaySessionState(clockMs = { nowMs })
        val player = FakeSpotifyTvPlayer()
        val transport = FakeRemoteTransport(player)
        val settings = FakeSettingsStore(DesktopSettings(autoplayEnabled = true, slimChromiumSpotifyAudio = false))
        val engine = FakeAudioEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = buildController(
            tmpDir.toFile(), scope, settings, engine, session, transport,
            recommendOverride = { _, _, _, _, _ -> listOf(audioTrack("666666666666666666666a", "After Skip", "Other")) },
        )
        try {
            val nativeTrack = audioTrack("777777777777777777777a", "Native Song", "Skipped Native Artist")
            engine.emitState(DesktopPlaybackState(currentTrack = nativeTrack, isPlaying = true, positionMs = 0L, durationMs = 180_000L))
            nowMs += 5_000L
            engine.emitState(DesktopPlaybackState(currentTrack = nativeTrack, isPlaying = true, positionMs = 5_000L, durationMs = 180_000L))
            controller.next()
            assertTrue(session.artistSkipPenalty("Skipped Native Artist") > 0.0)

            settings.update { it.copy(slimChromiumSpotifyAudio = true) }
            val tvTrack = audioTrack("888888888888888888888a", "TV Song", "Skipped TV Artist")
            controller.play(tvTrack)
            val tvNp = nowPlaying(tvTrack.uri, tvTrack.title, tvTrack.artist)
            val nextNp = nowPlaying("spotify:track:999999999999999999999a", "Up Next", "Other Artist", provider = "context")
            val q = Queue(current = tvNp, queued = emptyList(), nextUp = listOf(nextNp))
            player.emit(playerState(item = tvNp, next = nextNp, positionMs = 0L, timestampMs = nowMs), q)
            nowMs += 6_000L
            player.emit(playerState(item = tvNp, next = nextNp, positionMs = 6_000L, timestampMs = nowMs), q)
            controller.next()
            assertTrue(session.artistSkipPenalty("Skipped TV Artist") > 0.0)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun harmonyParserMapsIsQueuedTrueToQueueProviderAndPreservesOriginalOtherwise() {
        val raw = """
            {
              "item": {"kind": "TRACK", "uri": "spotify:track:aaa111", "name": "Queued Track", "isQueued": true, "provider": "context", "durationMs": 120000},
              "next": {"kind": "TRACK", "uri": "spotify:track:bbb222", "name": "Context Track", "isQueued": false, "provider": "context", "durationMs": 140000},
              "previous": {"kind": "TRACK", "uri": "spotify:track:ccc333", "name": "Auto Track", "isQueued": false, "provider": "autoplay", "durationMs": 150000},
              "isPaused": false, "isBuffering": false, "positionMs": 5000, "timestampMs": 1700000000000,
              "speed": 1.0, "shuffle": false, "repeat": "OFF"
            }
        """.trimIndent()
        val parsed = DesktopSpotifyTvPlayer.parseHarmonyPlayerState(Json.parseToJsonElement(raw) as JsonObject)
        assertNotNull(parsed)
        assertEquals("queue", parsed?.item?.provider)
        assertEquals("context", parsed?.next?.provider)
        assertEquals("autoplay", parsed?.previous?.provider)

        val script = DesktopSpotifyTvBridgeScript.DOCUMENT_START_SCRIPT
        assertTrue(script.contains("is_queued"))
        assertTrue(script.contains("canAddToQueue"))
        assertTrue(script.contains("canSetQueue"))
        assertTrue(script.contains("for (const u of clean)"))
    }

    @Test
    fun controllerWiresJamRoomsSyncRateAndSuppressesListenSyncDuringLocalMirror(@TempDir tmpDir: Path) = runBlocking {
        val player = FakeSpotifyTvPlayer()
        val transport = FakeRemoteTransport(player)
        val settings = FakeSettingsStore(DesktopSettings(slimChromiumSpotifyAudio = true))
        val engine = FakeAudioEngine()
        val listenSyncEvents = CopyOnWriteArrayList<LocalNow>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = buildController(
            tmpDir.toFile(), scope, settings, engine, DesktopAutoplaySessionState(), transport,
            listenSyncObserver = { listenSyncEvents += it },
        )
        try {
            controller.startReveraRoom(allowGuestControl = true)
            assertTrue(awaitCondition { controller.jam.value.active && controller.jam.value.mode == DesktopJamMode.REVERA_ROOM })
            assertTrue(controller.jam.value.isHost)
            assertTrue(controller.jam.value.allowGuestControl)
            assertFalse(controller.jam.value.inviteUrl.isNullOrBlank())

            controller.setJamGuestControl(false)
            assertTrue(awaitCondition { !controller.jam.value.allowGuestControl })
            controller.setJamMirrorEnabled(false)
            controller.leaveJam()
            assertTrue(awaitCondition { !controller.jam.value.active })

            controller.jamPlaybackBridge.setSyncRateMultiplier(1.02f)
            assertEquals(1.02f, engine.lastSyncRateMultiplier, 0.0001f)
            controller.jamPlaybackBridge.setSyncRateMultiplier(1.50f)
            assertEquals(1.05f, engine.lastSyncRateMultiplier, 0.0001f)

            controller.play(audioTrack("999999999999999999999b", "Sync Song", "Sync Band"))
            controller.jamPlaybackBridge.setSyncRateMultiplier(0.98f)
            assertTrue(awaitCondition { transport.lastPlaybackRate == 0.98f && transport.lastPreservesPitch == true })

            settings.update { it.copy(slimChromiumSpotifyAudio = false) }
            val extTrack = DesktopAudioTrack("ext-1", "spotify:track:ext1111111111111111111", "Mirror Song", "Mirror Artist", durationMs = 200_000L, source = DesktopTrackSource.EXTENSION)
            controller.play(extTrack)
            engine.emitState(DesktopPlaybackState(currentTrack = extTrack, isPlaying = true, positionMs = 1_000L, durationMs = 200_000L))
            assertTrue(awaitCondition { listenSyncEvents.isNotEmpty() })
            val beforeSuppress = listenSyncEvents.size

            controller.jamPlaybackBridge.setListenSyncSuppressed(true)
            assertTrue(controller.isListenSyncSuppressed)
            engine.emitState(DesktopPlaybackState(currentTrack = extTrack, isPlaying = true, positionMs = 3_000L, durationMs = 200_000L))
            delay(80L)
            assertEquals(beforeSuppress, listenSyncEvents.size)

            controller.jamPlaybackBridge.setListenSyncSuppressed(false)
            assertFalse(controller.isListenSyncSuppressed)
            engine.emitState(DesktopPlaybackState(currentTrack = extTrack, isPlaying = true, positionMs = 5_000L, durationMs = 200_000L))
            assertTrue(awaitCondition { listenSyncEvents.size > beforeSuppress })
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    private fun createDriver(scope: CoroutineScope, session: DesktopAutoplaySessionState, recommend: SpotifyTvRecommendFn) =
        DesktopSpotifyTvAutoplayDriver(scope, FakeSettingsStore(DesktopSettings(autoplayEnabled = true)), session, RecordingDesktopLogger(), { true }, recommend)

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, check: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return true
            delay(20L)
        }
        return check()
    }

    private fun buildController(
        root: File,
        scope: CoroutineScope,
        settings: DesktopSettingsStore,
        engine: DesktopAudioEngine,
        session: DesktopAutoplaySessionState,
        transport: RemoteSpotifyTvTransport,
        recommendOverride: SpotifyTvRecommendFn? = null,
        listenSyncObserver: ((LocalNow) -> Unit)? = null,
    ) = DesktopPlaybackControllerImpl(
        settingsStore = settings, auth = StubAuthSession(), library = StubLibraryStore(),
        extensions = StubExtensionHost(), downloads = StubDownloadManager(), lyricsResolver = StubLyricsResolver(),
        audioEngine = engine, os = StubOsIntegration(DesktopPaths(File(root, "c"), File(root, "d"), File(root, "ca"), File(root, "l"), File(root, "e"), File(root, "dl"), File(root, "bp"), File(root, "ly"), File(root, "st"))),
        logger = RecordingDesktopLogger(), scope = scope, autoplaySession = session,
        remoteTvTransport = transport, spotifyTvRecommendOverride = recommendOverride, listenSyncObserver = listenSyncObserver,
    )

    private fun audioTrack(id: String, title: String, artist: String) = DesktopAudioTrack(
        id = id, uri = "spotify:track:$id", title = title, artist = artist, artists = listOf(artist), durationMs = 180_000L, source = DesktopTrackSource.SPOTIFY_WEB,
    )

    private fun nowPlaying(uri: String, name: String, artist: String, kind: ItemKind = ItemKind.TRACK, provider: String? = "context") = NowPlaying(
        kind, uri, null, name, listOf(ArtistRef("spotify:artist:${artist.lowercase().replace(" ", "")}", artist)), null, null, 180_000L, provider = provider,
    )

    private fun playerState(item: NowPlaying?, next: NowPlaying? = null, isPaused: Boolean = false, repeat: Repeat = Repeat.OFF, positionMs: Long = 1_000L, timestampMs: Long = System.currentTimeMillis(), contextUri: String? = null) =
        PlayerState(item, contextUri, next = next, isPaused = isPaused, isBuffering = false, positionMs = positionMs, timestampMs = timestampMs, speed = 1.0, shuffle = false, repeat = repeat, restrictions = PlayerRestrictions())

    private class FakeSpotifyTvPlayer : Player {
        private val _state = MutableStateFlow<PlayerState?>(null)
        override val state: StateFlow<PlayerState?> = _state
        private val _queue = MutableStateFlow<Queue?>(null)
        override val queue: StateFlow<Queue?> = _queue
        val addedQueues = CopyOnWriteArrayList<List<Uri>>()
        val playCalls = CopyOnWriteArrayList<Pair<Uri, List<Uri>?>>()
        val nextCalls = AtomicInteger(0)
        @Volatile var autoEmitOnPlay = true

        fun emit(state: PlayerState?, queue: Queue?) { _queue.value = queue; _state.value = state }

        override suspend fun play(contextUri: Uri, trackUri: Uri?, index: Int?, positionMs: Long?, order: List<Uri>?) {
            playCalls += contextUri to order
            if (!autoEmitOnPlay) return
            val uris = order?.takeIf { it.isNotEmpty() } ?: listOf(trackUri ?: contextUri)
            val items = uris.map { u -> NowPlaying(ItemKind.TRACK, u, null, "Track ${u.substringAfterLast(':')}", emptyList(), null, null, 180_000L, provider = "queue") }
            val head = items.firstOrNull()
            val rest = items.drop(1)
            emit(PlayerState(head, null, next = rest.firstOrNull(), isPaused = false, isBuffering = false, positionMs = positionMs ?: 0L, timestampMs = System.currentTimeMillis(), speed = 1.0, shuffle = false, repeat = Repeat.OFF, restrictions = PlayerRestrictions()), Queue(head, emptyList(), rest))
        }

        override suspend fun addToQueue(uris: List<Uri>) {
            addedQueues += uris
            val cur = _queue.value
            val appended = uris.map { u -> NowPlaying(ItemKind.TRACK, u, null, "Queued ${u.substringAfterLast(':')}", emptyList(), null, null, 180_000L, provider = "queue") }
            _queue.value = Queue(cur?.current ?: _state.value?.item, emptyList(), cur?.nextUp.orEmpty() + appended)
        }

        override suspend fun next() { nextCalls.incrementAndGet() }
        override suspend fun pause() = Unit; override suspend fun resume() = Unit; override suspend fun seek(positionMs: Long) = Unit
        override suspend fun previous() = Unit; override suspend fun setShuffle(on: Boolean) = Unit; override suspend fun setRepeat(mode: Repeat) = Unit
        override suspend fun removeFromQueue(items: List<NowPlaying>) = Unit; override suspend fun clearQueue() = Unit; override suspend fun skipTo(item: NowPlaying) = Unit
        override suspend fun playNext(uris: List<Uri>) = addToQueue(uris); override suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying) = addToQueue(uris)
        override suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean) = Unit; override suspend fun volume() = 0.85
        override suspend fun setVolume(level: Double) = Unit; override suspend fun setSpeed(speed: Double) = Unit
    }

    private class FakeRemoteTransport(player: Player) : RemoteSpotifyTvTransport {
        override val isReady = true; override val isStartingOrDownloading = false
        override val player: StateFlow<Player?> = MutableStateFlow(player)
        private val readyFlow = MutableStateFlow(true); private val stalledFlow = MutableStateFlow(false)
        @Volatile var lastPlaybackRate = 1.0f; @Volatile var lastPreservesPitch: Boolean? = null
        override fun isPlayerReady(player: Player) = readyFlow; override fun isPlayerStalled(player: Player) = stalledFlow
        override suspend fun awaitReady(timeoutMs: Long) = true; override suspend fun refreshState(player: Player) = Unit
        override suspend fun setAdMuted(muted: Boolean) = Unit
        override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) { lastPlaybackRate = speed; lastPreservesPitch = preservesPitch }
    }

    internal class FakeSettingsStore(initial: DesktopSettings = DesktopSettings()) : DesktopSettingsStore {
        private val flow = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = flow
        override fun current() = flow.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings) = transform(flow.value).also { flow.value = it }
        override suspend fun reload() = flow.value; override suspend fun reset() = update { DesktopSettings() }
    }

    private class FakeAudioEngine : DesktopAudioEngine {
        private val _state = MutableStateFlow(DesktopPlaybackState())
        override val state: StateFlow<DesktopPlaybackState> = _state
        override val dspConfig: StateFlow<DesktopDspConfig> = MutableStateFlow(DesktopDspConfig())
        @Volatile var lastSyncRateMultiplier = 1.0f
        fun emitState(next: DesktopPlaybackState) { _state.value = next }
        override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) { _state.value = _state.value.copy(currentTrack = track, isPlaying = true, positionMs = positionMs, queue = listOf(track), queueIndex = 0) }
        override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) { _state.value = _state.value.copy(currentTrack = tracks.getOrNull(startIndex), isPlaying = play, queue = tracks, queueIndex = startIndex) }
        override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) = Unit; override suspend fun removeFromQueue(index: Int) = Unit
        override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit; override suspend fun clearQueue() = Unit; override suspend fun skipToIndex(index: Int) = Unit
        override suspend fun pause() { _state.value = _state.value.copy(isPlaying = false) }; override suspend fun resume() { _state.value = _state.value.copy(isPlaying = true) }
        override suspend fun togglePlayPause() = Unit; override suspend fun seekTo(positionMs: Long) { _state.value = _state.value.copy(positionMs = positionMs) }
        override suspend fun next() = Unit; override suspend fun previous() = Unit; override suspend fun setVolume(volume: Float) = Unit
        override suspend fun setMuted(muted: Boolean) = Unit; override suspend fun setShuffle(enabled: Boolean) = Unit; override suspend fun setRepeat(mode: Repeat) = Unit
        override fun updateDsp(config: DesktopDspConfig) = Unit; override fun setSyncRateMultiplier(multiplier: Float) { lastSyncRateMultiplier = multiplier }; override fun close() = Unit
    }

    internal class StubAuthSession : DesktopAuthSession {
        override val state = MutableStateFlow<DesktopAuthState>(DesktopAuthState.SignedOut); override val accountMode = MutableStateFlow(DesktopAccountMode.SPOTIFY)
        override val spotifyApi = MutableStateFlow<SpotifyApi?>(null); override val ytmAccount = MutableStateFlow<YtmAccount?>(null)
        override val listenSyncStatus = MutableStateFlow(DesktopListenSyncSnapshot()); override val detectedBrowsers = MutableStateFlow<List<DesktopBrowserInfo>>(emptyList())
        override suspend fun discoverBrowsers() = emptyList<DesktopBrowserInfo>(); override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean) = state.value
        override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean) = state.value; override suspend fun useNoAccountMode() = state.value
        override suspend fun startPassQrReceive(deviceName: String) = ""; override suspend fun cancelPassQrReceive() = Unit
        override suspend fun reconnect() = state.value; override suspend fun signOut() = Unit; override fun close() = Unit
    }

    internal class StubLibraryStore(private val contextPage: DesktopContextPage? = null) : DesktopLibraryStore {
        override val homeShelves = MutableStateFlow<List<DesktopHomeShelf>>(emptyList()); override val homeLoading = MutableStateFlow(false)
        override val homeError = MutableStateFlow<String?>(null); override val playlists = MutableStateFlow<List<DesktopPlaylistSummary>>(emptyList())
        override val likedTracks = MutableStateFlow<List<DesktopAudioTrack>>(emptyList()); override val savedAlbums = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
        override val savedArtists = MutableStateFlow<List<DesktopMediaItem>>(emptyList()); override val savedPodcasts = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
        override val libraryLoading = MutableStateFlow(false); override val searchState = MutableStateFlow(DesktopSearchSnapshot())
        override val localLibrary = MutableStateFlow(DesktopLocalLibrarySnapshot())
        override suspend fun refreshHome(force: Boolean) = Unit; override suspend fun refreshLibrary(force: Boolean) = Unit; override suspend fun search(query: String) = Unit
        override suspend fun loadContext(uri: Uri) = contextPage ?: DesktopContextPage(uri, MediaKind.PLAYLIST, "Test")
        override suspend fun toggleLike(track: DesktopAudioTrack) = false; override suspend fun isLiked(uri: Uri) = false; override suspend fun togglePinPlaylist(uri: Uri) = Unit
        override suspend fun scanLocalFolders() = Unit; override suspend fun addLocalFolder(path: String) = Unit; override suspend fun removeLocalFolder(path: String) = Unit
    }

    internal class StubExtensionHost : DesktopExtensionHost {
        override val extensions = MutableStateFlow<List<DesktopExtensionRecord>>(emptyList()); override val logs = MutableStateFlow<List<DesktopExtensionLogEntry>>(emptyList())
        override val ready = MutableStateFlow(true); override suspend fun initialize() = Unit
        override suspend fun installZip(zipFile: File, grantAll: Boolean): DesktopExtensionRecord = error("unused")
        override suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean): DesktopExtensionRecord = error("unused")
        override suspend fun uninstall(extensionId: String) = Unit; override suspend fun setEnabled(extensionId: String, enabled: Boolean) = Unit
        override fun getSetting(extensionId: String, key: String): String? = null; override fun setSetting(extensionId: String, key: String, jsonValue: String) = Unit
        override suspend fun resolveAudio(track: TrackInfo, ahead: Boolean, preferredExtensionId: String?): AudioStream? = null
        override suspend fun resolveDownload(track: TrackInfo, preferredExtensionId: String?): List<Pair<String, AudioStream>> = emptyList()
        override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? = null; override fun audioSourceIds() = emptyList<String>()
        override fun downloadSourceIds() = emptyList<String>(); override fun lyricsSourceIds() = emptyList<String>()
        override fun logsFor(extensionId: String) = emptyList<DesktopExtensionLogEntry>(); override fun clearLogs(extensionId: String?) = Unit; override fun close() = Unit
    }

    internal class StubDownloadManager : DesktopDownloadManager {
        override val items = MutableStateFlow<List<DesktopDownloadItem>>(emptyList())
        override suspend fun enqueue(track: DesktopAudioTrack, preferredSourceId: String?): DesktopDownloadItem = error("unused")
        override suspend fun retry(trackId: String, alternateSourceId: String?) = Unit; override suspend fun retryAllFailed() = 0
        override suspend fun cancel(trackId: String) = Unit; override suspend fun remove(trackId: String, deleteFile: Boolean) = Unit
        override fun downloadedTrack(trackId: String): DesktopDownloadItem? = null; override fun close() = Unit
    }

    internal class StubLyricsResolver : DesktopLyricsResolver {
        override suspend fun resolve(track: DesktopAudioTrack, preferredProvider: String?, forceRefresh: Boolean): DesktopLyrics? = null
        override fun cached(trackKey: String): DesktopLyrics? = null; override fun availableProviders() = emptyList<String>(); override suspend fun clearCache() = Unit
    }

    internal class StubOsIntegration(override val paths: DesktopPaths) : DesktopOsIntegration {
        override val platform = DesktopPlatform.WINDOWS; override val commands = MutableSharedFlow<DesktopMediaCommand>(); override val seekCommands = MutableSharedFlow<Long>()
        override val traySupported = false; override val mediaControlsSupported = false
        override fun start(onShowWindow: () -> Unit, onQuit: () -> Unit) = Unit; override fun updateMediaState(metadata: DesktopMediaMetadata) = Unit
        override fun showNotification(title: String, message: String) = Unit; override fun pickDirectory(title: String, initialDir: File?): File? = null
        override fun pickFile(title: String, extensions: List<String>, initialDir: File?): File? = null; override fun revealInFileManager(path: File) = false; override fun close() = Unit
    }
}
