package com.music.spotui.video

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * In-memory LRU and atomic on-disk cache for resolved music video answers and failure cooldowns.
 */
internal class MusicVideoAnswerCache(
    private val appProvider: () -> Context,
) {
    private val lock = Any()

    private class Recent(val state: MusicVideoController.State, val at: Long)

    // The answers of the last songs only (a time map or "none", a few KB each): coming back to a
    // song shows its answer at once, with no disk and no job. No audio, no features, no decoder.
    private val recent = object : LinkedHashMap<String, Recent>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Recent>): Boolean =
            size > RECENT_MAX
    }

    // A failed look-up (network, decoding) waits 30 s before the next try, also after a skip and a return.
    private val failedUntil = HashMap<String, Long>()

    private val cacheDir: File by lazy {
        val filesDir = appProvider().filesDir
        // Answers of the earlier rules are dropped once.
        filesDir.listFiles { f -> f.isDirectory && f.name.startsWith("music_videos") && f.name != CACHE_DIR }
            ?.forEach { it.deleteRecursively() }
        File(filesDir, CACHE_DIR)
    }

    private fun cacheFile(trackId: String): File {
        val dir = cacheDir.apply { mkdirs() }
        val file = File(dir, "${safeTrackKey(trackId)}.json")
        val canonicalDir = dir.canonicalPath
        val canonicalFile = file.canonicalPath
        require(canonicalFile.startsWith(canonicalDir + File.separator)) { "Invalid music video cache path" }
        return file
    }

    fun recentAnswer(trackId: String): MusicVideoController.State? = synchronized(lock) {
        val entry = recent[trackId] ?: return@synchronized null
        if (entry.state is MusicVideoController.State.Unavailable &&
            System.currentTimeMillis() - entry.at >= NONE_TTL_MS
        ) {
            recent.remove(trackId)
            null
        } else {
            entry.state
        }
    }

    private fun rememberLocked(
        trackId: String,
        state: MusicVideoController.State,
        at: Long = System.currentTimeMillis(),
    ) {
        if (state !is MusicVideoController.State.Ready && state !is MusicVideoController.State.Unavailable) return
        // The retained clip files belong to one running refinement, never to a remembered answer.
        val stored = if (state is MusicVideoController.State.Ready) state.copy(refinementToken = null) else state
        recent[trackId] = Recent(stored, at)
    }

    fun retryAt(trackId: String): Long = synchronized(lock) { failedUntil[trackId] ?: 0L }

    fun markFailed(trackId: String): Long = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        failedUntil.values.removeAll { it <= now }
        val until = now + FAILURE_COOLDOWN_MS
        failedUntil[trackId] = until
        until
    }

    fun read(trackId: String): MusicVideoController.State? = synchronized(lock) {
        recentAnswer(trackId)?.let { return@synchronized it }
        try {
            val file = cacheFile(trackId)
            if (!file.exists()) return@synchronized null
            val obj = JSONObject(file.readText())
            // A file that is read stays among the recent ones when old entries are pruned.
            val now = System.currentTimeMillis()
            if (now - file.lastModified() > DAY_MS) file.setLastModified(now)
            if (obj.optBoolean("none")) {
                // "No clip" found under older search rules is looked up again.
                val at = obj.optLong("at")
                return@synchronized if (obj.optInt("rules") >= MATCH_RULES && now - at < NONE_TTL_MS) {
                    MusicVideoController.State.Unavailable.also { rememberLocked(trackId, it, at) }
                } else {
                    null
                }
            }
            // A clip picked under older rules may be a wrong one: looked up again.
            if (obj.optInt("rules") < MATCH_RULES) return@synchronized null
            val score = obj.getDouble("score")
            require(score.isFinite() && score >= MIN_SCORE)
            val jsonSegments = obj.getJSONArray("segments")
            val segments = (0 until jsonSegments.length()).map { i ->
                val seg = jsonSegments.getJSONObject(i)
                AudioAlign.Segment(seg.getLong("from"), seg.getLong("to"), seg.getLong("offset"))
            }
            require(segments.isNotEmpty())
            require(segments.all { it.songStartMs >= 0 && it.songEndMs > it.songStartMs })
            for (i in 0 until segments.size - 1) {
                require(segments[i].songEndMs <= segments[i + 1].songStartMs)
            }
            MusicVideoController.State.Ready(
                trackId = trackId,
                videoUrl = obj.getString("video"),
                map = AudioAlign.TimeMap(segments, score),
                mapComplete = obj.optBoolean("complete"),
            ).also { rememberLocked(trackId, it) }
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring invalid music video cache: ${e.javaClass.simpleName}")
            null
        }
    }

    fun write(trackId: String, state: MusicVideoController.State) {
        synchronized(lock) {
            val obj = JSONObject()
            when (state) {
                is MusicVideoController.State.Ready -> {
                    obj.put("video", state.videoUrl)
                        .put("score", state.map.score)
                        .put("complete", state.mapComplete)
                        .put("rules", MATCH_RULES)
                    obj.put(
                        "segments",
                        JSONArray().apply {
                            state.map.segments.forEach {
                                put(
                                    JSONObject()
                                        .put("from", it.songStartMs)
                                        .put("to", it.songEndMs)
                                        .put("offset", it.offsetMs),
                                )
                            }
                        },
                    )
                }
                else -> obj.put("none", true).put("at", System.currentTimeMillis()).put("rules", MATCH_RULES)
            }
            try {
                val atomicFile = AtomicFile(cacheFile(trackId))
                val stream = atomicFile.startWrite()
                var finished = false
                try {
                    stream.write(obj.toString().toByteArray(Charsets.UTF_8))
                    atomicFile.finishWrite(stream)
                    finished = true
                } finally {
                    if (!finished) atomicFile.failWrite(stream)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to persist music video cache: ${e.javaClass.simpleName}")
            }
            rememberLocked(trackId, state)
        }
    }

    fun clearMemory() {
        synchronized(lock) {
            recent.clear()
            failedUntil.clear()
        }
    }

    fun housekeeping() {
        val now = System.currentTimeMillis()
        appProvider().cacheDir.listFiles { f ->
            f.isFile &&
                (f.name.startsWith("mv_ref_") || f.name.startsWith("mv_cand_") || f.name.startsWith("mv_full_")) &&
                now - f.lastModified() > TMP_MAX_AGE_MS
        }?.forEach { it.delete() }
        synchronized(lock) { pruneAnswerCache(cacheDir, now, KEEP_MS, KEEP_FILES, NONE_TTL_MS) }
    }

    companion object {
        private const val TAG = "MusicVideo"
        internal const val MIN_SCORE = 0.4
        internal const val FAILURE_COOLDOWN_MS = 30_000L

        // Bumped when the matching rules change, so earlier answers are looked up again.
        private const val CACHE_DIR = "music_videos18"
        private const val RECENT_MAX = 20
        private const val DAY_MS = 86_400_000L
        private const val NONE_TTL_MS = 7 * DAY_MS

        /**
         * Bumped when the search finds clips it missed before (Spotify-confirmed label uploads, "$" names) or
         * refuses ones it wrongly took (artist, title, other versions, length: MusicVideoMatch). Answers
         * under older rules, "none" and clips alike, are looked up again.
         */
        private const val MATCH_RULES = 3

        // Disk and cache folder stay small: old answers go, and clip files a killed run left behind.
        private const val KEEP_FILES = 300
        private const val KEEP_MS = 60 * DAY_MS
        private const val TMP_MAX_AGE_MS = 3 * 3_600_000L
    }
}
