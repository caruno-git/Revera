/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.spotify.gql

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Mints Spotify `client-token` values for the official Spotify Desktop client ID
 * (`65b708073fc0480ea92a077233ca87bd`) using the native protobuf `ConnectivitySdkData` protocol
 * (`application/x-protobuf`), since Spotify rejects JSON `js_sdk_data` requests for that ID.
 */
internal object SpotifyDesktopClientToken {
    const val DESKTOP_CLIENT_ID = "65b708073fc0480ea92a077233ca87bd"
    const val DEFAULT_DESKTOP_APP_VERSION = "1.3.14.3042"
    private const val CLIENT_TOKEN_URL = "https://clienttoken.spotify.com/v1/clienttoken"
    private const val REQUEST_CLIENT_DATA = 1L
    private const val RESPONSE_GRANTED_TOKEN = 1L
    private const val DEFAULT_EXPIRES_SEC = 86_400L
    private val PROTO_MEDIA_TYPE = "application/x-protobuf".toMediaType()

    fun isDesktopClientId(clientId: String?): Boolean =
        clientId.equals(DESKTOP_CLIENT_ID, ignoreCase = true)

    fun desktopAppPlatform(
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty(),
    ): String {
        val os = osName.lowercase(Locale.ROOT)
        val arch = osArch.lowercase(Locale.ROOT)
        val arm64 = arch.contains("aarch64") || arch.contains("arm64")
        return when {
            os.contains("win") -> if (arm64) "Win32_ARM64" else "Win32_x86_64"
            os.contains("mac") || os.contains("darwin") -> if (arm64) "OSX_ARM64" else "OSX_x86_64"
            else -> if (arm64) "Linux_ARM64" else "Linux_x86_64"
        }
    }

    fun desktopUserAgent(
        appVersion: String = DEFAULT_DESKTOP_APP_VERSION,
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty(),
    ): String = "Spotify/${appVersion.ifBlank { DEFAULT_DESKTOP_APP_VERSION }} ${desktopAppPlatform(osName, osArch)}/0 (PC desktop)"

