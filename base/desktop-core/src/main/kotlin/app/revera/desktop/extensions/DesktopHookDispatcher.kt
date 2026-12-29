/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.ConsecutiveFailureCounter
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionStatus
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.SharedHookSupport
import app.myspoti.extensions.SourceCooldown
import app.myspoti.extensions.StatusBook
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.ConcurrentHashMap

/**
 * Executes sandboxed extension hooks with outcome classification, consecutive failure counting,
 * cooldown tracking, and status health bookkeeping. Delegates core hook invocation, failure
 * counting, and input hint formatting to [SharedHookSupport].
 */
internal class DesktopHookDispatcher(
    private val dispatcher: CoroutineDispatcher,
    private val onLog: (String, String) -> Unit,
    private val onScriptFailure: (String, String) -> Unit,
    private val onFaultDisable: (String, String) -> Unit,
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
) {
    private val failureCounter = ConsecutiveFailureCounter(limit = 3)
    private val cooldown = SourceCooldown()
    private val statusBook = StatusBook()
    private val outcomesById = ConcurrentHashMap<String, Outcome>()

    suspend fun <T : Any> invoke(
        extensionId: String,
        runtime: ExtensionRuntime,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
    ): T? {
        val startedNs = System.nanoTime()
        val debugId = debugMonitor?.beginEvent(
            kind = DesktopDebugEventKind.HOOK,
            source = runtime.manifest.name.ifBlank { extensionId },
            summary = "${hook.key}${SharedHookSupport.extractInputHint(input)}",
            detail = extensionId,
        ) ?: DesktopDebugMonitorImpl.DISABLED_ID
        val (value, outcome) = try {
            runInterruptible(dispatcher) { callSynchronously(extensionId, runtime, hook, input, timeoutMs, parse) }
        } catch (e: CancellationException) {
            debugMonitor?.finishEvent(
                id = debugId,
                status = DesktopDebugEventStatus.CANCELLED,
                detail = "cancelled",
                durationMs = (System.nanoTime() - startedNs) / 1_000_000L,
            )
            throw e
        } catch (e: Exception) {
            null to Outcome.Bug(e.message ?: e.javaClass.simpleName)
        }
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        val debugStatus = when (outcome) {
            Outcome.Found -> DesktopDebugEventStatus.OK
            Outcome.NotFound, is Outcome.Skipped -> DesktopDebugEventStatus.CANCELLED
            else -> DesktopDebugEventStatus.ERROR
        }
        debugMonitor?.finishEvent(
            id = debugId,
            status = debugStatus,
            detail = outcome.describe(),
            durationMs = elapsedMs,
        )
        if (hook in Outcome.HOOKS) {
            outcomesById[extensionId] = outcome
            onLog(extensionId, "${hook.key}: ${outcome.describe()} ($elapsedMs ms)")
            cooldown.note(extensionId, outcome)?.let { delayMs ->
                onLog(extensionId, "cooling down for ${delayMs / 1000}s (${outcome.key})")
            }
        }
        return value
    }

    fun markLive(extensionId: String) {
        statusBook.record(extensionId, ExtensionStatus.LIVE)
    }

    fun isInactive(extensionId: String): Boolean = statusBook.inactive(extensionId)

    fun cooldownReason(extensionId: String): String? = cooldown.reason(extensionId)

    fun lastOutcome(extensionId: String): Outcome? = outcomesById[extensionId]

    fun resetFailures(extensionId: String) {
        failureCounter.reset(extensionId)
    }

    fun recordFailureAndCheckDisable(extensionId: String): Boolean =
        failureCounter.recordFailure(extensionId)

    fun forget(extensionId: String) {
        statusBook.forget(extensionId)
        cooldown.forget(extensionId)
    }

    fun clearOutcome(extensionId: String) {
        outcomesById.remove(extensionId)
    }

    private fun <T : Any> callSynchronously(
        extensionId: String,
        runtime: ExtensionRuntime,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
    ): Pair<T?, Outcome> {
        val result = SharedHookSupport.invokeSynchronously(
            runtime = runtime,
            hook = hook,
            input = input,
            timeoutMs = timeoutMs,
            parse = parse,
            onSuccess = { failureCounter.recordSuccess(extensionId) },
            onInvalidOutput = { e -> onLog(extensionId, "invalid hook output: ${e.message}") },
            onBusy = { e -> onLog(extensionId, "${hook.key} skipped: ${e.message}") },
            onFault = { e -> onFaultDisable(extensionId, e.message ?: "Extension faulted") },
            onExtensionError = { e, outcome ->
                if (outcome.counts) {
                    onScriptFailure(extensionId, e.message ?: "Extension error")
                }
            },
        )
        return result.value to result.outcome
    }
}
