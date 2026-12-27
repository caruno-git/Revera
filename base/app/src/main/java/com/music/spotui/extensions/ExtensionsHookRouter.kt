package com.music.spotui.extensions

import android.widget.Toast
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.Area
import app.myspoti.extensions.Artwork
import app.myspoti.extensions.Blocks
import app.myspoti.extensions.Conflicts
import app.myspoti.extensions.DownloadFile
import app.myspoti.extensions.DownloadQuery
import app.myspoti.extensions.ExtensionBusy
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionFault
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.Hook
import app.myspoti.extensions.HookBudgets
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.PageContent
import app.myspoti.extensions.Romanize
import app.myspoti.extensions.SourceCooldown
import app.myspoti.extensions.Surface
import app.myspoti.extensions.SurfaceGuard
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.android.AppLog
import com.music.spotui.data.entity.Lyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

/**
 * Fixed-point hook dispatch router (blocks, pages, artwork, lyrics, romanization, downloads,
 * built-in hooks, and CLI invocation) with outcome accounting and source cooldowns.
 */
internal object ExtensionsHookRouter {
    private const val BLOCKS_MS = HookBudgets.BLOCKS
    private const val PAGE_MS = HookBudgets.PAGE
    private const val START_WAIT_MS = 20_000L

    private val cooldown = SourceCooldown()
    private val pageSinks = ConcurrentHashMap<String, (String) -> Unit>()

    internal class Answer<T>(val value: T?, val outcome: Outcome, val ms: Long)

    fun cooldownReason(id: String): String? = cooldown.reason(id)

    fun forgetCooldown(id: String) = cooldown.forget(id)

    fun dismissSignIn(id: String) {
        Extensions._signIns.value = Extensions._signIns.value - id
    }

    // ── Blocks, pages & taps ──

    suspend fun blocks(hook: Hook, surface: Surface, input: String): Conflicts.Shown<String> {
        if (!Extensions.isReady || Extensions.guard.suspended) return Conflicts.Shown(emptyList(), emptyList())
        val providers = ExtensionsSourceOrder.providing(hook)
        val declared = if (surface == Surface.HOME) {
            ExtensionLook.applied.homeBlocks.mapNotNull { (id, json) ->
                runCatching { id to Blocks.parse(json, surface) }.getOrNull()
            }
        } else emptyList()
        if (providers.isEmpty() && declared.isEmpty()) return Conflicts.Shown(emptyList(), emptyList())
        val answers = coroutineScope {
            providers.map { (id, rt) ->
                async { id to (callHook(id, rt, hook, input, BLOCKS_MS) { Blocks.parse(it, surface) } ?: emptyList()) }
            }.map { it.await() }
        }
        return Conflicts.merge(answers + declared, surface)
    }

    fun tap(id: String, surface: Surface, action: String, context: String) {
        if (Extensions.guard.suspended) return
        val rt = Extensions.runtimes[id] ?: return
        val input = """{"action":${JsonPrimitive(action)},"surface":"${surface.key}","context":$context}"""
        Extensions.scope.launch { callHook(id, rt, Hook.TAP, input, BLOCKS_MS) { it } }
    }

    suspend fun page(id: String): PageContent? {
        val rt = Extensions.runtimes[id]?.takeIf { it.provides(Hook.PAGE) } ?: return null
        return callHook(id, rt, Hook.PAGE, "{}", PAGE_MS) { PageContent.parse(it, rt.manifest.name) }
    }

    fun attachPage(id: String, sink: ((String) -> Unit)?) {
        if (sink == null) pageSinks.remove(id) else pageSinks[id] = sink
    }

    fun postToPage(id: String, json: String) {
        Extensions.main.post { pageSinks[id]?.invoke(json) }
    }

    fun pageMessage(id: String, data: String) {
        if (data.length > 64 * 1024 || Extensions.guard.suspended) return
        val rt = Extensions.runtimes[id] ?: return
        val json = runCatching { Json.parseToJsonElement(data).toString() }.getOrElse { JsonPrimitive(data).toString() }
        Extensions.scope.launch {
            callHook(id, rt, Hook.MESSAGE, json, BLOCKS_MS) { it }?.let { reply ->
                Extensions.main.post { pageSinks[id]?.invoke(reply) }
            }
        }
    }

