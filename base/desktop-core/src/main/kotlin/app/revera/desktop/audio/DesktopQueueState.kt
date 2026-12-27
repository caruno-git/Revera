/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import kotlin.random.Random

/**
 * Stateful playback queue manager handling indexing, shuffle permutation,
 * repeat modes, insertion, removal, and reordering.
 */
internal class DesktopQueueState(
    private val random: Random = Random.Default,
) {
    private val items = ArrayList<DesktopAudioTrack>()
    private var order: List<Int> = emptyList()

    var currentIndex: Int = -1
        private set

    var shuffle: Boolean = false
        private set

    var repeat: Repeat = Repeat.OFF

    val queue: List<DesktopAudioTrack>
        get() = items.toList()

    val currentTrack: DesktopAudioTrack?
        get() = items.getOrNull(currentIndex)

    val shuffleOrder: List<Int>
        get() = if (shuffle) order else emptyList()

    fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int): Int {
        items.clear()
        items.addAll(tracks)
        currentIndex = if (items.isEmpty()) -1 else startIndex.coerceIn(0, items.lastIndex)
        rebuildShuffleOrder()
        return currentIndex
    }

    fun selectOrReplaceWithTrack(track: DesktopAudioTrack): Int {
        val existing = items.indexOfFirst { it.id == track.id }
        if (existing >= 0) {
            items[existing] = track
            currentIndex = existing
            if (shuffle && order.size != items.size) {
                rebuildShuffleOrder()
            }
            return existing
        }
        items.clear()
        items.add(track)
        currentIndex = 0
        rebuildShuffleOrder()
        return 0
    }

    fun replaceAt(index: Int, track: DesktopAudioTrack) {
        if (index in items.indices) {
            items[index] = track
        }
    }

    fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) {
        if (tracks.isEmpty()) return
        if (items.isEmpty()) {
            items.addAll(tracks)
            currentIndex = 0
            rebuildShuffleOrder()
            return
        }
        if (playNext && currentIndex in items.indices) {
            items.addAll(currentIndex + 1, tracks)
        } else {
            items.addAll(tracks)
        }
        rebuildShuffleOrder()
    }

    /** Returns true if the currently active track was removed. */
    fun removeAt(index: Int): Boolean {
        if (index !in items.indices) return false
        val removedCurrent = index == currentIndex
        items.removeAt(index)
        currentIndex = when {
            items.isEmpty() -> -1
            index < currentIndex -> currentIndex - 1
            removedCurrent -> currentIndex.coerceAtMost(items.lastIndex)
            else -> currentIndex
        }
        rebuildShuffleOrder()
        return removedCurrent
    }

    fun move(fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
            return false
        }
        val moved = items.removeAt(fromIndex)
        items.add(toIndex, moved)
        currentIndex = when {
            currentIndex == fromIndex -> toIndex
            fromIndex < currentIndex && toIndex >= currentIndex -> currentIndex - 1
            fromIndex > currentIndex && toIndex <= currentIndex -> currentIndex + 1
            else -> currentIndex
        }
        rebuildShuffleOrder()
        return true
    }

    fun clear() {
        items.clear()
        order = emptyList()
        currentIndex = -1
    }

    fun skipTo(index: Int): Boolean {
        if (index !in items.indices) return false
        currentIndex = index
        return true
    }

    fun setShuffle(enabled: Boolean) {
        if (shuffle == enabled) return
        shuffle = enabled
        rebuildShuffleOrder()
    }

    fun nextIndex(manualSkip: Boolean): Int? {
        if (items.isEmpty() || currentIndex !in items.indices) return null
        if (!manualSkip && repeat == Repeat.TRACK) {
            return currentIndex
        }
        if (shuffle && order.size == items.size) {
            val pos = order.indexOf(currentIndex)
            if (pos >= 0 && pos + 1 < order.size) {
                return order[pos + 1]
            }
            return if (repeat == Repeat.CONTEXT) order.firstOrNull() else null
        }
        if (currentIndex + 1 < items.size) {
            return currentIndex + 1
        }
        return if (repeat == Repeat.CONTEXT) 0 else null
    }

    fun previousIndex(): Int? {
        if (items.isEmpty() || currentIndex !in items.indices) return null
        if (shuffle && order.size == items.size) {
            val pos = order.indexOf(currentIndex)
            if (pos > 0) {
                return order[pos - 1]
            }
            return if (repeat == Repeat.CONTEXT) order.lastOrNull() else null
        }
        if (currentIndex > 0) {
            return currentIndex - 1
        }
        return if (repeat == Repeat.CONTEXT) items.lastIndex else null
    }

    fun peekNextIndexForTransition(): Int? {
        if (repeat == Repeat.TRACK) return null
        return nextIndex(manualSkip = false)
    }

    fun remainingUpcomingCount(): Int {
        if (items.isEmpty() || currentIndex !in items.indices) return 0
        if (shuffle && order.size == items.size) {
            val pos = order.indexOf(currentIndex)
            return if (pos >= 0) (order.size - 1 - pos).coerceAtLeast(0) else 0
        }
        return (items.size - 1 - currentIndex).coerceAtLeast(0)
    }

    /**
     * Appends autoplay recommendation tracks to the tail of the queue without reshuffling
     * already-played items, preserving current shuffle progression.
     * Returns the index of the first newly appended upcoming track, or null if empty.
     */
    fun appendAutoplay(tracks: List<DesktopAudioTrack>): Int? {
        if (tracks.isEmpty()) return null
        val prevSize = items.size
        items.addAll(tracks)
        if (currentIndex !in items.indices) {
            currentIndex = 0
            rebuildShuffleOrder()
            return 0
        }
        if (shuffle && order.size == prevSize) {
            val newIndices = ArrayList<Int>(tracks.size)
            for (i in prevSize until items.size) {
                newIndices += i
            }
            newIndices.shuffle(random)
            val combined = ArrayList<Int>(items.size)
            combined.addAll(order)
            combined.addAll(newIndices)
            order = combined
            return newIndices.firstOrNull()
        }
        return prevSize
    }

    private fun rebuildShuffleOrder() {
        if (!shuffle || items.isEmpty()) {
            order = emptyList()
            return
        }
        val remaining = ArrayList<Int>(items.size)
        for (i in items.indices) {
            if (i != currentIndex) {
                remaining += i
            }
        }
        remaining.shuffle(random)
        val built = ArrayList<Int>(items.size)
        if (currentIndex in items.indices) {
            built += currentIndex
        }
        built.addAll(remaining)
        order = built
    }
}
