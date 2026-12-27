package com.music.spotui.data.offline

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * MP4/M4A atom reader/writer for [LyricsEmbedder]: updates `©lyr`, `covr`, `©nam`, `©ART`, and
 * `©alb` under `moov > udta > meta > ilst` and fixes up `stco`/`co64` chunk offsets when `moov`
 * sits before `mdat`. Pure JVM (no `android.*` imports).
 */
internal object LyricsEmbedderM4a {
    /** Whole-file reads (M4A only) stop here: a song is never this big. */
    private const val MAX_FILE_BYTES = 256L * 1024 * 1024

    private val LYR_TYPE = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
    private val COVR_TYPE = "covr".toByteArray(Charsets.US_ASCII)
    private val TITLE_TYPE = byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte())
    private val ARTIST_TYPE = byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte())
    private val ALBUM_TYPE = byteArrayOf(0xA9.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 'b'.code.toByte())

    private class AtomHeader(val offset: Int, val size: Long, val headerSize: Int, val type: ByteArray)

    /**
     * The whole file with `©lyr`, `covr`, and metadata atoms replaced/added. Throws when the
     * structure can't be navigated safely.
     */
    fun embed(
        bytes: ByteArray,
        lrc: String,
        cover: LyricsEmbedder.CoverImage? = null,
        metadata: LyricsEmbedder.TrackMetadata? = null,
    ): ByteArray {
        val top = parseChildren(bytes, 0, bytes.size)
        val moov = findByType(top, typeBytes("moov")) ?: throw IllegalArgumentException("no moov atom")
        val moovPayload = bytes.copyOfRange(moov.offset + moov.headerSize, (moov.offset + moov.size).toInt())
        val newMoovPayload = rebuildMoovWithIlst(moovPayload) { ilstPayload ->
            // A blank LRC leaves ©lyr as it is: no lyrics found must not fabricate
            // an empty frame, nor delete one the source file carries.
            var p = ilstPayload
            if (lrc.isNotBlank()) p = rebuildWithChild(p, LYR_TYPE, buildTextAtom(LYR_TYPE, lrc))
            metadata?.entries?.forEach { (key, value) ->
                val type = when (key) {
                    "TITLE" -> TITLE_TYPE
                    "ARTIST" -> ARTIST_TYPE
                    "ALBUM" -> ALBUM_TYPE
                    else -> return@forEach
                }
                p = rebuildWithChild(p, type, buildTextAtom(type, value))
            }
            if (cover != null) p = rebuildWithChild(p, COVR_TYPE, buildCovrAtom(cover))
            p
        }
        val newMoov = makeAtom(typeBytes("moov"), newMoovPayload)
        val delta = newMoov.size.toLong() - moov.size
        // Fix chunk offsets for the chunks that sit after moov: growing moov pushes
        // them down by `delta`. The threshold is the end of the old moov: every chunk
        // offset at or past it moved by exactly `delta`, whichever `mdat` it lives in.
        val fixedMoov = if (delta != 0L) shiftChunkOffsets(newMoov, delta, moov.offset + moov.size) else newMoov
        val out = ByteArrayOutputStream()
        out.write(bytes, 0, moov.offset)
        out.write(fixedMoov)
        val after = (moov.offset + moov.size).toInt()
        out.write(bytes, after, bytes.size - after)
        return out.toByteArray()
    }

    /** The `©lyr` text of [bytes], or null. Read-only, for verification. */
    fun readLyrics(bytes: ByteArray): String? {
        val (type, textBytes) = findIlstData(bytes, LYR_TYPE) ?: return null
        return when (type) {
            2L -> decodeUtf16(textBytes)
            0L, 1L -> textBytes.toString(Charsets.UTF_8)
            else -> null
        }
    }

    /** The image bytes of [bytes]'s `covr` atom, or null. Read-only, for verification. */
    fun readCover(bytes: ByteArray): ByteArray? = findIlstData(bytes, COVR_TYPE)?.second

    fun embedFile(
        file: File,
        lrc: String,
        cover: LyricsEmbedder.CoverImage?,
        metadata: LyricsEmbedder.TrackMetadata?,
    ): Boolean {
        if (file.length() > MAX_FILE_BYTES) return false
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return false
        val newBytes = runCatching { embed(bytes, lrc, cover, metadata) }.getOrNull() ?: return false
        val temp = LyricsEmbedderLrc.uniqueTemp(file)
        try {
            LyricsEmbedderLrc.deleteStaleTemps(file)
            temp.writeBytes(newBytes)
            // Verify the temp: a sane MP4 whose ©lyr and covr are the ones written.
            val written = runCatching { temp.readBytes() }.getOrNull() ?: return false
            if (lrc.isNotBlank() && readLyrics(written) != lrc) return false
            if (cover != null && readCover(written)?.contentEquals(cover.bytes) != true) return false
            LyricsEmbedderLrc.replaceAtomically(temp, file)
            return true
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun u32(bytes: ByteArray, offset: Int): Long =
        ((LyricsEmbedderLrc.u8(bytes, offset).toLong() shl 24) or
            (LyricsEmbedderLrc.u8(bytes, offset + 1).toLong() shl 16) or
            (LyricsEmbedderLrc.u8(bytes, offset + 2).toLong() shl 8) or
            LyricsEmbedderLrc.u8(bytes, offset + 3).toLong())

    private fun u64(bytes: ByteArray, offset: Int): Long = (u32(bytes, offset) shl 32) or u32(bytes, offset + 4)

    private fun u32Bytes(value: Long): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    private fun u64Bytes(value: Long): ByteArray = u32Bytes(value ushr 32) + u32Bytes(value and 0xFFFFFFFFL)

    private fun typeBytes(type: String): ByteArray = type.toByteArray(Charsets.US_ASCII)

    /** A parsed atom header, bounded by [end] — the end of the enclosing atom, not the file. */
    private fun readHeader(bytes: ByteArray, offset: Int, end: Int): AtomHeader? {
        if (offset + 8 > end) return null
        var size = u32(bytes, offset)
        var headerSize = 8
        if (size == 1L) {
            if (offset + 16 > end) return null
            size = u64(bytes, offset + 8)
            headerSize = 16
        } else if (size == 0L) {
            size = (end - offset).toLong() // extends to the end of the enclosing atom
        }
        if (size < headerSize || offset + size > end) return null
        return AtomHeader(offset, size, headerSize, bytes.copyOfRange(offset + 4, offset + 8))
    }

    private fun looksLikeType(type: ByteArray): Boolean {
        // Atom types are 4 printable ASCII bytes, or 0xA9 + 3 ASCII (©xyz).
        var i = if (type[0] == 0xA9.toByte()) 1 else 0
        while (i < 4) {
            val c = type[i].toInt() and 0xFF
            if (c < 0x20 || c > 0x7E) return false
            i++
        }
        return true
    }

    private fun parseChildren(bytes: ByteArray, base: Int, end: Int, childrenStart: Int = 0): List<AtomHeader> {
        val atoms = ArrayList<AtomHeader>()
        var offset = base + childrenStart
        while (offset + 8 <= end) {
            val header = readHeader(bytes, offset, end) ?: break
            if (!looksLikeType(header.type)) {
                // Custom atom with a non-ASCII type: skip it by its (sane) size instead
                // of stopping, so a later udta/meta/ilst isn't missed and duplicated.
                if (header.size >= 8 && offset + header.size <= end) {
                    offset += header.size.toInt()
                    continue
                }
                break
            }
            atoms += header
            offset += header.size.toInt()
        }
        return atoms
    }

    private fun findByType(atoms: List<AtomHeader>, type: ByteArray): AtomHeader? =
        atoms.firstOrNull { it.type.contentEquals(type) }

    private fun makeAtom(type: ByteArray, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(u32Bytes((8 + payload.size).toLong()))
        out.write(type)
        out.write(payload)
        return out.toByteArray()
    }

    private fun buildDataAtom(type: ByteArray, dataType: Long, valueBytes: ByteArray): ByteArray {
        val data = ByteArrayOutputStream().apply {
            write(u32Bytes((16 + valueBytes.size).toLong()))
            write(typeBytes("data"))
            write(u32Bytes(dataType))
            write(u32Bytes(0)) // locale
            write(valueBytes)
        }.toByteArray()
        return makeAtom(type, data)
    }

    /** A `covr` atom: the image in a `data` child (JPEG = 13, PNG = 14), locale 0. */
    private fun buildCovrAtom(cover: LyricsEmbedder.CoverImage): ByteArray =
        buildDataAtom(COVR_TYPE, if (cover.isJpeg) 13L else 14L, cover.bytes)

    /** An iTunes-style UTF-8 text atom, used for lyrics, title, artist and album. */
    private fun buildTextAtom(type: ByteArray, text: String): ByteArray =
        buildDataAtom(type, 1L, text.toByteArray(Charsets.UTF_8))

    /** A `meta` payload with the `hdlr` the iTunes spec requires (handler `mdir`). */
    private fun buildMetaPayload(ilst: ByteArray): ByteArray {
        val hdlr = makeAtom(
            typeBytes("hdlr"),
            ByteArrayOutputStream().apply {
                write(ByteArray(4)) // version + flags
                write(ByteArray(4)) // pre_defined
                write(typeBytes("mdir")) // handler_type: metadata
                write(ByteArray(12)) // reserved
                write(0) // empty name, null-terminated
            }.toByteArray(),
        )
        val out = ByteArrayOutputStream()
        out.write(ByteArray(4)) // meta version/flags
        out.write(hdlr)
        out.write(ilst)
        return out.toByteArray()
    }

    /** Rebuilds [payload], replacing the direct child [childType] with [newChild] (appended if absent). */
    private fun rebuildWithChild(
        payload: ByteArray,
        childType: ByteArray,
        newChild: ByteArray?,
        childrenStart: Int = 0,
    ): ByteArray {
        val children = parseChildren(payload, 0, payload.size, childrenStart)
        val existing = findByType(children, childType)
        val out = ByteArrayOutputStream()
        out.write(payload, 0, childrenStart)
        if (existing == null) {
            out.write(payload, childrenStart, payload.size - childrenStart)
            if (newChild != null) out.write(newChild)
        } else {
            out.write(payload, childrenStart, existing.offset - childrenStart)
            if (newChild != null) out.write(newChild)
            val after = existing.offset + existing.size.toInt()
            out.write(payload, after, payload.size - after)
        }
        return out.toByteArray()
    }

    /** Rebuilds the moov payload with [updateIlst] applied to the `udta > meta > ilst` chain, creating any missing parents. */
    private fun rebuildMoovWithIlst(moovPayload: ByteArray, updateIlst: (ByteArray) -> ByteArray): ByteArray {
        val udta = findByType(parseChildren(moovPayload, 0, moovPayload.size), typeBytes("udta"))
        if (udta == null) {
            val newIlst = updateIlst(ByteArray(0))
            if (newIlst.isEmpty()) return moovPayload // nothing to remove
            val meta = makeAtom(typeBytes("meta"), buildMetaPayload(makeAtom(typeBytes("ilst"), newIlst)))
            return rebuildWithChild(moovPayload, typeBytes("udta"), makeAtom(typeBytes("udta"), meta))
        }
        val udtaPayload = moovPayload.copyOfRange(udta.offset + udta.headerSize, (udta.offset + udta.size).toInt())
        val meta = findByType(parseChildren(udtaPayload, 0, udtaPayload.size), typeBytes("meta"))
        if (meta == null) {
            val newIlst = updateIlst(ByteArray(0))
            if (newIlst.isEmpty()) return moovPayload
            val ilst = makeAtom(typeBytes("ilst"), newIlst)
            val newMeta = makeAtom(typeBytes("meta"), buildMetaPayload(ilst))
            val newUdta = rebuildWithChild(udtaPayload, typeBytes("meta"), newMeta)
            return rebuildWithChild(moovPayload, typeBytes("udta"), makeAtom(typeBytes("udta"), newUdta))
        }
        val metaPayload = udtaPayload.copyOfRange(meta.offset + meta.headerSize, (meta.offset + meta.size).toInt())
        val ilst = findByType(parseChildren(metaPayload, 0, metaPayload.size, 4), typeBytes("ilst"))
        if (ilst == null) {
            val newIlst = updateIlst(ByteArray(0))
            if (newIlst.isEmpty()) return moovPayload
            val newMeta = rebuildWithChild(metaPayload, typeBytes("ilst"), makeAtom(typeBytes("ilst"), newIlst), 4)
            val newUdta = rebuildWithChild(udtaPayload, typeBytes("meta"), makeAtom(typeBytes("meta"), newMeta))
            return rebuildWithChild(moovPayload, typeBytes("udta"), makeAtom(typeBytes("udta"), newUdta))
        }
        val ilstPayload = metaPayload.copyOfRange(ilst.offset + ilst.headerSize, (ilst.offset + ilst.size).toInt())
        val newIlstPayload = updateIlst(ilstPayload)
        val newMeta = rebuildWithChild(metaPayload, typeBytes("ilst"), makeAtom(typeBytes("ilst"), newIlstPayload), 4)
        val newUdta = rebuildWithChild(udtaPayload, typeBytes("meta"), makeAtom(typeBytes("meta"), newMeta))
        return rebuildWithChild(moovPayload, typeBytes("udta"), makeAtom(typeBytes("udta"), newUdta))
    }

    /** Adds [delta] to every `stco`/`co64` entry at or past [shiftFrom] under [moovBytes]. */
    private fun shiftChunkOffsets(moovBytes: ByteArray, delta: Long, shiftFrom: Long): ByteArray {
        val bytes = moovBytes.copyOf()
        val headerSize = readHeader(bytes, 0, bytes.size)?.headerSize ?: 8
        for (trak in parseChildren(bytes, headerSize, bytes.size).filter { it.type.contentEquals(typeBytes("trak")) }) {
            fun single(parent: AtomHeader, type: String): AtomHeader? {
                val start = parent.offset + parent.headerSize
                val end = (parent.offset + parent.size).toInt()
                return findByType(parseChildren(bytes, start, end), typeBytes(type))
            }
            val mdia = single(trak, "mdia") ?: continue
            val minf = single(mdia, "minf") ?: continue
            val stbl = single(minf, "stbl") ?: continue
            single(stbl, "stco")?.let { shiftEntries(bytes, it, delta, 4, shiftFrom) }
            single(stbl, "co64")?.let { shiftEntries(bytes, it, delta, 8, shiftFrom) }
        }
        return bytes
    }

    /** Shifts the chunk-offset entries of one `stco` (4-byte) or `co64` (8-byte) atom, in place. */
    private fun shiftEntries(bytes: ByteArray, atom: AtomHeader, delta: Long, entrySize: Int, shiftFrom: Long) {
        // version/flags(4) + entry_count(4), then entries.
        val base = atom.offset + atom.headerSize
        if (base + 8 > atom.offset + atom.size) return
        val count = u32(bytes, base + 4)
        var pos = base + 8
        var remaining = count
        while (remaining > 0 && pos + entrySize <= atom.offset + atom.size) {
            val value = if (entrySize == 4) u32(bytes, pos) else u64(bytes, pos)
            if (value >= shiftFrom) {
                if (entrySize == 4) u32Bytes(value + delta).copyInto(bytes, pos)
                else u64Bytes(value + delta).copyInto(bytes, pos)
            }
            remaining--
            pos += entrySize
        }
    }

    private fun findIlstData(bytes: ByteArray, atomType: ByteArray): Pair<Long, ByteArray>? {
        val top = parseChildren(bytes, 0, bytes.size)
        val moov = findByType(top, typeBytes("moov")) ?: return null
        var current = bytes.copyOfRange(moov.offset + moov.headerSize, (moov.offset + moov.size).toInt())
        var childrenStart = 0
        for (step in listOf("udta", "meta", "ilst")) {
            val found = findByType(parseChildren(current, 0, current.size, childrenStart), typeBytes(step)) ?: return null
            current = current.copyOfRange(found.offset + found.headerSize, (found.offset + found.size).toInt())
            childrenStart = if (step == "meta") 4 else 0
        }
        val atom = findByType(parseChildren(current, 0, current.size), atomType) ?: return null
        val payload = current.copyOfRange(atom.offset + atom.headerSize, (atom.offset + atom.size).toInt())
        val data = findByType(parseChildren(payload, 0, payload.size), typeBytes("data")) ?: return null
        val start = data.offset + data.headerSize + 8 // type(4) + locale(4), then value
        val end = (data.offset + data.size).toInt()
        if (start > end) return null
        val dataType = u32(payload, data.offset + data.headerSize)
        return dataType to payload.copyOfRange(start, end)
    }

    /** UTF-16 text, big-endian unless a little-endian BOM says otherwise. */
    private fun decodeUtf16(bytes: ByteArray): String {
        if (bytes.size < 2) return ""
        var littleEndian = false
        var offset = 0
        if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            offset = 2
        } else if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            littleEndian = true
            offset = 2
        }
        val units = CharArray((bytes.size - offset) / 2) { i ->
            val a = bytes[offset + i * 2].toInt() and 0xFF
            val b = bytes[offset + i * 2 + 1].toInt() and 0xFF
            if (littleEndian) (a or (b shl 8)).toChar() else ((a shl 8) or b).toChar()
        }
        return String(units)
    }
}
