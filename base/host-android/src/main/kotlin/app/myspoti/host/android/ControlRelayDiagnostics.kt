package app.myspoti.host.android

import android.os.Build
import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.AdSchedule
import app.myspoti.spotify.bridge.RelayRoute
import app.myspoti.spotify.report.Refusal402
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Redacted diagnostic formatters, cluster/registration summaries, and refusal logging
 * for [ControlRelay]. Strips device ids, tokens, names, and IPs before recording logs.
 */
internal object ControlRelayDiagnostics {
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val FROM_TO_IDS = Regex("/from/([0-9a-f]{20,})/to/([0-9a-f]{20,})")
    private val HEX_ID = Regex("[0-9a-f]{20,}")
    private val CLUSTER_STATE_RE = Regex("player_state=(absent|present\\([^)]*\\))")
    private val CLUSTER_ACTIVE_RE = Regex("active=(\\w+)")
    private val EFFECTIVE_LICENSE = Regex("\"effective_license\"\\s*:\\s*\"([^\"]*)\"")
    private val PRIVATE_KEY = Regex("id|token|ref|ip|url|name|seq", RegexOption.IGNORE_CASE)
    private val AD_MARK = Regex("\"is_advertisement\"\\s*:\\s*\"?true|spotify:ad:|\"ad_id\"")

    val MATRIX_RUN = AtomicBoolean(false)

    fun hasAdMark(text: String): Boolean = AD_MARK.containsMatchIn(text)

