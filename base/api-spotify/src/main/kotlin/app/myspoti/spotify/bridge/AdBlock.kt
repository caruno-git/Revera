package app.myspoti.spotify.bridge

import app.myspoti.spotify.AccountPlan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * The ad blocker acts on local playback and on a chosen Spotify Connect device. The page is
 * refused ad/tracker URLs ([isBlocked]), and track-playback replies may have their ad transitions
 * changed ([withoutAds]). RemoteAdMute also mutes a chosen remote device during its break.
 *
 * A caller identifying an unheard listen-sync mirror excludes it through [activeFor]. Never on
 * a Premium account, which has no ads ([AccountPlan]).
 */
object AdBlock {
    /**
     * Whether the blocker acts: local playback without mirroring, or another device of the
     * account plays ([elsewhere]) and was chosen here ([activeId] == [chosenId]); not a Jam's device
     * (`social-connect`) nor a Jam joined as a member ([jamMember], the host's device plays), and
     * never on a Premium account.
     */
    fun activeFor(
        elsewhere: Boolean, activeId: String?, chosenId: String?, jamMember: Boolean,
        premium: Boolean = AccountPlan.isPremium,
        mirroring: Boolean = false,
    ): Boolean =
        !premium && !jamMember && (
            (!elsewhere && !mirroring) ||
                (elsewhere && activeId != null && activeId == chosenId && !activeId.startsWith("social-connect"))
        )

    private val _active = MutableStateFlow(false)

    /** The blocker acts now (see [activeFor]); set by the app as the device that plays changes. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** Sets [active]: [on] is [activeFor] of the device that plays now. */
    fun setActive(on: Boolean) { _active.value = on && !AccountPlan.isPremium }

    /** One rule of the list: [host] and its subdomains, and only the paths starting with [path] when set. */
    internal data class Rule(val host: String, val path: String?) {
        fun matches(urlHost: String, urlPath: String): Boolean =
            (urlHost == host || urlHost.endsWith(".$host")) && (path == null || urlPath.startsWith(path))
    }

    /** The bundled list, read once: its ad rules and its tracker rules, both refused only while the blocker acts. */
    internal class Rules(val ads: List<Rule>, val trackers: List<Rule>) {
        private val byHost: Map<String, List<Rule>> = buildMap {
            fun index(list: List<Rule>) {
                for (r in list) {
                    val existing = get(r.host)
                    if (existing == null) put(r.host, mutableListOf(r))
                    else (existing as MutableList<Rule>).add(r)
                }
            }
            index(ads)
            index(trackers)
        }

        fun matches(urlHost: String, urlPath: String): Boolean {
            var start = 0
            while (true) {
                val candidate = if (start == 0) urlHost else urlHost.substring(start)
                val bucket = byHost[candidate]
                if (bucket != null) {
                    for (r in bucket) {
                        if (r.path == null || urlPath.startsWith(r.path)) return true
                    }
                }
                val dot = urlHost.indexOf('.', start)
                if (dot < 0) return false
                start = dot + 1
            }
        }
    }

    internal val rules: Rules by lazy {
        parse(requireNotNull(AdBlock::class.java.getResourceAsStream(LIST)) { "missing resource $LIST" }.bufferedReader().use { it.readText() })
    }

    /**
     * The list's text: `[ads]` and `[trackers]` sections, one rule a line (`host` or `host/path`),
     * `#` starting a comment. A line before any section, or a section of another name, is ignored.
     */
    internal fun parse(text: String): Rules {
        val ads = ArrayList<Rule>()
        val trackers = ArrayList<Rule>()
        var into: MutableList<Rule>? = null
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            if (line.startsWith('[') && line.endsWith(']')) {
                into = when (line) { "[ads]" -> ads; "[trackers]" -> trackers; else -> null }
                continue
            }
            val slash = line.indexOf('/')
            val rule = if (slash < 0) Rule(line.lowercase(), null) else Rule(line.substring(0, slash).lowercase(), line.substring(slash))
            into?.add(rule)
        }
        return Rules(ads, trackers)
    }

    /** Every host a rule names, for a host that filters by URL pattern before asking [isBlocked] (the desktop one). */
    val hosts: List<String> by lazy { (rules.ads + rules.trackers).map { it.host }.distinct() }

    /** Whether the page is refused [url]: an ad or tracker host of the list, only while the blocker is [active]. */
    fun isBlocked(url: String): Boolean = isBlocked(url, _active.value)

    fun withoutAds(body: String): String = withoutAds(body, _active.value && !AccountPlan.isPremium)

    internal fun withoutAds(body: String, blocking: Boolean): String {
        if (!blocking || "\"state_machine\"" !in body || !AdSchedule.hasAdHint(body)) return body
        return runCatching {
            val root = Json.parseToJsonElement(body).jsonObject
            val machine = root["state_machine"] as? JsonObject ?: return body
            val tracks = machine["tracks"] as? JsonArray ?: return body
            val states = machine["states"] as? JsonArray ?: return body
            fun index(o: JsonObject?, key: String) = (o?.get(key) as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            fun stateAt(i: Int) = states.getOrNull(i) as? JsonObject
            fun trackOf(i: Int) = index(stateAt(i), "track")?.let { tracks.getOrNull(it) as? JsonObject }
            fun isAd(i: Int) = AdSchedule.isAdTrack(trackOf(i))
            var changed = false
            val newStates = states.mapIndexed { idx, el ->
                val st = el as? JsonObject ?: return@mapIndexed el
                if (isAd(idx)) return@mapIndexed el
                val transitions = st["transitions"] as? JsonObject ?: return@mapIndexed el
                val advance = transitions["advance"] as? JsonObject ?: return@mapIndexed el
                val advIdx = index(advance, "state_index") ?: return@mapIndexed el
                if (!isAd(advIdx)) return@mapIndexed el
                val skipNext = transitions["skip_next"] as? JsonObject ?: return@mapIndexed el
                val skipIdx = index(skipNext, "state_index") ?: return@mapIndexed el
                if (isAd(skipIdx)) return@mapIndexed el
                changed = true
                val newTransitions = LinkedHashMap(transitions).apply { put("advance", skipNext) }
                JsonObject(LinkedHashMap(st).apply { put("transitions", JsonObject(newTransitions)) })
            }
            if (!changed) return body
            val newMachine = JsonObject(LinkedHashMap(machine).apply { put("states", JsonArray(newStates)) })
            JsonObject(LinkedHashMap(root).apply { put("state_machine", newMachine) }).toString()
        }.getOrDefault(body)
    }

    internal fun isBlocked(url: String, blocking: Boolean): Boolean {
        if (!blocking) return false
        val rest = url.substringAfter("://")
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').lowercase()
        val path = rest.drop(authority.length).substringBefore('?').substringBefore('#').ifEmpty { "/" }
        return rules.matches(host, path)
    }

    private const val LIST = "/bridge/page-filter.txt"
}
