/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.WebSocket
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal val EMPTY_CDP_OBJECT: JsonObject = JsonObject(emptyMap())
internal val cdpJson: Json = Json { ignoreUnknownKeys = true }

/**
 * Correlates Chrome DevTools Protocol JSON-RPC command IDs with in-flight coroutine waiters.
 */
internal class CdpRpcPendingMap {
    private val ids = AtomicInteger(0)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()

    fun nextId(): Int = ids.incrementAndGet()

    suspend fun send(
        ws: WebSocket,
        method: String,
        params: JsonObject,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): JsonObject {
        val id = nextId()
        val waiter = CompletableDeferred<JsonObject>()
        pending[id] = waiter
        val payload = buildJsonObject {
            put("id", id)
            put("method", method)
            put("params", params)
        }.toString()
        if (!ws.send(payload)) {
            pending.remove(id)
            throw IOException("CDP WebSocket rejected send for $method")
        }
        return try {
            withTimeout(timeoutMs) { waiter.await() }
        } finally {
            pending.remove(id)
        }
    }

    /**
     * Completes a pending RPC waiter if [msg] carries a numeric `id`.
     * Returns `true` when [msg] was an RPC reply (even if no waiter remained), `false` for events.
     */
    fun handleReply(msg: JsonObject): Boolean {
        val idElement = msg["id"] ?: return false
        val id = (idElement as? JsonPrimitive)?.intOrNull ?: return true
        val waiter = pending.remove(id) ?: return true
        val error = msg["error"]
        if (error != null) {
            val message = (msg["message"] as? JsonPrimitive)?.contentOrNull
            val detail = if (!message.isNullOrBlank()) "$error: $message" else error.toString()
            waiter.completeExceptionally(IllegalStateException(detail))
        } else {
            waiter.complete(msg["result"] as? JsonObject ?: EMPTY_CDP_OBJECT)
        }
        return true
    }

    fun failAll(cause: Throwable) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            entry.value.completeExceptionally(cause)
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}

/**
 * HTTP target discovery and creation helpers for Chrome DevTools Protocol `/json/{list,new,version}` endpoints.
 */
internal object CdpTargetHttp {
    suspend fun fetchTargets(http: OkHttpClient, cdpUrl: String): List<JsonObject> {
        val raw = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url("$cdpUrl/json/list").build()).execute().use { it.body.string() }
        }
        return cdpJson.parseToJsonElement(raw).jsonArray.map { it.jsonObject }
    }

    suspend fun createTarget(http: OkHttpClient, cdpUrl: String, targetUrl: String): JsonObject {
        val raw = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url("$cdpUrl/json/new?$targetUrl").put(RequestBody.EMPTY).build())
                .execute().use { it.body.string() }
        }
        return cdpJson.parseToJsonElement(raw).jsonObject
    }

    suspend fun fetchBrowserWsUrl(
        http: OkHttpClient,
        cdpUrl: String,
        requireSuccess: Boolean = true,
    ): String? {
        val raw = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url("$cdpUrl/json/version").build()).execute().use { resp ->
                if (!requireSuccess && !resp.isSuccessful) return@use ""
                resp.body.string()
            }
        }
        if (raw.isBlank()) return null
        return cdpJson.parseToJsonElement(raw).jsonObject["webSocketDebuggerUrl"]?.jsonPrimitive?.contentOrNull
    }
}
