package com.music.spotui.data.offline

import com.music.spotui.data.entity.Lyrics
import java.io.File
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Embeds a downloaded song's lyrics, metadata, and cover into its audio file at download time.
 *
 * Revera already keeps the lyrics beside the download as JSON ([LyricsApi.keepForOffline]),
 * which is what its own player reads offline. This is the other half: the file itself carries
 * its lyrics and its cover, so other players show them — Musync reads USLT/SYLT and APIC out
 * of an MP3, `©lyr` and `covr` out of an M4A, and a `<basename>.lrc` sidecar next to a FLAC.
 *
 * Format-specific writers live in [LyricsEmbedderFlac], [LyricsEmbedderMp3],
 * [LyricsEmbedderM4a], and [LyricsEmbedderLrc].
 *
 * Safety contract: the original is never opened for writing on the slow path (temp file +
 * verify + atomic rename); an in-place overwrite only happens for an MP3 tag that fits where
 * the old one sat, and the head is re-read and compared afterwards. Any failure leaves the
 * downloaded file untouched and returns false — the download itself never fails for lyrics or cover.
 *
 * No `android.*` import on purpose: the byte writers are pure JVM and unit-tested.
 */
object LyricsEmbedder {
    /** One file rewritten at a time: a whole file in memory is fine once, not three times. */
    private val embedMutex = Mutex()

    /** Standard fields shown by MediaStore and players outside Revera. */
    data class TrackMetadata(val title: String, val artist: String, val album: String) {
        val entries: List<Pair<String, String>>
            get() = listOf(
                "TITLE" to title,
                "ARTIST" to artist,
                "ALBUM" to album,
            ).filter { it.second.isNotBlank() }
    }

    /** A cover image to embed, as downloaded (JPEG or PNG by magic bytes). */
    internal data class CoverImage(val bytes: ByteArray, val mime: String) {
        val isJpeg: Boolean get() = mime == "image/jpeg"
    }

    internal data class RebuiltMp3Tag(val tagBytes: ByteArray, val audioOffset: Int, val fitsInPlace: Boolean)

    /** JPEG/PNG by magic bytes, or null when the bytes are not a cover image. */
    internal fun coverImage(bytes: ByteArray?): CoverImage? = LyricsEmbedderLrc.coverImage(bytes)

    /** `[mm:ss.cc]`, the form LRC and the sync editor use. Minutes are not capped at 99. */
    internal fun lrcTimestamp(ms: Long): String = LyricsEmbedderLrc.lrcTimestamp(ms)

    /**
     * The lyrics as text for a tag: `[mm:ss.cc]line` per line when synchronised,
     * plain lines otherwise. Word timings are line-level only here — the words live
     * in the JSON kept beside the download, not in the file.
     */
    fun lrcText(lyrics: Lyrics): String = LyricsEmbedderLrc.lrcText(lyrics)

    internal fun flacAudioOffset(bytes: ByteArray): Int = LyricsEmbedderFlac.audioOffset(bytes)

    internal fun rebuildFlacHead(
        head: ByteArray,
        lrc: String,
        cover: CoverImage? = null,
        metadata: TrackMetadata? = null,
    ): ByteArray = LyricsEmbedderFlac.rebuildHead(head, lrc, cover, metadata)

    internal fun readFlacLyrics(head: ByteArray): String? = LyricsEmbedderFlac.readLyrics(head)

    internal fun readFlacPicture(head: ByteArray): ByteArray? = LyricsEmbedderFlac.readPicture(head)

    internal fun rebuildMp3Tag(
        tagBytes: ByteArray,
        lyrics: Lyrics?,
        cover: CoverImage? = null,
        metadata: TrackMetadata? = null,
    ): RebuiltMp3Tag = LyricsEmbedderMp3.rebuildTag(tagBytes, lyrics, cover, metadata)

    internal fun readMp3Uslt(tagBytes: ByteArray): String? = LyricsEmbedderMp3.readUslt(tagBytes)

    internal fun readMp3Apic(tagBytes: ByteArray): ByteArray? = LyricsEmbedderMp3.readApic(tagBytes)

    internal fun embedM4a(
        bytes: ByteArray,
        lrc: String,
        cover: CoverImage? = null,
        metadata: TrackMetadata? = null,
    ): ByteArray = LyricsEmbedderM4a.embed(bytes, lrc, cover, metadata)

    internal fun readM4aLyrics(bytes: ByteArray): String? = LyricsEmbedderM4a.readLyrics(bytes)

    internal fun readM4aCover(bytes: ByteArray): ByteArray? = LyricsEmbedderM4a.readCover(bytes)

    /**
     * Embeds [lyrics], [cover], and [metadata] into [file] (format by [ext]: flac, mp3, m4a).
     * Lyrics and cover may be absent: no lyrics leaves the file's own lyrics frames alone,
     * and no cover leaves its cover alone. Blank metadata fields are likewise left alone.
     * Returns true when the file was rewritten; false leaves the file untouched.
     * A visible FLAC also gets a `.lrc` sidecar next to it, which is what Musync
     * reads for FLAC (it does not read Vorbis LYRICS).
     */
    suspend fun embed(
        file: File,
        ext: String,
        lyrics: Lyrics?,
        cover: ByteArray?,
        public: Boolean,
        metadata: TrackMetadata? = null,
    ): Boolean {
        val lrc = lyrics?.let { lrcText(it) } ?: ""
        val image = coverImage(cover)
        if (lrc.isBlank() && image == null && metadata?.entries.orEmpty().isEmpty()) return false
        return embedMutex.withLock {
            val normalizedExt = ext.lowercase(Locale.ROOT)
            val ok = runCatching {
                when (normalizedExt) {
                    "flac" -> LyricsEmbedderFlac.embedFile(file, lrc, image, metadata)
                    "mp3" -> LyricsEmbedderMp3.embedFile(file, lyrics, lrc, image, metadata)
                    "m4a" -> LyricsEmbedderM4a.embedFile(file, lrc, image, metadata)
                    else -> false
                }
            }.getOrDefault(false)
            if (ok && public && normalizedExt == "flac" && lrc.isNotBlank()) {
                runCatching { LyricsEmbedderLrc.writeSidecarLrc(file, lrc) }
            }
            ok
        }
    }
}
