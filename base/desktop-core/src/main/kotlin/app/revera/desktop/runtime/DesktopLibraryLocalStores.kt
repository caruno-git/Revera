/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Uri
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLocalPlayRecord
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe bounded LRU TTL cache with single-flight async deduplication.
 */
internal class TimedLruFlightCache<V : Any>(
    private val maxEntries: Int,
    private val ttlMs: Long,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private data class Entry<V>(val value: V, val expiresAtMs: Long)

    private val lock = Any()
    private val generation = AtomicLong(0L)
    private val lru = object : LinkedHashMap<String, Entry<V>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<V>>): Boolean = size > maxEntries
    }
    private val inFlight = ConcurrentHashMap<String, Deferred<V>>()

    fun peek(key: String): V? {
        val now = clockMs()
        synchronized(lock) {
            val entry = lru[key] ?: return null
            if (now < entry.expiresAtMs) return entry.value
            lru.remove(key)
            return null
        }
    }

    fun put(key: String, value: V) {
        val expiresAt = clockMs() + ttlMs
        synchronized(lock) {
            generation.incrementAndGet()
            lru[key] = Entry(value, expiresAt)
        }
        inFlight.remove(key)
    }

    fun invalidate(key: String) {
        synchronized(lock) {
            generation.incrementAndGet()
            lru.remove(key)
        }
        inFlight.remove(key)
    }

    fun clear() {
        synchronized(lock) {
            generation.incrementAndGet()
            lru.clear()
        }
        inFlight.clear()
    }

    suspend fun getOrLoad(key: String, shouldCache: (V) -> Boolean = { true }, loader: suspend () -> V): V =
        getOrLoadWithPolicy(key) {
            val loaded = loader()
            loaded to shouldCache(loaded)
        }

    suspend fun getOrLoadWithPolicy(key: String, loader: suspend () -> Pair<V, Boolean>): V {
        peek(key)?.let { return it }
        var isOwner = false
        val deferred = inFlight.computeIfAbsent(key) {
            isOwner = true
            val genAtStart = generation.get()
            scope.async(start = CoroutineStart.LAZY) {
                peek(key)?.let { return@async it }
                val (loaded, cacheable) = loader()
                if (cacheable) {
                    val expiresAt = clockMs() + ttlMs
                    synchronized(lock) {
                        if (generation.get() == genAtStart) {
                            lru[key] = Entry(loaded, expiresAt)
                        }
                    }
                }
                loaded
            }
        }
        if (isOwner) deferred.invokeOnCompletion { inFlight.remove(key, deferred) }
        deferred.start()
        val loaded = deferred.await()
        return peek(key) ?: loaded
    }
}

internal class DesktopLocalPlayHistoryStore(
    private val file: File,
    private val json: Json,
    private val logger: DesktopLogger,
) {
    private val lock = Any()
    private val persistMutex = Mutex()
    private val records = loadFromDisk().toMutableList()

    fun snapshot(): List<DesktopLocalPlayRecord> = synchronized(lock) { records.toList() }

    suspend fun record(track: DesktopAudioTrack, nowMs: Long = System.currentTimeMillis()): List<DesktopLocalPlayRecord> {
        val entry = DesktopLocalPlayRecord(
            trackId = track.id,
            uri = track.uri,
            title = track.title,
            artist = track.artist,
            album = track.album,
            coverUrl = track.coverUrl,
            durationMs = track.durationMs.coerceAtLeast(0L),
            playedAtMs = nowMs,
        )
        val updated = synchronized(lock) {
            records.add(0, entry)
            while (records.size > MAX_RECORDS) records.removeAt(records.lastIndex)
            records.toList()
        }
        persistMutex.withLock {
            val latest = snapshot()
            withContext(Dispatchers.IO) {
                try {
                    AtomicFileStore.writeTextAtomically(file, json.encodeToString(latest))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "Failed to persist play history: ${e.message}", e)
                }
            }
        }
        return updated
    }

    private fun loadFromDisk(): List<DesktopLocalPlayRecord> {
        val raw = runCatching { AtomicFileStore.readTextOrNull(file) }.getOrNull() ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<DesktopLocalPlayRecord>>(raw)
                .sortedByDescending { it.playedAtMs }
                .take(MAX_RECORDS)
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val TAG = "PlayHistoryStore"
        const val MAX_RECORDS = 2000
    }
}

internal class DesktopLocalLikesStore(
    private val file: File,
    private val json: Json,
    private val logger: DesktopLogger,
) {
    @Serializable
    private data class StoredLikedTrack(
        val id: String,
        val uri: String,
        val title: String,
        val artist: String,
        val album: String = "",
        val durationMs: Long = 0L,
        val coverUrl: String? = null,
        val localPath: String? = null,
    )

    private val lock = Any()
    private val persistMutex = Mutex()
    private val items = loadFromDisk().toMutableMap()

    fun isLiked(uri: Uri): Boolean = synchronized(lock) { items.containsKey(uri) }

    fun snapshot(): List<DesktopAudioTrack> = synchronized(lock) {
        items.values.map { s ->
            DesktopAudioTrack(
                id = s.id,
                uri = s.uri,
                title = s.title,
                artist = s.artist,
                album = s.album,
                durationMs = s.durationMs,
                coverUrl = s.coverUrl,
                source = if (s.localPath != null) DesktopTrackSource.LOCAL_FILE else DesktopTrackSource.EXTENSION,
                localPath = s.localPath,
            )
        }
    }

    suspend fun toggle(track: DesktopAudioTrack): Pair<Boolean, List<DesktopAudioTrack>> {
        val likedNow = synchronized(lock) {
            if (items.containsKey(track.uri)) {
                items.remove(track.uri)
                false
            } else {
                items[track.uri] = StoredLikedTrack(
                    track.id,
                    track.uri,
                    track.title,
                    track.artist,
                    track.album,
                    track.durationMs,
                    track.coverUrl,
                    track.localPath,
                )
                true
            }
        }
        persistMutex.withLock {
            val persisted = synchronized(lock) { items.values.toList() }
            withContext(Dispatchers.IO) {
                try {
                    AtomicFileStore.writeTextAtomically(file, json.encodeToString(persisted))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("LocalLikesStore", "Failed to persist local likes: ${e.message}", e)
                }
            }
        }
        return likedNow to snapshot()
    }

    private fun loadFromDisk(): Map<String, StoredLikedTrack> {
        val raw = runCatching { AtomicFileStore.readTextOrNull(file) }.getOrNull() ?: return emptyMap()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<List<StoredLikedTrack>>(raw).associateBy { it.uri }
        }.getOrDefault(emptyMap())
    }
}
