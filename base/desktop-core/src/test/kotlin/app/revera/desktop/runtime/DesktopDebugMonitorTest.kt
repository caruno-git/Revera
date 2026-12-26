/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopDebugCacheState
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class DesktopDebugMonitorTest {

    @Test
    fun disabledMonitorRecordsNothingWithZeroOverhead() {
        val monitor = DesktopDebugMonitorImpl(initialEnabled = false)
        val id = monitor.beginEvent(DesktopDebugEventKind.HTTP, "ext-a", "GET api.example.com/v1")
        assertEquals(DesktopDebugMonitorImpl.DISABLED_ID, id)
        monitor.finishEvent(id, DesktopDebugEventStatus.OK, durationMs = 42L)
        monitor.recordEvent(DesktopDebugEventKind.ADBLOCK, DesktopDebugEventStatus.OK, "DirectHttp", "Blocked ad")
        monitor.updateCacheItem("t1", "Song", "Artist", "prefetch", DesktopDebugCacheState.CACHING)

        assertFalse(monitor.enabled.value)
        assertTrue(monitor.events.value.isEmpty())
        assertTrue(monitor.activeCaching.value.isEmpty())
    }

    @Test
    fun recordsInFlightRequestCompletionWithMillisecondTimerAndCacheTransitions(@TempDir tempDir: File) {
        val now = AtomicLong(1_700_000_000_000L)
        val monitor = DesktopDebugMonitorImpl(
            initialEnabled = true,
            clockMs = { now.get() },
            maxEvents = 4,
            maxCacheItems = 2,
        )

        val reqId = monitor.beginEvent(
            kind = DesktopDebugEventKind.HTTP,
            source = "yt-ext",
            summary = "GET music.example.com/stream",
        )
        assertTrue(reqId > 0L)
        assertEquals(1, monitor.events.value.size)
        assertEquals(DesktopDebugEventStatus.PENDING, monitor.events.value.first().status)

        now.addAndGet(137L)
        monitor.finishEvent(
            id = reqId,
            status = DesktopDebugEventStatus.OK,
            detail = "HTTP 200",
            durationMs = 137L,
            bytes = 24_576L,
        )
        val done = monitor.events.value.first()
        assertEquals(DesktopDebugEventStatus.OK, done.status)
        assertEquals(137L, done.durationMs)
        assertEquals(24_576L, done.bytes)
        assertEquals("HTTP 200", done.detail)

        // Track caching transitions: RESOLVING -> CACHING -> CACHED.
        monitor.updateCacheItem("tr-1", "Track One", "Artist A", "prefetch", DesktopDebugCacheState.RESOLVING)
        now.addAndGet(50L)
        monitor.updateCacheItem("tr-1", "Track One", "Artist A", "yt-ext", DesktopDebugCacheState.CACHING)
        now.addAndGet(260L)
        monitor.updateCacheItem(
            trackId = "tr-1",
            title = "Track One",
            artist = "Artist A",
            source = "yt-ext",
            state = DesktopDebugCacheState.CACHED,
            bytes = 4_200_000L,
            note = "ready",
        )
        val cached = monitor.activeCaching.value.single()
        assertEquals(DesktopDebugCacheState.CACHED, cached.state)
        assertEquals(310L, cached.durationMs)
        assertEquals(4_200_000L, cached.bytes)

        // Ring buffer caps events at maxEvents = 4.
        repeat(6) { idx ->
            now.addAndGet(10L)
            monitor.recordEvent(
                kind = DesktopDebugEventKind.HOOK,
                status = DesktopDebugEventStatus.OK,
                source = "ext-$idx",
                summary = "hook-$idx",
                durationMs = 15L + idx,
            )
        }
        assertEquals(4, monitor.events.value.size)
        assertEquals("hook-2", monitor.events.value.first().summary)
        assertEquals("hook-5", monitor.events.value.last().summary)

        // Export text contains cache and request entries.
        val outFile = monitor.exportText(File(tempDir, "debug-export.txt"))
        val exported = outFile.readText(Charsets.UTF_8)
        assertTrue(exported.contains("Track One"))
        assertTrue(exported.contains("310ms"))
        assertTrue(exported.contains("hook-5"))

        monitor.clear()
        assertTrue(monitor.events.value.isEmpty())
        assertTrue(monitor.activeCaching.value.isEmpty())
    }

    @Test
    fun sanitizeUrlStripsQuerySecretsAndKeepsHostAndPath() {
        assertEquals(
            "api.example.com/v1/stream",
            DesktopDebugMonitorImpl.sanitizeUrl("https://api.example.com/v1/stream?token=secret123&sig=abc"),
        )
        assertEquals(
            "open.spotify.com/",
            DesktopDebugMonitorImpl.sanitizeUrl("https://open.spotify.com?sp_dc=secret"),
        )
    }
}
