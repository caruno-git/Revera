/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.os.DesktopSettingsStoreImpl
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.sin

class DesktopAppRuntimeTest {

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"),
        dataDir = File(root, "data"),
        cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"),
        extensionsDir = File(root, "extensions"),
        downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"),
        lyricsCacheDir = File(root, "lyrics-cache"),
        streamCacheDir = File(root, "stream-cache"),
    ).also { it.ensureDirectories() }

    @Test
    fun createsRuntimeInitializesSubsystemsScansLocalTrackAndClosesCleanly(@TempDir tempDir: Path) = runBlocking {
        val root = tempDir.toFile()
        val paths = testPaths(root)
        val musicDir = File(root, "music").apply { mkdirs() }
        val albumDir = File(musicDir, "Night Drive").apply { mkdirs() }
        val wavFile = File(albumDir, "Solstice - Midnight Signal.wav")
        wavFile.writeBytes(buildPcmWav(sampleRate = 44_100, durationSeconds = 1))
        File(albumDir, "Solstice - Midnight Signal.lrc").writeText(
            "[00:00.10] First line on desktop\n[00:00.60] Second line on desktop\n",
            Charsets.UTF_8,
        )

        // Disable OS media controls for deterministic headless test execution.
        DesktopSettingsStoreImpl(paths).update {
            it.copy(
                enableOsMediaControls = false,
                closeToTray = false,
                minimizeToTray = false,
                localMusicDirectories = listOf(musicDir.absolutePath),
            )
        }

        val runtime = DesktopAppRuntime.create(pathsOverride = paths)
        try {
            val services = runtime.services
            services.extensions.initialize()
            assertTrue(services.extensions.extensions.value.size >= 9)

            val autoEqProfiles = services.autoEqCatalog()
            assertTrue(autoEqProfiles.size > 100)

            val session = services.auth.useNoAccountMode()
            assertTrue(session is DesktopAuthState.Connected)
            assertEquals(DesktopAccountMode.NONE, (session as DesktopAuthState.Connected).mode)

            services.library.scanLocalFolders()
            val localSnapshot = services.library.localLibrary.value
            assertEquals(1, localSnapshot.tracks.size)
            val scanned = localSnapshot.tracks.first()
            assertEquals("Midnight Signal", scanned.title)
            assertEquals("Solstice", scanned.artist)

            services.library.search("Midnight")
            val searchResult = services.library.searchState.value
            assertFalse(searchResult.loading)
            assertTrue(searchResult.localTracks.any { it.title == "Midnight Signal" })

            val localTrack = searchResult.localTracks.first { it.title == "Midnight Signal" }
            val lyrics = services.lyrics.resolve(DesktopLibraryMappers.run { localTrack.toAudioTrack() })
            assertNotNull(lyrics)
            assertEquals(2, lyrics?.lines?.size)

            services.playback.updateDsp {
                it.copy(
                    eqEnabled = true,
                    speed = 0.85f,
                    linkPitchToSpeed = true,
                )
            }
            assertTrue(services.settings.current().dsp.eqEnabled)
            assertEquals(0.85f, services.settings.current().dsp.speed)
            assertTrue(services.settings.current().dsp.linkPitchToSpeed)
        } finally {
            runtime.close()
        }
    }

    private fun buildPcmWav(sampleRate: Int, durationSeconds: Int): ByteArray {
        val channels = 2
        val bitsPerSample = 16
        val totalFrames = sampleRate * durationSeconds
        val dataSize = totalFrames * channels * (bitsPerSample / 8)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(sampleRate * channels * (bitsPerSample / 8))
        header.putShort((channels * (bitsPerSample / 8)).toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)

        val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until totalFrames) {
            val sample = (sin(2.0 * PI * 440.0 * frame / sampleRate) * 12_000.0).toInt().toShort()
            pcm.putShort(sample)
            pcm.putShort(sample)
        }
        return ByteArrayOutputStream(44 + dataSize).apply {
            write(header.array())
            write(pcm.array())
        }.toByteArray()
    }
}
