package com.music.spotui.data.offline

import com.music.spotui.data.entity.Lyrics
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * MP3 ID3v2 reader/writer for [LyricsEmbedder]: writes USLT, SYLT, APIC, and standard text
 * frames (`TIT2`, `TPE1`, `TALB`), preserving existing ID3v2.3/v2.4 version and unknown frames.
 * Supports fast in-place rewrites when padding fits and atomic temp-file rewrites otherwise.
 * Pure JVM (no `android.*` imports).
 */
internal object LyricsEmbedderMp3 {
    /** The MP3 fast path's slack: a later edit grows into the tag instead of moving the audio. */
    private const val MP3_PADDING = 2048
    /** A tag bigger than this is refused rather than trusted (a truncated file can declare one). */
    private const val MAX_TAG_BYTES = 64 * 1024 * 1024
    private val METADATA_FRAMES = mapOf("TITLE" to "TIT2", "ARTIST" to "TPE1", "ALBUM" to "TALB")

    private class Id3Frame(val id: String, val flagsHi: Int, val flagsLo: Int, val body: ByteArray) {
        fun withFlagsLo(newFlagsLo: Int): Id3Frame = Id3Frame(id, flagsHi, newFlagsLo, body)
    }

    private class Id3Tag(
        val majorVersion: Int,
        val revision: Int,
        val frames: List<Id3Frame>,
        val audioOffset: Int,
        val declaredSize: Int,
        val hadFooter: Boolean,
        val isSupported: Boolean,
    )

    /**
     * [tagBytes] is the file's head up to the audio (empty when there is no tag).
     * Returns the new tag, where the audio starts behind it, and whether the new tag
     * fits where the old one sat (in-place overwrite, else temp + copy).
     */
    fun rebuildTag(
        tagBytes: ByteArray,
        lyrics: Lyrics?,
        cover: LyricsEmbedder.CoverImage? = null,
        metadata: LyricsEmbedder.TrackMetadata? = null,
    ): LyricsEmbedder.RebuiltMp3Tag {
        val tag = if (tagBytes.isEmpty()) null else parseId3(tagBytes)
        require(tagBytes.isEmpty() || tag != null) { "not an ID3 tag" }
        val major: Int
        val revision: Int
        val frames: List<Id3Frame>
        val audioOffset: Int
        val declared: Int
        val hadFooter: Boolean
        if (tag == null) {
            major = 4
            revision = 0
            frames = emptyList()
            audioOffset = 0
            declared = 0
            hadFooter = false
        } else {
            require(tag.isSupported) { "ID3v2.${tag.majorVersion} not supported" }
            require(tag.audioOffset <= tagBytes.size) { "truncated ID3 tag" }
            major = tag.majorVersion
            revision = tag.revision
            frames = tag.frames
            audioOffset = tag.audioOffset
            declared = tag.declaredSize
            hadFooter = tag.hadFooter
        }
        val newFrames = ArrayList<Id3Frame>()
        // A new cover replaces the one the source file carries; without one,
        // the existing cover stays (it was never ours to drop).
        val kept = frames.filter { frame ->
            (frame.id != "APIC" || cover == null) &&
                metadata?.entries?.none { (key, _) -> METADATA_FRAMES[key] == frame.id } != false
        }
        if (lyrics != null) {
            // The plain frame carries the timings too, as LRC text: SYLT is the frame
            // the spec intends, but support for it is patchy, and several players read
            // `[mm:ss.xx]` prefixes out of the plain frame instead.
            val lrc = LyricsEmbedderLrc.lrcText(lyrics)
            newFrames += kept.filter { it.id != "SYLT" && it.id != "USLT" }
            if (lyrics.synced && lyrics.lines.isNotEmpty()) newFrames += buildSyltFrame(lyrics, major)
            newFrames += buildUsltFrame(lrc, major)
        } else {
            // No lyrics found: the frames the source file carries stay as they are.
            newFrames += kept
        }
        metadata?.entries?.forEach { (key, value) ->
            newFrames += buildTextFrame(METADATA_FRAMES.getValue(key), value, major)
        }
        if (cover != null) newFrames += buildApicFrame(cover, major)
        val framesSize = newFrames.sumOf { 10 + it.body.size }
        val fitsInPlace = audioOffset > 0 && !hadFooter && framesSize <= declared
        val newTag = if (fitsInPlace) buildTag(newFrames, major, revision, bodySize = declared)
        else buildTag(newFrames, major, revision)
        return LyricsEmbedder.RebuiltMp3Tag(newTag, audioOffset, fitsInPlace)
    }

