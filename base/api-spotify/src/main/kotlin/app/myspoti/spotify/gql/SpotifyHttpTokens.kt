package app.myspoti.spotify.gql

import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal data class SpotifyWebToken(
    val access: String,
    val expiresAtMs: Long,
    val clientId: String,
    val appVersion: String,
    val anonymous: Boolean,
    val fetchedAtMs: Long = System.currentTimeMillis(),
)

internal data class SpotifyClientToken(
    val value: String,
    val expiresAtMs: Long,
    val clientId: String = "",
)

/**
 * Manages cached web tokens, persisted client tokens, and client-token minting for [SpotifyHttp].
 */
internal class SpotifyHttpTokens(
    private val http: OkHttpClient,
    private val bridge: Bridge,
    private val browserUserAgent: String?,
    initialDeviceId: String,
    private val tokenStore: ClientTokenStore?,
) {
    private val lock = Mutex()
    @Volatile private var deviceId: String = initialDeviceId
    @Volatile private var web: SpotifyWebToken? = null
    @Volatile private var client: SpotifyClientToken? = null
    @Volatile private var storedWebDevice: String? = null
    @Volatile private var storedWebCache: SpotifyWebToken? = null
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        if (tokenStore != null) warmStoredWebToken(deviceId)
    }

    private fun storedKey(): String = "$deviceId-web"

    private fun warmStoredWebToken(id: String) {
        val store = tokenStore ?: return
        ioScope.launch {
            val loaded = parseStoredWebToken(runCatching { store.load("$id-web") }.getOrNull())
            lock.withLock {
                if (deviceId == id && storedWebDevice != id) {
                    storedWebCache = loaded
                    storedWebDevice = id
                }
            }
        }
    }

    fun useDeviceId(id: String) {
        if (id == deviceId) return
        deviceId = id
        client = null
        storedWebCache = null
        storedWebDevice = null
        if (tokenStore != null) warmStoredWebToken(id)
    }

    suspend fun forgetWebToken() = lock.withLock {
        web = null
        storedWebCache = null
        storedWebDevice = deviceId
        val key = storedKey()
        withContext(Dispatchers.IO) { runCatching { tokenStore?.save(key, "") } }
    }

    suspend fun clearWebTokenOnUnauthorized(clearStored: Boolean) = lock.withLock {
        web = null
        if (clearStored) {
            storedWebCache = null
            storedWebDevice = deviceId
            val key = storedKey()
            withContext(Dispatchers.IO) { runCatching { tokenStore?.save(key, "") } }
        }
    }

    suspend fun credentials(forceRefresh: Boolean): SpotifyHttp.Credentials {
        if (forceRefresh) forgetWebToken()
        val (w, c) = tokens()
        return SpotifyHttp.Credentials(w.access, w.expiresAtMs, w.clientId, w.appVersion, c.value, deviceId)
    }

    suspend fun isSignedIn(): Boolean = lock.withLock {
        if (web?.let { System.currentTimeMillis() - it.fetchedAtMs < SpotifyHttp.SIGNED_IN_FRESH_MS } != true) web = null
        !webToken().anonymous
    }

    fun signedInHint(): Boolean? = web?.let { !it.anonymous }

    fun hasToken(): Boolean {
        val now = System.currentTimeMillis()
        if (web?.let { !it.anonymous && it.expiresAtMs - now > 60_000 } == true) return true
        return storedWebDevice == deviceId && storedWebCache?.let { it.expiresAtMs - now > 120_000 } == true
    }

    suspend fun tokens(): Pair<SpotifyWebToken, SpotifyClientToken> = lock.withLock {
        val now = System.currentTimeMillis()
        val w = webToken()
        fun fresh(t: SpotifyClientToken) = t.expiresAtMs - now > 3_600_000 && (t.clientId.isEmpty() || t.clientId == w.clientId)
        val c = client?.takeIf(::fresh)
            ?: storedClientToken()?.takeIf(::fresh)?.also { client = it }
            ?: mintClientToken(w).also { client = it; keepClientToken(it) }
        w to c
    }

    private fun parseStoredWebToken(raw: String?): SpotifyWebToken? = runCatching {
        if (raw.isNullOrBlank()) return null
        val o = Json.parseToJsonElement(raw).jsonObject
        val access = (o["access"] as? JsonPrimitive)?.contentOrNull ?: return null
        val expiresAtMs = (o["expiresAtMs"] as? JsonPrimitive)?.longOrNull ?: return null
        val clientId = (o["clientId"] as? JsonPrimitive)?.contentOrNull ?: return null
        val appVersion = (o["appVersion"] as? JsonPrimitive)?.contentOrNull ?: return null
        SpotifyWebToken(
            access = access,
            expiresAtMs = expiresAtMs,
            clientId = clientId,
            appVersion = appVersion,
            anonymous = false,
            fetchedAtMs = 0,
        )
    }.getOrNull()

    private suspend fun storedWebToken(now: Long): SpotifyWebToken? {
        val id = deviceId
        val loaded = if (storedWebDevice == id) {
            storedWebCache
        } else {
            val raw = withContext(Dispatchers.IO) { runCatching { tokenStore?.load("$id-web") }.getOrNull() }
            parseStoredWebToken(raw).also {
                if (deviceId == id) {
                    storedWebCache = it
                    storedWebDevice = id
                }
            }
        }
        return loaded?.takeIf { it.expiresAtMs - now > 120_000 }
    }

    private suspend fun webToken(): SpotifyWebToken {
        val now = System.currentTimeMillis()
        return web?.takeIf { it.expiresAtMs - now > 60_000 } ?: storedWebToken(now)?.also { web = it } ?: run {
            val t = bridge.call("token.get").jsonObject
            fun field(name: String): JsonPrimitive = t[name] as? JsonPrimitive ?: throw BridgeException("token.get: no $name")
            SpotifyWebToken(
                access = field("accessToken").content,
                expiresAtMs = field("expiresAtMs").long,
                clientId = field("clientId").content,
                appVersion = field("appVersion").content,
                anonymous = t["isAnonymous"]?.jsonPrimitive?.contentOrNull == "true",
            ).also { w ->
                web = w
                if (!w.anonymous) {
                    storedWebCache = w
                    storedWebDevice = deviceId
                    val key = storedKey()
                    val payload = buildJsonObject {
                        put("access", w.access)
                        put("expiresAtMs", w.expiresAtMs)
                        put("clientId", w.clientId)
                        put("appVersion", w.appVersion)
                    }.toString()
                    withContext(Dispatchers.IO) { runCatching { tokenStore?.save(key, payload) } }
                }
            }
        }
    }

    private suspend fun storedClientToken(): SpotifyClientToken? = withContext(Dispatchers.IO) {
        runCatching {
            val raw = tokenStore?.load(deviceId)?.takeIf { it.isNotBlank() } ?: return@withContext null
            val o = Bridge.json.parseToJsonElement(raw).jsonObject
            val token = (o["token"] as? JsonPrimitive)?.contentOrNull ?: return@withContext null
            val expiresAtMs = (o["expiresAtMs"] as? JsonPrimitive)?.longOrNull ?: return@withContext null
            val clientId = (o["clientId"] as? JsonPrimitive)?.contentOrNull ?: return@withContext null
            SpotifyClientToken(token, expiresAtMs, clientId)
        }.getOrNull()
    }

    private suspend fun keepClientToken(t: SpotifyClientToken) {
        val store = tokenStore ?: return
        val id = deviceId
        val payload = buildJsonObject {
            put("token", t.value)
            put("expiresAtMs", t.expiresAtMs)
            put("clientId", t.clientId)
        }.toString()
        withContext(Dispatchers.IO) { runCatching { store.save(id, payload) } }
    }

    private suspend fun mintClientToken(w: SpotifyWebToken): SpotifyClientToken {
        if (SpotifyDesktopClientToken.isDesktopClientId(w.clientId)) {
            return SpotifyDesktopClientToken.mint(
                http = http,
                clientId = w.clientId,
                appVersion = w.appVersion,
                deviceId = deviceId,
            )
        }
        val body = buildJsonObject {
            putJsonObject("client_data") {
                put("client_version", w.appVersion)
                put("client_id", w.clientId)
                putJsonObject("js_sdk_data") {
                    put("device_brand", "unknown")
                    put("device_model", "unknown")
                    put("os", "linux")
                    put("os_version", "unknown")
                    put("device_id", deviceId)
                    put("device_type", "computer")
                }
            }
        }
        val request = Request.Builder()
            .url("https://clienttoken.spotify.com/v1/clienttoken")
            // Bytes, not a String: OkHttp would append "; charset=utf-8", which this endpoint rejects with 400.
            .post(body.toString().toByteArray().toRequestBody(PLAIN_JSON_MEDIA_TYPE))
            .header("accept", "application/json")
            .header("user-agent", browserUserAgent ?: SpotifyHttp.USER_AGENT)
            .build()
        val (code, text) = withContext(Dispatchers.IO) { http.newCall(request).execute().use { it.code to it.body.string() } }
        val granted = runCatching { Bridge.json.parseToJsonElement(text).jsonObject["granted_token"]?.jsonObject }.getOrNull()
            ?: throw GqlException("clienttoken", "HTTP $code: ${text.take(200)}")
        val seconds = (granted["expires_after_seconds"] as? JsonPrimitive)?.longOrNull ?: 86_400
        val token = (granted["token"] as? JsonPrimitive)?.contentOrNull ?: throw GqlException("clienttoken", "no token in the answer")
        return SpotifyClientToken(token, System.currentTimeMillis() + seconds * 1000, w.clientId)
    }

    private companion object {
        val PLAIN_JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}
