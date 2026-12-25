/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.local

import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.downloads.DesktopTagEmbedder
import app.revera.desktop.downloads.DesktopTrackTagMetadata
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path

class DesktopLocalMusicScannerTest {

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
    fun scansWavAndFlacWithSidecarGroupingExclusionCoverArtAndDiskCache(@TempDir tempDir: Path) = runTest {
        val root = tempDir.toFile()
        val paths = testPaths(root)
        val musicRoot = File(root, "library").apply { mkdirs() }
        val albumDir = File(musicRoot, "Solar Echoes").apply { mkdirs() }
        val excludedDir = File(musicRoot, "VoiceMemos").apply { mkdirs() }

        val pngCover = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 9, 8, 7, 6)

        val flacFile = File(albumDir, "01 - Sunrise.flac").apply { writeBytes(buildFlacBytes(durationSec = 4)) }
        DesktopTagEmbedder.embed(
            flacFile,
            DesktopTrackTagMetadata(
                title = "Sunrise",
                artist = "Nova",
                album = "Solar Echoes",
                lrcContent = "[00:01.00] Morning light\n",
                coverBytes = pngCover,
            ),
        )

        val wavFile = File(albumDir, "Nova - Horizon.wav").apply { writeBytes(buildWavBytes(sampleRate = 44_100, durationSec = 1)) }
        File(excludedDir, "Memo - Skip Me.wav").writeBytes(buildWavBytes(sampleRate = 44_100, durationSec = 1))

        val scanner = DesktopLocalMusicScannerImpl(paths = paths)
        val snapshot = scanner.scan(
            directories = listOf(musicRoot.absolutePath),
            excludedFolders = setOf(excludedDir.absolutePath),
        )

        assertFalse(snapshot.scanning)
        assertTrue(snapshot.lastScanMs > 0L)
        assertEquals(2, snapshot.tracks.size)
        assertEquals(1, snapshot.albums.size)
        assertEquals(1, snapshot.artists.size)
        assertEquals(1, snapshot.folders.size)
        assertEquals(2, snapshot.folders.first().second)

        val scannedFlac = snapshot.tracks.first { it.codec == "FLAC" }
        assertEquals("Sunrise", scannedFlac.title)
        assertEquals("Nova", scannedFlac.artist)
        assertEquals("Solar Echoes", scannedFlac.album)
        assertEquals(44_100, scannedFlac.sampleRateHz)
        assertEquals(16, scannedFlac.bitDepth)
        assertEquals(4_000L, scannedFlac.durationMs)
        assertNotNull(scannedFlac.lrcPath)
        assertTrue(File(scannedFlac.lrcPath.orEmpty()).isFile)

        val scannedWav = snapshot.tracks.first { it.codec == "WAV" }
        assertEquals("Horizon", scannedWav.title)
        assertEquals("Nova", scannedWav.artist)
        assertEquals("Solar Echoes", scannedWav.album)
        assertEquals(44_100, scannedWav.sampleRateHz)
        assertEquals(16, scannedWav.bitDepth)
        assertEquals(1_000L, scannedWav.durationMs)
        assertEquals(wavFile.canonicalPath, scannedWav.path)

        val album = snapshot.albums.first()
        assertEquals("Solar Echoes", album.name)
        assertEquals("Nova", album.artist)
        assertEquals(2, album.tracks.size)

        val artist = snapshot.artists.first()
        assertEquals("Nova", artist.name)
        assertEquals(2, artist.trackCount)

        assertArrayEquals(pngCover, scanner.readCoverArt(scannedFlac.path))

