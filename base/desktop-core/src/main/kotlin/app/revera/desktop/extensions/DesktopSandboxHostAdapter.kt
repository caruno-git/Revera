/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.BasicHttp
import app.myspoti.extensions.DownloadFile
import app.myspoti.extensions.Host
import app.myspoti.extensions.HttpRequest
import app.myspoti.extensions.HttpResponse
import app.myspoti.extensions.RawGrant
import app.myspoti.extensions.RawRequest
import app.myspoti.extensions.SpotifyCall
import app.myspoti.extensions.SpotifyDispatcher
import app.myspoti.extensions.SpotifyRaw
import app.myspoti.extensions.Storage
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.gql.isMutation as isGqlMutation
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.lyrics.DesktopLyricsCodec
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.Locale

/**
 * Sandbox [Host] bridge for `:extensions` [app.myspoti.extensions.ExtensionRuntime], delegating
 * lyrics codecs natively to [DesktopLyricsCodec] and Spotify API calls to [SpotifyDispatcher].
 */
internal class DesktopSandboxHostAdapter(
    private val settingsStore: DesktopSettingsStore,
    private val httpClient: OkHttpClient,
    private val spotifyApiProvider: () -> SpotifyApi?,
    private val nowPlayingProvider: () -> TrackInfo?,
    private val playbackControlHandler: (String, String, Long?) -> Boolean,
    private val notificationHandler: (String, String) -> Unit,
    private val storageLookup: (String) -> Storage,
    private val settingLookup: (String, String) -> String?,
    private val rawGrantsLookup: (String) -> List<RawGrant>,
    private val extensionNameLookup: (String) -> String?,
    private val logSink: (String, String) -> Unit,
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
) : Host {

    @Volatile
    private var cachedDispatcher: Pair<SpotifyApi, SpotifyDispatcher>? = null

    override val supportsLyricsCodecs: Boolean = true

    override fun lyricsCodec(operation: String, input: String): String =
        DesktopLyricsCodec.call(operation, input)

    override fun http(extensionId: String, request: HttpRequest): HttpResponse {
        if (settingsStore.current().dataSaverEnabled) {
            throw IllegalStateException("Data saver is enabled")
        }
        val userAgent = if (DesktopBuiltinExtensions.contains(extensionId)) {
            BUILTIN_USER_AGENT
        } else {
            userAgent(extensionId)
        }
        val extLabel = extensionNameLookup(extensionId) ?: extensionId
        val sanitizedUrl = DesktopDebugMonitorImpl.sanitizeUrl(request.url)
        val eventId = debugMonitor?.beginEvent(
            kind = DesktopDebugEventKind.HTTP,
            source = extLabel,
            summary = "${request.method.uppercase(Locale.ROOT)} $sanitizedUrl",
            detail = extensionId,
        ) ?: DesktopDebugMonitorImpl.DISABLED_ID
        val startNs = System.nanoTime()
        return try {
            val response = BasicHttp.send(request, userAgent, httpClient)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            val byteSize = response.body.toByteArray(Charsets.UTF_8).size
            if (DesktopBuiltinExtensions.contains(extensionId) && byteSize > MAX_BUILTIN_BODY_BYTES) {
                debugMonitor?.finishEvent(
                    id = eventId,
                    status = DesktopDebugEventStatus.ERROR,
                    detail = "HTTP ${response.status} (> 2 MiB limit)",
                    durationMs = elapsedMs,
                    bytes = byteSize.toLong(),
                )
                throw IOException("Lyrics response exceeds 2 MiB")
            }
            debugMonitor?.finishEvent(
                id = eventId,
                status = if (response.status in 200..399) DesktopDebugEventStatus.OK else DesktopDebugEventStatus.ERROR,
                detail = "HTTP ${response.status}",
                durationMs = elapsedMs,
                bytes = byteSize.toLong(),
            )
            response
        } catch (e: Exception) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            debugMonitor?.finishEvent(
                id = eventId,
                status = DesktopDebugEventStatus.ERROR,
                detail = e.message ?: e.javaClass.simpleName,
                durationMs = elapsedMs,
            )
            throw e
        }
    }

    override fun log(extensionId: String, message: String) {
        logSink(extensionId, message)
    }

    override fun storage(extensionId: String): Storage = storageLookup(extensionId)

    override fun setting(extensionId: String, key: String): String? = settingLookup(extensionId, key)

    override fun metered(): Boolean = settingsStore.current().dataSaverEnabled

    override fun nowPlaying(): String? = nowPlayingProvider()?.toJson()

    override fun locale(): String = Locale.getDefault().toLanguageTag().ifBlank { "en-US" }

    override fun control(extensionId: String, action: String, argument: Long?): Boolean =
        playbackControlHandler(extensionId, action, argument)

    override fun notify(extensionId: String, text: String) {
        val title = extensionNameLookup(extensionId) ?: extensionId
        logSink(extensionId, "notify: $text")
        notificationHandler(title, text)
    }

    override suspend fun spotify(extensionId: String, call: SpotifyCall): String {
        val api = spotifyApiProvider() ?: throw IllegalStateException("No Spotify account connected")
        return dispatcherFor(api).execute(call)
    }

    override fun spotifyMutation(name: String): Boolean = isGqlMutation(name)

    override fun rawGrants(extensionId: String): List<RawGrant> = rawGrantsLookup(extensionId)

    private fun dispatcherFor(api: SpotifyApi): SpotifyDispatcher {
        val cached = cachedDispatcher
        if (cached != null && cached.first === api) return cached.second
        val created = SpotifyDispatcher(api, DesktopSpotifyRaw(api))
        cachedDispatcher = api to created
        return created
    }

    private class DesktopSpotifyRaw(private val api: SpotifyApi) : SpotifyRaw {
        override suspend fun gql(operation: String, variables: JsonObject): JsonElement =
            api.raw.gql(operation, variables)

        override fun operations(): Set<String> = api.raw.operations

        override suspend fun service(service: String, method: String, args: List<JsonElement>): JsonElement =
            api.raw.service(service, method, *args.toTypedArray())

        override suspend fun get(url: String): JsonElement? = api.raw.get(url)

        override fun isMutation(operation: String): Boolean = isGqlMutation(operation)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            headers: Map<String, String>,
        ): JsonElement {
            val response = api.raw.request(method, url, body, headers)
            return RawRequest.response(response.status, response.headers, response.body)
        }
    }

    companion object {
        private const val MAX_BUILTIN_BODY_BYTES = 2 * 1024 * 1024
        private const val BUILTIN_USER_AGENT = "Revera-Desktop/1.0 (https://revera.caruno.wtf/carunodev/Revera)"

        fun downloadFileToAudioStream(
            extensionId: String,
            file: DownloadFile,
            fallbackDurationMs: Long,
        ): AudioStream {
            val mime = when (file.format.lowercase(Locale.ROOT)) {
                "flac", "dash-flac" -> "audio/flac"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                else -> null
            }
            return AudioStream(
                url = file.url.orEmpty(),
                headers = file.headers,
                mimeType = mime,
                durationMs = fallbackDurationMs.takeIf { it > 0L },
                providerId = extensionId,
                manifest = file.manifest,
                bitDepth = file.bitDepth,
                sampleRate = file.sampleRate,
                codec = file.format,
                source = file.provider,
                transform = file.transform,
            )
        }
    }
}
