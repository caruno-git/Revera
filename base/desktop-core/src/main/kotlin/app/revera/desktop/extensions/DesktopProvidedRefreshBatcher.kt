/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.Action
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coalescing, lock-free single-flight coordinator for `refreshProvided()`.
 *
 * Inside [batch] or [suspendBatch], incoming [request] calls set a dirty flag and flush once when
 * the outermost batch finishes or at an explicit [flushPhase] boundary. Outside a batch, concurrent
 * callers never block on a monitor; the active runner loops until no pending invalidations remain.
 */
class DesktopProvidedRefreshBatcher(
    private val recompute: () -> Unit,
) {
    private val batchDepth = AtomicInteger(0)
    private val batchDirty = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val pending = AtomicBoolean(false)

    fun request() {
        if (batchDepth.get() > 0) {
            batchDirty.set(true)
            return
        }
        runSingleFlight()
    }

    fun flushPhase(force: Boolean = false) {
        val wasDirty = batchDirty.getAndSet(false)
        if (wasDirty || force) {
            runSingleFlight()
        }
    }

    inline fun <T> batch(block: () -> T): T {
        beginBatch()
        return try {
            block()
        } finally {
            endBatch()
        }
    }

    suspend inline fun <T> suspendBatch(block: suspend () -> T): T {
        beginBatch()
        return try {
            block()
        } finally {
            endBatch()
        }
    }

    @PublishedApi
    internal fun beginBatch() {
        batchDepth.incrementAndGet()
    }

    @PublishedApi
    internal fun endBatch() {
        if (batchDepth.decrementAndGet() == 0 && batchDirty.getAndSet(false)) {
            runSingleFlight()
        }
    }

    private fun runSingleFlight() {
        pending.set(true)
        while (true) {
            if (!running.compareAndSet(false, true)) return
            try {
                while (pending.getAndSet(false)) {
                    recompute()
                }
            } finally {
                running.set(false)
            }
            if (!pending.get()) return
        }
    }
}

/**
 * Bounded-parallel 3-wave cold-start scheduler for desktop extensions:
 * wave 1 = audio sources, wave 2 = built-in lyrics providers, wave 3 = remaining add-ons.
 */
object DesktopExtensionStartup {
    data class Phases<T>(
        val audio: List<T>,
        val builtins: List<T>,
        val addOns: List<T>,
    )

    fun defaultConcurrency(cores: Int = Runtime.getRuntime().availableProcessors()): Int =
        cores.coerceIn(2, 4)

    fun <T> partitionPhases(
        extensions: List<T>,
        isEnabled: (T) -> Boolean,
        grantedOf: (T) -> Set<String>,
        idOf: (T) -> String,
        isBuiltin: (String) -> Boolean = DesktopBuiltinExtensions::contains,
    ): Phases<T> {
        val enabled = extensions.filter(isEnabled).sortedBy { item ->
            val granted = grantedOf(item)
            when {
                Action.AUDIO_SOURCE.key in granted -> 0
                Action.DOWNLOAD_SOURCE.key in granted -> 1
                Action.LYRICS_PROVIDE.key in granted -> 2
                else -> 3
            }
        }
        val (audio, rest) = enabled.partition { Action.AUDIO_SOURCE.key in grantedOf(it) }
        val (builtins, addOns) = rest.partition { isBuiltin(idOf(it)) }
        return Phases(audio = audio, builtins = builtins, addOns = addOns)
    }

    suspend fun <T> runBounded(
        items: List<T>,
        maxConcurrency: Int = defaultConcurrency(),
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        action: suspend (T) -> Unit,
    ) {
        if (items.isEmpty()) return
        val permits = maxConcurrency.coerceAtLeast(1)
        if (permits == 1 || items.size == 1) {
            for (item in items) {
                action(item)
            }
            return
        }
        val semaphore = Semaphore(permits)
        coroutineScope {
            items.map { item ->
                async(dispatcher) {
                    semaphore.withPermit { action(item) }
                }
            }.awaitAll()
        }
    }

    suspend fun <T> startAll(
        extensions: List<T>,
        batcher: DesktopProvidedRefreshBatcher,
        isEnabled: (T) -> Boolean,
        grantedOf: (T) -> Set<String>,
        idOf: (T) -> String,
        maxConcurrency: Int = defaultConcurrency(),
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        isBuiltin: (String) -> Boolean = DesktopBuiltinExtensions::contains,
        startOne: suspend (T) -> Unit,
        onAudioReady: () -> Unit = {},
        onBuiltinsReady: () -> Unit = {},
        onAllReady: () -> Unit = {},
    ) {
        val phases = partitionPhases(extensions, isEnabled, grantedOf, idOf, isBuiltin)
        batcher.suspendBatch {
            runBounded(phases.audio, maxConcurrency, dispatcher, startOne)
            onAudioReady()
            batcher.flushPhase(force = phases.audio.isNotEmpty())

            runBounded(phases.builtins, maxConcurrency, dispatcher, startOne)
            onBuiltinsReady()
            batcher.flushPhase(force = phases.builtins.isNotEmpty())

            runBounded(phases.addOns, maxConcurrency, dispatcher, startOne)
            onAllReady()
            batcher.flushPhase(force = true)
        }
    }
}
