/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

/**
 * Pure-JVM RFC 6455 server-side WebSocket handshake and frame codec.
 */
object ReveraWsFrameCodec {
    const val WS_GUID: String = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    const val MAX_HEADER_BYTES: Int = 8_192
    const val MAX_FRAME_PAYLOAD_BYTES: Int = 65_536

    const val OP_CONTINUATION: Int = 0x0
    const val OP_TEXT: Int = 0x1
    const val OP_BINARY: Int = 0x2
    const val OP_CLOSE: Int = 0x8
    const val OP_PING: Int = 0x9
    const val OP_PONG: Int = 0xA

    data class HandshakeRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
    )

    data class WsFrame(
        val fin: Boolean,
        val opcode: Int,
        val payload: ByteArray,
    )

    fun computeAcceptKey(secWebSocketKey: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        val hash = digest.digest((secWebSocketKey.trim() + WS_GUID).toByteArray(StandardCharsets.US_ASCII))
        return Base64.getEncoder().encodeToString(hash)
    }

    /**
     * Reads an HTTP/1.1 upgrade request directly from [input] byte-by-byte without buffering
     * past the header terminator (`\r\n\r\n`), leaving subsequent WebSocket frame bytes intact.
     */
    fun readHandshakeRequest(input: InputStream): HandshakeRequest? {
        val buf = ByteArrayOutputStream(512)
        var state = 0
        while (buf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) break
        }
        if (state != 4) return null

        val headerText = buf.toString(StandardCharsets.ISO_8859_1.name())
        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val reqParts = lines.first().split(' ')
        if (reqParts.size < 2) return null

        val method = reqParts[0].uppercase(Locale.ROOT)
        val rawTarget = reqParts[1]
        val path = rawTarget.substringBefore('?')
        val query = ReveraJamInviteParser.parseQueryParams(rawTarget.substringAfter('?', ""))
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                val value = line.substring(colon + 1).trim()
                headers[name] = value
            }
        }
        return HandshakeRequest(method = method, path = path, query = query, headers = headers)
    }

    fun writeHandshakeResponse(output: OutputStream, secWebSocketKey: String) {
        val accept = computeAcceptKey(secWebSocketKey)
        val response = buildString {
            append("HTTP/1.1 101 Switching Protocols\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Accept: ").append(accept).append("\r\n")
            append("\r\n")
        }
        output.write(response.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    fun writeHttpError(output: OutputStream, statusCode: Int, statusText: String, body: String) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val response = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(response.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    fun readFrame(input: InputStream, maxPayloadBytes: Int = MAX_FRAME_PAYLOAD_BYTES): WsFrame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) throw EOFException("Truncated WebSocket frame header")

        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        val len7 = b1 and 0x7F

        val payloadLen: Long = when {
            len7 <= 125 -> len7.toLong()
            len7 == 126 -> {
                val ext = ByteArray(2)
                readExact(input, ext)
                (((ext[0].toInt() and 0xFF) shl 8) or (ext[1].toInt() and 0xFF)).toLong()
            }
            else -> {
                val ext = ByteArray(8)
                readExact(input, ext)
                var value = 0L
                for (i in 0 until 8) {
                    value = (value shl 8) or (ext[i].toLong() and 0xFFL)
                }
                if (value < 0L) throw IOException("Invalid 64-bit WebSocket payload length")
                value
            }
        }

        if (payloadLen > maxPayloadBytes.toLong()) {
            throw IOException("WebSocket payload length $payloadLen exceeds limit $maxPayloadBytes")
        }

        val maskKey = if (masked) ByteArray(4).also { readExact(input, it) } else null
        val payload = ByteArray(payloadLen.toInt())
        if (payload.isNotEmpty()) {
            readExact(input, payload)
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                }
            }
        }
        return WsFrame(fin = fin, opcode = opcode, payload = payload)
    }

    /**
     * Reads one complete logical message (handling fragmented continuation frames and inline
     * RFC 6455 control frames such as Ping/Pong/Close). Returns null on EOF or Close.
     */
    fun readMessage(
        input: InputStream,
        output: OutputStream,
        writeLock: Any,
        maxPayloadBytes: Int = MAX_FRAME_PAYLOAD_BYTES,
    ): WsFrame? {
        var messageOpcode = -1
        var accumulator: ByteArrayOutputStream? = null

        while (true) {
            val frame = readFrame(input, maxPayloadBytes) ?: return null
            when (frame.opcode) {
                OP_PING -> {
                    synchronized(writeLock) {
                        writePongFrame(output, frame.payload)
                    }
                }
                OP_PONG -> Unit
                OP_CLOSE -> {
                    synchronized(writeLock) {
                        runCatching { writeFrame(output, OP_CLOSE, frame.payload.take(125).toByteArray()) }
                    }
                    return null
                }
                OP_TEXT, OP_BINARY -> {
                    if (frame.fin) return frame
                    messageOpcode = frame.opcode
                    accumulator = ByteArrayOutputStream(frame.payload.size.coerceAtLeast(256)).apply {
                        write(frame.payload)
                    }
                }
                OP_CONTINUATION -> {
                    val acc = accumulator ?: throw IOException("Unexpected WebSocket continuation frame")
                    if (acc.size() + frame.payload.size > maxPayloadBytes) {
                        throw IOException("Assembled WebSocket message exceeds limit $maxPayloadBytes")
                    }
                    acc.write(frame.payload)
                    if (frame.fin) {
                        return WsFrame(fin = true, opcode = messageOpcode, payload = acc.toByteArray())
                    }
                }
                else -> throw IOException("Unsupported WebSocket opcode: ${frame.opcode}")
            }
        }
    }

    fun writeFrame(output: OutputStream, opcode: Int, payload: ByteArray) {
        val len = payload.size
        val header = when {
            len <= 125 -> byteArrayOf(
                (0x80 or (opcode and 0x0F)).toByte(),
                len.toByte(),
            )
            len <= 65_535 -> byteArrayOf(
                (0x80 or (opcode and 0x0F)).toByte(),
                126.toByte(),
                ((len ushr 8) and 0xFF).toByte(),
                (len and 0xFF).toByte(),
            )
            else -> {
                val lenLong = len.toLong()
                byteArrayOf(
                    (0x80 or (opcode and 0x0F)).toByte(),
                    127.toByte(),
                    ((lenLong ushr 56) and 0xFFL).toByte(),
                    ((lenLong ushr 48) and 0xFFL).toByte(),
                    ((lenLong ushr 40) and 0xFFL).toByte(),
                    ((lenLong ushr 32) and 0xFFL).toByte(),
                    ((lenLong ushr 24) and 0xFFL).toByte(),
                    ((lenLong ushr 16) and 0xFFL).toByte(),
                    ((lenLong ushr 8) and 0xFFL).toByte(),
                    (lenLong and 0xFFL).toByte(),
                )
            }
        }
        output.write(header)
        if (payload.isNotEmpty()) {
            output.write(payload)
        }
        output.flush()
    }

    fun writeTextFrame(output: OutputStream, text: String) =
        writeFrame(output, OP_TEXT, text.toByteArray(StandardCharsets.UTF_8))

    fun writePongFrame(output: OutputStream, payload: ByteArray) =
        writeFrame(output, OP_PONG, payload)

    fun writeCloseFrame(output: OutputStream, code: Int = 1000, reason: String = "") {
        val reasonBytes = reason.toByteArray(StandardCharsets.UTF_8).take(123).toByteArray()
        val payload = ByteArray(2 + reasonBytes.size)
        payload[0] = ((code ushr 8) and 0xFF).toByte()
        payload[1] = (code and 0xFF).toByte()
        reasonBytes.copyInto(payload, destinationOffset = 2)
        writeFrame(output, OP_CLOSE, payload)
    }

    private fun readExact(input: InputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val read = input.read(dest, offset, dest.size - offset)
            if (read < 0) throw EOFException("Unexpected EOF while reading WebSocket frame")
            offset += read
        }
    }
}