    fun shortHash(id: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        val out = CharArray(6)
        for (i in 0 until 3) {
            val v = digest[i].toInt() and 0xff
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0f]
        }
        return String(out)
    }

    fun shortPath(url: String): String {
        val path = url.substringBefore('?').substringAfter(".com")
        val ids = FROM_TO_IDS.find(path)
        if (ids != null) {
            val target = if (ids.groupValues[1] == ids.groupValues[2]) "self" else "other"
            return path.replaceRange(ids.range, "/from/…/to/$target").replace(HEX_ID, "…")
        }
        return path.replace(HEX_ID, "…")
    }

    fun commandKind(url: String, body: String?): String =
        if (url.contains("/connect/transfer/")) "transfer"
        else runCatching { (JSONObject(body ?: "").optJSONObject("command") ?: JSONObject(body ?: "")).optString("endpoint") }
            .getOrNull()?.takeIf { it.isNotEmpty() && it.length <= 40 } ?: "command"

    fun commandSummary(body: String): String = runCatching {
        val c = JSONObject(body).optJSONObject("command") ?: JSONObject(body)
        val opts = c.optJSONObject("options")
        listOf(
            "endpoint=${c.optString("endpoint", "?")}",
            "license=${opts?.optString("license", "<none>") ?: "<no options>"}",
            "skip_to=${opts?.has("skip_to") == true}",
            "origin=${c.optJSONObject("play_origin")?.optString("feature_identifier", "?") ?: "?"}",
            "transfer=${c.has("transfer_options") || JSONObject(body).has("transfer_options")}",
        ).joinToString(" ")
    }.getOrDefault("unreadable")

    fun headerNames(given: JSONObject): String =
        given.keys().asSequence().map { it.lowercase() }.sorted().joinToString(",")

    fun effectiveLicense(text: String): String? =
        EFFECTIVE_LICENSE.find(text)?.groupValues?.get(1)

    fun registrationSummary(text: String): String = runCatching {
        val j = JSONObject(text)
        j.keys().asSequence().sorted().joinToString(" ") { k ->
            val v = j.opt(k)
            when {
                PRIVATE_KEY.containsMatchIn(k) -> k
                v is Boolean || v is Number -> "$k=$v"
                v is String && v.length <= 24 -> "$k=$v"
                v is JSONArray && v.length() <= 8 && (0 until v.length()).all { i -> v.opt(i) is String && v.optString(i).length <= 24 } ->
                    "$k=[${(0 until v.length()).joinToString("|") { i -> v.optString(i) }}]"
                else -> k
            }
        }.take(500)
    }.getOrDefault("unreadable")

    fun clusterRoot(text: String): JSONObject? = runCatching {
        val j = JSONObject(text)
        j.optJSONObject("cluster") ?: j
    }.getOrNull()

    fun clusterBrief(text: String, self: String?, staleOwn: String?): String? {
        val c = clusterRoot(text) ?: return null
        val full = clusterSummary(c, self, staleOwn) ?: return null
        return clusterBrief(c, full, self, staleOwn)
    }

    fun clusterBrief(c: JSONObject, full: String, self: String?, staleOwn: String?): String? {
        val devices = c.optJSONObject("devices") ?: return null
        val ownSoftware = self?.let { devices.optJSONObject(it)?.optString("device_software_version") }?.takeIf { it.isNotEmpty() }
        val types = sortedMapOf<String, Int>()
        val kinds = sortedMapOf<String, Int>()
        devices.keys().forEach { id ->
            val d = devices.optJSONObject(id) ?: JSONObject()
            types.merge(d.optString("device_type").ifEmpty { "?" }, 1, Int::plus)
            val kind = when {
                id == self -> "self"
                staleOwn != null && id == staleOwn -> "stale-own"
                ownSoftware != null && d.optString("device_software_version") == ownSoftware -> "foreign-webplayer"
                else -> "foreign"
            }
            kinds.merge(kind, 1, Int::plus)
        }
        val state = CLUSTER_STATE_RE.find(full)?.groupValues?.get(1) ?: "?"
        val active = CLUSTER_ACTIVE_RE.find(full)?.groupValues?.get(1) ?: "?"
        return "devices=${devices.length()} types=${types.entries.joinToString(",") { (k, v) -> "$k×$v" }} " +
            "kinds=${kinds.entries.joinToString(",") { (k, v) -> "$k×$v" }} active=$active player_state=$state"
    }

    fun clusterSummary(text: String, self: String?, staleOwn: String? = null): String? =
        clusterRoot(text)?.let { clusterSummary(it, self, staleOwn) }

    fun clusterSummary(c: JSONObject, self: String?, staleOwn: String? = null): String? = runCatching {
        val devices = c.optJSONObject("devices") ?: return null
        val active = c.optString("active_device_id")
        val ownSoftware = self?.let { devices.optJSONObject(it)?.optString("device_software_version") }?.takeIf { it.isNotEmpty() }
        val list = devices.keys().asSequence().sortedBy { if (it == self) "" else it }.map { id ->
            val d = devices.optJSONObject(id) ?: JSONObject()
            val caps = d.optJSONObject("capabilities")
            val kind = when {
                id == self -> "self"
                staleOwn != null && id == staleOwn -> "stale-own"
                ownSoftware != null && d.optString("device_software_version") == ownSoftware -> "foreign-webplayer"
                else -> "foreign"
            }
            val marks = listOfNotNull(kind.takeIf { self != null || it != "foreign" }, "active".takeIf { id == active && active.isNotEmpty() })
            val facts = listOfNotNull(
                d.optString("device_type").ifEmpty { "?" },
                "license=${d.optString("license").ifEmpty { "-" }}",
                "can_play=${d.opt("can_play") ?: "-"}",
                caps?.opt("is_controllable")?.let { v -> "controllable=$v" },
                caps?.opt("can_be_player")?.let { v -> "player=$v" },
                caps?.opt("hidden")?.takeIf { v -> v == true }?.let { "hidden" },
                (d.opt("device_software_version") as? String)?.takeIf { v -> v.isNotEmpty() }?.take(24),
            )
            (marks + facts).joinToString(" ")
        }.toList()
        val activeWhere = when {
            active.isEmpty() -> "none"
            active == self -> "self"
            devices.has(active) -> "other"
            else -> "unlisted"
        }
        val restrictions = c.optJSONObject("player_state")?.optJSONObject("restrictions")?.let { r ->
            r.keys().asSequence().sorted().mapNotNull { k ->
                val reasons = r.optJSONArray(k) ?: return@mapNotNull null
                if (reasons.length() == 0) null
                else "${k.removePrefix("disallow_").removeSuffix("_reasons")}=${(0 until reasons.length()).joinToString("|") { i -> reasons.optString(i) }}"
            }.joinToString(",")
        }.orEmpty()
        val state = c.optJSONObject("player_state")
        val playerState = when {
            state == null || state.length() == 0 -> "absent"
            else -> {
                val context = state.optString("context_uri").split(':').getOrNull(1)?.takeIf { it.isNotEmpty() } ?: "none"
                val track = state.optJSONObject("track")?.optString("uri")?.isNotEmpty() == true
                "present(context=$context track=${if (track) "yes" else "no"} restrictions=${if (restrictions.isEmpty()) "none" else "some"})"
            }
        }
        ("devices=${list.size} active=$activeWhere self_listed=${self != null && devices.has(self)} player_state=$playerState " +
            list.joinToString("; ", "[", "]") +
            (if (restrictions.isNotEmpty()) " restrictions: $restrictions" else "")).take(700)
    }.getOrNull()

    fun logRefusal(answer: RelayAnswer, body: String?) {
        val heads = answer.headers.map { it.first }.distinct()
            .filterNot { n -> n.equals("set-cookie", true) || n.startsWith("authorization", true) }
            .joinToString(", ") { n -> "$n=${answer.header(n)?.take(80)}" }
        AppLog.d("refusal headers (${answer.protocol}, ${answer.tls ?: "no tls"}, ${answer.family ?: "family unknown"}): $heads")
        if (body != null) AppLog.d("refused command: ${commandSummary(body)}")
    }

    fun adsMode(): String =
        "blocker ${if (AdBlock.active.value) "on (local playback or chosen Connect device)" else "off"}, " +
            "ad due=${AdSchedule.due.value != null}"

    fun keepAdSample(cacheDir: File, method: String, url: String, sent: String?, received: String) {
        runCatching {
            val dir = File(cacheDir, "ad-samples").apply { mkdirs() }
            File(dir, "${System.currentTimeMillis()}.json").writeText(
                JSONObject()
                    .put("method", method)
                    .put("url", url.substringBefore('?'))
                    .put("sent", sent ?: "")
                    .put("received", received)
                    .toString(),
            )
            AppLog.d("relay: ad in $method ${shortPath(url)} (sample kept)")
        }
    }
}

