/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.extensions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Result of a single synchronous sandbox hook call paired with its classified [Outcome]. */
data class HookCallResult<T>(
    val value: T?,
    val outcome: Outcome,
)

/** Counts consecutive extension script faults per extension id; returns true once [limit] is reached. */
class ConsecutiveFailureCounter(private val limit: Int = 3) {
    private val counts = HashMap<String, Int>()

    @Synchronized
    fun recordFailure(extensionId: String): Boolean {
        val next = (counts[extensionId] ?: 0) + 1
        counts[extensionId] = next
        return next >= limit
    }

    @Synchronized
    fun recordSuccess(extensionId: String) {
        counts.remove(extensionId)
    }

    @Synchronized
    fun reset(extensionId: String) {
        counts.remove(extensionId)
    }
}

/**
 * Shared pure-JVM hook ordering, candidate filtering, concurrent dispatch with grace timeouts,
 * synchronous sandbox outcome classification, and lyrics rank utilities used by Android `:app`
 * and `:desktop-core`.
 */
object SharedHookSupport {

    /** Orders [items] according to [preferredOrder], preserving original order for unlisted ids. */
    fun <T> orderByPreference(
        items: List<T>,
        preferredOrder: List<String>,
        idOf: (T) -> String,
    ): List<T> {
        if (preferredOrder.isEmpty() || items.size <= 1) return items
        val rankById = HashMap<String, Int>(preferredOrder.size)
        preferredOrder.forEachIndexed { index, id -> rankById.putIfAbsent(id, index) }
        return items.sortedBy { rankById[idOf(it)] ?: Int.MAX_VALUE }
    }

    /** Filters out inactive and cooling-down candidates while optionally reporting skip reasons. */
    fun <T> filterAvailable(
        candidates: List<T>,
        idOf: (T) -> String,
        isInactive: (String) -> Boolean = { false },
        cooldownReason: (String) -> String? = { null },
        onSkipped: (id: String, reason: String) -> Unit = { _, _ -> },
    ): List<T> = candidates.filter { item ->
        val id = idOf(item)
        if (isInactive(id)) {
            onSkipped(id, "inactive")
            return@filter false
        }
        val why = cooldownReason(id)
        if (why != null) {
            onSkipped(id, why)
            return@filter false
        }
        true
    }

