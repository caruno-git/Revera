package com.music.spotui.data.offline

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * FLAC metadata block reader/writer for [LyricsEmbedder]: rewrites Vorbis comment (`LYRICS`,
 * `TITLE`, `ARTIST`, `ALBUM`) and `PICTURE` blocks while keeping `STREAMINFO` and all other
 * blocks untouched. Pure JVM (no `android.*` imports).
 */
internal object LyricsEmbedderFlac {
    /** Vorbis comment blocks live at the head; beyond this the file is not what it claims to be. */
    private const val MAX_FLAC_HEAD_BYTES = 16 * 1024 * 1024
    private const val BLOCK_VORBIS_COMMENT = 4
    private const val BLOCK_PICTURE = 6

    private class Block(val type: Int, val payload: ByteArray)

    /** Where the audio starts in a FLAC file (end of the last metadata block), or -1. */
    fun audioOffset(bytes: ByteArray): Int {
        if (bytes.size < 4 || !LyricsEmbedderLrc.startsWithAscii(bytes, "fLaC")) return -1
        var pos = 4
        while (true) {
            if (pos + 4 > bytes.size || pos + 4 > MAX_FLAC_HEAD_BYTES) return -1
            val last = (bytes[pos].toInt() and 0x80) != 0
            val size = blockSize(bytes, pos)
            if (pos + 4 + size > bytes.size) return -1
            if (pos + 4 + size > MAX_FLAC_HEAD_BYTES) return -1
            pos += 4 + size
            if (last) return pos
        }
    }

    /**
     * [head] (from `fLaC` to the audio) with the `LYRICS` field set: the existing
     * Vorbis comment block is rebuilt (vendor and other fields untouched), or a new
     * one is inserted right after STREAMINFO. STREAMINFO itself is never touched.
     */
    fun rebuildHead(
        head: ByteArray,
        lrc: String,
        cover: LyricsEmbedder.CoverImage? = null,
        metadata: LyricsEmbedder.TrackMetadata? = null,
    ): ByteArray {
        val offset = audioOffset(head)
        require(offset in 4..head.size) { "not a FLAC head" }
        require(head.size >= 42 && (head[4].toInt() and 0x7F) == 0) { "no STREAMINFO" }
        val blocks = ArrayList<Block>()
        var pos = 4
        while (pos < offset) {
            val type = head[pos].toInt() and 0x7F
            val size = blockSize(head, pos)
            blocks += Block(type, head.copyOfRange(pos + 4, pos + 4 + size))
            pos += 4 + size
        }
        // Existing comments, minus replaced fields; the vendor string is kept as read.
        var vendor = "Revera".toByteArray(Charsets.UTF_8)
        val kept = ArrayList<Pair<String, String>>()
        val newTags = metadata?.entries.orEmpty()
        val replaceLyrics = lrc.isNotBlank()
        val commentIndex = blocks.indexOfFirst { it.type == BLOCK_VORBIS_COMMENT }
        if (commentIndex >= 0) {
            val p = blocks[commentIndex].payload
            var o = 0
            fun need(n: Int) = require(o + n <= p.size) { "corrupt Vorbis comment block" }
            need(4)
            // le32 is signed: a corrupt length with the high bit set is negative,
            // and need() alone would accept it (o + negative <= size).
            val vLen = LyricsEmbedderLrc.le32(p, o)
            o += 4
            require(vLen >= 0) { "corrupt Vorbis comment block" }
            need(vLen)
            vendor = p.copyOfRange(o, o + vLen)
            o += vLen
            need(4)
            val n = LyricsEmbedderLrc.le32(p, o)
            o += 4
            require(n >= 0) { "corrupt Vorbis comment block" }
            repeat(n) {
                need(4)
                val len = LyricsEmbedderLrc.le32(p, o)
                o += 4
                require(len >= 0) { "corrupt Vorbis comment block" }
                need(len)
                val entry = p.copyOfRange(o, o + len).toString(Charsets.UTF_8)
                o += len
                val eq = entry.indexOf('=')
                if (eq <= 0) return@repeat
                val key = entry.substring(0, eq)
                if (replaceLyrics && key.equals("LYRICS", ignoreCase = true)) return@repeat
                if (newTags.any { (tag, _) -> key.equals(tag, ignoreCase = true) }) return@repeat
                kept += key to entry.substring(eq + 1)
            }
        }
        // A blank LRC preserves any lyrics the source file carries.
        var out = ArrayList<Block>(blocks)
        if (replaceLyrics || newTags.isNotEmpty()) {
            if (replaceLyrics) kept += "LYRICS" to lrc
            kept += newTags
            val comment = ByteArrayOutputStream().apply {
                write(LyricsEmbedderLrc.le32Bytes(vendor.size))
                write(vendor)
                write(LyricsEmbedderLrc.le32Bytes(kept.size))
                for ((k, v) in kept) {
                    val e = "$k=$v".toByteArray(Charsets.UTF_8)
                    write(LyricsEmbedderLrc.le32Bytes(e.size))
                    write(e)
                }
            }.toByteArray()
            if (commentIndex >= 0) {
                out[commentIndex] = Block(BLOCK_VORBIS_COMMENT, comment)
            } else {
                // Inserted right after STREAMINFO.
                out.add(1, Block(BLOCK_VORBIS_COMMENT, comment))
            }
        }
        if (cover != null) {
            // Any picture the source file carries is replaced; the new one sits
            // after the comment block, or after STREAMINFO when there is none.
            val without = out.filter { it.type != BLOCK_PICTURE }
            val at = without.indexOfFirst { it.type == BLOCK_VORBIS_COMMENT }.let { if (it < 0) 1 else it + 1 }
            out = ArrayList<Block>(without).apply { add(at, Block(BLOCK_PICTURE, buildPictureBlock(cover))) }
        }
        val res = ByteArrayOutputStream()
        res.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.forEachIndexed { i, b ->
            require(b.payload.size <= 0xFFFFFF) { "FLAC metadata block too large (${b.payload.size} bytes)" }
            val isLast = i == out.lastIndex
            res.write((if (isLast) 0x80 else 0) or b.type)
            res.write(
                byteArrayOf(
                    ((b.payload.size ushr 16) and 0xFF).toByte(),
                    ((b.payload.size ushr 8) and 0xFF).toByte(),
                    (b.payload.size and 0xFF).toByte(),
                ),
            )
            res.write(b.payload)
        }
        return res.toByteArray()
    }

