package app.myspoti.spotify.gql

import app.myspoti.spotify.bridge.Bridge
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class GqlException(val operation: String, message: String) : Exception("$operation: $message")

/** Persisted GraphQL operations of the Web Player: name -> hash. */
class GqlOps(private val hashes: Map<String, String>) {
    fun hash(name: String): String = hashes[name] ?: throw GqlException(name, "unknown operation")
    val names: Set<String> get() = hashes.keys

    companion object {
        fun bundled(): GqlOps {
            val stream = requireNotNull(GqlOps::class.java.getResourceAsStream("/spotify/gql-ops.json")) {
                "missing resource /spotify/gql-ops.json"
            }
            val text = stream.bufferedReader().use { it.readText() }
            val ops = Bridge.json.parseToJsonElement(text).jsonObject["operations"]?.jsonObject
                ?: error("gql-ops.json: missing operations object")
            return GqlOps(ops.mapValues { (name, entry) ->
                entry.jsonObject["hash"]?.jsonPrimitive?.contentOrNull
                    ?: error("gql-ops.json: missing hash for $name")
            })
        }
    }
}

/** Where the current operation table comes from (it can change while the app runs). */
interface OpsSource {
    val ops: GqlOps
}

/** Runs a persisted GraphQL operation and returns the whole `{data: ...}` response. */
interface Gql {
    suspend fun query(name: String, variables: JsonObject): JsonElement
}

/** Through the page's own loader: always works once the page is ready, a bit slower. */
class BridgeGql(private val bridge: Bridge, private val source: OpsSource) : Gql {
    private val ops get() = source.ops
    override suspend fun query(name: String, variables: JsonObject): JsonElement =
        bridge.call("gql.query", buildJsonObject {
            put("name", name)
            // The page's own definitions say "mutation" for writes (never cached or deduplicated).
            put("operation", if (isMutation(name)) "mutation" else "query")
            put("hash", ops.hash(name))
            put("variables", variables)
        }).also { checkErrors(name, it) }
}

private val MUTATION_RE =
    Regex("^(add|remove|move|update|delete|set|Set|create|follow|unfollow|pin|unpin|edit|save|ban|unban|clear)[A-Z]")

/**
 * Operations that change something: not replayed when their outcome is unknown, and any error fails them.
 * A few of the Web Player's own are capitalised (`SetItemsStateInWhatsNewFeed`).
 */
fun isMutation(name: String): Boolean = MUTATION_RE.containsMatchIn(name)

/**
 * Throws when [response] reports a failure: errors without data for a read, any error or
 * no data at all for a mutation, where partial data would otherwise pass for a success.
 */
fun checkErrors(name: String, response: JsonElement) {
    val obj = response as? JsonObject ?: return
    val errors = (obj["errors"] as? JsonArray)?.takeIf { it.isNotEmpty() }
    val data = obj["data"]?.takeIf { it !is JsonNull } as? JsonObject
    val failed = if (isMutation(name)) errors != null || data == null else errors != null && data == null
    if (!failed) return
    val message = runCatching {
        errors?.firstOrNull()?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
    }.getOrNull() ?: "no result"
    throw GqlException(name, message)
}

/** GraphQL straight to api-partner: fastest, parallel, independent of the page. Falls back to [fallback]. */
class HttpGql(private val http: SpotifyHttp, private val source: OpsSource, private val fallback: Gql) : Gql {
    private val ops get() = source.ops
    /** Calls answered directly, and calls that had to go through [fallback]. */
    val direct = AtomicInteger()
    val fellBack = AtomicInteger()

    override suspend fun query(name: String, variables: JsonObject): JsonElement {
        val body = buildJsonObject {
            put("variables", variables)
            put("operationName", name)
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("version", 1)
                    put("sha256Hash", ops.hash(name))
                }
            }
        }
        val mutation = isMutation(name)
        val (code, text) = try {
            http.send("POST", "https://api-partner.spotify.com/pathfinder/v2/query", body.toString(), cancellable = !mutation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // The write may have reached Spotify before the connection broke: never sent twice.
            if (mutation) throw GqlException(name, "no answer: ${e.message}")
            fellBack.incrementAndGet()
            return fallback.query(name, variables)
        } catch (_: Exception) {
            fellBack.incrementAndGet()
            return fallback.query(name, variables)
        }
        if (code != 200) {
            // A server error may come after the write was done; a refusal (4xx) was not applied.
            if (mutation && code >= 500) throw GqlException(name, "HTTP $code")
            fellBack.incrementAndGet()
            return fallback.query(name, variables)
        }
        direct.incrementAndGet()
        val response = Bridge.json.parseToJsonElement(text)
        checkErrors(name, response)
        return response
    }
}