    /** The USLT text of [tagBytes], or null. Read-only, for verification. */
    fun readUslt(tagBytes: ByteArray): String? {
        val tag = parseId3(tagBytes) ?: return null
        if (!tag.isSupported) return null
        val frame = tag.frames.firstOrNull { it.id == "USLT" } ?: return null
        val body = frame.body
        if (body.size < 4) return null
        val encoding = LyricsEmbedderLrc.u8(body, 0)
        // Past encoding + language: skip the descriptor up to its terminator.
        val textStart = skipTerminatedString(body, 4, terminatorLength(encoding))
        if (textStart > body.size) return null
        return decodeId3Text(body.copyOfRange(textStart, body.size), encoding)
    }

    /** The image bytes of [tagBytes]'s APIC frame, or null. Read-only, for verification. */
    fun readApic(tagBytes: ByteArray): ByteArray? {
        val tag = parseId3(tagBytes) ?: return null
        if (!tag.isSupported) return null
        val frame = tag.frames.firstOrNull { it.id == "APIC" } ?: return null
        val body = frame.body
        if (body.size < 4) return null
        val encoding = LyricsEmbedderLrc.u8(body, 0)
        var i = 1 // past the encoding: the MIME type, up to its null byte.
        while (i < body.size && body[i] != 0.toByte()) i++
        i += 2 // the MIME terminator, then the picture-type byte.
        if (i > body.size) return null
        val imageStart = skipTerminatedString(body, i, terminatorLength(encoding))
        if (imageStart > body.size) return null
        return body.copyOfRange(imageStart, body.size)
    }

    fun embedFile(
        file: File,
        lyrics: Lyrics?,
        lrc: String,
        cover: LyricsEmbedder.CoverImage?,
        metadata: LyricsEmbedder.TrackMetadata?,
    ): Boolean {
        val tagHead = readTagHead(file) ?: return false
        val rebuilt = runCatching { rebuildTag(tagHead, lyrics, cover, metadata) }.getOrNull() ?: return false
        if (rebuilt.fitsInPlace) return overwriteHead(file, rebuilt.tagBytes)
        return embedSlow(file, rebuilt.tagBytes, rebuilt.audioOffset, lrc, cover)
    }

