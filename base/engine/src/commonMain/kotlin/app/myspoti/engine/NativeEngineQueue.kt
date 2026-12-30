// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

/** Entry [i] of the page queue: 0 is the current track, 1.. the upcoming ones. */
internal fun NativeEngine.ForwardQueue.entryAt(i: Int): NativeEngine.QueueEntry? = when {
    i == 0 -> current
    i in 1..upcoming.size -> upcoming[i - 1]
    else -> null
}

/** Index of the playing [uri]: the single entry matching [trackUid] too, else the single [uri] entry. */
internal fun NativeEngine.ForwardQueue.anchorOf(uri: String, trackUid: String?): Int? {
    val hasUid = !trackUid.isNullOrBlank()
    var exactIdx = -1
    var exactCount = 0
    var uriIdx = -1
    var uriCount = 0
    for (i in 0..upcoming.size) {
        val e = if (i == 0) current else upcoming[i - 1]
        if (e.uri == uri) {
            uriIdx = i
            uriCount++
            if (hasUid && e.uid == trackUid) {
                exactIdx = i
                exactCount++
            }
        }
    }
    return when {
        exactCount == 1 -> exactIdx
        uriCount == 1 -> uriIdx
        else -> null
    }
}

/** True when [uri] is not the current track and occurs exactly once among the upcoming ones. */
internal fun NativeEngine.ForwardQueue.isUniqueUpcoming(uri: String): Boolean {
    if (current.uri == uri) return false
    var matches = 0
    for (i in upcoming.indices) {
        if (upcoming[i].uri == uri && ++matches > 1) return false
    }
    return matches == 1
}

/** A podcast episode or an audiobook chapter: played at the speed chosen for speech. */
internal fun isSpoken(uri: String?): Boolean =
    uri != null && (uri.startsWith("spotify:episode:") || uri.startsWith("spotify:chapter:"))

private fun authorKey(a: Named): String? =
    a.uri?.takeIf(String::isNotBlank) ?: a.name?.trim()?.lowercase()?.takeIf(String::isNotBlank)

internal fun isDuplicateRelease(a: SmTrack?, b: SmTrack?): Boolean {
    if (a == null || b == null) return false
    if (a.contentType == "AD" || b.contentType == "AD") return false
    val ma = a.metadata
    val mb = b.metadata
    if (!ma.uri.startsWith("spotify:track:") || !mb.uri.startsWith("spotify:track:") || ma.uri == mb.uri) return false
    val na = ma.name?.trim()?.lowercase().orEmpty()
    val nb = mb.name?.trim()?.lowercase().orEmpty()
    if (na.isEmpty() || na != nb) return false
    if (ma.duration <= 0L || mb.duration <= 0L || kotlin.math.abs(ma.duration - mb.duration) > 2_500L) return false
    val authorsA = ma.authors
    val authorsB = mb.authors
    if (authorsA.isEmpty() || authorsB.isEmpty()) return true
    if (authorsA.size == 1 && authorsB.size == 1) {
        val ka = authorKey(authorsA[0]) ?: return true
        val kb = authorKey(authorsB[0]) ?: return true
        return ka == kb
    }
    val aa = HashSet<String>(authorsA.size)
    for (i in authorsA.indices) {
        authorKey(authorsA[i])?.let { aa.add(it) }
    }
    if (aa.isEmpty()) return true
    var bHasKey = false
    for (i in authorsB.indices) {
        val kb = authorKey(authorsB[i]) ?: continue
        bHasKey = true
        if (kb in aa) return true
    }
    return !bHasKey
}
