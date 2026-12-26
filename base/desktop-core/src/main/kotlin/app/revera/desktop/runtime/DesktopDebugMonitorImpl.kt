/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopDebugCacheItem
import app.revera.desktop.contracts.DesktopDebugCacheState
import app.revera.desktop.contracts.DesktopDebugEvent
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopDebugMonitor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-overhead live telemetry collector for extension developers:
 * tracks song prefetch/stream caching states, outgoing HTTP requests, extension hook calls,
 * ad-block hits, and exact millisecond response timers.
 *
 * When [enabled] is `false`, all recording methods short-circuit immediately with zero allocations.
 */
class DesktopDebugMonitorImpl(
    initialEnabled: Boolean = false,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxEvents: Int = MAX_BUFFERED_EVENTS,
    private val maxCacheItems: Int = MAX_CACHE_ITEMS,
) : DesktopDebugMonitor {

    private val lock = Any()
    private val nextEventId = AtomicLong(0L)
    private val eventRing = ArrayDeque<DesktopDebugEvent>(maxEvents + 1)
    private val cacheMap = LinkedHashMap<String, DesktopDebugCacheItem>(maxCacheItems + 1)

    @Volatile
    private var enabledFlag: Boolean = initialEnabled

    private val _enabled = MutableStateFlow(initialEnabled)
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _events = MutableStateFlow<List<DesktopDebugEvent>>(emptyList())
    override val events: StateFlow<List<DesktopDebugEvent>> = _events.asStateFlow()

    private val _activeCaching = MutableStateFlow<List<DesktopDebugCacheItem>>(emptyList())
    override val activeCaching: StateFlow<List<DesktopDebugCacheItem>> = _activeCaching.asStateFlow()

    fun setEnabled(on: Boolean) {
        enabledFlag = on
        _enabled.value = on
    }

    fun isEnabled(): Boolean = enabledFlag

    /** Records an in-flight request/hook/cache operation when it starts; returns event ID (or -1 if disabled). */
    fun beginEvent(
        kind: DesktopDebugEventKind,
        source: String,
        summary: String,
        detail: String = "",
    ): Long {
        if (!enabledFlag) return DISABLED_ID
        val id = nextEventId.incrementAndGet()
        val entry = DesktopDebugEvent(
            id = id,
            timestampMs = clockMs(),
            kind = kind,
            status = DesktopDebugEventStatus.PENDING,
            source = source,
            summary = summary,
            detail = detail,
        )
        synchronized(lock) {
            appendLocked(entry)
            _events.value = eventRing.toList()
        }
        return id
    }

    /** Completes an in-flight event in place with its final status, detail, and exact millisecond timer. */
    fun finishEvent(
        id: Long,
        status: DesktopDebugEventStatus,
        detail: String? = null,
        durationMs: Long? = null,
        bytes: Long? = null,
    ) {
        if (id <= 0L) return
        synchronized(lock) {
            val idx = eventRing.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val prev = eventRing[idx]
                eventRing[idx] = prev.copy(
                    status = status,
                    detail = detail ?: prev.detail,
                    durationMs = durationMs ?: (clockMs() - prev.timestampMs).coerceAtLeast(0L),
                    bytes = bytes ?: prev.bytes,
                )
                _events.value = eventRing.toList()
            }
        }
    }

    /** Records an already-completed one-shot event (e.g. cache hit or blocked ad URL). */
    fun recordEvent(
        kind: DesktopDebugEventKind,
        status: DesktopDebugEventStatus,
        source: String,
        summary: String,
        detail: String = "",
        durationMs: Long? = null,
        bytes: Long? = null,
    ) {
        if (!enabledFlag) return
        val entry = DesktopDebugEvent(
            id = nextEventId.incrementAndGet(),
            timestampMs = clockMs(),
            kind = kind,
            status = status,
            source = source,
            summary = summary,
            detail = detail,
            durationMs = durationMs,
            bytes = bytes,
        )
        synchronized(lock) {
            appendLocked(entry)
            _events.value = eventRing.toList()
        }
    }

    /** Updates the live song caching/prefetching status board. */
    fun updateCacheItem(
        trackId: String,
        title: String,
        artist: String,
        source: String,
        state: DesktopDebugCacheState,
        durationMs: Long? = null,
        bytes: Long? = null,
        note: String = "",
    ) {
        if (!enabledFlag) return
        val now = clockMs()
        synchronized(lock) {
            val prev = cacheMap.remove(trackId)
            val startedAt = if (state == DesktopDebugCacheState.RESOLVING || prev == null) now else prev.startedAtMs
            val resolvedDuration = durationMs ?: if (state != DesktopDebugCacheState.RESOLVING && state != DesktopDebugCacheState.CACHING) {
                (now - startedAt).coerceAtLeast(0L)
            } else {
                null
            }
            cacheMap[trackId] = DesktopDebugCacheItem(
                trackId = trackId,
                title = title,
                artist = artist,
                source = source,
                state = state,
                startedAtMs = startedAt,
                updatedAtMs = now,
                durationMs = resolvedDuration,
                bytes = bytes ?: prev?.bytes,
                note = note,
            )
            while (cacheMap.size > maxCacheItems) {
                val eldestKey = cacheMap.entries.firstOrNull {
                    it.value.state != DesktopDebugCacheState.RESOLVING && it.value.state != DesktopDebugCacheState.CACHING
                }?.key ?: cacheMap.keys.firstOrNull() ?: break
                cacheMap.remove(eldestKey)
            }
            _activeCaching.value = cacheMap.values.toList().asReversed()
        }
    }

    override fun clear() {
        synchronized(lock) {
            eventRing.clear()
            cacheMap.clear()
            _events.value = emptyList()
            _activeCaching.value = emptyList()
        }
    }

    override fun exportText(destination: File): File {
        val snapshotEvents: List<DesktopDebugEvent>
        val snapshotCache: List<DesktopDebugCacheItem>
        synchronized(lock) {
            snapshotEvents = eventRing.toList()
            snapshotCache = cacheMap.values.toList().asReversed()
        }
        val text = buildString {
            appendLine("# Revera Desktop Enhanced Debug Export")
            appendLine("# Exported: ${Instant.ofEpochMilli(clockMs())}")
            appendLine()
            appendLine("## Song Cache / Prefetch (${snapshotCache.size})")
            for (item in snapshotCache) {
                val dur = item.durationMs?.let { " ${it}ms" }.orEmpty()
                val size = item.bytes?.takeIf { it > 0L }?.let { " ${formatBytes(it)}" }.orEmpty()
                appendLine("[${formatTime(item.updatedAtMs)}] ${item.state} | ${item.title} - ${item.artist} (${item.source})$dur$size ${item.note}".trim())
            }
            appendLine()
            appendLine("## Requests / Hooks / Cache Events (${snapshotEvents.size})")
            for (ev in snapshotEvents) {
                val dur = ev.durationMs?.let { "${it}ms" } ?: "pending"
                val size = ev.bytes?.takeIf { it > 0L }?.let { " (${formatBytes(it)})" }.orEmpty()
                appendLine("[${formatTime(ev.timestampMs)}] [${ev.kind}/${ev.status}] [${ev.source}] ${ev.summary} | $dur$size | ${ev.detail}".trim())
            }
        }
        destination.parentFile?.mkdirs()
        destination.writeText(text, Charsets.UTF_8)
        return destination
    }

    private fun appendLocked(entry: DesktopDebugEvent) {
        eventRing.addLast(entry)
        while (eventRing.size > maxEvents) {
            eventRing.removeFirst()
        }
    }

    companion object {
        const val DISABLED_ID: Long = -1L
        const val MAX_BUFFERED_EVENTS: Int = 400
        const val MAX_CACHE_ITEMS: Int = 24
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

        fun sanitizeUrl(rawUrl: String): String = runCatching {
            val uri = URI(rawUrl)
            val host = uri.host ?: return rawUrl.substringBefore('?').take(96)
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            "$host$path".take(120)
        }.getOrElse { rawUrl.substringBefore('?').take(96) }

        fun formatTime(epochMs: Long): String = TIME_FMT.format(Instant.ofEpochMilli(epochMs))

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
