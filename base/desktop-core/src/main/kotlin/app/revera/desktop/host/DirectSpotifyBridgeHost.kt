/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.bridge.BridgeHost
import app.myspoti.spotify.gql.GqlOps
import app.myspoti.spotify.gql.SpotifyHttp
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM [BridgeHost] implementation for `SpotifyApi` that speaks directly to Spotify over
 * OkHttp without launching Chrome, Chromium, WebView, or any JavaScript runtime.
 */
internal class DirectSpotifyBridgeHost(
    private val tokenProvider: SpotifyDirectTokenProvider,
    private val logger: DesktopLogger,
    private val scope: CoroutineScope,
    initialCookies: List<PassCookie> = emptyList(),
    private val opsProvider: () -> GqlOps = { GqlOps.bundled() },
    private val tvAuth: DesktopSpotifyTvAuth? = null,
    initialTvToken: SpotifyTvTokenSet? = null,
    private val desktopAuth: DesktopSpotifyDesktopAuth? = null,
    initialDesktopToken: SpotifyDesktopTokenSet? = null,
) : BridgeHost, Closeable {

    private val cookieLock = Any()
    private var cookies: List<PassCookie> = DesktopSessionCookieVault.sanitizeCookies(initialCookies)
    private var cachedDesktopToken: DirectSpotifyWebToken? = initialDesktopToken?.let { tok ->
        DirectSpotifyWebToken(
            accessToken = tok.accessToken,
            expiresAtMs = System.currentTimeMillis() + tok.expiresInSec * 1_000L,
            clientId = DesktopSpotifyDesktopAuth.SPOTIFY_DESKTOP_CLIENT_ID,
            appVersion = DesktopSpotifyDesktopAuth.SPOTIFY_DESKTOP_APP_VERSION,
            isAnonymous = false,
        )
    }
    private var cachedTvToken: DirectSpotifyWebToken? = initialTvToken?.let { tok ->
        DirectSpotifyWebToken(
            accessToken = tok.accessToken,
            expiresAtMs = System.currentTimeMillis() + tok.expiresInSec * 1_000L,
            clientId = DesktopSpotifyTvBridgeScript.SPOTIFY_TV_CLIENT_ID,
            appVersion = SpotifyDirectTokenProvider.DEFAULT_APP_VERSION,
            isAnonymous = false,
        )
    }
    private val pageGeneration = AtomicInteger(-1)
    @Volatile private var spotifyHttp: SpotifyHttp? = null

    private val router = DirectSpotifyServiceRouter(
        httpProvider = { spotifyHttp },
        opsProvider = opsProvider,
    )

    private val _messages = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val messages: Flow<String> = _messages.asSharedFlow()

    fun attachHttp(http: SpotifyHttp) {
        spotifyHttp = http
    }

    fun setCookies(newCookies: List<PassCookie>) {
        synchronized(cookieLock) {
            cookies = DesktopSessionCookieVault.sanitizeCookies(newCookies)
        }
        router.forgetUser()
    }

    fun clearCookies() {
        synchronized(cookieLock) {
            cookies = emptyList()
            cachedDesktopToken = null
            cachedTvToken = null
        }
        router.forgetUser()
    }

    fun exportCookies(): List<PassCookie> = synchronized(cookieLock) { cookies.toList() }

    fun hasSessionCookie(): Boolean = synchronized(cookieLock) {
        cookies.any { it.name == "sp_dc" && it.value.isNotBlank() }
    }

    fun hasSessionCredentials(): Boolean =
        hasSessionCookie() ||
            synchronized(cookieLock) { cachedDesktopToken != null || cachedTvToken != null } ||
            !desktopAuth?.loadRefreshToken().isNullOrBlank() ||
            !tvAuth?.loadRefreshToken().isNullOrBlank()

    override suspend fun evaluate(script: String) {
        val genMatch = PAGE_GEN_REGEX.find(script)
        if (genMatch != null) {
            val gen = genMatch.groupValues[1].toIntOrNull() ?: 0
            pageGeneration.set(gen)
            _messages.emit("""{"type":"ready","version":1}""")
        }
    }

    override suspend fun evaluateValue(script: String): String {
        val parsed = parseBridgeCallScript(script) ?: return "false"
        if (parsed.pageGeneration != pageGeneration.get()) return "false"

        scope.launch(Dispatchers.IO) {
            try {
                val value = dispatch(parsed.method, parsed.args)
                val envelope = buildJsonObject {
                    put("type", "result")
                    put("id", parsed.callId)
                    put("ok", true)
                    put("value", value)
                }.toString()
                _messages.emit(envelope)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                logger.debug(TAG, "Direct bridge call ${parsed.method} failed: $msg")
                val envelope = buildJsonObject {
                    put("type", "result")
                    put("id", parsed.callId)
                    put("ok", false)
                    put("error", msg)
                }.toString()
                _messages.emit(envelope)
            }
        }
        return "true"
    }

    private suspend fun dispatch(method: String, args: JsonObject): JsonElement = when (method) {
        "bridge.version" -> JsonPrimitive(1)
        "token.get" -> {
            val token = resolveActiveToken()
            buildJsonObject {
                put("accessToken", token.accessToken)
                put("expiresAtMs", token.expiresAtMs)
                put("clientId", token.clientId)
                put("appVersion", token.appVersion)
                put("isAnonymous", token.isAnonymous)
            }
        }
        "gql.query" -> router.handleGqlQuery(args)
        "library.contains" -> router.handleLibraryContains(args)
        "library.add" -> router.handleLibraryMutate(args, add = true)
        "library.remove" -> router.handleLibraryMutate(args, add = false)
        "playlist.setCover" -> router.handlePlaylistSetCover(args)
        "service.call" -> router.handleServiceCall(args)
        "service.list" -> JsonObject(emptyMap())
        // Playback runs natively via DesktopAudioEngineImpl — no browser player state.
        "player.state", "player.queue", "media.state", "player.audioInfo",
        "player.preloadNext", "drm.probe",
        -> JsonNull
        "volume.get" -> JsonPrimitive(1.0)
        "player.play", "player.pause", "player.resume", "player.seek",
        "player.next", "player.previous", "player.setShuffle", "player.setRepeat",
        "player.setSpeed", "player.setAudioQuality", "volume.set",
        "media.quiet", "media.normalization", "media.volume", "media.fade",
        "media.ramp", "media.rise", "queue.add", "queue.remove", "queue.clear",
        "queue.skipTo", "queue.insert", "queue.reorder",
        -> JsonPrimitive(true)
        else -> throw BridgeException("unknown direct bridge method: $method")
    }

    override fun close() {
        pageGeneration.set(-1)
        router.forgetUser()
    }

    private suspend fun resolveActiveToken(): DirectSpotifyWebToken {
        val currentCookies = exportCookies()
        if (currentCookies.any { it.name == "sp_dc" && it.value.isNotBlank() }) {
            return tokenProvider.fetchToken(currentCookies)
        }
        val now = System.currentTimeMillis()
        synchronized(cookieLock) { cachedDesktopToken }
            ?.takeIf { it.expiresAtMs - now > 120_000L }
            ?.let { return it }
        val desktopRefresh = desktopAuth?.loadRefreshToken()?.takeIf { it.isNotBlank() }
        if (desktopAuth != null && desktopRefresh != null) {
            val refreshed = desktopAuth.refreshAccessToken(desktopRefresh)
            val wrapped = DirectSpotifyWebToken(
                accessToken = refreshed.accessToken,
                expiresAtMs = System.currentTimeMillis() + refreshed.expiresInSec * 1_000L,
                clientId = DesktopSpotifyDesktopAuth.SPOTIFY_DESKTOP_CLIENT_ID,
                appVersion = DesktopSpotifyDesktopAuth.SPOTIFY_DESKTOP_APP_VERSION,
                isAnonymous = false,
            )
            synchronized(cookieLock) { cachedDesktopToken = wrapped }
            return wrapped
        }
        synchronized(cookieLock) { cachedTvToken }
            ?.takeIf { it.expiresAtMs - now > 120_000L }
            ?.let { return it }
        val refresh = tvAuth?.loadRefreshToken()?.takeIf { it.isNotBlank() }
        if (tvAuth != null && refresh != null) {
            val refreshed = tvAuth.refreshAccessToken(refresh)
            val wrapped = DirectSpotifyWebToken(
                accessToken = refreshed.accessToken,
                expiresAtMs = System.currentTimeMillis() + refreshed.expiresInSec * 1_000L,
                clientId = DesktopSpotifyTvBridgeScript.SPOTIFY_TV_CLIENT_ID,
                appVersion = SpotifyDirectTokenProvider.DEFAULT_APP_VERSION,
                isAnonymous = false,
            )
            synchronized(cookieLock) { cachedTvToken = wrapped }
            return wrapped
        }
        return tokenProvider.fetchToken(currentCookies)
    }

    internal data class ParsedBridgeCall(
        val pageGeneration: Int,
        val callId: Int,
        val method: String,
        val args: JsonObject,
    )

    companion object {
        private const val TAG = "DirectSpotifyBridge"
        private val json = Json { ignoreUnknownKeys = true }
        private val PAGE_GEN_REGEX = Regex("""window\.__mspPage\s*=\s*(\d+)""")
        private val CALL_PREFIX_REGEX = Regex(
            """window\.__mspPage\s*===\s*(\d+)\)\s*\?\s*\(window\.Myspoti\.call\((\d+),\s*"([^"]+)",\s*""",
        )

        internal fun parseBridgeCallScript(script: String): ParsedBridgeCall? {
            val match = CALL_PREFIX_REGEX.find(script) ?: return null
            val gen = match.groupValues[1].toIntOrNull() ?: return null
            val id = match.groupValues[2].toIntOrNull() ?: return null
            val method = match.groupValues[3]
            val argsStart = match.range.last + 1
            val tailMarker = ").catch(() => {})"
            val argsEnd = script.lastIndexOf(tailMarker)
            if (argsEnd < argsStart) return null
            val rawArgs = script.substring(argsStart, argsEnd).trim()
            val argsObj = runCatching {
                json.parseToJsonElement(rawArgs) as? JsonObject
            }.getOrNull() ?: JsonObject(emptyMap())
            return ParsedBridgeCall(
                pageGeneration = gen,
                callId = id,
                method = method,
                args = argsObj,
            )
        }
    }
}
