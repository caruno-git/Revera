// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Speculative lookahead resolution and player preloading for the next track in the state machine.
 * The media resolution job runs outside the engine state mutex so user commands never wait on
 * speculative fetches; only the final player preparation acquires the mutex.
 */
internal class NativeEngineLookahead(
    private val scope: CoroutineScope,
    private val lock: Mutex,
    private val resolver: Resolver,
    private val licences: Licences,
    private val player: DrmPlayer,
    private val emit: (EngineEvent) -> Unit,
) {
    private class Pending(val fileId: String, val media: Deferred<PlayableMedia?>) {
        var prepare: Job? = null
    }

    private var lookahead: Pending? = null

    // The media job never takes the state lock. Its optional player preparation does, and must
    // not be awaited by a confirmed load; cancel that part when the server picks a track.
    fun take(fileId: String? = null): Deferred<PlayableMedia?>? {
        val pending = lookahead ?: return null
        lookahead = null
        pending.prepare?.cancel()
        if (pending.fileId == fileId) return pending.media
        pending.media.cancel()
        return null
    }

    fun schedule(
        track: SmTrack,
        formatFilter: Long,
        lowestQuality: Boolean,
        isStillCurrent: () -> Boolean,
    ) {
        val file = Resolver.chooseFile(track, formatFilter, lowestQuality) ?: return
        val cached = resolver.cached(file.fileId)
        val pending = Pending(file.fileId, scope.async {
            try {
                cached ?: resolver.fetch(track, file)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                emit(EngineEvent.Failure("preload: ${e.message}"))
                null
            }
        })
        lookahead = pending
        pending.prepare = scope.launch {
            val media = pending.media.await() ?: return@launch
            lock.withLock {
                if (lookahead !== pending || !isStillCurrent()) return@withLock
                resolver.remember(media)
                try {
                    player.preload(media, licences.channel())
                    emit(EngineEvent.Preloaded(track.metadata.uri))
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    emit(EngineEvent.Failure("preload: ${e.message}"))
                }
            }
        }
    }
}
