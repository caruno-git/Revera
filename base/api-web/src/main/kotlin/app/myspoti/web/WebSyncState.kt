/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.web

import app.myspoti.api.sync.ListenSyncRules
import app.myspoti.api.sync.ListenSyncRules.Want

/** Mutable session state tracked by [WebListenSync] across local and remote page events. */
internal class WebSyncState {
    var want: Want? = null
    var previousUri: String? = null
    var landed = false
    var retries = 0
    var resends = 0
    var selfResumes = 0
    var lastWeb: PageState? = null
    var gapFrom: Long? = null
    var stalled = false
    var localUri: String? = null
    var localWasPlaying = false
    var localAtMs = 0L
    var localAtTime = 0L
    /** A play waits: coalescing fast skips, or backing off a song the page would not take. */
    var pendingStart = false
    var failedUri: String? = null
    var backoffStep = 0
    /** A song left alone: the page kept pausing it by itself. Tried again only at the user's own play or seek. */
    var gaveUp: String? = null
    var note: String? = null
    var recoverUntil = 0L
    private val recentPlays = ArrayDeque<Pair<String, Long>>()

    /** Records the latest local snapshot and returns whether the user played or sought manually. */
    fun updateLocal(uri: String, playing: Boolean, positionMs: Long, timeMs: Long): Boolean {
        val expected = if (uri != localUri) null else localAtMs + if (localWasPlaying) timeMs - localAtTime else 0L
        val moved = ListenSyncRules.localMoved(localWasPlaying, playing, expected, positionMs)
        if (uri != localUri) {
            localUri = uri
            failedUri = null
            backoffStep = 0
            gaveUp = null
            selfResumes = 0
        }
        localWasPlaying = playing
        localAtMs = positionMs
        localAtTime = timeMs
        return moved
    }

    fun beginTrack(uri: String) {
        previousUri = want?.uri
        want = Want(uri, paused = false)
        landed = false
        retries = 0
        resends = 0
        lastWeb = null
        gapFrom = null
        failedUri = null
        backoffStep = 0
        selfResumes = 0
        pendingStart = true
    }

    /** Marks [uri] as landed on the page; returns true when it recovered from a prior failure. */
    fun markLanded(uri: String): Boolean {
        val recovered = failedUri == uri
        landed = true
        failedUri = null
        backoffStep = 0
        note = null
        return recovered
    }

    fun markBackOff(uri: String, maxRetries: Int): Long {
        val delayMs = ListenSyncRules.backoffMs(backoffStep++)
        failedUri = uri
        note = "the page would not play $uri"
        landed = false
        lastWeb = null
        gapFrom = null
        retries = maxRetries
        resends = maxRetries + 1
        pendingStart = true
        return delayMs
    }

    fun markGiveUp(uri: String, why: String) {
        gaveUp = uri
        note = why
        landed = false
        lastWeb = null
        gapFrom = null
        pendingStart = false
    }

    fun preparePageBackReplay() {
        landed = false
        retries = 0
        resends = 0
        lastWeb = null
        gapFrom = null
        pendingStart = true
    }

    fun clearForStallReload() {
        landed = false
        lastWeb = null
        gapFrom = null
    }

    fun clearForStop() {
        want = null
        previousUri = null
        lastWeb = null
        gapFrom = null
        landed = false
        stalled = false
        pendingStart = false
        recentPlays.clear()
    }

    fun recordPlay(uri: String, nowMs: Long) {
        recentPlays.addLast(uri to nowMs)
        while (recentPlays.size > WebListenSync.MAX_RECENT) recentPlays.removeFirst()
    }

    fun recentUris(nowMs: Long): List<String> {
        if (recentPlays.isEmpty()) return emptyList()
        val since = nowMs - WebListenSync.RECENT_MS
        val out = ArrayList<String>(recentPlays.size)
        for (entry in recentPlays) {
            if (entry.second >= since) out.add(entry.first)
        }
        return out
    }

    fun webPositionAt(target: Want?, nowWallMs: Long): Long? = if (gapFrom != null) null else
        lastWeb?.takeIf { target != null && it.trackId == target.uri && !it.buffering }?.positionAt(nowWallMs)
}
