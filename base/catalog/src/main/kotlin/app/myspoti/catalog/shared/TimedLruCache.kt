/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog.shared

/**
 * Thread-safe bounded access-ordered LRU cache with per-entry TTL expiration, shared across
 * Android `:app` and `:desktop-core`.
 */
class TimedLruCache<V : Any>(
    private val maxEntries: Int,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private data class Entry<T>(
        val value: T,
        val expiresAtMs: Long,
    )

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry<V>>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<V>>): Boolean =
            size > maxEntries
    }

    /** Returns the cached value for [key] if present and unexpired, otherwise evicts expired entry and returns null. */
    fun get(key: String): V? {
        val now = clockMs()
        return synchronized(lock) {
            val hit = entries[key] ?: return@synchronized null
            if (hit.expiresAtMs == Long.MAX_VALUE || now < hit.expiresAtMs) {
                hit.value
            } else {
                entries.remove(key)
                null
            }
        }
    }

    /** Returns the cached value for [key] without checking or evicting expiration. */
    fun peekUnchecked(key: String): V? = synchronized(lock) {
        entries[key]?.value
    }

    /** Inserts [value] under [key] expiring after [ttlMs] milliseconds from [clockMs]. */
    fun put(key: String, value: V, ttlMs: Long) {
        val now = clockMs()
        val expiresAt = if (ttlMs == Long.MAX_VALUE || now > Long.MAX_VALUE - ttlMs) {
            Long.MAX_VALUE
        } else {
            now + ttlMs
        }
        putUntil(key, value, expiresAt)
    }

    /** Inserts [value] under [key] expiring at absolute wall-clock timestamp [expiresAtMs] ([Long.MAX_VALUE] never expires). */
    fun putUntil(key: String, value: V, expiresAtMs: Long) {
        synchronized(lock) {
            entries[key] = Entry(value, expiresAtMs)
        }
    }

    /** Removes [key] from the cache if present. */
    fun remove(key: String) {
        synchronized(lock) {
            entries.remove(key)
        }
    }

    /** Removes every entry whose key matches [predicate]. */
    fun removeIfKey(predicate: (String) -> Boolean) {
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                if (predicate(iterator.next().key)) {
                    iterator.remove()
                }
            }
        }
    }

    /** Removes all entries from the cache. */
    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    /** Current number of retained entries (including any not yet lazily evicted). */
    fun size(): Int = synchronized(lock) { entries.size }
}
