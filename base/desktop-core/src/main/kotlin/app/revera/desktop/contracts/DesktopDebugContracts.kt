/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

enum class DesktopDebugEventKind {
    CACHE,
    HTTP,
    HOOK,
    ADBLOCK,
}

enum class DesktopDebugEventStatus {
    PENDING,
    OK,
    CACHE_HIT,
    CANCELLED,
    ERROR,
}

enum class DesktopDebugCacheState {
    RESOLVING,
    CACHING,
    CACHED,
    CANCELLED,
    FAILED,
}

data class DesktopDebugEvent(
    val id: Long,
    val timestampMs: Long,
    val kind: DesktopDebugEventKind,
    val status: DesktopDebugEventStatus,
    val source: String,
    val summary: String,
    val detail: String = "",
    val durationMs: Long? = null,
    val bytes: Long? = null,
)

data class DesktopDebugCacheItem(
    val trackId: String,
    val title: String,
    val artist: String,
    val source: String,
    val state: DesktopDebugCacheState,
    val startedAtMs: Long,
    val updatedAtMs: Long,
    val durationMs: Long? = null,
    val bytes: Long? = null,
    val note: String = "",
)

interface DesktopDebugMonitor {
    val enabled: StateFlow<Boolean>
    val events: StateFlow<List<DesktopDebugEvent>>
    val activeCaching: StateFlow<List<DesktopDebugCacheItem>>

    fun clear()

    fun exportText(destination: File): File
}

object NoopDesktopDebugMonitor : DesktopDebugMonitor {
    override val enabled: StateFlow<Boolean> = MutableStateFlow(false)
    override val events: StateFlow<List<DesktopDebugEvent>> = MutableStateFlow(emptyList())
    override val activeCaching: StateFlow<List<DesktopDebugCacheItem>> = MutableStateFlow(emptyList())
    override fun clear() = Unit
    override fun exportText(destination: File): File = destination
}
