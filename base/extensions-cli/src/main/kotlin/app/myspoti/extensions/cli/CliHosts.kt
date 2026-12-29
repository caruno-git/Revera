package app.myspoti.extensions.cli

import app.myspoti.extensions.Attestation
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.Host
import app.myspoti.extensions.MemoryStorage
import app.myspoti.extensions.RawRequest
import app.myspoti.extensions.SpotifyCall
import app.myspoti.extensions.SpotifyDispatcher
import app.myspoti.extensions.SpotifyRaw
import app.myspoti.extensions.Storage
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.cdp.CdpHost
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.gql.isMutation as isGqlMutation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

internal class DesktopHost(
    private val settings: Map<String, String>,
    private val track: TrackInfo?,
    private val spotify: SpotifyDispatcher? = null,
    private val cell: Boolean = false,
) : Host {
    private val store = MemoryStorage()
    private val attestation = SoftwareAttestation(File(stateDir(), "attest"), ::log)

    override fun metered(): Boolean = cell

    override suspend fun spotify(extensionId: String, call: SpotifyCall): String =
        spotify?.execute(call) ?: super.spotify(extensionId, call)

    override fun spotifyMutation(name: String): Boolean = spotify?.isMutation(name) ?: true

    override suspend fun confirm(extensionId: String, text: String): Boolean = withContext(Dispatchers.IO) {
        System.err.println("[$extensionId] $text")
        System.err.print("Allow it? [y/N] ")
        System.err.flush()
        readlnOrNull()?.trim()?.lowercase() in setOf("y", "yes")
    }

    override fun log(extensionId: String, message: String) = System.err.println("[$extensionId] $message")

    override fun storage(extensionId: String): Storage = store

    override fun setting(extensionId: String, key: String): String? = settings[key]?.let { v ->
        if (v == "true" || v == "false" || v.toDoubleOrNull() != null) v else JsonPrimitive(v).toString()
    }

    override fun nowPlaying(): String? = track?.toJson()

    override fun control(extensionId: String, action: String, argument: Long?): Boolean {
        System.err.println("player: $action ${argument ?: ""}")
        return true
    }

    override fun attestation(): Attestation = attestation
}

/** Where the runner keeps what must outlive a run (the software attestation keys): `$MYSPOTI_EXT_HOME`, else `~/.myspoti-ext`. */
private fun stateDir() = File(System.getenv("MYSPOTI_EXT_HOME") ?: (System.getProperty("user.home") + "/.myspoti-ext"))

/** The Web Player of a Chrome on [cdp] (a port, or its http address), as a Spotify account for extensions. */
internal class Account(cdp: String) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val host: CdpHost
    val dispatcher: SpotifyDispatcher

    init {
        val url = if (cdp.all { it.isDigit() }) "http://localhost:$cdp" else cdp
        val api: SpotifyApi
        val chrome = runBlocking {
            val h = CdpHost.connect(url)
            api = SpotifyApi(h, scope)
            h.reload()
            h.awaitLoad()
            api.onPageLoaded()
            withTimeout(60_000) { api.awaitReady() }
            if (!api.isSignedIn()) throw ExtensionException("the Web Player in that Chrome is not signed in")
            h
        }
        host = chrome
        dispatcher = SpotifyDispatcher(api, ApiRaw(api))
    }

    override fun close() {
        host.close()
        scope.cancel()
    }
}

private class ApiRaw(private val api: SpotifyApi) : SpotifyRaw {
    override suspend fun gql(operation: String, variables: JsonObject): JsonElement = api.raw.gql(operation, variables)
    override fun operations(): Set<String> = api.raw.operations
    override suspend fun service(service: String, method: String, args: List<JsonElement>): JsonElement =
        api.raw.service(service, method, *args.toTypedArray())
    override suspend fun get(url: String): JsonElement? = api.raw.get(url)
    override fun isMutation(operation: String): Boolean = isGqlMutation(operation)
    override suspend fun request(method: String, url: String, body: ByteArray?, headers: Map<String, String>): JsonElement =
        api.raw.request(method, url, body, headers).let { RawRequest.response(it.status, it.headers, it.body) }
}
