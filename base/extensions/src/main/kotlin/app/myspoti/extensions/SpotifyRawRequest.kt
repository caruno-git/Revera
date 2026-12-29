package app.myspoti.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.util.Base64

/** One `myspoti.spotify.<area>.<method>(...)` call, as the sandbox hands it to the host. */
data class SpotifyCall(val area: String, val method: String, val argsJson: String)

/** What the raw door reaches: the Web Player's GraphQL operations, page services and Spotify URLs. */
interface SpotifyRaw {
    suspend fun gql(operation: String, variables: JsonObject): JsonElement
    fun operations(): Set<String>
    suspend fun service(service: String, method: String, args: List<JsonElement>): JsonElement
    /** A GET on a Spotify address, with the account's token (the Spotify layer refuses other hosts). */
    suspend fun get(url: String): JsonElement?
    /** Whether the GraphQL operation changes something. */
    fun isMutation(operation: String): Boolean
    /**
     * Any method on a Spotify address ([RawRequest] checked it): `*.spotify.com` with the account's
     * credentials, `*.spotifycdn.com` without. `{ status, headers, body }`, a 4xx/5xx included.
     * [body] is sent as these bytes (a script's text as UTF-8, or the bytes of its base64).
     */
    suspend fun request(method: String, url: String, body: ByteArray?, headers: Map<String, String>): JsonElement =
        throw UnsupportedOperationException("this app has no raw Spotify requests for extensions")
}

/** The rules of `raw.request`, checked before the host is asked. */
object RawRequest {
    val METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
    /** What only reads: never confirmed. */
    val READS = setOf("GET", "HEAD")

    /** The upper-case method, or why the request is refused. */
    fun check(method: String, url: String): String {
        val m = method.uppercase()
        require(m in METHODS) { "method \"$method\" (${METHODS.joinToString()})" }
        val uri = runCatching { URI(url) }.getOrNull() ?: throw IllegalArgumentException("not a URL: $url")
        val host = uri.host?.lowercase() ?: throw IllegalArgumentException("no host in $url")
        require(uri.scheme == "https") { "https only" }
        require(isSpotifyHost(host)) { "$host is not a Spotify address (*.spotify.com, *.spotifycdn.com)" }
        return m
    }

    /**
     * The bytes of a script's body: its text as UTF-8, or, with `{ encoding: 'base64' }` as the
     * fifth argument, the bytes that base64 stands for (a binary body: a script has only text).
     */
    fun bytes(body: String, a: SpotifyArgs): ByteArray {
        val encoding = if (a.size > 4) (a.obj(4, "options")["encoding"] as? JsonPrimitive)?.contentOrNull else null
        return when (encoding) {
            null, "utf-8" -> body.toByteArray()
            "base64" -> runCatching { Base64.getDecoder().decode(body) }
                .getOrElse { throw IllegalArgumentException("raw.request: the body is not base64") }
            else -> throw IllegalArgumentException("raw.request: encoding \"$encoding\" (utf-8, base64)")
        }
    }

    /** The answer as scripts get it: `{ status, headers, body }`. */
    fun response(status: Int, headers: Map<String, String>, body: String): JsonElement = JsonObject(mapOf(
        "status" to JsonPrimitive(status),
        "headers" to JsonObject(headers.mapValues { JsonPrimitive(it.value) }),
        "body" to JsonPrimitive(body),
    ))

    fun isSpotifyHost(host: String): Boolean =
        host == "spotify.com" || host.endsWith(".spotify.com") || host == "spotifycdn.com" || host.endsWith(".spotifycdn.com")

