package app.myspoti.extensions

import app.myspoti.api.ItemKind
import app.myspoti.api.MyspotiApi
import app.myspoti.api.NowPlaying
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The player's media manifests: what Spotify sent the player for a song it has queued (formats
 * and file ids), as it sent it. Read only; null for a song the player has not been sent.
 */
fun interface PlayerMedia {
    fun manifest(trackUri: String): JsonElement?
}

/** What a method runs on: the typed API, the raw door and the player's media when the host has them. */
class SpotifyBackend(val api: MyspotiApi, val raw: SpotifyRaw?, val media: PlayerMedia? = null)

/**
 * One method an extension may call. [action] is what the user must have granted;
 * [destructive] says whether it removes or clears something, so the user is asked first
 * (its second argument tells whether a raw GraphQL operation is a mutation).
 */
class SpotifyMethod internal constructor(
    val area: String,
    val name: String,
    val action: Action,
    /** Finishes "… wants to <label>" in the confirmation. */
    val label: String,
    internal val destructive: (SpotifyArgs, (String) -> Boolean) -> Boolean,
    internal val run: suspend (SpotifyBackend, SpotifyArgs) -> Any?,
) {
    val key get() = "$area.$name"

    fun isDestructive(args: SpotifyArgs, isMutation: (String) -> Boolean): Boolean = destructive(args, isMutation)
}

/** The positional arguments of a call, read the way the typed API wants them; a wrong one fails with its name. */
class SpotifyArgs(private val list: JsonArray, private val where: String) {
    val size get() = list.size

    private fun at(i: Int): JsonElement? = list.getOrNull(i)?.takeUnless { it is JsonNull }
    private fun bad(i: Int, name: String, wants: String): Nothing =
        throw IllegalArgumentException("$where: $name (argument ${i + 1}) must be $wants")
    private fun prim(i: Int, name: String, wants: String): JsonPrimitive? =
        at(i)?.let { it as? JsonPrimitive ?: bad(i, name, wants) }

    fun str(i: Int, name: String): String = strOrNull(i, name) ?: bad(i, name, "a string")
    fun strOrNull(i: Int, name: String): String? = prim(i, name, "a string")?.takeIf { it.isString }?.content ?: if (at(i) != null) bad(i, name, "a string") else null

    fun int(i: Int, name: String, default: Int): Int = longOrNull(i, name)?.toInt() ?: default
    fun long(i: Int, name: String): Long = longOrNull(i, name) ?: bad(i, name, "a number")
    fun longOrNull(i: Int, name: String): Long? = prim(i, name, "a number")?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: bad(i, name, "a number") }
    fun double(i: Int, name: String): Double = prim(i, name, "a number")?.doubleOrNull ?: bad(i, name, "a number")
    fun bool(i: Int, name: String): Boolean = prim(i, name, "true or false")?.booleanOrNull ?: bad(i, name, "true or false")
    fun bool(i: Int, name: String, default: Boolean): Boolean = if (at(i) == null) default else bool(i, name)

    fun strings(i: Int, name: String): List<String> {
        val a = at(i) as? JsonArray ?: bad(i, name, "a list of strings")
        if (a.size > MAX_LIST) bad(i, name, "a list of $MAX_LIST strings at most")
        return a.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: bad(i, name, "a list of strings") }
    }

    fun json(i: Int, name: String): JsonElement = at(i) ?: bad(i, name, "given")
    fun obj(i: Int, name: String): JsonObject = (at(i) ?: JsonObject(emptyMap())) as? JsonObject ?: bad(i, name, "an object")
    fun rest(from: Int): List<JsonElement> = list.drop(from)

    /** A queue item: `{ uri, uid? }`, or the whole item `player.queue()` gave. */
    fun queueItem(i: Int, name: String): NowPlaying {
        val o = at(i) as? JsonObject ?: bad(i, name, "an object { uri, uid }")
        val uri = (o["uri"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad(i, name, "an object with a uri")
        val uid = (o["uid"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return NowPlaying(ItemKind.TRACK, uri, uid, name = "", artists = emptyList(), album = null, imageUrl = null, durationMs = 0)
    }

    fun queueItems(i: Int, name: String): List<NowPlaying> {
        val a = at(i) as? JsonArray ?: bad(i, name, "a list of { uri, uid }")
        if (a.size > MAX_LIST) bad(i, name, "a list of $MAX_LIST items at most")
        return a.indices.map { k -> SpotifyArgs(JsonArray(listOf(a[k])), where).queueItem(0, name) }
    }

    inline fun <reified E : Enum<E>> enum(i: Int, name: String, default: E): E = enumIn(i, name, enumValues<E>(), default)

    fun <E : Enum<E>> enumIn(i: Int, name: String, values: Array<E>, default: E): E {
        val s = strOrNull(i, name) ?: return default
        return values.firstOrNull { it.name.equals(s, ignoreCase = true) }
            ?: throw IllegalArgumentException("$where: $name must be one of ${values.joinToString { it.name.lowercase() }}")
    }

    companion object {
        const val MAX_LIST = 1_000
    }
}