    /**
     * Asks every candidate concurrently and returns the first non-null answer in [candidates]' order,
     * cancelling slower candidates behind it. Non-cancellation failures are treated as null.
     */
    suspend fun <C, R : Any> firstInOrder(
        candidates: List<C>,
        ask: suspend (C) -> R?,
    ): Pair<C, R>? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val asked = candidates.map { candidate -> candidate to async { answer { ask(candidate) } } }
        for ((candidate, job) in asked) {
            val result = job.await() ?: continue
            asked.forEach { it.second.cancel() }
            return@coroutineScope candidate to result
        }
        null
    }

    /**
     * Asks every candidate concurrently and returns the first non-null answer in [candidates]' order,
     * waiting at most [graceMs] for higher-priority candidates once any lower-priority candidate answers.
     */
    suspend fun <C, R : Any> firstInOrderWithin(
        candidates: List<C>,
        graceMs: Long,
        ask: suspend (C) -> R?,
    ): Pair<C, R>? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val completed = Channel<Pair<Int, R?>>(capacity = candidates.size)
        val jobs = candidates.mapIndexed { index, candidate ->
            launch {
                var value: R? = null
                try {
                    value = answer { ask(candidate) }
                } finally {
                    completed.trySend(index to value)
                }
            }
        }
        val done = BooleanArray(candidates.size)
        val results = MutableList<R?>(candidates.size) { null }
        var remaining = candidates.size

        suspend fun awaitOne() {
            val (index, value) = completed.receive()
            done[index] = true
            results[index] = value
            remaining--
        }

        fun best(): Int? = results.indices.firstOrNull { results[it] != null }
        fun settled(): Boolean = best()?.let { b -> (0 until b).all { done[it] } } == true

        try {
            while (best() == null && remaining > 0) awaitOne()
            if (best() == null) return@coroutineScope null
            if (!settled()) {
                withTimeoutOrNull(graceMs) {
                    while (!settled() && remaining > 0) awaitOne()
                }
            }
            val bestIndex = best() ?: return@coroutineScope null
            val answerValue = results[bestIndex] ?: return@coroutineScope null
            candidates[bestIndex] to answerValue
        } finally {
            jobs.forEach { it.cancel() }
            completed.close()
        }
    }

    /** Waits for all candidates concurrently and returns the highest-[rank] answer (ties to earlier candidate). */
    suspend fun <C, R : Any> bestInOrder(
        candidates: List<C>,
        rank: (R) -> Int,
        ask: suspend (C) -> R?,
    ): Pair<C, R>? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val asked = candidates.map { candidate -> candidate to async { answer { ask(candidate) } } }
        var best: Pair<C, R>? = null
        for ((candidate, job) in asked) {
            val result = job.await() ?: continue
            if (best == null || rank(result) > rank(best.second)) {
                best = candidate to result
            }
        }
        best
    }

    /**
     * Asks all candidates concurrently and delivers answers to [use] in ranked rounds until [use]
     * returns non-null. Each round waits up to [graceMs] for better fits unless a [bestFit] answer
     * has arrived and every candidate ahead of it has already finished.
     */
    suspend fun <C, R : Any, T : Any> inRounds(
        candidates: List<C>,
        ask: suspend (C) -> R?,
        fit: (R) -> Int,
        bestFit: Int,
        graceMs: (bestSoFar: Int) -> Long,
        use: suspend (List<Pair<C, R>>) -> T?,
    ): T? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val completed = Channel<Pair<Int, R?>>(capacity = candidates.size)
        val jobs = candidates.mapIndexed { index, candidate ->
            launch {
                var value: R? = null
                try {
                    value = answer { ask(candidate) }
                } finally {
                    completed.trySend(index to value)
                }
            }
        }
        val done = BooleanArray(candidates.size)
        val results = MutableList<R?>(candidates.size) { null }
        val tried = BooleanArray(candidates.size)
        var remaining = candidates.size

        suspend fun awaitOne() {
            val (index, value) = completed.receive()
            done[index] = true
            results[index] = value
            remaining--
        }

        fun fresh(): List<Int> = results.indices
            .filter { !tried[it] && results[it] != null }
            .sortedWith(compareByDescending<Int> { results[it]?.let(fit) ?: Int.MIN_VALUE }.thenBy { it })

        fun ready(): Boolean {
            val best = fresh().firstOrNull() ?: return false
            val bestValue = results[best] ?: return false
            return fit(bestValue) >= bestFit && (0 until best).all { done[it] }
        }

        try {
            var taken: T? = null
            while (taken == null) {
                while (fresh().isEmpty() && remaining > 0) awaitOne()
                val first = fresh().firstOrNull() ?: break
                val firstValue = results[first] ?: break
                withTimeoutOrNull(graceMs(fit(firstValue))) {
                    while (remaining > 0 && !ready()) awaitOne()
                }
                val round = fresh().onEach { tried[it] = true }
                taken = use(round.mapNotNull { i -> results[i]?.let { candidates[i] to it } })
            }
            taken
        } finally {
            jobs.forEach { it.cancel() }
            completed.close()
        }
    }

    /** Quality tier for lyrics merging: word-synced (3) > line-synced (2) > plain text (1). */
    fun lyricsLevel(synced: Boolean, wordSynced: Boolean): Int = when {
        synced && wordSynced -> 3
        synced -> 2
        else -> 1
    }

    /** Combined lyrics quality rank breaking level ties by backing vocals (+2) then duet voices (+1). */
    fun lyricsRank(
        synced: Boolean,
        wordSynced: Boolean,
        hasBackingVocals: Boolean,
        hasDuet: Boolean,
    ): Int = lyricsLevel(synced, wordSynced) * 4 + (if (hasBackingVocals) 2 else 0) + (if (hasDuet) 1 else 0)

    /**
     * Executes [hook] synchronously on [runtime], parses stated [Outcome] payloads and hook output,
     * and classifies sandbox exceptions into a [HookCallResult].
     */
    fun <T : Any> invokeSynchronously(
        runtime: ExtensionRuntime,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
        rethrowInterrupted: Boolean = false,
        onSuccess: () -> Unit = {},
        onInvalidOutput: (ExtensionException) -> Unit = {},
        onBusy: (ExtensionBusy) -> Unit = {},
        onFault: (ExtensionFault) -> Unit = {},
        onExtensionError: (ExtensionException, Outcome) -> Unit = { _, _ -> },
    ): HookCallResult<T> = try {
        val raw = runtime.call(hook, input, timeoutMs)
        val stated = raw?.let { Outcome.parse(hook, it) }
        if (stated != null) {
            onSuccess()
            HookCallResult(null, stated)
        } else {
            val parsed = try {
                raw?.let(parse)
            } catch (e: ExtensionException) {
                onInvalidOutput(e)
                throw e
            }
            onSuccess()
            HookCallResult(parsed, if (parsed != null) Outcome.Found else Outcome.NotFound)
        }
    } catch (e: ExtensionBusy) {
        onBusy(e)
        HookCallResult(null, Outcome.of(e))
    } catch (e: ExtensionFault) {
        if (!runtime.closed) {
            onFault(e)
        }
        HookCallResult(null, Outcome.Bug(e.message))
    } catch (e: ExtensionException) {
        val outcome = Outcome.of(e)
        if (!runtime.closed) {
            onExtensionError(e, outcome)
        }
        HookCallResult(null, outcome)
    } catch (e: InterruptedException) {
        if (rethrowInterrupted) throw e
        Thread.currentThread().interrupt()
        HookCallResult(null, Outcome.Network("interrupted"))
    }

    /** Extracts a compact debug summary hint (`'Title' (prefetch)`) from a JSON hook request payload. */
    fun extractInputHint(input: String): String {
        val obj = runCatching { ExtJson.parseToJsonElement(input) as? JsonObject }.getOrNull() ?: return ""
        val track = obj["track"] as? JsonObject ?: obj
        val title = (track["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val ahead = (obj["ahead"] as? JsonPrimitive)?.booleanOrNull
        val aheadSuffix = if (ahead == true) " (prefetch)" else ""
        return if (title.isNotEmpty()) " '$title'$aheadSuffix" else aheadSuffix
    }

    private suspend fun <R> answer(block: suspend () -> R?): R? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
