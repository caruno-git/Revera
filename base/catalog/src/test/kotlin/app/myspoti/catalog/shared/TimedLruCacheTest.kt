/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TimedLruCacheTest {

    @Test
    fun expiresEntriesByTtlAndEvictsLeastRecentlyUsed() {
        var now = 1_000L
        val cache = TimedLruCache<String>(maxEntries = 2, clockMs = { now })

        cache.put("a", "alpha", ttlMs = 500L)
        cache.put("b", "beta", ttlMs = 500L)
        // Accessing "a" makes "b" the least recently used entry.
        assertEquals("alpha", cache.get("a"))

        cache.put("c", "gamma", ttlMs = 500L)
        assertNull(cache.get("b"))
        assertEquals("alpha", cache.get("a"))
        assertEquals("gamma", cache.get("c"))

        // Advancing past TTL expires entries lazily on get.
        now += 500L
        assertEquals("alpha", cache.peekUnchecked("a"))
        assertNull(cache.get("a"))
        assertNull(cache.peekUnchecked("a"))
    }

    @Test
    fun supportsNonExpiringEntriesPrefixRemovalAndClear() {
        var now = 5_000L
        val cache = TimedLruCache<Int>(maxEntries = 4, clockMs = { now })
        cache.putUntil("forever", 42, Long.MAX_VALUE)
        cache.put("track:1:flac", 1, ttlMs = 1_000L)
        cache.put("track:1:mp3", 2, ttlMs = 1_000L)
        cache.put("track:2:flac", 3, ttlMs = 1_000L)

        now = Long.MAX_VALUE - 10L
        assertEquals(42, cache.get("forever"))

        cache.removeIfKey { it.startsWith("track:1:") }
        assertNull(cache.peekUnchecked("track:1:flac"))
        assertNull(cache.peekUnchecked("track:1:mp3"))
        assertEquals(3, cache.peekUnchecked("track:2:flac"))

        cache.clear()
        assertEquals(0, cache.size())
    }

    @Test
    fun rejectsNonPositiveCapacity() {
        assertThrows(IllegalArgumentException::class.java) {
            TimedLruCache<String>(maxEntries = 0)
        }
    }
}
