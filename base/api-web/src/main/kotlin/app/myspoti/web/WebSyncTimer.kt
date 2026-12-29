/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.web

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A delayed run of [block] on [scope] that a new [schedule] replaces. */
internal class Later(private val scope: CoroutineScope, private val block: () -> Unit) {
    private var job: Job? = null
    val pending: Boolean get() = job?.isActive == true

    fun schedule(delayMs: Long) {
        job?.cancel()
        job = scope.launch {
            delay(delayMs)
            job = null
            block()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun runNow() {
        cancel()
        block()
    }
}

/** Periodic drift check and page-stall reload loops owned by [WebListenSync]. */
internal class WebSyncMonitors(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val timing: WebListenSync.Timing,
) {
    private val watch = PageWatch(timing.pageStallMs)
    private var driftJob: Job? = null
    private var watchJob: Job? = null
    /** When the page was last reloaded for a stall ([clock]); 0: never. */
    private var stallReloadAt = 0L

    fun recordPageState(state: PageState, wantUri: String?) {
        watch.state(state, clock(), wantUri)
    }

    fun start(
        isAudible: () -> Boolean,
        onDriftCheck: () -> Unit,
        shouldExpectPlayback: (Long) -> Boolean,
        onStallReload: suspend () -> Unit,
    ) {
        driftJob?.cancel()
        driftJob = scope.launch {
            while (true) {
                delay(timing.driftCheckMs)
                if (isAudible()) onDriftCheck()
            }
        }
        if (timing.pageStallMs <= 0) return
        watchJob?.cancel()
        watch.reset(clock())
        watchJob = scope.launch {
            while (true) {
                delay(timing.watchMs)
                val now = clock()
                if (!watch.stalled(now, shouldExpectPlayback(now))) continue
                if (stallReloadAt > 0 && now - stallReloadAt < timing.pageReloadGapMs) continue
                stallReloadAt = now
                watch.reset(now)
                onStallReload()
            }
        }
    }

    fun stop() {
        driftJob?.cancel()
        driftJob = null
        watchJob?.cancel()
        watchJob = null
    }
}