/** Tracks the once-per-process 402 route-comparison matrix and page-direct fallback outcome. */
internal class Relay402Matrix {
    @Volatile private var matrixRows = ""
    @Volatile private var matrixPage = false
    @Volatile private var matrixPageLine: String? = null

    fun recordRelayOutcome(rows: MutableList<String>, page: Boolean, chromiumRoute: RelayRoute?) {
        if (!ControlRelayDiagnostics.MATRIX_RUN.compareAndSet(false, true)) return
        if (chromiumRoute == null) {
            rows += if (Build.VERSION.SDK_INT >= 34) "HTTP_ENGINE=unavailable" else "CRONET=${CronetStack.status}"
        }
        matrixRows = rows.joinToString("; ")
        if (page) matrixPage = true
        val line = matrixRows + if (page) "; page fetch=pending" else "; page fetch=not needed"
        AppLog.d("402 matrix (first refused command): $line")
        DiagnosticReport.fact("402 matrix", line)
    }

    fun onDirectMessage(m: JSONObject) {
        if (m.has("kept")) {
            val kept = m.optBoolean("kept")
            AppLog.d("commands from the page: ${if (kept) "kept, the music plays" else "dropped, nothing played in 10 s"}")
            Refusal402.pageKept(kept)
            matrixPageLine?.let { line ->
                matrixPageLine = null
                DiagnosticReport.fact("402 matrix", "$line (page: ${if (kept) "played" else "nothing played"})")
            }
        } else {
            val status = m.optInt("status")
            AppLog.d("refused command sent again from the page -> $status")
            Refusal402.pageFetch(status)
            if (matrixPage) {
                matrixPage = false
                val line = "$matrixRows; page fetch=$status"
                AppLog.d("402 matrix: $line")
                DiagnosticReport.fact("402 matrix", line)
                if (status in 200..299) matrixPageLine = line
            }
        }
    }
}
