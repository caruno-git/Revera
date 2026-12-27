/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.extensions

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedHookSupportTest {

    @Test
    fun ordersAndFiltersCandidatesCleanly() {
        val ordered = SharedHookSupport.orderByPreference(
            items = listOf("a", "b", "c", "d"),
            preferredOrder = listOf("c", "a"),
            idOf = { it },
        )
        assertEquals(listOf("c", "a", "b", "d"), ordered)

        val skipped = ArrayList<Pair<String, String>>()
        val available = SharedHookSupport.filterAvailable(
            candidates = listOf("ok", "down", "cool"),
            idOf = { it },
            isInactive = { it == "down" },
            cooldownReason = { if (it == "cool") "rate-limited" else null },
            onSkipped = { id, reason -> skipped.add(id to reason) },
        )
        assertEquals(listOf("ok"), available)
        assertEquals(listOf("down" to "inactive", "cool" to "rate-limited"), skipped)
    }

    @Test
    fun consecutiveFailureCounterResetsOnSuccess() {
        val counter = ConsecutiveFailureCounter(limit = 3)
        assertFalse(counter.recordFailure("ext.a"))
        assertFalse(counter.recordFailure("ext.a"))
        counter.recordSuccess("ext.a")
        assertFalse(counter.recordFailure("ext.a"))
        assertFalse(counter.recordFailure("ext.a"))
        assertTrue(counter.recordFailure("ext.a"))
        counter.reset("ext.a")
        assertFalse(counter.recordFailure("ext.a"))
    }

    @Test
    fun ranksLyricsAndExtractsInputHints() {
        assertEquals(3, SharedHookSupport.lyricsLevel(synced = true, wordSynced = true))
        assertEquals(2, SharedHookSupport.lyricsLevel(synced = true, wordSynced = false))
        assertEquals(1, SharedHookSupport.lyricsLevel(synced = false, wordSynced = false))
        assertTrue(
            SharedHookSupport.lyricsRank(synced = true, wordSynced = false, hasBackingVocals = true, hasDuet = false) >
                SharedHookSupport.lyricsRank(synced = true, wordSynced = false, hasBackingVocals = false, hasDuet = true),
        )
        assertEquals(" 'Starlight' (prefetch)", SharedHookSupport.extractInputHint("""{"track":{"title":"Starlight"},"ahead":true}"""))
        assertEquals("", SharedHookSupport.extractInputHint("not-json"))
    }

    @Test
    fun dispatchesFirstInOrderWithinBestAndRounds() = runBlocking {
        val first = SharedHookSupport.firstInOrder(listOf("a", "b")) { c ->
            if (c == "a") null else "from-b"
        }
        assertEquals("b" to "from-b", first)

        val within = SharedHookSupport.firstInOrderWithin(listOf("slow", "fast"), graceMs = 40L) { c ->
            if (c == "slow") {
                delay(500L)
                "slow-ans"
            } else {
                "fast-ans"
            }
        }
        assertEquals("fast" to "fast-ans", within)

        val best = SharedHookSupport.bestInOrder(listOf("a", "b", "c"), rank = { it.length }) { c ->
            when (c) {
                "a" -> "ab"
                "b" -> "long"
                else -> "xyz"
            }
        }
        assertEquals("b" to "long", best)

        val roundResult = SharedHookSupport.inRounds(
            candidates = listOf("a", "b"),
            ask = { it },
            fit = { if (it == "b") 3 else 1 },
            bestFit = 3,
            graceMs = { 50L },
        ) { round -> round.first().first }
        assertEquals("b", roundResult)

        assertNull(SharedHookSupport.firstInOrder<String, String>(emptyList()) { "x" })
    }
}
