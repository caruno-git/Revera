/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined

/**
 * A script in a sandbox: no Java, no files, and the network only towards [hosts], over HTTPS. A run that lasts too
 * long is stopped. Runs on one thread at a time, the caller's business.
 */
internal class ScriptEngine(
    private val name: String,
    private val source: String,
    private val hosts: Set<String>,
    private val http: ScriptHttp,
    private val userAgent: String,
    private val runMs: Long = 25_000,
) {
    private var scope: Scriptable? = null
    private var call: Function? = null

    /** The last run could not reach the service: its empty answer says nothing about the music. */
    var networkFailed = false
        private set

    private val cancelled = AtomicBoolean(false)

    /** Cancels an in-flight script run and its active HTTP call, if any. */
    fun cancel() {
        cancelled.set(true)
        (http as? OkHttpScripts)?.cancelActive()
    }

    private fun allowed(url: String): Boolean = isAllowedUrl(url, hosts)

    private fun answer(status: Int, body: String, error: String?): String = Json.encodeToString(
        JsonObject.serializer(),
        JsonObject(
            mapOf(
                "statusCode" to JsonPrimitive(status),
                "status" to JsonPrimitive(status),
                "body" to JsonPrimitive(body),
                "error" to if (error == null) JsonNull else JsonPrimitive(error),
            ),
        ),
    )

    private inner class Host : BaseFunction() {
        override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
            val method = Context.toString(args[0])
            val url = Context.toString(args[1])
            if (!allowed(url)) return answer(0, "", "host not allowed")
            val headers = runCatching {
                (Json.parseToJsonElement(Context.toString(args[2])) as JsonObject)
                    .mapValues { it.value.jsonPrimitive.content }
                    .filterKeys { it.lowercase() !in FORBIDDEN_HEADERS }
            }.getOrDefault(emptyMap())
            val body = args.getOrNull(3)?.takeUnless { isUndefined(it) }?.let { Context.toString(it) }
            if (cancelled.get()) throw TooLong()
            return try {
                val r = http.request(method, url, mapOf("User-Agent" to userAgent) + headers, body)
                if (r.status == 429 || r.status >= 500) networkFailed = true
                answer(r.status, r.body, null)
            } catch (e: IOException) {
                if (cancelled.get()) throw TooLong()
                networkFailed = true
                answer(0, "", e.message ?: "network error")
            }
        }

        private fun isUndefined(v: Any) = v === Undefined.instance
    }

    private fun <T> entered(run: (Context) -> T): T {
        cancelled.set(false)
        val cx = FACTORY.enterContext()
        DEADLINE.set(System.currentTimeMillis() + runMs)
        CANCELLED.set(cancelled)
        try {
            return run(cx)
        } finally {
            DEADLINE.remove()
            CANCELLED.remove()
            Context.exit()
        }
    }

    private fun start(cx: Context): Function {
        call?.let { return it }
        val s = cx.initSafeStandardObjects()
        ScriptableObject.putProperty(s, "__host", Host())
        ScriptableObject.putProperty(s, "__userAgent", userAgent)
        cx.evaluateString(s, PRELUDE, "prelude.js", 1, null)
        cx.evaluateString(s, source, "$name.js", 1, null)
        val f = ScriptableObject.getProperty(s, "__call") as Function
        scope = s
        call = f
        return f
    }

    /** The answer of the script's [function], or null when it had none. Its own errors and a run too long are [ScriptFailed]. */
    fun call(function: String, vararg args: JsonElement): JsonElement? {
        networkFailed = false
        return entered { cx ->
            try {
                val f = start(cx)
                val encodedArgs = Json.encodeToString(JsonArray.serializer(), JsonArray(args.toList()))
                val out = f.call(cx, scope, scope, arrayOf<Any>(function, encodedArgs))
                val parsed = Json.parseToJsonElement(Context.toString(out))
                if (parsed is JsonNull) null else parsed
            } catch (e: RhinoException) {
                throw ScriptFailed(name, e.message ?: "script error", e)
            } catch (e: TooLong) {
                throw ScriptFailed(name, "ran too long", e, definite = false)
            } catch (e: RuntimeException) {
                // An answer that is not JSON, a script without its entry point: the script, not the service.
                throw ScriptFailed(name, e.message ?: e.toString(), e)
            }
        }
    }

    private class TooLong : Error()

    internal companion object {
        val PRELUDE: String =
            requireNotNull(ScriptEngine::class.java.getResource("metadata/prelude.js")) {
                "Missing bundled metadata/prelude.js resource"
            }.readText()
        val DEADLINE = ThreadLocal<Long>()
        val CANCELLED = ThreadLocal<AtomicBoolean>()

        private val FORBIDDEN_HEADERS = setOf(
            "host", "cookie", "authorization", "proxy-authorization",
            "connection", "keep-alive", "transfer-encoding", "te", "trailer", "upgrade",
            "content-length", "x-forwarded-for", "x-forwarded-host", "x-real-ip",
        )

        fun isAllowedUrl(url: String, hosts: Set<String>): Boolean = runCatching {
            val u = url.toHttpUrlOrNull() ?: return false
            val host = u.host.lowercase()
            u.scheme == "https" && u.username.isEmpty() && u.password.isEmpty() &&
                hosts.any { host == it || host.endsWith(".$it") }
        }.getOrDefault(false)

        val FACTORY = object : ContextFactory() {
            override fun makeContext(): Context = super.makeContext().apply {
                isInterpretedMode = true
                languageVersion = Context.VERSION_ES6
                instructionObserverThreshold = 10_000
                setClassShutter { false }
            }

            override fun observeInstructionCount(cx: Context, instructionCount: Int) {
                if (CANCELLED.get()?.get() == true) throw TooLong()
                val until = DEADLINE.get() ?: return
                if (System.currentTimeMillis() > until) throw TooLong()
            }
        }
    }
}