    suspend fun mint(
        http: OkHttpClient,
        clientId: String,
        appVersion: String,
        deviceId: String,
        endpointUrl: String = CLIENT_TOKEN_URL,
    ): SpotifyClientToken {
        val version = appVersion.ifBlank { DEFAULT_DESKTOP_APP_VERSION }
        val requestBytes = encodeClientTokenRequest(
            clientId = clientId,
            clientVersion = version,
            deviceId = deviceId,
        )
        val request = Request.Builder()
            .url(endpointUrl)
            .post(requestBytes.toRequestBody(PROTO_MEDIA_TYPE))
            .header("accept", "application/x-protobuf")
            .header("user-agent", desktopUserAgent(version))
            .build()
        val (code, raw) = withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { it.code to it.body.bytes() }
        }
        if (code != 200) {
            val snippet = String(raw, StandardCharsets.UTF_8).take(160)
            throw GqlException("clienttoken", "Desktop protobuf HTTP $code: $snippet")
        }
        val parsed = parseGrantedTokenResponse(raw)
            ?: throw GqlException("clienttoken", "Desktop protobuf response did not include granted_token")
        return SpotifyClientToken(
            value = parsed.first,
            expiresAtMs = System.currentTimeMillis() + parsed.second * 1_000L,
            clientId = clientId,
        )
    }

    internal fun encodeClientTokenRequest(
        clientId: String,
        clientVersion: String,
        deviceId: String,
        osName: String = System.getProperty("os.name").orEmpty(),
        osVersion: String = System.getProperty("os.version").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty(),
    ): ByteArray {
        val platformSpecific = encodePlatformSpecificData(osName, osVersion, osArch)
        val connectivitySdk = ByteArrayOutputStream().apply {
            writeBytesField(1, platformSpecific)
            writeStringField(2, deviceId)
        }.toByteArray()
        val clientData = ByteArrayOutputStream().apply {
            writeStringField(1, clientVersion.ifBlank { DEFAULT_DESKTOP_APP_VERSION })
            writeStringField(2, clientId)
            writeBytesField(3, connectivitySdk)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            writeVarintField(1, REQUEST_CLIENT_DATA)
            writeBytesField(2, clientData)
        }.toByteArray()
    }

    internal fun parseGrantedTokenResponse(raw: ByteArray): Pair<String, Long>? {
        val reader = ProtoReader(raw)
        var responseType = 0L
        var grantedPayload: ByteArray? = null
        while (reader.hasRemaining()) {
            val tag = reader.readVarint() ?: return null
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNum == 1 && wireType == 0 -> responseType = reader.readVarint() ?: return null
                fieldNum == 2 && wireType == 2 -> grantedPayload = reader.readBytes() ?: return null
                else -> if (!reader.skipField(wireType)) return null
            }
        }
        if (responseType != RESPONSE_GRANTED_TOKEN) return null
        val granted = grantedPayload ?: return null
        val inner = ProtoReader(granted)
        var token: String? = null
        var expiresAfterSec = DEFAULT_EXPIRES_SEC
        while (inner.hasRemaining()) {
            val tag = inner.readVarint() ?: return null
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> {
                    val bytes = inner.readBytes() ?: return null
                    token = String(bytes, StandardCharsets.UTF_8)
                }
                fieldNum == 2 && wireType == 0 -> {
                    val sec = inner.readVarint() ?: return null
                    if (sec > 0L) expiresAfterSec = sec
                }
                else -> if (!inner.skipField(wireType)) return null
            }
        }
        val clean = token?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return clean to expiresAfterSec
    }

    private fun encodePlatformSpecificData(osName: String, osVersion: String, osArch: String): ByteArray {
        val os = osName.lowercase(Locale.ROOT)
        val arch = osArch.lowercase(Locale.ROOT)
        return when {
            os.contains("win") -> {
                val (pe, imageMachine) = when {
                    arch.contains("aarch64") || arch.contains("arm64") -> 43620L to 452L
                    arch.contains("arm") -> 448L to 452L
                    arch.contains("64") -> 34404L to 34404L
                    else -> 332L to 332L
                }
                val major = osVersion.substringBefore('.').toLongOrNull()?.coerceAtLeast(10L) ?: 10L
                val win = ByteArrayOutputStream().apply {
                    writeVarintField(1, major)
                    writeVarintField(3, 22631L)
                    writeVarintField(4, 2L)
                    writeVarintField(6, 9L)
                    writeVarintField(7, imageMachine)
                    writeVarintField(8, pe)
                    writeVarintField(10, 1L)
                }.toByteArray()
                ByteArrayOutputStream().apply { writeBytesField(4, win) }.toByteArray()
            }
            os.contains("mac") || os.contains("darwin") -> {
                val cpu = if (arch.contains("aarch64") || arch.contains("arm64")) "arm64" else "x86_64"
                val mac = ByteArrayOutputStream().apply {
                    writeStringField(1, osVersion.ifBlank { "14.0" })
                    writeStringField(2, "MacBookPro18,1")
                    writeStringField(3, cpu)
                }.toByteArray()
                ByteArrayOutputStream().apply { writeBytesField(3, mac) }.toByteArray()
            }
            else -> {
                val hw = if (arch.contains("aarch64") || arch.contains("arm64")) "aarch64" else "x86_64"
                val linux = ByteArrayOutputStream().apply {
                    writeStringField(1, "Linux")
                    writeStringField(2, osVersion.ifBlank { "6.6.0" })
                    writeStringField(3, osVersion.ifBlank { "6.6.0" })
                    writeStringField(4, hw)
                }.toByteArray()
                ByteArrayOutputStream().apply { writeBytesField(5, linux) }.toByteArray()
            }
        }
    }

    private fun ByteArrayOutputStream.writeVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                write(v.toInt())
                return
            }
            write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }

    private fun ByteArrayOutputStream.writeVarintField(fieldNum: Int, value: Long) {
        writeVarint((fieldNum.toLong() shl 3) or 0L)
        writeVarint(value)
    }

    private fun ByteArrayOutputStream.writeBytesField(fieldNum: Int, data: ByteArray) {
        writeVarint((fieldNum.toLong() shl 3) or 2L)
        writeVarint(data.size.toLong())
        write(data)
    }

    private fun ByteArrayOutputStream.writeStringField(fieldNum: Int, text: String) {
        writeBytesField(fieldNum, text.toByteArray(StandardCharsets.UTF_8))
    }

    private class ProtoReader(private val data: ByteArray) {
        private var pos = 0

        fun hasRemaining(): Boolean = pos < data.size

        fun readVarint(): Long? {
            var result = 0L
            var shift = 0
            while (pos < data.size && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return null
        }

        fun readBytes(): ByteArray? {
            val lenLong = readVarint() ?: return null
            if (lenLong < 0L || lenLong > (data.size - pos).toLong()) return null
            val len = lenLong.toInt()
            val out = data.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        fun skipField(wireType: Int): Boolean = when (wireType) {
            0 -> readVarint() != null
            1 -> if (pos + 8 <= data.size) { pos += 8; true } else false
            2 -> readBytes() != null
            5 -> if (pos + 4 <= data.size) { pos += 4; true } else false
            else -> false
        }
    }
}
