/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal object DesktopLibrespotNative {
    private val jniReady: Boolean = probeJniAvailability()

    val isAvailable: Boolean
        get() = jniReady

    private external fun connectCachedNative(cacheDir: String): String?

    private external fun connectAccessTokenNative(cacheDir: String, accessToken: String): String?

    private external fun statusNative(cacheDir: String): String?

    private external fun disconnectNative(cacheDir: String, clearSaved: Boolean)

    private external fun openTrackNative(trackUri: String, preferredBitrateKbps: Int): Long

    private external fun lastErrorNative(): String?

    private fun probeJniAvailability(): Boolean {
        if (!NativeDesktopDecoder.isAvailable) return false
        return try {
            lastErrorNative()
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun connectCached(cacheDir: String): String? =
        if (jniReady) runCatching { connectCachedNative(cacheDir) }.getOrNull() else null

    fun connectAccessToken(cacheDir: String, accessToken: String): String? =
        if (jniReady) runCatching { connectAccessTokenNative(cacheDir, accessToken) }.getOrNull() else null

    fun status(cacheDir: String): String? =
        if (jniReady) runCatching { statusNative(cacheDir) }.getOrNull() else null

    fun disconnect(cacheDir: String, clearSaved: Boolean) {
        if (!jniReady) return
        runCatching { disconnectNative(cacheDir, clearSaved) }
    }

    fun openTrack(trackUri: String, preferredBitrateKbps: Int): Long =
        if (jniReady) runCatching { openTrackNative(trackUri, preferredBitrateKbps) }.getOrDefault(-1L) else -1L

    fun lastError(): String =
        if (jniReady) runCatching { lastErrorNative().orEmpty() }.getOrDefault("") else "Native librespot library unavailable"
}

internal interface DesktopLibrespotBackend {
    val isAvailable: Boolean

    fun connectCached(cacheDir: String): String?

    fun connectAccessToken(cacheDir: String, accessToken: String): String?

    fun status(cacheDir: String): String?

    fun disconnect(cacheDir: String, clearSaved: Boolean)

    fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder?

    fun lastError(): String
}

private object NativeLibrespotBackend : DesktopLibrespotBackend {
    override val isAvailable: Boolean
        get() = DesktopLibrespotNative.isAvailable

    override fun connectCached(cacheDir: String): String? = DesktopLibrespotNative.connectCached(cacheDir)

    override fun connectAccessToken(cacheDir: String, accessToken: String): String? =
        DesktopLibrespotNative.connectAccessToken(cacheDir, accessToken)

    override fun status(cacheDir: String): String? = DesktopLibrespotNative.status(cacheDir)

    override fun disconnect(cacheDir: String, clearSaved: Boolean) =
        DesktopLibrespotNative.disconnect(cacheDir, clearSaved)

    override fun openTrackDecoder(trackUri: String, preferredBitrateKbps: Int): PcmAudioDecoder? {
        val handle = DesktopLibrespotNative.openTrack(trackUri, preferredBitrateKbps)
        if (handle <= 0L) return null
        return NativeDesktopDecoder.wrapHandle(
            handle = handle,
            container = "ogg",
            backendLabel = "Spotify Native (librespot)",
        )
    }

    override fun lastError(): String = DesktopLibrespotNative.lastError()
}

/**
 * Manages Revera Desktop's built-in Rust `librespot` Spotify Premium audio engine.
 *
 * Uses OAuth PKCE once (persisting reusable credentials in `dataDir/librespot`) and streams
 * 320/160/96 kbps Ogg Vorbis directly from Spotify's CDN into the native Symphonia + 32-bit DSP
 * pipeline with ~15 MB RAM and zero browser/WebView dependencies. Free accounts automatically
 * bypass `librespot` and play via extensions or the built-in YouTube/HLS/SoundCloud engine.
 */
class DesktopLibrespotService internal constructor(
    paths: DesktopPaths,
    httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val backend: DesktopLibrespotBackend = NativeLibrespotBackend,
    tokenUrl: String = DesktopLibrespotOAuthFlow.SPOTIFY_TOKEN_URL,
    callbackPort: Int = DesktopLibrespotOAuthFlow.OAUTH_CALLBACK_PORT,
) : Closeable {
    constructor(
        paths: DesktopPaths,
        httpClient: OkHttpClient,
        logger: DesktopLogger,
    ) : this(paths = paths, httpClient = httpClient, logger = logger, backend = NativeLibrespotBackend)

    private val cacheDir: File = File(paths.dataDir, "librespot")
    private val lock = Mutex()
    private val closed = AtomicBoolean(false)
    private val oauthFlow = DesktopLibrespotOAuthFlow(
        httpClient = httpClient,
        logger = logger,
        tokenUrl = tokenUrl,
        callbackPort = callbackPort,
    )

    private val _status = MutableStateFlow(initialStatus())
    val status: StateFlow<DesktopLibrespotStatus> = _status.asStateFlow()

    val isPremiumReady: Boolean
        get() = _status.value.isPremiumReady

    private fun initialStatus(): DesktopLibrespotStatus {
        if (!backend.isAvailable) {
            return DesktopLibrespotStatus(nativeAvailable = false)
        }
        val raw = backend.status(cacheDir.absolutePath)
        return parseStatus(raw, nativeAvailable = true)
    }

    suspend fun tryConnectCached(): DesktopLibrespotStatus = lock.withLock {
        if (closed.get() || !backend.isAvailable) return@withLock _status.value
        val current = _status.value
        if (current.connected) return@withLock current
        val result = withContext(Dispatchers.IO) {
            cacheDir.mkdirs()
            val raw = backend.connectCached(cacheDir.absolutePath)
            parseStatus(raw, nativeAvailable = true)
        }
        _status.value = result
        if (result.connected) {
            logger.info(TAG, "librespot auto-connected (premium=${result.premium}, user=${result.username})")
        }
        result
    }

    suspend fun authorizeInteractive(openUrl: (String) -> Boolean): DesktopLibrespotStatus = lock.withLock {
        if (closed.get()) return@withLock _status.value
        if (!backend.isAvailable) {
            val unavailable = DesktopLibrespotStatus(
                nativeAvailable = false,
                lastError = "Native orpheon_audio library does not include librespot on this platform.",
            )
            _status.value = unavailable
            return@withLock unavailable
        }
        oauthFlow.resetCancellation()
        _status.value = _status.value.copy(authorizing = true, lastError = null)
        try {
            val connected = withContext(Dispatchers.IO) {
                oauthFlow.executeBlocking(
                    isClosed = { closed.get() },
                    openUrl = openUrl,
                    connectWithToken = { accessToken ->
                        cacheDir.mkdirs()
                        val raw = backend.connectAccessToken(cacheDir.absolutePath, accessToken)
                        parseStatus(raw, nativeAvailable = true)
                    },
                )
            }
            if (connected == null) {
                val cancelled = _status.value.copy(
                    authorizing = false,
                    lastError = if (oauthFlow.isCancelled) null else "Spotify 320 kbps authorization timed out.",
                )
                _status.value = cancelled
                return@withLock cancelled
            }
            _status.value = connected
            if (connected.connected) {
                logger.info(TAG, "librespot authorized (premium=${connected.premium}, user=${connected.username})")
            } else {
                logger.warn(TAG, "librespot connect failed: ${connected.lastError ?: "unknown error"}")
            }
            connected
        } catch (e: CancellationException) {
            cancelAuth()
            _status.value = _status.value.copy(authorizing = false)
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "librespot authorization failed: ${e.message}", e)
            val err = _status.value.copy(
                authorizing = false,
                lastError = e.message?.takeIf { it.isNotBlank() } ?: "Spotify 320 kbps authorization failed.",
            )
            _status.value = err
            err
        }
    }

    fun cancelAuth() {
        oauthFlow.cancel()
        if (_status.value.authorizing) {
            _status.value = _status.value.copy(authorizing = false)
        }
    }

    suspend fun connectWithAccessToken(accessToken: String): DesktopLibrespotStatus = lock.withLock {
        if (closed.get() || !backend.isAvailable || accessToken.isBlank()) return@withLock _status.value
        val raw = withContext(Dispatchers.IO) {
            cacheDir.mkdirs()
            backend.connectAccessToken(cacheDir.absolutePath, accessToken)
        }
        val parsed = parseStatus(raw, nativeAvailable = true)
        _status.value = parsed
        parsed
    }

    suspend fun disconnect(clearSaved: Boolean) = lock.withLock {
        cancelAuth()
        if (backend.isAvailable) {
            withContext(Dispatchers.IO) { backend.disconnect(cacheDir.absolutePath, clearSaved) }
        }
        _status.value = DesktopLibrespotStatus(
            nativeAvailable = backend.isAvailable,
            hasSavedCredentials = !clearSaved && hasSavedCredentialsFile(),
        )
    }

    fun openTrackDecoder(
        trackUri: String,
        quality: DesktopAudioQuality,
        dataSaver: Boolean,
    ): PcmAudioDecoder {
        if (!isPremiumReady) {
            throw IOException("librespot session is not ready for Premium playback")
        }
        val targetBitrate = resolveTargetBitrateKbps(quality, dataSaver)
        val decoder = backend.openTrackDecoder(trackUri, targetBitrate)
        if (decoder != null) return decoder
        val err = backend.lastError().ifBlank { "librespot open track failed" }
        if (err.contains("PREMIUM_REQUIRED", ignoreCase = true)) {
            _status.value = _status.value.copy(premium = false, lastError = err)
        } else if (err.contains("NOT_CONNECTED", ignoreCase = true) || err.contains("SESSION_CLOSED", ignoreCase = true)) {
            _status.value = _status.value.copy(connected = false, lastError = err)
        }
        throw IOException("librespot failed for $trackUri: $err")
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelAuth()
        if (backend.isAvailable) {
            runCatching { backend.disconnect(cacheDir.absolutePath, clearSaved = false) }
        }
    }

    private fun hasSavedCredentialsFile(): Boolean =
        File(File(cacheDir, "creds"), "credentials.json").isFile

    private fun parseStatus(raw: String?, nativeAvailable: Boolean): DesktopLibrespotStatus {
        if (raw.isNullOrBlank()) {
            val fallbackError = backend.lastError().takeIf { it.isNotBlank() }
                ?: if (nativeAvailable) "Native librespot returned an empty response." else null
            return DesktopLibrespotStatus(
                nativeAvailable = nativeAvailable,
                hasSavedCredentials = hasSavedCredentialsFile(),
                lastError = fallbackError,
            )
        }
        return runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject
            DesktopLibrespotStatus(
                nativeAvailable = nativeAvailable,
                connected = (obj?.get("connected") as? JsonPrimitive)?.booleanOrNull == true,
                premium = (obj?.get("premium") as? JsonPrimitive)?.booleanOrNull == true,
                username = (obj?.get("username") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                hasSavedCredentials = (obj?.get("hasSavedCredentials") as? JsonPrimitive)?.booleanOrNull
                    ?: hasSavedCredentialsFile(),
                authorizing = false,
                lastError = (obj?.get("error") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
            )
        }.getOrElse {
            DesktopLibrespotStatus(
                nativeAvailable = nativeAvailable,
                hasSavedCredentials = hasSavedCredentialsFile(),
                lastError = it.message,
            )
        }
    }

    companion object {
        private const val TAG = "DesktopLibrespot"
        const val PROVIDER_ID = "revera.builtin.spotify.librespot"
        const val URI_SCHEME = "librespot://"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun resolveTargetBitrateKbps(quality: DesktopAudioQuality, dataSaver: Boolean): Int = when {
            dataSaver || quality == DesktopAudioQuality.LOW -> 96
            quality == DesktopAudioQuality.NORMAL -> 160
            else -> 320
        }

        internal fun extractQueryParam(rawPath: String, name: String): String? =
            DesktopLibrespotOAuthFlow.extractQueryParam(rawPath, name)
    }
}
