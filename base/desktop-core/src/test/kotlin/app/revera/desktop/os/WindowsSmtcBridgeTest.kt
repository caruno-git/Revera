/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class WindowsSmtcBridgeTest {

    private class FakeNativeSmtcBackend(
        private val availableFlag: Boolean = true,
        private val startResult: Boolean = true,
    ) : WindowsSmtcNativeBackend {
        private val events = LinkedBlockingQueue<String>()
        private val sentPayloadsInternal = Collections.synchronizedList(mutableListOf<String>())
        val startCalls = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)
        val closed = AtomicBoolean(false)

        override fun isAvailable(): Boolean = availableFlag

        override fun start(): Boolean {
            startCalls.incrementAndGet()
            return startResult
        }

        override fun updateMetadata(payloadJson: String): Boolean {
            if (closed.get()) return false
            sentPayloadsInternal.add(payloadJson)
            return true
        }

        override fun pollEvent(timeoutMs: Long): String? {
            if (closed.get() && events.isEmpty()) return NativeWindowsSmtc.CLOSED_SENTINEL
            return events.poll(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        }

        override fun close() {
            closeCalls.incrementAndGet()
            if (closed.compareAndSet(false, true)) {
                events.offer(NativeWindowsSmtc.CLOSED_SENTINEL)
            }
        }

        fun emitEvent(jsonLine: String) {
            events.offer(jsonLine)
        }

        fun sentPayloads(): List<SmtcMetadataPayload> = synchronized(sentPayloadsInternal) {
            sentPayloadsInternal.map { Json.decodeFromString(SmtcMetadataPayload.serializer(), it) }
        }

        suspend fun awaitPayload(
            timeoutMs: Long = 3_000L,
            predicate: (SmtcMetadataPayload) -> Boolean,
        ): SmtcMetadataPayload? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val match = sentPayloads().lastOrNull(predicate)
                if (match != null) return match
                delay(15L)
            }
            return null
        }
    }

    @Test
    fun nativeBackendRoutesEventsSeeksArtworkAndSkipsPowerShell(@TempDir tempDir: Path) = runBlocking {
        val cacheDir = tempDir.resolve("cache").toFile().apply { mkdirs() }
        val samplePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val audioFile = tempDir.resolve("song.flac").toFile().apply { writeText("audio-stub") }
        val processStarts = AtomicInteger(0)
        val fakeNative = FakeNativeSmtcBackend(availableFlag = true, startResult = true)

        val bridge = WindowsSmtcBridge.createWithNativeBackend(
            nativeBackend = fakeNative,
            processStarter = {
                processStarts.incrementAndGet()
                FakeMediaProcess()
            },
            cacheDir = cacheDir,
            coverArtExtractor = { path -> if (path == audioFile.absolutePath) samplePng else null },
            artworkDownloader = { _, target ->
                target.parentFile?.mkdirs()
                target.writeBytes(samplePng)
                target
            },
        )
        val receivedCommands = mutableListOf<DesktopMediaCommand>()
        val receivedSeeks = mutableListOf<Long>()
        val cmdJob = launch(Dispatchers.Unconfined) { bridge.commands.collect { receivedCommands += it } }
        val seekJob = launch(Dispatchers.Unconfined) { bridge.seekCommands.collect { receivedSeeks += it } }
        try {
            assertTrue(bridge.isUsingNativeBackend)
            bridge.start()
            assertEquals(1, fakeNative.startCalls.get())
            assertEquals(0, processStarts.get(), "Native mode must not spawn powershell.exe")

            fakeNative.emitEvent("""{"type":"ready","available":true}""")
            fakeNative.emitEvent("""{"type":"command","command":"PLAY"}""")
            fakeNative.emitEvent("""{"type":"command","command":"NEXT"}""")
            fakeNative.emitEvent("""{"type":"command","command":"PREVIOUS"}""")
            fakeNative.emitEvent("""{"type":"seek","positionMs":42500}""")

            val deadline = System.currentTimeMillis() + 3_000L
            while ((receivedCommands.size < 3 || receivedSeeks.isEmpty()) && System.currentTimeMillis() < deadline) {
                delay(15L)
            }
            assertEquals(
                listOf(DesktopMediaCommand.PLAY, DesktopMediaCommand.NEXT, DesktopMediaCommand.PREVIOUS),
                receivedCommands,
            )
            assertEquals(listOf(42_500L), receivedSeeks)
            assertTrue(bridge.supported)

            bridge.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "sp-native-1",
                    title = "Midnight City",
                    artist = "M83",
                    album = "Hurry Up",
                    coverUrl = "https://i.scdn.co/image/ab67616d00004851native01",
                    durationMs = 243_000L,
                    positionMs = 5_000L,
                    isPlaying = true,
                ),
            )
            val remoteWithArt = fakeNative.awaitPayload {
                it.trackId == "sp-native-1" && !it.coverImagePath.isNullOrBlank()
            }
            assertNotNull(remoteWithArt, "Expected native payload with downloaded coverImagePath")
            assertTrue(File(remoteWithArt?.coverImagePath.orEmpty()).isFile)

            bridge.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "local-native-1",
                    title = "Local Track",
                    artist = "Artist",
                    album = "Album",
                    coverLocalPath = audioFile.absolutePath,
                    durationMs = 190_000L,
                    positionMs = 1_000L,
                    isPlaying = true,
                ),
            )
            val localWithArt = fakeNative.awaitPayload {
                it.trackId == "local-native-1" && !it.coverImagePath.isNullOrBlank()
            }
            assertNotNull(localWithArt, "Expected native payload with extracted coverImagePath")
            assertTrue(File(localWithArt?.coverImagePath.orEmpty()).isFile)
        } finally {
            cmdJob.cancel()
            seekJob.cancel()
            bridge.close()
        }
        assertFalse(bridge.supported)
        assertEquals(1, fakeNative.closeCalls.get())
        assertEquals(0, processStarts.get())
    }

    @Test
    fun nativeBackendDeduplicatesSteadyPlaybackAndPausedTicks() {
        var nowMs = 10_000L
        val fakeNative = FakeNativeSmtcBackend(availableFlag = true, startResult = true)
        val bridge = WindowsSmtcBridge.createWithNativeBackend(
            nativeBackend = fakeNative,
            clockMs = { nowMs },
        )
        try {
            bridge.start()
            val base = DesktopMediaMetadata(
                trackId = "track-1",
                title = "Starlight",
                artist = "Muse",
                album = "Black Holes",
                durationMs = 240_000L,
                positionMs = 5_000L,
                isPlaying = true,
            )
            bridge.updateMetadata(base)
            assertEquals(1, fakeNative.sentPayloads().size)

            nowMs += 1_000L
            bridge.updateMetadata(base.copy(positionMs = 6_100L))
            nowMs += 4_000L
            bridge.updateMetadata(base.copy(positionMs = 9_900L))
            assertEquals(1, fakeNative.sentPayloads().size)

            nowMs += 500L
            bridge.updateMetadata(base.copy(positionMs = 75_000L))
            assertEquals(2, fakeNative.sentPayloads().size)

            nowMs += 200L
            val paused = base.copy(positionMs = 75_200L, isPlaying = false)
            bridge.updateMetadata(paused)
            assertEquals(3, fakeNative.sentPayloads().size)

            nowMs += 5_000L
            bridge.updateMetadata(paused.copy(positionMs = 75_600L))
            assertEquals(3, fakeNative.sentPayloads().size)

            bridge.updateMetadata(paused.copy(trackId = "track-2", title = "Uprising", positionMs = 0L))
            assertEquals(4, fakeNative.sentPayloads().size)
        } finally {
            bridge.close()
        }
    }

    @Test
    fun fallsBackToProcessHostWhenNativeStartFailsOrUnavailable() = runBlocking {
        val fakeProcess1 = FakeMediaProcess()
        val failingNative = FakeNativeSmtcBackend(availableFlag = true, startResult = false)
        val fallbackOnStart = WindowsSmtcBridge.createWithNativeBackend(
            nativeBackend = failingNative,
            processStarter = { fakeProcess1 },
        )
        val received = mutableListOf<DesktopMediaCommand>()
        val seeks = mutableListOf<Long>()
        val cmdJob = launch(Dispatchers.Unconfined) { fallbackOnStart.commands.collect { received += it } }
        val seekJob = launch(Dispatchers.Unconfined) { fallbackOnStart.seekCommands.collect { seeks += it } }
        try {
            val preStartMeta = DesktopMediaMetadata(
                trackId = "pre-1",
                title = "Queued Track",
                artist = "Artist",
                album = "Album",
                durationMs = 120_000L,
                positionMs = 2_000L,
                isPlaying = true,
            )
            fallbackOnStart.updateMetadata(preStartMeta)
            fallbackOnStart.start()

            assertFalse(fallbackOnStart.isUsingNativeBackend)
            assertEquals(1, failingNative.startCalls.get())
            assertEquals(0, failingNative.closeCalls.get())

            fakeProcess1.emitStdout("""{"type":"ready","available":true}""")
            fakeProcess1.emitStdout("""{"type":"command","command":"PAUSE"}""")
            fakeProcess1.emitStdout("""{"type":"seek","positionMs":31000}""")

            val deadline = System.currentTimeMillis() + 3_000L
            while ((received.isEmpty() || seeks.isEmpty()) && System.currentTimeMillis() < deadline) {
                delay(15L)
            }
            assertEquals(listOf(DesktopMediaCommand.PAUSE), received)
            assertEquals(listOf(31_000L), seeks)
            assertNotNull(fakeProcess1.awaitSmtcPayload { it.trackId == "pre-1" })
        } finally {
            cmdJob.cancel()
            seekJob.cancel()
            fallbackOnStart.close()
            fakeProcess1.closeStreams()
        }

        val fakeProcess2 = FakeMediaProcess()
        val unavailableNative = FakeNativeSmtcBackend(availableFlag = false, startResult = true)
        val directFallback = WindowsSmtcBridge.createWithNativeBackend(
            nativeBackend = unavailableNative,
            processStarter = { fakeProcess2 },
        )
        try {
            assertFalse(directFallback.isUsingNativeBackend)
            directFallback.start()
            assertEquals(0, unavailableNative.startCalls.get())
            directFallback.updateMetadata(
                DesktopMediaMetadata(
                    trackId = "fb-2",
                    title = "Fallback Track",
                    artist = "Artist",
                    album = "Album",
                    isPlaying = true,
                ),
            )
            assertEquals(1, fakeProcess2.writtenLines().size)
        } finally {
            directFallback.close()
            fakeProcess2.closeStreams()
        }
    }

    @Test
    fun customProcessStarterAlwaysBypassesNativeBackend() {
        val fakeProcess = FakeMediaProcess()
        val bridge = WindowsSmtcBridge(processStarter = { fakeProcess })
        try {
            assertFalse(bridge.isUsingNativeBackend)
        } finally {
            bridge.close()
            fakeProcess.closeStreams()
        }
    }

    @Test
    fun nativeBackendMarksUnsupportedOnReadyFalseEvent() = runBlocking {
        val fakeNative = FakeNativeSmtcBackend(availableFlag = true, startResult = true)
        val bridge = WindowsSmtcBridge.createWithNativeBackend(nativeBackend = fakeNative)
        try {
            bridge.start()
            assertTrue(bridge.supported)
            fakeNative.emitEvent("""{"type":"ready","available":false,"reason":"WinRT disabled"}""")

            val deadline = System.currentTimeMillis() + 3_000L
            while (bridge.supported && System.currentTimeMillis() < deadline) {
                delay(15L)
            }
            assertFalse(bridge.supported)
        } finally {
            bridge.close()
        }
    }
}