    fun hasPage(id: String): Boolean = Extensions.runtimes[id]?.provides(Hook.PAGE) == true

    // ── Downloads, artwork, lyrics & romanization ──

    suspend fun <T : Any> download(
        track: TrackInfo,
        quality: String,
        fit: (List<DownloadFile>) -> Int,
        bestFit: Int,
        graceMs: (bestSoFar: Int) -> Long,
        preferredSourceId: String? = null,
        use: suspend (List<Extensions.DownloadOffer>) -> T?,
    ): T? {
        if (!Extensions.isReady) throw Extensions.NotAnswering("extensions not started yet")
        if (!Extensions.started.isCompleted) {
            val t0 = System.currentTimeMillis()
            val loaded = withTimeoutOrNull(START_WAIT_MS) { Extensions.started.await() } != null
            AppLog.d(
                "download: extensions not loaded yet, waited ${System.currentTimeMillis() - t0} ms" +
                    if (loaded) "" else " (still loading)",
            )
        }
        val input = DownloadQuery.toJson(track, quality)
        ExtensionsProbe.probeStale(Hook.DOWNLOAD_SOURCE)
        val answers = ConcurrentHashMap<String, Outcome>()
        var offered = false
        val askOne: suspend (Pair<String, ExtensionRuntime>) -> List<DownloadFile>? = { (id, rt) ->
            val a = ask(id, rt, Hook.DOWNLOAD_SOURCE, input, Extensions.DOWNLOAD_MS) {
                DownloadFile.parseList(it).takeIf { l -> l.isNotEmpty() }
            }
            answers[id] = a.outcome
            a.value?.also { files ->
                ExtensionsStore.log(
                    id,
                    "download files for ${track.title} ($quality, ${a.ms} ms): " +
                        files.joinToString { "${it.format}/${it.bitDepth ?: "-"}" },
                )
            }
        }
        val all = ExtensionsSourceOrder.available(Hook.DOWNLOAD_SOURCE)
        val preferred = preferredSourceId?.takeIf { it.isNotBlank() }
        // Strictly use only the pinned download source when available so a broken source
        // cannot silently re-download the wrong recording as a fallback.
        val candidates = preferred?.let { p -> all.filter { it.first == p }.takeIf { it.isNotEmpty() } } ?: all
        val taken = if (candidates.isEmpty()) {
            null
        } else {
            HookDispatch.inRounds(candidates, ask = askOne, fit = fit, bestFit = bestFit, graceMs = graceMs) { round ->
                offered = true
                use(round.map { (c, files) -> Extensions.DownloadOffer(c.first, c.second.manifest.name, files) })
            }
        }
        if (taken == null && !offered) {
            val silent = ExtensionsSourceOrder.providing(Hook.DOWNLOAD_SOURCE).map { it.first }.mapNotNull { id ->
                (cooldown.reason(id)?.let { "$id set aside: $it" }
                    ?: answers[id]?.takeIf { it.silent }?.let { "$id ${it.describe()}" })
                    ?.let { id to it }
            } + ExtensionsSourceOrder.downloadNotAsked()
            if (silent.isNotEmpty()) {
                val why = silent.joinToString("; ") { it.second }
                AppLog.d("download: ${track.title} not found, not marked unavailable: $why")
                throw Extensions.NotAnswering(
                    why,
                    silent.map { (id, _) -> ExtensionsStore.manifest(id)?.name ?: id }.distinct(),
                    silent.map { it.first }.distinct(),
                )
            }
        }
        return taken
    }

    fun downloaded(extensionId: String, title: String) {
        val name = ExtensionsStore.manifest(extensionId)?.name ?: extensionId
        ExtensionsEventWatchers.did(Area.AUDIO, extensionId, "Download of $title from $name")
    }

    suspend fun artwork(input: String): String? {
        if (!Extensions.isReady || SurfaceGuard.app.suspended) return null
        Extensions.started.await()
        for ((id, rt) in ExtensionsSourceOrder.providing(Hook.ARTWORK)) {
            callHook(id, rt, Hook.ARTWORK, input, BLOCKS_MS, Artwork::parse)?.let { return it }
        }
        return null
    }

