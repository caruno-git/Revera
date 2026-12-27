// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.music.spotui.di

import app.myspoti.engine.DrmPlayer
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import app.myspoti.engine.PlayerEvent
import app.myspoti.host.android.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Ring buffer and timing metadata for native engine diagnostics independent of Logcat. */
internal class NativeAudioDiagnostics {
    @Volatile
    var commandAtMs: Long = 0L

    @Volatile
    var lastEvent: String = ""

    private val ring = ArrayDeque<String>()

    fun log(line: String) {
        AppLog.d("native: $line")
        synchronized(ring) {
            ring.addLast("${System.currentTimeMillis() % 100_000_000} $line")
            while (ring.size > MAX_ENTRIES) ring.removeFirst()
        }
    }

    fun tail(lines: Int): String =
        synchronized(ring) { ring.toList().takeLast(lines.coerceIn(1, MAX_ENTRIES)).joinToString("\n") }

    fun entries(): List<Pair<String, String>> =
        synchronized(ring) { ring.toList().map { "native event" to it } }

    companion object {
        const val MAX_ENTRIES = 400
    }
}

/** The player as the engine sees it, plus time from command to first audio. */
internal class NativeObservedPlayer(
    private val inner: DrmPlayer,
    private val diagnostics: NativeAudioDiagnostics,
) : DrmPlayer by inner {
    override fun setListener(listener: (PlayerEvent) -> Unit) = inner.setListener { ev ->
        val cmdAt = diagnostics.commandAtMs
        if (ev is PlayerEvent.Playing && cmdAt > 0L) {
            diagnostics.log("time to first audio ${System.currentTimeMillis() - cmdAt} ms from the command")
            diagnostics.commandAtMs = 0L
        }
        if (ev is PlayerEvent.Error || ev is PlayerEvent.Ended || ev is PlayerEvent.Loaded || ev is PlayerEvent.Seeked) {
            diagnostics.log("player $ev")
        }
        listener(ev)
    }
}

/** Sanitized HTTP wrapper for native engine calls: never logs tokens or query strings. */
internal class NativeLoggedHttp(
    private val inner: Http,
    private val log: (String) -> Unit,
) : Http {
    override suspend fun request(request: HttpRequest): HttpResponse {
        val t0 = System.currentTimeMillis()
        val what = describe(request)
        return try {
            inner.request(request).also { r ->
                log("${request.method} $what -> ${r.status} ${r.body.size} B in ${System.currentTimeMillis() - t0} ms")
                // What Spotify says of a request it refuses (error text, never a token).
                if (r.status in 400..499 && r.status != 401) {
                    log("refused ${r.status}: ${r.text().take(300)}")
                }
            }
        } catch (e: CancellationException) {
            log("${request.method} $what cancelled after ${System.currentTimeMillis() - t0} ms: ${e.message}")
            throw e
        } catch (e: Exception) {
            log("${request.method} $what failed after ${System.currentTimeMillis() - t0} ms: ${e.message}")
            throw e
        }
    }

    private fun describe(r: HttpRequest): String {
        val path = r.url.substringBefore("#").substringBefore("?").substringAfter("://")
        val body = r.body ?: return path
        val text = body.decodeToString()
        return runCatching {
            when {
                path.endsWith("/state") -> Json.parseToJsonElement(text).jsonObject.let { o ->
                    val sub = o["sub_state"] as? JsonObject
                    "state ${o["debug_source"]?.jsonPrimitive?.content} seq=${o["seq_num"]} pos=${sub?.get("position")} prev=${o["previous_position"]}"
                }
                "/melody/v1/msg/batch" in path -> {
                    val messages = Json.parseToJsonElement(text).jsonObject["messages"]?.jsonArray
                    if (messages != null) {
                        val types = messages.mapNotNull { it.jsonObject["type"]?.jsonPrimitive?.content }
                        "melody ${types.joinToString(",")}"
                    } else {
                        path
                    }
                }
                "/audio/license" in path -> "licence challenge ${body.size} B"
                else -> path
            }
        }.getOrDefault(path)
    }
}