    /** The `LYRICS` value of [head]'s Vorbis comment block, or null. Read-only, for verification. */
    fun readLyrics(head: ByteArray): String? {
        val offset = audioOffset(head)
        if (offset < 0) return null
        var pos = 4
        while (pos < offset) {
            val type = head[pos].toInt() and 0x7F
            val last = (head[pos].toInt() and 0x80) != 0
            val size = blockSize(head, pos)
            if (type == BLOCK_VORBIS_COMMENT) {
                val p = head.copyOfRange(pos + 4, pos + 4 + size)
                var o = 0
                fun need(n: Int): Boolean = o + n <= p.size
                if (!need(4)) return null
                val vLen = LyricsEmbedderLrc.le32(p, o)
                o += 4
                // le32 is signed: a corrupt length with the high bit set is negative.
                if (vLen < 0 || !need(vLen)) return null
                o += vLen
                if (!need(4)) return null
                val n = LyricsEmbedderLrc.le32(p, o)
                o += 4
                if (n < 0) return null
                repeat(n) {
                    if (!need(4)) return null
                    val len = LyricsEmbedderLrc.le32(p, o)
                    o += 4
                    if (len < 0 || !need(len)) return null
                    val entry = p.copyOfRange(o, o + len).toString(Charsets.UTF_8)
                    o += len
                    val eq = entry.indexOf('=')
                    if (eq > 0 && entry.substring(0, eq).equals("LYRICS", ignoreCase = true)) {
                        return entry.substring(eq + 1)
                    }
                }
                return null
            }
            pos += 4 + size
            if (last) break
        }
        return null
    }

    /** The image bytes of [head]'s PICTURE block, or null. Read-only, for verification. */
    fun readPicture(head: ByteArray): ByteArray? {
        val offset = audioOffset(head)
        if (offset < 0 || offset > head.size) return null
        var pos = 4
        while (pos < offset) {
            val type = head[pos].toInt() and 0x7F
            val size = blockSize(head, pos)
            if (type == BLOCK_PICTURE) {
                val p = head.copyOfRange(pos + 4, pos + 4 + size)
                var o = 0
                fun need(n: Int): Boolean = o + n <= p.size
                if (!need(4)) return null
                o += 4 // picture type
                if (!need(4)) return null
                // A PICTURE payload is big-endian throughout (unlike the Vorbis
                // comment block, which is little-endian).
                val mimeLen = LyricsEmbedderLrc.be32(p, o)
                o += 4
                if (mimeLen < 0 || !need(mimeLen)) return null
                o += mimeLen
                if (!need(4)) return null
                val descLen = LyricsEmbedderLrc.be32(p, o)
                o += 4
                if (descLen < 0 || !need(descLen)) return null
                o += descLen
                if (!need(16)) return null
                o += 16 // width, height, depth, colours
                if (!need(4)) return null
                val dataLen = LyricsEmbedderLrc.be32(p, o)
                o += 4
                if (dataLen < 0 || !need(dataLen)) return null
                return p.copyOfRange(o, o + dataLen)
            }
            pos += 4 + size
        }
        return null
    }

