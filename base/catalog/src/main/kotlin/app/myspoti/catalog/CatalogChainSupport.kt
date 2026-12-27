/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog

import app.myspoti.api.Page
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CancellationException

/** Runs [block], returning a failure for [Exception] while always propagating [CancellationException]. */
internal inline fun <T> catchNonCancel(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/**
 * Per-provider circuit breaker for [ProviderChain]: tracks consecutive [IOException]s and rests
 * failing providers for [restMs] before trying them again.
 */
internal class CatalogProviderHealth(
    private val providers: List<MetadataProvider>,
    private val restMs: Long,
    private val failuresToRest: Int,
    private val now: () -> Long,
) {
    private class State {
        var failures = 0
        @Volatile var restUntil = 0L
    }

    private val states = providers.associate { it.id to State() }

    fun isResting(providerId: String): Boolean {
        val state = states[providerId] ?: return false
        return now() < state.restUntil
    }

    fun available(): List<MetadataProvider> =
        providers.filter { p -> now() >= states.getValue(p.id).restUntil }.ifEmpty { providers }

    suspend fun <T> guarded(provider: MetadataProvider, call: suspend () -> T): T {
        val state = states.getValue(provider.id)
        try {
            val result = call()
            synchronized(state) {
                state.failures = 0
                state.restUntil = 0L
            }
            return result
        } catch (e: IOException) {
            synchronized(state) {
                state.failures++
                if (state.failures >= failuresToRest) {
                    state.restUntil = now() + restMs
                }
            }
            throw e
        }
    }
}

/** Deduplication, query normalization, and match scoring helpers shared across [ProviderChain]. */
internal object CatalogChainMerger {
    fun <T, K> mergedByKey(pages: List<Page<T>>, offset: Int, limit: Int, key: (T) -> K): Page<T> {
        val out = ArrayList<T>()
        val seen = HashSet<K>()
        for (page in pages) {
            for (item in page.items) {
                if (seen.add(key(item))) out += item
            }
        }
        val total = pages.maxOfOrNull { it.total } ?: 0
        val nextOffset = if (pages.any { it.nextOffset != null }) offset + limit else null
        return Page(out.take(limit), offset, maxOf(total, out.size), nextOffset)
    }

    fun mergedHits(pages: List<Page<Hit>>, offset: Int, limit: Int): Page<Hit> {
        val out = ArrayList<Hit>()
        val seenIsrcs = HashSet<String>()
        val withoutIsrc = ArrayList<Hit>()
        for (page in pages) {
            for (item in page.items) {
                val code = Match.isrc(item.isrc)
                if (code != null) {
                    if (code in seenIsrcs) continue
                    if (withoutIsrc.any { Match.same(it, item) }) continue
                    seenIsrcs.add(code)
                    out += item
                } else {
                    if (out.any { Match.same(it, item) }) continue
                    withoutIsrc += item
                    out += item
                }
            }
        }
        val total = pages.maxOfOrNull { it.total } ?: 0
        val nextOffset = if (pages.any { it.nextOffset != null }) offset + limit else null
        return Page(out.take(limit), offset, maxOf(total, out.size), nextOffset)
    }

    /** First as written, then without what is in brackets, for services that search on every word. */
    fun titleQueries(title: String): List<String> = listOf(title, Match.stripped(title)).distinct()

    fun closestTo(hits: List<Hit>, durationMs: Long): Hit? =
        if (durationMs <= 0L) {
            hits.firstOrNull()
        } else {
            hits.minByOrNull {
                if (it.track.durationMs > 0L) abs(it.track.durationMs - durationMs) else Long.MAX_VALUE
            }
        }

    fun bestHit(candidates: Iterable<Hit>, title: String, artist: String, durationMs: Long): Hit? {
        var bestHit: Hit? = null
        var bestScore = Match.SURE
        for (hit in candidates) {
            val score = Match.score(title, artist, durationMs, hit.track)
            if (score >= bestScore && (bestHit == null || score > bestScore)) {
                bestScore = score
                bestHit = hit
            }
        }
        return bestHit
    }
}
