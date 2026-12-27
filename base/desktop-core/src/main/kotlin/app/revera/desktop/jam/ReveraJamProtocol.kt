/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopJamMember
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

val ReveraJamJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

object ReveraJamMessageTypes {
    const val HELLO = "hello"
    const val WELCOME = "welcome"
    const val PING = "ping"
    const val PONG = "pong"
    const val STATE = "state"
    const val COMMAND = "command"
    const val MEMBERS = "members"
    const val ROOM_CLOSED = "room_closed"
    const val ERROR = "error"

    const val ROLE_HOST = "host"
    const val ROLE_GUEST = "guest"

    const val CMD_PLAY = "play"
    const val CMD_PAUSE = "pause"
    const val CMD_RESUME = "resume"
    const val CMD_SEEK = "seek"
    const val CMD_NEXT = "next"
    const val CMD_PREVIOUS = "previous"
    const val CMD_ENQUEUE = "enqueue"

    const val ERR_UNAUTHORIZED = "unauthorized"
    const val ERR_GUEST_CONTROL_DISABLED = "guest_control_disabled"
    const val ERR_INVALID_COMMAND = "invalid_command"

    val ALLOWED_COMMANDS: Set<String> = setOf(CMD_PLAY, CMD_PAUSE, CMD_RESUME, CMD_SEEK, CMD_NEXT, CMD_PREVIOUS, CMD_ENQUEUE)
}

@Serializable
data class JamQueueItem(
    val trackUri: String,
    val isrc: String? = null,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
)

@Serializable
data class JamRoomState(
    val trackUri: String,
    val isrc: String? = null,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val serverTimestampMs: Long = 0L,
    val isPlaying: Boolean = false,
    val playbackRate: Float = 1.0f,
    val queue: List<JamQueueItem> = emptyList(),
    val revision: Long = 0L,
)

@Serializable
data class JamRoomMemberInfo(
    val id: String,
    val name: String,
    val avatarUrl: String? = null,
    val isHost: Boolean = false,
    val rttMs: Long = 0L,
)

@Serializable
data class JamWireMessage(
    val type: String,
    val roomId: String? = null,
    val token: String? = null,
    val memberId: String? = null,
    val name: String? = null,
    val avatarUrl: String? = null,
    val role: String? = null,
    val allowGuestControl: Boolean? = null,
    val serverTimeMs: Long? = null,
    val seq: Long? = null,
    val t0: Long? = null,
    val rttMs: Long? = null,
    val state: JamRoomState? = null,
    val action: String? = null,
    val positionMs: Long? = null,
    val track: JamQueueItem? = null,
    val members: List<JamRoomMemberInfo>? = null,
    val reason: String? = null,
    val message: String? = null,
    val code: String? = null,
)

sealed interface ParsedJamInvite {
    data class ReveraRoom(
        val wsUrl: String,
        val token: String,
        val hostName: String? = null,
        val roomId: String? = null,
    ) : ParsedJamInvite

    data class SpotifyJam(
        val joinToken: String,
    ) : ParsedJamInvite
}

object ReveraJamInviteParser {
    private const val MAX_REDIRECT_HOPS = 5
    private val SHORT_LINK_HOSTS = setOf("spotify.link", "spoti.fi")
    private val BARE_TOKEN_REGEX = Regex("^[A-Za-z0-9_\\-]{4,128}$")
    private val SOCIAL_SESSION_URL_REGEX = Regex("""open\.spotify\.com/socialsession/([A-Za-z0-9_\-]+)""", RegexOption.IGNORE_CASE)
    private val SOCIAL_SESSION_URI_REGEX = Regex("""spotify:socialsession:([A-Za-z0-9_\-]+)""", RegexOption.IGNORE_CASE)

    fun buildInviteUrl(wsUrl: String, token: String, hostName: String? = null): String {
        val sb = StringBuilder("revera://jam?url=")
        sb.append(urlEncode(wsUrl))
        sb.append("&token=")
        sb.append(urlEncode(token))
        val cleanHost = hostName?.trim()?.take(40).orEmpty()
        if (cleanHost.isNotEmpty()) {
            sb.append("&host=")
            sb.append(urlEncode(cleanHost))
        }
        return sb.toString()
    }

    fun extractRoomIdFromWsUrl(wsUrl: String): String? {
        val path = runCatching { URI(wsUrl).path.orEmpty() }.getOrDefault("")
        val segments = path.split('/').filter { it.isNotBlank() }
        val jamIdx = segments.indexOfFirst { it.equals("jam", ignoreCase = true) }
        if (jamIdx >= 0 && jamIdx + 1 < segments.size) {
            return segments[jamIdx + 1]
        }
        return segments.lastOrNull()
    }

