package app.myspoti.extensions

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray

/**
 * `myspoti.spotify.<area>.<method>(...)` dispatch, destructive-write consent checks, and rate
 * limiting for one [ExtensionRuntime].
 */
internal class ExtRuntimeSpotifyBridge(
    private val manifest: Manifest,
    private val host: Host,
    private val limits: ExtensionRuntime.Limits,
    private val engine: ExtRuntimeEngine,
    private val spotifyLimiter: ExtSlidingWindowLimiter,
    private val need: (Action) -> Unit,
) {
    private val id = manifest.id

    fun methodsJson(): String = SPOTIFY_METHODS_JSON

    /**
     * Runs one method from [SpotifyMethods] after checking its action grant, argument budget,
     * destructive-write confirmation, and per-minute quota.
     */
    fun call(area: String, name: String, argsJson: String): String {
        val method = SpotifyMethods.find(area, name) ?: throw jsError("spotify.$area.$name: no such method")
        need(method.action)
        val args = SpotifyArgs(
            runCatching { ExtJson.parseToJsonElement(argsJson) as JsonArray }
                .getOrElse { throw jsError("spotify.${method.key}: unreadable arguments") },
            "spotify.${method.key}",
        )
        if (argsJson.length > MAX_SPOTIFY_ARGS) {
            throw jsError("spotify.${method.key}: arguments over ${MAX_SPOTIFY_ARGS / 1024} KB")
        }
        val destructive = try {
            method.isDestructive(args, host::spotifyMutation)
        } catch (e: IllegalArgumentException) {
            throw jsError(e.message ?: "bad arguments")
        }
        if (destructive && !mayWrite(method, args, argsJson)) {
            throw jsError("spotify.${method.key}: the user refused")
        }
        spotifyLimiter.acquireOrThrow("Spotify calls", ::jsError)
        val result = try {
            runBlocking { withTimeout(engine.leftMs()) { host.spotify(id, SpotifyCall(area, name, argsJson)) } }
        } catch (_: TimeoutCancellationException) {
            throw ExtTimeLimit()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            val why = e.message ?: e.javaClass.simpleName
            throw jsError(if (why.startsWith("spotify.")) why else "spotify.${method.key}: $why")
        }
        if (result.length > limits.spotifyResultChars) {
            throw jsError("spotify.${method.key}: answer over ${limits.spotifyResultChars / 1024 / 1024} MB")
        }
        return result
    }

    /**
     * Whether a destructive call may run: asked each time, apart from a `raw.request` write one of
     * the user's [RawGrant]s covers; that question offers "always" for this kind of request.
     */
    private fun mayWrite(method: SpotifyMethod, args: SpotifyArgs, argsJson: String): Boolean {
        val text = "${manifest.name} wants to ${method.label}.\n${summary(argsJson)}"
        if (method.key != RAW_REQUEST) return confirm(text)
        val verb = RawRequest.check(args.str(0, "method"), args.str(1, "url"))
        val url = args.str(1, "url")
        val body = RawRequest.bodyText(args)
        if (RawRequest.covered(host.rawGrants(id), verb, url, body)) return true
        // Real operation shown; "always" only per distinct operation (none determinable: asked each time).
        val shown = RawRequest.operationOf(body)?.let { "$text\nOperation: $it" } ?: text
        val offer = RawRequest.offerFor(verb, url, body) ?: return confirm(shown)
        return engine.paused(limits.confirmMs) { host.confirmWrite(id, shown, offer) }
            .let { it == Consent.ONCE || it == Consent.ALWAYS }
    }

    /** Asks the user through the host; the wait is not the script's time. */
    private fun confirm(text: String): Boolean = engine.paused(limits.confirmMs) { host.confirm(id, text) } == true

    private fun summary(argsJson: String) = argsJson.take(300) + if (argsJson.length > 300) "…" else ""

    companion object {
        private const val RAW_REQUEST = "raw.request"
        private const val MAX_SPOTIFY_ARGS = 256 * 1024
        private val METHOD_NAMES = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
        private val SPOTIFY_METHODS_JSON: String by lazy { ExtJson.encodeToString(METHOD_NAMES, SpotifyMethods.names()) }
    }
}
