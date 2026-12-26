/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.downloads

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.FileTransform
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.local.DesktopAudioTagReader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Path
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DesktopDownloadsTest {

    private class FakeSettingsStore(initial: DesktopSettings = DesktopSettings()) : DesktopSettingsStore {
        private val state = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = state.asStateFlow()
        override fun current(): DesktopSettings = state.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
            val next = transform(state.value)
            state.value = next
            return next
        }
        override suspend fun reload(): DesktopSettings = state.value
        override suspend fun reset(): DesktopSettings {
            state.value = DesktopSettings()
            return state.value
        }
    }

    private class StubExtensionHost(
        private val records: List<DesktopExtensionRecord>,
        private val resolver: (TrackInfo, String?) -> List<Pair<String, AudioStream>>,
    ) : DesktopExtensionHost {
        override val extensions: StateFlow<List<DesktopExtensionRecord>> = MutableStateFlow(records)
        override val logs: StateFlow<List<DesktopExtensionLogEntry>> = MutableStateFlow(emptyList())
        override val ready: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun initialize() = Unit
        override suspend fun installZip(zipFile: File, grantAll: Boolean): DesktopExtensionRecord = records.first()
        override suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean): DesktopExtensionRecord =
            records.first()
        override suspend fun uninstall(extensionId: String) = Unit
        override suspend fun setEnabled(extensionId: String, enabled: Boolean) = Unit
        override fun getSetting(extensionId: String, key: String): String? = null
        override fun setSetting(extensionId: String, key: String, jsonValue: String) = Unit
        override suspend fun resolveAudio(track: TrackInfo, ahead: Boolean, preferredExtensionId: String?): AudioStream? = null
        override suspend fun resolveDownload(track: TrackInfo, preferredExtensionId: String?): List<Pair<String, AudioStream>> =
            resolver(track, preferredExtensionId)
        override suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult? = null
        override fun audioSourceIds(): List<String> = emptyList()
        override fun downloadSourceIds(): List<String> = records.map { it.id }
        override fun lyricsSourceIds(): List<String> = emptyList()
        override fun logsFor(extensionId: String): List<DesktopExtensionLogEntry> = emptyList()
        override fun clearLogs(extensionId: String?) = Unit
        override fun close() = Unit
    }

    private class StubLyricsResolver(private val lyrics: DesktopLyrics) : DesktopLyricsResolver {
        override suspend fun resolve(
            track: DesktopAudioTrack,
            preferredProvider: String?,
            forceRefresh: Boolean,
        ): DesktopLyrics = lyrics.copy(trackKey = track.id)

        override fun cached(trackKey: String): DesktopLyrics? = null
        override fun availableProviders(): List<String> = listOf(lyrics.provider)
        override suspend fun clearCache() = Unit
    }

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
    fun downloadDiagnosticsClassifiesErrorsAndRotatesAlternateSources() {
        val srcA = TriedDownloadSource("ext.a", "Source A")
        val srcB = TriedDownloadSource("ext.b", "Source B")
        val srcC = TriedDownloadSource("ext.c", "Source C")

        assertEquals("Source A · Rate limited (HTTP 429)", DesktopDownloadDiagnostics.describeFailure("HTTP 429", listOf(srcA)))
        assertEquals("Access denied (HTTP 403)", DesktopDownloadDiagnostics.describeFailure("HTTP 403"))
        assertEquals("File not found (HTTP 404)", DesktopDownloadDiagnostics.describeFailure("HTTP 404"))
        assertEquals("Server error (HTTP 502)", DesktopDownloadDiagnostics.describeFailure("HTTP 502"))
        assertEquals("Timed out", DesktopDownloadDiagnostics.describeFailure("Socket read timed out"))
        assertEquals("Storage write failed", DesktopDownloadDiagnostics.describeFailure("ENOSPC: no space left"))
        assertEquals("Source did not return FLAC", DesktopDownloadDiagnostics.describeFailure("Source did not send a FLAC file"))
        assertEquals("Not found on Source A", DesktopDownloadDiagnostics.describeFailure(null, listOf(srcA), isUnavailable = true))

        // Prefers untried source first.
        assertEquals(srcB, DesktopDownloadDiagnostics.pickAlternateSource(listOf(srcA, srcB, srcC), listOf(srcA), "ext.a"))
        // Rotates when all sources were already tried.
        assertEquals(srcC, DesktopDownloadDiagnostics.pickAlternateSource(listOf(srcA, srcB, srcC), listOf(srcA, srcB, srcC), "ext.b"))
        // Null when fewer than 2 enabled sources exist.
        assertNull(DesktopDownloadDiagnostics.pickAlternateSource(listOf(srcA), listOf(srcA), "ext.a"))
    }

    @Test
    fun tagEmbedderWritesAndReadsBackFlacAndMp3TagsCoverAndLrc(@TempDir tempDir: Path) {
        val dir = tempDir.toFile()
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 5, 6, 7, 8)
        val lrc = "[00:01.00] First line\n[00:03.00] Second line\n"

        // FLAC round-trip.
        val flacFile = File(dir, "sample.flac").apply { writeBytes(buildValidFlacBytes()) }
        val flacResult = DesktopTagEmbedder.embed(
            flacFile,
            DesktopTrackTagMetadata(
                title = "Lossless Dream",
                artist = "Synth Artist",
                album = "Crystal LP",
                lyricsText = "First line\nSecond line",
                lrcContent = lrc,
                coverBytes = pngBytes,
            ),
        )
        assertTrue(flacResult.embeddedTags)
        assertNotNull(flacResult.lrcFile)
        assertTrue(flacResult.lrcFile?.isFile == true)
        assertEquals(lrc, flacResult.lrcFile?.readText(Charsets.UTF_8))

        val parsedFlac = DesktopAudioTagReader.readTrack(flacFile)
        assertEquals("Lossless Dream", parsedFlac.title)
        assertEquals("Synth Artist", parsedFlac.artist)
        assertEquals("Crystal LP", parsedFlac.album)
        assertEquals("FLAC", parsedFlac.codec)
        assertEquals(44_100, parsedFlac.sampleRateHz)
        assertEquals(16, parsedFlac.bitDepth)
        assertEquals(3_000L, parsedFlac.durationMs)
        assertArrayEquals(pngBytes, DesktopAudioTagReader.readCoverArt(flacFile))

        // MP3 round-trip.
        val mp3File = File(dir, "sample.mp3").apply { writeBytes(buildValidMp3Bytes()) }
        val mp3Result = DesktopTagEmbedder.embed(
            mp3File,
            DesktopTrackTagMetadata(
                title = "Night Drive",
                artist = "Neon Band",
                album = "Highway EP",
                lyricsText = "Driving on",
                lrcContent = lrc,
                coverBytes = jpegBytes,
            ),
        )
        assertTrue(mp3Result.embeddedTags)
        val parsedMp3 = DesktopAudioTagReader.readTrack(mp3File)
        assertEquals("Night Drive", parsedMp3.title)
        assertEquals("Neon Band", parsedMp3.artist)
        assertEquals("Highway EP", parsedMp3.album)
        assertEquals("MP3", parsedMp3.codec)
        assertEquals(44_100, parsedMp3.sampleRateHz)
        assertArrayEquals(jpegBytes, DesktopAudioTagReader.readCoverArt(mp3File))
    }

    @Test
    fun downloadManagerSupportsBlowfishTransformCustomDirRetryAndRetryAllFailed(@TempDir tempDir: Path) = runTest {
        val root = tempDir.toFile()
        val paths = testPaths(root)
        val customDir = File(root, "custom-music-out")
        val settings = FakeSettingsStore(DesktopSettings(downloadDirectory = customDir.absolutePath))

        val flacBytes = buildValidFlacBytes(audioPayloadSize = 4096)
        val keyHex = "0123456789abcdef0123456789abcdef"
        val ivHex = "0001020304050607"
        val transform = FileTransform(keyHex = keyHex, ivHex = ivHex, segmentBytes = 2048, every = 3, offset = 0)
        val encryptedFlac = encryptFirstSegmentBlowfish(flacBytes, keyHex, ivHex, 2048)

        val records = listOf(
            DesktopExtensionRecord("ext.broken", "Broken Source", "1.0", 1, "Test", "", true, false, "sha1", listOf("download.source"), false),
            DesktopExtensionRecord("ext.good", "Good Source", "1.0", 1, "Test", "", true, false, "sha2", listOf("download.source"), false),
        )

        val stubHost = StubExtensionHost(records) { _, preferred ->
            when (preferred) {
                "ext.good" -> listOf(
                    "ext.good" to AudioStream(
                        url = "https://good.example.com/track.flac",
                        headers = emptyMap(),
                        mimeType = "audio/flac",
                        durationMs = 3_000L,
                        codec = "flac",
                        bitDepth = 16,
                        sampleRate = 44_100,
                        transform = transform,
                    ),
                )
                else -> listOf(
                    "ext.broken" to AudioStream(
                        url = "https://broken.example.com/track.flac",
                        headers = emptyMap(),
                        mimeType = "audio/flac",
                        durationMs = 3_000L,
                        codec = "flac",
                    ),
                )
            }
        }

        val fetcher = DesktopStreamFetcher { url, _ ->
            when {
                url.contains("broken.example.com") -> DesktopFetchedStream(
                    statusCode = 429,
                    contentLength = 0L,
                    contentType = "text/plain",
                    inputStream = ByteArrayInputStream(ByteArray(0)),
                    resource = Closeable {},
                )
                else -> DesktopFetchedStream(
                    statusCode = 200,
                    contentLength = encryptedFlac.size.toLong(),
                    contentType = "audio/flac",
                    inputStream = ByteArrayInputStream(encryptedFlac),
                    resource = Closeable {},
                )
            }
        }

        val stubLyrics = StubLyricsResolver(
            DesktopLyrics(
                trackKey = "t1",
                provider = "Test",
                synced = true,
                wordSynced = false,
                lines = listOf(DesktopLyricLine(startMs = 1000L, text = "Hello world")),
            ),
        )

        val manager = DesktopDownloadManagerImpl(
            paths = paths,
            settingsStore = settings,
            extensions = stubHost,
            lyricsResolver = stubLyrics,
            fetcher = fetcher,
        )

        try {
            val track = DesktopAudioTrack(
                id = "t1",
                uri = "spotify:track:t1",
                title = "Crystal: Dawn?",
                artist = "Aria",
                album = "Morning",
                durationMs = 3_000L,
                source = DesktopTrackSource.SPOTIFY_WEB,
            )

            // First attempt fails via Broken Source (HTTP 429) and recommends Good Source as alternate.
            manager.enqueue(track)
            val failedItem = manager.items.first { list ->
                list.firstOrNull { it.trackId == "t1" }?.state == DesktopDownloadState.FAILED
            }.first { it.trackId == "t1" }

            assertEquals(listOf("ext.broken"), failedItem.triedSourceIds)
            assertTrue(failedItem.failureReason?.contains("HTTP 429") == true)
            assertEquals("ext.good", failedItem.alternateSourceId)
            assertEquals("Good Source", failedItem.alternateSourceName)

            // Retry with alternate source decrypts Blowfish, embeds FLAC tags + .lrc into custom folder.
            manager.retry("t1", alternateSourceId = failedItem.alternateSourceId)
            val completed = manager.items.first { list ->
                list.firstOrNull { it.trackId == "t1" }?.state == DesktopDownloadState.COMPLETED
            }.first { it.trackId == "t1" }

            val outFile = File(completed.outputPath.orEmpty())
            assertTrue(outFile.isFile)
            assertEquals(customDir.canonicalPath, outFile.parentFile.canonicalPath)
            assertEquals("Aria - Crystal_ Dawn_.flac", outFile.name)
            assertNotNull(completed.lrcPath)
            assertTrue(File(completed.lrcPath.orEmpty()).isFile)
            assertEquals("Crystal: Dawn?", DesktopAudioTagReader.readTrack(outFile).title)
            assertNotNull(manager.downloadedTrack("t1"))

            // Verify retryAllFailed picks up failed items.
            val track2 = track.copy(id = "t2", uri = "spotify:track:t2", title = "Second Track")
            manager.enqueue(track2)
            manager.items.first { list ->
                list.firstOrNull { it.trackId == "t2" }?.state == DesktopDownloadState.FAILED
            }
            val retriedCount = manager.retryAllFailed()
            assertEquals(1, retriedCount)
        } finally {
            manager.close()
        }
    }

    private fun buildValidFlacBytes(audioPayloadSize: Int = 512): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        out.write(0x80) // isLast=1, type=0 (STREAMINFO)
        out.write(0x00)
        out.write(0x00)
        out.write(34)
        val info = ByteArray(34)
        info[0] = 0x10
        info[2] = 0x10
        val sampleRate = 44_100L
        val channelsMinusOne = 1L
        val bitsMinusOne = 15L
        val totalSamples = sampleRate * 3L
        val packed = (sampleRate shl 44) or (channelsMinusOne shl 41) or (bitsMinusOne shl 36) or totalSamples
        for (i in 0 until 8) {
            info[10 + i] = ((packed ushr (56 - i * 8)) and 0xFFL).toByte()
        }
        out.write(info)
        val frames = ByteArray(audioPayloadSize) { i -> (i and 0xFF).toByte() }
        frames[0] = 0xFF.toByte()
        frames[1] = 0xF8.toByte()
        out.write(frames)
        return out.toByteArray()
    }

    private fun buildValidMp3Bytes(): ByteArray {
        val buf = ByteArray(16_000)
        buf[0] = 0xFF.toByte()
        buf[1] = 0xFB.toByte()
        buf[2] = 0x90.toByte()
        buf[3] = 0x00
        return buf
    }

    private fun encryptFirstSegmentBlowfish(
        plain: ByteArray,
        keyHex: String,
        ivHex: String,
        segmentBytes: Int,
    ): ByteArray {
        val result = plain.copyOf()
        val key = SecretKeySpec(hexToBytes(keyHex), "Blowfish")
        val iv = IvParameterSpec(hexToBytes(ivHex))
        val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, iv)
        val encrypted = cipher.doFinal(plain, 0, segmentBytes)
        encrypted.copyInto(result, 0)
        return result
    }

    private fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { i ->
        ((hex[i * 2].digitToInt(16) shl 4) or hex[i * 2 + 1].digitToInt(16)).toByte()
    }
}
