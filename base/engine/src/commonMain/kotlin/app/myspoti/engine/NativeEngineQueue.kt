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

/**
 * Whether a skip from [state] leaves the list: true at its end, false when a song comes after it,
 * null when the server has not said (an ad is next, or the song is not [answered] for yet). A
 * transition is paused at the end, but also in the middle of a list while playback is [paused]
 * (`advance` in state-put-response-1.json): taken for the end, it started a song radio there.
 */
internal fun StateMachine.skipEndsList(state: SmState, answered: Boolean, paused: Boolean): Boolean? {
    if (state.options?.repeatingTrack == true) return false
    fun trackOf(ref: StateIndexRef?) = ref?.stateIndex?.let(states::getOrNull)?.let { tracks.getOrNull(it.track) }
    val skip = state.transitions.skipNext
    val advance = state.transitions.advance
    val skipTrack = trackOf(skip)
    val advanceTrack = trackOf(advance)
    return when {
        (skipTrack ?: advanceTrack)?.contentType == "AD" -> null
        skip != null && skipTrack != null -> if (skip.paused && !skip.endsContext && paused) null else skip.paused || skip.endsContext
        advance != null && advanceTrack != null && !advance.paused && !advance.endsContext -> false
        // Nothing to skip to: the end, once the server has answered for this song.
        else -> true.takeIf { answered }
    }
}

/** A song next to the one playing, as the account's state machine names it. */
data class NearbySong(
    val uri: String, val name: String, val authors: List<Pair<String, String>>,
    val album: String, val albumUri: String?, val imageUrl: String?, val durationMs: Long,
)

/** This song with the ones a skip from its [state] leads to: null for an ad, the list's end, or what the server has not said. */
internal fun NativeEngine.Now.beside(sm: StateMachine?, state: SmState?): NativeEngine.Now {
    val playing = state?.let { sm?.tracks?.getOrNull(it.track) }
    fun songAt(ref: StateIndexRef?): NearbySong? {
        val target = ref?.takeIf { !it.endsContext }?.stateIndex?.let { sm?.states?.getOrNull(it) } ?: return null
        val track = sm?.tracks?.getOrNull(target.track)?.takeIf { it.contentType != "AD" } ?: return null
        // The same recording under another uri is skipped over (NativeEngine.replaceState): not where the skip ends.
        if (target.trackProvider != "queue" && track.metadata.uri != playing?.metadata?.uri && isDuplicateRelease(playing, track)) return null
        val m = track.metadata
        return NearbySong(
            m.uri, m.name.orEmpty(), m.authors.mapNotNull { a -> a.name?.let { (a.uri ?: "") to it } },
            m.groupName.orEmpty(), m.groupUri, bestImageUrl(m.images), m.duration,
        )
    }
    return copy(previous = songAt(state?.transitions?.skipPrev), next = songAt(state?.transitions?.skipNext))
}