    /**
     * The operation a request body names, for endpoints that multiplex many operations on one
     * path (GraphQL): `operationName`, else the persisted query's hash (`sha256:...`). A JSON
     * list (a batch) gives all of them joined by ",". Null when none can be determined.
     */
    fun operationOf(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() ?: return null
        fun one(e: JsonElement): String? {
            val o = e as? JsonObject ?: return null
            (o["operationName"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(120) }
            val hash = (((o["extensions"] as? JsonObject)?.get("persistedQuery") as? JsonObject)?.get("sha256Hash") as? JsonPrimitive)
                ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            return hash?.let { "sha256:" + it.take(64) }
        }
        if (root is JsonArray) {
            if (root.isEmpty() || root.size > 16) return null
            val ops = root.map { one(it) ?: return null }
            return ops.distinct().sorted().joinToString(",")
        }
        return one(root)
    }

    /** Whether the path itself is a multiplexed endpoint (GraphQL / pathfinder / generic query). */
    fun isMultiplexedPath(path: String): Boolean {
        val p = path.lowercase()
        return "pathfinder" in p || "graphql" in p || p.trimEnd('/').endsWith("/query")
    }

    /** The text of a request's body argument, as [bytes] decodes it; null without one. */
    fun bodyText(a: SpotifyArgs): String? {
        val e = if (a.size > 2) a.json(2, "body").takeUnless { it is JsonNull } else null
        return when (e) {
            null -> null
            is JsonPrimitive -> if (e.isString) e.content else e.toString()
            else -> e.toString()
        }
    }

    /**
     * What "always allow" would grant for this write, or null when it must be asked each time:
     * on a multiplexed endpoint ([isMultiplexedPath], or any body naming an operation) the grant
     * names the operation, and without a determinable operation there is no grant to offer.
     */
    fun offerFor(method: String, url: String, body: String?): RawGrant? {
        val op = operationOf(body)
        val base = offer(method, url, op)
        if (op == null && isMultiplexedPath(URI(url).rawPath.orEmpty())) return null
        return base
    }

    /** Up to this many segments in a path a grant covers. */
    private const val MAX_SEGMENTS = 16

    /**
     * The grant the user is offered for a write: its method and host, and its path with every
     * segment that names one thing (an id, a number, a uri) as `*`, so the same kind of request on
     * another song or playlist is covered and nothing else.
     */
    fun offer(method: String, url: String, op: String? = null): RawGrant {
        val uri = URI(url)
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }.take(MAX_SEGMENTS)
        return RawGrant(method.uppercase(), uri.host.lowercase(), "/" + segments.joinToString("/") { if (isNameOfOne(it)) "*" else it }, op.orEmpty())
    }

    /**
     * Whether one of [grants] covers [method] on [url] (the query is not looked at). On a
     * multiplexed request (its path, or an operation in the [body]) only a grant naming that very
     * operation covers it; one without an operation never does.
     */
    fun covered(grants: List<RawGrant>, method: String, url: String, body: String? = null): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val op = operationOf(body)
        val multiplexed = op != null || isMultiplexedPath(uri.rawPath.orEmpty())
        if (multiplexed && op == null) return false
        return grants.any { it.method == method.uppercase() && it.host == host && it.matches(segments) && (!multiplexed || it.op == op) }
    }

    private fun isNameOfOne(segment: String): Boolean =
        segment.any { it.isDigit() } && (segment.length >= 8 || segment.all { it.isDigit() }) || ':' in segment || segment.contains("%3A", ignoreCase = true)
}

/**
 * A write the user allowed for good to one extension: [method] on [host], on a path matching
 * [path], where a `*` segment stands for any one segment. Kept by the host, listed on the
 * extension's page and revocable there; a request it covers runs without asking.
 */
@Serializable
data class RawGrant(val method: String, val host: String, val path: String, val op: String = "") {
    fun matches(segments: List<String>): Boolean {
        val mine = path.split('/').filter { it.isNotEmpty() }
        return mine.size == segments.size && mine.zip(segments).all { (p, s) -> p == "*" || p == s }
    }

    override fun toString() = "$method https://$host$path" + if (op.isNotEmpty()) " [operation $op]" else ""

    /** An old grant on a multiplexed endpoint, without an operation: it covered every operation, so it is dropped. */
    val tooBroad: Boolean get() = op.isEmpty() && RawRequest.isMultiplexedPath(path)
}

/** The user's answer to a write: no, this once, or always for the offered [RawGrant]. */
enum class Consent { REFUSE, ONCE, ALWAYS }
