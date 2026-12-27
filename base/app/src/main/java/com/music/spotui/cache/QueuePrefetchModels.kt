package com.music.spotui.cache

import com.music.spotui.data.preferences.PrefetchMode

/** One upcoming extension track eligible for background lookahead. */
data class PrefetchCandidate(
    val trackId: String,
    val uri: String,
    val estimatedWaitMs: Long = 0L,
)

/** Extension stream details needed to decide whether and how long to warm a track. */
data class ResolvedPrefetchStream(
    val url: String,
    val headers: Map<String, String>,
    val manifest: String?,
    val keepMs: Long,
    val expiresInMs: Long?,
    val hasTransform: Boolean = false,
    val allowedByPolicy: Boolean = true,
)

/** Live runtime policy snapshot evaluated before starting and between each lookahead step. */
data class PrefetchPolicy(
    val mode: PrefetchMode,
    val depth: Int,
    val metered: Boolean,
    val dataSaverActive: Boolean,
    val online: Boolean,
    val casting: Boolean,
    val energySaver: Boolean = false,
    val bodyCacheCapBytes: Long = DEFAULT_UNMETERED_BODY_CAP_BYTES,
    val sourcesAvailable: (trackId: String) -> Boolean = { true },
) {
    fun permitsRun(): Boolean =
        online && !casting && !dataSaverActive && mode.allows(metered)

    companion object {
        const val DEFAULT_UNMETERED_BODY_CAP_BYTES = 128L * 1024L * 1024L
    }
}