        val cacheFile = File(paths.dataDir, "local-library.json")
        assertTrue(cacheFile.isFile)
        val reloaded = DesktopLocalMusicScannerImpl(paths = paths)
        assertEquals(2, reloaded.snapshot.value.tracks.size)
        assertEquals(1, reloaded.snapshot.value.albums.size)
    }

    @Test
    fun incrementalRescanSkipsUnchangedTagReadsSkipsRedundantRewriteAndMatchesSidecarsInOneWalk(@TempDir tempDir: Path) = runTest {
        val root = tempDir.toFile()
        val paths = testPaths(root)
        val musicDir = File(root, "incremental").apply { mkdirs() }

        val trackA = File(musicDir, "Aurora - First Light.wav").apply {
            writeBytes(buildWavBytes(sampleRate = 44_100, durationSec = 1))
        }
        File(musicDir, "Aurora - First Light.LRC").writeText("[00:00.50] Uppercase sidecar\n", Charsets.UTF_8)

        val trackB = File(musicDir, "Aurora - Second Wave.wav").apply {
            writeBytes(buildWavBytes(sampleRate = 44_100, durationSec = 1))
        }

        val scanner = DesktopLocalMusicScannerImpl(paths = paths)
        val first = scanner.scan(directories = listOf(musicDir.absolutePath), excludedFolders = emptySet())
        assertEquals(2, first.tracks.size)
        assertEquals(2, scanner.lastScanTagReads.get())
        assertEquals(1, scanner.cachePersistCount.get())

        val firstA = first.tracks.first { it.title == "First Light" }
        val firstB = first.tracks.first { it.title == "Second Wave" }
        assertNotNull(firstA.lrcPath)
        assertNull(firstB.lrcPath)

        // Unchanged rescan: 0 audio files re-parsed and 0 redundant local-library.json rewrites.
        val second = scanner.scan(directories = listOf(musicDir.absolutePath), excludedFolders = emptySet())
        assertEquals(2, second.tracks.size)
        assertEquals(0, scanner.lastScanTagReads.get())
        assertEquals(1, scanner.cachePersistCount.get())

        // Adding a new .lrc sidecar updates lrcPath without re-parsing the unchanged WAV header.
        val addedSidecar = File(musicDir, "Aurora - Second Wave.lrc").apply {
            writeText("[00:00.20] Newly dropped sidecar\n", Charsets.UTF_8)
        }
        val third = scanner.scan(directories = listOf(musicDir.absolutePath), excludedFolders = emptySet())
        assertEquals(0, scanner.lastScanTagReads.get())
        assertEquals(2, scanner.cachePersistCount.get())
        assertEquals(addedSidecar.absolutePath, third.tracks.first { it.title == "Second Wave" }.lrcPath)

        // Modifying only trackA re-parses exclusively trackA (1 tag read, not 2).
        trackA.writeBytes(buildWavBytes(sampleRate = 44_100, durationSec = 2))
        trackA.setLastModified(trackB.lastModified() + 5_000L)
        val fourth = scanner.scan(directories = listOf(musicDir.absolutePath), excludedFolders = emptySet())
        assertEquals(1, scanner.lastScanTagReads.get())
        assertEquals(3, scanner.cachePersistCount.get())
        assertEquals(2_000L, fourth.tracks.first { it.title == "First Light" }.durationMs)
    }

    private fun buildFlacBytes(durationSec: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        out.write(0x80)
        out.write(0x00)
        out.write(0x00)
        out.write(34)
        val info = ByteArray(34)
        info[0] = 0x10
        info[2] = 0x10
        val sampleRate = 44_100L
        val packed = (sampleRate shl 44) or (1L shl 41) or (15L shl 36) or (sampleRate * durationSec.toLong())
        for (i in 0 until 8) {
            info[10 + i] = ((packed ushr (56 - i * 8)) and 0xFFL).toByte()
        }
        out.write(info)
        out.write(ByteArray(256))
        return out.toByteArray()
    }

    private fun buildWavBytes(sampleRate: Int, durationSec: Int): ByteArray {
        val channels = 2
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = byteRate * durationSec
        val out = ByteArrayOutputStream(44 + dataSize)
        out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        writeLe32(out, 36 + dataSize)
        out.write("WAVE".toByteArray(Charsets.ISO_8859_1))
        out.write("fmt ".toByteArray(Charsets.ISO_8859_1))
        writeLe32(out, 16)
        writeLe16(out, 1)
        writeLe16(out, channels)
        writeLe32(out, sampleRate)
        writeLe32(out, byteRate)
        writeLe16(out, blockAlign)
        writeLe16(out, bitsPerSample)
        out.write("data".toByteArray(Charsets.ISO_8859_1))
        writeLe32(out, dataSize)
        out.write(ByteArray(dataSize))
        return out.toByteArray()
    }

    private fun writeLe16(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
