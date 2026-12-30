package com.music.spotui.di

import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The engine's HTTP with one line per call: what was reported, never a token or a query string. */
internal class LoggedHttp(private val inner: Http, private val log: (String) -> Unit) : Http {
    override suspend fun request(request: HttpRequest): HttpResponse {
        val t0 = System.currentTimeMillis()
        val what = describe(request)
        return try {
            inner.request(request).also { r ->
                log("${request.method} $what -> ${r.status} ${r.body.size} B in ${System.currentTimeMillis() - t0} ms")
                // What Spotify says of a request it refuses (an error text, never a token).
                if (r.status in 400..499 && r.status != 401) log("refused ${r.status}: ${r.text().take(300)}")
            }
        } catch (t: Exception) {
            log("${request.method} $what failed after ${System.currentTimeMillis() - t0} ms: ${t.message}")
            throw t
        }
    }

    private fun describe(r: HttpRequest): String {
        val path = r.url.substringBefore("#").substringBefore("?").substringAfter("://")
        val body = r.body ?: return path
        val text = body.decodeToString()
        return runCatching {
            when {
                path.endsWith("/state") -> Json.parseToJsonElement(text).jsonObject.let { o ->
                    val sub = o["sub_state"] as? kotlinx.serialization.json.JsonObject
                    "state ${o["debug_source"]?.jsonPrimitive?.content} seq=${o["seq_num"]} pos=${sub?.get("position")} prev=${o["previous_position"]}"
                }
                "/melody/v1/msg/batch" in path -> "melody " + Json.parseToJsonElement(text).jsonObject["messages"]?.jsonArray.orEmpty()
                    .joinToString(",") { it.jsonObject["type"]?.jsonPrimitive?.content.orEmpty() }
                "/audio/license" in path -> "licence challenge ${body.size} B"
                else -> path
            }
        }.getOrDefault(path)
    }
}