    fun appendTokenQuery(wsUrl: String, token: String): String {
        if (token.isBlank()) return wsUrl
        val query = wsUrl.substringAfter('?', "")
        val hasToken = query.split('&').any { it.substringBefore('=').equals("token", ignoreCase = true) }
        if (hasToken) return wsUrl
        val sep = if (wsUrl.contains('?')) '&' else '?'
        return "$wsUrl${sep}token=${urlEncode(token)}"
    }

    fun parseSync(raw: String): ParsedJamInvite? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("revera://jam", ignoreCase = true)) {
            return parseReveraDeepLink(trimmed)
        }
        if (trimmed.startsWith("ws://", ignoreCase = true) || trimmed.startsWith("wss://", ignoreCase = true)) {
            return parseDirectWsUrl(trimmed)
        }
        if (trimmed.startsWith("spotify:socialsession:", ignoreCase = true)) {
            val tok = trimmed.substringAfterLast(':').trim()
            return tok.takeIf { it.isNotEmpty() }?.let { ParsedJamInvite.SpotifyJam(it) }
        }
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            if (isShortSpotifyLink(trimmed)) return null
            return parseSpotifyHttpLink(trimmed)
        }
        if (BARE_TOKEN_REGEX.matches(trimmed)) {
            return ParsedJamInvite.SpotifyJam(trimmed)
        }
        return null
    }

    suspend fun resolveAndParse(raw: String, httpClient: OkHttpClient): ParsedJamInvite? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        parseSync(trimmed)?.let { return it }
        if (!isShortSpotifyLink(trimmed)) return null

        return withContext(Dispatchers.IO) {
            resolveShortLink(trimmed, httpClient)
        }
    }

    private fun parseReveraDeepLink(raw: String): ParsedJamInvite.ReveraRoom? {
        val queryPart = raw.substringAfter('?', "").substringBefore('#')
        if (queryPart.isEmpty()) return null
        val params = parseQueryParams(queryPart)
        val wsUrl = params["url"]?.trim().orEmpty()
        if (!wsUrl.startsWith("ws://", ignoreCase = true) && !wsUrl.startsWith("wss://", ignoreCase = true)) {
            return null
        }
        val token = params["token"]?.trim().orEmpty()
        val hostName = params["host"]?.trim()?.takeIf { it.isNotEmpty() }
        val roomId = params["room"]?.trim()?.takeIf { it.isNotEmpty() } ?: extractRoomIdFromWsUrl(wsUrl)
        return ParsedJamInvite.ReveraRoom(
            wsUrl = wsUrl,
            token = token,
            hostName = hostName,
            roomId = roomId,
        )
    }

    private fun parseDirectWsUrl(raw: String): ParsedJamInvite.ReveraRoom? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.host.isNullOrBlank()) return null
        val params = parseQueryParams(uri.rawQuery.orEmpty())
        val token = params["token"]?.trim().orEmpty()
        val hostName = params["host"]?.trim()?.takeIf { it.isNotEmpty() }
        val cleanUrl = raw.substringBefore('?')
        val roomId = extractRoomIdFromWsUrl(cleanUrl)
        return ParsedJamInvite.ReveraRoom(
            wsUrl = cleanUrl,
            token = token,
            hostName = hostName,
            roomId = roomId,
        )
    }

    private fun parseSpotifyHttpLink(raw: String): ParsedJamInvite.SpotifyJam? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        val socialIdx = segments.indexOfFirst { it.equals("socialsession", ignoreCase = true) }
        if (socialIdx >= 0 && socialIdx + 1 < segments.size) {
            return ParsedJamInvite.SpotifyJam(segments[socialIdx + 1].trim())
        }
        return null
    }

    private fun isShortSpotifyLink(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
        return SHORT_LINK_HOSTS.any { h -> host == h || host.endsWith(".$h") }
    }

    private fun resolveShortLink(initialUrl: String, httpClient: OkHttpClient): ParsedJamInvite? {
        val noRedirectClient = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        var currentUrl = initialUrl
        repeat(MAX_REDIRECT_HOPS) {
            val req = Request.Builder().url(currentUrl).get().build()
            try {
                noRedirectClient.newCall(req).execute().use { resp ->
                    val location = resp.header("Location")?.trim()
                    if (resp.code in 300..399 && !location.isNullOrEmpty()) {
                        val resolved = resp.request.url.resolve(location)?.toString() ?: location
                        parseSync(resolved)?.let { return it }
                        currentUrl = resolved
                        return@repeat
                    }
                    if (resp.code in 200..299) {
                        val body = resp.body.string().take(32_768)
                        val fromUrl = SOCIAL_SESSION_URL_REGEX.find(body)?.groupValues?.getOrNull(1)
                        if (!fromUrl.isNullOrBlank()) return ParsedJamInvite.SpotifyJam(fromUrl)
                        val fromUri = SOCIAL_SESSION_URI_REGEX.find(body)?.groupValues?.getOrNull(1)
                        if (!fromUri.isNullOrBlank()) return ParsedJamInvite.SpotifyJam(fromUri)
                    }
                    return null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
        }
        return parseSync(currentUrl)
    }

    internal fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val key = if (eqIdx >= 0) urlDecode(pair.substring(0, eqIdx)) else urlDecode(pair)
            val value = if (eqIdx >= 0) urlDecode(pair.substring(eqIdx + 1)) else ""
            if (key.isNotEmpty()) result[key] = value
        }
        return result
    }

    private fun urlEncode(text: String): String =
        URLEncoder.encode(text, StandardCharsets.UTF_8.name())

    private fun urlDecode(text: String): String =
        runCatching { URLDecoder.decode(text, StandardCharsets.UTF_8.name()) }.getOrDefault(text)
}

