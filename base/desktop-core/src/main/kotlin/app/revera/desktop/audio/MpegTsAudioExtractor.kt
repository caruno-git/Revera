/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.ByteArrayOutputStream

/**
 * Extracts elementary ADTS AAC or MPEG Layer 1-3 audio payloads from 188-byte MPEG-TS segments.
 */
object MpegTsAudioExtractor {
    private const val PACKET_SIZE = 188
    private const val SYNC_BYTE = 0x47
    private const val STREAM_MPEG1_AUDIO = 0x03
    private const val STREAM_MPEG2_AUDIO = 0x04
    private const val STREAM_AAC_ADTS = 0x0F
    private const val STREAM_AAC_LATM = 0x11

    data class ExtractedAudio(
        val payload: ByteArray,
        val extensionHint: String,
    )

    fun isTransportStream(bytes: ByteArray): Boolean {
        if (bytes.size < PACKET_SIZE) return false
        if ((bytes[0].toInt() and 0xFF) != SYNC_BYTE) return false
        return bytes.size < PACKET_SIZE * 2 || (bytes[PACKET_SIZE].toInt() and 0xFF) == SYNC_BYTE
    }

    fun extractAudioPayload(tsBytes: ByteArray): ExtractedAudio? {
        if (!isTransportStream(tsBytes)) return null
        var pmtPid = -1
        var audioPid = -1
        var audioStreamType = -1
        val out = ByteArrayOutputStream()

        var pos = 0
        while (pos + PACKET_SIZE <= tsBytes.size) {
            if ((tsBytes[pos].toInt() and 0xFF) != SYNC_BYTE) {
                pos++
                continue
            }
            val pusi = (tsBytes[pos + 1].toInt() and 0x40) != 0
            val pid = ((tsBytes[pos + 1].toInt() and 0x1F) shl 8) or (tsBytes[pos + 2].toInt() and 0xFF)
            val afc = (tsBytes[pos + 3].toInt() ushr 4) and 0x03
            val hasPayload = (afc and 0x01) != 0
            if (!hasPayload) {
                pos += PACKET_SIZE
                continue
            }
            var payloadOff = pos + 4
            if ((afc and 0x02) != 0) {
                val adaptLen = tsBytes[payloadOff].toInt() and 0xFF
                payloadOff += 1 + adaptLen
            }
            val packetEnd = pos + PACKET_SIZE
            if (payloadOff < packetEnd) {
                if (pid == 0 && pmtPid < 0) {
                    pmtPid = parsePatPmtPid(tsBytes, payloadOff, packetEnd, pusi)
                } else if (pid == pmtPid && audioPid < 0) {
                    val found = parsePmtAudioPid(tsBytes, payloadOff, packetEnd, pusi)
                    if (found != null) {
                        audioPid = found.first
                        audioStreamType = found.second
                    }
                } else if (pid == audioPid) {
                    writePesPayload(tsBytes, payloadOff, packetEnd, pusi, out)
                }
            }
            pos += PACKET_SIZE
        }

        if (out.size() == 0) return null
        val hint = when (audioStreamType) {
            STREAM_MPEG1_AUDIO, STREAM_MPEG2_AUDIO -> "mp3"
            else -> "aac"
        }
        return ExtractedAudio(out.toByteArray(), hint)
    }

    private fun parsePatPmtPid(buf: ByteArray, start: Int, end: Int, pusi: Boolean): Int {
        var off = start
        if (pusi) {
            val pointer = buf[off].toInt() and 0xFF
            off += 1 + pointer
        }
        if (off + 12 > end) return -1
        val sectionLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
        val entriesEnd = minOf(end, off + 3 + sectionLen - 4)
        var cursor = off + 8
        while (cursor + 4 <= entriesEnd) {
            val programNum = ((buf[cursor].toInt() and 0xFF) shl 8) or (buf[cursor + 1].toInt() and 0xFF)
            val pid = ((buf[cursor + 2].toInt() and 0x1F) shl 8) or (buf[cursor + 3].toInt() and 0xFF)
            if (programNum != 0) return pid
            cursor += 4
        }
        return -1
    }

    private fun parsePmtAudioPid(buf: ByteArray, start: Int, end: Int, pusi: Boolean): Pair<Int, Int>? {
        var off = start
        if (pusi) {
            val pointer = buf[off].toInt() and 0xFF
            off += 1 + pointer
        }
        if (off + 12 > end) return null
        val sectionLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
        val progInfoLen = ((buf[off + 10].toInt() and 0x0F) shl 8) or (buf[off + 11].toInt() and 0xFF)
        val sectionEnd = minOf(end, off + 3 + sectionLen - 4)
        var cursor = off + 12 + progInfoLen
        while (cursor + 5 <= sectionEnd) {
            val streamType = buf[cursor].toInt() and 0xFF
            val esPid = ((buf[cursor + 1].toInt() and 0x1F) shl 8) or (buf[cursor + 2].toInt() and 0xFF)
            val esInfoLen = ((buf[cursor + 3].toInt() and 0x0F) shl 8) or (buf[cursor + 4].toInt() and 0xFF)
            if (streamType == STREAM_AAC_ADTS ||
                streamType == STREAM_AAC_LATM ||
                streamType == STREAM_MPEG1_AUDIO ||
                streamType == STREAM_MPEG2_AUDIO
            ) {
                return esPid to streamType
            }
            cursor += 5 + esInfoLen
        }
        return null
    }

    private fun writePesPayload(
        buf: ByteArray,
        start: Int,
        end: Int,
        pusi: Boolean,
        out: ByteArrayOutputStream,
    ) {
        var off = start
        if (pusi) {
            if (off + 9 > end) return
            val hasStartCode = buf[off] == 0.toByte() && buf[off + 1] == 0.toByte() && buf[off + 2] == 1.toByte()
            if (hasStartCode) {
                val pesHeaderLen = buf[off + 8].toInt() and 0xFF
                off += 9 + pesHeaderLen
            }
        }
        if (off < end) {
            out.write(buf, off, end - off)
        }
    }
}
