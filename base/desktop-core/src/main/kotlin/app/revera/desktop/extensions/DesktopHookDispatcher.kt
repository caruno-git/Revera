/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.ExtensionBusy
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionFault
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionStatus
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.SourceCooldown
import app.myspoti.extensions.StatusBook
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Executes sandboxed extension hooks with outcome classification, consecutive failure counting,
 * cooldown tracking, and status health bookkeeping.
 */
internal class DesktopHookDispatcher(
    private val dispatcher: CoroutineDispatcher,
    private val onLog: (String, String) -> Unit,
    private val onScriptFailure: (String, String) -> Unit,
    private val onFaultDisable: (String, String) -> Unit,
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
) {
    private val failureCounter = DesktopFailureCounter(limit = 3)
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
            summary = "${hook.key}${extractInputHint(input)}",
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
    ): Pair<T?, Outcome> = try {
        val raw = runtime.call(hook, input, timeoutMs)
        raw?.let { Outcome.parse(hook, it) }?.let { stated ->
            failureCounter.recordSuccess(extensionId)
            return null to stated
        }
        val parsed = try {
            raw?.let(parse)
        } catch (e: ExtensionException) {
            onLog(extensionId, "invalid hook output: ${e.message}")
            throw e
        }
        failureCounter.recordSuccess(extensionId)
        parsed to (if (parsed != null) Outcome.Found else Outcome.NotFound)
    } catch (e: ExtensionBusy) {
        onLog(extensionId, "${hook.key} skipped: ${e.message}")
        null to Outcome.of(e)
    } catch (e: ExtensionFault) {
        if (!runtime.closed) {
            onFaultDisable(extensionId, e.message ?: "Extension faulted")
        }
        null to Outcome.Bug(e.message)
    } catch (e: ExtensionException) {
        val outcome = Outcome.of(e)
        if (!runtime.closed && outcome.counts) {
            onScriptFailure(extensionId, e.message ?: "Extension error")
        }
        null to outcome
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null to Outcome.Network("interrupted")
    }

    private fun extractInputHint(input: String): String {
        val obj = runCatching { JSON.parseToJsonElement(input) as? JsonObject }.getOrNull() ?: return ""
        val track = obj["track"] as? JsonObject ?: obj
        val title = (track["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val ahead = (obj["ahead"] as? JsonPrimitive)?.booleanOrNull
        val aheadSuffix = if (ahead == true) " (prefetch)" else ""
        return if (title.isNotEmpty()) " '$title'$aheadSuffix" else aheadSuffix
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
