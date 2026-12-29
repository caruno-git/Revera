package app.myspoti.extensions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Network allowlist, single/parallel HTTP dispatch, independent source-lane racing, and returned
 * media URL validation for one [ExtensionRuntime].
 */
internal class ExtRuntimeNetworkBridge(
    private val manifest: Manifest,
    private val host: Host,
    private val granted: Set<String>,
    private val declared: Set<Action>,
    private val limits: ExtensionRuntime.Limits,
    private val raceChild: Boolean,
    private val engine: ExtRuntimeEngine,
    private val httpLimiter: ExtSlidingWindowLimiter,
    private val notifyLimiter: ExtSlidingWindowLimiter,
    private val need: (Action) -> Unit,
    private val createRaceChild: (Host, Set<String>) -> ExtensionRuntime,
) {
    private val id = manifest.id
    private val networkHosts: List<String> = manifest.hosts()
    private val exactNetworkHosts: Set<String> = networkHosts.toSet()
    private val mediaAndNetworkHosts: List<String> = networkHosts + manifest.mediaHosts().orEmpty()
    private val allowAnyNetworkHost: Boolean =
        Action.NETWORK_ANY in granted && "*" in exactNetworkHosts && Action.NETWORK in declared
    private val allowNamedNetworkHost: Boolean =
        Action.NETWORK.key in granted && Action.NETWORK in declared

    /** For `http.all` and `sources.race`: at most [ExtensionRuntime.MAX_PARALLEL] workers, created on demand. */
    @Volatile private var pool: ExecutorService? = null

    private fun parallel(): ExecutorService = pool ?: synchronized(this) {
        pool ?: ThreadPoolExecutor(
            ExtensionRuntime.MAX_PARALLEL,
            ExtensionRuntime.MAX_PARALLEL,
            60L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
        ) { r -> Thread(r, "ext-$id-http").apply { isDaemon = true } }.apply {
            allowCoreThreadTimeOut(true)
        }.also { pool = it }
    }

    /** Why [r] may not be sent (its host, its scheme), or null. */
    fun refusal(r: HttpRequest): String? {
        val uri = runCatching { URI(r.url) }.getOrElse { return "http: not a URL: ${r.url}" }
        val hostName = uri.host?.lowercase() ?: return "http: no host in ${r.url}"
        if (ExtensionRuntime.isPrivate(hostName)) return "http: $hostName is a local address"
        val named = networkHosts.any { it != "*" && ExtensionRuntime.hostMatches(it, hostName) }
        if (!(allowAnyNetworkHost || (allowNamedNetworkHost && named))) {
            return "http: $hostName is not in this extension's network hosts"
        }
        // Plain http only to a host named outright: never through a wildcard or "any host".
        val exact = hostName in exactNetworkHosts
        if (uri.scheme != "https" && !(uri.scheme == "http" && exact)) {
            return "http: https only (or http to a host the manifest names exactly)"
        }
        return null
    }

    fun http(json: String): String {
        val r = runCatching { ExtJson.decodeFromString(HttpRequest.serializer(), json) }
            .getOrElse { throw jsError("http: unreadable request") }
        refusal(r)?.let { throw jsError(it) }
        httpLimiter.acquireOrThrow("requests", ::jsError)
        val response = runCatching { host.http(id, r.copy(timeout = r.timeout.coerceAtMost(engine.remainingMs()))) }
            .getOrElse { throw jsError("http: ${it.message ?: it.javaClass.simpleName}") }
        return ExtJson.encodeToString(HttpResponse.serializer(), response)
    }

    /**
     * `http.all([request, ...])`: up to [ExtensionRuntime.MAX_PARALLEL] requests sent together, each
     * checked and counted like one `http.request`; the answers in the same order, `{ error }` in
     * place of one that failed. The script waits for all of them, within its time limit.
     */
    fun httpAll(json: String): String {
        val items = runCatching { ExtJson.parseToJsonElement(json) as JsonArray }
            .getOrElse { throw jsError("http.all: unreadable requests") }
        if (items.size > ExtensionRuntime.MAX_PARALLEL) {
            throw jsError("http.all: at most ${ExtensionRuntime.MAX_PARALLEL} requests at once")
        }
        val jobs = items.map { e ->
            val r = runCatching { ExtJson.decodeFromJsonElement(HttpRequest.serializer(), e) }.getOrNull()
                ?: return@map Result.failure<Future<HttpResponse>>(IllegalArgumentException("http: unreadable request"))
            val why = refusal(r) ?: if (!httpLimiter.tryAcquire()) {
                "more than ${limits.requestsPerMinute} requests in a minute"
            } else {
                null
            }
            if (why != null) return@map Result.failure(IllegalArgumentException(why))
            val sent = r.copy(timeout = r.timeout.coerceAtMost(engine.remainingMs()))
            Result.success(parallel().submit<HttpResponse> { host.http(id, sent) })
        }
        try {
            val answers = jobs.map { job ->
                job.mapCatching { f ->
                    try {
                        f.get(engine.leftMs(), TimeUnit.MILLISECONDS)
                    } catch (e: ExecutionException) {
                        throw e.cause ?: e
                    }
                }.fold(
                    { ExtJson.encodeToJsonElement(HttpResponse.serializer(), it) },
                    { e ->
                        if (e is TimeoutException || e is ExtTimeLimit) throw ExtTimeLimit()
                        if (e is InterruptedException) throw e
                        JsonObject(mapOf("error" to JsonPrimitive(e.message ?: e.javaClass.simpleName)))
                    },
                )
            }
            return JsonArray(answers).toString()
        } finally {
            jobs.forEach { it.getOrNull()?.cancel(true) }
        }
    }

    /** Independent source lanes: no shared Rhino scope, no recursive races or extra privileges. */
    fun sourceRace(hookName: String, query: String, sources: String): String? {
        if (raceChild) throw jsError("sources.race: nested races are not allowed")
        val hook = Hook.of(hookName)?.takeIf { it == Hook.AUDIO_SOURCE || it == Hook.DOWNLOAD_SOURCE }
            ?: throw jsError("sources.race: audio-source or download-source only")
        hook.action?.let(need)
        val input = ExtJson.parseToJsonElement(query) as? JsonObject
            ?: throw jsError("sources.race: query must be an object")
        val lanes = (ExtJson.parseToJsonElement(sources) as? JsonArray)?.map {
            (it as? JsonPrimitive)?.content ?: throw jsError("sources.race: invalid lane")
        }?.distinct() ?: throw jsError("sources.race: lanes must be an array")
        if (lanes.isEmpty() || lanes.size > 4 || lanes.any { !LANE_NAME.matches(it) }) {
            throw jsError("sources.race: one to four named lanes")
        }
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(engine.leftMs())
        val sharedHost = object : Host by host {
            override fun http(extensionId: String, request: HttpRequest): HttpResponse {
                refusal(request)?.let { throw IllegalArgumentException(it) }
                if (!httpLimiter.tryAcquire()) throw IllegalArgumentException("HTTP quota exceeded")
                return host.http(extensionId, request)
            }

            override fun notify(extensionId: String, text: String) {
                if (notifyLimiter.tryAcquire()) host.notify(extensionId, text)
            }
        }
        val children = ConcurrentLinkedQueue<ExtensionRuntime>()
        val completion = ExecutorCompletionService<String?>(parallel())
        val keys = granted.intersect(RACE_GRANTED_KEYS)
        val jobs = lanes.map { lane ->
            completion.submit(Callable {
                val child = createRaceChild(sharedHost, keys)
                children.add(child)
                try {
                    if (Thread.currentThread().isInterrupted) return@Callable null
                    child.start()
                    val left = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime())
                    if (left <= 0 || Thread.currentThread().isInterrupted) return@Callable null
                    val out = child.call(hook, JsonObject(input + ("source" to JsonPrimitive(lane))).toString(), left)
                        ?: return@Callable null
                    if (hook == Hook.DOWNLOAD_SOURCE) {
                        val files = DownloadFile.parseList(out)
                        val lossless = (input["quality"] as? JsonPrimitive)?.content != "small"
                        if (files.isEmpty() || (lossless && files.any { !it.lossless })) null else out
                    } else if (AudioStream.parse(out) == null) {
                        null
                    } else {
                        out
                    }
                } catch (_: Exception) {
                    null
                } finally {
                    child.close()
                }
            })
        }
        try {
            repeat(jobs.size) {
                val result = completion.poll(engine.leftMs(), TimeUnit.MILLISECONDS)?.get()
                if (result != null) return result
            }
            return null
        } finally {
            jobs.forEach { it.cancel(true) }
            children.forEach { it.close() }
        }
    }

    /**
     * The addresses a hook answers with must name hosts the extension declared: its `network`
     * hosts and its `media` hosts (audio and download addresses of an extension without `media`
     * keep the older rule: any public host). Images of blocks are always held to the list.
     */
    fun checkMedia(hook: Hook, json: String) {
        val images = hook.action in Action.BLOCKS || hook == Hook.ARTWORK
        val sources = hook == Hook.AUDIO_SOURCE || hook == Hook.DOWNLOAD_SOURCE
        if (!images && !sources) return
        if (sources && manifest.media == null) return
        val tree = runCatching { ExtJson.parseToJsonElement(json) }.getOrNull() ?: return
        val allowed = mediaAndNetworkHosts
        val any = allowAnyNetworkHost
        fun verify(url: String) {
            val h = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return
            if (any || allowed.any { it != "*" && ExtensionRuntime.hostMatches(it, h) }) return
            engine.fail(
                "${hook.key}: $h is not one of the hosts this extension declared (network hosts, or media.hosts in the manifest)",
                null,
            )
        }
        fun walk(e: JsonElement, key: String?) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) -> if (k != "headers") walk(v, k) }
                is JsonArray -> e.forEach { walk(it, key) }
                is JsonPrimitive -> if (e.isString) when {
                    key == "url" || key == "image" -> if (e.content.startsWith("http", ignoreCase = true)) verify(e.content)
                    key == "manifest" && sources -> runCatching { String(Base64.getMimeDecoder().decode(e.content)) }.getOrNull()
                        ?.takeIf { it.contains("<MPD") }
                        ?.let { mpd -> extractMpdUrls(mpd).forEach(::verify) }
                }
            }
        }
        if (hook == Hook.ARTWORK) Artwork.parse(json)?.let(::verify)
        else walk(tree, null)
    }

    fun close() {
        pool?.shutdownNow()
    }

    companion object {
        private val LANE_NAME = Regex("[a-zA-Z0-9_-]{1,40}")
        private val RACE_GRANTED_KEYS = setOf("download.source", "audio.source", "network", "network.any", "storage", "notify")
    }
}