internal fun resolveJamTrackSource(trackUri: String): DesktopTrackSource = when {
    trackUri.startsWith("spotify:", ignoreCase = true) -> DesktopTrackSource.SPOTIFY_WEB
    trackUri.startsWith("ytmusic:", ignoreCase = true) -> DesktopTrackSource.YTMUSIC
    trackUri.startsWith("soundcloud:", ignoreCase = true) -> DesktopTrackSource.EXTENSION
    else -> DesktopTrackSource.SPOTIFY_WEB
}

fun JamQueueItem.toDesktopAudioTrack(): DesktopAudioTrack {
    val cleanId = trackUri.substringAfterLast(':').ifBlank { trackUri }
    return DesktopAudioTrack(
        id = cleanId,
        uri = trackUri,
        title = title.ifBlank { "Unknown Track" },
        artist = artist,
        album = album,
        durationMs = durationMs.coerceAtLeast(0L),
        coverUrl = coverUrl?.takeIf { it.isNotBlank() },
        source = resolveJamTrackSource(trackUri),
        isrc = isrc?.takeIf { it.isNotBlank() },
    )
}

fun DesktopAudioTrack.toJamQueueItem(): JamQueueItem = JamQueueItem(
    trackUri = uri,
    isrc = isrc?.takeIf { it.isNotBlank() },
    title = title,
    artist = artist,
    album = album,
    coverUrl = coverUrl?.takeIf { it.isNotBlank() },
    durationMs = durationMs.coerceAtLeast(0L),
)

fun JamRoomMemberInfo.toDesktopJamMember(): DesktopJamMember = DesktopJamMember(
    uri = "revera:user:$id",
    name = name,
    avatarUrl = avatarUrl,
    isHost = isHost,
)

fun JamRoomState.toSyncTarget(): JamSyncTarget = JamSyncTarget(
    trackUri = trackUri,
    isrc = isrc,
    title = title,
    artist = artist,
    album = album,
    coverUrl = coverUrl,
    durationMs = durationMs,
    positionMs = positionMs,
    serverTimestampMs = serverTimestampMs,
    isPlaying = isPlaying,
    playbackRate = playbackRate,
    isAd = false,
    queue = queue,
    revision = revision,
)

fun DesktopPlaybackState.toUpcomingJamQueue(maxItems: Int = 12): List<JamQueueItem> {
    if (queue.isEmpty()) return emptyList()
    val start = (queueIndex + 1).coerceAtLeast(0)
    if (start >= queue.size) return emptyList()
    return queue.subList(start, minOf(queue.size, start + maxItems)).map { it.toJamQueueItem() }
}

fun DesktopPlaybackState.toJamRoomState(
    nowMs: Long = System.currentTimeMillis(),
    upcoming: List<JamQueueItem> = toUpcomingJamQueue(),
): JamRoomState? {
    val track = currentTrack ?: return null
    val dur = (if (durationMs > 0L) durationMs else track.durationMs).coerceAtLeast(0L)
    return JamRoomState(
        trackUri = track.uri,
        isrc = track.isrc?.takeIf { it.isNotBlank() },
        title = track.title,
        artist = track.artist,
        album = track.album,
        coverUrl = track.coverUrl?.takeIf { it.isNotBlank() },
        durationMs = dur,
        positionMs = positionMs.coerceAtLeast(0L),
        serverTimestampMs = nowMs,
        isPlaying = isPlaying,
        playbackRate = 1.0f,
        queue = upcoming,
    )
}
