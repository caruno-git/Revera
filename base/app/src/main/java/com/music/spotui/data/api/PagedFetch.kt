/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.api

import app.myspoti.api.Page
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * The pages of a list whose size the first page told: the rest asked [parallel] at a time and
 * kept in order. A 3,000-song Liked Songs was 60 requests one after the other (15 to 20 s); four
 * at a time it is 15 rounds. [onBatch] gets the whole list so far after the first page and after
 * each round (not after each page: a screen redrawn 60 times for one list). The end is the pages'
 * [Page.nextOffset], counted in Spotify's rows: a page keeps fewer items when rows of an unknown
 * kind are dropped, and counting items stopped a 344-row library after its first page (reported).
 */
internal object PagedFetch {
    /**
     * [fetch], again after each of [pauses] while it fails. One request lost (a moment without
     * signal) cut a list short at that page, as if the songs after it were gone.
     */
    suspend fun <T> retried(pauses: List<Long> = listOf(500L, 2_000L), fetch: suspend () -> T): Result<T> {
        var result = runCatching { fetch() }
        for (pause in pauses) {
            if (result.isSuccess) break
            delay(pause) // Also ends here when the list is no longer asked for.
            result = runCatching { fetch() }
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    suspend fun <T> inOrder(
        first: Page<T>,
        total: Int,
        pageSize: Int,
        parallel: Int = 4,
        fetch: suspend (offset: Int) -> Page<T>,
        onBatch: suspend (List<T>) -> Unit = {},
    ): List<T> = coroutineScope {
        val out = ArrayList<T>(maxOf(total, first.items.size)).apply { addAll(first.items) }
        onBatch(out.toList())
        // No next page: the first was the whole list, whatever the total said.
        val next = first.nextOffset ?: return@coroutineScope out
        val offsets = (next until total step pageSize).toList()
        for (round in offsets.chunked(parallel.coerceAtLeast(1))) {
            val pages = round.map { o -> async { fetch(o) } }.awaitAll()
            pages.forEach { out += it.items }
            onBatch(out.toList())
            // A page without a next one: the list ended sooner than its total (songs removed meanwhile).
            if (pages.any { it.nextOffset == null }) break
        }
        out
    }
}