    suspend fun lyrics(track: TrackInfo): Lyrics? {
        if (!Extensions.isReady) return null
        val input = track.toJson()
        val candidates = ExtensionsSourceOrder.available(Hook.LYRICS).filterNot { BuiltinExtensions.isLyrics(it.first) }
        return HookDispatch.bestInOrder(candidates, LyricsMerge::rank) { (id, rt) ->
            ask(id, rt, Hook.LYRICS, input, Extensions.LYRICS_MS) { LyricsResult.parse(it, rt.manifest.name) }
                .value?.let(LyricsMerge::toLyrics)
        }?.let { (c, l) ->
            ExtensionsStore.log(c.first, "lyrics for ${track.title}: ${l.lines.size} lines")
            ExtensionsEventWatchers.did(Area.LYRICS, c.first, "Lyrics of ${track.title} from ${c.second.manifest.name}")
            l
        }
    }

    suspend fun lyricsFor(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
    ): Lyrics? {
        if (!ExtensionsSourceOrder.hasLyrics()) return null
        val queueMs = 30_000L
        return withTimeout(queueMs + 2 * Extensions.LYRICS_MS + 1_000) {
            lyrics(ExtensionsEventWatchers.trackInfo(trackId, title, artist, album, durationMs, cover))
        }
    }

    fun lyricsSources(): List<Pair<String, String>> = if (!Extensions.isReady) {
        emptyList()
    } else {
        ExtensionsSourceOrder.providing(Hook.LYRICS)
            .filterNot { BuiltinExtensions.isLyrics(it.first) }
            .map { (id, rt) -> id to rt.manifest.name }
    }

    suspend fun lyricsFromExtension(
        id: String,
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
    ): Lyrics? {
        val (_, rt) = ExtensionsSourceOrder.providing(Hook.LYRICS).firstOrNull { it.first == id } ?: return null
        val input = ExtensionsEventWatchers.trackInfo(trackId, title, artist, album, durationMs, cover).toJson()
        return withTimeoutOrNull(Extensions.LYRICS_MS + 1_000) {
            ask(id, rt, Hook.LYRICS, input, Extensions.LYRICS_MS) { LyricsResult.parse(it, rt.manifest.name) }
                .value?.let(LyricsMerge::toLyrics)
        }
    }

    suspend fun romanize(track: TrackInfo, language: String?, lines: Map<Int, String>): Map<Int, String> {
        if (!Extensions.isReady || lines.isEmpty()) return emptyMap()
        val found = LinkedHashMap<Int, String>()
        for ((id, rt) in ExtensionsSourceOrder.available(Hook.LYRICS_ROMANIZE)) {
            val missing = lines.filterKeys { it !in found }
            if (missing.isEmpty()) break
            val got = withTimeoutOrNull(Extensions.ROMANIZE_MS + 1_000) {
                ask(id, rt, Hook.LYRICS_ROMANIZE, Romanize.request(track, language, missing), Extensions.ROMANIZE_MS) { raw ->
                    Romanize.parse(raw).filterKeys { it in missing }.ifEmpty { null }
                }.value
            } ?: continue
            found.putAll(got)
            ExtensionsStore.log(id, "romanized ${got.size} of ${missing.size} lines of ${track.title}")
            ExtensionsEventWatchers.did(Area.LYRICS, id, "Romanized ${got.size} lines of ${track.title}")
        }
        return found
    }

    suspend fun romanizeFor(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
        language: String?,
        lines: Map<Int, String>,
    ): Map<Int, String> = if (!ExtensionsSourceOrder.hasRomanizer()) {
        emptyMap()
    } else {
        romanize(ExtensionsEventWatchers.trackInfo(trackId, title, artist, album, durationMs, cover), language, lines)
    }

    // ── Built-in & CLI invocation ──

    suspend fun <T : Any> callBuiltinHook(
        id: String,
        action: Action,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
    ): T? {
        if (!Extensions.isReady || withTimeoutOrNull(START_WAIT_MS) { Extensions.builtinsStarted.await() } == null) return null
        val rt = Extensions.runtimes[id]?.takeIf {
            Extensions._registry.value.find(id)?.let { e -> e.enabled && action.key in e.granted } == true && it.provides(hook)
        } ?: return null
        return ask(id, rt, hook, input, timeoutMs, parse).value
    }

