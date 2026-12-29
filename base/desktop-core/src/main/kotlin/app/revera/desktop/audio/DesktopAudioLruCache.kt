/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.catalog.shared.TimedLruCache as SharedTimedLruCache

/**
 * Thread-safe bounded access-ordered LRU cache with per-entry TTL expiration, backed by
 * [SharedTimedLruCache].
 */
internal class TimedLruCache<V : Any>(
    maxEntries: Int,
    clockMs: () -> Long,
) {
    private val delegate = SharedTimedLruCache<V>(maxEntries, clockMs)

    fun get(key: String): V? = delegate.get(key)

    fun peekUnchecked(key: String): V? = delegate.peekUnchecked(key)

    fun put(key: String, value: V, ttlMs: Long) = delegate.put(key, value, ttlMs)

    fun remove(key: String) = delegate.remove(key)

    fun removeIfKey(predicate: (String) -> Boolean) = delegate.removeIfKey(predicate)
}
