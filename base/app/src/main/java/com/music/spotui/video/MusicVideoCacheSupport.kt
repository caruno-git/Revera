package com.music.spotui.video

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

private val SAFE_TRACK_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val HEX_CHARS = "0123456789abcdef".toCharArray()

/** The cache file name of [trackId]: the id itself when safe, else its SHA-256 in hex. */
internal fun safeTrackKey(trackId: String): String {
    if (SAFE_TRACK_ID.matches(trackId)) return trackId
    val digest = MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray(Charsets.UTF_8))
    val out = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        out[i * 2] = HEX_CHARS[v ushr 4]
        out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
    }
    return String(out)
}

/**
 * Drops the answers in [dir] older than [keepMs] (and "none" answers older than [noneTtlMs]),
 * then keeps only the [keepFiles] most recently used ones.
 */
internal fun pruneAnswerCache(dir: File, now: Long, keepMs: Long, keepFiles: Int, noneTtlMs: Long) {
    val kept = ArrayList<Pair<File, Long>>()
    for (f in dir.listFiles() ?: return) {
        val modified = f.lastModified()
        val expired = !f.isFile || now - modified > keepMs || (f.name.endsWith(".json") && runCatching {
            JSONObject(f.readText()).let { it.optBoolean("none") && now - it.optLong("at") >= noneTtlMs }
        }.getOrDefault(false))
        if (expired) {
            if (f.isFile) f.delete()
        } else {
            kept.add(f to modified)
        }
    }
    if (kept.size > keepFiles) {
        kept.sortByDescending { it.second }
        for (i in keepFiles until kept.size) kept[i].first.delete()
    }
}

/** Puts [value] under [key] after dropping entries older than [ttlMs] and, past [max], the oldest ones. */
internal fun <V> MutableMap<String, V>.putBounded(key: String, value: V, now: Long, ttlMs: Long, max: Int, at: (V) -> Long) {
    entries.removeIf { now - at(it.value) >= ttlMs }
    while (size >= max) {
        val oldest = entries.minByOrNull { at(it.value) }?.key ?: break
        remove(oldest)
    }
    this[key] = value
}

/** Sets the playback speed only when it really changes, reusing the default parameters at 1x. */
internal fun Player.applyClipSpeed(targetSpeed: Float) {
    if (abs(playbackParameters.speed - targetSpeed) >= 0.005f) {
        playbackParameters = if (targetSpeed == 1f) PlaybackParameters.DEFAULT else PlaybackParameters(targetSpeed)
    }
}