    /** Collapses the $FF $00 pairs an unsynchronisation pass inserted. */
    private fun removeUnsynchronisation(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < data.size) {
            out.write(data[i].toInt())
            if (data[i] == 0xFF.toByte() && i + 1 < data.size && data[i + 1] == 0.toByte()) i++
            i++
        }
        return out.toByteArray()
    }

    private fun isFrameId(id: ByteArray): Boolean =
        id.size == 4 && id.all { (it.toInt() and 0xFF) in 0x30..0x39 || (it.toInt() and 0xFF) in 0x41..0x5A }

    private fun walkFrames(
        body: ByteArray,
        major: Int,
        skipExtendedHeader: Boolean,
        unsyncBodies: Boolean = false,
    ): List<Id3Frame> {
        var offset = 0
        if (skipExtendedHeader && body.size >= 4) {
            // v2.3 states the size of what *follows* the size field; v2.4 states the
            // size of the whole extended header, itself included.
            // be32 is signed: a corrupt size with the high bit set goes negative,
            // and a negative offset would crash the frame walk below.
            val extSize = if (major == 3) LyricsEmbedderLrc.be32(body, 0) + 4 else LyricsEmbedderLrc.synch(body, 0)
            offset += extSize.coerceIn(0, body.size)
        }
        val frames = ArrayList<Id3Frame>()
        while (offset + 10 <= body.size) {
            val idBytes = body.copyOfRange(offset, offset + 4)
            if (!isFrameId(idBytes)) break // padding, or the tag is corrupt from here
            val size = if (major == 4) LyricsEmbedderLrc.synch(body, offset + 4) else LyricsEmbedderLrc.be32(body, offset + 4)
            val start = offset + 10
            // A frame of size zero is empty, not the end of the tag.
            if (size < 0 || start + size > body.size) break
            val raw = body.copyOfRange(start, start + size)
            frames += Id3Frame(
                String(idBytes, Charsets.US_ASCII),
                LyricsEmbedderLrc.u8(body, offset + 8),
                LyricsEmbedderLrc.u8(body, offset + 9),
                if (unsyncBodies) removeUnsynchronisation(raw) else raw,
            )
            offset = start + size
        }
        return frames
    }

    /**
     * Reads the tag at the head of [bytes], or null when there is none. Never throws
     * on malformed input: a truncated or nonsensical tag stops the frame walk and
     * yields whatever was read cleanly up to that point.
     */
    private fun parseId3(bytes: ByteArray): Id3Tag? {
        if (bytes.size < 10 || !LyricsEmbedderLrc.startsWithAscii(bytes, "ID3")) return null
        val major = LyricsEmbedderLrc.u8(bytes, 3)
        val revision = LyricsEmbedderLrc.u8(bytes, 4)
        val flags = LyricsEmbedderLrc.u8(bytes, 5)
        val declared = LyricsEmbedderLrc.synch(bytes, 6)
        val hadFooter = major >= 4 && (flags and 0x10) != 0
        val audioOffset = 10 + declared + if (hadFooter) 10 else 0
        if (major != 3 && major != 4) {
            return Id3Tag(major, revision, emptyList(), audioOffset, declared, hadFooter, false)
        }
        val bodyEnd = minOf(10 + declared, bytes.size)
        val body = bytes.copyOfRange(10, bodyEnd)
        val unsync = (flags and 0x80) != 0
        val frames = if (!unsync) {
            walkFrames(body, major, (flags and 0x40) != 0)
        } else {
            // v2.3 never settled whether a frame's declared size counts the stuffed
            // bytes: both readings are tried, the one yielding more frames wins.
            // Either way the bodies come back de-unsynchronised, so a v2.4 frame must
            // stop claiming to be unsynchronised — or it would be stripped twice.
            val wholeTag = walkFrames(removeUnsynchronisation(body), major, (flags and 0x40) != 0)
            val perFrame = walkFrames(body, major, (flags and 0x40) != 0, unsyncBodies = true)
            val chosen = if (perFrame.size > wholeTag.size) perFrame else wholeTag
            chosen.map { it.withFlagsLo(it.flagsLo and 0x02.inv()) }
        }
        return Id3Tag(major, revision, frames, audioOffset, declared, hadFooter, true)
    }

    /** (encoding byte, encoded text): v2.3 predates UTF-8, so UTF-16 with BOM there. */
    private fun encodeText(text: String, major: Int): Pair<Int, ByteArray> =
        if (major >= 4) 3 to text.toByteArray(Charsets.UTF_8)
        else 1 to (byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE))

    private fun terminatorLength(encoding: Int): Int = if (encoding == 1 || encoding == 2) 2 else 1

    private fun skipTerminatedString(body: ByteArray, start: Int, termLen: Int): Int {
        var i = start
        if (termLen == 2) {
            while (i + 1 < body.size && !(body[i] == 0.toByte() && body[i + 1] == 0.toByte())) i += 2
            return i + 2
        }
        while (i < body.size && body[i] != 0.toByte()) i++
        return i + 1
    }

    private fun decodeId3Text(bytes: ByteArray, encoding: Int): String {
        if (bytes.isEmpty()) return ""
        return when (encoding) {
            1 -> { // UTF-16 with BOM: little-endian unless the BOM says otherwise.
                val be = bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()
                val le = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()
                val raw = if (be || le) bytes.copyOfRange(2, bytes.size) else bytes
                raw.toString(if (be) Charsets.UTF_16BE else Charsets.UTF_16LE).trimEnd('\u0000')
            }
            else -> bytes.toString(Charsets.UTF_8)
        }
    }

    private fun buildFrame(frame: Id3Frame, major: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(frame.id.toByteArray(Charsets.US_ASCII))
        out.write(if (major == 4) LyricsEmbedderLrc.synchBytes(frame.body.size) else LyricsEmbedderLrc.be32Bytes(frame.body.size))
        out.write(frame.flagsHi)
        out.write(frame.flagsLo)
        out.write(frame.body)
        return out.toByteArray()
    }

    /**
     * A complete tag, header included. [bodySize] pins the body to an exact length
     * (in-place rewrite); left null, the body gets [padding] bytes of slack.
     */
    private fun buildTag(
        frames: List<Id3Frame>,
        major: Int,
        revision: Int,
        padding: Int = MP3_PADDING,
        bodySize: Int? = null,
    ): ByteArray {
        val framesData = ByteArrayOutputStream().apply {
            frames.forEach { write(buildFrame(it, major)) }
        }.toByteArray()
        val total = bodySize ?: (framesData.size + padding)
        require(bodySize == null || bodySize >= framesData.size) { "tag too small for frames" }
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(major)
        out.write(revision)
        out.write(0) // no unsynchronisation, no extended header, no footer
        out.write(LyricsEmbedderLrc.synchBytes(total))
        out.write(framesData)
        repeat(total - framesData.size) { out.write(0) }
        return out.toByteArray()
    }

    /** SYLT: encoding, language, timestamp format (ms), content type (lyrics), empty descriptor, then `<text><terminator><timestamp>` per line. */
    private fun buildSyltFrame(lyrics: Lyrics, major: Int): Id3Frame {
        val (encoding, _) = encodeText("", major)
        val term = ByteArray(terminatorLength(encoding))
        val body = ByteArrayOutputStream().apply {
            write(encoding)
            write("eng".toByteArray(Charsets.US_ASCII))
            write(2) // timestamps in milliseconds
            write(1) // content type: lyrics
            write(term) // empty content descriptor
            for (line in lyrics.lines) {
                // The leading newline marks a syllable as starting a new line: SYLT
                // carries no other notion of line breaks.
                val (_, textBytes) = encodeText("\n" + line.text, major)
                write(textBytes)
                write(term)
                write(LyricsEmbedderLrc.be32Bytes(line.timeMs.coerceIn(0, 0x7FFFFFFF).toInt()))
            }
        }.toByteArray()
        return Id3Frame("SYLT", 0, 0, body)
    }

    /** USLT: encoding, language, empty descriptor, then the whole text. */
    private fun buildUsltFrame(text: String, major: Int): Id3Frame {
        val (encoding, textBytes) = encodeText(text, major)
        val term = ByteArray(terminatorLength(encoding))
        val body = ByteArrayOutputStream().apply {
            write(encoding)
            write("eng".toByteArray(Charsets.US_ASCII))
            write(term)
            write(textBytes)
        }.toByteArray()
        return Id3Frame("USLT", 0, 0, body)
    }

    /** APIC: encoding, MIME, picture type 3 (front cover), empty description, image data. */
    private fun buildApicFrame(cover: LyricsEmbedder.CoverImage, major: Int): Id3Frame {
        val (encoding, _) = encodeText("", major)
        val term = ByteArray(terminatorLength(encoding))
        val body = ByteArrayOutputStream().apply {
            write(encoding)
            write(cover.mime.toByteArray(Charsets.US_ASCII))
            write(0)
            write(3) // front cover
            write(term) // empty description
            write(cover.bytes)
        }.toByteArray()
        return Id3Frame("APIC", 0, 0, body)
    }

    /** ID3 text frame: title, lead artist, or album. */
    private fun buildTextFrame(id: String, text: String, major: Int): Id3Frame {
        val (encoding, bytes) = encodeText(text, major)
        return Id3Frame(id, 0, 0, byteArrayOf(encoding.toByte()) + bytes)
    }

    private fun readTagHead(file: File): ByteArray? {
        file.inputStream().use { input ->
            val header = LyricsEmbedderLrc.readFully(input, 10) ?: return null
            if (!LyricsEmbedderLrc.startsWithAscii(header, "ID3")) return ByteArray(0) // no tag: audio starts at 0
            val declared = LyricsEmbedderLrc.synch(header, 6)
            if (10 + declared > MAX_TAG_BYTES) return null
            val hadFooter = LyricsEmbedderLrc.u8(header, 3) >= 4 && (LyricsEmbedderLrc.u8(header, 5) and 0x10) != 0
            val total = 10 + declared + if (hadFooter) 10 else 0
            if (file.length() < total) return null
            val rest = LyricsEmbedderLrc.readFully(input, total - 10) ?: return null
            return header + rest
        }
    }

    /**
     * Overwrites the tag region without touching the audio behind it, then verifies
     * the write by re-reading the head and comparing it byte for byte. The fast path
     * has no copy to fall back on, so a short or torn write must surface as a failure
     * here, not as a success the caller believes.
     */
    private fun overwriteHead(file: File, newTag: ByteArray): Boolean {
        return try {
            RandomAccessFile(file, "rw").use { handle ->
                handle.seek(0)
                handle.write(newTag)
            }
            val written = file.inputStream().use { LyricsEmbedderLrc.readFully(it, newTag.size) }
            written != null && written.contentEquals(newTag)
        } catch (_: Exception) {
            false
        }
    }

    private fun embedSlow(
        file: File,
        newTag: ByteArray,
        audioOffset: Int,
        lrc: String,
        cover: LyricsEmbedder.CoverImage?,
    ): Boolean {
        val temp = LyricsEmbedderLrc.uniqueTemp(file)
        try {
            LyricsEmbedderLrc.deleteStaleTemps(file)
            file.inputStream().use { input ->
                if (!LyricsEmbedderLrc.skipFully(input, audioOffset.toLong())) return false
                temp.outputStream().use { output ->
                    output.write(newTag)
                    LyricsEmbedderLrc.copyRemaining(input, output)
                }
            }
            if (temp.length() != newTag.size.toLong() + (file.length() - audioOffset)) return false
            val tempTag = temp.inputStream().use { LyricsEmbedderLrc.readFully(it, newTag.size) } ?: return false
            if (!tempTag.contentEquals(newTag)) return false
            if (lrc.isNotBlank() && readUslt(tempTag) != lrc) return false
            if (cover != null && readApic(tempTag)?.contentEquals(cover.bytes) != true) return false
            LyricsEmbedderLrc.replaceAtomically(temp, file)
            return true
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
