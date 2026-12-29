package com.music.spotui.data.offline

import android.media.MediaScannerConnection
import android.util.Log
import app.myspoti.extensions.SettingSection
import app.myspoti.host.android.Covers
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.LyricsOfflinePref
import com.music.spotui.data.preferences.isDownloadsEnabled
import com.music.spotui.di.Graph
import com.music.spotui.extensions.Extensions
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Stages 2 & 3 of [OfflineDownloader]: AAC transcoding for SMALL quality, cover download,
 * metadata/lyrics/cover container embedding, and atomic commit to SAF, public storage, or
 * encrypted private storage.
 */
internal object OfflineDownloadCommit {
    private const val TAG = "Offline"
    /** How long a download waits for the lyrics before going on without them. */
    private const val LYRICS_WAIT_MS = 15_000L
    private const val MIN_ENCODED_BYTES = 10_000L

    private val UNSAFE_NAME_RE = Regex("[/\\\\:*?\"<>|\\p{Cntrl}]")
    private val WHITESPACE_RE = Regex("\\s+")

    /** Two AAC encodes at once at most: the CPU stays free for the rest of the app. */
    private val encodeSlots = Semaphore(2)

    suspend fun execute(
        r: OfflineDownloader.Request,
        watcherScope: CoroutineScope,
        setStatus: suspend (String, OfflineStatus?) -> Unit,
    ): OfflineTrack {
        if (!isDownloadsEnabled(Graph.app)) throw OfflineDownloadSource.Unavailable("downloads are off")
        val quality = OfflineDownloadSource.qualityOf(r)
        val tmp = OfflineStore.tmpDir
        val audioTmp = File(tmp, "${r.trackId}.part")
        try {
            val meta = OfflineDownloadSource.trackMeta(r)
            Log.i(TAG, "${meta.title}: isrc=${meta.isrc ?: "-"}")

            val file = OfflineDownloadSource.resolveAndFetch(r, meta, audioTmp, quality, watcherScope, setStatus)
            currentCoroutineContext().ensureActive()

            // Visible/SAF files use a readable name ("Artist - Title [trackId].flac"); private files keep the bare track id.
            val safTree = OfflineStore.activeSafTreeUri
            val public = safTree != null || OfflineStore.isPublicAudio
            val ext = if (file.lossy != null) file.lossy
            else if (quality == DownloadQuality.SMALL) "m4a" else "flac"
            val name = if (public) publicFileName(meta.title, meta.artist, r.trackId, ext) else "${r.trackId}.$ext"
            val out = if (safTree != null) File(tmp, "${r.trackId}.saf.$ext") else File(OfflineStore.songAudioDir, name)
            if (safTree == null && public) OfflineStore.songAudioDir.mkdirs()

            stageAudioFile(r.trackId, audioTmp, out, file, quality)

            // The audio is complete on disk from here on: "stop all" must not interrupt this last
            // part, or the file would stay out of the index and be swept as a stray at startup.
            return withContext(NonCancellable) {
                var committed = false
                try {
                    val coverFile = runCatching {
                        val c = File(OfflineStore.coverDir, "${r.trackId}.jpg")
                        OfflineDownloadTransport.httpGet(Covers.large(meta.coverUrl), c)
                        c
                    }.getOrNull()
                    val embeddedLrc = embedMetadataLyricsAndCoverInFile(
                        r = r,
                        meta = meta,
                        file = out,
                        ext = ext,
                        coverFile = coverFile,
                        writeSidecar = safTree == null && public,
                    )
                    val safDocUri = if (safTree != null) {
                        val doc = runInterruptible(Dispatchers.IO) {
                            SafDownloadDir.writeFile(Graph.app, safTree, name, mimeForExt(ext), out)
                        }
                        if (!embeddedLrc.isNullOrBlank()) {
                            runInterruptible(Dispatchers.IO) {
                                SafDownloadDir.writeText(Graph.app, safTree, SafDownloadDir.lrcSidecarName(name), "text/plain", embeddedLrc)
                            }
                        }
                        doc
                    } else {
                        if (public) {
                            MediaScannerConnection.scanFile(Graph.app, arrayOf(out.path), arrayOf(mimeForExt(ext)), null)
                        } else {
                            runInterruptible(Dispatchers.IO) { OfflineCrypto.encryptInPlace(Graph.app, out) }
                        }
                        null
                    }
                    val bytes = out.length()
                    val track = OfflineTrack(
                        trackId = r.trackId,
                        title = meta.title,
                        artist = meta.artist,
                        album = meta.album,
                        albumId = meta.albumId,
                        durationMs = meta.durationMs,
                        coverUrl = meta.coverUrl,
                        file = name,
                        cover = coverFile?.name ?: "",
                        source = if (quality == DownloadQuality.SMALL && file.lossy == null) {
                            "${OfflineDownloadSource.providerWithoutQuality(file.providerName)} AAC ${AacTranscoder.BITRATE / 1000} kbit/s"
                        } else file.provider,
                        verified = file.isrcMatched,
                        bytes = bytes,
                        addedAt = System.currentTimeMillis(),
                        providerId = file.extensionId,
                        extensionQuality = Extensions.qualityLine(file.extensionId, SettingSection.DOWNLOADS),
                        public = public,
                        qualityFallback = quality.name.takeIf { file.qualityFallback },
                        contentUri = safDocUri?.toString(),
                        treeUri = safTree?.toString(),
                    )
                    committed = true
                    track
                } finally {
                    if (safTree != null || !committed) out.delete()
                }
            }
        } finally {
            audioTmp.delete()
        }
    }

