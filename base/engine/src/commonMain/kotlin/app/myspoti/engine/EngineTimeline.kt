// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The `media_playback_event_v2` timeline: short coded events (`et`) per playback, numbered
 * (`sn`) from 0 for each playback, kept and sent in one batch every 120 s (measured cadence:
 * 125, 245, 365, 485 s in real1). Event codes as measured; their meaning is inferred from
 * when they appear (NATIVE-PLAYBACK.md section 8).
 */
internal class Timeline(private val env: Environment) {
    private var pending = ArrayList<JsonObject>()
    private var firstOfSession = true
    var lastFlushMs = 0L

    fun isEmpty() = pending.isEmpty()

    private fun add(
        p: Playback,
        et: Int,
        ps: JsonObject = EmptyJsonObject,
        ms: JsonObject = EmptyJsonObject,
        extra: JsonObjectBuilder.() -> Unit = {},
    ) {
        val now = env.nowMs()
        pending += buildJsonObject {
            put("sn", p.timelineSn++)
            put("ct", now)
            put("ms", ms)
            put("ps", ps)
            put("et", et)
            extra()
        }
    }

    /** et 0 (media opened) + 7 (key system) + 2 (waiting for data). */
    fun opened(p: Playback, volume: Int) {
        val ms = buildJsonObject {
            put("mu", "spotify-audio://${p.file.fileId}")
            if (firstOfSession) put("fi", "")
            put("pi", p.stateId)
            if (firstOfSession) {
                put("si", "")
                put("mt", "audio")
            }
        }
        val ps = if (firstOfSession) buildJsonObject {
            put("pt", "harmony")
            put("md", 0)
            put("ip", p.initiallyPaused)
            put("pp", p.startPosition)
            put("sl", "unknown")
            put("sp", 1)
            put("vo", (volume * 100 + 32767) / 65535)
            put("ns", "unknown")
            put("br", 0)
            put("pd", "device")
            put("ao", true)
            put("st", "unknown")
            put("su", "unknown")
        } else buildJsonObject {
            put("md", 0)
            put("pp", p.startPosition)
            put("br", 0)
        }
        firstOfSession = false
        val now = env.nowMs()
        pending += buildJsonObject {
            put("sn", p.timelineSn++)
            put("ct", now)
            put("ms", ms)
            put("ps", ps)
            put("et", 0)
            put("ur", p.track.metadata.uri)
            put("pc", "")
            put("xt", "audio")
        }
        add(p, 7) { putJsonObject("ks") { put("nm", Reports.KEY_SYSTEM); put("im", "native") } }
        add(p, 2, buildJsonObject { put("sp", 0) })
        p.lastTimelineWallMs = now
    }

    /** First audio: et 3 (data flowing), 10/rn 0 (initial position), 4 (playing), 9 (format). */
    fun firstPlay(p: Playback, position: Long) {
        add(p, 3, buildJsonObject { put("sp", 1) })
        add(p, 10, buildJsonObject { put("md", p.durationMs); put("pp", position) }) {
            put("rn", 0)
            put("bt", p.loadWallMs)
            put("rf", 0)
            put("df", 0)
        }
        add(p, 4)
        add(p, 9, buildJsonObject { put("pp", position); put("br", p.file.bitrate) }) {
            putJsonObject("ap") {
                put("qi", p.loadWallMs.toString())
                put("cc", "audio/mp4; codecs=\"${p.media.codec}\"")
                put("ab", p.file.bitrate)
                put("xb", p.file.bitrate)
            }
            put("fr", 0)
            put("ty", "audio")
            put("rn", "abr")
        }
        p.lastTimelineWallMs = env.nowMs()
    }

    /** et 10 / rn 7 every 30 s of wall time while playing. */
    fun tick(p: Playback, position: Long) {
        val now = env.nowMs()
        if (now - p.lastTimelineWallMs < 30_000) return
        p.lastTimelineWallMs = now
        position(p, position, 7)
    }

    /** et 10: rn 5 at a natural end, rn 6 when the track is left (skip, transfer). */
    fun position(p: Playback, position: Long, reason: Int) =
        add(p, 10, buildJsonObject { put("pp", position) }) {
            put("rn", reason)
            put("bt", -1)
            put("rf", 0)
            put("df", 0)
        }

    fun pausedChanged(p: Playback, paused: Boolean, position: Long) =
        add(p, 1, buildJsonObject { put("ip", paused); put("pp", position) })

    fun seek(p: Playback, from: Long, to: Long) {
        add(p, 5, buildJsonObject { put("pp", from) }) { put("ss", from); put("se", to) }
        add(p, 6) { put("ss", from); put("se", to) }
    }

    /** The batch message, or null when nothing is waiting. */
    fun drain(): JsonObject? {
        if (pending.isEmpty()) return null
        val drained = pending
        pending = ArrayList()
        lastFlushMs = env.nowMs()
        return buildJsonObject {
            put("events", JsonArray(drained))
            put("context", TIMELINE_CONTEXT)
        }
    }

    companion object {
        private val TIMELINE_CONTEXT = buildJsonObject {
            putJsonObject("device") {
                put("manufacturer", "spotify")
                put("model", "web_player")
                put("type", "computer")
            }
            putJsonObject("os") {
                put("name", "")
                put("version", "")
            }
        }
    }
}