    fun embedFile(
        file: File,
        lrc: String,
        cover: LyricsEmbedder.CoverImage?,
        metadata: LyricsEmbedder.TrackMetadata?,
    ): Boolean {
        val temp = LyricsEmbedderLrc.uniqueTemp(file)
        try {
            LyricsEmbedderLrc.deleteStaleTemps(file)
            val newHead: ByteArray
            val audioLength: Long
            file.inputStream().use { input ->
                val head = readHead(input) ?: return false
                val offset = audioOffset(head)
                if (offset < 0 || offset != head.size) return false
                newHead = rebuildHead(head, lrc, cover, metadata)
                audioLength = file.length() - offset
                temp.outputStream().use { output ->
                    output.write(newHead)
                    LyricsEmbedderLrc.copyRemaining(input, output)
                }
            }
            // Verify the temp: the LYRICS and PICTURE it carries are the ones written,
            // and the audio behind it is the same length.
            if (temp.length() != newHead.size.toLong() + audioLength) return false
            val tempHead = temp.inputStream().use { LyricsEmbedderLrc.readFully(it, newHead.size) } ?: return false
            if (lrc.isNotBlank() && readLyrics(tempHead) != lrc) return false
            if (cover != null && readPicture(tempHead)?.contentEquals(cover.bytes) != true) return false
            LyricsEmbedderLrc.replaceAtomically(temp, file)
            return true
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** A FLAC PICTURE block payload: type 3 (front cover), MIME, empty description, unknown dimensions, image data. */
    private fun buildPictureBlock(cover: LyricsEmbedder.CoverImage): ByteArray {
        val mime = cover.mime.toByteArray(Charsets.US_ASCII)
        return ByteArrayOutputStream().apply {
            write(LyricsEmbedderLrc.be32Bytes(3))
            write(LyricsEmbedderLrc.be32Bytes(mime.size))
            write(mime)
            write(LyricsEmbedderLrc.be32Bytes(0)) // empty description
            write(LyricsEmbedderLrc.be32Bytes(0)) // width
            write(LyricsEmbedderLrc.be32Bytes(0)) // height
            write(LyricsEmbedderLrc.be32Bytes(0)) // depth
            write(LyricsEmbedderLrc.be32Bytes(0)) // colours
            write(LyricsEmbedderLrc.be32Bytes(cover.bytes.size))
            write(cover.bytes)
        }.toByteArray()
    }

    /** The metadata head of a FLAC stream (magic + blocks up to the last one), or null. */
    private fun readHead(input: InputStream): ByteArray? {
        val buf = ByteArrayOutputStream()
        val magic = LyricsEmbedderLrc.readFully(input, 4) ?: return null
        if (!LyricsEmbedderLrc.startsWithAscii(magic, "fLaC")) return null
        buf.write(magic)
        while (true) {
            val header = LyricsEmbedderLrc.readFully(input, 4) ?: return null
            buf.write(header)
            val last = (header[0].toInt() and 0x80) != 0
            val size = (LyricsEmbedderLrc.u8(header, 1) shl 16) or
                (LyricsEmbedderLrc.u8(header, 2) shl 8) or
                LyricsEmbedderLrc.u8(header, 3)
            if (buf.size() + size > MAX_FLAC_HEAD_BYTES) return null
            val payload = LyricsEmbedderLrc.readFully(input, size) ?: return null
            buf.write(payload)
            if (last) break
        }
        return buf.toByteArray()
    }

    private fun blockSize(bytes: ByteArray, pos: Int): Int =
        (LyricsEmbedderLrc.u8(bytes, pos + 1) shl 16) or
            (LyricsEmbedderLrc.u8(bytes, pos + 2) shl 8) or
            LyricsEmbedderLrc.u8(bytes, pos + 3)
}