    private suspend fun stageAudioFile(
        trackId: String,
        audioTmp: File,
        out: File,
        file: OfflineDownloadSource.Fetched,
        quality: DownloadQuality,
    ) {
        if (file.lossy == null && quality == DownloadQuality.SMALL) {
            val aacTmp = File(OfflineStore.tmpDir, "$trackId.m4apart")
            try {
                encodeSlots.withPermit {
                    runInterruptible(Dispatchers.Default) { AacTranscoder.transcode(audioTmp, aacTmp) }
                }
                if (aacTmp.length() < MIN_ENCODED_BYTES || !moveFile(aacTmp, out)) {
                    throw IOException("could not encode the small file")
                }
            } finally {
                aacTmp.delete()
            }
        } else {
            if (!moveFile(audioTmp, out)) throw IOException("could not move the file")
        }
    }

    /**
     * Embeds the track's standard metadata, lyrics and cover into the just-downloaded [file], for
     * other players. Metadata always comes from Spotify; lyrics use the same setting as keeping
     * them beside the download ("Download lyrics with songs"), and the cover is [coverFile].
     * A timeout, missing lyrics/cover, or an embedding error never fails the download.
     */
    private suspend fun embedMetadataLyricsAndCoverInFile(
        r: OfflineDownloader.Request,
        meta: OfflineDownloadSource.Meta,
        file: File,
        ext: String,
        coverFile: File?,
        writeSidecar: Boolean,
    ): String? {
        val cover = coverFile?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
        var lyrics: Lyrics? = null
        if (LyricsOfflinePref.on) {
            val track = LyricsApi.Track(
                r.trackId.takeUnless { OfflineSongKey.ytmUri(it) != null }.orEmpty(),
                meta.title,
                meta.artist,
                meta.album,
                meta.durationMs,
                meta.coverUrl,
                offlineKey = r.trackId,
            )
            lyrics = withTimeoutOrNull(LYRICS_WAIT_MS) {
                runCatching { LyricsApi.fetch(track) }.getOrNull()
            }?.takeIf { LyricsApi.keepable(it) }
        }
        val tags = LyricsEmbedder.TrackMetadata(meta.title, meta.artist, meta.album)
        val ok = runCatching { LyricsEmbedder.embed(file, ext, lyrics, cover, writeSidecar, tags) }
            .onSuccess { if (it) Log.i(TAG, "${meta.title}: metadata, lyrics and cover embedded in the file") }
            .onFailure { Log.w(TAG, "${meta.title}: metadata/lyrics/cover not embedded: ${it.message}") }
            .getOrDefault(false)
        return if (ok) lyrics?.let(LyricsEmbedder::lrcText) else null
    }

    /**
     * A readable file name for a visible download: "Artist - Title [trackId].flac". The track id
     * stays in the name so two recordings of one song never collide; characters a file manager
     * or MediaStore would choke on are replaced, and the readable part is capped so the whole
     * name stays well under the 255-byte file-name limit (shrunk by bytes, not characters).
     */
    fun publicFileName(title: String, artist: String, trackId: String, ext: String): String {
        val clean = { s: String ->
            s.replace(UNSAFE_NAME_RE, "-").replace(WHITESPACE_RE, " ").trim()
        }
        var head = listOf(clean(artist), clean(title)).filter { it.isNotEmpty() }.joinToString(" - ")
            .take(100).trimEnd('-', ' ', '.')
        while (head.isNotEmpty() && "$head [$trackId].$ext".toByteArray(Charsets.UTF_8).size > 200) {
            head = head.dropLast(1).trimEnd('-', ' ', '.')
        }
        val base = if (head.isEmpty()) trackId else "$head [$trackId]"
        return "$base.$ext"
    }

    /** The MIME type MediaStore wants for a scanned download. */
    fun mimeForExt(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        else -> "audio/*"
    }

    /**
     * Moves [from] to [to]: a rename when both are on one filesystem, else a copy (the temp
     * folder is internal storage, the Download folder is shared storage: a rename across them fails).
     * A copy that ends short leaves no partial file behind.
     */
    private fun moveFile(from: File, to: File): Boolean {
        if (from.renameTo(to)) return true
        val ok = runCatching {
            to.parentFile?.mkdirs()
            from.inputStream().use { input -> to.outputStream().use { output -> input.copyTo(output) } }
            from.length() == to.length()
        }.getOrDefault(false)
        if (ok) from.delete() else to.delete()
        return ok
    }
}
