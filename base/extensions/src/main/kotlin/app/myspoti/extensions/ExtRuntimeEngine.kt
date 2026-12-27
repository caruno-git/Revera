package app.myspoti.extensions

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.mozilla.javascript.Callable
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Script
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/** Thrown inside the script's thread when its time is up; not catchable by the script. */
internal class ExtTimeLimit : Error("time limit")

internal fun jsError(message: String): RuntimeException = ScriptRuntime.constructError("Error", message)

/**
 * Rhino execution engine for one [ExtensionRuntime]: owns the dedicated worker thread (when not a
 * race child), instruction-count deadline enforcement, pause accounting during user confirmation
 * prompts, script compilation/loading, and hook/event dispatch.
 */
internal class ExtRuntimeEngine(
    private val id: String,
    private val host: Host,
    raceChild: Boolean,
) {
    private val thread: ExecutorService? = if (raceChild) null else Executors.newSingleThreadExecutor { r ->
        Thread(r, "ext-$id").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    @Volatile private var stopped = false
    @Volatile private var deadline = Long.MAX_VALUE
    /** Time spent waiting for the user in the run on the thread now: it is not the script's time. */
    @Volatile private var activePause: Pause? = null
    @Volatile var lastError: String? = null
        private set
    @Volatile var faulted: String? = null
        private set

    private var scope: ScriptableObject? = null
    private var dispatchFn: Callable? = null

    /** Whether [close] ran: a call it cut short is not the script's failure. */
    val closed: Boolean get() = stopped || thread?.isShutdown == true

    init {
        // The instruction observer finds the engine through its thread.
        thread?.submit { RUNNING.set(this) }
    }

    fun compile(script: String, sourceName: String, compileMs: Long): Script =
        run(compileMs) { cx -> cx.compileString(script, sourceName, 1, null) }

    fun load(main: Script, loadMs: Long, hostFactory: (Context, Scriptable) -> Scriptable) {
        val prelude = COMPILED_PRELUDE
        run(loadMs) { cx ->
            val s = cx.initSafeStandardObjects(null, false)
            ScriptableObject.putProperty(s, "__host", hostFactory(cx, s))
            prelude.exec(cx, s)
            scope = s
            dispatchFn = ScriptableObject.getProperty(s, "__dispatch") as Callable
            main.exec(cx, s)
            null
        }
    }

    fun dispatch(
        kind: String,
        name: String,
        input: String,
        timeoutMs: Long,
        quietWhileQueued: Boolean = false,
    ): String? = run(timeoutMs, quietWhileQueued) { cx ->
        val s = scope ?: throw ExtensionException("not started")
        val fn = dispatchFn ?: (ScriptableObject.getProperty(s, "__dispatch") as Callable).also { dispatchFn = it }
        val out = fn.call(cx, s, s, arrayOf(kind, name, input))
        if (out == null || out is Undefined) null else Context.toString(out)
    }

    fun leftMs(): Long {
        val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        if (left <= 0) throw ExtTimeLimit()
        return left
    }

    fun remainingMs(): Int = leftMs().coerceAtMost(20_000).toInt()

    /** Runs [ask] while pausing the script's deadline clock so user decision time is not charged. */
    fun <T> paused(confirmMs: Long, ask: suspend () -> T): T? {
        val pause = activePause
        pause?.begin()
        val started = System.nanoTime()
        try {
            return try {
                runBlocking { withTimeout(confirmMs) { ask() } }
            } catch (_: TimeoutCancellationException) {
                null
            }
        } finally {
            val waited = System.nanoTime() - started
            if (deadline != Long.MAX_VALUE) deadline += waited
            pause?.end(waited)
        }
    }

    fun fail(message: String, cause: Throwable?, timeout: Boolean = false, fault: Boolean = false): Nothing {
        if (closed) throw ExtensionException("stopped", cause)
        lastError = message
        host.log(id, if (fault) "turned off: $message" else "failed: $message")
        throw when {
            fault -> ExtensionFault(message, cause)
            timeout -> ExtensionTimeout(message, cause)
            else -> ExtensionException(message, cause)
        }
    }

    fun close() {
        stopped = true
        thread?.shutdownNow()
    }

    /** [quietWhileQueued]: a run that never started within [timeoutMs] is dropped without a failure. */
    private fun <T> run(timeoutMs: Long, quietWhileQueued: Boolean = false, block: (Context) -> T): T {
        val pause = Pause()
        val executor = thread ?: return runInline(timeoutMs, pause, block)
        // The time limit counts from when the call runs: one waiting behind a slow call (a song
        // looked up for 15 s) has used none of its own time.
        val began = AtomicLong(0)
        val startedLatch = CountDownLatch(1)
        val task = executor.submit<T> {
            RUNNING.set(this)
            began.set(System.nanoTime())
            startedLatch.countDown()
            activePause = pause
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            try {
                FACTORY.call { cx -> block(cx) }
            } catch (e: ExtTimeLimit) {
                throw e
            } catch (e: Error) {
                // Out of memory, a stack overflow in the engine, anything else: the extension is
                // put out of service, the app goes on.
                throw ExtensionFault(faultMessage(e), e)
            } finally {
                deadline = Long.MAX_VALUE
                activePause = null
            }
        }
        return try {
            // Still waiting for its turn after its own time (or plus the longest call): it is dropped.
            val queueBudgetMs = if (quietWhileQueued) timeoutMs else timeoutMs + QUEUE_MS
            if (!startedLatch.await(queueBudgetMs, TimeUnit.MILLISECONDS)) {
                task.cancel(false)
                if (began.get() == 0L) {
                    if (quietWhileQueued) throw ExtensionException("dropped: the extension was busy")
                    throw ExtensionBusy("busy with earlier calls: not run")
                }
            }
            await(task, timeoutMs, began.get(), pause)
        } catch (e: InterruptedException) {
            // The caller gave up (a skip, a newer song): the call is stopped as well, or it kept the
            // extension's only thread and the next song's lookup waited behind it. Running, it ends
            // at the instruction observer's next look (it sees the interrupt) or at its next wait.
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: TimeoutException) {
            task.cancel(true)
            fail("took longer than $timeoutMs ms", e, timeout = true)
        } catch (e: ExecutionException) {
            handleFailure(e.cause, timeoutMs)
        }
    }

    private fun <T> runInline(timeoutMs: Long, pause: Pause, block: (Context) -> T): T {
        val prev = RUNNING.get()
        RUNNING.set(this)
        activePause = pause
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        return try {
            FACTORY.call { cx -> block(cx) }
        } catch (e: ExtTimeLimit) {
            fail("took longer than $timeoutMs ms", e, timeout = true)
        } catch (e: Error) {
            val msg = faultMessage(e)
            faulted = msg
            fail(msg, e, fault = true)
        } catch (e: RhinoException) {
            fail("${e.details()} (${e.sourceName()}:${e.lineNumber()})", e)
        } catch (e: ExtensionException) {
            fail(e.message ?: "failed", e)
        } catch (e: Exception) {
            fail(e.toString(), e)
        } finally {
            deadline = Long.MAX_VALUE
            activePause = null
            if (prev == null) RUNNING.remove() else RUNNING.set(prev)
        }
    }

    private fun handleFailure(cause: Throwable?, timeoutMs: Long): Nothing = when (cause) {
        is ExtTimeLimit -> fail("took longer than $timeoutMs ms", cause, timeout = true)
        is ExtensionFault -> {
            faulted = cause.message
            fail(cause.message ?: "crashed", cause, fault = true)
        }
        is RhinoException -> fail("${cause.details()} (${cause.sourceName()}:${cause.lineNumber()})", cause)
        is ExtensionException -> fail(cause.message ?: "failed", cause)
        else -> fail(cause?.toString() ?: "failed", cause)
    }

    /** Waits for [task] for [timeoutMs] (and a little more), plus as long as the user was asked something meanwhile. */
    private fun <T> await(task: Future<T>, timeoutMs: Long, started: Long, pause: Pause): T {
        val baseBudgetNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs + 500)
        var left = baseBudgetNanos + pause.nanos() - (System.nanoTime() - started)
        while (left > 0) {
            try {
                return task.get(left, TimeUnit.NANOSECONDS)
            } catch (_: TimeoutException) {
                // The pause may have grown while waiting: recompute remaining budget.
                left = baseBudgetNanos + pause.nanos() - (System.nanoTime() - started)
            }
        }
        throw TimeoutException()
    }

    private fun faultMessage(e: Error): String = when (e) {
        is OutOfMemoryError -> "ran out of memory"
        is StackOverflowError -> "overflowed the stack"
        else -> "crashed the sandbox (${e.javaClass.simpleName})"
    }

    /** The time a run spent waiting for the user: finished waits, and the one going on. */
    private class Pause {
        private val done = AtomicLong()
        @Volatile private var since = 0L
        fun begin() { since = System.nanoTime() }
        fun end(nanos: Long) { done.addAndGet(nanos); since = 0L }
        fun nanos(): Long = done.get() + since.let { if (it == 0L) 0L else System.nanoTime() - it }
    }

    private class LimitedContext(f: ContextFactory) : Context(f)

    companion object {
        /** How long a call may wait for its turn, on top of its own time (the longest hook is 30 s). */
        private const val QUEUE_MS = 30_000L

        private val PRELUDE: String = requireNotNull(ExtensionRuntime::class.java.getResource("prelude.js")) {
            "prelude.js resource missing"
        }.readText()

        private val COMPILED_PRELUDE: Script by lazy {
            FACTORY.call { cx -> cx.compileString(PRELUDE, "prelude.js", 1, null) }
        }

        private val FACTORY = object : ContextFactory() {
            override fun makeContext(): Context = LimitedContext(this).apply {
                // Android cannot load generated classes, and instruction counting needs the interpreter.
                isInterpretedMode = true
                languageVersion = Context.VERSION_ES6
                instructionObserverThreshold = 5_000
                setMaximumInterpreterStackDepth(800)
                // No Java at all: no class can be named, built or reached from a script.
                setClassShutter { false }
            }

            override fun observeInstructionCount(cx: Context, instructionCount: Int) {
                val engine = RUNNING.get() ?: return
                // Interrupted: its caller gave up and cancelled it (see run).
                if (engine.stopped || System.nanoTime() > engine.deadline || Thread.currentThread().isInterrupted) {
                    throw ExtTimeLimit()
                }
            }
        }

        /** The engine whose script runs on this thread, for the instruction observer. */
        private val RUNNING = ThreadLocal<ExtRuntimeEngine>()
    }
}
