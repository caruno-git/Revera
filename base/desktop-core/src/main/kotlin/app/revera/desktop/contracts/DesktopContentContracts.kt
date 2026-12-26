/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.TrackInfo
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.Closeable
import java.io.File

data class DesktopExtensionRecord(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val author: String,
    val description: String,
    val enabled: Boolean,
    val builtin: Boolean,
    val sha256: String,
    val actions: List<String>,
    val hasSettings: Boolean,
    val lastError: String? = null,
    val installedAtMs: Long = 0L,
    val logsCount: Int = 0,
)

data class DesktopExtensionLogEntry(
    val timestampMs: Long,
    val extensionId: String,
    val message: String,
)

interface DesktopExtensionHost : Closeable {
    val extensions: StateFlow<List<DesktopExtensionRecord>>
    val logs: StateFlow<List<DesktopExtensionLogEntry>>
    val ready: StateFlow<Boolean>

    suspend fun initialize()

    suspend fun installZip(zipFile: File, grantAll: Boolean = true): DesktopExtensionRecord

    suspend fun installBytes(zipBytes: ByteArray, source: String, grantAll: Boolean = true): DesktopExtensionRecord

    suspend fun uninstall(extensionId: String)

    suspend fun setEnabled(extensionId: String, enabled: Boolean)

    fun getSetting(extensionId: String, key: String): String?

    fun setSetting(extensionId: String, key: String, jsonValue: String)

    suspend fun resolveAudio(
        track: TrackInfo,
        ahead: Boolean = false,
        preferredExtensionId: String? = null,
    ): AudioStream?

    suspend fun resolveDownload(
        track: TrackInfo,
        preferredExtensionId: String? = null,
    ): List<Pair<String, AudioStream>>

    suspend fun resolveLyrics(track: TrackInfo, extensionId: String): LyricsResult?

    fun audioSourceIds(): List<String>

    fun downloadSourceIds(): List<String>

    fun lyricsSourceIds(): List<String>

    fun logsFor(extensionId: String): List<DesktopExtensionLogEntry>

    fun clearLogs(extensionId: String? = null)
}

@Serializable
enum class DesktopDownloadState {
    QUEUED,
    RESOLVING,
    DOWNLOADING,
    TAGGING,
    COMPLETED,
    FAILED,
    UNAVAILABLE,
    CANCELLED,
}

@Serializable
data class DesktopDownloadItem(
    val trackId: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val state: DesktopDownloadState = DesktopDownloadState.QUEUED,
    val progress: Float = 0f,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val outputPath: String? = null,
    val lrcPath: String? = null,
    val sourceId: String? = null,
    val sourceName: String? = null,
    val triedSourceIds: List<String> = emptyList(),
    val failureReason: String? = null,
    val alternateSourceId: String? = null,
    val alternateSourceName: String? = null,
    val qualityLabel: String? = null,
    val updatedAtMs: Long = 0L,
)

interface DesktopDownloadManager : Closeable {
    val items: StateFlow<List<DesktopDownloadItem>>

    suspend fun enqueue(
        track: DesktopAudioTrack,
        preferredSourceId: String? = null,
    ): DesktopDownloadItem

    suspend fun retry(trackId: String, alternateSourceId: String? = null)

    suspend fun retryAllFailed(): Int

    suspend fun cancel(trackId: String)

    suspend fun remove(trackId: String, deleteFile: Boolean = false)

    fun downloadedTrack(trackId: String): DesktopDownloadItem?
}

@Serializable
data class DesktopLyricWord(
    val startMs: Long,
    val endMs: Long? = null,
    val text: String,
)

@Serializable
data class DesktopLyricLine(
    val startMs: Long,
    val endMs: Long? = null,
    val text: String,
    val words: List<DesktopLyricWord> = emptyList(),
    val translation: String? = null,
    val romanization: String? = null,
    val voice: Int? = null,
    val background: String? = null,
)

@Serializable
data class DesktopLyrics(
    val trackKey: String,
    val provider: String,
    val synced: Boolean,
    val wordSynced: Boolean,
    val lines: List<DesktopLyricLine>,
    val language: String? = null,
    val translationLanguage: String? = null,
    val colors: List<Int>? = null,
)

enum class DesktopLyricsTranslationNotice {
    UNCHANGED,
    UNAVAILABLE,
}

sealed interface DesktopLyricsState {
    data object Idle : DesktopLyricsState

    data class Loading(
        val trackKey: String,
        val selectedProvider: String? = null,
    ) : DesktopLyricsState

    data class Loaded(
        val lyrics: DesktopLyrics,
        val availableProviders: List<String>,
        val selectedProvider: String? = null,
        val translating: Boolean = false,
        val translatedLines: List<String>? = null,
        val translationLanguage: String? = null,
        val translationNotice: DesktopLyricsTranslationNotice? = null,
    ) : DesktopLyricsState

    data class Unavailable(
        val trackKey: String,
        val reason: String,
        val selectedProvider: String? = null,
    ) : DesktopLyricsState
}

interface DesktopLyricsResolver {
    suspend fun resolve(
        track: DesktopAudioTrack,
        preferredProvider: String? = null,
        forceRefresh: Boolean = false,
    ): DesktopLyrics?

    fun cached(trackKey: String): DesktopLyrics?

    fun availableProviders(): List<String>

    suspend fun clearCache()
}

@Serializable
data class DesktopLocalTrack(
    val id: String,
    val path: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String = "",
    val durationMs: Long = 0L,
    val trackNumber: Int = 0,
    val year: Int? = null,
    val folder: String = "",
    val codec: String = "",
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val bitrateKbps: Int = 0,
    val lrcPath: String? = null,
    val sizeBytes: Long = 0L,
    val lastModifiedMs: Long = 0L,
) {
    fun toAudioTrack(): DesktopAudioTrack = DesktopAudioTrack(
        id = id,
        uri = "local:track:$id",
        title = title,
        artist = artist,
        artists = if (artist.isBlank()) emptyList() else artist.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        album = album,
        durationMs = durationMs,
        source = DesktopTrackSource.LOCAL_FILE,
        localPath = path,
        codec = codec.ifBlank { null },
        sampleRateHz = sampleRateHz.takeIf { it > 0 },
        bitDepth = bitDepth.takeIf { it > 0 },
        bitrateKbps = bitrateKbps.takeIf { it > 0 },
    )
}

data class DesktopLocalAlbum(
    val id: String,
    val name: String,
    val artist: String,
    val year: Int?,
    val tracks: List<DesktopLocalTrack>,
    val coverTrackPath: String?,
)

data class DesktopLocalArtist(
    val name: String,
    val albums: List<DesktopLocalAlbum>,
    val trackCount: Int,
)

data class DesktopLocalLibrarySnapshot(
    val tracks: List<DesktopLocalTrack> = emptyList(),
    val albums: List<DesktopLocalAlbum> = emptyList(),
    val artists: List<DesktopLocalArtist> = emptyList(),
    val folders: List<Pair<String, Int>> = emptyList(),
    val scanning: Boolean = false,
    val lastScanMs: Long = 0L,
)

interface DesktopLocalMusicScanner {
    val snapshot: StateFlow<DesktopLocalLibrarySnapshot>

    suspend fun scan(
        directories: List<String>,
        excludedFolders: Set<String> = emptySet(),
    ): DesktopLocalLibrarySnapshot

    fun readCoverArt(trackPath: String): ByteArray?
}