    suspend fun callCliHook(id: String, hook: Hook, input: String, timeoutMs: Long = Extensions.DOWNLOAD_MS): String? {
        if (!Extensions.runtimes.containsKey(id) && Extensions._registry.value.find(id)?.enabled == true) {
            withTimeoutOrNull(START_WAIT_MS) { Extensions.started.await() }
        }
        val rt = Extensions.runtimes[id] ?: throw ExtensionException("$id is not running")
        if (!rt.provides(hook)) throw ExtensionException("$id does not provide ${hook.key}")
        return runInterruptible(Dispatchers.IO) { rt.call(hook, input, timeoutMs) }
    }

    // ── Core call execution & outcome accounting ──

    private suspend fun <T : Any> callHook(
        id: String,
        rt: ExtensionRuntime,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
    ): T? = ask(id, rt, hook, input, timeoutMs, parse).value

    internal suspend fun <T : Any> ask(
        id: String,
        rt: ExtensionRuntime,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
    ): Answer<T> {
        val t0 = System.currentTimeMillis()
        val (value, outcome) = runInterruptible(Dispatchers.IO) { callNow(id, rt, hook, input, timeoutMs, parse) }
        val ms = System.currentTimeMillis() - t0
        if (hook in Outcome.HOOKS) noted(id, hook, outcome, ms)
        return Answer(value, outcome, ms)
    }

    fun <T : Any> callNow(
        id: String,
        rt: ExtensionRuntime,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
    ): Pair<T?, Outcome> {
        ExtensionsProbe.busy.merge(id, 1, Int::plus)
        try {
            val raw = rt.call(hook, input, timeoutMs)
            raw?.let { Outcome.parse(hook, it) }?.let { stated ->
                ExtensionsLifecycle.succeeded(id)
                return null to stated
            }
            val out = try {
                raw?.let(parse)
            } catch (e: ExtensionException) {
                ExtensionsStore.log(id, "failed: ${e.message}")
                throw e
            }
            ExtensionsLifecycle.succeeded(id)
            return out to (if (out != null) Outcome.Found else Outcome.NotFound)
        } catch (e: ExtensionBusy) {
            ExtensionsStore.log(id, "${hook.key} skipped: ${e.message}")
            return null to Outcome.of(e)
        } catch (e: ExtensionFault) {
            if (!rt.closed) ExtensionsLifecycle.disable(id, e.message ?: "crashed the sandbox")
            return null to Outcome.Bug(e.message)
        } catch (e: ExtensionException) {
            val o = Outcome.of(e)
            if (!rt.closed) {
                if (o.counts) ExtensionsLifecycle.failed(id, e.message ?: "failed")
                else ExtensionsStore.log(id, "${hook.key}: ${o.key}, not counted as a failure")
            }
            return null to o
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            ExtensionsLifecycle.disable(id, e.toString())
            return null to Outcome.Bug(e.toString())
        } finally {
            ExtensionsProbe.busy.computeIfPresent(id) { _, n -> (n - 1).takeIf { it > 0 } }
        }
    }

    fun noted(id: String, hook: Hook, o: Outcome, ms: Long) {
        ExtensionsStore.log(id, "${hook.key}: ${o.describe()} ($ms ms)")
        cooldown.note(id, o)?.let { ExtensionsStore.log(id, "set aside for ${it / 1000} s (${o.key}): not asked meanwhile") }
        when (o) {
            is Outcome.SignIn -> signInNeeded(id, o.detail)
            Outcome.Found -> if (id in Extensions._signIns.value) dismissSignIn(id)
            else -> Unit
        }
    }

    private fun signInNeeded(id: String, detail: String?) {
        val first = id !in Extensions._signIns.value
        Extensions._signIns.value = Extensions._signIns.value + (id to detail.orEmpty())
        if (!first) return
        val name = Extensions._registry.value.find(id)?.name ?: id
        Extensions.main.post {
            Toast.makeText(
                Extensions.ctx,
                Extensions.ctx.getString(R.string.extension_sign_in_needed, name),
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
