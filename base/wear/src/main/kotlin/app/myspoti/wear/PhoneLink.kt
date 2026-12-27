package app.myspoti.wear

import android.content.Context
import android.util.Log
import app.myspoti.engine.AccessToken
import app.myspoti.engine.ClientToken
import app.myspoti.engine.EngineConfig
import app.myspoti.engine.TokenSource
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** A playlist (or Liked Songs) of the account, as the phone lists it for the watch. */
data class WatchList(val uri: String, val name: String, val subtitle: String)

/**
 * The phone's app: asked over the Wearable Data Layer (the link between the user's own phone and
 * watch: Bluetooth, the Wi-Fi or Google's servers), else straight over the Wi-Fi ([WearLanTransport],
 * with the secret the phone gave over the Data Layer; the phone found again by its NSD announce when
 * its address changed). The watch has no browser to sign in with: the session is the phone's,
 * kept sealed on the watch ([WatchStore]) so a restart of the app needs no phone while it lasts.
 */
class PhoneLink(private val context: Context) : TokenSource {
    private val store = WatchStore(context)
    private val lan = WearLanTransport(context, store)

    private suspend fun ask(path: String, body: String = ""): String = companionFallback(
        layer = { withTimeout(ASK_MS) { askLayer(path, body) }.also { Log.d(TAG, "watch link: $path via Data Layer") } },
        lan = { lan.ask(path, body).also { Log.d(TAG, "watch link: $path via Wi-Fi") } },
    )

    private suspend fun phoneNode() = Wearable.getNodeClient(context).connectedNodes.await().let { nodes ->
        nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull() ?: error("no phone connected")
    }

    private suspend fun askLayer(path: String, body: String): String {
        val answer = Wearable.getMessageClient(context).sendRequest(phoneNode().id, path, body.encodeToByteArray()).await()
        return answer.decodeToString().checkedAnswer()
    }

    private fun String.checkedAnswer() = also { if (it.startsWith("error:")) error(it.removePrefix("error:").trim()) }

    /** The session, asked again once its web token is about to end or after a refusal ([fresh]). */
    private suspend fun session(fresh: Boolean = false): JsonObject = lock.withLock {
        val now = System.currentTimeMillis()
        if (!fresh) {
            cached?.takeIf { now < it.expires() - EARLY_MS }?.let { return it }
            withContext(Dispatchers.IO) {
                store.secret(SESSION_FILE)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            }?.takeIf { now < it.expires() - EARLY_MS }?.let { cached = it; return it }
        }
        val read = Json.parseToJsonElement(ask(SESSION, if (fresh) "fresh" else "")).jsonObject
        val session = JsonObject(read.filterKeys { !it.startsWith("lan") })
        withContext(Dispatchers.IO) {
            lan.updateFromSession(read)
            store.putSecret(SESSION_FILE, session.toString())
        }
        cached = session
        session
    }

    /** The session read (from the phone, or kept here): it also says whether the listen mirror is on. */
    suspend fun refreshSession() {
        session()
    }

    private fun JsonObject.expires() = this["accessExpiresAtMs"]?.jsonPrimitive?.long ?: 0L
    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.content.orEmpty()

    override suspend fun accessToken(forceRefresh: Boolean): AccessToken =
        session(forceRefresh).let { AccessToken(it.text("accessToken"), it.expires(), it.text("clientId")) }

    override suspend fun clientToken(): ClientToken = session().let { ClientToken(it.text("clientToken"), it.text("clientDeviceId")) }

    /** The identity the phone's install already shows the service: the watch's engine presents the same. */
    suspend fun config(): EngineConfig = session().let { s ->
        EngineConfig(
            appVersion = s.text("appVersion"), browserName = "Chrome", browserVersion = s.text("browserVersion"), os = "linux",
            userAgent = s.text("userAgent"), acceptLanguage = s.text("acceptLanguage"),
            clientHints = linkedMapOf("sec-ch-ua" to s.text("secChUa"), "sec-ch-ua-mobile" to "?0", "sec-ch-ua-platform" to "\"Linux\""),
        )
    }

    /** The playlists, from the phone; the last ones read when it is not there. */
    suspend fun library(): List<WatchList> = withContext(Dispatchers.IO) {
        val text = wearCatchNonCancel { ask(LIBRARY).also { store.put("library", it) } }.getOrElse { e -> store.get("library") ?: throw e }
        Json.parseToJsonElement(text).jsonArray.map { e -> e.jsonObject.let { WatchList(it.text("uri"), it.text("name"), it.text("subtitle")) } }
    }

    /** The songs of the list [uri], from the phone; the last ones read when it is not there. */
    suspend fun tracks(uri: String): List<WatchTrack> = withContext(Dispatchers.IO) {
        val text = wearCatchNonCancel { ask(TRACKS, uri).also { store.put("tracks-$uri", it) } }.getOrElse { e -> store.get("tracks-$uri") ?: throw e }
        Json.parseToJsonElement(text).jsonArray.map { e ->
            val o = e.jsonObject
            WatchTrack(
                o.text("uri"), o.text("name"), o["artists"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(), o.text("album"),
                o["durationMs"]?.jsonPrimitive?.long ?: 0L, o.text("cover").ifBlank { null },
            )
        }
    }

    /**
     * What the watch plays from its extensions, told to the phone ([body]: the song and its state, or
     * `{"stopped":true}`): with "Count extension plays" on there, the phone's account plays it unheard.
     */
    suspend fun listen(body: String) {
        lan.ask(LISTEN, body) // The phone only dispatches this path on LAN.
    }

    /** The phone's extensions (packages and state, as the pass carries them): through a Data Layer channel, else the Wi-Fi. */
    suspend fun extensions(): String = companionFallback(
        layer = { extensionsLayer().checkedAnswer().also { Log.d(TAG, "watch link: $EXTENSIONS via Data Layer") } },
        lan = { lan.ask(EXTENSIONS, "").also { Log.d(TAG, "watch link: $EXTENSIONS via Wi-Fi") } },
    )

    private suspend fun extensionsLayer(): String {
        val client = Wearable.getChannelClient(context)
        val channel = withTimeout(ASK_MS) { client.openChannel(phoneNode().id, EXTENSIONS).await() }
        return try {
            withTimeout(EXTENSIONS_MS) { withContext(Dispatchers.IO) { client.getInputStream(channel).await().use { it.readBytes().decodeToString() } } }
        } finally {
            client.close(channel)
        }
    }

    companion object {
        const val SESSION = "/orpheon/session"
        const val LIBRARY = "/orpheon/library"
        const val TRACKS = "/orpheon/tracks"
        const val EXTENSIONS = "/orpheon/extensions"
        const val LISTEN = "/orpheon/listen"
        private const val TAG = "Revera"
        private const val SESSION_FILE = "session"
        private const val ASK_MS = 30_000L // Allow for the phone's 25-second reply deadline.
        private const val EXTENSIONS_MS = 60_000L
        private const val EARLY_MS = 60_000L
        // One session for the whole app: the engine and the screens share it.
        private val lock = Mutex()
        @Volatile private var cached: JsonObject? = null

        /**
         * The phone's "Count extension plays on your account" (Spotify chosen), as the last session
         * read said: the watch's own listen mirror ([WatchSync]) runs only with it.
         */
        val listenSync: Boolean get() = cached?.get("listenSync")?.jsonPrimitive?.content == "true"
    }
}

/** A song of a list, as the phone gives it for the watch's extensions. */
class WatchTrack(val uri: String, val name: String, val artists: List<String>, val album: String, val durationMs: Long, val cover: String?)
